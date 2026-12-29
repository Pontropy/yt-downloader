//! Offline processing only. Inputs are resolved against the indexed library in state.rs.
use crate::runtime_bundle::{
    configure_hidden_tokio_command, find_ffmpeg_bin, find_ffprobe_bin, run_command_with_timeout,
};
use serde_json::Value;
use std::path::{Path, PathBuf};
use tokio::process::Command;

fn input(src: &Path, probe: bool, seek_ms: u64) -> Result<Command, String> {
    if !src.is_file() {
        return Err("Нет локального файла".into());
    }
    let bin = if probe {
        find_ffprobe_bin()
    } else {
        find_ffmpeg_bin()
    }
    .ok_or("Не найден FFmpeg или FFprobe")?;
    let mut c = Command::new(bin);
    configure_hidden_tokio_command(&mut c);
    c.kill_on_drop(true);
    if !probe {
        c.args(["-nostdin", "-n"]);
    }
    c.args(["-v", "error", "-protocol_whitelist", "file,pipe"]);
    if seek_ms > 0 {
        c.args(["-ss", &format!("{:.3}", seek_ms as f64 / 1000.)]);
    }
    c.arg("-i").arg(src);
    Ok(c)
}
async fn output(mut cmd: Command) -> Result<Vec<u8>, String> {
    let out = run_command_with_timeout(
        &mut cmd,
        600,
        "Обработка заняла больше 10 минут",
        "Не удалось запустить FFmpeg. ",
    )
    .await?;
    if !out.status.success() {
        return Err("Не удалось обработать файл. Проверьте дорожку и формат.".into());
    }
    Ok(out.stdout)
}
pub async fn inspect(src: &Path) -> Result<Value, String> {
    let mut c = input(src, true, 0)?;
    c.args(["-show_entries","format=duration:stream=codec_name,codec_type:chapter=start_time,end_time:chapter_tags=title","-of","json"]);
    serde_json::from_slice(&output(c).await?).map_err(|_| "Не удалось прочитать главы".to_string())
}
pub async fn fingerprint(src: &Path) -> Result<String, String> {
    let mut c = input(src, false, 0)?;
    c.args([
        "-map",
        "0:a:0",
        "-c:a",
        "pcm_s16le",
        "-f",
        "hash",
        "-hash",
        "sha256",
        "-",
    ]);
    let s = String::from_utf8_lossy(&output(c).await?).trim().to_owned();
    let digest = s
        .strip_prefix("SHA256=")
        .filter(|h| h.len() == 64 && h.bytes().all(|b| b.is_ascii_hexdigit()))
        .ok_or("Не удалось сравнить звук")?;
    if digest.starts_with("e3b0c44298fc1c14") {
        return Err("Пустая аудиодорожка".into());
    }
    Ok(digest.into())
}

pub async fn export(
    src: &Path,
    dir: &Path,
    audio: bool,
    start: u64,
    end: u64,
) -> Result<PathBuf, String> {
    let meta = inspect(src).await?;
    let duration = meta["format"]["duration"]
        .as_str()
        .and_then(|v| v.parse::<f64>().ok())
        .unwrap_or_default();
    let codec = meta["streams"]
        .as_array()
        .and_then(|v| v.iter().find(|s| s["codec_type"] == "audio"))
        .and_then(|s| s["codec_name"].as_str())
        .unwrap_or_default();
    let ext = if audio {
        match codec {
            "opus" => "opus",
            "mp3" => "mp3",
            "flac" => "flac",
            "vorbis" => "ogg",
            "" => return Err("В видео нет звука".into()),
            _ => "m4a",
        }
    } else {
        if start >= end
            || end > 86_400_000
            || duration > 0.0 && end as f64 > duration * 1000.0 + 500.0
        {
            return Err("Проверьте начало и конец клипа".into());
        }
        "mp4"
    };
    let stem = src
        .file_stem()
        .unwrap_or_default()
        .to_string_lossy()
        .chars()
        .take(75)
        .collect::<String>();
    let action = if audio { "Аудио" } else { "Клип" };
    let nonce = uuid::Uuid::new_v4().simple().to_string();
    let name = format!("{stem} - {action} {}.{ext}", &nonce[..8]);
    std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
    let dst = dir.join(name);
    let stage = dir.join(format!(".yt_stage_{nonce}"));
    std::fs::create_dir(&stage).map_err(|e| e.to_string())?;
    let tmp = stage.join(format!("local.{ext}"));
    let result = async {
        let mut c = input(src, false, if audio { 0 } else { start })?;
        c.args(["-map_chapters", "-1"]);
        if audio {
            c.args(["-map", "0:a:0", "-vn", "-c:a"]);
            if ext == "m4a" && !matches!(codec, "aac" | "alac") {
                c.args(["aac", "-b:a", "192k"]);
            } else {
                c.arg("copy");
            }
        } else {
            c.args([
                "-t",
                &format!("{:.3}", (end - start) as f64 / 1000.),
                "-map",
                "0:v:0",
                "-map",
                "0:a:0?",
                "-c:v",
                "libx264",
                "-preset",
                "veryfast",
                "-crf",
                "20",
                "-pix_fmt",
                "yuv420p",
                "-vf",
                "pad=ceil(iw/2)*2:ceil(ih/2)*2",
                "-c:a",
                "aac",
                "-movflags",
                "+faststart",
            ]);
        }
        c.arg(&tmp);
        output(c).await?;
        if !tmp.metadata().is_ok_and(|m| m.len() > 0) || dst.exists() {
            return Err("Не удалось создать копию".into());
        }
        std::fs::rename(&tmp, &dst).map_err(|e| e.to_string())?;
        Ok(dst)
    }
    .await;
    let _ = std::fs::remove_file(tmp);
    let _ = std::fs::remove_dir(stage);
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    #[tokio::test]
    async fn local_audio_and_clip_using_real_ffmpeg() {
        let (Some(bin), Some(_)) = (find_ffmpeg_bin(), find_ffprobe_bin()) else {
            return;
        };
        let dir = std::env::temp_dir().join(uuid::Uuid::new_v4().simple().to_string());
        std::fs::create_dir(&dir).unwrap();
        let video = dir.join("Тест видео.mp4");
        let mut c = Command::new(bin);
        configure_hidden_tokio_command(&mut c);
        c.args([
            "-nostdin",
            "-v",
            "error",
            "-f",
            "lavfi",
            "-i",
            "color=size=128x80:rate=25:duration=3",
            "-f",
            "lavfi",
            "-i",
            "sine=frequency=440:duration=3",
            "-c:v",
            "libx264",
            "-c:a",
            "aac",
        ])
        .arg(&video);
        output(c).await.unwrap();
        let before = std::fs::read(&video).unwrap();
        let audio = export(&video, &dir, true, 0, 0).await.unwrap();
        assert_eq!(
            fingerprint(&video).await.unwrap(),
            fingerprint(&audio).await.unwrap()
        );
        assert!(export(&video, &dir, false, 1000, 900).await.is_err());
        let clip = export(&video, &dir, false, 1000, 2000).await.unwrap();
        let dur = inspect(&clip).await.unwrap()["format"]["duration"]
            .as_str()
            .unwrap()
            .parse::<f64>()
            .unwrap();
        assert!((dur - 1.).abs() < 0.1);
        assert_ne!(
            fingerprint(&clip).await.unwrap(),
            fingerprint(&audio).await.unwrap()
        );
        assert_eq!(before, std::fs::read(&video).unwrap());
        if Path::new(&crate::runtime_bundle::find_ytdlp_bin()).is_file() {
            resume_from_localhost(before, &dir).await;
        }
        std::fs::remove_dir_all(dir).unwrap();
    }
}

#[cfg(test)]
async fn resume_from_localhost(data: Vec<u8>, dir: &Path) {
    use crate::downloader::{run_download_task, DownloadProgressEvent, QueueItem};
    use crate::recovery;
    use std::sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    };
    use tokio::{
        io::{AsyncReadExt, AsyncWriteExt},
        net::TcpListener,
    };
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    let mut q = QueueItem {
        resume_id: uuid::Uuid::new_v4().to_string(),
        item_id: 5,
        section: "video".into(),
        quality: "max".into(),
        audio: "original".into(),
        url: format!("http://127.0.0.1:{port}/resume.mp4"),
        status: "downloading".into(),
        output_dir: dir.display().to_string(),
        ..Default::default()
    };
    let folder = recovery::stage(&q);
    std::fs::create_dir(&folder).unwrap();
    std::fs::write(folder.join(".queue-owned"), b"v1").unwrap();
    let cut = 4096;
    std::fs::write(folder.join("resume.mp4.part"), &data[..cut]).unwrap();
    let store = dir.join("pending.json");
    recovery::save(&store, &[q]).unwrap();
    q = recovery::load(&store).pop().unwrap();
    assert_eq!(q.status, "error");
    q.status = "downloading".into();
    let range = Arc::new(AtomicBool::new(false));
    let observed = range.clone();
    let bytes = data.clone();
    let server = tokio::spawn(async move {
        while let Ok((mut sock, _)) = listener.accept().await {
            let bytes = bytes.clone();
            let observed = observed.clone();
            tokio::spawn(async move {
                let mut buf = [0; 8192];
                let n = sock.read(&mut buf).await.unwrap_or_default();
                let req = String::from_utf8_lossy(&buf[..n]).to_ascii_lowercase();
                let mut start = 0;
                let mut status = "200 OK".to_string();
                if req.contains("range: bytes=4096-") {
                    start = cut;
                    observed.store(true, Ordering::SeqCst);
                    status = format!(
                        "206 Partial Content\r\nContent-Range: bytes {start}-{}/{}",
                        bytes.len() - 1,
                        bytes.len()
                    );
                }
                let header=format!("HTTP/1.1 {status}\r\nConnection: close\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\nContent-Length: {}\r\n\r\n",bytes.len()-start);
                let _ = sock.write_all(header.as_bytes()).await;
                if !req.starts_with("head ") {
                    let _ = sock.write_all(&bytes[start..]).await;
                }
            });
        }
    });
    let mut dest = None;
    let mut error = None;
    run_download_task(
        q,
        "direct".to_string(),
        "none".to_string(),
        None,
        Arc::new(tokio::sync::Notify::new()),
        Arc::new(AtomicBool::new(false)),
        Arc::new(AtomicBool::new(false)),
        |event| {
            if let DownloadProgressEvent::Finished {
                file_path,
                error_message,
                ..
            } = event
            {
                dest = file_path;
                error = error_message
            }
        },
    )
    .await;
    server.abort();
    assert!(error.is_none(), "{error:?}");
    assert!(
        range.load(Ordering::SeqCst),
        "server never received Range header"
    );
    assert_eq!(std::fs::read(dest.unwrap()).unwrap(), data);
    assert!(!folder.exists());
}
