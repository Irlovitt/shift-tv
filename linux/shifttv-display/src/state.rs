use std::{ffi::OsString, sync::Arc};

use smithay::{
    desktop::{PopupManager, Space, Window, WindowSurfaceType},
    input::{Seat, SeatState},
    reexports::{
        calloop::{generic::Generic, EventLoop, Interest, LoopSignal, Mode, PostAction},
        wayland_server::{
            backend::{ClientData, ClientId, DisconnectReason},
            protocol::wl_surface::WlSurface,
            Display, DisplayHandle,
        },
    },
    utils::{Logical, Point},
    wayland::{
        compositor::{CompositorClientState, CompositorState},
        dmabuf::DmabufState,
        output::OutputManagerState,
        selection::data_device::DataDeviceState,
        shell::xdg::XdgShellState,
        shm::ShmState,
        socket::ListeningSocketSource,
        viewporter::ViewporterState,
    },
};

use crate::CalloopData;

pub struct Smallvil {
    pub start_time: std::time::Instant,
    pub socket_name: OsString,
    pub display_handle: DisplayHandle,

    pub space: Space<Window>,
    pub loop_signal: LoopSignal,

    // Smithay State
    pub compositor_state: CompositorState,
    pub xdg_shell_state: XdgShellState,
    pub shm_state: ShmState,
    pub dmabuf_state: DmabufState,
    /// The screen's renderer, kept here to check graphics memory that apps hand over.
    pub backend: Option<std::rc::Rc<std::cell::RefCell<crate::winit::Backend>>>,
    /// Lets the video player have its picture scaled by the graphics chip.
    pub viewporter_state: ViewporterState,
    pub output_manager_state: OutputManagerState,
    pub seat_state: SeatState<Smallvil>,
    pub data_device_state: DataDeviceState,
    pub popups: PopupManager,

    pub seat: Seat<Self>,

    /// Shift's home screen, and whether it's showing (otherwise an app is).
    pub home: crate::home::Home,
    pub at_home: bool,

    /// Shift's interface (shifttv-shell): the process Shift started, and its window once it opens.
    /// Without it, the display server's own simple home screen is used.
    pub shell_pid: Option<u32>,
    pub shell: Option<Window>,
    pub next_window_id: u64,
    /// Keys a game controller is holding down.
    pub pad_keys: Vec<u32>,
    /// The last app in front, and whether it wants a game controller to act as a remote.
    pub pad_use: Option<(String, crate::input::PadUse)>,
    pub loop_handle: smithay::reexports::calloop::LoopHandle<'static, CalloopData>,
}

/// A running app's number, used by shifttv-shell to ask for it.
pub struct WindowId(pub u64);

impl Smallvil {
    pub fn new(event_loop: &mut EventLoop<'static, CalloopData>, display: Display<Self>) -> Self {
        let start_time = std::time::Instant::now();

        let dh = display.handle();

        let compositor_state = CompositorState::new::<Self>(&dh);
        let xdg_shell_state = XdgShellState::new::<Self>(&dh);
        let shm_state = ShmState::new::<Self>(&dh, vec![]);
        let output_manager_state = OutputManagerState::new_with_xdg_output::<Self>(&dh);
        let mut seat_state = SeatState::new();
        let data_device_state = DataDeviceState::new::<Self>(&dh);
        let popups = PopupManager::default();

        // A seat is a group of keyboards, pointer and touch devices.
        // A seat typically has a pointer and maintains a keyboard focus and a pointer focus.
        let mut seat: Seat<Self> = seat_state.new_wl_seat(&dh, "winit");

        // Notify clients that we have a keyboard, for the sake of the example we assume that keyboard is always present.
        // You may want to track keyboard hot-plug in real compositor.
        seat.add_keyboard(Default::default(), 200, 25).unwrap();

        // Notify clients that we have a pointer (mouse)
        // Here we assume that there is always pointer plugged in
        seat.add_pointer();

        // A space represents a two-dimensional plane. Windows and Outputs can be mapped onto it.
        //
        // Windows get a position and stacking order through mapping.
        // Outputs become views of a part of the Space and can be rendered via Space::render_output.
        let space = Space::default();

        let socket_name = Self::init_wayland_listener(display, event_loop);

        // Get the loop signal, used to stop the event loop
        let loop_signal = event_loop.get_signal();

        Self {
            start_time,

            space,
            loop_signal,
            socket_name,

            compositor_state,
            xdg_shell_state,
            shm_state,
            dmabuf_state: DmabufState::new(),
            backend: None,
            viewporter_state: ViewporterState::new::<Self>(&dh),
            output_manager_state,
            seat_state,
            data_device_state,
            popups,
            seat,
            home: crate::home::Home::new(),
            at_home: true,
            shell_pid: None,
            shell: None,
            next_window_id: 1,
            pad_keys: Vec::new(),
            pad_use: None,
            loop_handle: event_loop.handle(),
            display_handle: dh,
        }
    }

    fn init_wayland_listener(
        display: Display<Smallvil>,
        event_loop: &mut EventLoop<CalloopData>,
    ) -> OsString {
        // Creates a new listening socket, automatically choosing the next available `wayland` socket name.
        let listening_socket = ListeningSocketSource::new_auto().unwrap();

        // Get the name of the listening socket.
        // Clients will connect to this socket.
        let socket_name = listening_socket.socket_name().to_os_string();

        let loop_handle = event_loop.handle();

        loop_handle
            .insert_source(listening_socket, move |client_stream, _, state| {
                // Inside the callback, you should insert the client into the display.
                //
                // You may also associate some data with the client when inserting the client.
                state
                    .display_handle
                    .insert_client(client_stream, Arc::new(ClientState::default()))
                    .unwrap();
            })
            .expect("Failed to init the wayland event source.");

        // You also need to add the display itself to the event loop, so that client events will be processed by wayland-server.
        loop_handle
            .insert_source(
                Generic::new(display, Interest::READ, Mode::Level),
                |_, display, state| {
                    // Safety: we don't drop the display
                    unsafe {
                        display.get_mut().dispatch_clients(&mut state.state).unwrap();
                    }
                    Ok(PostAction::Continue)
                },
            )
            .unwrap();

        socket_name
    }

    /// Running apps, most recently used first.
    pub fn windows(&self) -> Vec<Window> {
        let shell = self.shell.clone();
        let mut w: Vec<Window> = self
            .space
            .elements()
            .filter(|w| smithay::utils::IsAlive::alive(*w) && Some(*w) != shell.as_ref())
            .cloned()
            .collect();
        w.reverse();
        w
    }

    /// Shows the home screen; apps keep running behind it.
    pub fn go_home(&mut self) {
        if let Some(shell) = self.shell.clone() {
            self.show_window(&shell);
            return;
        }
        self.at_home = true;
        self.home.selected = 0;
        self.home.refresh_apps();
        let serial = smithay::utils::SERIAL_COUNTER.next_serial();
        let kb = self.seat.get_keyboard().unwrap();
        kb.set_focus(self, Option::<WlSurface>::None, serial);
    }

    /// Brings a running app to the front, full screen, with the keyboard.
    pub fn show_window(&mut self, w: &Window) {
        self.at_home = self.shell.as_ref() == Some(w);
        self.space.raise_element(w, true);
        if let Some(t) = w.toplevel() {
            let serial = smithay::utils::SERIAL_COUNTER.next_serial();
            let kb = self.seat.get_keyboard().unwrap();
            kb.set_focus(self, Some(t.wl_surface().clone()), serial);
        }
        self.space.elements().for_each(|w| {
            if let Some(t) = w.toplevel() {
                t.send_pending_configure();
            }
        });
    }

    /// The screen size apps are made to fill.
    pub fn screen_size(&self) -> smithay::utils::Size<i32, Logical> {
        self.space
            .outputs()
            .next()
            .and_then(|o| self.space.output_geometry(o))
            .map(|g| g.size)
            .unwrap_or((1920, 1080).into())
    }

    pub fn surface_under(&self, pos: Point<f64, Logical>) -> Option<(WlSurface, Point<f64, Logical>)> {
        self.space.element_under(pos).and_then(|(window, location)| {
            window
                .surface_under(pos - location.to_f64(), WindowSurfaceType::ALL)
                .map(|(s, p)| (s, (p + location).to_f64()))
        })
    }
}

#[derive(Default)]
pub struct ClientState {
    pub compositor_state: CompositorClientState,
}

impl ClientData for ClientState {
    fn initialized(&self, _client_id: ClientId) {}
    fn disconnected(&self, _client_id: ClientId, _reason: DisconnectReason) {}
}

impl Smallvil {
    /// Starts shifttv-shell (next to this program, or on the PATH). Returns false if it isn't installed.
    pub fn spawn_shell(&mut self) -> bool {
        if std::env::args().any(|a| a == "--no-shell") {
            return false;
        }
        let beside = std::env::current_exe().ok().and_then(|p| p.parent().map(|d| d.join("shifttv-shell"))).filter(|p| p.exists());
        let cmd = beside.map(|p| p.to_string_lossy().to_string()).unwrap_or_else(|| "shifttv-shell".to_string());
        // Same proportions as Shift on a 1080p Fire TV, whose screen is 540dp tall.
        let scale = (self.screen_size().h as f64 / 540.0).max(1.0);
        match std::process::Command::new(&cmd)
            .env("SLINT_BACKEND", "winit-software")
            .env("SLINT_SCALE_FACTOR", format!("{scale:.3}"))
            .spawn()
        {
            Ok(mut child) => {
                self.shell_pid = Some(child.id());
                // Collect it when it exits, so it doesn't linger as a zombie process.
                std::thread::spawn(move || {
                    let _ = child.wait();
                });
                true
            }
            Err(_) => false,
        }
    }

    /// Restarts the interface shortly after it closes or crashes; running apps are unaffected.
    pub fn respawn_shell_later(&mut self) {
        use smithay::reexports::calloop::timer::{TimeoutAction, Timer};
        let _ = self.loop_handle.insert_source(Timer::from_duration(std::time::Duration::from_secs(1)), |_, _, data| {
            data.state.spawn_shell();
            TimeoutAction::Drop
        });
    }

    pub fn window_id(w: &Window) -> u64 {
        w.user_data().get::<WindowId>().map(|i| i.0).unwrap_or(0)
    }

    /// The private channel shifttv-shell uses: "windows" lists running apps, "show N" brings one
    /// to the front, "home" shows Shift. Only this user can reach it (it's in their runtime folder).
    pub fn init_shell_socket(&mut self) {
        use std::io::{BufRead, BufReader, Write};
        use std::os::unix::net::UnixListener;
        let Ok(dir) = std::env::var("XDG_RUNTIME_DIR") else { return };
        let path = format!("{dir}/shifttv-display.sock");
        let _ = std::fs::remove_file(&path);
        let Ok(listener) = UnixListener::bind(&path) else { return };
        let _ = listener.set_nonblocking(true);
        let _ = self.loop_handle.insert_source(Generic::new(listener, Interest::READ, Mode::Level), |_, listener, data| {
            while let Ok((stream, _)) = listener.accept() {
                let _ = stream.set_nonblocking(false);
                let _ = stream.set_read_timeout(Some(std::time::Duration::from_millis(200)));
                let mut line = String::new();
                let mut reader = BufReader::new(&stream);
                if reader.read_line(&mut line).is_err() {
                    continue;
                }
                let state = &mut data.state;
                let mut out = &stream;
                let cmd = line.trim();
                if cmd == "windows" {
                    for w in state.windows() {
                        let title = crate::home::window_title(&w).replace(['\t', '\n'], " ");
                        let _ = writeln!(out, "{}\t{}", Self::window_id(&w), title);
                    }
                    let _ = writeln!(out);
                } else if let Some(id) = cmd.strip_prefix("show ") {
                    let id: u64 = id.trim().parse().unwrap_or(0);
                    if let Some(w) = state.windows().into_iter().find(|w| Self::window_id(w) == id) {
                        state.show_window(&w);
                    }
                } else if let Some(id) = cmd.strip_prefix("close ") {
                    // Close apps (from Quick settings): ask the app to close, as its own close button would.
                    let id: u64 = id.trim().parse().unwrap_or(0);
                    if let Some(w) = state.windows().into_iter().find(|w| Self::window_id(w) == id) {
                        if let Some(t) = w.toplevel() {
                            t.send_close();
                        }
                    }
                } else if cmd == "home" {
                    state.go_home();
                }
            }
            Ok(PostAction::Continue)
        });
    }
}
