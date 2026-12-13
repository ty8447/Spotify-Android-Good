//! Chats with exactly the same members shown as one. Spotify keeps a direct chat and a group of the
//! same two people (or two unnamed groups of the same friends) as separate hierarchies and lists
//! both; here they are one row and one history. New messages go to one of them, a message keeps the
//! hierarchy it came from, and what concerns the chat as a whole is applied to each.

use super::*;
use serde::Deserialize;
use std::collections::HashMap;
use std::future::Future;
use std::sync::Mutex;

/// The merged chats of the last overview (two hierarchies or more each); `None` before the first.
static MERGED: Mutex<Option<Vec<Vec<String>>>> = Mutex::new(None);

/// Page tokens of a merged history; Spotify's own are passed through untouched.
const TOKEN_PREFIX: &str = "merged:";
const MAX_TOKEN_BYTES: usize = 64 * 1024;

/// Merges the rows with the same members and remembers which hierarchies belong together.
pub(super) fn merge_overview(result: &mut MessageOverview, me: &str) {
    let (rows, groups) = merge_rows(std::mem::take(&mut result.conversations), me);
    result.conversations = rows;
    *MERGED.lock().unwrap_or_else(|e| e.into_inner()) = Some(groups);
}

/// What two chats must share to be one: the other members, and the title if someone gave one (a
/// second, differently named group of the same people is there on purpose). `None`: never merged,
/// for a request still to be answered or a group somebody left.
fn merge_key(row: &ConversationSummary, me: &str) -> Option<(Vec<String>, String)> {
    // GroupMember.status: 1 opted out, 3 left.
    if row.hierarchy_id.is_empty() || row.request_pending || row.member_statuses.iter().any(|(_, s)| matches!(s, 1 | 3)) {
        return None;
    }
    let mut others: Vec<String> = row.member_usernames.iter().filter(|u| !u.is_empty() && u.as_str() != me).cloned().collect();
    others.sort();
    others.dedup();
    (!others.is_empty()).then(|| (others, row.group_name.as_deref().unwrap_or("").trim().to_owned()))
}

fn merge_rows(rows: Vec<ConversationSummary>, me: &str) -> (Vec<ConversationSummary>, Vec<Vec<String>>) {
    let mut at: HashMap<(Vec<String>, String), usize> = HashMap::new();
    let mut chats: Vec<Vec<ConversationSummary>> = Vec::new();
    for row in rows {
        match merge_key(&row, me) {
            Some(key) => match at.get(&key) {
                Some(&i) => chats[i].push(row),
                None => {
                    at.insert(key, chats.len());
                    chats.push(vec![row]);
                }
            },
            None => chats.push(vec![row]),
        }
    }
    let groups = chats.iter().filter(|c| c.len() > 1)
        .map(|c| c.iter().map(|r| r.hierarchy_id.clone()).collect()).collect();
    (chats.into_iter().filter_map(|chat| merge_chat(chat, me)).collect(), groups)
}

/// One row for the same people: opened, and answered, where the last real message is (not a "joined
/// the chat" event) among the chats somebody else has accepted; it previews the newest of all.
fn merge_chat(mut chat: Vec<ConversationSummary>, me: &str) -> Option<ConversationSummary> {
    if chat.len() < 2 {
        return chat.pop();
    }
    let unseen_events = chat.iter().fold(0u32, |n, r| n.saturating_add(r.unseen_events));
    let unseen_contributions = chat.iter().fold(0u32, |n, r| n.saturating_add(r.unseen_contributions));
    let primary = (0..chat.len()).max_by_key(|&i| {
        let row = &chat[i];
        (row.member_statuses.iter().any(|(name, status)| name != me && *status == 0),
            row.latest_content_label.as_deref() != Some(CHAT_EVENT_LABEL), row.latest_occurred_at_ms)
    })?;
    let mut row = chat.swap_remove(primary);
    if let Some(newest) = chat.into_iter().max_by_key(|r| r.latest_occurred_at_ms)
        .filter(|r| r.latest_occurred_at_ms > row.latest_occurred_at_ms) {
        row.latest_node_kind = newest.latest_node_kind;
        row.latest_content_label = newest.latest_content_label;
        row.latest_preview_text = newest.latest_preview_text;
        row.latest_sender_username = newest.latest_sender_username;
        row.latest_occurred_at_ms = newest.latest_occurred_at_ms;
    }
    row.unseen_events = unseen_events;
    row.unseen_contributions = unseen_contributions;
    Some(row)
}

/// The hierarchies shown as the chat `id`, itself first. A chat restored before the list was ever
/// loaded asks for the list once.
async fn hierarchies(id: &str) -> Vec<String> {
    let known = MERGED.lock().unwrap_or_else(|e| e.into_inner()).is_some();
    if !known {
        if let (Ok(session), Ok(mut overview)) = (engine::session(), fetch_overview().await) {
            let me = engine::username().unwrap_or_else(|| session.username());
            merge_overview(&mut overview, &me);
        }
    }
    let mut ids = vec![id.to_owned()];
    if let Some(groups) = MERGED.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
        if let Some(group) = groups.iter().find(|g| g.iter().any(|h| h == id)) {
            ids.extend(group.iter().filter(|h| h.as_str() != id).cloned());
        }
    }
    ids
}

/// Runs a chat-wide call on each hierarchy of the chat `args.hierarchyId`, the chat itself first.
/// Stops at the first failure, which is the answer.
pub(in crate::catalog) async fn for_each<F, Fut>(args: Value, call: F) -> AppResult<Vec<Value>>
where
    F: Fn(Value) -> Fut,
    Fut: Future<Output = AppResult<Value>>,
{
    let ids = hierarchies(chat_hierarchy_id(&args)?).await;
    let mut answers = Vec::with_capacity(ids.len());
    for id in ids {
        let mut one = args.clone();
        one["hierarchyId"] = Value::String(id);
        answers.push(call(one).await?);
    }
    Ok(answers)
}

/// Like [`for_each`] for calls that answer alike for every hierarchy.
pub(in crate::catalog) async fn all<F, Fut>(args: Value, call: F) -> AppResult<Value>
where
    F: Fn(Value) -> Fut,
    Fut: Future<Output = AppResult<Value>>,
{
    // The first answer that says no, or the first one.
    let mut answers = for_each(args, call).await?;
    let no = answers.iter().position(|a| a["acknowledged"] == false || a["submitted"] == false).unwrap_or(0);
    Ok(answers.swap_remove(no))
}

/// Muted only if none of the chats can notify; a receipt is off only if it is off in each.
pub(in crate::catalog) async fn mute_status(args: Value) -> AppResult<Value> {
    Ok(merge_mute(for_each(args, chat_mute_status).await?))
}

fn merge_mute(answers: Vec<Value>) -> Value {
    let muted = answers.iter().all(|a| a["muted"] == true);
    let off = |a: &Value| a["disabledReceipts"].as_array().cloned().unwrap_or_default();
    let mut disabled = answers.first().map(off).unwrap_or_default();
    disabled.retain(|kind| answers.iter().all(|a| off(a).contains(kind)));
    serde_json::json!({ "muted": muted, "disabledReceipts": disabled })
}

/// Where a merged history continues: messages newer than `before` were already given, and each
/// hierarchy with more to give is read again from its token (empty: its first page).
#[derive(Serialize, Deserialize)]
struct Cursor {
    before: Option<i64>,
    tokens: Vec<(String, String)>,
}

/// One page of the history of the chat `id` (or of its shares, by `path`), of every hierarchy shown
/// as that chat.
pub(super) async fn page(session: &librespot_core::Session, path: &'static str, size: u64, id: &str, token: &str) -> AppResult<MessageHistory> {
    let cursor = if let Some(json) = token.strip_prefix(TOKEN_PREFIX) {
        if token.len() > MAX_TOKEN_BYTES {
            return Err(AppError::unavailable("Invalid history pagination token"));
        }
        serde_json::from_str(json).map_err(|_| AppError::unavailable("Invalid history pagination token"))?
    } else if token.len() > 2048 || token.chars().any(char::is_control) {
        return Err(AppError::unavailable("Invalid history pagination token"));
    } else if token.is_empty() {
        Cursor { before: None, tokens: hierarchies(id).await.into_iter().map(|h| (h, String::new())).collect() }
    } else {
        Cursor { before: None, tokens: vec![(id.to_owned(), token.to_owned())] }
    };
    let replies = futures_util::future::join_all(cursor.tokens.iter()
        .map(|(hierarchy, token)| fetch_page(session, path, size, hierarchy, token))).await;
    let mut pages = Vec::with_capacity(replies.len());
    for ((hierarchy, token), reply) in cursor.tokens.into_iter().zip(replies) {
        match reply {
            Ok(page) => pages.push((token, page)),
            // A merged-in chat Spotify refuses must not take the opened one down with it.
            Err(e) if hierarchy != id && e.status.is_some_and(|s| (400..500).contains(&s)) => {
                log::warn!("a merged chat's history was refused: HTTP {}", e.status.unwrap_or_default());
            }
            Err(e) => return Err(e.error),
        }
    }
    Ok(combine(id, cursor.before, pages))
}

/// Merges one page of each hierarchy (with the token that fetched it). A page reaches back to its
/// oldest message, and only what all of them cover is given: the rest would leave gaps that fill in
/// above the reader later, so those pages are read again for the next one.
fn combine(id: &str, before: Option<i64>, pages: Vec<(String, MessageHistory)>) -> MessageHistory {
    let covered = pages.iter().filter(|(_, p)| p.next_page_token.is_some())
        .filter_map(|(_, p)| p.messages.iter().filter_map(|m| m.occurred_at_ms).min()).max();
    let mut result = MessageHistory { hierarchy_id: id.to_owned(), ..Default::default() };
    let mut next = Vec::new();
    let single = pages.len() == 1 && before.is_none();
    for (token, mut page) in pages {
        let hierarchy = page.hierarchy_id.clone();
        let mut held = false;
        for mut message in std::mem::take(&mut page.messages) {
            if let Some(at) = message.occurred_at_ms {
                // Equal times are given again rather than lost; the reader drops known IDs.
                if before.is_some_and(|b| at > b) {
                    continue;
                }
                if covered.is_some_and(|c| at < c) {
                    held = true;
                    continue;
                }
            }
            // Entries without an ID of their own are numbered per page: keep the chats' apart.
            if hierarchy != id && message.id.starts_with("event-") {
                message.id = format!("{hierarchy}/{}", message.id);
            }
            message.hierarchy_id = hierarchy.clone();
            result.messages.push(message);
        }
        result.merged_hierarchy_ids.push(hierarchy.clone());
        if held {
            next.push((hierarchy.clone(), token));
        } else if let Some(token) = page.next_page_token.take() {
            next.push((hierarchy.clone(), token));
        }
        if hierarchy == id {
            result = MessageHistory {
                hierarchy_id: page.hierarchy_id, messages: result.messages,
                merged_hierarchy_ids: result.merged_hierarchy_ids, next_page_token: None, ..page
            };
        }
    }
    result.messages.sort_by_key(|m| m.occurred_at_ms.unwrap_or(i64::MIN));
    result.next_page_token = match next.len() {
        0 => None,
        // An ordinary chat keeps Spotify's own token.
        1 if single => next.pop().map(|(_, token)| token),
        _ => serde_json::to_string(&Cursor { before: covered.or(before), tokens: next }).ok()
            .map(|json| format!("{TOKEN_PREFIX}{json}")),
    };
    result
}

#[cfg(test)]
mod tests {
    use super::*;

    fn row(id: &str, members: &[&str], at: i64) -> ConversationSummary {
        ConversationSummary {
            hierarchy_id: id.into(), is_group: true, group_member_count: members.len(),
            member_usernames: members.iter().map(|m| m.to_string()).collect(),
            member_statuses: members.iter().map(|m| (m.to_string(), 0)).collect(),
            latest_content_label: Some("Text message".into()), latest_occurred_at_ms: Some(at),
            unseen_contributions: 1, ..Default::default()
        }
    }

    #[test]
    fn chats_of_the_same_people_are_one_row_answered_where_the_last_message_is() {
        let mut joined = row("group", &["ann", "me"], 30);
        joined.latest_content_label = Some(CHAT_EVENT_LABEL.into());
        let (rows, groups) = merge_rows(vec![joined, row("three", &["me", "ann", "bob"], 20), row("direct", &["me", "ann"], 10)], "me");
        assert_eq!(rows.iter().map(|r| r.hierarchy_id.as_str()).collect::<Vec<_>>(), ["direct", "three"]);
        assert_eq!((rows[0].unseen_contributions, rows[0].latest_occurred_at_ms), (2, Some(30)));
        assert_eq!(rows[0].latest_content_label.as_deref(), Some(CHAT_EVENT_LABEL), "it previews the newest");
        assert_eq!(groups, vec![vec!["group".to_owned(), "direct".to_owned()]]);
    }

    #[test]
    fn named_groups_requests_and_left_groups_stay_apart() {
        let mut named = row("named", &["me", "ann"], 5);
        named.group_name = Some("Road trip".into());
        let mut request = row("request", &["me", "ann"], 4);
        request.request_pending = true;
        let mut left = row("left", &["me", "ann"], 3);
        left.member_statuses[1].1 = 3;
        let (rows, groups) = merge_rows(vec![row("direct", &["me", "ann"], 6), named, request, left], "me");
        assert_eq!((rows.len(), groups.len()), (4, 0));
    }

    #[test]
    fn a_chat_someone_accepted_is_answered_before_one_still_pending() {
        let mut pending = row("pending", &["me", "ann"], 9);
        pending.member_statuses[1].1 = 2;
        let (rows, _) = merge_rows(vec![pending, row("accepted", &["me", "ann"], 1)], "me");
        assert_eq!(rows[0].hierarchy_id, "accepted");
    }

    /// One page of at most `size` messages older than the token, newest first as Spotify pages.
    fn fake_page(id: &str, times: &[i64], token: &str, size: usize) -> MessageHistory {
        let from = token.parse::<usize>().unwrap_or(0);
        let mut page = MessageHistory { hierarchy_id: id.into(), ..Default::default() };
        page.messages = times.iter().rev().skip(from).take(size)
            .map(|at| HistoryEntry { id: format!("{id}{at}"), occurred_at_ms: Some(*at), ..Default::default() }).collect();
        page.next_page_token = (from + size < times.len()).then(|| (from + size).to_string());
        page
    }

    #[test]
    fn paging_a_merged_history_gives_every_message_once_and_in_order() {
        let chats = [("a", (1..=9).map(|n| n * 10).collect::<Vec<i64>>()), ("b", vec![5, 6, 7, 8, 41])];
        let mut cursor = Cursor { before: None, tokens: chats.iter().map(|(id, _)| (id.to_string(), String::new())).collect() };
        let mut shown: Vec<i64> = Vec::new();
        for round in 0.. {
            assert!(round < 10, "paging ends");
            let pages = cursor.tokens.iter().map(|(id, token)| {
                let times = &chats.iter().find(|c| c.0 == id).unwrap().1;
                (token.clone(), fake_page(id, times, token, 3))
            }).collect();
            let page = combine("a", cursor.before, pages);
            let older: Vec<i64> = page.messages.iter().filter_map(|m| m.occurred_at_ms).filter(|t| !shown.contains(t)).collect();
            assert!(older.iter().all(|t| shown.first().is_none_or(|first| t < first)), "{older:?} goes above {shown:?}");
            assert!(page.messages.iter().all(|m| m.id.starts_with(&m.hierarchy_id)));
            shown.splice(0..0, older);
            match page.next_page_token {
                Some(token) => cursor = serde_json::from_str(token.strip_prefix(TOKEN_PREFIX).unwrap()).unwrap(),
                None => break,
            }
        }
        assert_eq!(shown, [5, 6, 7, 8, 10, 20, 30, 40, 41, 50, 60, 70, 80, 90]);
    }

    #[test]
    fn an_ordinary_chat_keeps_spotifys_token() {
        let page = combine("a", None, vec![(String::new(), fake_page("a", &[1, 2, 3], "", 2))]);
        assert_eq!((page.messages.len(), page.next_page_token.as_deref()), (2, Some("2")));
    }

    #[test]
    fn a_merged_chat_is_muted_only_when_all_of_it_is() {
        let answer = |muted, off: &[u64]| serde_json::json!({ "muted": muted, "disabledReceipts": off });
        assert_eq!(merge_mute(vec![answer(true, &[1, 2]), answer(false, &[2])]), answer(false, &[2]));
        assert_eq!(merge_mute(vec![answer(true, &[1])]), answer(true, &[1]));
    }
}
