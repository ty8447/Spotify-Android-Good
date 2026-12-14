//! Spotify Wrapped, as the Android client shows it:
//!
//! * whether the account has one: `GET campaigns-service/v1/campaigns/wrapped/consumer/eligible`
//!   → `{1: is_eligible}` (false, or an error, outside the season);
//! * Home's Wrapped chip: `GET casita/v1-beta/slot-content?feed=wrapped-chip` → `GetSlotContentResponse
//!   {1: repeated Section{1: {1: id}, <feature>}}`. The server answers 404 without a recent
//!   `Spotify-App-Version`;
//! * the stories: the watch feed `wrapped` (`POST watch-feed-view/v1/feed`), whose items are
//!   `spotify.wrapped.v1.WrappedLayout`s. They are decoded by `wrapped_schema.json` (message →
//!   field number → `[name, type]`, from the client's message classes) into JSON the app draws.

use super::http::{self, HttpError};
use super::refs;
use super::showextras::{fields, parse_fields};
use super::{video, watchfeed};
use crate::engine;
use crate::error::{AppError, AppResult};
use crate::models::MediaRef;
use crate::rpc::parse_args;
use ::http::{HeaderMap, HeaderValue, Method};
use bytes::Bytes;
use librespot_core::spclient::RequestOptions;
use librespot_core::Session;
use regex::bytes::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, HashMap};
use std::sync::LazyLock;

/// The client the Wrapped formats here were read from; older ones get no Wrapped feed.
const APP_VERSION: &str = "9.2.8.2987";
const PROTO: &str = "application/protobuf";
const ELIGIBLE: &str = "/campaigns-service/v1/campaigns/wrapped/consumer/eligible";
const STORIES_URI: &str = "spotify:datastories:wrapped";
/// All the stories in one page (2026 has 37 cards).
const STORY_LIMIT: u64 = 60;

async fn request(session: &Session, method: Method, path: &str, body: Option<&[u8]>) -> Result<Bytes, HttpError> {
    let mut headers = HeaderMap::new();
    for (k, v) in [
        ("accept", PROTO),
        ("content-type", PROTO),
        ("accept-language", "en-US;q=1.00"),
        ("app-platform", "Android"),
        ("spotify-app-version", APP_VERSION),
    ] {
        headers.insert(k, HeaderValue::from_static(v));
    }
    http::timed(session.spclient().request_with_options(&method, path, Some(headers), body, &RequestOptions::new(false, false, None))).await
}

// ---------------------------------------------------------------------------------------------
// Schema-driven decoding
// ---------------------------------------------------------------------------------------------

type Schema = HashMap<String, HashMap<u32, (String, String)>>;
static SCHEMA: LazyLock<Schema> = LazyLock::new(|| serde_json::from_str(include_str!("wrapped_schema.json")).unwrap_or_default());

fn string(b: &[u8]) -> String {
    String::from_utf8_lossy(b).into_owned()
}

/// Beats as start times (s) with the ones that start a bar: the full messages are most of the feed.
fn beats(b: &[u8]) -> Value {
    let (mut times, mut down, mut sum, mut n) = (Vec::new(), Vec::new(), 0f32, 0f32);
    for (_, _, beat) in fields(b).into_iter().filter(|f| f.0 == 2) {
        let f = fields(beat);
        let float = |k: u32| f.iter().find(|x| x.0 == k).and_then(|x| x.2.try_into().ok()).map_or(0.0, f32::from_le_bytes);
        let t = (float(1) * 100.0).round() / 100.0;
        if f.iter().any(|x| x.0 == 3 && x.1 == 1) {
            down.push(t);
        }
        sum += float(2);
        n += 1.0;
        times.push(t);
    }
    json!({ "times": times, "downbeats": down, "bpm": if sum > 0.0 { 60.0 * n / sum } else { 0.0 } })
}

/// Message `name` as JSON with the client's field names; `type` is the message's name. Fields the
/// schema lacks are left out, so a newer card still shows what is known of it.
fn decode(name: &str, b: &[u8], depth: u8) -> Value {
    let mut out = Map::new();
    let Some(schema) = SCHEMA.get(name).filter(|_| depth < 24) else { return Value::Null };
    out.insert("type".into(), json!(name.trim_start_matches("SceneTemplate.")));
    for (number, varint, data) in fields(b) {
        let Some((field, kind)) = schema.get(&number) else { continue };
        let (kind, repeated) = kind.strip_suffix('*').map_or((kind.as_str(), false), |k| (k, true));
        let value = match kind {
            "s" => json!(string(data)),
            "b" => json!(varint != 0),
            "f" => json!(data.try_into().ok().map(f32::from_le_bytes)),
            "d" => json!(data.try_into().ok().map(f64::from_le_bytes)),
            "n" => json!(varint),
            "m:AudioPreview.Beats" => beats(data),
            m => decode(m.trim_start_matches("m:"), data, depth + 1),
        };
        if repeated {
            if let Value::Array(a) = out.entry(field.clone()).or_insert_with(|| json!([])) {
                a.push(value);
            }
        } else {
            out.insert(field.clone(), value);
        }
    }
    Value::Object(out)
}

// ---------------------------------------------------------------------------------------------
// Cards the schema doesn't know (each year's Wrapped brings its own messages)
// ---------------------------------------------------------------------------------------------

/// What an unknown card holds, recognized by the shape of the messages all Wrapped cards share:
/// its texts and pictures by the message (block) holding them, its animation and its video.
#[derive(Default)]
struct Guess {
    background: Option<Value>,
    video: Option<Value>,
    blocks: Vec<Value>,
}

/// The story cards' contents are fields numbered by year (`1000` holds the yearless ones); the
/// lower ones are the card's settings.
const FIRST_CONTENT_FIELD: u32 = 1000;
const MAX_BLOCKS: usize = 60;

/// The fields of `b` if it is a message.
fn message(b: &[u8]) -> Option<Vec<(u32, u64, &[u8])>> {
    let (f, whole) = parse_fields(b);
    (whole && !f.is_empty() && f.iter().all(|x| x.0 != 0)).then_some(f)
}

fn text_of(b: &[u8]) -> Option<&str> {
    std::str::from_utf8(b).ok().filter(|s| !s.trim().is_empty() && !s.chars().any(|c| c.is_control() && c != '\n'))
}

/// `Paragraph.TextStyle{1: text, 2: "#color", 6: size, 9: font style}`.
fn is_text_style(b: &[u8]) -> bool {
    let Some(f) = message(b) else { return false };
    let text = f.iter().find(|x| x.0 == 1).and_then(|x| text_of(x.2));
    text.is_some_and(|t| !t.starts_with("https://"))
        && f.iter().any(|x| (x.0 == 2 && x.2.first() == Some(&b'#')) || (matches!(x.0, 6 | 9) && x.2.is_empty() && x.1 > 0))
}

/// A `Paragraph`: one of its variants (5, 6, 7) holds the text, or the paragraph itself does.
fn is_paragraph(f: &[(u32, u64, &[u8])]) -> bool {
    f.iter().any(|x| matches!(x.0, 5..=7) && sub(x.2, 1).is_some_and(is_text_style)) || f.iter().any(|x| x.0 == 1 && is_text_style(x.2))
}

/// The URL that Wrapped's media messages start with.
fn media_url<'a>(f: &[(u32, u64, &'a [u8])]) -> Option<&'a str> {
    f.iter().find(|x| x.0 == 1).and_then(|x| text_of(x.2)).filter(|u| u.starts_with("https://"))
}

/// `VideoConfiguration.Source{1: url, 2: manifest id}`.
fn is_video_source(b: &[u8]) -> bool {
    let Some(f) = message(b) else { return false };
    media_url(&f).is_some_and(|u| u.contains(".mp4") || u.contains(".m3u8"))
        || f.iter().any(|x| x.0 == 2 && x.2.len() == 32 && x.2.iter().all(u8::is_ascii_hexdigit))
}

impl Guess {
    /// Reads the message `f`; `row`: it is one of a list's.
    fn read(&mut self, f: &[(u32, u64, &[u8])], row: bool, depth: u8) {
        if depth > 16 {
            return;
        }
        // The block keeps its place before those of the messages inside it.
        let at = self.blocks.len();
        let (mut texts, mut image, mut title_at) = (Vec::new(), None, None);
        for &(number, _, data) in f {
            let Some(inner) = message(data) else { continue };
            if is_paragraph(&inner) {
                title_at.get_or_insert(self.blocks.len());
                texts.push(decode("Paragraph", data, 0));
            } else if inner.iter().any(|x| x.0 == 1 && is_video_source(x.2)) {
                // (its other texts are what to say when it doesn't play)
                self.video.get_or_insert_with(|| decode("VideoConfiguration", data, 0));
            } else if is_video_source(data) {
                self.video.get_or_insert_with(|| json!({ "type": "VideoConfiguration", "source": decode("VideoConfiguration.Source", data, 0) }));
            } else if let Some(url) = media_url(&inner) {
                if url.contains(".riv") {
                    let is_background = |u: &str| u.contains("background");
                    let better = self.background.as_ref().is_none_or(|b| is_background(url) && !b["url"].as_str().is_some_and(is_background));
                    if better {
                        self.background = Some(decode("RiveAnimation", data, 0));
                    }
                } else if !url.contains("/mp3-preview/") && !url.contains("//campaigns-service.") && image.is_none() {
                    // (the campaign's own pictures are stickers, textures and stand-ins)
                    image = Some(decode("Image", data, 0));
                }
            } else {
                let listed = f.iter().filter(|x| x.0 == number).count() > 1;
                self.read(&inner, row || listed, depth + 1);
            }
        }
        if (!texts.is_empty() || image.is_some()) && self.blocks.len() < MAX_BLOCKS {
            let at = title_at.unwrap_or(at).min(self.blocks.len());
            self.blocks.insert(at, json!({ "type": "Block", "row": row, "texts": texts, "image": image }));
        }
    }
}

/// Whether a card's contents hold a template the schema knows.
fn has_template(holder: &Value) -> bool {
    holder.as_object().is_some_and(|h| h.iter().any(|(k, v)| v.is_object() && k != "backgroundAnimation" && k != "audioOverride"))
}

/// Adds what can be recognized to a card whose contents the schema doesn't know, as
/// `bespokeContent<field>: {backgroundAnimation?, unknown: {blocks, video?}}`.
fn guess_contents(card: &mut Value, story: &[u8]) {
    let Some(known) = card["storyCard"].as_object_mut() else { return };
    let is_content = |k: &str| k == "classicContent" || k.starts_with("bespokeContent");
    if known.iter().any(|(k, v)| is_content(k) && has_template(v)) {
        return;
    }
    for (number, _, data) in fields(story).into_iter().filter(|f| f.0 >= FIRST_CONTENT_FIELD) {
        let Some(f) = message(data) else { continue };
        let mut guess = Guess::default();
        guess.read(&f, false, 0);
        if guess.blocks.is_empty() && guess.video.is_none() && guess.background.is_none() {
            continue;
        }
        let mut contents = json!({ "unknown": { "type": "Unknown", "blocks": guess.blocks } });
        if let Some(video) = guess.video {
            contents["unknown"]["video"] = video;
        }
        if let Some(background) = guess.background {
            contents["backgroundAnimation"] = background;
        }
        known.retain(|k, _| !is_content(k));
        known.insert(format!("bespokeContent{number}"), contents);
        return;
    }
}

/// The cards of a `wrapped` watch feed: its items that are `WrappedLayout`s.
fn parse_stories(b: &[u8]) -> Vec<Value> {
    fields(b)
        .into_iter()
        .filter(|f| f.0 == 2)
        .filter_map(|(_, _, any)| {
            let f = fields(any);
            let is_card = f.iter().any(|x| x.0 == 1 && x.2.ends_with(b"spotify.wrapped.v1.WrappedLayout"));
            let value = f.iter().find(|x| x.0 == 2 && is_card)?.2;
            let mut card = decode("WrappedLayout", value, 0);
            if let Some(story) = sub(value, 6) {
                guess_contents(&mut card, story);
            }
            Some(card).filter(|c| c["storyCard"].is_object())
        })
        .collect()
}

/// `catalog.wrappedStories` → `{cards}`: the account's Wrapped, card by card.
pub(crate) async fn stories(_args: Value) -> AppResult<Value> {
    let session = engine::session()?;
    let body = watchfeed::request("wrapped", None, &BTreeMap::new(), 0, STORY_LIMIT);
    let raw = request(&session, Method::POST, watchfeed::FEED_PATH, Some(&body)).await.map_err(|e| e.error)?;
    let cards = parse_stories(&raw);
    log::info!("wrapped: {} cards ({} bytes)", cards.len(), raw.len());
    if cards.is_empty() {
        return Err(AppError::not_found("Your Wrapped isn't available right now"));
    }
    Ok(json!({ "cards": cards }))
}

// ---------------------------------------------------------------------------------------------
// Home's Wrapped feed
// ---------------------------------------------------------------------------------------------

/// One tile: exactly one of a catalog item, a video, or the story itself.
#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(rename_all = "camelCase", tag = "kind")]
pub(crate) enum Tile {
    Stories,
    Ref { uri: String },
    Media { media: MediaRef },
    #[serde(rename_all = "camelCase")]
    Video { title: String, image: String, manifest_id: String },
    /// Opens the section of that id (the artists' messages).
    Section { section: String },
}

#[derive(Debug, Clone, Serialize, PartialEq)]
pub(crate) struct Section {
    id: String,
    /// "shortcuts" | "banner" | "shelf" | "videos"
    kind: &'static str,
    title: String,
    items: Vec<Tile>,
}

fn sub(b: &[u8], field: u32) -> Option<&[u8]> {
    fields(b).into_iter().find(|f| f.0 == field && !f.2.is_empty()).map(|f| f.2)
}

fn path<'a>(b: &'a [u8], p: &[u32]) -> Option<&'a [u8]> {
    p.iter().try_fold(b, |b, f| sub(b, *f))
}

fn tile(uri: String) -> Option<Tile> {
    if uri == STORIES_URI {
        return Some(Tile::Stories);
    }
    if let Some(feed) = uri.strip_prefix("spotify:watch-feed:") {
        return (feed == "wrapped-artist-clips").then(|| Tile::Section { section: "artist-clips".into() });
    }
    // Wrapped Party, genre hubs and promotions have no page in this app.
    ["playlist", "album", "artist", "show", "episode", "track"]
        .iter()
        .any(|k| uri.starts_with(&format!("spotify:{k}:")))
        .then_some(Tile::Ref { uri })
}

/// `ItemSource{1: Provided{1: repeated Item{1: uri}}}` → tiles.
fn provided(source: &[u8]) -> Vec<Tile> {
    let Some(list) = sub(source, 1) else { return Vec::new() };
    fields(list).into_iter().filter(|f| f.0 == 1).filter_map(|f| sub(f.2, 1)).filter_map(|u| tile(string(u))).collect()
}

/// `WatchFeedItem{2: entrypoint{4: caption, 6: {1: image}, 7: {1: manifest id}, 9: title}}`.
fn video_tile(item: &[u8]) -> Option<Tile> {
    let e = sub(item, 2)?;
    Some(Tile::Video {
        title: sub(e, 4).or_else(|| sub(e, 9)).map(string).unwrap_or_default().trim().to_string(),
        image: string(path(e, &[6, 1])?),
        manifest_id: string(path(e, &[7, 1])?),
    })
}

fn parse_home(b: &[u8]) -> Vec<Section> {
    fields(b)
        .into_iter()
        .filter(|f| f.0 == 1)
        .filter_map(|(_, _, s)| {
            let id = path(s, &[1, 1]).map(string).unwrap_or_default();
            let (number, _, feature) = fields(s).into_iter().find(|f| f.0 != 1)?;
            let title = path(feature, &[1, 2, 1]).map(string).unwrap_or_default();
            let (kind, items) = match number {
                2 => ("shortcuts", sub(feature, 2).map(provided).unwrap_or_default()),
                3 | 23 => ("shelf", sub(feature, 2).map(provided).unwrap_or_default()),
                11 => ("videos", fields(feature).into_iter().filter(|f| f.0 == 2).filter_map(|f| video_tile(f.2)).collect()),
                28 => ("banner", vec![Tile::Stories]),
                _ => return None,
            };
            (!items.is_empty()).then_some(Section { id, kind, title, items })
        })
        .collect()
}

/// The year the feed is about ("…wrapped-2026…", "The Year in … 2026").
fn year(raw: &[u8]) -> Option<String> {
    static YEAR: LazyLock<Option<Regex>> = LazyLock::new(|| Regex::new(r"(?:wrapped-|in-|of-|of )(20\d\d)").ok());
    YEAR.as_ref()?.captures(raw)?.get(1).map(|m| string(m.as_bytes()))
}

/// Catalog items resolved to rows; the ones that could not be are left out.
async fn resolve(session: &Session, sections: Vec<Section>) -> Vec<Section> {
    let uris: Vec<String> = sections
        .iter()
        .flat_map(|s| &s.items)
        .filter_map(|t| if let Tile::Ref { uri } = t { Some(uri.clone()) } else { None })
        .collect();
    let media: HashMap<String, MediaRef> = refs::resolve(session, &uris).await.into_iter().map(|m| (m.uri.clone(), m)).collect();
    sections
        .into_iter()
        .map(|mut s| {
            s.items = s.items.into_iter().filter_map(|t| match t {
                Tile::Ref { uri } => media.get(&uri).cloned().map(|media| Tile::Media { media }),
                other => Some(other),
            }).collect();
            s
        })
        .filter(|s| !s.items.is_empty())
        .collect()
}

/// `catalog.wrappedHome {timeZone?}` → `{eligible, year, sections}`. Not eligible (or out of
/// season): `{eligible: false}`.
pub(crate) async fn home(args: Value) -> AppResult<Value> {
    #[derive(Deserialize, Default)]
    #[serde(rename_all = "camelCase")]
    struct A {
        time_zone: Option<String>,
    }
    let a: A = if args.is_null() { A::default() } else { parse_args(args)? };
    let session = engine::session()?;
    let eligible = match request(&session, Method::GET, ELIGIBLE, None).await {
        Ok(b) => fields(&b).iter().any(|f| f.0 == 1 && f.1 == 1),
        Err(e) if e.status.is_some_and(|s| (400..500).contains(&s) && s != 429) => false,
        Err(e) => return Err(e.error),
    };
    if !eligible {
        return Ok(json!({ "eligible": false }));
    }
    let zone = super::util::encode_component(a.time_zone.as_deref().filter(|z| !z.is_empty()).unwrap_or("UTC"));
    let feed = format!("/casita/v1-beta/slot-content?slotType=1&feed=wrapped-chip&timezone={zone}&mobile-only-dsa-enabled=false");
    let raw = match request(&session, Method::GET, &feed, None).await {
        Ok(b) => b,
        Err(e) if e.is_not_found() => return Ok(json!({ "eligible": false })),
        Err(e) => return Err(e.error),
    };
    let sections = resolve(&session, parse_home(&raw)).await;
    log::info!("wrapped home: {} sections", sections.len());
    Ok(json!({ "eligible": !sections.is_empty(), "year": year(&raw), "sections": sections }))
}

/// `catalog.wrappedVideo {manifestId}` → how to play one of the feed's videos (as `catalog.video`).
pub(crate) async fn play_video(args: Value) -> AppResult<Value> {
    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct A {
        manifest_id: String,
    }
    let a: A = parse_args(args)?;
    if a.manifest_id.len() != 32 || !a.manifest_id.bytes().all(|c| c.is_ascii_hexdigit()) {
        return Err(AppError::invalid("Invalid video"));
    }
    video::playable(&engine::session()?, &a.manifest_id).await
}

#[cfg(test)]
mod tests {
    use super::*;

    fn msg(parts: &[(u32, &[u8])]) -> Vec<u8> {
        let mut b = Vec::new();
        for (f, data) in parts {
            watchfeed::put_bytes(&mut b, u64::from(*f), data);
        }
        b
    }

    #[test]
    fn decodes_a_card_with_the_clients_names() {
        let paragraph = |t: &[u8]| msg(&[(6, &msg(&[(1, &msg(&[(1, t), (2, b"#A1A2F7")]))]))]);
        let scene = msg(&[(1, &paragraph(b"Your top genres")), (77, b"newer field")]);
        let card = msg(&[(1, b"top-genre-2"), (4, b"#1F1F1F"), (2026, &msg(&[(6, &scene)]))]);
        let layout = msg(&[(1, b"top-genre-2"), (6, &card)]);
        let any = msg(&[(1, b"type.googleapis.com/spotify.wrapped.v1.WrappedLayout"), (2, &layout)]);
        let other = msg(&[(1, b"type.googleapis.com/spotify.watchfeed.v1.Other"), (2, b"")]);
        let cards = parse_stories(&msg(&[(2, &other), (2, &any)]));
        assert_eq!(cards.len(), 1);
        let content = &cards[0]["storyCard"]["bespokeContent2026"]["topGenreList"];
        assert_eq!(content["type"], "TopGenreContent.Card2");
        let title = content["title"].as_object().unwrap().values().find(|v| v.is_object()).unwrap();
        assert_eq!(title["text"]["text"], "Your top genres");
        assert_eq!(title["text"]["textColor"], "#A1A2F7");
    }

    /// A card of a later year: nothing of its contents is in the schema.
    #[test]
    fn recognizes_the_contents_of_an_unknown_card() {
        let style = |t: &[u8]| msg(&[(1, t), (2, b"#A1A2F7")]);
        let paragraph = |t: &[u8]| msg(&[(7, &msg(&[(1, &style(t))]))]);
        let media = |u: &[u8]| msg(&[(1, u)]);
        let row = |t: &[u8], u: &[u8]| msg(&[(1, &paragraph(t)), (4, &media(u)), (5, &media(b"https://p.scdn.co/mp3-preview/x"))]);
        let video = msg(&[(1, &msg(&[(2, b"0123456789abcdef0123456789abcdef")])), (4, &msg(&[(1, &paragraph(b"Couldn't load"))]))]);
        let scene = msg(&[
            (1, &media(b"https://campaigns-service.x/number.riv")),
            (2, &paragraph(b"Your new thing")),
            (3, &row(b"One", b"https://i.scdn.co/image/1")),
            (3, &row(b"Two", b"https://i.scdn.co/image/2")),
            (4, &media(b"https://campaigns-service.x/background-1.riv")),
            (5, &media(b"https://campaigns-service.x/sticker.webp")),
            (6, b"plain text"),
            (8, &video),
        ]);
        let cards = |field: u32| {
            let card = msg(&[(1, b"new-1"), (2, &msg(&[(1, b"share")])), (field, &msg(&[(99, &scene)]))]);
            let any = msg(&[(1, b"type.googleapis.com/spotify.wrapped.v1.WrappedLayout"), (2, &msg(&[(1, b"new-1"), (6, &card)]))]);
            parse_stories(&msg(&[(2, &any)]))
        };
        // A new year's message, and a new template in a message that is known.
        for field in [2031, 2026, 1000] {
            let story = &cards(field)[0]["storyCard"];
            let contents = &story[format!("bespokeContent{field}")];
            assert_eq!(contents["backgroundAnimation"]["url"], "https://campaigns-service.x/background-1.riv");
            let unknown = &contents["unknown"];
            assert_eq!(unknown["video"]["source"]["manifestId"], "0123456789abcdef0123456789abcdef");
            let blocks = unknown["blocks"].as_array().unwrap();
            let seen: Vec<_> = blocks
                .iter()
                .map(|b| (b["row"].as_bool().unwrap(), b["texts"][0]["multi"]["text"]["text"].as_str().unwrap(), b["image"]["url"].as_str()))
                .collect();
            assert_eq!(seen, [(false, "Your new thing", None), (true, "One", Some("https://i.scdn.co/image/1")), (true, "Two", Some("https://i.scdn.co/image/2"))]);
            assert!(story.get("classicContent").is_none());
        }
    }

    #[test]
    fn reads_the_wrapped_home() {
        let item = |u: &[u8]| msg(&[(1, u)]);
        let items = |us: &[&[u8]]| {
            let mut list = Vec::new();
            for u in us {
                list.extend(msg(&[(1, &item(u))]));
            }
            msg(&[(1, &list)])
        };
        let heading = |t: &[u8]| msg(&[(2, &msg(&[(1, t)]))]);
        let shortcuts = msg(&[(1, &heading(b"")), (2, &items(&[b"spotify:datastories:wrapped", b"spotify:presents:party", b"spotify:watch-feed:wrapped-artist-clips", b"spotify:playlist:x"]))]);
        let entry = msg(&[(4, b"THANK U !!! "), (6, &msg(&[(1, b"https://i/x")])), (7, &msg(&[(1, b"a1d9")]))]);
        let videos = msg(&[(1, &heading(b"Your Artist Messages")), (2, &msg(&[(1, b"u"), (2, &entry)]))]);
        let raw = msg(&[
            (1, &msg(&[(1, &msg(&[(1, b"s|wrapped-shortcuts")])), (2, &shortcuts)])),
            (1, &msg(&[(1, &msg(&[(1, b"s|wrapped-banner")])), (28, b"\x0a\x00")])),
            (1, &msg(&[(1, &msg(&[(1, b"s|wrapped-2026-artist-clips-entrypoint")])), (11, &videos)])),
            (1, &msg(&[(1, &msg(&[(1, b"s|unknown")])), (99, b"\x0a\x00")])),
        ]);
        let s = parse_home(&raw);
        assert_eq!(s.iter().map(|s| s.kind).collect::<Vec<_>>(), ["shortcuts", "banner", "videos"]);
        assert_eq!(s[0].items, [Tile::Stories, Tile::Section { section: "artist-clips".into() }, Tile::Ref { uri: "spotify:playlist:x".into() }]);
        assert_eq!(s[2].title, "Your Artist Messages");
        assert_eq!(s[2].items, [Tile::Video { title: "THANK U !!!".into(), image: "https://i/x".into(), manifest_id: "a1d9".into() }]);
        assert_eq!(year(&raw).as_deref(), Some("2026"));
    }
}
