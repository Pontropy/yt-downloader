use serde::Serialize;
use std::env;
use std::fs::{self, File};
use std::io::Cursor;
use std::path::{Path, PathBuf};
use tar::Archive;
use tokio::io::AsyncReadExt;
use xz2::read::XzDecoder;

#[cfg(has_embedded_bundle)]
const EMBEDDED_BUNDLE: Option<&[u8]> = Some(include_bytes!(concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/../assets/runtime_bundle.tar.xz"
)));

#[cfg(not(has_embedded_bundle))]
const EMBEDDED_BUNDLE: Option<&[u8]> = None;

const SENTINEL_FILENAME: &str = ".bundle_version";
#[cfg(target_os = "windows")]
const YTDLP_FILENAME: &str = "yt-dlp.exe";
#[cfg(not(target_os = "windows"))]
const YTDLP_FILENAME: &str = "yt-dlp";
#[cfg(target_os = "windows")]
const REQUIRED_EXECUTABLES: &[&str] = &["yt-dlp.exe", "ffmpeg.exe", "ffprobe.exe"];
#[cfg(not(target_os = "windows"))]
const REQUIRED_EXECUTABLES: &[&str] = &["yt-dlp", "ffmpeg", "ffprobe"];

fn read_ytdlp_version_sync(bin_path: &Path) -> Option<String> {
    if !bin_path.is_file() {
        return None;
    }
    let mut cmd = std::process::Command::new(bin_path);
    configure_hidden_std_command(&mut cmd);
    cmd.arg("--version");
    let out = cmd.output().ok()?;
    if !out.status.success() {
        return None;
    }
    let ver = String::from_utf8_lossy(&out.stdout).trim().to_string();
    if ver.is_empty() { None } else { Some(ver) }
}

#[derive(Debug, Clone, Serialize)]
pub struct DependencyStatus {
    pub yt_dlp_path: Option<String>,
    pub ffmpeg_path: Option<String>,
    pub ffprobe_path: Option<String>,
    pub js_runtime: Option<String>,
    pub ok: bool,
    #[serde(default)]
    pub bundle_error: Option<String>,
}

#[derive(Debug, Clone, Default)]
struct RuntimeBundleState {
    bundle_checked: bool,
    bundle_required: bool,
    bundle_ok: bool,
    error: Option<String>,
}

static RUNTIME_BUNDLE_STATE: std::sync::OnceLock<std::sync::RwLock<RuntimeBundleState>> =
    std::sync::OnceLock::new();

fn runtime_bundle_lock() -> &'static std::sync::RwLock<RuntimeBundleState> {
    RUNTIME_BUNDLE_STATE.get_or_init(|| std::sync::RwLock::new(RuntimeBundleState::default()))
}

fn current_runtime_bundle_state() -> RuntimeBundleState {
    runtime_bundle_lock()
        .read()
        .map(|g| g.clone())
        .unwrap_or_default()
}

fn has_incomplete_bundle_dir(bin_dir: &Path, expected_ver: &str) -> bool {
    if !bin_dir.is_dir() || is_extracted_complete(bin_dir, expected_ver) {
        return false;
    }
    let js = if cfg!(windows) { "qjs.exe" } else { "qjs" };
    bin_dir.join(SENTINEL_FILENAME).exists()
        || bin_dir.join(".runtime-files.json").exists()
        || REQUIRED_EXECUTABLES
            .iter()
            .copied()
            .chain(std::iter::once(js))
            .any(|name| bin_dir.join(name).exists())
}

pub fn bundled_runtime_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        let local_app = env::var_os("LOCALAPPDATA")
            .map(PathBuf::from)
            .or_else(dirs::data_local_dir)
            .unwrap_or_else(|| PathBuf::from("."));
        local_app.join("YT Downloader").join("bin")
    }
    #[cfg(not(target_os = "windows"))]
    {
        dirs::data_local_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join("yt-downloader")
            .join("bin")
    }
}

pub fn prepend_dir_to_path(bin_dir: &Path) {
    let target = bin_dir.to_string_lossy().to_string();
    if target.is_empty() {
        return;
    }
    let current = env::var_os("PATH").unwrap_or_default();
    let mut new_paths = vec![bin_dir.to_path_buf()];
    let target_low = target.to_ascii_lowercase();
    for p in env::split_paths(&current) {
        if p.to_string_lossy().to_ascii_lowercase() != target_low {
            new_paths.push(p);
        }
    }
    if let Ok(joined) = env::join_paths(new_paths) {
        env::set_var("PATH", joined);
    }
}

fn is_extracted_complete(bin_dir: &Path, expected_ver: &str) -> bool {
    let sentinel = bin_dir.join(SENTINEL_FILENAME);
    let Ok(text) = fs::read_to_string(&sentinel) else {
        return false;
    };
    if text.trim() != expected_ver {
        return false;
    }
    let Ok(data) = fs::read(bin_dir.join(".runtime-files.json")) else { return false };
    let Ok(files) = serde_json::from_slice::<std::collections::BTreeMap<String, u64>>(&data) else { return false };
    let js = if cfg!(windows) { "qjs.exe" } else { "qjs" };
    REQUIRED_EXECUTABLES.iter().copied().chain(std::iter::once(js)).all(|name| files.contains_key(name))
        && files.iter().all(|(name, size)| {
            Path::new(name).file_name() == Some(std::ffi::OsStr::new(name))
                && fs::metadata(bin_dir.join(name)).is_ok_and(|m| m.is_file() && m.len() > 0 &&
                    (m.len() == *size || name == YTDLP_FILENAME))
        })
}

fn find_external_archive() -> Option<PathBuf> {
    if let Ok(exe) = env::current_exe() {
        if let Some(dir) = exe.parent() {
            let p1 = dir.join("assets").join("runtime_bundle.tar.xz");
            if p1.is_file() {
                return Some(p1);
            }
            let p2 = dir.join("runtime_bundle.tar.xz");
            if p2.is_file() {
                return Some(p2);
            }
        }
    }
    let repo_candidate = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("..")
        .join("assets")
        .join("runtime_bundle.tar.xz");
    if repo_candidate.is_file() {
        return Some(repo_candidate);
    }
    None
}

fn extract_tar_xz_bytes<R: std::io::Read>(
    reader: R,
    target_dir: &Path,
    version: &str,
) -> Result<(), String> {
    let parent = target_dir
        .parent()
        .ok_or_else(|| "Invalid runtime target directory".to_string())?;
    fs::create_dir_all(parent).map_err(|e| format!("Failed creating runtime parent dir: {e}"))?;

    let stage_dir = parent.join(format!(".bin_stage_{}", &uuid::Uuid::new_v4().to_string()[..8]));
    fs::create_dir_all(&stage_dir).map_err(|e| format!("Failed creating staging dir: {e}"))?;

    let res = (|| -> Result<(), String> {
        let xz = XzDecoder::new(reader);
        let mut archive = Archive::new(xz);
        let entries = archive
            .entries()
            .map_err(|e| format!("Corrupt runtime tar.xz header: {e}"))?;
        let mut files = std::collections::BTreeMap::new();
        for entry in entries {
            let mut entry = entry.map_err(|e| format!("Corrupt tar entry: {e}"))?;
            if !entry.header().entry_type().is_file() {
                continue;
            }
            let path = entry.path().map_err(|e| e.to_string())?;
            let Some(name) = path.file_name() else {
                continue;
            };
            let dest = stage_dir.join(name);
            files.insert(name.to_string_lossy().to_string(), entry.size());
            let mut out = File::create(&dest).map_err(|e| format!("Write error {}: {e}", dest.display()))?;
            std::io::copy(&mut entry, &mut out)
                .map_err(|e| format!("Extract error {}: {e}", dest.display()))?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::PermissionsExt;
                let _ = fs::set_permissions(&dest, fs::Permissions::from_mode(0o755));
            }
        }
        fs::write(stage_dir.join(".runtime-files.json"), serde_json::to_vec(&files).map_err(|e| e.to_string())?)
            .map_err(|e| e.to_string())?;
        fs::write(stage_dir.join(SENTINEL_FILENAME), format!("{version}\n"))
            .map_err(|e| format!("Failed writing version sentinel: {e}"))?;

        if !is_extracted_complete(&stage_dir, version) {
            return Err("Неполный комплект встроенных инструментов".into());
        }
        if target_dir.exists() {
            fs::create_dir_all(target_dir).map_err(|e| e.to_string())?;
            let existing_ytdlp = read_ytdlp_version_sync(&target_dir.join(YTDLP_FILENAME));
            let staged_ytdlp = read_ytdlp_version_sync(&stage_dir.join(YTDLP_FILENAME));
            let keep_existing_ytdlp = match (existing_ytdlp, staged_ytdlp) {
                (Some(ex), Some(st)) => ex.as_str() > st.as_str(),
                (Some(_), None) => true,
                _ => false,
            };
            let mut copy_failed = false;
            let mut sentinel_src: Option<PathBuf> = None;
            for item in fs::read_dir(&stage_dir).map_err(|e| e.to_string())? {
                let item = item.map_err(|e| e.to_string())?;
                let fname = item.file_name();
                if fname == std::ffi::OsStr::new(SENTINEL_FILENAME) {
                    sentinel_src = Some(item.path());
                    continue;
                }
                if fname == std::ffi::OsStr::new(YTDLP_FILENAME)
                    && keep_existing_ytdlp
                    && target_dir.join(&fname).is_file()
                {
                    continue;
                }
                let dst = target_dir.join(&fname);
                let _ = fs::remove_file(&dst);
                if let Err(copy_err) = fs::copy(item.path(), &dst) {
                    copy_failed = true;
                    if !dst.exists() {
                        let _ = fs::remove_dir_all(&stage_dir);
                        return Err(copy_err.to_string());
                    }
                    eprintln!("Runtime binary update skipped while locked ({}): {copy_err}", dst.display());
                }
            }
            if !copy_failed {
                if let Some(s_src) = sentinel_src {
                    let _ = fs::copy(s_src, target_dir.join(SENTINEL_FILENAME));
                }
            }
            let _ = fs::remove_dir_all(&stage_dir);
            if copy_failed {
                return Err("Не удалось обновить часть встроенных утилит (файлы заняты); повтор при следующем запуске.".into());
            }
            Ok::<(), String>(())
        } else {
            fs::rename(&stage_dir, target_dir).or_else(|_| {
                fs::create_dir_all(target_dir).map_err(|e| e.to_string())?;
                let mut sentinel_src: Option<PathBuf> = None;
                for item in fs::read_dir(&stage_dir).map_err(|e| e.to_string())? {
                    let item = item.map_err(|e| e.to_string())?;
                    let fname = item.file_name();
                    if fname == std::ffi::OsStr::new(SENTINEL_FILENAME) {
                        sentinel_src = Some(item.path());
                        continue;
                    }
                    let dst = target_dir.join(&fname);
                    let _ = fs::remove_file(&dst);
                    fs::copy(item.path(), &dst).map_err(|e| e.to_string())?;
                }
                if let Some(s_src) = sentinel_src {
                    let dst = target_dir.join(SENTINEL_FILENAME);
                    let _ = fs::remove_file(&dst);
                    fs::copy(s_src, &dst).map_err(|e| e.to_string())?;
                }
                let _ = fs::remove_dir_all(&stage_dir);
                Ok::<(), String>(())
            })
        }?;
        Ok(())
    })();

    if res.is_err() {
        let _ = fs::remove_dir_all(&stage_dir);
    }
    res
}

fn ensure_bundled_runtime_tools_in(
    target: &Path,
    expected_ver: &str,
    embedded: Option<&[u8]>,
    external: Option<&Path>,
) -> (RuntimeBundleState, Result<PathBuf, String>) {
    if is_extracted_complete(target, expected_ver) {
        return (
            RuntimeBundleState {
                bundle_checked: true,
                bundle_required: true,
                bundle_ok: true,
                error: None,
            },
            Ok(target.to_path_buf()),
        );
    }

    if let Some(bytes) = embedded {
        let extract_res = extract_tar_xz_bytes(Cursor::new(bytes), target, expected_ver);
        return match extract_res {
            Ok(()) if is_extracted_complete(target, expected_ver) => (
                RuntimeBundleState {
                    bundle_checked: true,
                    bundle_required: true,
                    bundle_ok: true,
                    error: None,
                },
                Ok(target.to_path_buf()),
            ),
            Ok(()) => {
                let msg = "Комплект встроенных инструментов неполный после распаковки.".to_string();
                (
                    RuntimeBundleState {
                        bundle_checked: true,
                        bundle_required: true,
                        bundle_ok: false,
                        error: Some(msg.clone()),
                    },
                    Err(msg),
                )
            }
            Err(e) => {
                let msg = format!("Не удалось восстановить комплект встроенных инструментов: {e}");
                (
                    RuntimeBundleState {
                        bundle_checked: true,
                        bundle_required: true,
                        bundle_ok: false,
                        error: Some(msg.clone()),
                    },
                    Err(msg),
                )
            }
        };
    }

    if let Some(ext_path) = external {
        let extract_res = File::open(ext_path)
            .map_err(|e| format!("Не удалось открыть архив инструментов: {e}"))
            .and_then(|file| extract_tar_xz_bytes(file, target, expected_ver));
        return match extract_res {
            Ok(()) if is_extracted_complete(target, expected_ver) => (
                RuntimeBundleState {
                    bundle_checked: true,
                    bundle_required: true,
                    bundle_ok: true,
                    error: None,
                },
                Ok(target.to_path_buf()),
            ),
            Ok(()) => {
                let msg = "Комплект встроенных инструментов неполный после распаковки.".to_string();
                (
                    RuntimeBundleState {
                        bundle_checked: true,
                        bundle_required: true,
                        bundle_ok: false,
                        error: Some(msg.clone()),
                    },
                    Err(msg),
                )
            }
            Err(e) => {
                let msg = format!("Не удалось восстановить комплект встроенных инструментов: {e}");
                (
                    RuntimeBundleState {
                        bundle_checked: true,
                        bundle_required: true,
                        bundle_ok: false,
                        error: Some(msg.clone()),
                    },
                    Err(msg),
                )
            }
        };
    }

    if has_incomplete_bundle_dir(target, expected_ver) {
        let msg = "Комплект встроенных инструментов повреждён или неполный; архив для восстановления не найден.".to_string();
        return (
            RuntimeBundleState {
                bundle_checked: true,
                bundle_required: true,
                bundle_ok: false,
                error: Some(msg.clone()),
            },
            Err(msg),
        );
    }

    (
        RuntimeBundleState {
            bundle_checked: true,
            bundle_required: false,
            bundle_ok: true,
            error: None,
        },
        Ok(target.to_path_buf()),
    )
}

pub fn ensure_bundled_runtime_tools() -> Result<PathBuf, String> {
    let target = bundled_runtime_dir();
    let expected_ver = env!("CARGO_PKG_VERSION");
    let external = find_external_archive();
    let (state, result) = ensure_bundled_runtime_tools_in(
        &target,
        expected_ver,
        EMBEDDED_BUNDLE,
        external.as_deref(),
    );
    if let Ok(mut g) = runtime_bundle_lock().write() {
        *g = state.clone();
    }
    if result.is_ok() && state.bundle_ok && is_extracted_complete(&target, expected_ver) {
        prepend_dir_to_path(&target);
    }
    result
}

fn find_in_path_or_bundle(exe_name: &str) -> Option<String> {
    let bundled = bundled_runtime_dir();
    let state = current_runtime_bundle_state();
    let bundle_healthy = !(state.bundle_checked && state.bundle_required && !state.bundle_ok)
        && !has_incomplete_bundle_dir(&bundled, env!("CARGO_PKG_VERSION"));
    if bundle_healthy {
        let cand = bundled.join(exe_name);
        if cand.is_file() {
            return Some(cand.to_string_lossy().to_string());
        }
    }
    if let Some(paths) = env::var_os("PATH") {
        let bundled_low = bundled.to_string_lossy().to_ascii_lowercase();
        for dir in env::split_paths(&paths) {
            if !bundle_healthy && dir.to_string_lossy().to_ascii_lowercase() == bundled_low {
                continue;
            }
            let candidate = dir.join(exe_name);
            if candidate.is_file() {
                return Some(candidate.to_string_lossy().to_string());
            }
        }
    }
    None
}

pub fn find_ytdlp_bin() -> String {
    #[cfg(target_os = "windows")]
    let name = "yt-dlp.exe";
    #[cfg(not(target_os = "windows"))]
    let name = "yt-dlp";
    find_in_path_or_bundle(name).unwrap_or_else(|| name.to_string())
}

pub fn find_ffmpeg_bin() -> Option<String> {
    #[cfg(target_os = "windows")]
    let name = "ffmpeg.exe";
    #[cfg(not(target_os = "windows"))]
    let name = "ffmpeg";
    find_in_path_or_bundle(name)
}

pub fn find_ffprobe_bin() -> Option<String> {
    #[cfg(target_os = "windows")]
    let name = "ffprobe.exe";
    #[cfg(not(target_os = "windows"))]
    let name = "ffprobe";
    find_in_path_or_bundle(name)
}

pub fn find_js_runtime() -> Option<(String, String)> {
    let bundled = bundled_runtime_dir();
    let state = current_runtime_bundle_state();
    let bundle_healthy = !(state.bundle_checked && state.bundle_required && !state.bundle_ok)
        && !has_incomplete_bundle_dir(&bundled, env!("CARGO_PKG_VERSION"));
    if bundle_healthy {
        let qjs_bundled = bundled.join("qjs.exe");
        if qjs_bundled.is_file() {
            return Some(("quickjs".into(), qjs_bundled.to_string_lossy().to_string()));
        }
    }
    let candidates: &[(&str, &str)] = &[
        ("quickjs", "qjs.exe"),
        ("quickjs", "qjs"),
        ("deno", "deno.exe"),
        ("deno", "deno"),
        ("node", "node.exe"),
        ("node", "node"),
        ("bun", "bun.exe"),
        ("bun", "bun"),
    ];
    for (kind, bin) in candidates {
        if let Some(found) = find_in_path_or_bundle(bin) {
            return Some(((*kind).into(), found));
        }
    }
    None
}

fn check_dependencies_in(
    bin_dir: &Path,
    expected_ver: &str,
    state: &RuntimeBundleState,
) -> DependencyStatus {
    if state.bundle_checked && state.bundle_required && !state.bundle_ok {
        return DependencyStatus {
            yt_dlp_path: None,
            ffmpeg_path: None,
            ffprobe_path: None,
            js_runtime: None,
            ok: false,
            bundle_error: state
                .error
                .clone()
                .or_else(|| Some("Не удалось восстановить комплект встроенных инструментов.".into())),
        };
    }
    if has_incomplete_bundle_dir(bin_dir, expected_ver) {
        return DependencyStatus {
            yt_dlp_path: None,
            ffmpeg_path: None,
            ffprobe_path: None,
            js_runtime: None,
            ok: false,
            bundle_error: Some("Комплект встроенных инструментов повреждён или неполный.".into()),
        };
    }
    let yt_dlp_path = find_in_path_or_bundle(if cfg!(windows) { "yt-dlp.exe" } else { "yt-dlp" });
    let ffmpeg_path = find_ffmpeg_bin();
    let ffprobe_path = find_ffprobe_bin();
    let js_runtime = find_js_runtime().map(|(k, _)| k);
    let ok = yt_dlp_path.is_some() && ffmpeg_path.is_some() && ffprobe_path.is_some();
    DependencyStatus {
        yt_dlp_path,
        ffmpeg_path,
        ffprobe_path,
        js_runtime,
        ok,
        bundle_error: if ok {
            None
        } else {
            Some("Не найдены обязательные компоненты yt-dlp, ffmpeg или ffprobe.".into())
        },
    }
}

pub fn check_dependencies() -> DependencyStatus {
    check_dependencies_in(
        &bundled_runtime_dir(),
        env!("CARGO_PKG_VERSION"),
        &current_runtime_bundle_state(),
    )
}

#[allow(dead_code)]
pub fn configure_hidden_std_command(cmd: &mut std::process::Command) {
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    cmd.stdin(std::process::Stdio::null());
    cmd.env_remove("AG_LS_PROXY");
    cmd.env("PYTHONUTF8", "1");
    cmd.env("PYTHONIOENCODING", "utf-8");
}

pub fn configure_hidden_tokio_command(cmd: &mut tokio::process::Command) {
    #[cfg(target_os = "windows")]
    {
        cmd.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    }
    cmd.kill_on_drop(true);
    cmd.stdin(std::process::Stdio::null());
    cmd.env_remove("AG_LS_PROXY");
    cmd.env("PYTHONUTF8", "1");
    cmd.env("PYTHONIOENCODING", "utf-8");
}

/// Terminates a spawned subprocess along with any child processes (e.g. ffmpeg/qjs spawned by yt-dlp).
pub async fn kill_process_tree(child: &mut tokio::process::Child) {
    #[cfg(target_os = "windows")]
    if let Some(pid) = child.id() {
        let mut tk = tokio::process::Command::new("taskkill");
        tk.creation_flags(0x0800_0000);
        tk.args(["/PID", &pid.to_string(), "/T", "/F"]);
        tk.stdin(std::process::Stdio::null());
        tk.stdout(std::process::Stdio::null());
        tk.stderr(std::process::Stdio::null());
        let _ = tk.status().await;
    }
    let _ = child.kill().await;
    let _ = child.wait().await;
}

/// Spawns `cmd`, drains stdout/stderr concurrently, and tears down the entire process tree on timeout.
pub async fn run_command_with_timeout(
    cmd: &mut tokio::process::Command,
    timeout_secs: u64,
    timeout_msg: &str,
    spawn_err_prefix: &str,
) -> Result<std::process::Output, String> {
    cmd.stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::piped());
    let mut child = cmd.spawn().map_err(|e| format!("{spawn_err_prefix}{e}"))?;
    let stdout = child.stdout.take();
    let stderr = child.stderr.take();
    let out_task = tokio::spawn(async move {
        let mut buf = Vec::new();
        if let Some(mut s) = stdout {
            let _ = s.read_to_end(&mut buf).await;
        }
        buf
    });
    let err_task = tokio::spawn(async move {
        let mut buf = Vec::new();
        if let Some(mut s) = stderr {
            let _ = s.read_to_end(&mut buf).await;
        }
        buf
    });

    match tokio::time::timeout(std::time::Duration::from_secs(timeout_secs), child.wait()).await {
        Ok(Ok(status)) => {
            let stdout = out_task.await.unwrap_or_default();
            let stderr = err_task.await.unwrap_or_default();
            Ok(std::process::Output {
                status,
                stdout,
                stderr,
            })
        }
        Ok(Err(e)) => {
            kill_process_tree(&mut child).await;
            let _ = out_task.await;
            let _ = err_task.await;
            Err(format!("{spawn_err_prefix}{e}"))
        }
        Err(_) => {
            kill_process_tree(&mut child).await;
            let _ = out_task.await;
            let _ = err_task.await;
            Err(timeout_msg.to_string())
        }
    }
}

pub async fn update_ytdlp_binary(proxy_setting: &str) -> Result<String, String> {
    let bin = find_ytdlp_bin();
    let mut cmd = tokio::process::Command::new(&bin);
    configure_hidden_tokio_command(&mut cmd);
    if let Some(proxy_url) = crate::presets::resolve_effective_proxy(proxy_setting) {
        cmd.args(["--proxy", &proxy_url]);
    }
    cmd.arg("-U");
    let out = run_command_with_timeout(
        &mut cmd,
        60,
        "Превышено время ожидания обновления yt-dlp (60 с).",
        "Не удалось запустить yt-dlp -U: ",
    )
    .await?;
    let stdout = String::from_utf8_lossy(&out.stdout).trim().to_string();
    let stderr = String::from_utf8_lossy(&out.stderr).trim().to_string();
    let msg = if stdout.is_empty() { stderr } else { stdout };
    if out.status.success() {
        Ok(if msg.is_empty() {
            "yt-dlp успешно проверен/обновлён.".to_string()
        } else {
            msg
        })
    } else {
        Err(if msg.is_empty() {
            "Не удалось обновить yt-dlp.".to_string()
        } else {
            msg
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tar::Builder;
    use xz2::write::XzEncoder;

    #[test]
    fn extracts_mock_runtime_tar_xz() {
        let dir = env::temp_dir().join(format!("ytdl_rt_test_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();

        let qjs_name = if cfg!(windows) { "qjs.exe" } else { "qjs" };
        let mut raw_tar = Vec::new();
        {
            let mut tb = Builder::new(&mut raw_tar);
            for fname in REQUIRED_EXECUTABLES.iter().copied().chain([qjs_name, "test.dll"]) {
                let data = b"stub";
                let mut hdr = tar::Header::new_gnu();
                hdr.set_size(data.len() as u64);
                hdr.set_mode(0o755);
                hdr.set_cksum();
                tb.append_data(&mut hdr, fname, &data[..]).unwrap();
            }
            tb.finish().unwrap();
        }
        let mut enc = XzEncoder::new(Vec::new(), 1);
        std::io::Write::write_all(&mut enc, &raw_tar).unwrap();
        let compressed = enc.finish().unwrap();

        let target = dir.join("bin");
        extract_tar_xz_bytes(Cursor::new(&compressed), &target, "3.0.0").unwrap();
        assert!(is_extracted_complete(&target, "3.0.0"));
        assert!(target.join(qjs_name).is_file());
        for name in [qjs_name, "test.dll"] {
            fs::remove_file(target.join(name)).unwrap();
            assert!(!is_extracted_complete(&target, "3.0.0"));
            extract_tar_xz_bytes(Cursor::new(&compressed), &target, "3.0.0").unwrap();
            assert!(is_extracted_complete(&target, "3.0.0"));
        }

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn failed_bundle_recovery_and_incomplete_dir_never_report_ok() {
        let dir = env::temp_dir().join(format!("ytdl_rt_fail_{}", uuid::Uuid::new_v4()));
        let bin = dir.join("bin");
        fs::create_dir_all(&bin).unwrap();
        let ytdlp = if cfg!(windows) { "yt-dlp.exe" } else { "yt-dlp" };
        let ffmpeg = if cfg!(windows) { "ffmpeg.exe" } else { "ffmpeg" };
        fs::write(bin.join(ytdlp), b"partial").unwrap();
        fs::write(bin.join(ffmpeg), b"partial").unwrap();

        let (state, res) = ensure_bundled_runtime_tools_in(&bin, "3.0.0", Some(b"not-valid-xz"), None);
        assert!(res.is_err());
        assert!(!state.bundle_ok);
        let deps = check_dependencies_in(&bin, "3.0.0", &state);
        assert!(!deps.ok);
        assert!(deps.bundle_error.is_some());

        // Even with clean state (no archive), partial bundle dir must NOT report ok.
        let clean = RuntimeBundleState {
            bundle_checked: true,
            bundle_required: false,
            bundle_ok: true,
            error: None,
        };
        let deps2 = check_dependencies_in(&bin, "3.0.0", &clean);
        assert!(!deps2.ok);
        assert!(deps2.bundle_error.is_some());

        let _ = fs::remove_dir_all(&dir);
    }
}
