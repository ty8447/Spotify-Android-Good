//! User-to-user Followers and Following. Never mix artists into people counts.
//! Read endpoint is the same user-profile-view service as catalog.user.

use super::http::{self, JSON};
use super::user::image_url;
use super::util::encode_component;
use crate::engine;
use crate::error::{AppError, AppResult};
use std::sync::OnceLock;
use tokio::sync::Mutex;
use crate::rpc::{parse_args, to_value};
use bytes::Bytes;
use ::http::header::{HeaderName, HeaderValue, ACCEPT, AUTHORIZATION, CONTENT_TYPE};
use ::http::{Method, Request};
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ListArgs {
    kind: String,
    username: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct FollowArgs {
    username: String,
    following: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Person {
    username: String,
    display_name: String,
    image_url: Option<String>,
    followers_count: Option<u32>,
    is_following: bool,
}

#[derive(Serialize)]
struct People {
    items: Vec<Person>,
}

fn parse_people(v: &Value, kind: &str) -> AppResult<People> {
    let rows = v.get("profiles").and_then(Value::as_array)
        .ok_or_else(|| AppError::unavailable("Spotify returned no social profiles array"))?;
    let people = rows.iter().filter_map(|p| {
        let username = p.get("uri").and_then(Value::as_str)
            .and_then(|v| v.strip_prefix("spotify:user:"))?.to_string();
        if username.is_empty() { return None; }
        let display_name = p.get("name").or_else(|| p.get("display_name"))
            .and_then(Value::as_str).filter(|v| !v.is_empty()).unwrap_or(&username).to_string();
        let image_url = p.get("image_url").or_else(|| p.get("imageUrl"))
            .and_then(Value::as_str).and_then(image_url);
        let followers_count = p.get("followers_count").or_else(|| p.get("followersCount"))
            .and_then(Value::as_u64).and_then(|n| u32::try_from(n).ok());
        let is_following = if kind == "following" { true } else {
            p.get("is_following").or_else(|| p.get("isFollowing"))
                .and_then(Value::as_bool).unwrap_or(false)
        };
        Some(Person { username, display_name, image_url, followers_count, is_following })
    }).collect();
    Ok(People { items: people })
}

pub(super) async fn list(args: Value) -> AppResult<Value> {
    let a: ListArgs = parse_args(args)?;
    if a.kind != "followers" && a.kind != "following" {
        return Err(AppError::invalid("kind must be followers or following"));
    }
    let session = engine::session()?;
    let username = a.username.filter(|v| !v.is_empty())
        .unwrap_or_else(|| engine::username().unwrap_or_else(|| session.username()));
    if username.is_empty() { return Err(AppError::invalid("missing username")); }
    let endpoint = format!("/user-profile-view/v3/profile/{}/{}?market=from_token", encode_component(&username), a.kind);
    let body = http::spc_get(&session, &endpoint, Some(JSON)).await?;
    let json = http::json(&body)?;
    to_value(&parse_people(&json, &a.kind)?)
}

// Serialize follow mutations without assuming a global server quota or inventing
// a long cooldown. A 429 from this OAuth client need not mean that the official
// Spotify application's own API session is limited too.
fn follow_gate() -> &'static Mutex<()> {
    static GATE: OnceLock<Mutex<()>> = OnceLock::new();
    GATE.get_or_init(|| Mutex::new(()))
}

/// Captured from the official Spotify desktop application on 2026-10-30:
/// POST https://api-partner.spotify.com/pathfinder/v2/query
/// operations followUsers/unfollowUsers with { variables: { usernames: [name] },
/// extensions: { persistedQuery: { version: 1, sha256Hash } } }.
/// The client sees `data.<operation>.responses[].result == true` on success.
/// This is an experimental integration: the endpoint and response are proven
/// for the desktop client, but Android-session authorization still needs a
/// live test. Never fall back to a second non-idempotent request on failure.
const FOLLOW_PARTNER_URL: &str = "https://api-partner.spotify.com/pathfinder/v2/query";
const FOLLOW_PERSISTED_QUERY: &str = "c00e0cb6c7766e7230fc256cf4fe07aec63b53d1160a323940fce7b664e95596";

fn follow_request_json(username: &str, follow: bool) -> Value {
    let operation = if follow { "followUsers" } else { "unfollowUsers" };
    serde_json::json!({
        "variables": { "usernames": [username] },
        "operationName": operation,
        "extensions": {
            "persistedQuery": { "version": 1, "sha256Hash": FOLLOW_PERSISTED_QUERY }
        }
    })
}

fn verify_follow_result(bytes: &[u8], username: &str, following: bool) -> AppResult<()> {
    let payload: Value = serde_json::from_slice(bytes).map_err(|_| {
        AppError::unavailable("Spotify returned an invalid Follow response")
    })?;
    if payload.get("errors").and_then(Value::as_array).is_some_and(|e| !e.is_empty()) {
        return Err(AppError::unavailable(
            "Spotify rejected the Follow operation; refresh the list before retrying",
        ));
    }
    let operation = if following { "followUsers" } else { "unfollowUsers" };
    let rows = payload.get("data")
        .and_then(|data| data.get(operation))
        .and_then(|value| value.get("responses"))
        .and_then(Value::as_array)
        .ok_or_else(|| AppError::unavailable(
            "Spotify returned no Follow confirmation; refresh the list before retrying",
        ))?;
    // Only a positive, matching response confirms a successful mutation.
    if rows.len() == 1
        && rows[0].get("username").and_then(Value::as_str) == Some(username)
        && rows[0].get("result").and_then(Value::as_bool) == Some(true)
    {
        return Ok(());
    }
    Err(AppError::unavailable(
        "Spotify did not confirm the Follow change; refresh the list before retrying",
    ))
}

pub(super) async fn follow(args: Value) -> AppResult<Value> {
    let a: FollowArgs = parse_args(args)?;
    let username = a.username.strip_prefix("spotify:user:").unwrap_or(&a.username);
    if username.is_empty() || username.len() > 128 || username.contains(':') ||
        username.contains('/') || username.contains('?') || username.contains('#') {
        return Err(AppError::invalid("invalid user ID"));
    }
    // A failed or ambiguous POST is not automatically replayed. The lock only
    // prevents two concurrent manual taps; there is no speculative cooldown.
    let _guard = follow_gate().try_lock().map_err(|_| {
        AppError::unavailable("A follow request is already in progress. Try again shortly.")
    })?;
    let session = engine::session()?;
    let token = session.login5().auth_token().await?;
    let client_token = session.spclient().client_token().await.map_err(|_| {
        AppError::unavailable("Spotify client token unavailable; please retry later")
    })?;
    let body = follow_request_json(username, a.following).to_string();
    let mut request = Request::builder().method(Method::POST).uri(FOLLOW_PARTNER_URL)
        .header(AUTHORIZATION, format!("{} {}", token.token_type, token.access_token))
        .header(ACCEPT, JSON)
        .header(CONTENT_TYPE, JSON)
        .header("app-platform", "Android-ARM")
        .body(Bytes::from(body))
        .map_err(|e| AppError::invalid(format!("invalid Follow request: {e}")))?;
    let value = HeaderValue::from_str(&client_token).map_err(|_| {
        AppError::unavailable("Invalid Spotify client token")
    })?;
    request.headers_mut().insert(HeaderName::from_static("client-token"), value);
    let response = http::send(Some(&session), request, http::TIMEOUT).await?;
    verify_follow_result(&response, username, a.following)?;
    log::info!("partner Follow operation confirmed; follow={}", a.following);
    to_value(&serde_json::json!({ "success": true }))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn parses_followers_and_following() {
        let v = serde_json::json!({"profiles": [
            {"uri":"spotify:user:alice", "name":"Alice", "image_url":"spotify:image:0123abcd", "followers_count":21, "is_following":false},
            {"uri":"spotify:artist:bad", "name":"No"}
        ]});
        let followers = parse_people(&v, "followers").unwrap();
        assert_eq!(followers.items.len(), 1);
        assert_eq!(followers.items[0].username, "alice");
        assert!(!followers.items[0].is_following);
        assert!(parse_people(&v, "following").unwrap().items[0].is_following);
    }

    #[test]
    fn captured_follow_request_shape() {
        let follow = follow_request_json("alice", true);
        assert_eq!(follow["operationName"], "followUsers");
        assert_eq!(follow["variables"]["usernames"], serde_json::json!(["alice"]));
        assert_eq!(follow["extensions"]["persistedQuery"]["sha256Hash"], FOLLOW_PERSISTED_QUERY);
        assert_eq!(follow_request_json("alice", false)["operationName"], "unfollowUsers");
    }

    #[test]
    fn captured_follow_confirmation_is_strict() {
        let success = br#"{"data":{"followUsers":{"responses":[{"username":"alice","result":true}]}}}"#;
        assert!(verify_follow_result(success, "alice", true).is_ok());
        assert!(verify_follow_result(success, "bob", true).is_err());
        assert!(verify_follow_result(success, "alice", false).is_err());
        let rejected = br#"{"data":{"followUsers":{"responses":[{"username":"alice","result":false}]}}}"#;
        assert!(verify_follow_result(rejected, "alice", true).is_err());
        let errors = br#"{"errors":[{"message":"rate limited"}],"data":{"followUsers":{"responses":[{"username":"alice","result":true}]}}}"#;
        assert!(verify_follow_result(errors, "alice", true).is_err());
    }


}


/// Spotify Android ncb0 Retrofit interface, listening-activity/v1/audience (POST protobuf).
/// AudienceResponse field 1 = repeated AudienceUser; AudienceUser fields: 1 username,
/// 2 restricted, 3 source, 4 hidden. No client-side account privacy approximation.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AudienceMember { username: String, restricted: bool, hidden: bool, source: u64 }

fn read_varint(buf: &[u8], at: &mut usize) -> AppResult<u64> {
    let mut v = 0u64;
    for shift in (0..=63).step_by(7) {
        let b = *buf.get(*at).ok_or_else(|| AppError::unavailable("Truncated audience protobuf"))?;
        *at += 1;
        v |= ((b & 0x7f) as u64) << shift;
        if b < 128 { return Ok(v); }
    }
    Err(AppError::unavailable("Malformed audience protobuf varint"))
}

fn proto_fields<'a>(buf: &'a [u8]) -> AppResult<Vec<(u32, u64, &'a [u8])>> {
    let mut pos = 0;
    let mut out = Vec::new();
    while pos < buf.len() {
        let key = read_varint(buf, &mut pos)?;
        let field = (key >> 3) as u32;
        if field == 0 { return Err(AppError::unavailable("Malformed protobuf field")); }
        let wire = key & 7;
        let mut number = 0;
        let data = match wire {
            0 => { number = read_varint(buf, &mut pos)?; &buf[pos..pos] }
            1 => { let end = pos.checked_add(8).filter(|n| *n <= buf.len())
                .ok_or_else(|| AppError::unavailable("Truncated protobuf 64-bit field"))?;
                let slice = &buf[pos..end]; pos = end; slice }
            2 => { let len = usize::try_from(read_varint(buf, &mut pos)?)
                .map_err(|_| AppError::unavailable("Invalid protobuf length"))?;
                let end = pos.checked_add(len).filter(|n| *n <= buf.len())
                    .ok_or_else(|| AppError::unavailable("Truncated protobuf data"))?;
                let slice = &buf[pos..end]; pos = end; slice }
            5 => { let end = pos.checked_add(4).filter(|n| *n <= buf.len())
                .ok_or_else(|| AppError::unavailable("Truncated protobuf 32-bit field"))?;
                let slice = &buf[pos..end]; pos = end; slice }
            _ => return Err(AppError::unavailable("Unsupported audience protobuf wire type")),
        };
        out.push((field, number, data));
    }
    Ok(out)
}

// The official Android service is created with RetrofitMaker.createWebgateService,
// not with a rotating spclient access point (the latter returns HTTP 503).
// Use the existing Spotify session credentials and preserve the protobuf wire format.
/// A protobuf POST/PUT to Spotify's webgate (`spclient.wg.spotify.com`), as the client's Retrofit services.
pub(super) async fn webgate_request(method: Method, path: &str, body: Vec<u8>) -> AppResult<Bytes> {
    audience_webgate_request(method, path, body).await
}

async fn audience_webgate_request(method: Method, path: &str, body: Vec<u8>) -> AppResult<Bytes> {
    let session = engine::session()?;
    let token = session.login5().auth_token().await?;
    let request_url = format!("https://spclient.wg.spotify.com{path}");
    let mut request = Request::builder()
        .method(method)
        .uri(request_url)
        .header(CONTENT_TYPE, "application/x-protobuf")
        .header(ACCEPT, "application/protobuf")
        .header("Content-Encoding", "identity")
        .header(AUTHORIZATION, format!("{} {}", token.token_type, token.access_token))
        .body(Bytes::from(body))
        .map_err(|e| AppError::unavailable(format!("Invalid audience request: {e}")))?;
    if let Ok(client_token) = session.spclient().client_token().await {
        if let Ok(value) = HeaderValue::from_str(&client_token) {
            request.headers_mut().insert(HeaderName::from_static("client-token"), value);
        }
    }
    Ok(http::send(Some(&session), request, http::TIMEOUT).await?)
}

/// Session's account-backed ProductState attribute. This is read-only:
/// setting it locally would not persist to Spotify's ProductState.PutValues.
pub(super) async fn listening_global(_args: Value) -> AppResult<Value> {
    let session = engine::session()?;
    let enabled = match session.get_user_attribute("publish-activity") {
        Some(value) if value == "1" => Some(true),
        Some(value) if value == "0" => Some(false),
        _ => None,
    };
    to_value(&serde_json::json!({ "enabled": enabled }))
}

/// Writes Spotify's global "all followers" listening-activity flag (`publish-activity`). This is the
/// call the desktop client makes: PUT /clientsettings/api/v1/ with a ClientSetting protobuf
/// (field 1 = key string, field 2 = { field 4 = value string }). Returns `{ enabled }` with the
/// value now stored. Does not touch the individual listening-activity audience.
pub(super) async fn set_listening_global(args: Value) -> AppResult<Value> {
    #[derive(serde::Deserialize)]
    struct Args { enabled: bool }
    let enabled: bool = serde_json::from_value::<Args>(args)
        .map_err(|e| AppError::invalid(format!("set_listening_global: {e}")))?
        .enabled;
    let value = if enabled { "1" } else { "0" };
    audience_webgate_request(Method::PUT, "/clientsettings/api/v1/", client_setting("publish-activity", value)).await?;
    // Keep the cached session attribute in step so an immediate listening_global read agrees.
    session_set_attribute("publish-activity", value);
    to_value(&serde_json::json!({ "enabled": enabled }))
}

/// The account's settings that Spotify's own settings page keeps as account attributes:
/// `(attribute, inverted)`, inverted where the switch shown is the opposite of the attribute.
const ACCOUNT_SWITCHES: &[(&str, bool)] = &[
    // "Include kids and family music in taste profile" is stored as "exclude".
    ("kids-family-exclude-enabled", true),
    ("campfire-show-suggestions", false),
    ("campfire-include-in-suggestions", false),
    ("campfire-played-receipts", false),
    ("campfire-saved-receipts", false),
    ("music-video-disabled", true),
    ("canvas-disabled", true),
    ("other-video-disabled", true),
    ("filter-explicit-content", false),
    ("autoplay", false),
    ("view-listening-activity", false),
    ("share-listening-activity", false),
];

/// The Android app version the attributes are asked for as: older ones don't know all of them.
const ANDROID_VERSION: &str = "9.2.8.2987";

/// Switches Spotify leaves out of its answer while they have their default, which is on (the kids
/// one whenever it is on, the others until they are first changed).
const ON_WHEN_MISSING: &[&str] = &[
    "kids-family-exclude-enabled",
    "campfire-show-suggestions",
    "campfire-include-in-suggestions",
    "campfire-played-receipts",
    "campfire-saved-receipts",
    "music-video-disabled",
    "canvas-disabled",
    "other-video-disabled",
    "view-listening-activity",
];

/// `catalog.accountSwitches {}` -> `{attribute: on}`, the way the switch is shown, as the account
/// has them now.
///
/// Spotify's app reads them from the user customization service, which answers by the platform and
/// version of the client token: the session's own attributes (a desktop client's) lack the mobile
/// ones.
pub(super) async fn account_switches(_args: Value) -> AppResult<Value> {
    let session = engine::session()?;
    let token = session.login5().auth_token().await?;
    let client_token = session.spclient().android_client_token(ANDROID_VERSION).await?;
    let request = Request::builder()
        .method(Method::POST)
        .uri("https://spclient.wg.spotify.com/user-customization-service/v1/customize")
        .header(CONTENT_TYPE, "application/protobuf")
        .header(ACCEPT, "application/protobuf")
        .header(AUTHORIZATION, format!("{} {}", token.token_type, token.access_token))
        .header("client-token", client_token)
        .body(Bytes::from(account_attributes_request()))
        .map_err(|e| AppError::unavailable(format!("Invalid account settings request: {e}")))?;
    let raw = http::send(Some(&session), request, http::TIMEOUT).await?;
    let attributes = account_attributes(&raw)?;
    // The session's explicit filter follows a change made in Spotify (it got its copy at login).
    const EXPLICIT: &str = "filter-explicit-content";
    if let Some(value) = attributes.get(EXPLICIT).filter(|v| matches!(v.as_str(), "0" | "1")) {
        if session.get_user_attribute(EXPLICIT).as_ref() != Some(value) {
            session.set_user_attribute(EXPLICIT, value);
        }
    }
    Ok(Value::Object(shown_switches(&attributes)))
}

/// A `UcsRequest` for the account attributes: caller info (1: app, version, reason) and the empty
/// attributes request (3).
fn account_attributes_request() -> Vec<u8> {
    let mut caller = Vec::new();
    proto_len_delimited(&mut caller, 1, b"com.spotify.music");
    proto_len_delimited(&mut caller, 2, ANDROID_VERSION.as_bytes());
    proto_len_delimited(&mut caller, 3, b"BLOCKING");
    let mut body = Vec::new();
    proto_len_delimited(&mut body, 1, &caller);
    proto_len_delimited(&mut body, 3, &[]);
    body
}

/// The attributes of a `UcsResponseWrapper`: success (1) > account attributes (3) > map entries
/// (1: name 1, value 2, which is a bool 2, a long 3 or a string 4).
fn account_attributes(raw: &[u8]) -> AppResult<std::collections::HashMap<String, String>> {
    fn part<'a>(buf: &'a [u8], wanted: u32) -> AppResult<Option<&'a [u8]>> {
        Ok(proto_fields(buf)?.into_iter().find(|f| f.0 == wanted).map(|f| f.2))
    }
    let attributes = match part(raw, 1)? {
        Some(success) => part(success, 3)?,
        None => None,
    }
    .ok_or_else(|| AppError::unavailable("Spotify returned no account settings"))?;
    let mut out = std::collections::HashMap::new();
    for (field, _, entry) in proto_fields(attributes)? {
        if field != 1 {
            continue;
        }
        let (Some(name), Some(value)) = (part(entry, 1)?, part(entry, 2)?) else { continue };
        let Some((field, number, text)) = proto_fields(value)?.into_iter().next() else { continue };
        let value = if field == 4 { String::from_utf8_lossy(text).into_owned() } else { number.to_string() };
        out.insert(String::from_utf8_lossy(name).into_owned(), value);
    }
    Ok(out)
}

fn shown_switches(attributes: &std::collections::HashMap<String, String>) -> serde_json::Map<String, Value> {
    // Only an answer for the mobile app leaves a switch out because of its default.
    let mobile = attributes.keys().any(|k| k.starts_with("campfire"));
    ACCOUNT_SWITCHES
        .iter()
        .filter_map(|(key, inverted)| {
            let on = match attributes.get(*key).map(String::as_str) {
                Some("1" | "true") => !*inverted,
                Some("0" | "false") => *inverted,
                None if mobile && ON_WHEN_MISSING.contains(key) => true,
                _ => return None,
            };
            Some(((*key).to_string(), Value::Bool(on)))
        })
        .collect()
}

/// `catalog.setAccountSwitch {key, on}` (the same write as [`set_listening_global`]).
pub(super) async fn set_account_switch(args: Value) -> AppResult<Value> {
    #[derive(serde::Deserialize)]
    struct Args {
        key: String,
        on: bool,
    }
    let a: Args = serde_json::from_value(args).map_err(|e| AppError::invalid(format!("set_account_switch: {e}")))?;
    let (key, inverted) = ACCOUNT_SWITCHES.iter().find(|s| s.0 == a.key).ok_or_else(|| AppError::invalid("Unknown setting"))?;
    let value = if a.on != *inverted { "1" } else { "0" };
    audience_webgate_request(Method::PUT, "/clientsettings/api/v1/", client_setting(key, value)).await?;
    session_set_attribute(key, value);
    to_value(&a.on)
}

const NOTIFICATIONS: &str = "/notifs-preferences/v8/preferences";

/// The headers Spotify's notification settings page sends with each request.
const NOTIFICATION_HEADERS: &[(&str, &str)] = &[("source", "settings"), ("page-uri", "spotify:internal:preferences:notifications")];

/// A JSON request to Spotify's client API, signed in as the session.
async fn json_request(method: Method, path: &str, body: Vec<u8>, headers: &[(&'static str, &'static str)]) -> AppResult<Bytes> {
    let session = engine::session()?;
    let token = session.login5().auth_token().await?;
    let mut request = Request::builder()
        .method(method)
        .uri(format!("https://spclient.wg.spotify.com{path}"))
        .header(AUTHORIZATION, format!("{} {}", token.token_type, token.access_token))
        .header(ACCEPT, http::JSON)
        .header(CONTENT_TYPE, http::JSON);
    for (k, v) in headers {
        request = request.header(*k, *v);
    }
    let mut request = request.body(Bytes::from(body)).map_err(|e| AppError::unavailable(format!("Invalid request: {e}")))?;
    if let Ok(client_token) = session.spclient().client_token().await {
        if let Ok(value) = HeaderValue::from_str(&client_token) {
            request.headers_mut().insert(HeaderName::from_static("client-token"), value);
        }
    }
    Ok(http::send(Some(&session), request, http::TIMEOUT).await?)
}

/// `catalog.notifications {locale}`: the account's notification preferences, as Spotify groups
/// them (`{type, key, name, description, items: [{key, name, description, channels: {push, email}}]}`).
pub(super) async fn notifications(args: Value) -> AppResult<Value> {
    let locale: String = args["locale"].as_str().unwrap_or("en").chars().filter(|c| c.is_ascii_alphanumeric() || matches!(c, '-' | '_')).collect();
    let raw = json_request(Method::GET, &format!("{NOTIFICATIONS}?locale={locale}&flatten_social_notification_preferences=false"), Vec::new(), NOTIFICATION_HEADERS).await?;
    serde_json::from_slice(&raw).map_err(|e| AppError::unavailable(format!("Notification settings: {e}")))
}

/// `catalog.setNotification {key, channel: "push" | "email", on}`.
pub(super) async fn set_notification(args: Value) -> AppResult<Value> {
    #[derive(serde::Deserialize)]
    struct Args {
        key: String,
        channel: String,
        on: bool,
    }
    let a: Args = serde_json::from_value(args).map_err(|e| AppError::invalid(format!("set_notification: {e}")))?;
    if !matches!(a.channel.as_str(), "push" | "email") {
        return Err(AppError::invalid("Unknown notification channel"));
    }
    let body = serde_json::json!([{ "optOutType": a.key, "channel": a.channel, "value": a.on }]);
    json_request(Method::PUT, NOTIFICATIONS, body.to_string().into_bytes(), NOTIFICATION_HEADERS).await?;
    to_value(&a.on)
}

/// A ClientSetting protobuf for the clientsettings service: field 1 is the key, field 2 is a
/// message whose field 4 is the value (`publish-activity` -> "0"/"1").
fn client_setting(key: &str, value: &str) -> Vec<u8> {
    let mut inner = Vec::new();
    proto_len_delimited(&mut inner, 4, value.as_bytes());
    let mut out = Vec::new();
    proto_len_delimited(&mut out, 1, key.as_bytes());
    proto_len_delimited(&mut out, 2, &inner);
    out
}

/// Appends a length-delimited protobuf field (wire type 2).
fn proto_len_delimited(out: &mut Vec<u8>, field: u64, payload: &[u8]) {
    append_varint(out, (field << 3) | 2);
    append_varint(out, payload.len() as u64);
    out.extend_from_slice(payload);
}

/// Updates the session's cached product-state attribute so a later read reflects the write at once.
fn session_set_attribute(key: &str, value: &str) {
    if let Ok(session) = engine::session() {
        session.set_user_attribute(key, value);
    }
}

// Read-only Mercury routing probe: no write and no logging of payload bytes.
async fn probe_product_state_mercury() {
    let uri = "sp://esperanto/spotify.product_state.esperanto.proto.ProductState/SubValues";
    let session = match engine::session() {
        Ok(s) => s,
        Err(e) => { log::warn!("[productstate-probe] no session: {e}"); return; }
    };
    // SubValues is a streaming RPC in the Android client. Probe Mercury SUB,
    // not GET, and do not send any setting changes or log account values.
    match tokio::time::timeout(
        std::time::Duration::from_secs(5),
        session.mercury().subscribe(uri),
    ).await {
        Ok(Ok(mut updates)) => {
            log::info!("[productstate-probe] SUB accepted (subscription created)");
            match tokio::time::timeout(
                std::time::Duration::from_secs(2), updates.recv(),
            ).await {
                Ok(Some(response)) => {
                    let size: usize = response.payload.iter().map(|p| p.len()).sum();
                    log::info!("[productstate-probe] SUB update status={} parts={} bytes={}",
                        response.status_code, response.payload.len(), size);
                }
                Ok(None) => log::info!("[productstate-probe] SUB stream closed"),
                Err(_) => log::info!("[productstate-probe] SUB accepted; no update within 2s"),
            }
        }
        Ok(Err(e)) => log::warn!("[productstate-probe] SUB request error: {e}"),
        Err(_) => log::warn!("[productstate-probe] SUB timed out after 5 seconds"),
    }
}

pub(super) async fn listening_audience(_args: Value) -> AppResult<Value> {
    //tokio::spawn(probe_product_state_mercury());
    // Read-only diagnostic; never infer global setting from individual selections.
    let session = engine::session()?;
    match session.get_user_attribute("publish-activity") {
        Some(value) if value == "1" || value == "0" =>
            log::info!("[listening-global] publish-activity present; enabled={}", value == "1"),
        Some(_) => log::warn!("[listening-global] publish-activity has unexpected value"),
        None => log::info!("[listening-global] publish-activity absent from session attributes"),
    }
    //probe_profile_privacy().await;
    // Spotify calls AudienceRequest builder n(), setting field 1 (unused) to true.
    // The wire bytes are 08 01 rather than the empty default-instance message.
    let raw = audience_webgate_request(Method::POST, "/listening-activity/v1/audience", vec![0x08, 0x01]).await?;
    let mut users = Vec::new();
    for (field, _, data) in proto_fields(&raw)? {
        if field != 1 { continue; }
        let mut username = String::new();
        let mut restricted = false;
        let mut hidden = false;
        // AudienceUser.source: 1 a direct chat, 2 a group chat ("In a group with you").
        let mut source = 0;
        for (f, number, bytes) in proto_fields(data)? {
            match f {
                1 => username = String::from_utf8(bytes.to_vec())
                    .map_err(|_| AppError::unavailable("Invalid audience username"))?,
                2 => restricted = number != 0,
                3 => source = number,
                4 => hidden = number != 0,
                _ => {}
            }
        }
        if !username.is_empty() {
            users.push(AudienceMember { username, restricted, hidden, source });
        }
    }
    to_value(&serde_json::json!({ "users": users }))
}

/// ProductState write probe. Encodes a PutValuesRequest with one pair {publish-activity: <current>}
/// — a no-op write — and tries each candidate Esperanto spclient path, logging the HTTP status.
/// Non-destructive: it rewrites the value the account already has, so nothing changes even on success.
/// A 200 identifies a path we can then use to actually flip the setting.
async fn probe_profile_privacy() {
    let session = match engine::session() { Ok(s) => s, Err(_) => return };
    let current = session.get_user_attribute("publish-activity").unwrap_or_else(|| "0".into());
    let body = encode_put_values("publish-activity", &current);
    log::info!("[ps-write] trying no-op PutValues publish-activity={current} body={}", hex(&body));
    let paths = [
        "/esperanto/spotify.product_state.esperanto.proto.ProductState/PutValues",
        "/connect-state/v1/product-state/PutValues",
        "/product-state/v1/PutValues",
    ];
    for path in paths {
        match audience_webgate_request(Method::POST, path, body.clone()).await {
            Ok(bytes) => { log::info!("[ps-write] OK {path} -> {} bytes: {}", bytes.len(), hex(&bytes)); return; }
            Err(e) => log::warn!("[ps-write] {path} failed: {e}"),
        }
    }
    log::warn!("[ps-write] no candidate path accepted PutValues");
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect::<String>()
}

/// A `PutValuesRequest { pairs: { key: value } }`: field 1 is a protobuf map, each entry a length-
/// delimited message of field 1 (key string) and field 2 (value string).
fn encode_put_values(key: &str, value: &str) -> Vec<u8> {
    let mut entry = Vec::new();
    entry.push(0x0a); append_varint(&mut entry, key.len() as u64); entry.extend_from_slice(key.as_bytes());
    entry.push(0x12); append_varint(&mut entry, value.len() as u64); entry.extend_from_slice(value.as_bytes());
    let mut out = Vec::new();
    out.push(0x0a); append_varint(&mut out, entry.len() as u64); out.extend_from_slice(&entry);
    out
}

#[derive(Deserialize)]
struct RestrictArgs { username: String, restrict: bool }

fn append_varint(out: &mut Vec<u8>, mut value: u64) {
    while value > 127 { out.push((value as u8 & 0x7f) | 0x80); value >>= 7; }
    out.push(value as u8);
}

pub(super) async fn restrict_audience(args: Value) -> AppResult<Value> {
    let a: RestrictArgs = parse_args(args)?;
    let username = a.username.strip_prefix("spotify:user:").unwrap_or(&a.username);
    if username.is_empty() || username.contains('/') || username.contains(':') || username.len() > 256 {
        return Err(AppError::invalid("Invalid audience username"));
    }
    // RestrictAudienceUserRequest field 1 = username (string), field 2 = restrict (bool).
    let mut body = vec![0x0a];
    append_varint(&mut body, username.len() as u64);
    body.extend_from_slice(username.as_bytes());
    body.extend_from_slice(&[0x10, if a.restrict { 1 } else { 0 }]);
    // Official Retrofit @pfo0 maps to HTTP PUT (ra50.java), not POST.
    audience_webgate_request(Method::PUT, "/listening-activity/v1/audience/restrict", body).await?;
    to_value(&serde_json::json!({ "success": true }))
}

#[cfg(test)]
mod audience_tests {
    use super::*;
    #[test]
    fn audience_fields_decode() {
        let user = [0x0a, 0x03, b'b', b'o', b'b', 0x10, 0x01, 0x20, 0x00];
        let f = proto_fields(&user).unwrap();
        assert_eq!(f[0].0, 1);
        assert_eq!(f[0].2, b"bob");
        assert_eq!(f[1].0, 2);
        assert_eq!(f[1].1, 1);
    }

    #[test]
    fn reads_the_account_switches_of_a_customization_answer() {
        fn msg(field: u64, payload: &[u8]) -> Vec<u8> {
            let mut out = Vec::new();
            proto_len_delimited(&mut out, field, payload);
            out
        }
        let entry = |name: &str, value: Vec<u8>| msg(1, &[msg(1, name.as_bytes()), msg(2, &value)].concat());
        let attributes = [
            entry("campfire-saved-receipts", vec![2 << 3, 0]),
            entry("campfire-played-receipts", vec![2 << 3, 1]),
            entry("canvas-disabled", msg(4, b"1")),
            entry("autoplay", vec![3 << 3, 1]),
            entry("music-video-disabled", msg(4, b"")),
            entry("country", msg(4, b"SE")),
        ]
        .concat();
        let shown = shown_switches(&account_attributes(&msg(1, &msg(3, &attributes))).unwrap());
        assert_eq!(
            Value::Object(shown),
            serde_json::json!({
                "campfire-saved-receipts": false,
                "campfire-played-receipts": true,
                "canvas-disabled": false,
                "autoplay": true,
                // Left out of the answer: on, their default. The explicit filter has none.
                "kids-family-exclude-enabled": true,
                "campfire-show-suggestions": true,
                "campfire-include-in-suggestions": true,
                "other-video-disabled": true,
                "view-listening-activity": true,
            })
        );
        let desktop = account_attributes(&msg(1, &msg(3, &entry("autoplay", msg(4, b"0"))))).unwrap();
        assert_eq!(Value::Object(shown_switches(&desktop)), serde_json::json!({ "autoplay": false }));
        assert!(account_attributes(&msg(2, b"")).is_err(), "an error answer has no settings");
    }
}

/// The signed-in username for socialgraph paths.
fn own_username() -> AppResult<String> {
    let session = engine::session()?;
    Ok(engine::username().unwrap_or_else(|| session.username()))
}

/// `catalog.blockedUsers` → `{users: [{username, name}]}`: `GET socialgraph/v4/{me}/is-blocking`
/// (`RelationsUsernameResponse{1: repeated {1: username, 2: timestamp}, 2: next_page_token}`).
pub(super) async fn blocked_users(_args: Value) -> AppResult<Value> {
    let session = engine::session()?;
    let me = encode_component(&own_username()?);
    let mut users: Vec<String> = Vec::new();
    let mut token = String::new();
    for _ in 0..10 {
        // The first page is asked for without a token: an empty one is answered with HTTP 500.
        let page = if token.is_empty() { String::new() } else { format!("pageToken={}&", encode_component(&token)) };
        let path = format!("/socialgraph/v4/{me}/is-blocking?{page}limit=50");
        let raw = http::spc_get_plain(&session, &path, Some(http::PROTOBUF)).await
            .map_err(|e| AppError::unavailable(format!("Unable to load blocked users: {}", e.status.map_or("network error".into(), |s| format!("HTTP {s}")))))?;
        token.clear();
        for (field, _, data) in proto_fields(&raw)? {
            match field {
                1 => if let Some((_, _, u)) = proto_fields(data)?.into_iter().find(|f| f.0 == 1) {
                    users.push(String::from_utf8_lossy(u).into_owned());
                },
                2 => token = String::from_utf8_lossy(data).into_owned(),
                _ => {}
            }
        }
        if token.is_empty() {
            break;
        }
    }
    super::user::resolve_names(&session, users.iter().map(String::as_str)).await;
    let list: Vec<Value> = users.iter().map(|u| serde_json::json!({ "username": u, "name": super::user::cached_name(u) })).collect();
    to_value(&serde_json::json!({ "users": list }))
}

/// `catalog.setBlocked {username, blocked}`: `POST` (block, as the APK) or `DELETE` (unblock)
/// `socialgraph/v4/{me}/is-blocking/{username}`.
pub(super) async fn set_blocked(args: Value) -> AppResult<Value> {
    #[derive(Deserialize)]
    struct A { username: String, blocked: bool }
    let a: A = parse_args(args)?;
    let user = a.username.strip_prefix("spotify:user:").unwrap_or(&a.username);
    if user.is_empty() || user.len() > 256 || user.chars().any(char::is_control) {
        return Err(AppError::invalid("Invalid username"));
    }
    let session = engine::session()?;
    let path = format!("/socialgraph/v4/{}/is-blocking/{}", encode_component(&own_username()?), encode_component(user));
    let method = if a.blocked { Method::POST } else { Method::DELETE };
    http::spc_send_once(&session, method, &path, http::PROTOBUF, http::PROTOBUF, Vec::new()).await
        .map_err(|e| AppError::unavailable(format!("Unable to {} {user}: {}", if a.blocked { "block" } else { "unblock" },
            e.status.map_or("network error".into(), |s| format!("HTTP {s}")))))?;
    to_value(&true)
}
