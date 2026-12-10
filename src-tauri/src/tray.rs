//! The tray icon of the desktop app: shows the window, the state of the sidecars, their start/stop/restart, the sync and
//! quit. With the setting `close_to_tray` the close button of the window hides it here instead of quitting.

use std::collections::HashMap;
use std::sync::Mutex;
use std::time::Duration;

use tauri::image::Image;
use tauri::menu::{MenuBuilder, MenuItem, MenuItemBuilder};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, Wry};

use crate::processes::{App, ProcessManager};
use crate::settings::DesktopSettings;

const WINDOW: &str = "main";
const REFRESH_INTERVAL: Duration = Duration::from_secs(5);
/// The event the frontend listens to (`window.tgTray.onSync` in main.js) to run the sync of the navbar button.
const SYNC_EVENT: &str = "tray-sync";
/// The event that makes the frontend open the Backend status page (`window.tgDesktop.onOpenStatus`).
const STATUS_PAGE_EVENT: &str = "tray-open-status";
/// The events that make the frontend open the Team daily and the Slacker modal (when logged in).
const TEAM_DAILY_EVENT: &str = "tray-open-team-daily";
const SLACKER_EVENT: &str = "tray-open-slacker";

const SHOW: &str = "show";
const TEAM_DAILY: &str = "team-daily";
const SLACKER: &str = "slacker";
const STATUS_PAGE: &str = "status-page";
const SYNC: &str = "sync";
const QUIT: &str = "quit";

/// Only managed when the tray icon was created: the window must not be hidden without a way to get it back.
/// The rows of one sidecar that change with its state (the restart row never does).
struct AppItems {
    app: App,
    status: MenuItem<Wry>,
    toggle: MenuItem<Wry>,
}

pub struct TrayState {
    items: Vec<AppItems>,
    /// What the menu shows now, so a refresh only touches the items that changed.
    shown: Mutex<HashMap<App, bool>>,
}

fn app_name(app: App) -> &'static str {
    match app {
        App::Backend => "Backend",
        App::Mcp => "MCP",
    }
}

fn app_id(app: App) -> &'static str {
    match app {
        App::Backend => "backend",
        App::Mcp => "mcp",
    }
}

fn icon(running: bool) -> &'static str {
    if running {
        "▶️"
    } else {
        "⏹️"
    }
}

/// `▶️ Backend`: ▶️ runs, ⏹️ is stopped
pub fn status_label(app: App, running: bool) -> String {
    format!("{} {}", icon(running), app_name(app))
}

/// The action of the second row: stops a running app, starts a stopped one. Indented under the state row.
pub fn toggle_label(running: bool) -> &'static str {
    if running {
        "\u{2003}⏹️ Stop"
    } else {
        "\u{2003}▶️ Start"
    }
}

const RESTART_LABEL: &str = "\u{2003}🔄 Restart";

fn toggle_id(app: App) -> String {
    format!("{}-toggle", app_id(app))
}

fn restart_id(app: App) -> String {
    format!("{}-restart", app_id(app))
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

/// Brings the window forward and tells the frontend what to open.
fn show_window_and_emit(app: &AppHandle, event: &str) {
    show_window(app);
    let _ = app.emit_to(WINDOW, event, ());
}

/// Reads the state of the sidecars (blocking: health checks) and puts it in the menu.
pub fn refresh(app: &AppHandle) {
    let Some(state) = app.try_state::<TrayState>() else {
        return;
    };
    for (sidecar, running) in app.state::<ProcessManager>().running() {
        if let Some(items) = state.items.iter().find(|i| i.app == sidecar) {
            let mut shown = state.shown.lock().unwrap_or_else(|e| e.into_inner());
            if shown.insert(sidecar, running) != Some(running) {
                let _ = items.status.set_text(status_label(sidecar, running));
                let _ = items.toggle.set_text(toggle_label(running));
            }
        }
    }
}

/// The menu is not told when it opens, so the state is read every few seconds. Independent of the monitor of the
/// sidecars, which does not run in a debug build and only checks every minute.
fn start_refresh_loop(app: AppHandle) {
    std::thread::spawn(move || loop {
        refresh(&app);
        std::thread::sleep(REFRESH_INTERVAL);
    });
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
        STATUS_PAGE => show_window_and_emit(app, STATUS_PAGE_EVENT),
        TEAM_DAILY => show_window_and_emit(app, TEAM_DAILY_EVENT),
        SLACKER => show_window_and_emit(app, SLACKER_EVENT),
        SYNC => show_window_and_emit(app, SYNC_EVENT),
        QUIT => app.exit(0),
        _ => {
            for sidecar in App::ALL {
                if id == toggle_id(sidecar) {
                    // decided when clicked, not from the label: the state may have changed since the last refresh
                    run_action(app, move |manager, app| {
                        if manager.status().iter().any(|s| s.app == sidecar && s.running) {
                            manager.stop(sidecar, true)
                        } else {
                            manager.start(app, sidecar)
                        }
                    });
                } else if id == restart_id(sidecar) {
                    run_action(app, move |manager, app| manager.restart(app, sidecar));
                }
            }
        }
    }
}

/// Creates the tray icon. A failure only costs the tray (see `hides_on_close`), so the caller logs it and goes on.
pub fn setup(app: &AppHandle) -> tauri::Result<()> {
    let mut items = Vec::new();
    let mut builder = MenuBuilder::new(app).text(SHOW, "Show Togger").separator();
    for sidecar in App::ALL {
        let status = MenuItemBuilder::with_id(format!("{}-status", app_id(sidecar)), status_label(sidecar, false))
            .enabled(false)
            .build(app)?;
        let toggle = MenuItemBuilder::with_id(toggle_id(sidecar), toggle_label(false)).build(app)?;
        let restart = MenuItemBuilder::with_id(restart_id(sidecar), RESTART_LABEL).build(app)?;
        builder = builder.item(&status).item(&toggle).item(&restart).separator();
        items.push(AppItems {
            app: sidecar,
            status,
            toggle,
        });
    }
    let menu = builder
        .text(TEAM_DAILY, "Team daily")
        .text(SLACKER, "Slacker")
        .separator()
        .text(STATUS_PAGE, "Backend status")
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

    app.manage(TrayState {
        items,
        shown: Mutex::new(HashMap::new()),
    });
    let app = app.clone();
    start_refresh_loop(app);
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn labels_a_running_app_with_play_and_offers_stop() {
        assert_eq!(status_label(App::Backend, true), "▶️ Backend");
        assert!(toggle_label(true).ends_with("⏹️ Stop"));
    }

    #[test]
    fn labels_a_stopped_app_with_stop_and_offers_start() {
        assert_eq!(status_label(App::Mcp, false), "⏹️ MCP");
        assert!(toggle_label(false).ends_with("▶️ Start"));
    }

    #[test]
    fn every_app_has_its_own_row_ids() {
        assert_eq!(toggle_id(App::Backend), "backend-toggle");
        assert_eq!(restart_id(App::Mcp), "mcp-restart");
    }
}
