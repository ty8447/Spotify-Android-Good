//! Catalog, library, search, home and lyrics through Spotify's internal APIs
//! (docs/ARCHITECTURE.md §6.3, §6.5, §9.8).
//!
//! Public API used by other modules (stable contract): [`metadata`].
//!
//! | RPC | primary source | fallbacks |
//! |---|---|---|
//! | `catalog.tracks/episodes/album/artist/show` | extended-metadata `*_V4` (batched, cached) | show episodes: `SHOW_V4_EPISODES_ASSOC`, context-resolve |
//! | `catalog.playlist` | `GET playlist/v2/playlist/{id}?from&length` (protobuf) | whole list sliced locally |
//! | `catalog.playlistUris` | the same list, items only (no metadata) | whole list sliced locally |
//! | `library.playlists` | `playlist/v2/user/{u}/rootlist` (decorated) | per-playlist header lookups |
//! | `library.*` | `collection/v2/paging|contains|write` (JSON, as the web player) | protobuf collection2v2; Liked Songs via context-resolve |
//! | `playlist.*` | JSON `ListChanges`/`Delta` to `playlist/v2` | protobuf encoding |
//! | `catalog.search` | pathfinder `searchDesktop` | `searchview/km/v4`, context-resolve `spotify:search:` |
//! | `catalog.home` | pathfinder `home` | local feed (recents, rootlist, artists, radio) |
//! | `catalog.lyrics` | `color-lyrics/v2` (+ cover image variant) | – |
//! | `catalog.radio` | `inspiredby-mix/v2` | `radio-apollo/v3/stations` |
//! | `catalog.recentlyPlayed` / `catalog.user` | `recently-played/v3` / `user-profile-view/v3` | session attributes for me |
//! | `catalog.whatsNew` / `catalog.friendActivity` | pathfinder `queryWhatsNewFeed` / `presence-view/v1/buddylist` | – |

mod collection;
mod context;
mod feeds;
mod home;
mod http;
mod jam;
mod inflate;
mod lyrics;
pub mod metadata;
mod pages;
mod pathfinder;
mod pfparse;
mod played;
mod playlist;
mod profile_privacy;
mod proto;
pub(crate) mod push;
mod radio;
mod showextras;
mod playlistextras;
mod video;
mod watchfeed;
mod recent;
mod refs;
mod search;
mod scannable;
mod messaging;
pub(crate) mod mix;
mod mixedit;
mod social;
mod stickers;
pub(crate) mod user;
mod util;
mod wrapped;

use crate::engine;
use crate::error::{AppError, AppResult, ErrorCode};
use librespot_core::Session;
use parking_lot::Mutex;
use serde_json::Value;

/// The account the per-user caches were last filled for.
static ACCOUNT: Mutex<Option<String>> = Mutex::new(None);

/// The logged-in username, which owns the per-user caches (library snapshots, the Liked Songs
/// fallback, the rootlist, playlist headers). When it differs from the account they were filled
/// for (a new login without a logout), they are dropped first. Entries are also tagged with
/// their owner, so a load for the previous account that finishes late is never served.
pub(crate) fn account(session: &Session) -> AppResult<String> {
    let user = engine::username().unwrap_or_else(|| session.username());
    if user.is_empty() {
        return Err(AppError::new(ErrorCode::NotLoggedIn, "no username"));
    }
    if switch_account(&user) {
        log::info!("catalog: account changed, dropping the previous account's caches");
        clear_user_state();
        *ACCOUNT.lock() = Some(user.clone());
    }
    Ok(user)
}

/// Records `user` as the cache owner; true when another account owned the caches before.
fn switch_account(user: &str) -> bool {
    let mut account = ACCOUNT.lock();
    let changed = account.as_deref().is_some_and(|a| a != user);
    *account = Some(user.to_string());
    changed
}

/// Forgets everything the catalog holds for the logged-in account: library snapshots, the Liked
/// Songs fallback, the rootlist, playlist headers, lyrics and pathfinder token state. Entity
/// metadata is separate ([`metadata::clear_cache`]). Called on logout; an account switch without
/// logout is detected by [`account`].
pub(crate) fn clear_user_state() {
    collection::forget_account();
    playlist::forget_account();
    lyrics::forget_account();
    pathfinder::forget_account();
    *ACCOUNT.lock() = None;
}

pub async fn handle(method: &str, args: Value) -> AppResult<Value> {
    match method {
        "catalog.tracks" => pages::tracks(args).await,
        "catalog.trackPreview" => pages::track_preview(args).await,
        "catalog.episodes" => pages::episodes(args).await,
        "catalog.album" => pages::album(args).await,
        "catalog.artist" => pages::artist(args).await,
        "catalog.show" => pages::show(args).await,
        "catalog.playlist" => playlist::playlist(args).await,
        "catalog.playlistUris" => playlist::playlist_uris(args).await,
        "catalog.search" => search::rpc(args).await,
        "catalog.searchSuggestions" => search::suggestions(args).await,
        "catalog.resolveScannable" => scannable::resolve(args).await,
        "catalog.jamServiceStatus" => jam::service_status().await,
        "catalog.jamInvitationLink" => jam::invitation_link().await,
        "catalog.jamAskToJoin" => jam::ask_to_join(args).await,
        "catalog.jamAskToJoinListener" => jam::ask_to_join_listener(args).await,
        "catalog.jamOutgoingStatus" => jam::outgoing_request_status(args).await,
        "catalog.jamCancelOutgoingRequest" => jam::cancel_outgoing_request(args).await,
        "catalog.jamKickMember" => jam::kick_session_member(args).await,
        "catalog.jamPendingRequests" => jam::pending_join_requests().await,
        "catalog.jamRespondToJoin" => jam::respond_to_join_request(args).await,
        "catalog.jamPeerLookup" => jam::peer_lookup(args).await,
        "catalog.jamGroupRecommendations" => jam::group_recommendations().await,
        "catalog.jamStartSession" => jam::start_session().await,
        "catalog.jamLeaveSession" => jam::leave_session().await,
        "catalog.jamSetQueueOnlyMode" => jam::set_queue_only_mode(args).await,
        "catalog.messagesProbe" => messaging::probe().await,
        "catalog.messagesOverview" => messaging::overview().await,
        "catalog.chatRecipientProfiles" => messaging::recipient_profiles(args).await,
        "catalog.messageHistory" => messaging::history(args).await,
        "catalog.messageShares" => messaging::shares(args).await,
        "catalog.sendTextMessage" => messaging::send_text(args).await,
        "catalog.sendMusicMessage" => messaging::send_share(args).await,
        "catalog.sendJamInvitation" => messaging::send_jam_invitation(args).await,
        "catalog.sendRichMediaMessage" => messaging::send_rich_media(args).await,
        "catalog.lyricStickerSurface" => stickers::surface(args).await,
        "catalog.searchLyricStickers" => stickers::search(args).await,
        "catalog.lyricStickerDetails" => stickers::details(args).await,
        "catalog.setMessageReaction" => messaging::set_reaction(args).await,
        "catalog.markChatSeen" => messaging::merge::all(args, messaging::mark_chat_seen).await,
        "catalog.respondChatRequest" => messaging::respond_request(args).await,
        "catalog.deleteChatMessage" => messaging::delete_contribution(args).await,
        "catalog.deleteChatForMe" => messaging::merge::all(args, messaging::delete_chat_for_me).await,
        "catalog.createGroupChat" => messaging::create_group(args).await,
        "catalog.leaveGroupChat" => messaging::merge::all(args, messaging::leave_group).await,
        "catalog.muteChat" => messaging::merge::all(args, messaging::mute_chat).await,
        "catalog.unmuteChat" => messaging::merge::all(args, messaging::unmute_chat).await,
        "catalog.chatMuteStatus" => messaging::merge::mute_status(args).await,
        "catalog.setChatReceipt" => messaging::merge::all(args, messaging::set_chat_receipt).await,
        "catalog.blockedUsers" => social::blocked_users(args).await,
        "catalog.setBlocked" => social::set_blocked(args).await,
        "catalog.home" => home::rpc(args).await,
        "catalog.wrappedHome" => wrapped::home(args).await,
        "catalog.wrappedStories" => wrapped::stories(args).await,
        "catalog.wrappedVideo" => wrapped::play_video(args).await,
        "catalog.lyrics" => lyrics::lyrics(args).await,
        "catalog.radio" => radio::rpc(args).await,
        "catalog.recentlyPlayed" => recent::rpc(args).await,
        "catalog.recentHistory" => recent::history_rpc(args).await,
        "catalog.playHistory" => recent::play_history(args).await,
        "catalog.refs" => recent::refs_rpc(args).await,
        "catalog.recents" => recent::recents_rpc(args).await,
        "catalog.showExtras" => showextras::extras(args).await,
        "catalog.showRecommendations" => showextras::recommendations(args).await,
        "catalog.verifiedShows" => showextras::verified_shows(args).await,
        "catalog.postComment" => showextras::post_comment(args).await,
        "catalog.transcript" => showextras::transcript(args).await,
        "catalog.playlistRecommendations" => playlistextras::recommendations(args).await,
        "catalog.audioAttributes" => playlistextras::audio_attributes(args).await,
        "playlist.createPrompted" => playlistextras::create_prompted(args).await,
        "library.tags" => playlistextras::library_tags(args).await,
        "catalog.video" => video::video(args).await,
        "catalog.videoThumbs" => video::thumbs(args).await,
        "catalog.canvas" => video::canvas(args).await,
        "catalog.watchFeed" => watchfeed::watch_feed(args).await,
        "playlist.refreshPrompted" => playlistextras::refresh_prompted(args).await,
        "playlist.editPrompt" => playlistextras::edit_prompt(args).await,
        "playlist.setMixed" => playlist::set_mixed_rpc(args).await,
        "playlist.mixInfo" => playlist::mix_info(args).await,
        "playlist.setTransition" => mixedit::set_transition(args).await,
        "playlist.previewTransition" => mixedit::preview_transition(args).await,
        "playlist.transitionDraft" => mixedit::transition_draft(args).await,
        "playlist.waveforms" => mixedit::waveforms(args).await,
        "playlist.harmonize" => mixedit::harmonize(args).await,
        "playlist.harmonizeSave" => mixedit::harmonize_save(args).await,
        "playlist.stats" => playlistextras::stats(args).await,
        "playlist.refinePrompted" => playlistextras::refine(args).await,
        "catalog.chapters" => showextras::chapters(args).await,
        "catalog.comments" => showextras::comments(args).await,
        "catalog.rateShow" => showextras::rate(args).await,
        "catalog.setShowNotify" => showextras::set_notify(args).await,
        "catalog.friendSuggestions" => showextras::friend_suggestions(args).await,
        "catalog.user" => user::rpc(args).await,
        "catalog.updateProfileName" => user::update_name(args).await,
        "catalog.updateProfilePhoto" => user::update_photo(args).await,
        "catalog.removeProfilePhoto" => user::remove_photo(args).await,
        "catalog.socialList" => social::list(args).await,
        "catalog.socialFollow" => social::follow(args).await,
        "catalog.profileVisibility" => profile_privacy::read().await,
        "catalog.setProfileVisibility" => profile_privacy::set(args).await,
        "catalog.accountSwitches" => social::account_switches(args).await,
        "catalog.setAccountSwitch" => social::set_account_switch(args).await,
        "catalog.notifications" => social::notifications(args).await,
        "catalog.setNotification" => social::set_notification(args).await,
        "catalog.listeningGlobal" => social::listening_global(args).await,
        "catalog.listeningSetGlobal" => social::set_listening_global(args).await,
        "catalog.listeningAudience" => social::listening_audience(args).await,
        "catalog.restrictListeningAudience" => social::restrict_audience(args).await,
        "catalog.whatsNew" => feeds::whats_new(args).await,
        "catalog.notifications" => feeds::notifications(args).await,
        "catalog.markNotificationRead" => feeds::mark_notification_read(args).await,
        "catalog.deleteNotification" => feeds::delete_notification(args).await,
        "catalog.deleteNotifications" => feeds::delete_notifications(args).await,
        "catalog.friendActivity" => feeds::friend_activity(args).await,
        "catalog.probeGroupMemberActivity" => feeds::probe_group_member_activity(args).await,
        "catalog.groupMemberActivity" => feeds::group_member_activity(args).await,
        "library.pins" => collection::pins_rpc(args).await,
        "library.pinSet" => collection::pin_set_rpc(args).await,
        "library.pinReorder" => collection::pin_reorder_rpc(args).await,
        "library.playlists" => playlist::library_playlists(args).await,
        "library.tracks" => collection::tracks(args).await,
        "library.albums" => collection::albums(args).await,
        "library.artists" => collection::artists(args).await,
        "library.shows" => collection::shows(args).await,
        "library.episodes" => collection::episodes(args).await,
        "library.contains" => collection::contains_rpc(args).await,
        "library.tasteExcluded" => collection::taste_excluded_rpc(args).await,
        "library.setTasteExcluded" => collection::set_taste_excluded_rpc(args).await,
        "library.invalidate" => collection::invalidate_rpc(args).await,
        "library.save" => collection::save_rpc(args, false).await,
        "library.remove" => collection::save_rpc(args, true).await,
        "playlist.create" => playlist::create(args).await,
        "playlist.createFolder" => playlist::create_folder(args).await,
        "playlist.editFolders" => playlist::edit_folders(args).await,
        "blend.invite" => user::blend_invite(args).await,
        "playlist.addItems" => playlist::add_items(args).await,
        "playlist.removeItems" => playlist::remove_items(args).await,
        "playlist.moveItems" => playlist::move_items(args).await,
        "playlist.updateDetails" => playlist::update_details(args).await,
        "playlist.setPublic" => playlist::set_public(args).await,
        "playlist.setCollaborative" => playlist::set_collaborative(args).await,
        "playlist.delete" | "playlist.unfollow" => playlist::unfollow(args).await,
        "playlist.follow" => playlist::follow(args).await,
        "playlist.inviteLink" => playlist::invite_link(args).await,
        _ => Err(AppError::invalid(format!("unknown method {method}"))),
    }
}

/// Serializes the tests (of any catalog module) that use the process-wide library caches.
#[cfg(test)]
pub(crate) static TEST_CACHES: tokio::sync::Mutex<()> = tokio::sync::Mutex::const_new(());

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_account_switches() {
        *ACCOUNT.lock() = None;
        assert!(!switch_account("alice"), "the first login has nothing to drop");
        assert!(!switch_account("alice"));
        assert!(switch_account("bob"), "another account: the caches are dropped");
        assert_eq!(ACCOUNT.lock().as_deref(), Some("bob"));
        *ACCOUNT.lock() = None;
    }
}
