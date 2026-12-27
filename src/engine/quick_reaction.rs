use super::*;
use std::time::{Duration, Instant};

const WAIT: Duration = Duration::from_secs(15);
const MAX_PENDING: usize = 8;

#[derive(Default)]
pub(super) struct QuickReactions {
    serial: u64,
    pending: HashMap<i64, Attempt>,
}

#[derive(PartialEq, Eq)]
enum Stage {
    Checking,
    Sending,
    Confirmed,
}

struct Attempt {
    serial: u64,
    owner: i64,
    chat: i64,
    topic: i64,
    generation: u64,
    emoji: String,
    stage: Stage,
    since: Instant,
}

fn matches_emoji(kind: &V, emoji: &str) -> bool {
    ty(kind) == "reactionTypeEmoji" && s(&kind["emoji"]).trim_end_matches('\u{fe0f}') == emoji
}

fn chosen(row: &V, emoji: &str) -> bool {
    array(&row["reactions"])
        .iter()
        .any(|entry| entry["is_chosen"] == true && matches_emoji(&entry["type"], emoji))
}

fn available(result: &V, emoji: &str) -> Option<V> {
    if ty(result) != "availableReactions"
        || !result["unavailability_reason"].is_null()
        || result["are_tags"] == true
    {
        return None;
    }
    ["top_reactions", "recent_reactions", "popular_reactions"]
        .iter()
        .flat_map(|key| array(&result[*key]))
        .find(|r| r["needs_premium"] == false && matches_emoji(&r["type"], emoji))
        .map(|r| json!({"@type":"reactionTypeEmoji","emoji":r["type"]["emoji"]}))
}

impl QuickReactions {
    pub(super) fn clear(&mut self) {
        self.pending.clear();
    }

    pub(super) fn observe(&mut self, id: i64, row: &V) {
        if self
            .pending
            .get(&id)
            .is_some_and(|p| p.stage == Stage::Confirmed && chosen(row, &p.emoji))
        {
            self.pending.remove(&id);
        }
    }

    // The full reaction picker may open while the gesture is being authorized.
    pub(super) fn handles(&mut self, id: i64, reaction: &V, remove: bool) -> bool {
        let Some(p) = self.pending.get(&id) else {
            return false;
        };
        if !matches_emoji(reaction, &p.emoji) {
            return false;
        }
        if !remove && p.stage != Stage::Checking {
            return true;
        }
        self.pending.remove(&id);
        false
    }
}

impl Engine {
    fn quick_row(&self, id: i64) -> Option<&V> {
        let row = self.history.rows.get(&id)?;
        (self.auth == "Ready"
            && self.me > 0
            && self.foreground
            && self.chat != 0
            && id > 0
            && n(&self.chats.get(&self.chat)?["secret"]) == 0
            && n(&row["id"]) == id
            && !s(&row["text"]).is_empty()
            && ["ad", "pending", "ephemeral", "timed"]
                .iter()
                .all(|k| row[*k] != true)
            && ["media", "card", "poll"].iter().all(|k| row[*k].is_null()))
        .then_some(row)
    }

    fn quick_scope(&self, id: i64, p: &Attempt) -> bool {
        p.generation == self.generation
            && p.chat == self.chat
            && p.topic == self.topic_id()
            && p.owner == self.me
            && self.quick_row(id).is_some()
    }

    pub(super) fn quick_reaction_command(&mut self, c: &V) {
        self.expire_quick_reactions();
        let id = n(&c["id"]);
        let emoji = s(&c["emoji"]).trim_end_matches('\u{fe0f}');
        if emoji.is_empty()
            || emoji.len() > 32
            || c["chat"] != self.chat
            || c["generation"] != self.generation
            || n(&c["topic"]) != self.topic_id()
            || self.quick_reactions.pending.len() >= MAX_PENDING
            || self.quick_reactions.pending.contains_key(&id)
            || !self.quick_row(id).is_some_and(|row| !chosen(row, emoji))
        {
            return;
        }
        let topic = self.topic_id();
        self.quick_reactions.serial += 1;
        let serial = self.quick_reactions.serial;
        self.quick_reactions.pending.insert(
            id,
            Attempt {
                serial,
                owner: self.me,
                chat: self.chat,
                topic,
                generation: self.generation,
                emoji: emoji.to_owned(),
                stage: Stage::Checking,
                since: Instant::now(),
            },
        );
        self.send(
            json!({"@type":"getMessageAvailableReactions","chat_id":self.chat,"message_id":id,
            "row_size":8,"@extra":["quickReactionChoices",serial,id]}),
        );
    }

    pub(super) fn expire_quick_reactions(&mut self) {
        if self.quick_reactions.pending.is_empty() {
            return;
        }
        let mut timeout = false;
        self.quick_reactions.pending.retain(|_, p| {
            if p.since.elapsed() < WAIT {
                return true;
            }
            timeout |= p.stage != Stage::Confirmed;
            false
        });
        if timeout && self.foreground && self.auth == "Ready" {
            self.error(tr!(
                "Telegram не подтвердил реакцию",
                "Telegram did not confirm the reaction"
            ));
        }
    }

    pub(super) fn quick_reaction_response(&mut self, result: &V) -> bool {
        let extra = &result["@extra"];
        let stage = match s(&extra[0]) {
            "quickReactionChoices" => Stage::Checking,
            "quickReactionResult" => Stage::Sending,
            _ => return false,
        };
        let id = n(&extra[2]);
        self.expire_quick_reactions();
        if !self
            .quick_reactions
            .pending
            .get(&id)
            .is_some_and(|p| extra[1] == p.serial && p.stage == stage)
        {
            return true;
        }
        let mut p = self.quick_reactions.pending.remove(&id).unwrap();
        if !self.quick_scope(id, &p) {
            return true;
        }
        let already = chosen(&self.history.rows[&id], &p.emoji);
        if stage == Stage::Checking {
            if already {
                return true;
            }
            let Some(reaction) = available(result, &p.emoji) else {
                self.error(tr!(
                    "Эта реакция здесь недоступна",
                    "This reaction is unavailable here"
                ));
                return true;
            };
            self.send(
                json!({"@type":"addMessageReaction","chat_id":self.chat,"message_id":id,
                "reaction_type":reaction,"is_big":false,"update_recent_reactions":true,
                "@extra":["quickReactionResult",p.serial,id]}),
            );
            p.stage = Stage::Sending;
        } else if ty(result) == "ok" {
            self.events
                .push(json!({"event":"notice","text":tr!("Реакция добавлена","Reaction added")}));
            if already {
                return true;
            }
            // The server accepted the request. Only an authoritative update changes the counters.
            p.stage = Stage::Confirmed;
        } else {
            self.error(tr!(
                "Не удалось добавить реакцию",
                "Could not add the reaction"
            ));
            return true;
        }
        p.since = Instant::now();
        self.quick_reactions.pending.insert(id, p);
        true
    }
}

#[test]
fn expired_lookups_never_add_a_reaction_or_retry_automatically() {
    let mut e = Engine {
        me: 8,
        chat: 77,
        foreground: true,
        auth: "Ready".into(),
        ..Default::default()
    };
    e.chats.insert(77, json!({"id":77}));
    e.history.rows.insert(42, json!({"id":42,"text":"Text"}));
    let tap = json!({"cmd":"quickReaction","chat":77,"id":42,"emoji":"👍","generation":0});
    e.command(&tap);
    let list = e.requests.pop().unwrap();
    e.quick_reactions.pending.get_mut(&42).unwrap().since -= WAIT;
    e.update(&json!({"@type":"availableReactions","@extra":list["@extra"],
        "top_reactions":[{"type":{"@type":"reactionTypeEmoji","emoji":"👍"},"needs_premium":false}]}));
    assert!(e.requests.is_empty());
    assert_eq!(e.events.len(), 1);
    assert_eq!(e.events[0]["event"], "error");
    e.command(&tap);
    let retry = e.requests.pop().unwrap();
    assert_eq!(ty(&retry), "getMessageAvailableReactions");
    assert_ne!(list["@extra"], retry["@extra"]);
}
