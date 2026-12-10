//! The tray icon of the desktop app: shows the window, the state of the sidecars, their start/stop/restart, the sync and
//! quit. With the setting `close_to_tray` the close button of the window hides it here instead of quitting.

use tauri::image::Image;
use tauri::menu::{MenuBuilder, MenuItem, MenuItemBuilder};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, Wry};

use crate::processes::{App, ProcessManager};
use crate::settings::DesktopSettings;

const WINDOW: &str = "main";
/// The event the frontend listens to (`window.tgTray.onSync` in main.js) to run the sync of the navbar button.
const SYNC_EVENT: &str = "tray-sync";

const SHOW: &str = "show";
const START: &str = "start";
const STOP: &str = "stop";
const RESTART: &str = "restart";
const SYNC: &str = "sync";
const QUIT: &str = "quit";

/// Only managed when the tray icon was created: the window must not be hidden without a way to get it back.
pub struct TrayState {
    status_item: MenuItem<Wry>,
}

fn app_name(app: App) -> &'static str {
    match app {
        App::Backend => "Backend",
        App::Mcp => "MCP",
    }
}

/// `Backend: running · MCP: stopped`
pub fn status_label(statuses: &[(App, bool)]) -> String {
    statuses
        .iter()
        .map(|(app, running)| format!("{}: {}", app_name(*app), if *running { "running" } else { "stopped" }))
        .collect::<Vec<_>>()
        .join(" · ")
}

/// Whether closing the window hides it: asked for in the settings and only when the tray icon exists.
pub fn hides_on_close(app: &AppHandle) -> bool {
    app.try_state::<TrayState>().is_some()
        && app
            .try_state::<DesktopSettings>()
            .is_some_and(|s| s.get().close_to_tray)
}

pub fn show_window(app: &AppHandle) {
    if let Some(window) = app.get_webview_window(WINDOW) {
        let _ = window.show();
        let _ = window.unminimize();
        let _ = window.set_focus();
    }
}

/// Reads the state of the sidecars (blocking: health checks) and puts it in the menu.
pub fn refresh(app: &AppHandle) {
    let Some(state) = app.try_state::<TrayState>() else {
        return;
    };
    let statuses: Vec<(App, bool)> = app
        .state::<ProcessManager>()
        .status()
        .iter()
        .map(|s| (s.app, s.running))
        .collect();
    let _ = state.status_item.set_text(status_label(&statuses));
}

/// Runs a sidecar action on a thread of its own (they block) and shows the new state afterwards.
fn run_action(
    app: &AppHandle,
    action: impl FnOnce(&ProcessManager, &AppHandle) -> Result<(), String> + Send + 'static,
) {
    let app = app.clone();
    std::thread::spawn(move || {
        if let Err(error) = action(&app.state::<ProcessManager>(), &app) {
            log::error!("tray action failed: {error}");
        }
        refresh(&app);
    });
}

fn on_menu_event(app: &AppHandle, id: &str) {
    match id {
        SHOW => show_window(app),
        START => run_action(app, |manager, app| manager.start_all(app)),
        STOP => run_action(app, |manager, _| manager.stop_all(true)),
        RESTART => run_action(app, |manager, app| manager.restart_all(app)),
        SYNC => {
            show_window(app);
            let _ = app.emit_to(WINDOW, SYNC_EVENT, ());
        }
        QUIT => app.exit(0),
        _ => (),
    }
}

/// Creates the tray icon. A failure only costs the tray (see `hides_on_close`), so the caller logs it and goes on.
pub fn setup(app: &AppHandle) -> tauri::Result<()> {
    let status_item = MenuItemBuilder::with_id("status", "Backend: checking...")
        .enabled(false)
        .build(app)?;
    let menu = MenuBuilder::new(app)
        .text(SHOW, "Show Togger")
        .separator()
        .item(&status_item)
        .text(START, "Start backend")
        .text(STOP, "Stop backend")
        .text(RESTART, "Restart backend")
        .separator()
        .text(SYNC, "Sync now")
        .separator()
        .text(QUIT, "Quit Togger")
        .build()?;

    // the template image is a black shape with alpha: macOS tints it for the light and the dark menu bar
    let icon = Image::from_bytes(include_bytes!("../icons/tray.png"))?;
    let builder = TrayIconBuilder::with_id("main")
        .icon(icon)
        .icon_as_template(true)
        .tooltip("Togger")
        .menu(&menu)
        // macOS opens the menu on every click; elsewhere a left click shows the window and the menu is on the right click
        .show_menu_on_left_click(cfg!(target_os = "macos"))
        .on_menu_event(|app, event| on_menu_event(app, event.id().as_ref()))
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                if !cfg!(target_os = "macos") {
                    show_window(tray.app_handle());
                }
            }
        });
    builder.build(app)?;

    app.manage(TrayState { status_item });
    let app = app.clone();
    std::thread::spawn(move || refresh(&app));
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn labels_both_apps_running() {
        assert_eq!(
            status_label(&[(App::Backend, true), (App::Mcp, true)]),
            "Backend: running · MCP: running"
        );
    }

    #[test]
    fn labels_an_app_that_is_down() {
        assert_eq!(
            status_label(&[(App::Backend, true), (App::Mcp, false)]),
            "Backend: running · MCP: stopped"
        );
    }
}
