use std::path::Path;

fn main() {
    println!("cargo::rustc-check-cfg=cfg(has_embedded_bundle)");
    let manifest_dir = std::env::var("CARGO_MANIFEST_DIR").unwrap_or_default();
    let bundle_path = Path::new(&manifest_dir)
        .join("..")
        .join("assets")
        .join("runtime_bundle.tar.xz");
    println!("cargo:rerun-if-changed={}", bundle_path.display());
    if bundle_path.is_file() {
        println!("cargo:rustc-cfg=has_embedded_bundle");
    }

    let icons_dir = Path::new(&manifest_dir).join("icons");
    let src_ico = Path::new(&manifest_dir)
        .join("..")
        .join("assets")
        .join("icon.ico");
    if src_ico.is_file() && !icons_dir.join("icon.ico").is_file() {
        let _ = std::fs::create_dir_all(&icons_dir);
        let _ = std::fs::copy(&src_ico, icons_dir.join("icon.ico"));
    }

    tauri_build::build();
}
