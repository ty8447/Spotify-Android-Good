//! Resolving arbitrary entity/context URIs into `MediaRef` tiles (recently played, home).

use super::metadata::{self, Fetched};
use super::playlist;
use super::util::{parse_uri, UriKind};
use crate::models::{AlbumRef, ArtistRef, MediaRef, MediaType, PlaylistRef, ShowRef, Track};
use librespot_core::Session;
use std::collections::{HashMap, HashSet};

pub(crate) fn join_artists(artists: &[ArtistRef]) -> Option<String> {
    let s = artists.iter().map(|a| a.name.as_str()).filter(|n| !n.is_empty()).collect::<Vec<_>>().join(", ");
    (!s.is_empty()).then_some(s)
}

pub(crate) fn album_media(a: &AlbumRef) -> MediaRef {
    MediaRef {
        kind: MediaType::Album,
        uri: a.uri.clone(),
        name: a.name.clone(),
        subtitle: join_artists(&a.artists),
        images: a.images.clone(),
    }
}

pub(crate) fn artist_media(a: &ArtistRef) -> MediaRef {
    MediaRef { kind: MediaType::Artist, uri: a.uri.clone(), name: a.name.clone(), subtitle: None, images: a.images.clone() }
}

/// Whether a playlist owner's bare `username` is a human-readable handle (an old-style account
/// name) rather than an opaque account id. Modern Spotify accounts have ids like
/// `31m4z...` — a long run of letters and digits with no separators — which should never be shown
/// to the user in place of a display name. Legacy handles ("jsmith", "cole.r") are shorter and
/// usually carry separators or vowel patterns, so they stay.
fn readable_username(username: &str) -> bool {
    let opaque = username.len() >= 22 && username.chars().all(|c| c.is_ascii_alphanumeric());
    let hex_id = username.len() >= 16 && username.chars().all(|c| c.is_ascii_hexdigit());
    !username.is_empty() && !opaque && !hex_id
}

pub(crate) fn playlist_media(p: &PlaylistRef) -> MediaRef {
    MediaRef {
        kind: MediaType::Playlist,
        uri: p.uri.clone(),
        name: p.name.clone(),
        // Prefer the description, then the owner's resolved display name. Fall back to the bare
        // username only when it reads like a real handle — never a raw opaque account id (see
        // `readable_username`), so Recents shelves read "Cole R." or nothing, not "31m4z…".
        subtitle: p.description.clone().or_else(|| {
            p.owner.as_ref().and_then(|o| {
                o.display_name.clone().or_else(|| Some(o.username.clone()).filter(|u| readable_username(u)))
            })
        }),
        images: p.images.clone(),
    }
}

pub(crate) fn show_media(s: &ShowRef) -> MediaRef {
    MediaRef { kind: MediaType::Show, uri: s.uri.clone(), name: s.name.clone(), subtitle: s.publisher.clone(), images: s.images.clone() }
}

pub(crate) fn track_media(t: &Track) -> MediaRef {
    MediaRef {
        kind: MediaType::Track,
        uri: t.uri.clone(),
        name: t.name.clone(),
        subtitle: join_artists(&t.artists),
        images: t.album.as_ref().map(|a| a.images.clone()).unwrap_or_default(),
    }
}

pub(crate) fn episode_media(e: &crate::models::Episode) -> MediaRef {
    MediaRef {
        kind: MediaType::Episode,
        uri: e.uri.clone(),
        name: e.name.clone(),
        subtitle: e.show.as_ref().map(|s| s.name.clone()),
        images: e.images.clone(),
    }
}

/// The fixed playlists Spotify lists the user's own Liked Songs and Your Episodes as, e.g. in
/// recently played (its client treats these ids as the collections, whoever is logged in).
const LIKED_SONGS_PLAYLIST: &str = "spotify:playlist:37i9dQZF1F5p3rmiWPIYgZ";
const YOUR_EPISODES_PLAYLIST: &str = "spotify:playlist:37i9dQZF1FgnTBfUlzkeKt";

/// The one URI of the user's collections for any of their aliases (the playlists above,
/// `spotify:collection:…`); other URIs unchanged.
pub(crate) fn canonical_collection(uri: &str, user: &str) -> String {
    match uri {
        _ if user.is_empty() => uri.to_string(),
        LIKED_SONGS_PLAYLIST | "spotify:collection" | "spotify:collection:tracks" => format!("spotify:user:{user}:collection"),
        YOUR_EPISODES_PLAYLIST | "spotify:collection:your-episodes" => format!("spotify:user:{user}:collection:your-episodes"),
        _ => uri.to_string(),
    }
}

/// `spotify:user:<u>:collection` (Liked Songs) and `…:collection:your-episodes`.
pub(crate) fn collection_media(uri: &str) -> Option<MediaRef> {
    let parts: Vec<&str> = uri.split(':').collect();
    let name = match parts.as_slice() {
        ["spotify", "user", _, "collection"] | ["spotify", "collection", "tracks"] => "Liked Songs",
        ["spotify", "user", _, "collection", "your-episodes"] | ["spotify", "collection", "your-episodes"] => {
            "Your Episodes"
        }
        _ => return None,
    };
    Some(MediaRef { kind: MediaType::Collection, uri: uri.to_string(), name: name.to_string(), subtitle: None, images: Vec::new() })
}

/// Resolves `uris` into tiles (order kept, duplicates and unresolvable URIs dropped). Every
/// lookup is batched per kind; failures of one kind only drop that kind.
pub(crate) async fn resolve(session: &Session, uris: &[String]) -> Vec<MediaRef> {
    resolve_checked(session, uris).await.0
}

/// [`resolve`], also telling whether some tiles are missing because a lookup failed (network,
/// rate limit, a header lookup left for later) rather than because the item has no data.
pub(crate) async fn resolve_checked(session: &Session, uris: &[String]) -> (Vec<MediaRef>, bool) {
    let mut seen = HashSet::new();
    let mut ordered: Vec<(String, Option<UriKind>)> = Vec::new();
    for uri in uris {
        let parsed = parse_uri(uri);
        let key = parsed.as_ref().map(|p| p.uri()).unwrap_or_else(|| uri.clone());
        if seen.insert(key.clone()) {
            ordered.push((key, parsed.map(|p| p.kind)));
        }
    }
    let of = |k: UriKind| -> Vec<String> {
        ordered.iter().filter(|(_, kind)| *kind == Some(k)).map(|(u, _)| u.clone()).collect()
    };
    let (album_uris, artist_uris, show_uris, track_uris, episode_uris, playlist_uris) = (
        of(UriKind::Album),
        of(UriKind::Artist),
        of(UriKind::Show),
        of(UriKind::Track),
        of(UriKind::Episode),
        of(UriKind::Playlist),
    );
    let (albums, artists, shows, tracks, episodes, playlists) = tokio::join!(
        metadata::album_lookup(session, &album_uris),
        metadata::artist_lookup(session, &artist_uris),
        metadata::show_lookup(session, &show_uris),
        metadata::track_lookup(session, &track_uris),
        metadata::episode_lookup(session, &episode_uris),
        playlist::headers(session, &playlist_uris, usize::MAX),
    );
    let albums = Fetched::or_all_failed(albums, &album_uris);
    let artists = Fetched::or_all_failed(artists, &artist_uris);
    let shows = Fetched::or_all_failed(shows, &show_uris);
    let tracks = Fetched::or_all_failed(tracks, &track_uris);
    let episodes = Fetched::or_all_failed(episodes, &episode_uris);
    let incomplete = playlists.incomplete
        || albums.any_failed(album_uris.iter())
        || artists.any_failed(artist_uris.iter())
        || shows.any_failed(show_uris.iter())
        || tracks.any_failed(track_uris.iter())
        || episodes.any_failed(episode_uris.iter());
    let playlists: HashMap<String, PlaylistRef> = playlists.refs;
    let tiles = ordered
        .iter()
        .filter_map(|(uri, kind)| match kind {
            Some(UriKind::Album) => albums.map.get(uri).map(|a| album_media(&a.album)),
            Some(UriKind::Artist) => artists.map.get(uri).map(|a| artist_media(&a.artist)),
            Some(UriKind::Show) => shows.map.get(uri).map(|s| show_media(&s.show)),
            Some(UriKind::Track) => tracks.map.get(uri).map(|t| track_media(t)),
            Some(UriKind::Episode) => episodes.map.get(uri).map(|e| episode_media(e)),
            Some(UriKind::Playlist) => playlists.get(uri).map(playlist_media),
            None => collection_media(uri),
        })
        .filter(|m| !m.name.is_empty())
        .collect();
    (tiles, incomplete)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn collection_tiles() {
        assert_eq!(collection_media("spotify:user:alice:collection").unwrap().name, "Liked Songs");
        assert_eq!(collection_media("spotify:user:alice:collection:your-episodes").unwrap().name, "Your Episodes");
        assert!(collection_media("spotify:user:alice:collection:artist:x").is_none());
        assert!(collection_media("spotify:station:artist:x").is_none());
    }

    #[test]
    fn collection_aliases_are_one_uri() {
        for alias in ["spotify:playlist:37i9dQZF1F5p3rmiWPIYgZ", "spotify:collection:tracks", "spotify:user:alice:collection"] {
            let uri = canonical_collection(alias, "alice");
            assert_eq!(uri, "spotify:user:alice:collection");
            assert_eq!(collection_media(&uri).unwrap().name, "Liked Songs");
        }
        let episodes = canonical_collection("spotify:playlist:37i9dQZF1FgnTBfUlzkeKt", "alice");
        assert_eq!(collection_media(&episodes).unwrap().name, "Your Episodes");
        // A playlist someone made, whatever its name, stays a playlist.
        assert_eq!(canonical_collection("spotify:playlist:282bi4LhJivzoIhbra8mRl", "alice"), "spotify:playlist:282bi4LhJivzoIhbra8mRl");
    }

    #[test]
    fn playlist_owner_subtitle_hides_opaque_ids() {
        use crate::models::PlaylistOwner;
        let mk = |description: Option<&str>, username: &str, display: Option<&str>| {
            playlist_media(&PlaylistRef {
                uri: "spotify:playlist:x".into(),
                name: "P".into(),
                description: description.map(str::to_string),
                owner: Some(PlaylistOwner { username: username.into(), display_name: display.map(str::to_string) }),
                ..Default::default()
            })
            .subtitle
        };
        // Description wins; then a resolved display name.
        assert_eq!(mk(Some("chill vibes"), "31m4z6k7q9w2e5r8t1y4u7i0o3a6", None).as_deref(), Some("chill vibes"));
        assert_eq!(mk(None, "31m4z6k7q9w2e5r8t1y4u7i0o3a6", Some("Cole R.")).as_deref(), Some("Cole R."));
        // An opaque modern id with no display name is hidden rather than shown raw.
        assert_eq!(mk(None, "31m4z6k7q9w2e5r8t1y4u7i0o3a6", None), None);
        // A readable legacy handle still shows.
        assert_eq!(mk(None, "jsmith", None).as_deref(), Some("jsmith"));
        assert_eq!(mk(None, "cole.r", None).as_deref(), Some("cole.r"));
    }

    #[test]
    fn media_subtitles() {
        let a = AlbumRef {
            uri: "spotify:album:x".into(),
            name: "X".into(),
            artists: vec![ArtistRef { uri: "a".into(), name: "A".into(), images: vec![] }, ArtistRef {
                uri: "b".into(),
                name: "B".into(),
                images: vec![],
            }],
            ..Default::default()
        };
        assert_eq!(album_media(&a).subtitle.as_deref(), Some("A, B"));
        let v = serde_json::to_value(album_media(&a)).unwrap();
        assert_eq!(v["type"], "album");
    }
}
