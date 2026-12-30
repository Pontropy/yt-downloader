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
mod recovery;
mod studio;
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
    if let Err(e) = runtime_bundle::ensure_bundled_runtime_tools() {
        eprintln!("Runtime bundle recovery error: {e}");
    }

    let backend = tauri::async_runtime::block_on(state::SharedBackend::new())
        .expect("failed to initialize YT Downloader backend");

    tauri::Builder::default()
        .manage(backend.clone())
        .setup(move |app| {
            let handle = app.handle().clone();
            let b = backend.clone();
            tauri::async_runtime::block_on(async move {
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
            let backend_for_exit = backend.clone();
            let on_exit_cleanup: std::sync::Arc<dyn Fn() + Send + Sync> =
                std::sync::Arc::new(move || {
                    backend_for_exit.trigger_shutdown_nonblocking();
                });
            if let Err(e) = media_controls::setup_tray_and_close_handler(
                app,
                backend.minimize_to_tray_flag.clone(),
                backend.exit_requested_flag.clone(),
                bridge,
                on_exit_cleanup,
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
            state::retry_incomplete,
            state::search_media,
            state::open_music_artist,
            state::close_music_artist,
            state::open_music_album,
            state::discography_release,
            state::music_automation,
            state::studio_task,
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
            state::rename_playlist,
            state::reorder_playlist_track,
            state::toggle_online_favorite,
            state::toggle_online_track_in_playlist,
            state::delete_playlist,
            state::toggle_track_in_playlist,
            state::edit_track_tags,
            state::delete_library_file,
            state::save_eq_state,
            state::save_custom_eq_preset,
            state::delete_custom_eq_preset,
            state::check_github_updates,
            state::download_github_update,
            state::apply_downloaded_update,
            state::dismiss_update_prompt,
            state::update_ytdlp_now,
            state::retry_history_download,
            state::remove_history_entry,
            state::clear_download_history,
            state::confirm_update_startup,
            state::fetch_track_lyrics,
            state::save_track_lyrics,
            state::update_now_playing_smtc,
            state::export_profile_backup,
            state::import_profile_backup,
            state::start_lan_sync,
            state::start_lan_sync_selective,
            state::stop_lan_sync,
            state::fetch_radio_tracks,
            state::reorganize_music_library_cmd,
            state::probe_phone_lan_sync,
            state::pull_phone_lan_sync,
            state::set_compact_mini_mode,
            state::pick_image_file,
            state::pick_m3u_file,
            state::export_m3u_playlist_cmd,
            state::import_m3u_playlist_cmd,
            state::record_play_stat,
            state::clear_play_stats,
            state::save_video_position,
            state::test_network_proxy,
        ])
        .run(tauri::generate_context!())
        .expect("error while running YT Downloader");
}

#[cfg(test)]
mod tests {
    use regex::Regex;
    use std::collections::BTreeSet;

    #[test]
    fn all_frontend_and_state_commands_are_registered_in_invoke_handler() {
        let app_js = include_str!("../../ui/app.js");
        let state_rs = include_str!("state.rs");
        let main_rs = include_str!("main.rs");

        let js_re = Regex::new(r#"\b(?:invoke|call)\(\s*"([a-z0-9_]+)""#).unwrap();
        let state_re =
            Regex::new(r"#\[tauri::command[^\]]*\]\s*(?:pub\s+)?(?:async\s+)?fn\s+([a-z0-9_]+)")
                .unwrap();
        let handler_re = Regex::new(r"state::([a-z0-9_]+)").unwrap();

        let js_cmds: BTreeSet<String> = js_re
            .captures_iter(app_js)
            .map(|c| c[1].to_string())
            .collect();
        let state_cmds: BTreeSet<String> = state_re
            .captures_iter(state_rs)
            .map(|c| c[1].to_string())
            .collect();
        let registered: BTreeSet<String> = handler_re
            .captures_iter(main_rs)
            .map(|c| c[1].to_string())
            .collect();

        let missing_from_handler_js: Vec<_> = js_cmds.difference(&registered).cloned().collect();
        let missing_from_handler_state: Vec<_> = state_cmds.difference(&registered).cloned().collect();
        let missing_from_state_js: Vec<_> = js_cmds.difference(&state_cmds).cloned().collect();

        assert!(
            missing_from_handler_js.is_empty(),
            "JS invokes missing in main.rs generate_handler!: {:?}",
            missing_from_handler_js
        );
        assert!(
            missing_from_handler_state.is_empty(),
            "state.rs #[tauri::command] missing in main.rs generate_handler!: {:?}",
            missing_from_handler_state
        );
        assert!(
            missing_from_state_js.is_empty(),
            "JS invokes missing #[tauri::command] in state.rs: {:?}",
            missing_from_state_js
        );
    }

    #[test]
    fn all_frontend_el_ids_exist_in_html_and_command_args_match_rust_signatures() {
        let html = include_str!("../../ui/index.html");
        let js = include_str!("../../ui/app.js");
        let state_rs = include_str!("state.rs");

        // 1. Verify every static el("...") lookup in app.js exists in index.html
        let mut html_ids = std::collections::HashSet::new();
        for pat in ["id=\"", "id='"] {
            let quote = pat.chars().last().unwrap();
            let mut rest = html;
            while let Some(pos) = rest.find(pat) {
                rest = &rest[pos + pat.len()..];
                if let Some(end) = rest.find(quote) {
                    html_ids.insert(rest[..end].to_string());
                    rest = &rest[end + 1..];
                }
            }
        }
        let mut missing_el_ids = Vec::new();
        for needle in ["el(\"", "el('"] {
            let quote = needle.chars().last().unwrap();
            let mut rest = js;
            while let Some(pos) = rest.find(needle) {
                rest = &rest[pos + needle.len()..];
                if let Some(end) = rest.find(quote) {
                    let id = &rest[..end];
                    if !html_ids.contains(id) {
                        missing_el_ids.push(id.to_string());
                    }
                    rest = &rest[end + 1..];
                }
            }
        }
        missing_el_ids.sort();
        missing_el_ids.dedup();
        assert!(
            missing_el_ids.is_empty(),
            "app.js references el(...) IDs missing from index.html: {:?}",
            missing_el_ids
        );

        // 2. Parse #[tauri::command] parameters in state.rs (snake_case -> camelCase)
        let mut rust_params: std::collections::HashMap<String, std::collections::HashSet<String>> =
            std::collections::HashMap::new();
        let mut cursor = state_rs;
        while let Some(attr_pos) = cursor.find("#[tauri::command]") {
            cursor = &cursor[attr_pos + "#[tauri::command]".len()..];
            let Some(fn_pos) = cursor.find("fn ") else {
                break;
            };
            let after_fn = &cursor[fn_pos + 3..];
            let Some(open_paren) = after_fn.find('(') else {
                continue;
            };
            let cmd_name = after_fn[..open_paren].trim().to_string();
            let args_src = &after_fn[open_paren + 1..];
            let Some(close_paren) = args_src.find(')') else {
                continue;
            };
            let raw_params = &args_src[..close_paren];
            let mut params_split = Vec::new();
            let mut depth = 0usize;
            let mut start = 0usize;
            for (idx, ch) in raw_params.char_indices() {
                match ch {
                    '<' | '(' | '[' => depth += 1,
                    '>' | ')' | ']' => depth = depth.saturating_sub(1),
                    ',' if depth == 0 => {
                        params_split.push(raw_params[start..idx].trim());
                        start = idx + 1;
                    }
                    _ => {}
                }
            }
            if start < raw_params.len() {
                params_split.push(raw_params[start..].trim());
            }
            let mut camel_set = std::collections::HashSet::new();
            for item in params_split {
                if item.is_empty() || item.contains("State<") || item.contains("AppHandle") || item.contains("Window") {
                    continue;
                }
                if let Some((pname, _)) = item.split_once(':') {
                    let clean = pname.trim().trim_start_matches('_');
                    let mut camel = String::new();
                    for (idx, part) in clean.split('_').filter(|s| !s.is_empty()).enumerate() {
                        if idx == 0 {
                            camel.push_str(part);
                        } else {
                            let mut chars = part.chars();
                            if let Some(first) = chars.next() {
                                camel.extend(first.to_uppercase());
                                camel.push_str(chars.as_str());
                            }
                        }
                    }
                    if !camel.is_empty() {
                        camel_set.insert(camel);
                    }
                }
            }
            rust_params.insert(cmd_name, camel_set);
        }

        // 3. Check single-line call("cmd", { key: val }) objects in app.js
        let mut arg_mismatches = Vec::new();
        for prefix in ["call(\"", "invoke(\""] {
            let mut rest = js;
            while let Some(pos) = rest.find(prefix) {
                rest = &rest[pos + prefix.len()..];
                let Some(q_end) = rest.find('"') else {
                    break;
                };
                let cmd = &rest[..q_end];
                let after_cmd = &rest[q_end + 1..];
                if after_cmd.starts_with(", {") {
                    let body_start = &after_cmd[3..];
                    if let Some(nl_or_close) = body_start.find(['\n', '}']) {
                        if body_start.as_bytes()[nl_or_close] == b'}' {
                            let inner = &body_start[..nl_or_close];
                            if !inner.contains('{') && !inner.contains('[') {
                                if let Some(expected) = rust_params.get(cmd) {
                                    for kv in inner.split(',') {
                                        let k = kv.split(':').next().unwrap_or("").trim();
                                        if !k.is_empty() && !expected.contains(k) {
                                            arg_mismatches.push(format!("{cmd}.{k}"));
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                rest = after_cmd;
            }
        }
        assert!(
            arg_mismatches.is_empty(),
            "JS invoke payload keys mismatch state.rs #[tauri::command] params: {:?}",
            arg_mismatches
        );
    }
}
