//! Settings of the desktop app that Rust has to know before the webview has loaded, kept in `settings.json` in the
//! config directory of the app. The frontend reads and writes them through the `desktop_settings_*` commands.

use std::fs;
use std::path::PathBuf;
use std::sync::Mutex;

use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Manager};

const FILE_NAME: &str = "settings.json";

#[derive(Serialize, Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "camelCase", default)]
pub struct Settings {
    /// Closing the window hides it to the tray instead of quitting the app.
    pub close_to_tray: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Settings { close_to_tray: true }
    }
}

/// A missing, unreadable or broken file gives the defaults; unknown fields are ignored and missing ones defaulted.
pub fn parse(content: &str) -> Settings {
    serde_json::from_str(content).unwrap_or_default()
}

pub struct DesktopSettings {
    path: PathBuf,
    current: Mutex<Settings>,
}

impl DesktopSettings {
    pub fn load(path: PathBuf) -> Self {
        let current = fs::read_to_string(&path).map(|c| parse(&c)).unwrap_or_default();
        DesktopSettings {
            path,
            current: Mutex::new(current),
        }
    }

    pub fn get(&self) -> Settings {
        *self.current.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn set(&self, settings: Settings) -> Result<(), String> {
        let content = serde_json::to_string_pretty(&settings).map_err(|e| e.to_string())?;
        if let Some(dir) = self.path.parent() {
            fs::create_dir_all(dir).map_err(|e| format!("cannot create {}: {e}", dir.display()))?;
        }
        fs::write(&self.path, content).map_err(|e| format!("cannot write {}: {e}", self.path.display()))?;
        *self.current.lock().unwrap_or_else(|e| e.into_inner()) = settings;
        Ok(())
    }
}

/// Registers the settings as managed state; called from the setup of the app.
pub fn init(app: &AppHandle) -> tauri::Result<()> {
    let path = app.path().app_config_dir()?.join(FILE_NAME);
    app.manage(DesktopSettings::load(path));
    Ok(())
}

#[tauri::command]
pub fn desktop_settings_get(settings: tauri::State<DesktopSettings>) -> Settings {
    settings.get()
}

#[tauri::command]
pub fn desktop_settings_set(settings: tauri::State<DesktopSettings>, new: Settings) -> Result<Settings, String> {
    settings.set(new)?;
    Ok(settings.get())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn closes_to_the_tray_by_default() {
        assert!(Settings::default().close_to_tray);
    }

    #[test]
    fn reads_the_saved_value() {
        assert!(!parse(r#"{"closeToTray": false}"#).close_to_tray);
    }

    #[test]
    fn defaults_what_is_missing_and_ignores_garbage() {
        assert_eq!(parse("{}"), Settings::default());
        assert_eq!(parse("not json"), Settings::default());
        assert_eq!(parse(r#"{"other": 1}"#), Settings::default());
    }

    #[test]
    fn saves_and_loads_again() {
        let dir = std::env::temp_dir().join(format!("togger-settings-test-{}", std::process::id()));
        let path = dir.join(FILE_NAME);
        let settings = DesktopSettings::load(path.clone());
        assert!(settings.get().close_to_tray);
        settings.set(Settings { close_to_tray: false }).unwrap();
        assert!(!DesktopSettings::load(path).get().close_to_tray);
        let _ = fs::remove_dir_all(dir);
    }
}
