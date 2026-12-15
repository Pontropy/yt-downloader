use futures_util::StreamExt;
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use tokio::io::AsyncWriteExt;

use crate::presets::build_http_client;
use crate::runtime_bundle::{bundled_runtime_dir, configure_hidden_std_command};
use crate::youtube::is_remote_newer;

pub const MIN_VALID_EXE_BYTES: u64 = 10_000_000;

pub fn updates_staging_dir() -> PathBuf {
    bundled_runtime_dir()
        .parent()
        .map(|p| p.to_path_buf())
        .unwrap_or_else(|| PathBuf::from("."))
        .join("updates")
}

pub fn sanitize_tag(tag: &str) -> String {
    let cleaned: String = tag
        .trim()
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_') {
                c
            } else {
                '_'
            }
        })
        .collect();
    if cleaned.is_empty() {
        "update".to_string()
    } else {
        cleaned
    }
}

pub fn staged_exe_path(base_dir: &Path, tag_name: &str) -> PathBuf {
    base_dir.join(format!("YT.Downloader-{}.exe", sanitize_tag(tag_name)))
}

pub fn validate_pe_executable(
    path: &Path,
    min_bytes: u64,
    expected_bytes: Option<u64>,
) -> Result<(), String> {
    let meta = fs::metadata(path).map_err(|e| format!("Не удалось прочитать файл обновления: {e}"))?;
    let len = meta.len();
    if len < min_bytes {
        return Err(format!(
            "Файл обновления повреждён или слишком мал ({len} Б, ожидалось не менее {min_bytes} Б)."
        ));
    }
    if let Some(exp) = expected_bytes.filter(|&v| v > 0) {
        if len != exp {
            return Err(format!(
                "Размер скачанного файла ({len} Б) не совпадает с размером релиза ({exp} Б)."
            ));
        }
    }
    let mut f = File::open(path).map_err(|e| format!("Не удалось открыть файл обновления: {e}"))?;
    let mut magic = [0u8; 2];
    f.read_exact(&mut magic)
        .map_err(|e| format!("Не удалось проверить заголовок исполняемого файла: {e}"))?;
    if magic != *b"MZ" {
        return Err("Скачанный файл не является корректным Windows .exe (ошибка заголовка MZ).".into());
    }
    Ok(())
}

pub fn is_cached_update_valid(path: &Path, expected_size: Option<u64>, min_bytes: u64) -> bool {
    path.is_file() && validate_pe_executable(path, min_bytes, expected_size).is_ok()
}

pub fn cleanup_update_dir(base_dir: &Path, keep_tag: Option<&str>, current_version: &str) {
    let Ok(entries) = fs::read_dir(base_dir) else {
        return;
    };
    let keep_name = keep_tag.map(|t| format!("YT.Downloader-{}.exe", sanitize_tag(t)));
    for entry in entries.flatten() {
        let p = entry.path();
        let name = p
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("")
            .to_string();
        if name.is_empty() {
            continue;
        }
        if name.starts_with("apply_update_") && name.ends_with(".ps1") {
            let _ = fs::remove_file(&p);
            continue;
        }
        if name.ends_with(".exe.part") || name.ends_with(".old") || name.ends_with(".bak") {
            let _ = fs::remove_file(&p);
            continue;
        }
        if name.starts_with("YT.Downloader-") && name.ends_with(".exe") {
            if keep_name.as_deref() == Some(name.as_str()) {
                continue;
            }
            let tag_part = &name["YT.Downloader-".len()..name.len() - ".exe".len()];
            if !is_remote_newer(current_version, tag_part) {
                let _ = fs::remove_file(&p);
            }
        }
    }
}

pub async fn download_release_exe<F>(
    asset_url: &str,
    tag_name: &str,
    expected_size_bytes: Option<u64>,
    proxy_setting: &str,
    on_progress: F,
) -> Result<PathBuf, String>
where
    F: FnMut(u64, u64) + Send,
{
    download_release_exe_in_dir(
        &updates_staging_dir(),
        asset_url,
        tag_name,
        expected_size_bytes,
        proxy_setting,
        MIN_VALID_EXE_BYTES,
        on_progress,
    )
    .await
}

pub async fn download_release_exe_in_dir<F>(
    base_dir: &Path,
    asset_url: &str,
    tag_name: &str,
    expected_size_bytes: Option<u64>,
    proxy_setting: &str,
    min_bytes: u64,
    mut on_progress: F,
) -> Result<PathBuf, String>
where
    F: FnMut(u64, u64) + Send,
{
    let url = asset_url.trim();
    if !(url.starts_with("https://") || url.starts_with("http://")) {
        return Err("Некорректная ссылка на файл обновления.".into());
    }
    tokio::fs::create_dir_all(base_dir)
        .await
        .map_err(|e| format!("Не удалось создать папку обновлений: {e}"))?;

    let dest_path = staged_exe_path(base_dir, tag_name);
    if is_cached_update_valid(&dest_path, expected_size_bytes, min_bytes) {
        let len = fs::metadata(&dest_path).map(|m| m.len()).unwrap_or(0);
        on_progress(len, len);
        return Ok(dest_path);
    }

    let client = build_http_client(proxy_setting, 300)?;
    let resp = client
        .get(url)
        .header("Accept", "application/octet-stream")
        .send()
        .await
        .map_err(|e| format!("Ошибка загрузки обновления: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!(
            "Не удалось скачать обновление: HTTP {}",
            resp.status().as_u16()
        ));
    }

    let resp_len = resp.content_length();
    let total_bytes = resp_len.or(expected_size_bytes).unwrap_or(0);
    on_progress(0, total_bytes);

    let part_path = base_dir.join(format!("YT.Downloader-{}.exe.part", sanitize_tag(tag_name)));
    let _ = tokio::fs::remove_file(&part_path).await;

    let mut file = tokio::fs::File::create(&part_path)
        .await
        .map_err(|e| format!("Не удалось создать временный файл обновления: {e}"))?;

    let mut stream = resp.bytes_stream();
    let mut downloaded: u64 = 0;
    let mut last_reported: u64 = 0;

    while let Some(chunk_res) = stream.next().await {
        let chunk = match chunk_res {
            Ok(c) => c,
            Err(e) => {
                drop(file);
                let _ = tokio::fs::remove_file(&part_path).await;
                return Err(format!("Обрыв связи при скачивании обновления: {e}"));
            }
        };
        if let Err(e) = file.write_all(&chunk).await {
            drop(file);
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err(format!("Ошибка записи обновления на диск: {e}"));
        }
        downloaded = downloaded.saturating_add(chunk.len() as u64);
        if downloaded.saturating_sub(last_reported) >= 262_144 {
            last_reported = downloaded;
            on_progress(downloaded, total_bytes.max(downloaded));
        }
    }

    if let Err(e) = file.flush().await {
        drop(file);
        let _ = tokio::fs::remove_file(&part_path).await;
        return Err(format!("Ошибка сохранения обновления на диск: {e}"));
    }
    drop(file);

    let expected_check = expected_size_bytes.filter(|&v| v > 0).or(resp_len);
    if let Err(e) = validate_pe_executable(&part_path, min_bytes, expected_check) {
        let _ = fs::remove_file(&part_path);
        return Err(e);
    }

    if dest_path.exists() {
        let _ = fs::remove_file(&dest_path);
    }
    if let Err(e) = fs::rename(&part_path, &dest_path) {
        fs::copy(&part_path, &dest_path)
            .map_err(|ce| format!("Не удалось переместить обновление ({e}; copy: {ce})"))?;
        let _ = fs::remove_file(&part_path);
    }

    cleanup_update_dir(base_dir, Some(tag_name), env!("CARGO_PKG_VERSION"));

    let final_len = fs::metadata(&dest_path).map(|m| m.len()).unwrap_or(downloaded);
    on_progress(final_len, final_len);
    Ok(dest_path)
}

fn escape_ps_single(s: &str) -> String {
    s.replace('\'', "''")
}

pub fn build_windows_swap_script(target_exe: &Path, staged_exe: &Path, current_pid: u32) -> String {
    let target_lit = escape_ps_single(&target_exe.to_string_lossy());
    let staged_lit = escape_ps_single(&staged_exe.to_string_lossy());
    let backup_lit = escape_ps_single(&format!("{}.old", target_exe.to_string_lossy()));

    format!(
        r#"$ErrorActionPreference = 'SilentlyContinue'
$target = '{target_lit}'
$staged = '{staged_lit}'
$backup = '{backup_lit}'
$targetPid = {current_pid}
$scriptPath = $MyInvocation.MyCommand.Path

for ($i = 0; $i -lt 120; $i++) {{
    $proc = Get-Process -Id $targetPid -ErrorAction SilentlyContinue
    if (-not $proc) {{ break }}
    Start-Sleep -Milliseconds 250
}}
Start-Sleep -Milliseconds 300

if (-not (Test-Path -LiteralPath $staged)) {{
    if ($scriptPath) {{ Remove-Item -LiteralPath $scriptPath -Force -ErrorAction SilentlyContinue }}
    exit 1
}}

$replaced = $false
for ($j = 0; $j -lt 45; $j++) {{
    try {{
        [System.IO.File]::Copy($staged, $target, $true)
        $replaced = $true
        break
    }} catch {{
        try {{
            if (Test-Path -LiteralPath $target) {{
                Move-Item -LiteralPath $target -Destination $backup -Force -ErrorAction Stop
            }}
            [System.IO.File]::Copy($staged, $target, $true)
            $replaced = $true
            break
        }} catch {{
            Start-Sleep -Milliseconds 300
        }}
    }}
}}

if ($replaced) {{
    $errLog = Join-Path (Split-Path -Parent $staged) 'update_error.log'
    if (Test-Path -LiteralPath $errLog) {{
        Remove-Item -LiteralPath $errLog -Force -ErrorAction SilentlyContinue
    }}
    if (Test-Path -LiteralPath $backup) {{
        Remove-Item -LiteralPath $backup -Force -ErrorAction SilentlyContinue
    }}
    Remove-Item -LiteralPath $staged -Force -ErrorAction SilentlyContinue
    $workDir = Split-Path -Parent $target
    Start-Process -FilePath $target -WorkingDirectory $workDir
}} else {{
    $errLog = Join-Path (Split-Path -Parent $staged) 'update_error.log'
    $msg = "[$(Get-Date -Format 's')] Failed to replace '$target' from '$staged'."
    Set-Content -LiteralPath $errLog -Value $msg -Encoding UTF8 -ErrorAction SilentlyContinue
    if ((Test-Path -LiteralPath $backup) -and (-not (Test-Path -LiteralPath $target))) {{
        Move-Item -LiteralPath $backup -Destination $target -Force -ErrorAction SilentlyContinue
    }}
}}

if ($scriptPath) {{
    Remove-Item -LiteralPath $scriptPath -Force -ErrorAction SilentlyContinue
}}
"#
    )
}

pub fn check_target_writable(target_exe: &Path) -> Result<(), String> {
    let parent = target_exe
        .parent()
        .ok_or_else(|| "Не удалось определить папку текущего приложения.".to_string())?;
    let probe = parent.join(format!(".ytdl_update_probe_{}.tmp", std::process::id()));
    let mut f = File::create(&probe).map_err(|e| {
        format!(
            "Нет прав на перезапись файла в папке {}: {e}",
            parent.to_string_lossy()
        )
    })?;
    f.write_all(b"ok").map_err(|e| {
        let _ = fs::remove_file(&probe);
        format!("Ошибка проверки прав записи: {e}")
    })?;
    drop(f);
    let _ = fs::remove_file(&probe);
    Ok(())
}

pub fn spawn_self_update_helper_in_dir(
    staging_dir: &Path,
    target_exe: &Path,
    staged_exe: &Path,
    current_pid: u32,
) -> Result<PathBuf, String> {
    validate_pe_executable(staged_exe, 2, None)?;
    check_target_writable(target_exe)?;

    fs::create_dir_all(staging_dir)
        .map_err(|e| format!("Не удалось подготовить папку обновлений: {e}"))?;
    let script_path = staging_dir.join(format!("apply_update_{current_pid}.ps1"));
    let script = build_windows_swap_script(target_exe, staged_exe, current_pid);

    // UTF-8 BOM guarantees Windows PowerShell 5.1 parses Cyrillic user-profile paths reliably.
    let mut bytes = Vec::with_capacity(3 + script.len());
    bytes.extend_from_slice(&[0xEF, 0xBB, 0xBF]);
    bytes.extend_from_slice(script.as_bytes());
    fs::write(&script_path, bytes)
        .map_err(|e| format!("Не удалось записать сценарий обновления: {e}"))?;

    #[cfg(target_os = "windows")]
    {
        let mut cmd = std::process::Command::new("powershell.exe");
        configure_hidden_std_command(&mut cmd);
        cmd.args([
            "-NoProfile",
            "-NonInteractive",
            "-ExecutionPolicy",
            "Bypass",
            "-WindowStyle",
            "Hidden",
            "-File",
        ])
        .arg(&script_path)
        .stdout(std::process::Stdio::null())
        .stderr(std::process::Stdio::null());
        cmd.spawn()
            .map_err(|e| format!("Не удалось запустить установщик обновления: {e}"))?;
        Ok(script_path)
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = script_path;
        Err("Автозамена .exe поддерживается только на Windows.".into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    #[test]
    fn sanitize_and_staged_path_handles_symbols() {
        let dir = Path::new("C:\\updates");
        assert_eq!(sanitize_tag(" v1.0.4 "), "v1.0.4");
        assert_eq!(sanitize_tag("v1.0.4/win:x64"), "v1.0.4_win_x64");
        assert_eq!(
            staged_exe_path(dir, "v1.0.4").file_name().unwrap().to_str().unwrap(),
            "YT.Downloader-v1.0.4.exe"
        );
    }

    #[test]
    fn windows_swap_script_escapes_spaces_and_quotes() {
        let target = Path::new(r"C:\Users\Имя Фамилия\O'Hara\YT.Downloader.exe");
        let staged = Path::new(r"C:\Users\Имя Фамилия\AppData\Local\YT Downloader\updates\YT.Downloader-v1.0.4.exe");
        let script = build_windows_swap_script(target, staged, 4242);
        assert!(script.contains("$targetPid = 4242"));
        assert!(script.contains("O''Hara\\YT.Downloader.exe"));
        assert!(script.contains("YT.Downloader-v1.0.4.exe"));
        assert!(script.contains("Start-Process -FilePath $target"));
    }

    #[tokio::test]
    async fn download_release_exe_validates_mz_and_progress() {
        let mut fake_exe = b"MZ".to_vec();
        fake_exe.extend(vec![b'A'; 600_000]);
        let payload = ArcPayload(fake_exe.clone());

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        tokio::spawn(async move {
            let (mut sock, _) = listener.accept().await.unwrap();
            let mut buf = [0u8; 1024];
            let _ = sock.read(&mut buf).await;
            let header = format!(
                "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n",
                payload.0.len()
            );
            sock.write_all(header.as_bytes()).await.unwrap();
            for chunk in payload.0.chunks(65536) {
                sock.write_all(chunk).await.unwrap();
            }
        });

        struct ArcPayload(Vec<u8>);

        let tmp = std::env::temp_dir().join(format!("ytdl_upd_ok_{}", uuid::Uuid::new_v4()));
        let mut progress_events = Vec::new();
        let res = download_release_exe_in_dir(
            &tmp,
            &format!("http://{addr}/YT.Downloader.exe"),
            "v1.0.4",
            Some(fake_exe.len() as u64),
            "none",
            1024,
            |dl, total| progress_events.push((dl, total)),
        )
        .await;

        let out_path = res.expect("valid MZ exe download must succeed");
        assert!(out_path.exists());
        assert_eq!(fs::metadata(&out_path).unwrap().len(), fake_exe.len() as u64);
        assert!(!progress_events.is_empty());
        assert_eq!(progress_events.last().unwrap().0, fake_exe.len() as u64);

        // Cached hit skips HTTP and stays valid
        let mut cached_hits = Vec::new();
        let cached = download_release_exe_in_dir(
            &tmp,
            "http://127.0.0.1:9/should-not-connect",
            "v1.0.4",
            Some(fake_exe.len() as u64),
            "none",
            1024,
            |dl, total| cached_hits.push((dl, total)),
        )
        .await
        .expect("cached exe should validate cleanly");
        assert_eq!(cached, out_path);
        assert_eq!(cached_hits, vec![(fake_exe.len() as u64, fake_exe.len() as u64)]);

        let _ = fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn download_release_exe_rejects_html_or_non_mz() {
        let html = b"<html><body>404 Not Found</body></html>".repeat(100);
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();

        let body_len = html.len();
        tokio::spawn(async move {
            let (mut sock, _) = listener.accept().await.unwrap();
            let mut buf = [0u8; 1024];
            let _ = sock.read(&mut buf).await;
            let header = format!(
                "HTTP/1.1 200 OK\r\nContent-Length: {body_len}\r\nConnection: close\r\n\r\n"
            );
            sock.write_all(header.as_bytes()).await.unwrap();
            sock.write_all(&html).await.unwrap();
        });

        let tmp = std::env::temp_dir().join(format!("ytdl_upd_bad_{}", uuid::Uuid::new_v4()));
        let err = download_release_exe_in_dir(
            &tmp,
            &format!("http://{addr}/YT.Downloader.exe"),
            "v9.9.9",
            Some(body_len as u64),
            "none",
            100,
            |_, _| {},
        )
        .await
        .unwrap_err();
        assert!(err.contains("MZ"));
        assert!(!staged_exe_path(&tmp, "v9.9.9").exists());

        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn cleanup_removes_old_artifacts_and_preserves_newer_staged() {
        let tmp = std::env::temp_dir().join(format!("ytdl_upd_cln_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&tmp).unwrap();
        fs::write(tmp.join("apply_update_123.ps1"), b"echo").unwrap();
        fs::write(tmp.join("YT.Downloader-v1.0.3.exe.part"), b"part").unwrap();
        fs::write(tmp.join("YT.Downloader-v1.0.2.exe"), b"MZold").unwrap();
        fs::write(tmp.join("YT.Downloader-v1.0.4.exe"), b"MZnew").unwrap();

        cleanup_update_dir(&tmp, None, "1.0.3");
        assert!(!tmp.join("apply_update_123.ps1").exists());
        assert!(!tmp.join("YT.Downloader-v1.0.3.exe.part").exists());
        assert!(!tmp.join("YT.Downloader-v1.0.2.exe").exists());
        assert!(tmp.join("YT.Downloader-v1.0.4.exe").exists());

        let _ = fs::remove_dir_all(&tmp);
    }
}
