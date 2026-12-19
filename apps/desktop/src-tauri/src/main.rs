#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod bridge;
mod device;
mod transport;
mod vault;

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
        .plugin(tauri_plugin_dialog::init())
        .setup(|app| {
            app.manage(bridge::Bridge::load(
                app.path().app_local_data_dir()?,
                app.path().app_config_dir()?,
            ));
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            refresh_status,
            save_display_name,
            bridge::local_addresses,
            bridge::start_pairing,
            bridge::connection,
            bridge::approve_phone,
            bridge::decide_file_transfer,
            bridge::cancel_pairing,
            bridge::revoke_phone
        ])
        .run(tauri::generate_context!())
        .expect("could not run OmniBridge");
}
