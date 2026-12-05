#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod config;
mod downloader;
mod library;
mod music_discovery;
mod presets;
mod proxy_server;
mod runtime_bundle;
mod soundcloud;
mod spotify;
mod state;
mod updater;
mod youtube;

fn main() {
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
            state::save_custom_search_presets,
            state::reset_custom_search_presets,
            state::remove_search_history,
            state::clear_search_history,
            state::open_channel_profile,
            state::close_channel_profile,
            state::load_channel_popular,
            state::toggle_subscribe,
            state::toggle_channel_auto_download,
            state::check_subscriptions_now,
            state::open_online_player,
            state::close_online_player,
            state::resolve_music_play_url,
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
        ])
        .run(tauri::generate_context!())
        .expect("error while running YT Downloader");
}
