use futures_util::StreamExt;
use std::fs::{self, File};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use tokio::io::AsyncWriteExt;

use crate::presets::resolve_effective_proxy;
use sha2::{Digest, Sha256};
use reqwest::{Client, Url};
use std::time::{Duration, Instant};

fn sha256_digest(value: Option<&str>) -> Option<String> {
    let value = value?.trim().strip_prefix("sha256:")?;
    (value.len() == 64 && value.bytes().all(|b| b.is_ascii_hexdigit())).then(|| value.to_ascii_lowercase())
}

pub fn verify_update_digest(path: &Path, digest: Option<&str>) -> Result<(), String> {
    let Some(raw) = digest.map(str::trim).filter(|s| !s.is_empty()) else {
        return Ok(());
    };
    let expected = sha256_digest(Some(raw))
        .ok_or_else(|| "Invalid update SHA-256 digest".to_string())?;
    let mut file = File::open(path).map_err(|e| e.to_string())?;
    let mut sha = Sha256::new();
    let mut buffer = [0u8; 128 * 1024];
    loop {
        let count = file.read(&mut buffer).map_err(|e| e.to_string())?;
        if count == 0 {
            break;
        }
        sha.update(&buffer[..count]);
    }
    let actual: String = sha.finalize().iter().map(|b| format!("{b:02x}")).collect();
    if actual != expected {
        return Err("Update SHA-256 mismatch".into());
    }
    Ok(())
}

pub fn trusted_cached_update(path: &Path, size: Option<u64>, min: u64, digest: Option<&str>) -> bool {
    sha256_digest(digest).is_some() && is_cached_update_valid(path, size, min) &&
        verify_update_digest(path, digest).is_ok()
}

fn official_release_suffix(url: &Url) -> Option<&str> {
    if url.scheme() != "https" || url.host_str() != Some("github.com") || url.port().is_some() ||
        !url.username().is_empty() || url.password().is_some() { return None; }
    url.path().strip_prefix("/Pontropy/yt-downloader/releases/download/")
}

#[cfg(test)]
fn is_allowed_test_loopback(url: &Url) -> bool {
    url.scheme() == "http" && matches!(url.host_str(), Some("127.0.0.1" | "::1" | "localhost"))
}

#[cfg(not(test))]
fn is_allowed_test_loopback(_url: &Url) -> bool {
    false
}

fn client_for_update(
    proxy_setting: &str,
    host: &str,
    probe_timeout: Option<Duration>,
    read_timeout: Duration,
) -> Result<Client, String> {
    let host = host.to_owned();
    let connect_timeout = probe_timeout.unwrap_or_else(|| Duration::from_secs(6));
    let eff_read_timeout = probe_timeout.unwrap_or(read_timeout);
    let mut builder = Client::builder()
        .user_agent("YT-Downloader")
        .connect_timeout(connect_timeout)
        .read_timeout(eff_read_timeout)
        .redirect(reqwest::redirect::Policy::custom(move |attempt| {
            let url = attempt.url();
            if host == "github.com" && attempt.previous().len() <= 5 && url.scheme() == "https"
                && url.port().is_none() && url.username().is_empty() && url.password().is_none()
                && matches!(url.host_str(), Some("github.com" | "release-assets.githubusercontent.com" | "objects.githubusercontent.com")) {
                attempt.follow()
            } else { attempt.stop() }
        }));
    if let Some(t) = probe_timeout {
        builder = builder.timeout(t);
    }
    match resolve_effective_proxy(proxy_setting) {
        Some(p) if p.is_empty() => builder = builder.no_proxy(),
        Some(p) => builder = builder.proxy(reqwest::Proxy::all(&p).map_err(|e| e.to_string())?).http1_only(),
        None => (),
    }
    builder.build().map_err(|e| e.to_string())
}

use crate::runtime_bundle::{bundled_runtime_dir, configure_hidden_std_command};
use crate::youtube::is_remote_newer;

pub const MIN_VALID_EXE_BYTES: u64 = 10_000_000;

pub fn updates_staging_dir() -> PathBuf {
    #[cfg(test)]
    {
        return std::env::temp_dir().join(format!("ytdl_test_updates_{}", std::process::id()));
    }
    #[cfg(not(test))]
    {
        bundled_runtime_dir()
            .parent()
            .map(|p| p.to_path_buf())
            .unwrap_or_else(|| PathBuf::from("."))
            .join("updates")
    }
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
    digest: Option<&str>,
    on_progress: F,
) -> Result<PathBuf, String>
where
    F: FnMut(u64, u64) + Send,
{
    let official = Url::parse(asset_url).map_err(|e| e.to_string())?;
    let suffix = official_release_suffix(&official).ok_or("Untrusted official update URL")?;
    let safe_suffix = suffix.split('/').count() == 2 && suffix.split('/').all(|segment|
        !segment.is_empty() && segment != "." && segment != ".." &&
        segment.bytes().all(|c| c.is_ascii_alphanumeric() || matches!(c, b'.' | b'-' | b'_')));
    let mirror_urls: Vec<String> =
        if safe_suffix && sha256_digest(digest).is_some() && expected_size_bytes.unwrap_or(0) > 0 {
            ["p-node.xyz", "nl.p-node.xyz"]
                .into_iter()
                .map(|host| format!("https://{host}/updates/ytd/windows/releases/{suffix}"))
                .collect()
        } else {
            Vec::new()
        };
    download_release_exe_with_sources_in_dir(
        &updates_staging_dir(),
        &mirror_urls,
        asset_url,
        tag_name,
        expected_size_bytes,
        proxy_setting,
        digest,
        MIN_VALID_EXE_BYTES,
        Duration::from_secs(3),
        Duration::from_secs(30),
        on_progress,
    )
    .await
}

pub async fn download_release_exe_with_sources_in_dir<F>(
    base_dir: &Path,
    mirror_urls: &[String],
    official_url: &str,
    tag_name: &str,
    expected_size_bytes: Option<u64>,
    proxy_setting: &str,
    digest: Option<&str>,
    min_bytes: u64,
    probe_timeout: Duration,
    read_timeout: Duration,
    mut on_progress: F,
) -> Result<PathBuf, String>
where
    F: FnMut(u64, u64) + Send,
{
    if let Some(raw) = digest.map(str::trim).filter(|s| !s.is_empty()) {
        sha256_digest(Some(raw)).ok_or_else(|| "Invalid update SHA-256 digest".to_string())?;
    }
    tokio::fs::create_dir_all(base_dir)
        .await
        .map_err(|e| format!("Не удалось создать папку обновлений: {e}"))?;

    let dest_path = staged_exe_path(base_dir, tag_name);
    if dest_path.exists() {
        if trusted_cached_update(&dest_path, expected_size_bytes, min_bytes, digest)
            || (cfg!(test)
                && digest.is_none()
                && is_cached_update_valid(&dest_path, expected_size_bytes, min_bytes))
        {
            let len = fs::metadata(&dest_path).map(|m| m.len()).unwrap_or(0);
            on_progress(len, len);
            return Ok(dest_path);
        }
        let _ = fs::remove_file(&dest_path);
    }

    let mut sources = Vec::new();
    if !mirror_urls.is_empty() && sha256_digest(digest).is_some() && expected_size_bytes.unwrap_or(0) > 0 {
        let probe_futs = mirror_urls.iter().map(|mirror| {
            let mirror_url = mirror.clone();
            let proxy = proxy_setting.to_owned();
            async move {
                let parsed = Url::parse(&mirror_url).ok()?;
                let host = parsed.host_str()?.to_owned();
                let client = client_for_update(&proxy, &host, Some(probe_timeout), probe_timeout).ok()?;
                let started = Instant::now();
                let resp = client
                    .head(&mirror_url)
                    .header("Accept-Encoding", "identity")
                    .send()
                    .await
                    .ok()?;
                if resp.status() == reqwest::StatusCode::OK
                    && resp
                        .headers()
                        .get(reqwest::header::CONTENT_LENGTH)
                        .and_then(|h| h.to_str().ok())
                        .and_then(|h| h.parse::<u64>().ok())
                        == expected_size_bytes
                {
                    Some((started.elapsed(), mirror_url))
                } else {
                    None
                }
            }
        });
        let probe_results = futures_util::future::join_all(probe_futs).await;
        for item in probe_results.into_iter().flatten() {
            sources.push(item);
        }
        sources.sort_by_key(|(elapsed, _)| *elapsed);
    }
    sources.push((Duration::MAX, official_url.to_owned()));

    let mut last_error = "No update source".to_owned();
    for (_, url) in sources {
        match download_release_exe_in_dir_with_timeout(
            base_dir,
            &url,
            tag_name,
            expected_size_bytes,
            proxy_setting,
            digest,
            min_bytes,
            read_timeout,
            &mut on_progress,
        )
        .await
        {
            Ok(path) => return Ok(path),
            Err(err) => last_error = err,
        }
    }
    Err(last_error)
}

pub async fn download_release_exe_in_dir<F>(
    base_dir: &Path,
    asset_url: &str,
    tag_name: &str,
    expected_size_bytes: Option<u64>,
    proxy_setting: &str,
    digest: Option<&str>,
    min_bytes: u64,
    on_progress: F,
) -> Result<PathBuf, String>
where
    F: FnMut(u64, u64) + Send,
{
    download_release_exe_in_dir_with_timeout(
        base_dir,
        asset_url,
        tag_name,
        expected_size_bytes,
        proxy_setting,
        digest,
        min_bytes,
        Duration::from_secs(30),
        on_progress,
    )
    .await
}

pub async fn download_release_exe_in_dir_with_timeout<F>(
    base_dir: &Path,
    asset_url: &str,
    tag_name: &str,
    expected_size_bytes: Option<u64>,
    proxy_setting: &str,
    digest: Option<&str>,
    min_bytes: u64,
    read_timeout: Duration,
    mut on_progress: F,
) -> Result<PathBuf, String>
where
    F: FnMut(u64, u64) + Send,
{
    let url = asset_url.trim();
    let parsed = Url::parse(url).map_err(|_| "Некорректная ссылка на файл обновления.".to_string())?;
    if !(parsed.scheme() == "https" || is_allowed_test_loopback(&parsed)) {
        return Err("Некорректная ссылка на файл обновления.".into());
    }
    if let Some(raw) = digest.map(str::trim).filter(|s| !s.is_empty()) {
        sha256_digest(Some(raw)).ok_or_else(|| "Invalid update SHA-256 digest".to_string())?;
    }
    tokio::fs::create_dir_all(base_dir)
        .await
        .map_err(|e| format!("Не удалось создать папку обновлений: {e}"))?;

    let dest_path = staged_exe_path(base_dir, tag_name);
    if dest_path.exists() {
        if trusted_cached_update(&dest_path, expected_size_bytes, min_bytes, digest)
            || (cfg!(test)
                && digest.is_none()
                && is_cached_update_valid(&dest_path, expected_size_bytes, min_bytes))
        {
            let len = fs::metadata(&dest_path).map(|m| m.len()).unwrap_or(0);
            on_progress(len, len);
            return Ok(dest_path);
        }
        let _ = fs::remove_file(&dest_path);
    }

    let client = client_for_update(proxy_setting, parsed.host_str().unwrap_or_default(), None, read_timeout)?;
    let resp = client
        .get(url)
        .header("Accept", "application/octet-stream")
        .header("Accept-Encoding", "identity")
        .send()
        .await
        .map_err(|e| format!("Ошибка загрузки обновления: {e}"))?;
    if resp.status() != reqwest::StatusCode::OK {
        return Err(format!(
            "Не удалось скачать обновление: HTTP {}",
            resp.status().as_u16()
        ));
    }

    let resp_len = resp.content_length();
    let expected_size_bytes = expected_size_bytes.filter(|&v| v > 0);
    if let (Some(a), Some(b)) = (resp_len, expected_size_bytes) {
        if a != b { return Err("Update content length mismatch".into()); }
    }
    let total_bytes = expected_size_bytes.or(resp_len).unwrap_or(0);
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
        if total_bytes > 0 && downloaded.saturating_add(chunk.len() as u64) > total_bytes {
            drop(file);
            let _ = tokio::fs::remove_file(&part_path).await;
            return Err("Update larger than expected".into());
        }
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

    if let Err(e) = verify_update_digest(&part_path, digest) {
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

fn base64_encode(bytes: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for chunk in bytes.chunks(3) {
        let b0 = chunk[0] as u32;
        let b1 = if chunk.len() > 1 { chunk[1] as u32 } else { 0 };
        let b2 = if chunk.len() > 2 { chunk[2] as u32 } else { 0 };
        let triple = (b0 << 16) | (b1 << 8) | b2;
        out.push(TABLE[((triple >> 18) & 0x3F) as usize] as char);
        out.push(TABLE[((triple >> 12) & 0x3F) as usize] as char);
        out.push(if chunk.len() > 1 { TABLE[((triple >> 6) & 0x3F) as usize] as char } else { '=' });
        out.push(if chunk.len() > 2 { TABLE[(triple & 0x3F) as usize] as char } else { '=' });
    }
    out
}

fn ps_utf8_literal(s: &str) -> String {
    let b64 = base64_encode(s.as_bytes());
    format!("[System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String('{b64}'))")
}

pub fn build_windows_swap_script(target_exe: &Path, staged_exe: &Path, current_pid: u32) -> String {
    let target_expr = ps_utf8_literal(&target_exe.to_string_lossy());
    let staged_expr = ps_utf8_literal(&staged_exe.to_string_lossy());
    let backup_expr = ps_utf8_literal(&format!("{}.old", target_exe.to_string_lossy()));

    format!(
        r#"$ErrorActionPreference = 'SilentlyContinue'
$target = {target_expr}
$staged = {staged_expr}
$backup = {backup_expr}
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

$expectedLen = (Get-Item -LiteralPath $staged).Length
$tmpNew = "$target.new"
$nonce = [guid]::NewGuid().ToString('N')
$backup = "$backup.$nonce"
$ready = "$target.ready.$nonce"
$backedUp = $false
$replaced = $false
for ($j = 0; $j -lt 45; $j++) {{
    try {{
        [System.IO.File]::Copy($staged, $tmpNew, $true)
        if ((Get-Item -LiteralPath $tmpNew).Length -ne $expectedLen) {{
            throw "Incomplete staged copy"
        }}
        if ((Test-Path -LiteralPath $target) -and (-not $backedUp)) {{
            Move-Item -LiteralPath $target -Destination $backup -Force -ErrorAction Stop
            $backedUp = $true
        }}
        Move-Item -LiteralPath $tmpNew -Destination $target -Force -ErrorAction Stop
        if ((Get-Item -LiteralPath $target).Length -ne $expectedLen) {{
            throw "Incomplete target swap"
        }}
        $replaced = $true
        break
    }} catch {{
        if (Test-Path -LiteralPath $tmpNew) {{
            Remove-Item -LiteralPath $tmpNew -Force -ErrorAction SilentlyContinue
        }}
        if ($backedUp -and (Test-Path -LiteralPath $backup) -and ((-not (Test-Path -LiteralPath $target)) -or ((Get-Item -LiteralPath $target).Length -eq 0))) {{
            if (Test-Path -LiteralPath $target) {{
                Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
            }}
            Move-Item -LiteralPath $backup -Destination $target -Force -ErrorAction SilentlyContinue
            $backedUp = $false
        }}
        Start-Sleep -Milliseconds 300
    }}
}}

if ($replaced) {{
    $errLog = Join-Path (Split-Path -Parent $staged) 'update_error.log'
    if (Test-Path -LiteralPath $errLog) {{
        Remove-Item -LiteralPath $errLog -Force -ErrorAction SilentlyContinue
    }}
    $workDir = Split-Path -Parent $target
    $child = $null
    try {{
        $child = Start-Process -FilePath $target -WorkingDirectory $workDir -ArgumentList "--update-confirm=$nonce" -PassThru -ErrorAction Stop
        $deadline = [DateTime]::UtcNow.AddSeconds(90)
        $confirmed = $false
        while (-not $child.HasExited -and [DateTime]::UtcNow -lt $deadline) {{
            if (Test-Path -LiteralPath $ready) {{
                $val = try {{ (Get-Content -LiteralPath $ready -Raw -ErrorAction Stop).Trim() }} catch {{ $null }}
                if ($val -eq [string]$child.Id) {{
                    $confirmed = $true
                    break
                }}
            }}
            Start-Sleep -Milliseconds 250
        }}
        if ($child.HasExited -or -not $confirmed) {{
            throw "New application failed to confirm startup"
        }}
        Remove-Item -LiteralPath $backup -Force -ErrorAction SilentlyContinue
        Remove-Item -LiteralPath $staged -Force -ErrorAction SilentlyContinue
    }} catch {{
        Add-Content -LiteralPath $errLog -Value "[$(Get-Date -Format 's')] Startup failed: $_" -Encoding UTF8
        try {{
            if ($child -and -not $child.HasExited) {{ $child.Kill(); $child.WaitForExit(5000) | Out-Null }}
            if (-not $backedUp) {{ throw "No previous executable" }}
            [System.IO.File]::Replace($backup, $target, "$target.failed.$nonce")
            Start-Process -FilePath $target -WorkingDirectory $workDir -ErrorAction Stop
        }} catch {{
            Add-Content -LiteralPath $errLog -Value "Rollback failed: $_. Backup: $backup" -Encoding UTF8
        }}
    }} finally {{
        Remove-Item -LiteralPath $ready -Force -ErrorAction SilentlyContinue
    }}
}} else {{
    $errLog = Join-Path (Split-Path -Parent $staged) 'update_error.log'
    $msg = "[$(Get-Date -Format 's')] Failed to replace '$target' from '$staged'."
    Set-Content -LiteralPath $errLog -Value $msg -Encoding UTF8 -ErrorAction SilentlyContinue
    if (Test-Path -LiteralPath $tmpNew) {{
        Remove-Item -LiteralPath $tmpNew -Force -ErrorAction SilentlyContinue
    }}
    if ($backedUp -and (Test-Path -LiteralPath $backup)) {{
        if (Test-Path -LiteralPath $target) {{
            Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
        }}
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
    fn rejects_wrong_digest_and_untrusted_urls() {
        let tmp = std::env::temp_dir().join(format!("ytdl_digest_{}", uuid::Uuid::new_v4()));
        fs::write(&tmp, b"abc").unwrap();
        let correct = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assert!(verify_update_digest(&tmp, Some(correct)).is_ok());
        assert!(verify_update_digest(&tmp, Some(&format!("sha256:{}", "0".repeat(64)))).is_err());
        assert!(sha256_digest(Some("sha256:invalid")).is_none());
        assert!(official_release_suffix(&Url::parse("https://github.com/Pontropy/yt-downloader/releases/download/v1/YT.Downloader.exe").unwrap()).is_some());
        assert!(official_release_suffix(&Url::parse("http://github.com/Pontropy/yt-downloader/releases/download/v1/YT.Downloader.exe").unwrap()).is_none());
        assert!(official_release_suffix(&Url::parse("https://github.com.evil.example/Pontropy/yt-downloader/releases/download/v1/YT.Downloader.exe").unwrap()).is_none());
        let _ = fs::remove_file(tmp);
    }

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
        let target = Path::new(r"C:\Users\Имя Фамилия\O'Hara\D’Angelo\YT.Downloader.exe");
        let staged = Path::new(r"C:\Users\Имя Фамилия\AppData\Local\YT Downloader\updates\YT.Downloader-v1.0.4.exe");
        let script = build_windows_swap_script(target, staged, 4242);
        assert!(script.contains("$targetPid = 4242"));
        assert!(script.contains("FromBase64String('"));
        assert!(!script.contains("O'Hara"), "raw apostrophe must not appear in PS script");
        assert!(!script.contains("D’Angelo"), "raw Unicode apostrophe must not appear in PS script");
        assert!(script.contains(&base64_encode(target.to_string_lossy().as_bytes())));
        assert!(script.contains(&base64_encode(staged.to_string_lossy().as_bytes())));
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
            None,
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
            None,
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
            None,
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

    fn sha256_tag(bytes: &[u8]) -> String {
        let digest: String = Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect();
        format!("sha256:{digest}")
    }

    fn valid_test_exe(len: usize) -> Vec<u8> {
        let mut buf = vec![b'X'; len.max(64)];
        buf[0] = b'M';
        buf[1] = b'Z';
        buf
    }

    #[derive(Clone)]
    enum FixtureMode {
        Ok { body: Vec<u8>, head_delay_ms: u64, chunked: bool },
        NotFound,
        ReadTimeout { head_ok_len: Option<u64> },
        Truncated { total_len: usize, send_bytes: usize },
        WrongContentLength { declared_len: usize, body: Vec<u8> },
    }

    async fn spawn_fixture_server(mode: FixtureMode) -> (String, std::sync::Arc<std::sync::atomic::AtomicUsize>) {
        use std::sync::atomic::{AtomicUsize, Ordering};
        use std::sync::Arc;
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let get_hits = Arc::new(AtomicUsize::new(0));
        let hits_bg = get_hits.clone();
        tokio::spawn(async move {
            loop {
                let Ok((mut sock, _)) = listener.accept().await else { break; };
                let mode = mode.clone();
                let hits = hits_bg.clone();
                tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    let n = match sock.read(&mut buf).await {
                        Ok(n) if n > 0 => n,
                        _ => return,
                    };
                    let req = String::from_utf8_lossy(&buf[..n]);
                    let is_head = req.starts_with("HEAD ");
                    if !is_head {
                        hits.fetch_add(1, Ordering::SeqCst);
                    }
                    match mode {
                        FixtureMode::Ok { body, head_delay_ms, chunked } => {
                            if is_head {
                                if head_delay_ms > 0 {
                                    tokio::time::sleep(Duration::from_millis(head_delay_ms)).await;
                                }
                                let hdr = format!(
                                    "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                                    body.len()
                                );
                                let _ = sock.write_all(hdr.as_bytes()).await;
                            } else if chunked {
                                let _ = sock.write_all(b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n").await;
                                let _ = sock.write_all(format!("{:x}\r\n", body.len()).as_bytes()).await;
                                let _ = sock.write_all(&body).await;
                                let _ = sock.write_all(b"\r\n0\r\n\r\n").await;
                            } else {
                                let hdr = format!(
                                    "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                                    body.len()
                                );
                                let _ = sock.write_all(hdr.as_bytes()).await;
                                let _ = sock.write_all(&body).await;
                            }
                        }
                        FixtureMode::NotFound => {
                            let _ = sock.write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\nConnection: close\r\n\r\nnot found").await;
                        }
                        FixtureMode::ReadTimeout { head_ok_len } => {
                            if is_head {
                                if let Some(len) = head_ok_len {
                                    let hdr = format!("HTTP/1.1 200 OK\r\nContent-Length: {len}\r\nConnection: close\r\n\r\n");
                                    let _ = sock.write_all(hdr.as_bytes()).await;
                                } else {
                                    tokio::time::sleep(Duration::from_secs(2)).await;
                                }
                            } else {
                                tokio::time::sleep(Duration::from_secs(2)).await;
                            }
                        }
                        FixtureMode::Truncated { total_len, send_bytes } => {
                            if is_head {
                                let hdr = format!("HTTP/1.1 200 OK\r\nContent-Length: {total_len}\r\nConnection: close\r\n\r\n");
                                let _ = sock.write_all(hdr.as_bytes()).await;
                            } else {
                                let hdr = format!("HTTP/1.1 200 OK\r\nContent-Length: {total_len}\r\nConnection: close\r\n\r\n");
                                let _ = sock.write_all(hdr.as_bytes()).await;
                                let part = valid_test_exe(send_bytes);
                                let _ = sock.write_all(&part).await;
                                let _ = sock.shutdown().await;
                            }
                        }
                        FixtureMode::WrongContentLength { declared_len, body } => {
                            let hdr = format!("HTTP/1.1 200 OK\r\nContent-Length: {declared_len}\r\nConnection: close\r\n\r\n");
                            let _ = sock.write_all(hdr.as_bytes()).await;
                            if !is_head {
                                let _ = sock.write_all(&body).await;
                            }
                        }
                    }
                });
            }
        });
        (format!("http://{addr}/YT.Downloader.exe"), get_hits)
    }

    #[test]
    fn malformed_digest_is_rejected_by_verify_update_digest() {
        let tmp = std::env::temp_dir().join(format!("ytdl_bad_dig_{}", uuid::Uuid::new_v4()));
        fs::write(&tmp, valid_test_exe(128)).unwrap();
        assert!(verify_update_digest(&tmp, Some("sha256:bad")).is_err());
        assert!(verify_update_digest(&tmp, Some("not-a-digest")).is_err());
        let _ = fs::remove_file(tmp);
    }

    #[tokio::test]
    async fn picks_fastest_mirror_by_head_rtt() {
        use std::sync::atomic::Ordering;
        let body = valid_test_exe(4096);
        let digest = sha256_tag(&body);
        let (pl_url, pl_hits) = spawn_fixture_server(FixtureMode::Ok { body: body.clone(), head_delay_ms: 250, chunked: false }).await;
        let (nl_url, nl_hits) = spawn_fixture_server(FixtureMode::Ok { body: body.clone(), head_delay_ms: 0, chunked: false }).await;
        let (gh_url, gh_hits) = spawn_fixture_server(FixtureMode::Ok { body: body.clone(), head_delay_ms: 0, chunked: false }).await;

        let tmp = std::env::temp_dir().join(format!("ytdl_fastest_{}", uuid::Uuid::new_v4()));
        let res = download_release_exe_with_sources_in_dir(
            &tmp,
            &[pl_url, nl_url],
            &gh_url,
            "v1.3.4",
            Some(body.len() as u64),
            "none",
            Some(&digest),
            1024,
            Duration::from_secs(2),
            Duration::from_secs(2),
            |_, _| {},
        )
        .await
        .expect("fastest mirror download should succeed");
        assert!(res.is_file());
        assert_eq!(nl_hits.load(Ordering::SeqCst), 1);
        assert_eq!(pl_hits.load(Ordering::SeqCst), 0);
        assert_eq!(gh_hits.load(Ordering::SeqCst), 0);
        let _ = fs::remove_dir_all(&tmp);
    }

    #[tokio::test]
    async fn falls_back_across_mirror_404_timeout_truncated_wrong_size_wrong_sha256_to_github() {
        use std::sync::atomic::Ordering;
        let good = valid_test_exe(4096);
        let good_digest = sha256_tag(&good);
        let mut wrong_sha = good.clone();
        wrong_sha[100] ^= 0xFF;

        let cases = vec![
            ("404", FixtureMode::NotFound),
            ("timeout", FixtureMode::ReadTimeout { head_ok_len: Some(good.len() as u64) }),
            ("truncated", FixtureMode::Truncated { total_len: good.len(), send_bytes: good.len() / 2 }),
            ("wrong_content_length", FixtureMode::WrongContentLength { declared_len: good.len() + 100, body: vec![b'Z'; good.len() + 100] }),
            ("wrong_chunked_size", FixtureMode::Ok { body: valid_test_exe(good.len() + 64), head_delay_ms: 0, chunked: true }),
            ("wrong_sha256", FixtureMode::Ok { body: wrong_sha, head_delay_ms: 0, chunked: false }),
        ];

        for (label, mirror_mode) in cases {
            let (mirror_url, _) = spawn_fixture_server(mirror_mode.clone()).await;
            let (gh_url, gh_hits) = spawn_fixture_server(FixtureMode::Ok { body: good.clone(), head_delay_ms: 0, chunked: false }).await;
            let tmp = std::env::temp_dir().join(format!("ytdl_fb_{label}_{}", uuid::Uuid::new_v4()));
            let out = download_release_exe_with_sources_in_dir(
                &tmp,
                &[mirror_url],
                &gh_url,
                "v1.3.4",
                Some(good.len() as u64),
                "none",
                Some(&good_digest),
                1024,
                Duration::from_millis(600),
                Duration::from_millis(350),
                |_, _| {},
            )
            .await
            .unwrap_or_else(|e| panic!("fallback failed for case {label}: {e}"));
            assert!(out.is_file(), "missing output for {label}");
            assert!(verify_update_digest(&out, Some(&good_digest)).is_ok(), "bad digest for {label}");
            assert_eq!(gh_hits.load(Ordering::SeqCst), 1, "expected GitHub fallback for {label}");
            let _ = fs::remove_dir_all(&tmp);

            // Also confirm that when ALL sources fail the same way, Err is returned and nothing is staged.
            let (m_fail, _) = spawn_fixture_server(mirror_mode.clone()).await;
            let (gh_fail, _) = spawn_fixture_server(mirror_mode).await;
            let tmp2 = std::env::temp_dir().join(format!("ytdl_allfail_{label}_{}", uuid::Uuid::new_v4()));
            let res = download_release_exe_with_sources_in_dir(
                &tmp2,
                &[m_fail],
                &gh_fail,
                "v1.3.4",
                Some(good.len() as u64),
                "none",
                Some(&good_digest),
                1024,
                Duration::from_millis(600),
                Duration::from_millis(350),
                |_, _| {},
            )
            .await;
            assert!(res.is_err(), "expected Err when all sources fail ({label})");
            assert!(!staged_exe_path(&tmp2, "v1.3.4").exists(), "staged exe must not exist ({label})");
            assert!(!tmp2.join("YT.Downloader-v1.3.4.exe.part").exists(), ".part must be deleted ({label})");
            let _ = fs::remove_dir_all(&tmp2);
        }
    }

    #[tokio::test]
    async fn corrupted_cache_is_rejected_and_removed() {
        let good = valid_test_exe(4096);
        let good_digest = sha256_tag(&good);
        let mut bad = good.clone();
        bad[50] ^= 0xAA;

        let tmp = std::env::temp_dir().join(format!("ytdl_cache_{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&tmp).unwrap();
        let cached = staged_exe_path(&tmp, "v1.3.4");
        fs::write(&cached, &bad).unwrap();
        assert!(!trusted_cached_update(&cached, Some(good.len() as u64), 1024, Some(&good_digest)));

        // When all sources fail, corrupted cache must be deleted and never returned.
        let (fail_url, _) = spawn_fixture_server(FixtureMode::NotFound).await;
        let err = download_release_exe_with_sources_in_dir(
            &tmp,
            &[],
            &fail_url,
            "v1.3.4",
            Some(good.len() as u64),
            "none",
            Some(&good_digest),
            1024,
            Duration::from_millis(400),
            Duration::from_millis(400),
            |_, _| {},
        )
        .await;
        assert!(err.is_err());
        assert!(!cached.exists(), "corrupted cache must be removed on failed refresh");

        // When a valid source is available, corrupted cache is replaced cleanly.
        fs::write(&cached, &bad).unwrap();
        let (ok_url, _) = spawn_fixture_server(FixtureMode::Ok { body: good.clone(), head_delay_ms: 0, chunked: false }).await;
        let refreshed = download_release_exe_with_sources_in_dir(
            &tmp,
            &[],
            &ok_url,
            "v1.3.4",
            Some(good.len() as u64),
            "none",
            Some(&good_digest),
            1024,
            Duration::from_millis(400),
            Duration::from_millis(400),
            |_, _| {},
        )
        .await
        .expect("refresh after corrupted cache should succeed");
        assert!(verify_update_digest(&refreshed, Some(&good_digest)).is_ok());
        let _ = fs::remove_dir_all(&tmp);
    }

    #[test]
    fn swap_script_never_overwrites_backup_and_verifies_copy_size() {
        let script = build_windows_swap_script(
            Path::new(r"C:\Apps\YT Downloader.exe"),
            Path::new(r"C:\Apps\staged.exe"),
            9999,
        );
        assert!(script.contains("$backedUp = $false"));
        assert!(script.contains("-not $backedUp"));
        assert!(script.contains("Remove-Item -LiteralPath $backup -Force"));
        assert!(script.contains("$backedUp -and (Test-Path -LiteralPath $backup)"));
        assert!(script.contains("$tmpNew = \"$target.new\""));
        assert!(script.contains("$expectedLen"));
        assert!(script.contains("$confirmed = $false"));
        assert!(script.contains("-or -not $confirmed"));
    }
}
