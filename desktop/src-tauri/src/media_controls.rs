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
    last_sent_media: Arc<AtomicBool>,
}

impl MediaControlsBridge {
    pub fn disabled(enabled_flag: Arc<AtomicBool>) -> Self {
        Self {
            tx: None,
            enabled_flag,
            last_sent_media: Arc::new(AtomicBool::new(false)),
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
            last_sent_media: Arc::new(AtomicBool::new(false)),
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
            if self.last_sent_media.swap(false, Ordering::SeqCst) {
                if let Some(ref tx) = self.tx {
                    let _ = tx.send(SmtcCommand::Update {
                        title: String::new(),
                        artist: String::new(),
                        album: String::new(),
                        cover_url: None,
                        is_playing: false,
                        has_media: false,
                        position_ms: 0,
                        duration_ms: 0,
                    });
                }
            }
            return;
        }
        self.last_sent_media.store(has_media, Ordering::SeqCst);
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
#[allow(dead_code)]
const _SINGLE_INSTANCE_PING_COMPAT: &[u8] = SINGLE_INSTANCE_PING;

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

static OWN_LISTENER_PORT: std::sync::atomic::AtomicU16 = std::sync::atomic::AtomicU16::new(0);

pub fn remove_single_instance_port_file() {
    let port_file = single_instance_port_file();
    let own_port = OWN_LISTENER_PORT.load(Ordering::Relaxed);
    if own_port != 0 {
        if let Ok(raw) = std::fs::read_to_string(&port_file) {
            if let Some(info) = parse_port_file_content(&raw) {
                if info.port != own_port {
                    return;
                }
            }
        }
    }
    let _ = std::fs::remove_file(port_file);
}

fn current_instance_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

fn current_instance_exe() -> String {
    std::env::current_exe()
        .ok()
        .and_then(|p| std::fs::canonicalize(&p).ok().or(Some(p)))
        .map(|p| {
            p.to_string_lossy()
                .replace(['\r', '\n', '|'], "_")
                .to_ascii_lowercase()
        })
        .unwrap_or_default()
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct PortFileInfo {
    port: u16,
    version: Option<String>,
    exe: Option<String>,
    token: Option<String>,
}

fn parse_port_file_content(raw: &str) -> Option<PortFileInfo> {
    let mut lines = raw.lines();
    let port = lines.next()?.trim().parse::<u16>().ok()?;
    if port == 0 {
        return None;
    }
    let version = lines
        .next()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    let exe = lines
        .next()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(|s| s.to_lowercase());
    let token = lines
        .next()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    Some(PortFileInfo {
        port,
        version,
        exe,
        token,
    })
}

fn read_ipc_line(stream: &mut std::net::TcpStream, max_bytes: usize) -> Option<String> {
    use std::io::Read;
    let mut out = Vec::with_capacity(256);
    let mut chunk = [0u8; 256];
    while out.len() < max_bytes {
        let to_read = chunk.len().min(max_bytes - out.len());
        match stream.read(&mut chunk[..to_read]) {
            Ok(0) => break,
            Ok(n) => {
                if let Some(pos) = chunk[..n].iter().position(|&b| b == b'\n') {
                    out.extend_from_slice(&chunk[..pos]);
                    break;
                }
                out.extend_from_slice(&chunk[..n]);
            }
            Err(_) => {
                if out.is_empty() {
                    return None;
                }
                break;
            }
        }
    }
    if out.is_empty() {
        return None;
    }
    Some(String::from_utf8_lossy(&out).into_owned())
}

fn parse_handshake_show_request(req: &str) -> Option<(Option<&str>, Option<&str>)> {
    let line = req.trim();
    if line == "YT_DOWNLOADER_SHOW" {
        return Some((None, None));
    }
    let rest = line.strip_prefix("YT_DOWNLOADER_SHOW|")?;
    let mut parts = rest.splitn(2, '|');
    let ver = parts.next().map(str::trim).filter(|s| !s.is_empty());
    let exe = parts.next().map(str::trim).filter(|s| !s.is_empty());
    Some((ver, exe))
}

fn is_matching_instance(
    remote_ver: Option<&str>,
    remote_exe: Option<&str>,
    local_ver: &str,
    local_exe: &str,
) -> bool {
    let Some(v) = remote_ver else {
        return false;
    };
    if v.trim() != local_ver.trim() {
        return false;
    }
    if let Some(e) = remote_exe {
        if !e.is_empty() && !local_exe.is_empty() && !e.eq_ignore_ascii_case(local_exe) {
            return false;
        }
    }
    true
}

fn send_quit_to_instance(port: u16, token: Option<&str>) -> bool {
    use std::io::{Read, Write};
    use std::net::{SocketAddr, TcpStream};
    use std::time::Duration;

    let addr = SocketAddr::from(([127, 0, 0, 1], port));
    let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_millis(250)) else {
        return false;
    };
    let _ = stream.set_read_timeout(Some(Duration::from_millis(400)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(250)));
    let cmd = match token.filter(|t| !t.is_empty()) {
        Some(t) => format!("YT_DOWNLOADER_QUIT|{t}\n"),
        None => "YT_DOWNLOADER_QUIT\n".to_string(),
    };
    if stream.write_all(cmd.as_bytes()).is_err() {
        return false;
    }
    let mut buf = [0u8; 32];
    matches!(stream.read(&mut buf), Ok(n) if buf[..n].starts_with(b"BYE"))
}

/// Attempts to wake an already-running instance only if it matches this binary's version and path.
/// If a different/older version holds the single-instance port (e.g. a stale tray process), requests
/// clean shutdown when supported and lets this newer instance start instead of silently yielding.
pub fn try_wake_existing_instance() -> bool {
    use std::io::Write;
    use std::net::{SocketAddr, TcpStream};
    use std::time::Duration;

    let port_file = single_instance_port_file();
    let Ok(raw) = std::fs::read_to_string(&port_file) else {
        return false;
    };
    let Some(info) = parse_port_file_content(&raw) else {
        return false;
    };
    let my_ver = current_instance_version();
    let my_exe = current_instance_exe();

    // If the port file explicitly names a different version/executable, take over cleanly instead
    // of waking the stale UI (which could lack newer IPC commands).
    if info.version.is_some()
        && !is_matching_instance(info.version.as_deref(), info.exe.as_deref(), my_ver, &my_exe)
    {
        if send_quit_to_instance(info.port, info.token.as_deref()) {
            std::thread::sleep(Duration::from_millis(350));
        }
        let _ = std::fs::remove_file(&port_file);
        return false;
    }

    let addr = SocketAddr::from(([127, 0, 0, 1], info.port));
    let Ok(mut stream) = TcpStream::connect_timeout(&addr, Duration::from_millis(250)) else {
        let _ = std::fs::remove_file(&port_file);
        return false;
    };
    let _ = stream.set_read_timeout(Some(Duration::from_millis(300)));
    let _ = stream.set_write_timeout(Some(Duration::from_millis(250)));
    let ping = format!("YT_DOWNLOADER_SHOW|{my_ver}|{my_exe}\n");
    if stream.write_all(ping.as_bytes()).is_err() {
        return false;
    }
    let Some(reply) = read_ipc_line(&mut stream, 8192) else {
        return false;
    };
    let reply_trim = reply.trim();
    if let Some(rest) = reply_trim.strip_prefix("OK|") {
        let mut parts = rest.splitn(2, '|');
        let r_ver = parts.next().map(str::trim);
        let r_exe = parts.next().map(str::trim);
        if is_matching_instance(r_ver, r_exe, my_ver, &my_exe) {
            return true;
        }
    }
    // Legacy instances (<1.3.3) reply bare "OK" without version info, and mismatched instances reply "MISMATCH".
    // Never exit a newer binary to yield to an unverified or older tray process.
    if reply_trim == "MISMATCH" && send_quit_to_instance(info.port, info.token.as_deref()) {
        std::thread::sleep(Duration::from_millis(350));
    }
    false
}

fn spawn_single_instance_listener(
    app_handle: AppHandle,
    exit_requested: Arc<AtomicBool>,
    media_bridge: MediaControlsBridge,
    on_exit_cleanup: Arc<dyn Fn() + Send + Sync>,
) {
    use std::io::Write;
    use std::net::TcpListener;

    let Ok(listener) = TcpListener::bind("127.0.0.1:0") else {
        return;
    };
    let Ok(addr) = listener.local_addr() else {
        return;
    };
    OWN_LISTENER_PORT.store(addr.port(), Ordering::Relaxed);
    let my_ver = current_instance_version();
    let my_exe = current_instance_exe();
    let auth_token = uuid::Uuid::new_v4().simple().to_string();
    let port_file = single_instance_port_file();
    let _ = std::fs::write(
        &port_file,
        format!("{}\n{my_ver}\n{my_exe}\n{auth_token}\n", addr.port()),
    );

    std::thread::spawn(move || {
        for incoming in listener.incoming() {
            let Ok(mut stream) = incoming else {
                break;
            };
            let _ = stream.set_read_timeout(Some(std::time::Duration::from_millis(300)));
            if let Some(req) = read_ipc_line(&mut stream, 8192) {
                let req_trim = req.trim();
                let quit_authorized = req_trim
                    .strip_prefix("YT_DOWNLOADER_QUIT|")
                    .map(|t| t.trim() == auth_token)
                    .unwrap_or(false);
                if quit_authorized {
                    exit_requested.store(true, Ordering::SeqCst);
                    on_exit_cleanup();
                    remove_single_instance_port_file();
                    media_bridge.shutdown();
                    let _ = stream.write_all(b"BYE\n");
                    app_handle.exit(0);
                    break;
                }
                if req_trim == "YT_DOWNLOADER_QUIT" {
                    let _ = stream.write_all(b"DENIED\n");
                    continue;
                }
                if let Some((r_ver, r_exe)) = parse_handshake_show_request(req_trim) {
                    let allow = r_ver.is_some()
                        && is_matching_instance(r_ver, r_exe, my_ver, &my_exe);
                    if allow {
                        show_main_window(&app_handle);
                        let resp = format!("OK|{my_ver}|{my_exe}\n");
                        let _ = stream.write_all(resp.as_bytes());
                    } else {
                        let _ = stream.write_all(b"MISMATCH\n");
                    }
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
    on_exit_cleanup: Arc<dyn Fn() + Send + Sync>,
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
    let cleanup_for_menu = on_exit_cleanup.clone();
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
                cleanup_for_menu();
                remove_single_instance_port_file();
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
        .build(app)
        .map(|_| ())
        .unwrap_or_else(|e| {
            eprintln!("[TRAY WARN] failed to build tray icon: {e}");
        });

    let exit_flag_for_listener = exit_requested.clone();
    let bridge_for_listener = media_bridge.clone();
    let cleanup_for_close = on_exit_cleanup.clone();
    let cleanup_for_listener = on_exit_cleanup;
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
                    cleanup_for_close();
                    remove_single_instance_port_file();
                    media_bridge.shutdown();
                }
            }
        });
    }

    spawn_single_instance_listener(
        app.handle().clone(),
        exit_flag_for_listener,
        bridge_for_listener,
        cleanup_for_listener,
    );

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn port_file_and_instance_matching_reject_legacy_and_stale_processes() {
        let full = parse_port_file_content("49123\n1.3.2\nC:\\Apps\\YT Downloader.exe\n").unwrap();
        assert_eq!(full.port, 49123);
        assert_eq!(full.version.as_deref(), Some("1.3.2"));
        assert_eq!(
            full.exe.as_deref().map(str::to_ascii_lowercase).as_deref(),
            Some("c:\\apps\\yt downloader.exe")
        );

        let legacy = parse_port_file_content("49123").unwrap();
        assert_eq!(legacy.port, 49123);
        assert!(legacy.version.is_none());
        assert!(legacy.exe.is_none());

        assert!(parse_port_file_content("0\n1.3.2").is_none());

        assert!(is_matching_instance(
            Some("1.3.2"),
            Some("c:\\apps\\yt downloader.exe"),
            "1.3.2",
            "C:\\Apps\\YT Downloader.exe",
        ));
        assert!(!is_matching_instance(
            None,
            None,
            "1.3.2",
            "C:\\Apps\\YT Downloader.exe",
        ));
        assert!(!is_matching_instance(
            Some("1.3.1"),
            Some("C:\\Apps\\YT Downloader.exe"),
            "1.3.2",
            "C:\\Apps\\YT Downloader.exe",
        ));
        assert!(!is_matching_instance(
            Some("1.3.2"),
            Some("D:\\Old\\yt.exe"),
            "1.3.2",
            "C:\\Apps\\YT Downloader.exe",
        ));

        let with_tok = parse_port_file_content("49123\n1.3.6\nC:\\Apps\\YT.exe\nabcdef123456\n").unwrap();
        assert_eq!(with_tok.token.as_deref(), Some("abcdef123456"));
    }

    #[test]
    fn ipc_line_reader_handles_long_cyrillic_paths_over_512_bytes() {
        use std::io::Write;
        use std::net::{TcpListener, TcpStream};
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let long_path = "C:\\".to_string() + &"папка/".repeat(60) + "YT.Downloader.exe";
        assert!(long_path.len() > 512);
        let expected = format!("YT_DOWNLOADER_SHOW|1.3.6|{long_path}");
        let sent = format!("{expected}\n");
        let t = std::thread::spawn(move || {
            let mut s = TcpStream::connect(addr).unwrap();
            s.write_all(sent.as_bytes()).unwrap();
        });
        let (mut srv_s, _) = listener.accept().unwrap();
        let got = read_ipc_line(&mut srv_s, 8192).unwrap();
        t.join().unwrap();
        assert_eq!(got, expected);
    }
}
