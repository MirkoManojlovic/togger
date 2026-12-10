mod logs;
mod processes;
mod settings;
mod tray;

use processes::ProcessManager;
use tauri::{Manager, RunEvent, WindowEvent};

/// The sidecars only run in an installed app; `tauri dev` serves the web frontend and uses its own backend.
fn runs_sidecars() -> bool {
    !cfg!(debug_assertions) || std::env::var("TOGGER_SIDECARS").is_ok_and(|v| v == "1")
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_shell::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .plugin(tauri_plugin_process::init())
        .plugin(tauri_plugin_dialog::init())
        .manage(ProcessManager::default())
        .invoke_handler(tauri::generate_handler![
            processes::backend_status,
            processes::backend_start,
            processes::backend_stop,
            processes::backend_restart,
            logs::logs_list,
            logs::logs_read,
            settings::desktop_settings_get,
            settings::desktop_settings_set
        ])
        .on_window_event(|window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                if tray::hides_on_close(window.app_handle()) {
                    api.prevent_close();
                    let _ = window.hide();
                }
            }
        })
        .setup(|app| {
            if cfg!(debug_assertions) {
                app.handle().plugin(
                    tauri_plugin_log::Builder::default()
                        .level(log::LevelFilter::Info)
                        .build(),
                )?;
            }
            settings::init(app.handle())?;
            if let Err(error) = tray::setup(app.handle()) {
                log::error!("cannot create the tray icon, the window closes the app: {error}");
            }
            if runs_sidecars() {
                let handle = app.handle().clone();
                std::thread::spawn(move || {
                    let _ = handle.state::<ProcessManager>().start_all(&handle);
                });
                ProcessManager::start_monitor(app.handle().clone());
            }
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building tauri application")
        .run(|app, event| {
            match event {
                RunEvent::Exit if runs_sidecars() => {
                    let _ = app.state::<ProcessManager>().stop_all(true);
                }
                // a click on the dock icon brings back a window that was hidden to the tray
                #[cfg(target_os = "macos")]
                RunEvent::Reopen {
                    has_visible_windows: false,
                    ..
                } => tray::show_window(app),
                _ => (),
            }
        });
}
