//! Durable user-confirmed recovery. A process restart never starts a network request.
use crate::downloader::QueueItem;
use std::{
    fs,
    io::{self, Write},
    path::Path,
};

fn restorable(q: &QueueItem) -> bool {
    if !matches!(q.status.as_str(), "pending" | "downloading" | "error") {
        return false;
    }
    let Ok(url) = url::Url::parse(&q.url) else {
        return false;
    };
    matches!(url.scheme(), "http" | "https" | "spotify-match")
        && url.username().is_empty()
        && url.password().is_none()
        && !url.query_pairs().any(|(k, _)| {
            matches!(
                k.to_ascii_lowercase().as_str(),
                "signature"
                    | "sig"
                    | "key"
                    | "token"
                    | "auth"
                    | "access_token"
                    | "secret_token"
                    | "x-amz-signature"
            )
        })
}
pub fn save(path: &Path, queue: &[QueueItem]) -> io::Result<()> {
    let clean: Vec<_> = queue
        .iter()
        .filter(|q| restorable(q))
        .map(|q| {
            let mut item = q.clone();
            item.po_token = None;
            item.thumbnail_url = None;
            item.error = None;
            if let Some(tags) = &mut item.metadata_overrides {
                tags.cover_local_path = None;
                if tags
                    .cover_url
                    .as_ref()
                    .is_some_and(|s| s.contains('?') || !s.starts_with("https://"))
                {
                    tags.cover_url = None;
                }
            }
            item.stage_label.clear();
            item.percent = None;
            item.filename = None;
            item
        })
        .collect();
    if let Some(dir) = path.parent() {
        fs::create_dir_all(dir)?
    }
    let tmp = path.with_extension("tmp");
    let mut f = fs::File::create(&tmp)?;
    serde_json::to_writer(&mut f, &clean)?;
    f.flush()?;
    f.sync_all()?;
    drop(f);
    fs::rename(tmp, path)
}
pub fn load(path: &Path) -> Vec<QueueItem> {
    if !fs::metadata(path).is_ok_and(|m| m.len() <= 16 * 1024 * 1024) {
        return vec![];
    }
    let mut rows: Vec<QueueItem> = fs::read(path)
        .ok()
        .and_then(|b| serde_json::from_slice(&b).ok())
        .unwrap_or_default();
    let mut ids = std::collections::HashSet::new();
    let mut stages = std::collections::HashSet::new();
    rows.retain(|q| {
        stages.insert(q.resume_id.clone())
            && restorable(q)
            && q.item_id > 0
            && q.item_id < (1u64 << 52)
            && ids.insert(q.item_id)
            && uuid::Uuid::parse_str(&q.resume_id).is_ok()
            && !q.output_dir.is_empty()
    });
    for q in &mut rows {
        q.status = "error".into();
        q.stage_label = "Прервано · можно продолжить".into();
        q.po_token = None;
        q.error = None;
    }
    rows
}
pub fn stage(item: &QueueItem) -> std::path::PathBuf {
    let id = uuid::Uuid::parse_str(&item.resume_id).unwrap_or_else(|_| uuid::Uuid::new_v4());
    Path::new(&item.output_dir).join(format!(".yt_stage_{id}"))
}
pub fn discard(item: &QueueItem) {
    let dir = stage(item);
    if !dir.is_symlink() && dir.join(".queue-owned").is_file() {
        let _ = fs::remove_dir_all(dir);
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn pending_survive_without_sessions() {
        let dir = std::env::temp_dir().join(uuid::Uuid::new_v4().to_string());
        let file = dir.join("jobs.json");
        let q = QueueItem {
            item_id: 3,
            resume_id: uuid::Uuid::new_v4().to_string(),
            url: "https://youtu.be/abcd1234".into(),
            status: "downloading".into(),
            output_dir: dir.to_string_lossy().to_string(),
            po_token: Some("secret".into()),
            ..Default::default()
        };
        save(
            &file,
            &[
                q.clone(),
                QueueItem {
                    status: "done".into(),
                    item_id: 4,
                    ..q.clone()
                },
                QueueItem {
                    url: "https://example.com/?token=secret".into(),
                    item_id: 5,
                    ..q.clone()
                },
            ],
        )
        .unwrap();
        let v = load(&file);
        assert_eq!(v.len(), 1);
        assert_eq!(v[0].status, "error");
        assert_eq!(stage(&q), stage(&v[0]));
        assert!(!fs::read_to_string(&file).unwrap().contains("secret"));
        fs::write(&file, b"{").unwrap();
        assert!(load(&file).is_empty());
        let _ = fs::remove_dir_all(dir);
    }
}
