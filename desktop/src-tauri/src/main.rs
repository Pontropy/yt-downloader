#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod config;
mod downloader;
mod history;
mod lan_sync;
mod library;
mod lyrics;
mod media_controls;
mod music_discovery;
mod presets;
mod proxy_server;
mod runtime_bundle;
mod soundcloud;
mod spotify;
mod state;
mod updater;
mod youtube;

use tauri::Manager;

fn main() {
    if media_controls::try_wake_existing_instance() {
        return;
    }
    runtime_bundle::ensure_bundled_runtime_tools();

    let backend = tauri::async_runtime::block_on(state::SharedBackend::new())
        .expect("failed to initialize YT Downloader backend");

    tauri::Builder::default()
        .manage(backend.clone())
        .setup(move |app| {
            let handle = app.handle().clone();
            let b = backend.clone();
            tauri::async_runtime::spawn(async move {
                let mut st = b.inner.lock().await;
                st.app_handle = Some(handle);
            });

            #[cfg(target_os = "windows")]
            let bridge = {
                let hwnd_ptr = app
                    .get_webview_window("main")
                    .and_then(|w| w.hwnd().ok())
                    .map(|h| h.0 as isize);
                match hwnd_ptr {
                    Some(ptr) => media_controls::MediaControlsBridge::start_windows(
                        app.handle().clone(),
                        ptr,
                        backend.media_keys_flag.clone(),
                    ),
                    None => media_controls::MediaControlsBridge::disabled(
                        backend.media_keys_flag.clone(),
                    ),
                }
            };
            #[cfg(not(target_os = "windows"))]
            let bridge =
                media_controls::MediaControlsBridge::disabled(backend.media_keys_flag.clone());

            if let Ok(mut g) = backend.media_bridge.write() {
                *g = Some(bridge.clone());
            }
            if let Err(e) = media_controls::setup_tray_and_close_handler(
                app,
                backend.minimize_to_tray_flag.clone(),
                backend.exit_requested_flag.clone(),
                bridge,
            ) {
                eprintln!("Tray setup warning: {e}");
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            state::get_state,
            state::set_active_section,
            state::save_settings,
            state::pick_folder,
            state::pick_cookies_file,
            state::open_folder,
            state::paste_clipboard,
            state::schedule_preview,
            state::open_download_prompt,
            state::load_prompt_playlist,
            state::close_prompt,
            state::confirm_download,
            state::cancel_all_downloads,
            state::clear_finished,
            state::search_media,
            state::open_music_artist,
            state::close_music_artist,
            state::open_music_album,
            state::close_music_album,
            state::probe_music_sources,
            state::close_music_probe,
            state::confirm_probed_music_download,
            state::enqueue_music_track,
            state::enqueue_music_batch,
            state::refresh_libraries,
            state::toggle_music_favorite,
            state::create_playlist,
            state::delete_playlist,
            state::toggle_track_in_playlist,
            state::edit_track_tags,
            state::delete_library_file,
            state::save_eq_state,
            state::check_github_updates,
            state::download_github_update,
            state::apply_downloaded_update,
            state::dismiss_update_prompt,
            state::update_ytdlp_now,
            state::retry_history_download,
            state::remove_history_entry,
            state::clear_download_history,
            state::fetch_track_lyrics,
            state::save_track_lyrics,
            state::update_now_playing_smtc,
            state::export_profile_backup,
            state::import_profile_backup,
            state::start_lan_sync,
            state::stop_lan_sync,
        ])
        .run(tauri::generate_context!())
        .expect("error while running YT Downloader");
}
