fn main() {
    let commands =
        tauri_build::AppManifest::new().commands(&["refresh_status", "save_display_name"]);
    tauri_build::try_build(tauri_build::Attributes::new().app_manifest(commands))
        .expect("could not build the desktop manifest");
}
