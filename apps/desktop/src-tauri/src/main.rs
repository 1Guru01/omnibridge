#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod device;

use device::DeviceStatus;
use tauri::{Emitter, Manager, WebviewWindow};

type CommandResult = Result<(), &'static str>;

fn publish(window: &WebviewWindow, name: Option<String>) -> CommandResult {
    window
        .emit_to(window.label(), "device-status", DeviceStatus::local(name))
        .map_err(|_| "Could not deliver PC status. Refresh to try again.")
}

#[tauri::command]
fn refresh_status(window: WebviewWindow) -> CommandResult {
    let dir = window
        .path()
        .app_config_dir()
        .map_err(|_| device::READ_ERROR)?;
    publish(&window, device::load(&dir)?)
}

#[tauri::command]
fn save_display_name(window: WebviewWindow, name: String) -> CommandResult {
    let dir = window
        .path()
        .app_config_dir()
        .map_err(|_| device::SAVE_ERROR)?;
    publish(&window, Some(device::save(&dir, &name)?))
}

fn main() {
    tauri::Builder::default()
        .invoke_handler(tauri::generate_handler![refresh_status, save_display_name])
        .run(tauri::generate_context!())
        .expect("could not run OmniBridge");
}
