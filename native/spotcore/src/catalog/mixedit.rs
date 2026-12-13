//! Editing a mixed playlist the way Spotify's app does, so both apps see the same mix:
//!
//! * **A transition** (song A into the next): `POST /playlist/v2/playlist/{id}/signals` with
//!   `ListSignals{2: Signal{1: "set-transition", 2: SignalData{1: lens "mix", 3: A's item id},
//!   3: SetTransition{1: new, 2: completed, 3: old auto | 4: old user-defined}}}`, each transition
//!   a base64 `spotify.automix.proto.Transition{1: Overlap, 2: Preset{1: id, 2: type, 3: volume, 4:
//!   eq, 5: filter, 12: fx, 16: looping}, 3: is_overlap_override, 4: is_preset_id_override}`.
//! * **Smart Reorder**: `POST list-harmonizer/v1/harmonize` `{1: uri, 3: Exclusions, 5: Chains}` →
//!   `{1: item ids, 2: etag}` (the suggested order), then `…/harmonize/save` `{1: uri, 2: etag}`.

use super::http::{self, PROTOBUF};
use super::metadata;
use super::mix::{self, Recipe, Styles};
use super::playlist;
use super::util::{parse_kind, UriKind};
use crate::engine;
use crate::error::{AppError, AppResult};
use crate::rpc::parse_args;
use ::http::Method;
use base64::Engine as _;
use serde::Deserialize;
use serde_json::{Value, json};

/// One protobuf field as read: number, wire type, and the varint/fixed value or the bytes.
#[derive(Clone, Debug)]
struct Field {
    no: u32,
    wire: u8,
    value: u64,
    bytes: Vec<u8>,
}

fn varint(b: &mut &[u8]) -> Option<u64> {
    let mut v = 0u64;
    for shift in (0..64).step_by(7) {
        let (&byte, rest) = b.split_first()?;
        *b = rest;
        v |= u64::from(byte & 0x7f) << shift;
        if byte & 0x80 == 0 {
            return Some(v);
        }
    }
    None
}

fn parse(mut b: &[u8]) -> Vec<Field> {
    let mut out = Vec::new();
    while !b.is_empty() {
        let Some(key) = varint(&mut b) else { break };
        let (no, wire) = ((key >> 3) as u32, (key & 7) as u8);
        let f = match wire {
            0 => Field { no, wire, value: match varint(&mut b) { Some(v) => v, None => break }, bytes: Vec::new() },
            1 if b.len() >= 8 => {
                let v = u64::from_le_bytes(b[..8].try_into().unwrap_or([0; 8]));
                b = &b[8..];
                Field { no, wire, value: v, bytes: Vec::new() }
            }
            2 => {
                let Some(len) = varint(&mut b).map(|l| l as usize).filter(|l| *l <= b.len()) else { break };
                let f = Field { no, wire, value: 0, bytes: b[..len].to_vec() };
                b = &b[len..];
                f
            }
            5 if b.len() >= 4 => {
                let v = u64::from(u32::from_le_bytes(b[..4].try_into().unwrap_or([0; 4])));
                b = &b[4..];
                Field { no, wire, value: v, bytes: Vec::new() }
            }
            _ => break,
        };
        out.push(f);
    }
    out
}

fn put_varint(buf: &mut Vec<u8>, mut v: u64) {
    while v >= 0x80 {
        buf.push((v as u8 & 0x7f) | 0x80);
        v >>= 7;
    }
    buf.push(v as u8);
}

fn key(buf: &mut Vec<u8>, no: u32, wire: u8) {
    put_varint(buf, (u64::from(no) << 3) | u64::from(wire));
}

fn encode(fields: &[Field]) -> Vec<u8> {
    let mut out = Vec::new();
    for f in fields {
        key(&mut out, f.no, f.wire);
        match f.wire {
            0 => put_varint(&mut out, f.value),
            1 => out.extend_from_slice(&f.value.to_le_bytes()),
            5 => out.extend_from_slice(&(f.value as u32).to_le_bytes()),
            _ => {
                put_varint(&mut out, f.bytes.len() as u64);
                out.extend_from_slice(&f.bytes);
            }
        }
    }
    out
}

fn vint(no: u32, v: u64) -> Field {
    Field { no, wire: 0, value: v, bytes: Vec::new() }
}

fn f32f(no: u32, v: f32) -> Field {
    Field { no, wire: 5, value: u64::from(v.to_bits()), bytes: Vec::new() }
}

fn bytes(no: u32, b: Vec<u8>) -> Field {
    Field { no, wire: 2, value: 0, bytes: b }
}

fn text(no: u32, s: &str) -> Field {
    bytes(no, s.as_bytes().to_vec())
}

/// Sets field `no` (replacing every copy) or appends it.
fn set(fields: &mut Vec<Field>, f: Field) {
    fields.retain(|x| x.no != f.no);
    fields.push(f);
    fields.sort_by_key(|x| x.no);
}

fn b64(raw: &str) -> Option<Vec<u8>> {
    let v = raw.trim();
    base64::engine::general_purpose::STANDARD
        .decode(v)
        .or_else(|_| base64::engine::general_purpose::URL_SAFE.decode(v))
        .or_else(|_| base64::engine::general_purpose::STANDARD_NO_PAD.decode(v.trim_end_matches('=')))
        .ok()
}

/// `Preset{1: id, …}` with only the layers that differ from the preset's own (Spotify's app leaves
/// the type, 2, out).
fn preset_message(id: u32, styles: Styles) -> Vec<u8> {
    let base = mix::preset_styles(id);
    let mut p = vec![vint(1, u64::from(id))];
    let layer = |no: u32, v: i32| bytes(no, encode(&[vint(1, v as u32 as u64)]));
    if styles.volume != base.volume {
        p.push(layer(3, styles.volume));
    }
    if styles.eq != base.eq {
        p.push(layer(4, styles.eq));
    }
    if styles.filter != base.filter {
        p.push(layer(5, styles.filter));
    }
    if styles.fx != base.fx {
        p.push(layer(12, styles.fx));
    }
    if styles.looping != base.looping {
        p.push(layer(16, styles.looping));
    }
    encode(&p)
}

#[derive(Deserialize, Default, Clone)]
#[serde(rename_all = "camelCase", default)]
struct Pair {
    /// Song A's and song B's playlist item ids (hex) and URIs.
    a_item: String,
    b_item: String,
    a_uri: String,
    b_uri: String,
    a_duration_ms: f64,
    bpm_a: f32,
    bpm_b: f32,
}

/// What Spotify's editor checks a stored transition against (its own idea of the pair): the tracks
/// that really play and their beat grids. A transition without them opens as "Auto" there.
#[derive(Default, Clone)]
struct Songs {
    a_playable: String,
    b_playable: String,
    a_beats: String,
    b_beats: String,
    /// Where A's sound ends (its outro may be silence); 0 when unknown.
    a_end_ms: f64,
}

/// Extended metadata `BEATS` (217): `Beats{1: beats_per_bar, 2: beats, 3: beats_hash}`.
const BEATS: i32 = 217;
/// Extended metadata `THREEBAND_WAVEFORMS` (237): `{1: sample_rate, 2: sample_window_size_ms, 3:
/// lows, 4: mids, 5: highs}` (packed ints), what Spotify's transition editor draws.
const WAVEFORMS: i32 = 237;

/// A song's level over time in three bands.
#[derive(Clone, Default, serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct Wave {
    window_ms: f64,
    lows: Vec<u32>,
    mids: Vec<u32>,
    highs: Vec<u32>,
}

impl Wave {
    /// Where the sound ends: after the last window louder than 4 % of the song's peak.
    fn end_ms(&self) -> f64 {
        let at = |i: usize| [&self.lows, &self.mids, &self.highs].iter().filter_map(|b| b.get(i)).max().copied().unwrap_or(0);
        let n = self.lows.len().max(self.mids.len());
        let peak = (0..n).map(at).max().unwrap_or(0);
        let last = (0..n).rev().find(|i| at(*i) * 25 > peak);
        last.map_or(0.0, |i| (i + 1) as f64 * self.window_ms)
    }
}

fn varints(b: &[u8]) -> Vec<u32> {
    let (mut out, mut v, mut shift) = (Vec::new(), 0u64, 0);
    for c in b {
        v |= u64::from(c & 0x7f) << shift;
        if c & 0x80 == 0 {
            out.push(v as u32);
            (v, shift) = (0, 0);
        } else {
            shift = (shift + 7).min(63);
        }
    }
    out
}

fn parse_wave(b: &[u8]) -> Wave {
    let mut w = Wave::default();
    for f in parse(b) {
        let band = match f.no {
            2 => {
                w.window_ms = f.value as f64;
                continue;
            }
            3 => &mut w.lows,
            4 => &mut w.mids,
            5 => &mut w.highs,
            _ => continue,
        };
        if f.wire == 2 { band.extend(varints(&f.bytes)) } else { band.push(f.value as u32) }
    }
    w
}

async fn waves(session: &librespot_core::Session, uris: &[String]) -> std::collections::HashMap<String, Wave> {
    let found = metadata::fetch_extension_raw(session, WAVEFORMS, uris).await.map(|p| p.found).unwrap_or_default();
    found.into_iter().map(|(u, b)| (u, parse_wave(&b))).filter(|(_, w)| w.window_ms > 0.0 && !w.lows.is_empty()).collect()
}

/// `playlist.waveforms {uris}` → `{items: {uri: {windowMs, lows, mids, highs}}}`.
pub(crate) async fn waveforms(args: Value) -> AppResult<Value> {
    #[derive(Deserialize)]
    struct Uris {
        uris: Vec<String>,
    }
    let a: Uris = parse_args(args)?;
    let session = engine::session()?;
    Ok(json!({ "items": waves(&session, &a.uris.into_iter().take(20).collect::<Vec<_>>()).await }))
}

async fn songs(p: &Pair) -> Songs {
    let Ok(session) = engine::session() else { return Songs::default() };
    let uris = [p.a_uri.clone(), p.b_uri.clone()];
    let (a_play, b_play, wave) = tokio::join!(
        metadata::playable_uri(&session, &p.a_uri),
        metadata::playable_uri(&session, &p.b_uri),
        waves(&session, &uris[..1])
    );
    let (a_playable, b_playable) = (a_play.unwrap_or_else(|| p.a_uri.clone()), b_play.unwrap_or_else(|| p.b_uri.clone()));
    let beats = metadata::fetch_extension_raw(&session, BEATS, &[a_playable.clone(), b_playable.clone()]).await.map(|p| p.found).unwrap_or_default();
    let hash = |u: &str| beats.get(u).and_then(|b| parse(b).into_iter().find(|f| f.no == 3)).map(|f| String::from_utf8_lossy(&f.bytes).into_owned()).unwrap_or_default();
    Songs { a_beats: hash(&a_playable), b_beats: hash(&b_playable), a_playable, b_playable, a_end_ms: wave.get(&p.a_uri).map_or(0.0, Wave::end_ms) }
}

/// A fresh `Overlap` for songs with no stored transition (playlists mixed with the Mix button,
/// whose transitions Spotify works out while playing), and whether it's a deliberate one: where Vibe
/// DJ would mix them, or else Spotify's own default, A's last 5 seconds over B's start.
fn fresh_overlap(p: &Pair, bars: u32, songs: &Songs) -> (Vec<Field>, bool) {
    let beat = if p.bpm_a > 40.0 { 60_000.0 / f64::from(p.bpm_a) } else { 500.0 };
    let end = if songs.a_end_ms > 0.0 && songs.a_end_ms <= p.a_duration_ms { songs.a_end_ms } else { p.a_duration_ms };
    let planned = (|| {
        let a = crate::dj::store::get(&p.a_uri)?;
        let b = crate::dj::store::get(&p.b_uri)?;
        let prefs = crate::dj::planner::Prefs { length: crate::dj::planner::Length::Full, ..Default::default() };
        crate::dj::planner::plan(&a, &b, &prefs, 0.0, false).map(|(t, _)| t)
    })();
    let chosen = planned.is_some() || bars > 0;
    let (start_a, start_b, dur, speed_a, speed_b, matched) = match planned {
        Some(t) => (t.mix_start_ms, t.entry_ms, t.length_ms, t.a_speed, t.speed, (t.speed - 1.0).abs() < 0.2 && t.beats > 0),
        None => {
            let dur = if bars > 0 { f64::from(bars) * 4.0 * beat } else { 5_000.0 };
            ((end - dur).max(0.0), 0.0, dur, 1.0, 1.0, false)
        }
    };
    let count = if chosen { (dur / (4.0 * beat)).round().max(1.0) as u32 } else { 0 };
    let overlap = vec![
        text(1, &p.a_item),
        text(2, &p.b_item),
        vint(3, start_a.max(0.0) as u64),
        vint(4, start_b.max(0.0) as u64),
        vint(5, dur.max(0.0) as u64),
        f32f(6, speed_a as f32),
        f32f(7, speed_b as f32),
        vint(8, u64::from(count)),
        vint(9, u64::from(matched)),
        text(10, &p.a_uri),
        text(11, &p.b_uri),
        f32f(16, p.bpm_a),
        f32f(17, p.bpm_b),
    ];
    (overlap, chosen)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SetArgs {
    uri: String,
    #[serde(flatten)]
    pair: Pair,
    /// The stored transition (base64), when there is one.
    #[serde(default)]
    current: Option<String>,
    /// Preset id, or -1 for Auto (Spotify's own choice: the edit is dropped).
    preset_id: i32,
    #[serde(default)]
    styles: Styles,
    #[serde(default)]
    beatmatch: Option<bool>,
    #[serde(default)]
    bars: Option<u32>,
}

/// The new transition (base64) for an edit, and the recipe it reads as.
fn build(a: &SetArgs, songs: &Songs) -> AppResult<(String, Option<Recipe>)> {
    let current = a.current.as_deref().and_then(b64);
    let mut top = current.as_deref().map(parse).unwrap_or_default();
    if a.preset_id < 0 {
        // Auto: the overlap stays, the edits go.
        let Some(_) = current else { return Err(AppError::invalid("no transition to reset")) };
        top.retain(|f| !matches!(f.no, 3 | 4));
        let id = top.iter().find(|f| f.no == 2).and_then(|f| parse(&f.bytes).iter().find(|x| x.no == 1).map(|x| x.value as u32)).unwrap_or(1);
        set(&mut top, bytes(2, preset_message(id, mix::preset_styles(id))));
    } else {
        let stored = top.iter().find(|f| f.no == 1).map(|f| parse(&f.bytes));
        let (mut overlap, mut overlap_edit) = stored.map_or_else(|| fresh_overlap(&a.pair, a.bars.unwrap_or(0), songs), |o| (o, false));
        if let Some(on) = a.beatmatch {
            let was = overlap.iter().any(|x| x.no == 9 && x.value != 0);
            if was != on {
                set(&mut overlap, vint(9, u64::from(on)));
                if !on {
                    set(&mut overlap, f32f(6, 1.0));
                    set(&mut overlap, f32f(7, 1.0));
                }
                overlap_edit = true;
            }
        }
        if let Some(bars) = a.bars.filter(|b| *b > 0) {
            let was = overlap.iter().find(|x| x.no == 8).map_or(0, |x| x.value as u32);
            if was != bars {
                let bpm = overlap.iter().find(|x| x.no == 16).map(|x| f32::from_bits(x.value as u32)).filter(|b| *b > 40.0).unwrap_or(a.pair.bpm_a.max(60.0));
                let dur = f64::from(bars) * 4.0 * 60_000.0 / f64::from(bpm);
                let start_a = overlap.iter().find(|x| x.no == 3).map_or(0.0, |x| x.value as u32 as i32 as f64);
                let old = overlap.iter().find(|x| x.no == 5).map_or(0.0, |x| x.value as f64);
                // The overlap keeps its end (where A hands over), starting earlier or later.
                set(&mut overlap, vint(3, (start_a + old - dur).max(0.0) as u64));
                set(&mut overlap, vint(5, dur as u64));
                set(&mut overlap, vint(8, u64::from(bars)));
                overlap_edit = true;
            }
        }
        for (no, v) in [(12, &songs.a_playable), (13, &songs.b_playable), (14, &songs.a_beats), (15, &songs.b_beats)] {
            if !v.is_empty() {
                set(&mut overlap, text(no, v));
            }
        }
        set(&mut top, bytes(1, encode(&overlap)));
        set(&mut top, bytes(2, preset_message(a.preset_id as u32, a.styles)));
        let overlap_flag = overlap_edit || top.iter().any(|f| f.no == 3 && f.value != 0);
        set(&mut top, vint(3, u64::from(overlap_flag)));
        set(&mut top, vint(4, 1));
    }
    let raw = base64::engine::general_purpose::STANDARD.encode(encode(&top));
    let recipe = mix::decode_recipe(&raw);
    Ok((raw, recipe))
}

fn hex_bytes(h: &str) -> Option<Vec<u8>> {
    (0..h.len()).step_by(2).map(|i| u8::from_str_radix(h.get(i..i + 2)?, 16).ok()).collect()
}

/// Sends one `set-transition` signal for item `item` of playlist `id`.
async fn signal(session: &librespot_core::Session, id: &str, item: &[u8], payload: &[u8], with_lens: bool) -> Result<(), http::HttpError> {
    let mut data = Vec::new();
    if with_lens {
        data.push(text(1, "mix"));
    }
    data.push(bytes(3, item.to_vec()));
    let sig = encode(&[text(1, "set-transition"), bytes(2, encode(&data)), bytes(3, payload.to_vec())]);
    let body = encode(&[bytes(2, sig)]);
    match http::spc_send_with(session, Method::POST, &format!("/playlist/v2/playlist/{id}/signals"), PROTOBUF, PROTOBUF, body, &[http::MIX_LENS]).await {
        Err(e) if e.status != Some(304) => Err(e),
        _ => Ok(()),
    }
}

/// `playlist.setTransition {uri, aItem, bItem, aUri, bUri, aDurationMs, bpmA, bpmB, current?,
/// presetId (-1 = Auto), styles {volume, eq, filter, fx, looping}, beatmatch?, bars?}` →
/// `{transition}` (the saved one, as the playlist's items read it).
pub(crate) async fn set_transition(args: Value) -> AppResult<Value> {
    let a: SetArgs = parse_args(args)?;
    let p = parse_kind(&a.uri, UriKind::Playlist).ok_or_else(|| AppError::invalid("not a playlist"))?;
    let item = hex_bytes(&a.pair.a_item).filter(|b| !b.is_empty()).ok_or_else(|| AppError::invalid("no item id"))?;
    let (raw, recipe) = build(&a, &songs(&a.pair).await)?;
    let old_custom = a.current.as_deref().and_then(mix::decode_recipe).is_some_and(|r| r.custom);
    let mut payload = vec![text(1, &raw), vint(2, 1)];
    if let Some(old) = a.current.as_deref() {
        payload.push(text(if old_custom { 4 } else { 3 }, old));
    }
    let payload = encode(&payload);
    let session = engine::session()?;
    if let Err(e) = signal(&session, &p.id, &item, &payload, true).await {
        log::warn!("set-transition with the mix lens failed ({:?}), retrying without", e.status);
        signal(&session, &p.id, &item, &payload, false).await.map_err(|e| e.error)?;
    }
    if let Some(r) = &recipe {
        mix::remember(r);
    }
    mix::set_preview(None);
    playlist::forget_header(&p.uri());
    log::info!("set-transition: {} preset={} styles={:?}", a.pair.a_uri, a.preset_id, a.styles);
    Ok(json!({ "transition": recipe }))
}

/// `playlist.previewTransition {…as setTransition}`: plays the edit in place of the stored
/// transition (for two minutes, or until saved), without saving it → `{transition}`.
pub(crate) async fn preview_transition(args: Value) -> AppResult<Value> {
    let a: SetArgs = parse_args(args)?;
    let recipe = if a.preset_id < 0 && a.current.is_none() {
        None
    } else {
        build(&a, &songs(&a.pair).await)?.1
    };
    mix::set_preview(recipe.clone());
    Ok(json!({ "transition": recipe }))
}

/// `playlist.transitionDraft {…as setTransition}` → `{transition}`: what would be saved, for the
/// editor to draw (nothing is saved or played).
pub(crate) async fn transition_draft(args: Value) -> AppResult<Value> {
    let mut a: SetArgs = parse_args(args)?;
    if a.preset_id < 0 && a.current.is_none() {
        a.preset_id = 1;
    }
    Ok(json!({ "transition": build(&a, &songs(&a.pair).await)?.1 }))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct HarmonizeArgs {
    uri: String,
    /// Item ids (hex) kept apart from the reorder.
    #[serde(default)]
    exclude: Vec<String>,
    /// Runs of item ids that stay together (pairs with custom transitions).
    #[serde(default)]
    chains: Vec<Vec<String>>,
}

fn harmonize_body(a: &HarmonizeArgs, etag: Option<&str>) -> Vec<u8> {
    let ids = |list: &[String]| encode(&list.iter().filter_map(|h| hex_bytes(h)).map(|b| bytes(1, b)).collect::<Vec<_>>());
    let mut f = vec![text(1, &a.uri)];
    if let Some(e) = etag {
        f.push(text(2, e));
    }
    f.push(bytes(3, ids(&a.exclude)));
    let chains: Vec<Field> = a.chains.iter().filter(|c| c.len() > 1).map(|c| bytes(1, ids(c))).collect();
    f.push(bytes(5, encode(&chains)));
    encode(&f)
}

fn harmonize_result(raw: &[u8]) -> Value {
    let f = parse(raw);
    let ids: Vec<String> = f.iter().filter(|x| x.no == 1 && x.wire == 2).map(|x| hex::encode(&x.bytes)).collect();
    let etag = f.iter().find(|x| x.no == 2 && x.wire == 2).map(|x| String::from_utf8_lossy(&x.bytes).into_owned());
    json!({ "itemIds": ids, "etag": etag })
}

/// `playlist.harmonize {uri, exclude?, chains?}` → `{itemIds, etag}`: Spotify's Smart Reorder
/// suggestion (by bpm and key), not applied.
pub(crate) async fn harmonize(args: Value) -> AppResult<Value> {
    let a: HarmonizeArgs = parse_args(args)?;
    let session = engine::session()?;
    let raw = http::spc_send_with(&session, Method::POST, "/list-harmonizer/v1/harmonize", "application/protobuf", "application/protobuf", harmonize_body(&a, None), &[])
        .await
        .map_err(|e| e.error)?;
    Ok(harmonize_result(&raw))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SaveArgs {
    #[serde(flatten)]
    h: HarmonizeArgs,
    etag: String,
}

/// `playlist.harmonizeSave {uri, etag, exclude?, chains?}`: applies the suggested order.
pub(crate) async fn harmonize_save(args: Value) -> AppResult<Value> {
    let a: SaveArgs = parse_args(args)?;
    let session = engine::session()?;
    let raw = http::spc_send_with(
        &session,
        Method::POST,
        "/list-harmonizer/v1/harmonize/save",
        "application/protobuf",
        "application/protobuf",
        harmonize_body(&a.h, Some(&a.etag)),
        &[],
    )
    .await
    .map_err(|e| e.error)?;
    playlist::forget_header(&a.h.uri);
    Ok(harmonize_result(&raw))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn args(current: Option<String>, preset: i32, styles: Styles) -> SetArgs {
        SetArgs {
            uri: "spotify:playlist:x".into(),
            pair: Pair { a_item: "0a".into(), b_item: "0b".into(), a_uri: "spotify:track:a".into(), b_uri: "spotify:track:b".into(), a_duration_ms: 200_000.0, bpm_a: 120.0, bpm_b: 122.0 },
            current,
            preset_id: preset,
            styles,
            beatmatch: None,
            bars: None,
        }
    }

    #[test]
    fn a_fresh_edit_reads_back() {
        let styles = mix::preset_styles(22);
        let songs = Songs { a_playable: "spotify:track:a2".into(), b_beats: "ff".into(), a_end_ms: 190_000.0, ..Songs::default() };
        let (raw, r) = build(&args(None, 22, styles), &songs).unwrap();
        let r = r.expect("decodes");
        assert_eq!(r.preset_id, 22);
        assert_eq!(r.styles, styles);
        assert!(r.custom);
        assert_eq!(r.a_uri, "spotify:track:a");
        // Spotify's default: the last 5 seconds of A's sound, no bars.
        assert_eq!((r.bars, r.start_a_ms, r.duration_ms), (0, 185_000.0, 5_000.0));
        let overlap = parse(&parse(&b64(&raw).unwrap())[0].bytes);
        assert!(overlap.iter().any(|f| f.no == 12 && f.bytes == b"spotify:track:a2"));
        assert!(overlap.iter().any(|f| f.no == 15 && f.bytes == b"ff"));
        // Back to Auto: the overlap stays, the overrides go.
        let (_, auto) = build(&args(Some(raw), -1, Styles::default()), &songs).unwrap();
        let auto = auto.unwrap();
        assert!(!auto.custom);
        assert_eq!(auto.preset_id, 22);
    }

    #[test]
    fn waveforms_end_with_the_sound() {
        let w = parse_wave(&encode(&[vint(2, 100), bytes(3, vec![0x64, 0x64, 0x01, 0x00]), bytes(4, vec![0x80, 0x01, 0x02, 0x01, 0x00])]));
        assert_eq!((w.mids[0], w.lows.len()), (128, 4));
        assert_eq!(w.end_ms(), 200.0);
    }

    #[test]
    fn changed_layers_are_overrides() {
        let mut styles = mix::preset_styles(1);
        styles.fx = 3;
        let (_, r) = build(&args(None, 1, styles), &Songs::default()).unwrap();
        let r = r.unwrap();
        assert_eq!(r.styles.fx, 3);
        assert_eq!(r.styles.volume, 6);
    }
}
