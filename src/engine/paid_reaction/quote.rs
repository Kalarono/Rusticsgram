use super::*;

pub(super) fn allowed(u: &V) -> bool {
    ty(u) == "availableReactions"
        && u["are_tags"] != true
        && u["unavailability_reason"].is_null()
        && ["top_reactions", "recent_reactions", "popular_reactions"]
            .iter()
            .flat_map(|key| array(&u[*key]))
            .any(|entry| {
                ty(entry) == "availableReaction"
                    && ty(&entry["type"]) == "reactionTypePaid"
                    && entry["needs_premium"] == false
            })
}

fn label(value: &str) -> String {
    clip(
        &value
            .chars()
            .take(161)
            .map(|c| match c {
                '\u{061c}'
                | '\u{200e}'
                | '\u{200f}'
                | '\u{2028}'..='\u{202e}'
                | '\u{2066}'..='\u{2069}' => ' ',
                _ if c.is_control() => ' ',
                _ => c,
            })
            .collect::<String>(),
        160,
    )
    .trim()
    .to_owned()
}

fn sender_id(v: &V) -> Option<i64> {
    match ty(v) {
        "messageSenderUser" => v["user_id"].as_i64().filter(|x| *x > 0),
        "messageSenderChat" => v["chat_id"].as_i64().filter(|x| *x < 0),
        _ => None,
    }
}

#[derive(Default, PartialEq, Eq)]
pub(super) struct Receipt {
    pub count: i64,
    pub sender: i64,
}

impl Receipt {
    pub(super) fn read(reactions: &V, owner: i64) -> Option<Self> {
        if reactions["are_tags"] == true {
            return None;
        }
        let mut mine = array(&reactions["paid_reactors"])
            .iter()
            .filter(|v| v["is_me"] == true);
        let Some(v) = mine.next() else {
            return Some(Self::default());
        };
        let count = v["star_count"].as_i64()?;
        let id = sender_id(&v["sender_id"])?;
        if mine.next().is_some() || count <= 0 || (id > 0 && id != owner) {
            return None;
        }
        let sender = if v["is_anonymous"].as_bool()? { 0 } else { id };
        Some(Self { count, sender })
    }
}

#[derive(Default, PartialEq, Eq)]
pub(super) struct Quote {
    pub post: String,
    pub edit: i64,
    pub previous: Receipt,
    pub max: i64,
    pub stars: i64,
    pub nanos: i64,
    pub senders: Vec<(i64, String)>,
}

impl Quote {
    pub(super) fn message(&mut self, flow: &Flow, e: &Engine, u: &V) -> Option<()> {
        let row = e.history.rows.get(&flow.id)?;
        if ty(u) != "message"
            || u["id"] != flow.id
            || u["chat_id"] != flow.chat
            || u["is_channel_post"] != true
            || u["date"] != row["date"]
            || n(&u["date"]) <= 0
            || (n(&u["edit_date"]) > 0) != (row["edited"] == true)
            || !u["sending_state"].is_null()
            || !u["scheduling_state"].is_null()
            || !u["self_destruct_type"].is_null()
            || !u["ephemeral_content"].is_null()
            || !matches!(
                ty(&u["content"]),
                "messageText"
                    | "messagePhoto"
                    | "messageVideo"
                    | "messageAnimation"
                    | "messageVoiceNote"
                    | "messageVideoNote"
                    | "messageDocument"
                    | "messageAudio"
                    | "messagePoll"
                    | "messageAnimatedEmoji"
                    | "messageSticker"
                    | "messageDice"
                    | "messageLocation"
                    | "messageVenue"
                    | "messageContact"
                    | "messageChecklist"
                    | "messageStory"
                    | "messageGame"
            )
        {
            return None;
        }
        let mut shown = json!({});
        content(&mut shown, &u["content"]);
        if shown["spoiler"] == true || shown["ephemeral"] == true || shown["text"] != row["text"] {
            return None;
        }
        self.post = if e.chats[&flow.chat]["protected"] != true && u["can_be_saved"] == true {
            label(s(&shown["text"]))
        } else {
            String::new()
        };
        self.edit = n(&u["edit_date"]);
        let reactions = &u["interaction_info"]["reactions"];
        self.previous = Receipt::read(reactions, flow.owner)?;
        // TDLib takes int53 on the wire, but increments both the per-reactor
        // and post counters in signed 32-bit storage, including pending Stars.
        let mut totals = array(&reactions["reactions"])
            .iter()
            .filter(|v| ty(&v["type"]) == "reactionTypePaid");
        let total = if let Some(paid) = totals.next() {
            if totals.next().is_some() {
                return None;
            }
            paid["total_count"]
                .as_i64()
                .filter(|v| (0..=i64::from(i32::MAX)).contains(v))?
        } else {
            0
        };
        self.max = i64::from(i32::MAX) - total.max(self.previous.count);
        Some(())
    }

    pub(super) fn senders(&mut self, e: &Engine, u: &V) -> Option<Vec<i64>> {
        let ids = u["senders"].as_array()?;
        if ty(u) != "messageSenders" || !ids.iter().any(|v| sender_id(v) == Some(e.me)) {
            return None;
        }
        self.senders = vec![
            (0, tr!("Анонимно", "Anonymous").to_owned()),
            (
                e.me,
                e.users.get(&e.me).map(|v| label(v)).unwrap_or_default(),
            ),
        ];
        let mut missing = Vec::new();
        for id in ids
            .iter()
            .filter_map(sender_id)
            .filter(|x| *x < 0)
            .take(100)
        {
            if self.senders.iter().any(|entry| entry.0 == id) {
                continue;
            }
            // The chat list can evict a valid sender even while TDLib still
            // has the channel. Never manufacture an identity from its id.
            if let Some(c) = e.chats.get(&id) {
                if c["channel"] != true || c["direct"] == true {
                    continue;
                }
                let name = label(s(&c["title"]));
                if !name.is_empty() {
                    self.senders.push((id, name));
                    continue;
                }
            }
            if !missing.contains(&id) {
                missing.push(id);
            }
        }
        Some(missing)
    }

    pub(super) fn sender_chat(&mut self, id: i64, u: &V) {
        if ty(u) == "chat"
            && u["id"] == id
            && ty(&u["type"]) == "chatTypeSupergroup"
            && u["type"]["is_channel"] == true
            && n(&u["type"]["supergroup_id"]) > 0
        {
            let name = label(s(&u["title"]));
            if !name.is_empty() {
                self.senders.push((id, name));
            }
        }
    }

    pub(super) fn put(&self, event: &mut V, title: &str) {
        event["title"] = json!(label(title));
        event["post"] = json!(self.post);
        event["max"] = json!(self.max);
        event["stars"] = json!(self.stars);
        event["nanos"] = json!(self.nanos);
        event["senders"] = V::Array(
            self.senders
                .iter()
                .map(|(id, name)| json!({"id":id,"name":name}))
                .collect(),
        );
    }
}

pub(super) fn wallet(amount: &V) -> Option<(i64, i64)> {
    let stars = amount["star_count"].as_i64()?;
    let nanos = amount["nanostar_count"].as_i64()?;
    (ty(amount) == "starAmount"
        && (0..=9_007_199_254_740_991).contains(&stars)
        && (0..1_000_000_000).contains(&nanos))
    .then_some((stars, nanos))
}
