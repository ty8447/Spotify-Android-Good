//! Cache of Vibe DJ analyses: one small JSON file per track under `files_dir/vibedj/` (~0.5–3 KB
//! each, so 5 000 songs take under 15 MB), an in-memory LRU in front, and failure markers so
//! unplayable tracks aren't retried for a week.

use super::analysis::{Analysis, VERSION};
use crate::runtime;
use lru::LruCache;
use parking_lot::Mutex;
use std::num::NonZeroUsize;
use std::path::PathBuf;
use std::sync::{Arc, LazyLock};

const RETRY_FAILED_MS: i64 = 7 * 24 * 3600 * 1000;

static MEM: LazyLock<Mutex<LruCache<String, Arc<Analysis>>>> =
    LazyLock::new(|| Mutex::new(LruCache::new(NonZeroUsize::new(1024).expect("non-zero"))));

fn dir() -> Option<PathBuf> {
    runtime::is_initialized().then(|| runtime::config().files_dir.join("vibedj"))
}

/// Whether a song wants (re)analysis: never analyzed, or analyzed before the sound fingerprint.
pub(crate) fn needs_analysis(uri: &str) -> bool {
    get(uri).is_none_or(|a| a.sound.is_empty())
}

/// A file of Vibe DJ's own (in its folder), by name.
pub(crate) fn path(name: &str) -> Option<PathBuf> {
    Some(dir()?.join(name))
}

/// File stem for a track URI (`spotify:track:<id>` → `<id>`; anything else is sanitized).
fn stem(uri: &str) -> String {
    uri.rsplit(':').next().unwrap_or(uri).chars().filter(char::is_ascii_alphanumeric).collect()
}

pub(crate) fn get(uri: &str) -> Option<Arc<Analysis>> {
    if let Some(a) = MEM.lock().get(uri) {
        return Some(a.clone());
    }
    let path = dir()?.join(format!("{}.json", stem(uri)));
    let bytes = std::fs::read(path).ok()?;
    let a: Analysis = serde_json::from_slice(&bytes).ok()?;
    if a.v != VERSION {
        return None;
    }
    let a = Arc::new(a);
    MEM.lock().put(uri.to_string(), a.clone());
    Some(a)
}

pub(crate) fn put(uri: &str, analysis: Analysis) -> Arc<Analysis> {
    let a = Arc::new(analysis);
    MEM.lock().put(uri.to_string(), a.clone());
    if let Some(dir) = dir() {
        let write = || -> std::io::Result<()> {
            std::fs::create_dir_all(&dir)?;
            let path = dir.join(format!("{}.json", stem(uri)));
            let tmp = path.with_extension("tmp");
            std::fs::write(&tmp, serde_json::to_vec(&*a).unwrap_or_default())?;
            std::fs::rename(tmp, path)
        };
        if let Err(e) = write() {
            log::warn!("vibe dj cache: {e}");
        }
    }
    a
}

/// A song's tempo and key from any analysis kept, even of an older version (they don't change
/// between versions): a quick first guess before the song is analyzed again.
pub(crate) fn sketch(uri: &str) -> Option<crate::catalog::mix::Attrs> {
    #[derive(serde::Deserialize)]
    struct Sketch {
        bpm: f32,
        key: u8,
        minor: bool,
    }
    if let Some(a) = MEM.lock().peek(uri) {
        return Some(crate::catalog::mix::Attrs { bpm: a.bpm, camelot: Some((super::analysis::camelot_number(a.key, a.minor), a.minor)) });
    }
    let bytes = std::fs::read(dir()?.join(format!("{}.json", stem(uri)))).ok()?;
    let s: Sketch = serde_json::from_slice(&bytes).ok()?;
    Some(crate::catalog::mix::Attrs { bpm: s.bpm, camelot: Some((super::analysis::camelot_number(s.key, s.minor), s.minor)) })
}

/// Spotify's tempo and key of songs, kept between sessions (`attrs.json`).
/// A song's vocal activity from Spotify, kept next to its analysis.
pub(crate) fn save_vocals(uri: &str, v: &crate::catalog::mix::Vocals) {
    if let Some(dir) = dir() {
        let _ = std::fs::create_dir_all(&dir);
        let _ = std::fs::write(dir.join(format!("{}.vocals.json", stem(uri))), serde_json::to_vec(v).unwrap_or_default());
    }
}

pub(crate) fn load_vocals(uri: &str) -> Option<crate::catalog::mix::Vocals> {
    serde_json::from_slice(&std::fs::read(dir()?.join(format!("{}.vocals.json", stem(uri)))).ok()?).ok()
}

/// Spotify's mix points of a song, kept beside its analysis (sets on the downloads offline).
pub(crate) fn save_cues(uri: &str, c: &crate::catalog::mix::Cues) {
    if let Some(dir) = dir() {
        let _ = std::fs::create_dir_all(&dir);
        let _ = std::fs::write(dir.join(format!("{}.cues.json", stem(uri))), serde_json::to_vec(c).unwrap_or_default());
    }
}

pub(crate) fn load_cues(uri: &str) -> Option<crate::catalog::mix::Cues> {
    serde_json::from_slice(&std::fs::read(dir()?.join(format!("{}.cues.json", stem(uri)))).ok()?).ok()
}

pub(crate) fn load_attrs() -> Vec<(String, crate::catalog::mix::Attrs)> {
    dir().and_then(|d| std::fs::read(d.join("attrs.json")).ok()).and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

pub(crate) fn save_attrs(known: &[(String, crate::catalog::mix::Attrs)]) {
    let Some(dir) = dir() else { return };
    let write = || -> std::io::Result<()> {
        std::fs::create_dir_all(&dir)?;
        let tmp = dir.join("attrs.tmp");
        std::fs::write(&tmp, serde_json::to_vec(known).unwrap_or_default())?;
        std::fs::rename(tmp, dir.join("attrs.json"))
    };
    if let Err(e) = write() {
        log::warn!("vibe dj attrs: {e}");
    }
}

/// `transient` (it timed out rather than being unavailable): tried again after an hour, not a week.
pub(crate) fn mark_failed(uri: &str, transient: bool) {
    if let Some(dir) = dir() {
        let at = crate::connect::now_ms() - if transient { RETRY_FAILED_MS - 3600 * 1000 } else { 0 };
        let _ = std::fs::create_dir_all(&dir);
        let _ = std::fs::write(dir.join(format!("{}.failed", stem(uri))), at.to_string());
    }
}

pub(crate) fn failed_recently(uri: &str) -> bool {
    let Some(dir) = dir() else { return false };
    std::fs::read_to_string(dir.join(format!("{}.failed", stem(uri))))
        .ok()
        .and_then(|s| s.trim().parse::<i64>().ok())
        .is_some_and(|at| crate::connect::now_ms() - at < RETRY_FAILED_MS)
}

/// (analyzed tracks, bytes on disk).
/// Songs analyzed, the folder's size, and how many analyses have the sound fingerprint.
pub(crate) fn info() -> (usize, u64, usize) {
    let Some(dir) = dir() else { return (0, 0, 0) };
    let Ok(entries) = std::fs::read_dir(dir) else { return (0, 0, 0) };
    entries.flatten().fold((0, 0, 0), |(n, b, s), e| {
        let size = e.metadata().map(|m| m.len()).unwrap_or(0);
        let name = e.file_name().to_string_lossy().into_owned();
        // An analysis: <id>.json (not the vocals, attributes or review files).
        if !name.ends_with(".json") || name.ends_with(".vocals.json") || name.ends_with(".cues.json") || name == "attrs.json" || name == "review.json" {
            return (n, b + size, s);
        }
        let sound = std::fs::read_to_string(e.path()).is_ok_and(|t| t.contains("\"sound\":[") && !t.contains("\"sound\":[]"));
        (n + 1, b + size, s + usize::from(sound))
    })
}

pub(crate) fn clear() {
    MEM.lock().clear();
    if let Some(dir) = dir() {
        let _ = std::fs::remove_dir_all(dir);
    }
}
