//! Transition review, a developer tool: each mix as it was planned and what it was planned from
//! (both songs' analysis around the mix point, the reasons, the settings), rated in the app and
//! exported for tuning. Optionally it skips through songs: 30 s after each mix, on to 30 s before
//! the next. Off unless switched on. It lives here and in the app's `ReviewPanel.kt`; `mod.rs`
//! only calls [`record`], [`missed`], [`mixed`] and [`skip_to`], and routes `dj.review.*`.

use super::analysis::Analysis;
use super::planner::{self, Pick, Prefs, Transition};
use super::{store, Planned};
use crate::error::{AppError, AppResult};
use parking_lot::Mutex;
use serde::Deserialize;
use serde_json::{json, Value};
use std::sync::LazyLock;

/// Which planner made the mixes (rounds of ratings are compared by it): v2 is the sound
/// fingerprint in song choice and the transition decision tree.
const PLANNER: &str = "v3";

/// How much of each song plays around a mix when skipping (ms).
const AROUND_MS: f64 = 30_000.0;

#[derive(Default)]
struct Review {
    loaded: bool,
    on: bool,
    skip: bool,
    entries: Vec<Value>,
    /// After a mix: the song and its position until which it plays on before a skip.
    hold: Option<(String, f64)>,
    /// The song a skip was last made in (one skip per song).
    skipped_in: Option<String>,
    /// The mix being played again (not captured a second time).
    replaying: Option<u64>,
}

static R: LazyLock<Mutex<Review>> = LazyLock::new(|| Mutex::new(Review::default()));

fn with<T>(f: impl FnOnce(&mut Review) -> T) -> T {
    let mut r = R.lock();
    if !r.loaded {
        r.loaded = true;
        if let Some(v) = store::path("review.json").and_then(|p| std::fs::read(p).ok()).and_then(|b| serde_json::from_slice::<Value>(&b).ok()) {
            r.on = v["on"].as_bool().unwrap_or(false);
            r.skip = v["skip"].as_bool().unwrap_or(false);
            r.entries = v["entries"].as_array().cloned().unwrap_or_default();
        }
    }
    f(&mut r)
}

fn save(r: &Review) {
    let Some(path) = store::path("review.json") else { return };
    let doc = json!({ "on": r.on, "skip": r.skip, "entries": r.entries });
    let tmp = path.with_extension("tmp");
    if let Some(dir) = path.parent() {
        let _ = std::fs::create_dir_all(dir);
    }
    if std::fs::write(&tmp, serde_json::to_vec(&doc).unwrap_or_default()).is_ok() {
        let _ = std::fs::rename(tmp, path);
    }
}

/// One song around a bar: what the planner saw there.
fn side(uri: &str, name: &str, artist: &str, x: Option<&Analysis>, bar: Option<usize>) -> Value {
    let Some(x) = x else { return json!({ "uri": uri, "name": name, "artist": artist, "analyzed": false }) };
    let around = |f: &dyn Fn(usize) -> f32, from: usize, to: usize| (from..to).map(|k| (f(k) * 100.0).round() / 100.0).collect::<Vec<_>>();
    let b = bar.unwrap_or(0);
    let lo = b.saturating_sub(4);
    json!({
        "uri": uri,
        "name": name,
        "artist": artist,
        "bpm": x.bpm,
        "key": x.camelot(),
        "keyConfidence": x.key_confidence,
        "loudnessDb": x.loudness_db,
        "durationMs": x.duration_ms,
        "energy": planner::body_energy(x),
        "vibe": x.vibe_mean,
        "texture": x.texture_mean,
        "timbre": x.timbre,
        "beatsGrid": matches!(x.beats, super::analysis::Beats::Grid { .. }),
        "bar": bar,
        "phrase": bar.and_then(|b| x.phrase_of(b)).map(|p| json!({ "kind": p.kind, "startBar": p.start_bar, "bars": p.bars })),
        "pulse": bar.and_then(|b| x.pulse_at(b)),
        "lead": around(&|k| x.lead_at(k), lo, b + 4),
        "bass": around(&|k| x.bass_at(k), lo, b + 4),
        "vibeHere": x.vibe_over(b..b + 4),
        "hasVocals": crate::catalog::mix::vocals_cached(uri).is_some(),
    })
}

fn bar_of(x: &Analysis, ms: f64) -> usize {
    x.bar_times_ms().partition_point(|t| *t <= ms).saturating_sub(1)
}

/// A mix armed: kept with what it was planned from (only while review is on).
pub(super) fn record(p: &Planned, a_name: &str, a_artist: &str, prefs: &Prefs) {
    with(|r| {
        if !r.on {
            return;
        }
        // Played again from the review: it's the mix already kept (and nothing else is captured
        // until it comes round).
        if let Some(id) = r.replaying {
            if r.entries.iter().any(|e| e["id"].as_u64() == Some(id) && e["b"]["uri"] == p.pick.uri.as_str()) {
                r.replaying = None;
            }
            return;
        }
        let t = &p.pick.transition;
        let (a, b) = (store::get(&p.a_uri), store::get(&p.pick.uri));
        let id = crate::connect::now_ms();
        r.entries.push(json!({
            "id": id,
            "at": id,
            "a": side(&p.a_uri, a_name, a_artist, a.as_deref(), a.as_deref().map(|x| bar_of(x, t.mix_start_ms))),
            "b": side(&p.pick.uri, &p.b_name, &p.b_artist, b.as_deref(), b.as_deref().map(|x| bar_of(x, t.entry_ms))),
            "transition": t,
            "reasons": p.pick.reasons,
            "score": p.pick.score,
            "planner": PLANNER,
            "soundSim": a.as_deref().zip(b.as_deref()).map(|(a, b)| planner::sound_sim(a, b)),
            // The songs weighed for this mix (best first), what else could have played.
            "alternatives": planner::LAST_SEARCH.lock().iter().map(|(uri, name, score, reasons)| json!({ "uri": uri, "name": name, "score": score, "reasons": reasons })).collect::<Vec<_>>(),
            "prefs": prefs,
            "missed": false,
            "done": false,
            "rating": Value::Null,
            "tags": [],
            "note": "",
        }));
        save(r);
    });
}

/// The armed mix didn't happen (a skip, a seek, deck B too late).
pub(super) fn missed(b_uri: &str) {
    with(|r| {
        if let Some(e) = r.entries.iter_mut().rev().find(|e| e["b"]["uri"] == b_uri) {
            e["missed"] = json!(true);
            save(r);
        }
    });
}

/// A mix done, the next song at `pos_ms`: it plays on [`AROUND_MS`] before a skip.
/// Also: the mix is over, so it's ready to rate.
pub(super) fn mixed(uri: &str, pos_ms: f64) {
    with(|r| {
        r.hold = Some((uri.to_string(), pos_ms + AROUND_MS));
        if let Some(e) = r.entries.iter_mut().rev().find(|e| e["b"]["uri"] == uri && e["done"] == false) {
            e["done"] = json!(true);
            save(r);
        }
    });
}

/// Skipping through: where to seek the playing song (30 s before its next mix's lead-in), once it
/// has played on 30 s after the last mix.
pub(super) fn skip_to(a_uri: &str, pos: f64, lead_in_ms: f64) -> Option<u64> {
    with(|r| {
        if !r.on || !r.skip || r.skipped_in.as_deref() == Some(a_uri) {
            return None;
        }
        let hold = r.hold.as_ref().filter(|(u, _)| u == a_uri).map_or(0.0, |(_, until)| *until);
        let to = lead_in_ms - AROUND_MS;
        (pos >= hold && to > pos + 5_000.0).then(|| {
            r.skipped_in = Some(a_uri.to_string());
            to as u64
        })
    })
}

/// A mix asked to play again that never came round: capture as usual.
pub(super) fn forget_replay() {
    with(|r| r.replaying = None);
}

/// A kept mix to play again: its first song, the plan, and the next song's name and artist. The
/// first song then plays from 15 s before the mix's lead-in (see `dj.review.replay`).
pub(super) fn replay(id: u64) -> Option<(String, Pick, String, String)> {
    with(|r| {
        let e = r.entries.iter().find(|e| e["id"].as_u64() == Some(id))?.clone();
        let transition: Transition = serde_json::from_value(e["transition"].clone()).ok()?;
        let reasons = serde_json::from_value(e["reasons"].clone()).unwrap_or_default();
        let s = |v: &Value| v.as_str().unwrap_or_default().to_string();
        let pick = Pick { uri: s(&e["b"]["uri"]), score: e["score"].as_f64().unwrap_or(0.0) as f32, transition, reasons };
        r.replaying = Some(id);
        r.skipped_in = Some(s(&e["a"]["uri"]));
        Some((s(&e["a"]["uri"]), pick, s(&e["b"]["name"]), s(&e["b"]["artist"])))
    })
}

/// Each planner's round of ratings in a line: how many, how many good or better and bad, and
/// the issues most tagged (the numbers to beat).
fn stats(rated: &[&Value]) -> Vec<String> {
    let mut rounds: Vec<(&str, Vec<&Value>)> = Vec::new();
    for e in rated.iter().rev() {
        let v = e["planner"].as_str().unwrap_or("v1");
        match rounds.iter_mut().find(|r| r.0 == v) {
            Some(r) => r.1.push(e),
            None => rounds.push((v, vec![e])),
        }
    }
    rounds
        .iter()
        .rev()
        .map(|(v, es)| {
            let n = es.len() as f32;
            let pct = |f: &dyn Fn(&Value) -> bool| (es.iter().filter(|e| f(e)).count() as f32 / n * 100.0).round();
            let rating = |e: &Value, r: &[&str]| e["rating"].as_str().is_some_and(|x| r.contains(&x));
            let mut counts = std::collections::BTreeMap::<&str, f32>::new();
            for t in es.iter().filter_map(|e| e["tags"].as_array()).flatten().filter_map(Value::as_str) {
                *counts.entry(t).or_default() += 1.0;
            }
            let mut tags: Vec<_> = counts.into_iter().collect();
            tags.sort_by(|x, y| y.1.total_cmp(&x.1));
            let top = tags.iter().take(3).map(|(t, c)| format!("{} {:.0}%", t.replace('_', " "), c / n * 100.0)).collect::<Vec<_>>().join(", ");
            format!("{v}: {n} rated · {:.0}% good+ · {:.0}% bad{}{top}", pct(&|e| rating(e, &["good", "amazing"])), pct(&|e| rating(e, &["bad"])), if top.is_empty() { "" } else { " · " })
        })
        .collect()
}

#[derive(Deserialize)]
struct Rate {
    id: u64,
    rating: Option<String>,
    #[serde(default)]
    tags: Vec<String>,
    #[serde(default)]
    note: String,
}

#[derive(Deserialize)]
struct Mode {
    on: bool,
    skip: bool,
}

pub(super) fn handle(method: &str, a: Value) -> AppResult<Value> {
    let bad = |e: serde_json::Error| AppError::invalid(format!("bad arguments: {e}"));
    match method {
        // The switches, the mixes heard and still to rate (not one still playing) and the ones rated
        // (newest first, 50 of each).
        "dj.review.state" => Ok(with(|r| {
            let (rated, pending): (Vec<&Value>, Vec<&Value>) =
                r.entries.iter().rev().filter(|e| e["done"] != false || e["missed"] == true).partition(|e| !e["rating"].is_null());
            json!({
                "on": r.on,
                "skip": r.skip,
                "total": r.entries.len(),
                "rated": rated.len(),
                // Mixes actually ready to rate now (heard, not yet rated). Unlike `total - rated`,
                // this excludes captured mixes still playing, so the "To rate" count is 0 when the
                // pending list is empty.
                "toRate": pending.len(),
                "pending": pending.into_iter().take(50).collect::<Vec<_>>(),
                "stats": stats(&rated),
                "reviewed": rated.into_iter().take(50).collect::<Vec<_>>(),
            })
        })),
        // A mix not heard (or not worth keeping).
        "dj.review.delete" => {
            let id = a["id"].as_u64().ok_or_else(|| AppError::invalid("bad arguments: id"))?;
            with(|r| {
                r.entries.retain(|e| e["id"].as_u64() != Some(id));
                save(r);
            });
            Ok(json!({}))
        }
        "dj.review.mode" => {
            let m: Mode = serde_json::from_value(a).map_err(bad)?;
            with(|r| {
                r.on = m.on;
                r.skip = m.skip;
                save(r);
            });
            Ok(json!({}))
        }
        "dj.review.rate" => {
            let x: Rate = serde_json::from_value(a).map_err(bad)?;
            with(|r| {
                if let Some(e) = r.entries.iter_mut().find(|e| e["id"].as_u64() == Some(x.id)) {
                    e["rating"] = json!(x.rating);
                    e["tags"] = json!(x.tags);
                    e["note"] = json!(x.note);
                    save(r);
                }
            });
            Ok(json!({}))
        }
        // Everything captured, as one JSON document to share, with both songs' full analyses and
        // sung lines (for replaying the planner offline: `tools/vdj_fit.py`, `replays_a_review_log`).
        "dj.review.export" => Ok(with(|r| {
            let mut songs = serde_json::Map::new();
            for uri in r.entries.iter().flat_map(|e| [&e["a"]["uri"], &e["b"]["uri"]]).filter_map(Value::as_str) {
                if !songs.contains_key(uri) {
                    let analysis = store::get(uri).map(|x| json!(*x));
                    songs.insert(uri.into(), json!({ "analysis": analysis, "vocals": store::load_vocals(uri) }));
                }
            }
            json!({ "json": serde_json::to_string(&json!({ "version": 2, "entries": r.entries, "songs": songs })).unwrap_or_default() })
        })),
        "dj.review.clear" => {
            with(|r| {
                r.entries.clear();
                save(r);
            });
            Ok(json!({}))
        }
        _ => Err(AppError::invalid(format!("unknown method {method}"))),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn skips_to_half_a_minute_before_each_mix() {
        with(|r| {
            r.on = true;
            r.skip = true;
        });
        // The first song: straight to 30 s before the mix's lead-in, once.
        assert_eq!(skip_to("a", 0.0, 120_000.0), Some(90_000));
        assert_eq!(skip_to("a", 95_000.0, 120_000.0), None);
        // After a mix, the next song plays on 30 s first.
        mixed("b", 10_000.0);
        assert_eq!(skip_to("b", 20_000.0, 200_000.0), None);
        assert_eq!(skip_to("b", 41_000.0, 200_000.0), Some(170_000));
        with(|r| r.on = false);
        assert_eq!(skip_to("c", 0.0, 200_000.0), None);
    }
}
