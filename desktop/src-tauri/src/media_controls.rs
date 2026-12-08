use serde::Serialize;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc};
use tauri::menu::{Menu, MenuItem, PredefinedMenuItem};
use tauri::tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent};
use tauri::{AppHandle, Emitter, Manager, WindowEvent};

#[derive(Debug, Clone, Serialize)]
pub struct MediaControlPayload {
    pub action: String,
    pub position_ms: Option<u64>,
}

pub enum SmtcCommand {
    Update {
        title: String,
        artist: String,
        album: String,
        cover_url: Option<String>,
        is_playing: bool,
        has_media: bool,
        position_ms: u64,
        duration_ms: u64,
    },
    Shutdown,
}

#[derive(Clone)]
pub struct MediaControlsBridge {
    tx: Option<mpsc::Sender<SmtcCommand>>,
    enabled_flag: Arc<AtomicBool>,
}

impl MediaControlsBridge {
    pub fn disabled(enabled_flag: Arc<AtomicBool>) -> Self {
        Self {
            tx: None,
            enabled_flag,
        }
    }

    #[cfg(target_os = "windows")]
    pub fn start_windows(app_handle: AppHandle, hwnd_ptr: isize, enabled_flag: Arc<AtomicBool>) -> Self {
        use souvlaki::{
            MediaControlEvent, MediaControls, MediaMetadata, MediaPlayback, MediaPosition,
            PlatformConfig, SeekDirection,
        };
        use std::ffi::c_void;
        use std::time::Duration;

        let (tx, rx) = mpsc::channel::<SmtcCommand>();
        let emit_handle = app_handle.clone();
        let enabled_for_events = enabled_flag.clone();

        std::thread::spawn(move || {
            let config = PlatformConfig {
                display_name: "YT Downloader",
                dbus_name: "com.pontropy.ytdownloader",
                hwnd: Some(hwnd_ptr as *mut c_void),
            };
            let Ok(mut controls) = MediaControls::new(config) else {
                return;
            };
            let _ = controls.attach(move |event| {
                if !enabled_for_events.load(Ordering::Relaxed) {
                    return;
                }
                let payload = match event {
                    MediaControlEvent::Play => MediaControlPayload {
                        action: "play".into(),
                        position_ms: None,
                    },
                    MediaControlEvent::Pause => MediaControlPayload {
                        action: "pause".into(),
                        position_ms: None,
                    },
                    MediaControlEvent::Toggle => MediaControlPayload {
                        action: "toggle".into(),
                        position_ms: None,
                    },
                    MediaControlEvent::Next => MediaControlPayload {
                        action: "next".into(),
                        position_ms: None,
                    },
                    MediaControlEvent::Previous => MediaControlPayload {
                        action: "prev".into(),
                        position_ms: None,
                    },
                    MediaControlEvent::Stop => MediaControlPayload {
                        action: "stop".into(),
                        position_ms: None,
                    },
                    MediaControlEvent::Seek(dir) => MediaControlPayload {
                        action: match dir {
                            SeekDirection::Forward => "seek_fwd".into(),
                            SeekDirection::Backward => "seek_back".into(),
                        },
                        position_ms: Some(10_000),
                    },
                    MediaControlEvent::SeekBy(dir, dur) => MediaControlPayload {
                        action: match dir {
                            SeekDirection::Forward => "seek_fwd".into(),
                            SeekDirection::Backward => "seek_back".into(),
                        },
                        position_ms: Some(dur.as_millis() as u64),
                    },
                    MediaControlEvent::SetPosition(MediaPosition(dur)) => MediaControlPayload {
                        action: "seek_abs".into(),
                        position_ms: Some(dur.as_millis() as u64),
                    },
                    MediaControlEvent::Raise => {
                        show_main_window(&emit_handle);
                        return;
                    }
                    _ => return,
                };
                let _ = emit_handle.emit("media-control", payload);
            });

            let mut last_meta_sig = String::new();
            while let Ok(cmd) = rx.recv() {
                match cmd {
                    SmtcCommand::Shutdown => {
                        let _ = controls.detach();
                        break;
                    }
                    SmtcCommand::Update {
                        title,
                        artist,
                        album,
                        cover_url,
                        is_playing,
                        has_media,
                        position_ms,
                        duration_ms,
                    } => {
                        if !has_media {
                            let _ = controls.set_playback(MediaPlayback::Stopped);
                            last_meta_sig.clear();
                            continue;
                        }
                        let safe_cover = cover_url
                            .as_deref()
                            .filter(|u| u.starts_with("http://") || u.starts_with("https://"))
                            .map(str::to_string);
                        let meta_sig = format!(
                            "{}|{}|{}|{}|{}",
                            title,
                            artist,
                            album,
                            safe_cover.as_deref().unwrap_or(""),
                            duration_ms / 1000
                        );
                        if meta_sig != last_meta_sig {
                            let _ = controls.set_metadata(MediaMetadata {
                                title: if title.is_empty() { None } else { Some(title.as_str()) },
                                artist: if artist.is_empty() { None } else { Some(artist.as_str()) },
                                album: if album.is_empty() { None } else { Some(album.as_str()) },
                                cover_url: safe_cover.as_deref(),
                                duration: if duration_ms > 0 {
                                    Some(Duration::from_millis(duration_ms))
                                } else {
                                    None
                                },
                            });
                            last_meta_sig = meta_sig;
                        }
                        let pos = Some(MediaPosition(Duration::from_millis(position_ms)));
                        let playback = if is_playing {
                            MediaPlayback::Playing { progress: pos }
                        } else {
                            MediaPlayback::Paused { progress: pos }
                        };
                        let _ = controls.set_playback(playback);
                    }
                }
            }
        });

        Self {
            tx: Some(tx),
            enabled_flag,
        }
    }

    pub fn update_now_playing(
        &self,
        title: String,
        artist: String,
        album: String,
        cover_url: Option<String>,
        is_playing: bool,
        has_media: bool,
        position_ms: u64,
        duration_ms: u64,
    ) {
        if !self.enabled_flag.load(Ordering::Relaxed) {
            return;
        }
        if let Some(ref tx) = self.tx {
            let _ = tx.send(SmtcCommand::Update {
                title,
                artist,
                album,
                cover_url,
                is_playing,
                has_media,
                position_ms,
                duration_ms,
            });
        }
    }

    pub fn shutdown(&self) {
        if let Some(ref tx) = self.tx {
            let _ = tx.send(SmtcCommand::Shutdown);
        }
    }
}

pub fn show_main_window(app: &AppHandle) {
    if let Some(win) = app.get_webview_window("main") {
        let _ = win.unminimize();
        let _ = win.show();
        let _ = win.set_focus();
    }
}

const SINGLE_INSTANCE_PING: &[u8] = b"YT_DOWNLOADER_SHOW\n";

fn single_instance_port_file() -> std::path::PathBuf {
    let custom = std::env::var("WEBVIEW2_USER_DATA_FOLDER").unwrap_or_default();
    if custom.trim().is_empty() {
        std::env::temp_dir().join("yt-downloader-instance.port")
    } else {
        // Stable FNV-1a hash keeps isolated WebView2 profiles from colliding with the main instance.
        let mut h: u64 = 0xcbf29ce484222325;
        for b in custom.as_bytes() {
            h ^= *b as u64;
            h = h.wrapping_mul(0x100000001b3);
        }
        std::env::temp_dir().join(format!("yt-downloader-instance-{h:016x}.port"))
    }
}

/// Attempts to wake an already-running v1.1.0+ instance (for example one hidden in the system tray).
/// Returns `true` if the existing instance acknowledged the wake request so this process can exit.
pub fn try_wake_existing_instance() -> bool {
    use std::io::{Read, Write};
    use std::net::{SocketAddr, TcpStream};
    use std::time::Duration;

    let port_file = single_instance_port_file();
    let Ok(raw) = std::fs::read_to_string(&port_file) else {
        return false;
    };
    let Ok(port) = raw.trim().parse::<u16>() else {
        return false;
    };
    if port == 0 {
        return false;
    }
    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_millis(200)) else {
        return false;
    };
    let _ = stream.set_read_timeout(Some(Duration::from_millis(250)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(250)));
    if stream.write_all(SINGLE_INSTANCE_PING).is_err() {
        return false;
    }
    let mut ack = [0u8; 8];
    matches!(stream.read(&mut ack), Ok(n) if n >= 2 && &ack[..2] == b"OK")
}

fn spawn_single_instance_listener(app_handle: AppHandle) {
    use std::io::{Read, Write};
    use std::net::TcpListener;

    let Ok(listener) = TcpListener::bind("127.0.0.1:0") else {
        return;
    };
    let Ok(addr) = listener.local_addr() else {
        return;
    };
    let port_file = single_instance_port_file();
    let _ = std::fs::write(&port_file, addr.port().to_string());

    std::thread::spawn(move || {
        for incoming in listener.incoming() {
            let Ok(mut stream) = incoming else {
                break;
            };
            let _ = stream.set_read_timeout(Some(std::time::Duration::from_millis(250)));
            let mut buf = [0u8; 64];
            if let Ok(n) = stream.read(&mut buf) {
                if buf[..n].starts_with(b"YT_DOWNLOADER_SHOW") {
                    show_main_window(&app_handle);
                    let _ = stream.write_all(b"OK\n");
                }
            }
        }
    });
}

pub fn setup_tray_and_close_handler(
    app: &tauri::App,
    minimize_to_tray: Arc<AtomicBool>,
    exit_requested: Arc<AtomicBool>,
    media_bridge: MediaControlsBridge,
) -> Result<(), Box<dyn std::error::Error>> {
    let handle = app.handle();
    let open_item = MenuItem::with_id(handle, "tray_open", "Открыть YT Downloader", true, None::<&str>)?;
    let toggle_item = MenuItem::with_id(handle, "tray_toggle", "Воспроизвести / Пауза", true, None::<&str>)?;
    let next_item = MenuItem::with_id(handle, "tray_next", "Следующий трек", true, None::<&str>)?;
    let prev_item = MenuItem::with_id(handle, "tray_prev", "Предыдущий трек", true, None::<&str>)?;
    let sep = PredefinedMenuItem::separator(handle)?;
    let quit_item = MenuItem::with_id(handle, "tray_quit", "Выход", true, None::<&str>)?;

    let menu = Menu::with_items(
        handle,
        &[&open_item, &sep, &toggle_item, &next_item, &prev_item, &sep, &quit_item],
    )?;

    let mut builder = TrayIconBuilder::with_id("main-tray")
        .menu(&menu)
        .tooltip("YT Downloader")
        .show_menu_on_left_click(false);
    if let Some(icon) = app.default_window_icon() {
        builder = builder.icon(icon.clone());
    }

    let exit_flag_for_menu = exit_requested.clone();
    let bridge_for_menu = media_bridge.clone();
    builder
        .on_menu_event(move |app_h, event| match event.id().as_ref() {
            "tray_open" => show_main_window(app_h),
            "tray_toggle" => {
                let _ = app_h.emit(
                    "media-control",
                    MediaControlPayload {
                        action: "toggle".into(),
                        position_ms: None,
                    },
                );
            }
            "tray_next" => {
                let _ = app_h.emit(
                    "media-control",
                    MediaControlPayload {
                        action: "next".into(),
                        position_ms: None,
                    },
                );
            }
            "tray_prev" => {
                let _ = app_h.emit(
                    "media-control",
                    MediaControlPayload {
                        action: "prev".into(),
                        position_ms: None,
                    },
                );
            }
            "tray_quit" => {
                exit_flag_for_menu.store(true, Ordering::SeqCst);
                let _ = std::fs::remove_file(single_instance_port_file());
                bridge_for_menu.shutdown();
                app_h.exit(0);
            }
            _ => {}
        })
        .on_tray_icon_event(|tray, event| {
            if let TrayIconEvent::Click {
                button: MouseButton::Left,
                button_state: MouseButtonState::Up,
                ..
            } = event
            {
                show_main_window(tray.app_handle());
            }
        })
        .build(app)?;

    if let Some(win) = app.get_webview_window("main") {
        let win_clone = win.clone();
        let min_flag = minimize_to_tray;
        let exit_flag = exit_requested;
        win.on_window_event(move |ev| {
            if let WindowEvent::CloseRequested { api, .. } = ev {
                if min_flag.load(Ordering::Relaxed) && !exit_flag.load(Ordering::SeqCst) {
                    api.prevent_close();
                    let _ = win_clone.hide();
                } else {
                    let _ = std::fs::remove_file(single_instance_port_file());
                    media_bridge.shutdown();
                }
            }
        });
    }

    spawn_single_instance_listener(app.handle().clone());

    Ok(())
}
