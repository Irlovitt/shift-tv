#![allow(irrefutable_let_patterns)]

mod handlers;

mod apps;
mod gamepad;
mod grabs;
mod home;
mod text;
mod input;
mod state;
mod winit;

use smithay::reexports::{
    calloop::{self, EventLoop},
    wayland_server::{Display, DisplayHandle},
};
pub use state::Smallvil;

pub struct CalloopData {
    state: Smallvil,
    display_handle: DisplayHandle,
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    // The updater runs this to check a new build works on this PC before installing it.
    if std::env::args().any(|a| a == "--version") {
        println!("shifttv-display build {}", option_env!("GITHUB_RUN_NUMBER").unwrap_or("dev"));
        return Ok(());
    }
    if let Ok(env_filter) = tracing_subscriber::EnvFilter::try_from_default_env() {
        tracing_subscriber::fmt().with_env_filter(env_filter).init();
    } else {
        tracing_subscriber::fmt().init();
    }

    let mut event_loop: EventLoop<CalloopData> = EventLoop::try_new()?;

    let display: Display<Smallvil> = Display::new()?;
    let display_handle = display.handle();
    let state = Smallvil::new(&mut event_loop, display);

    let mut data = CalloopData {
        state,
        display_handle,
    };

    crate::winit::init_winit(&mut event_loop, &mut data)?;

    // Shift's interface, and the channel it uses to talk to the display server.
    data.state.init_shell_socket();
    data.state.spawn_shell();

    let (pad_tx, pad_rx) = calloop::channel::channel();
    gamepad::watch(pad_tx);
    let _ = event_loop.handle().insert_source(pad_rx, |event, _, data| {
        if let calloop::channel::Event::Msg((pad, pressed)) = event {
            data.state.gamepad(pad, pressed);
        }
    });

    let mut args = std::env::args().skip(1);
    let flag = args.next();
    let arg = args.next();

    // Shift starts on its home screen; `-c <command>` also starts an app right away.
    if let (Some("-c") | Some("--command"), Some(command)) = (flag.as_deref(), arg) {
        std::process::Command::new("sh").arg("-c").arg(command).spawn().ok();
    }

    event_loop.run(None, &mut data, move |_| {
        // Smallvil is running
    })?;

    Ok(())
}
