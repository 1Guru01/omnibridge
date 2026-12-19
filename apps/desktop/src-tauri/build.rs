fn main() {
    let commands = tauri_build::AppManifest::new().commands(&[
        "refresh_status",
        "save_display_name",
        "local_addresses",
        "start_pairing",
        "connection",
        "approve_phone",
        "decide_file_transfer",
        "cancel_pairing",
        "revoke_phone",
    ]);
    tauri_build::try_build(tauri_build::Attributes::new().app_manifest(commands))
        .expect("could not build the desktop manifest");
}
