use smithay::{
    backend::input::{
        AbsolutePositionEvent, Axis, AxisSource, ButtonState, Event, InputBackend, InputEvent,
        KeyboardKeyEvent, PointerAxisEvent, PointerButtonEvent,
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

use crate::{home::Entry, state::Smallvil};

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
                let serial = SERIAL_COUNTER.next_serial();
                let time = Event::time_msec(&event);
                let pressed = event.state() == KeyState::Pressed;

                // Shift's own keys: Home/Super anywhere; arrows, Enter and Back on the home screen.
                let action = self.seat.get_keyboard().unwrap().input::<Action, _>(
                    self,
                    event.key_code(),
                    event.state(),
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
