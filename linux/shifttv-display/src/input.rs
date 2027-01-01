use smithay::{
    backend::input::{
        AbsolutePositionEvent, Axis, AxisSource, ButtonState, Event, InputBackend, InputEvent,
        KeyboardKeyEvent, Keycode, PointerAxisEvent, PointerButtonEvent,
    },
    input::{
        keyboard::FilterResult,
        pointer::{AxisFrame, ButtonEvent, MotionEvent},
    },
    reexports::wayland_server::protocol::wl_surface::WlSurface,
    utils::SERIAL_COUNTER,
};

use smithay::backend::input::KeyState;
use smithay::input::keyboard::keysyms;

use crate::{gamepad::Pad, home::Entry, state::Smallvil};

/// Wayland numbers keys 8 higher than the kernel does.
const KEYCODE_OFFSET: u32 = 8;

// Kernel key numbers (linux/input-event-codes.h).
const KEY_ESC: u32 = 1;
const KEY_ENTER: u32 = 28;
const KEY_C: u32 = 46;
const KEY_UP: u32 = 103;
const KEY_LEFT: u32 = 105;
const KEY_RIGHT: u32 = 106;
const KEY_DOWN: u32 = 108;
const KEY_PLAYPAUSE: u32 = 164;

/// TV remotes have their own Back, OK and Menu keys, which most programs don't know. They become the
/// keys the Shift TV app standard promises apps: Esc, Enter and Menu.
fn remote_key(code: u32) -> u32 {
    match code {
        158 | 174 => KEY_ESC,           // Back, Exit
        352 | 353 => KEY_ENTER,         // OK, Select
        139 | 357 => 127,               // Menu, Options
        c => c,
    }
}

/// Who gets a game controller's buttons as remote keys.
#[derive(Clone, Copy, PartialEq)]
pub enum PadUse {
    /// Shift TV itself, and apps that only know remotes.
    Remote,
    Player,
    /// The app reads the controller itself. Only Home is Shift TV's.
    App,
}

/// What a key press does in Shift itself.
pub enum Action {
    None,
    Home,
    Move(i32, i32),
    Choose,
    Back,
    Quit,
}

impl Smallvil {
    pub fn process_input_event<I: InputBackend>(&mut self, event: InputEvent<I>) {
        match event {
            InputEvent::Keyboard { event, .. } => {
                let code = remote_key(event.key_code().raw() - KEYCODE_OFFSET);
                self.key(code, event.state() == KeyState::Pressed, Event::time_msec(&event));
            }
            InputEvent::PointerMotion { .. } => {}
            InputEvent::PointerMotionAbsolute { event, .. } => {
                let output = self.space.outputs().next().unwrap();

                let output_geo = self.space.output_geometry(output).unwrap();

                let pos = event.position_transformed(output_geo.size) + output_geo.loc.to_f64();

                let serial = SERIAL_COUNTER.next_serial();

                let pointer = self.seat.get_pointer().unwrap();

                let under = self.surface_under(pos);

                pointer.motion(
                    self,
                    under,
                    &MotionEvent {
                        location: pos,
                        serial,
                        time: event.time_msec(),
                    },
                );
                pointer.frame(self);
            }
            InputEvent::PointerButton { event, .. } => {
                let pointer = self.seat.get_pointer().unwrap();
                let keyboard = self.seat.get_keyboard().unwrap();

                let serial = SERIAL_COUNTER.next_serial();

                let button = event.button_code();

                let button_state = event.state();

                if ButtonState::Pressed == button_state && !pointer.is_grabbed() {
                    if let Some((window, _loc)) = self
                        .space
                        .element_under(pointer.current_location())
                        .map(|(w, l)| (w.clone(), l))
                    {
                        self.space.raise_element(&window, true);
                        keyboard.set_focus(
                            self,
                            Some(window.toplevel().unwrap().wl_surface().clone()),
                            serial,
                        );
                        self.space.elements().for_each(|window| {
                            window.toplevel().unwrap().send_pending_configure();
                        });
                    } else {
                        self.space.elements().for_each(|window| {
                            window.set_activated(false);
                            window.toplevel().unwrap().send_pending_configure();
                        });
                        keyboard.set_focus(self, Option::<WlSurface>::None, serial);
                    }
                };

                pointer.button(
                    self,
                    &ButtonEvent {
                        button,
                        state: button_state,
                        serial,
                        time: event.time_msec(),
                    },
                );
                pointer.frame(self);
            }
            InputEvent::PointerAxis { event, .. } => {
                let source = event.source();

                let horizontal_amount = event
                    .amount(Axis::Horizontal)
                    .unwrap_or_else(|| event.amount_v120(Axis::Horizontal).unwrap_or(0.0) * 15.0 / 120.);
                let vertical_amount = event
                    .amount(Axis::Vertical)
                    .unwrap_or_else(|| event.amount_v120(Axis::Vertical).unwrap_or(0.0) * 15.0 / 120.);
                let horizontal_amount_discrete = event.amount_v120(Axis::Horizontal);
                let vertical_amount_discrete = event.amount_v120(Axis::Vertical);

                let mut frame = AxisFrame::new(event.time_msec()).source(source);
                if horizontal_amount != 0.0 {
                    frame = frame.value(Axis::Horizontal, horizontal_amount);
                    if let Some(discrete) = horizontal_amount_discrete {
                        frame = frame.v120(Axis::Horizontal, discrete as i32);
                    }
                }
                if vertical_amount != 0.0 {
                    frame = frame.value(Axis::Vertical, vertical_amount);
                    if let Some(discrete) = vertical_amount_discrete {
                        frame = frame.v120(Axis::Vertical, discrete as i32);
                    }
                }

                if source == AxisSource::Finger {
                    if event.amount(Axis::Horizontal) == Some(0.0) {
                        frame = frame.stop(Axis::Horizontal);
                    }
                    if event.amount(Axis::Vertical) == Some(0.0) {
                        frame = frame.stop(Axis::Vertical);
                    }
                }

                let pointer = self.seat.get_pointer().unwrap();
                pointer.axis(self, frame);
                pointer.frame(self);
            }
            _ => {}
        }
    }
}

impl Smallvil {
    fn home_action(&mut self, a: Action) {
        let width = self.screen_size().w;
        match a {
            Action::None => {}
            Action::Quit => self.loop_signal.stop(),
            Action::Home => {
                if self.at_home {
                    // Home again: back to the app that was showing, if any.
                    if let Some(w) = self.windows().first().cloned() {
                        self.show_window(&w);
                    }
                } else {
                    self.go_home();
                }
            }
            Action::Move(dx, dy) => {
                let count = self.home.entries(&self.windows()).len();
                self.home.step(dx, dy, count, width);
            }
            Action::Back => {
                self.home.selected = 0;
            }
            Action::Choose => {
                let windows = self.windows();
                let entries = self.home.entries(&windows);
                match entries.get(self.home.selected) {
                    Some(Entry::Running(w)) => {
                        let w = w.clone();
                        self.show_window(&w);
                    }
                    Some(Entry::App(i)) => crate::apps::launch(&self.home.apps[*i]),
                    None => {}
                }
            }
        }
    }
}

impl Smallvil {
    /// A key pressed or released, by its kernel number.
    fn key(&mut self, code: u32, pressed: bool, time: u32) {
        let serial = SERIAL_COUNTER.next_serial();

        // Shift's own keys: Home/Super anywhere; arrows, Enter and Back on the home screen.
        let action = self.seat.get_keyboard().unwrap().input::<Action, _>(
            self,
            Keycode::new(code + KEYCODE_OFFSET),
            if pressed { KeyState::Pressed } else { KeyState::Released },
            serial,
            time,
            |state, mods, handle| {
                let sym = handle.modified_sym().raw();
                if sym == keysyms::KEY_BackSpace && mods.ctrl && mods.alt {
                    return FilterResult::Intercept(Action::Quit);
                }
                if matches!(sym, keysyms::KEY_XF86HomePage | keysyms::KEY_Super_L | keysyms::KEY_Super_R) {
                    return FilterResult::Intercept(if pressed { Action::Home } else { Action::None });
                }
                // Apps, and Shift's own interface, get every other key.
                if !state.at_home || state.shell.is_some() {
                    return FilterResult::Forward;
                }
                if !pressed {
                    return FilterResult::Intercept(Action::None);
                }
                FilterResult::Intercept(match sym {
                    keysyms::KEY_Left => Action::Move(-1, 0),
                    keysyms::KEY_Right => Action::Move(1, 0),
                    keysyms::KEY_Up => Action::Move(0, -1),
                    keysyms::KEY_Down => Action::Move(0, 1),
                    keysyms::KEY_Return | keysyms::KEY_KP_Enter | keysyms::KEY_space | keysyms::KEY_Select => Action::Choose,
                    keysyms::KEY_Escape | keysyms::KEY_XF86Back | keysyms::KEY_BackSpace => Action::Back,
                    _ => Action::None,
                })
            },
        );
        if let Some(a) = action {
            self.home_action(a);
        }
    }

    /// Who's in front, for a game controller's buttons.
    fn pad_use(&mut self) -> PadUse {
        if self.at_home {
            return PadUse::Remote;
        }
        let id = self.windows().first().and_then(crate::home::app_id).unwrap_or_default();
        if self.pad_use.as_ref().is_none_or(|(i, _)| *i != id) {
            let to = if id == "mpv" {
                PadUse::Player
            } else if crate::apps::installed().iter().any(|a| a.id == id && !a.controller) {
                PadUse::Remote
            } else {
                PadUse::App
            };
            self.pad_use = Some((id, to));
        }
        self.pad_use.as_ref().map_or(PadUse::App, |(_, to)| *to)
    }

    /// A game controller button pressed or released.
    pub fn gamepad(&mut self, pad: Pad, pressed: bool) {
        if pad == Pad::Home {
            if pressed {
                self.home_action(Action::Home);
            }
            return;
        }
        let code = match pad {
            Pad::Up => KEY_UP,
            Pad::Down => KEY_DOWN,
            Pad::Left => KEY_LEFT,
            Pad::Right => KEY_RIGHT,
            Pad::Ok => KEY_ENTER,
            Pad::Back => KEY_ESC,
            Pad::Play => KEY_PLAYPAUSE,
            // The player's options key (shifttv-shell's player/input.conf).
            Pad::Options => KEY_C,
            Pad::Home => return,
        };
        let down = self.pad_keys.iter().position(|k| *k == code);
        // A key that went down always comes up, even if another app is in front by then.
        let send = match (pressed, down) {
            (true, None) => match self.pad_use() {
                PadUse::Player => true,
                PadUse::Remote => !matches!(pad, Pad::Play | Pad::Options),
                PadUse::App => false,
            },
            (false, Some(_)) => true,
            _ => false,
        };
        if !send {
            return;
        }
        match down {
            Some(i) => {
                self.pad_keys.remove(i);
            }
            None => self.pad_keys.push(code),
        }
        let time = self.start_time.elapsed().as_millis() as u32;
        self.key(code, pressed, time);
        let _ = self.display_handle.flush_clients();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn remote_keys() {
        assert_eq!([158, 352, 353, 103, 172].map(remote_key), [KEY_ESC, KEY_ENTER, KEY_ENTER, KEY_UP, 172]);
    }
}
