use std::{cell::RefCell, os::unix::fs::MetadataExt, rc::Rc, time::Duration};

use smithay::{
    backend::{
        egl::EGLDevice,
        renderer::{
            damage::OutputDamageTracker, gles::GlesRenderer, ImportDma,
        },
        winit::{self, WinitEvent},
    },
    output::{Mode, Output, PhysicalProperties, Subpixel},
    reexports::calloop::EventLoop,
    utils::{Rectangle, Transform},
    wayland::dmabuf::DmabufFeedbackBuilder,
};

use crate::{home::ShiftElement, CalloopData, Smallvil};

pub type Backend = winit::WinitGraphicsBackend<GlesRenderer>;

/// Lets apps hand over pictures that are already in the graphics chip's memory, instead of copying
/// each one through the processor. The video player needs this to use the graphics chip at all.
/// Any driver Mesa supports works (Intel, AMD, Nvidia's open one); where it can't be done, apps
/// use ordinary memory as before.
fn share_gpu_memory(backend: &Rc<RefCell<Backend>>, state: &mut Smallvil) {
    let mut b = backend.borrow_mut();
    let renderer = b.renderer();
    let formats = renderer.dmabuf_formats();
    let device = EGLDevice::device_for_display(renderer.egl_context().display())
        .and_then(|d| d.render_device_path())
        .ok()
        .and_then(|p| std::fs::metadata(p).ok())
        .map(|m| m.rdev());
    let Some(device) = device.filter(|_| formats.iter().next().is_some()) else {
        eprintln!("No graphics chip to share memory with; apps draw through ordinary memory");
        return;
    };
    let Ok(feedback) = DmabufFeedbackBuilder::new(device, formats).build() else { return };
    drop(b);
    state.dmabuf_state.create_global_with_default_feedback::<Smallvil>(&state.display_handle, &feedback);
    state.backend = Some(backend.clone());
    eprintln!("Apps can use the graphics chip");
}

pub fn init_winit(
    event_loop: &mut EventLoop<CalloopData>,
    data: &mut CalloopData,
) -> Result<(), Box<dyn std::error::Error>> {
    let display_handle = &mut data.display_handle;
    let state = &mut data.state;

    let (backend, winit) = winit::init()?;
    let backend: Rc<RefCell<Backend>> = Rc::new(RefCell::new(backend));
    share_gpu_memory(&backend, state);

    let mode = Mode {
        size: backend.borrow().window_size(),
        refresh: 60_000,
    };

    let output = Output::new(
        "winit".to_string(),
        PhysicalProperties {
            size: (0, 0).into(),
            subpixel: Subpixel::Unknown,
            make: "Smithay".into(),
            model: "Winit".into(),
        },
    );
    let _global = output.create_global::<Smallvil>(display_handle);
    output.change_current_state(Some(mode), Some(Transform::Flipped180), None, Some((0, 0).into()));
    output.set_preferred(mode);

    state.space.map_output(&output, (0, 0));

    let mut damage_tracker = OutputDamageTracker::from_output(&output);

    std::env::set_var("WAYLAND_DISPLAY", &state.socket_name);

    event_loop.handle().insert_source(winit, move |event, _, data| {
        let display = &mut data.display_handle;
        let state = &mut data.state;

        match event {
            WinitEvent::Resized { size, .. } => {
                output.change_current_state(
                    Some(Mode {
                        size,
                        refresh: 60_000,
                    }),
                    None,
                    None,
                    None,
                );
            }
            WinitEvent::Input(event) => state.process_input_event(event),
            WinitEvent::Redraw => {
                let mut backend = backend.borrow_mut();
                let size = backend.window_size();
                let damage = Rectangle::from_size(size);

                {
                    let (renderer, mut framebuffer) = backend.bind().unwrap();
                    // On the home screen Shift draws itself over the apps; otherwise only the app in front shows.
                    let windows = state.windows();
                    let custom: Vec<ShiftElement<GlesRenderer>> = if state.at_home && state.shell.is_none() {
                        state.home.elements(renderer, size, &windows)
                    } else {
                        Vec::new()
                    };
                    smithay::desktop::space::render_output::<
                        _,
                        ShiftElement<GlesRenderer>,
                        _,
                        _,
                    >(
                        &output,
                        renderer,
                        &mut framebuffer,
                        1.0,
                        0,
                        [&state.space],
                        &custom,
                        &mut damage_tracker,
                        [0.1, 0.1, 0.1, 1.0],
                    )
                    .unwrap();
                }
                backend.submit(Some(&[damage])).unwrap();

                state.space.elements().for_each(|window| {
                    window.send_frame(
                        &output,
                        state.start_time.elapsed(),
                        Some(Duration::ZERO),
                        |_, _| Some(output.clone()),
                    )
                });

                state.space.refresh();
                state.popups.cleanup();
                let _ = display.flush_clients();

                // Ask for redraw to schedule new frame.
                backend.window().request_redraw();
            }
            WinitEvent::CloseRequested => {
                state.loop_signal.stop();
            }
            _ => (),
        };
    })?;

    Ok(())
}
