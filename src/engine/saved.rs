use super::*;
use std::collections::{HashMap, HashSet};

const PAGE: usize = 40;
const LIMIT: usize = 200;

#[derive(Default)]
pub(super) struct Saved {
    serial: u64,
    token: i64,
    owner: i64,
    chat_id: i64,
    chat: V,
    query: String,
    rows: Vec<V>,
    cursor: i64,
    loading: bool,
    more: bool,
    error: bool,
    sources: HashMap<String, String>,
    pending_sources: HashSet<String>,
    deleted: HashSet<i64>,
}

impl Engine {
    pub(super) fn clear_saved(&mut self) {
        let serial = self.saved.serial.wrapping_add(1);
        self.saved = Saved {
            serial,
            ..Default::default()
        };
    }

    fn saved_active(&self) -> bool {
        self.foreground && self.auth == "Ready" && self.me > 0 && self.saved.owner == self.me
    }

    fn saved_emit(&mut self) {
        if self.saved_active() {
            self.events.push(
                json!({"event":"saved","token":self.saved.token,"query":self.saved.query,
                "items":self.saved.rows,"loading":self.saved.loading,"more":self.saved.more,
                "error":self.saved.error,"chatReady":self.saved.chat_id!=0,
                "limitReached":self.saved.rows.len()>=LIMIT}),
            );
        }
    }

    fn saved_start(&mut self) {
        if self.saved.chat_id == 0 {
            self.saved.loading = true;
            self.send(
                json!({"@type":"createPrivateChat","user_id":self.me,"force":false,
                "@extra":["savedChat",self.generation,self.me,self.saved.serial]}),
            );
            self.saved_emit();
        } else {
            self.saved_page();
        }
    }

    fn saved_page(&mut self) {
        if !self.saved_active()
            || self.saved.loading
            || !self.saved.more
            || self.saved.rows.len() >= LIMIT
        {
            return;
        }
        self.saved.loading = true;
        self.saved.error = false;
        let extra = json!([
            "savedPage",
            self.generation,
            self.me,
            self.saved.serial,
            self.saved.cursor
        ]);
        self.send(if self.saved.query.is_empty() {
            json!({"@type":"getChatHistory","chat_id":self.saved.chat_id,
            "from_message_id":self.saved.cursor,"offset":0,"limit":PAGE,"only_local":false,
            "@extra":extra})
        } else {
            json!({"@type":"searchChatMessages","chat_id":self.saved.chat_id,
            "topic_id":null,"query":self.saved.query,"sender_id":null,
            "from_message_id":self.saved.cursor,"offset":0,"limit":PAGE,"filter":null,
            "@extra":extra})
        });
        self.saved_emit();
    }

    fn saved_source(message: &V) -> (String, String, Option<(bool, i64)>) {
        let forward = &message["forward_info"];
        let source = &forward["source"];
        let origin = &forward["origin"];
        let chat = n(&source["chat_id"]);
        if chat != 0 && chat != n(&message["chat_id"]) {
            return (
                format!("c:{chat}"),
                tr!("Чат", "Chat").into(),
                Some((true, chat)),
            );
        }
        let (is_chat, id) = match ty(origin) {
            "messageOriginUser" => (false, n(&origin["sender_user_id"])),
            "messageOriginChat" => (true, n(&origin["sender_chat_id"])),
            "messageOriginChannel" => (true, n(&origin["chat_id"])),
            _ => (false, 0),
        };
        if id != 0 {
            return (
                format!("{}:{id}", if is_chat { "c" } else { "u" }),
                if is_chat {
                    tr!("Чат", "Chat")
                } else {
                    tr!("Пользователь", "User")
                }
                .into(),
                Some((is_chat, id)),
            );
        }
        let name = clip(s(&origin["sender_name"]), 80);
        if !name.is_empty() {
            return (format!("h:{name}"), name, None);
        }
        (
            "self".into(),
            tr!("Личные заметки", "My notes").into(),
            None,
        )
    }

    fn saved_kind(message: &V) -> &'static str {
        match ty(&message["content"]) {
            "messageText" => "text",
            "messagePhoto" => "photo",
            "messageVideo" => "video",
            "messageAudio" => "audio",
            "messageDocument" => "file",
            "messageVoiceNote" => "voice",
            "messageVideoNote" => "videoNote",
            "messageSticker" => "sticker",
            "messageAnimation" => "animation",
            "messagePoll" => "poll",
            _ => "other",
        }
    }

    fn saved_receive_page(&mut self, u: &V) {
        self.saved.loading = false;
        let history = self.saved.query.is_empty();
        if ty(u)
            != if history {
                "messages"
            } else {
                "foundChatMessages"
            }
        {
            self.saved.error = true;
            self.saved_emit();
            return;
        }
        let mut lookups = Vec::new();
        for message in array(&u["messages"]) {
            let id = n(&message["id"]);
            if n(&message["chat_id"]) != self.saved.chat_id
                || id <= 0
                || self.saved.deleted.contains(&id)
                || self.saved.rows.iter().any(|r| n(&r["message"]) == id)
            {
                continue;
            }
            if self.saved.rows.len() >= LIMIT {
                break;
            }
            let (key, fallback, lookup) = Self::saved_source(message);
            let title = self.saved.sources.get(&key).cloned().unwrap_or(fallback);
            self.saved
                .rows
                .push(json!({"message":id,"source":key,"title":title,
                "kind":Self::saved_kind(message),"text":preview(message)}));
            if let Some((is_chat, source_id)) = lookup {
                if !self.saved.sources.contains_key(&key)
                    && self.saved.pending_sources.insert(key.clone())
                {
                    lookups.push((key, is_chat, source_id));
                }
            }
        }
        let next = if history {
            array(&u["messages"])
                .iter()
                .rev()
                .find(|m| n(&m["chat_id"]) == self.saved.chat_id && n(&m["id"]) > 0)
                .map_or(0, |m| n(&m["id"]))
        } else {
            n(&u["next_from_message_id"])
        };
        self.saved.deleted.clear();
        self.saved.more = next > 0 && next != self.saved.cursor && self.saved.rows.len() < LIMIT;
        self.saved.cursor = next;
        for (key, is_chat, id) in lookups {
            let extra = json!([
                "savedSource",
                self.generation,
                self.me,
                self.saved.serial,
                key
            ]);
            self.send(if is_chat {
                json!({"@type":"getChat","chat_id":id,"@extra":extra})
            } else {
                json!({"@type":"getUser","user_id":id,"@extra":extra})
            });
        }
        self.saved_emit();
    }

    pub(super) fn saved_command(&mut self, c: &V) {
        let action = s(&c["action"]);
        if action == "close" {
            if n(&c["token"]) == self.saved.token {
                self.clear_saved();
            }
            return;
        }
        if !self.foreground || self.auth != "Ready" {
            return;
        }
        if self.me <= 0 {
            if action == "show" {
                self.clear_saved();
                self.saved.token = n(&c["token"]);
            } else if n(&c["token"]) != self.saved.token {
                return;
            }
            if action == "search" {
                self.saved.query = clip(s(&c["value"]).trim(), 128);
            }
            if matches!(action, "show" | "search" | "more") {
                self.events.push(json!({"event":"saved","token":self.saved.token,
                    "query":self.saved.query,"items":[],"error":true,"more":true,"chatReady":false}));
            }
            return;
        }
        if action == "more" && self.saved.owner == 0 && n(&c["token"]) == self.saved.token {
            let query = self.saved.query.clone();
            self.saved_command(
                &json!({"cmd":"saved","action":"search","value":query,"token":self.saved.token}),
            );
            return;
        }
        if action == "show" || action == "search" {
            if action == "search" && n(&c["token"]) != self.saved.token {
                return;
            }
            if self.saved.owner != self.me {
                self.clear_saved();
                self.saved.owner = self.me;
            }
            self.saved.token = n(&c["token"]);
            self.saved.serial = self.saved.serial.wrapping_add(1);
            self.saved.query = if action == "search" {
                clip(s(&c["value"]).trim(), 128)
            } else {
                String::new()
            };
            self.saved.rows.clear();
            self.saved.pending_sources.clear();
            self.saved.deleted.clear();
            self.saved.cursor = 0;
            self.saved.loading = false;
            self.saved.more = true;
            self.saved.error = false;
            self.saved_start();
        } else if self.saved_active() && n(&c["token"]) == self.saved.token && action == "more" {
            if self.saved.chat_id == 0 && !self.saved.loading {
                self.saved_start();
            } else {
                self.saved_page();
            }
        } else if self.saved_active()
            && n(&c["token"]) == self.saved.token
            && (action == "open" || action == "chat")
        {
            let id = n(&c["message"]);
            if self.saved.chat_id == 0
                || (action == "open" && !self.saved.rows.iter().any(|r| n(&r["message"]) == id))
            {
                return;
            }
            let chat = self.saved.chat.clone();
            let chat_id = self.saved.chat_id;
            self.clear_saved();
            self.remember_chat(&chat);
            self.open(chat_id);
            if action == "open" {
                self.jump_to_message(id);
            }
        }
    }

    pub(super) fn saved_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        let tag = s(&extra[0]);
        if !matches!(tag, "savedChat" | "savedPage" | "savedSource") {
            return false;
        }
        if !self.saved_active()
            || extra[1].as_u64() != Some(self.generation)
            || n(&extra[2]) != self.me
            || extra[3].as_u64() != Some(self.saved.serial)
        {
            return true;
        }
        match tag {
            "savedChat" => {
                if !self.saved.loading {
                    return true;
                }
                self.saved.loading = false;
                let id = n(&u["id"]);
                if ty(u) != "chat"
                    || id == 0
                    || ty(&u["type"]) != "chatTypePrivate"
                    || n(&u["type"]["user_id"]) != self.me
                {
                    self.saved.error = true;
                    self.saved_emit();
                    return true;
                }
                self.saved.chat_id = id;
                self.saved.chat = u.clone();
                self.saved_page();
            }
            "savedPage" => {
                if self.saved.loading && n(&extra[4]) == self.saved.cursor {
                    self.saved_receive_page(u);
                }
            }
            "savedSource" => {
                let key = s(&extra[4]);
                if !self.saved.pending_sources.remove(key) {
                    return true;
                }
                let valid = if let Some(id) =
                    key.strip_prefix("c:").and_then(|v| v.parse::<i64>().ok())
                {
                    ty(u) == "chat" && n(&u["id"]) == id
                } else if let Some(id) = key.strip_prefix("u:").and_then(|v| v.parse::<i64>().ok())
                {
                    ty(u) == "user" && n(&u["id"]) == id
                } else {
                    false
                };
                if valid {
                    let name = if ty(u) == "chat" {
                        s(&u["title"]).to_owned()
                    } else {
                        format!("{} {}", s(&u["first_name"]), s(&u["last_name"]))
                            .trim()
                            .to_owned()
                    };
                    if !name.is_empty() {
                        let name = clip(&name, 80);
                        if self.saved.sources.len() >= LIMIT {
                            self.saved.sources.clear();
                        }
                        self.saved.sources.insert(key.to_owned(), name.clone());
                        for row in &mut self.saved.rows {
                            if s(&row["source"]) == key {
                                row["title"] = json!(name);
                            }
                        }
                    }
                }
                if self.saved.pending_sources.is_empty() {
                    self.saved_emit();
                }
            }
            _ => {}
        }
        true
    }

    pub(super) fn saved_update(&mut self, u: &V) {
        if ty(u) == "updateAuthorizationState" {
            self.clear_saved();
        } else if ty(u) == "updateDeleteMessages"
            && self.saved_active()
            && self.saved.chat_id != 0
            && n(&u["chat_id"]) == self.saved.chat_id
            && u["from_cache"] != true
        {
            let ids = array(&u["message_ids"]);
            if self.saved.loading {
                for id in ids {
                    if self.saved.deleted.len() >= LIMIT {
                        let query = self.saved.query.clone();
                        let token = self.saved.token;
                        self.saved_command(
                            &json!({"cmd":"saved","action":"search","value":query,"token":token}),
                        );
                        return;
                    }
                    self.saved.deleted.insert(n(id));
                }
            }
            let before = self.saved.rows.len();
            self.saved
                .rows
                .retain(|r| !ids.iter().any(|id| n(id) == n(&r["message"])));
            if self.saved.rows.len() != before {
                self.saved_emit();
            }
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn opens_only_the_current_owners_saved_chat() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            ..Default::default()
        };
        e.saved_command(&json!({"cmd":"saved","action":"show"}));
        let r = e
            .requests
            .last()
            .expect("resolve current user's private chat");
        assert_eq!(r["@type"], "createPrivateChat");
        assert_eq!(r["user_id"], 8);
    }
    #[test]
    fn missing_owner_reports_an_error_without_querying_tdlib() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            ..Default::default()
        };
        e.saved_command(&json!({"cmd":"saved","action":"show","token":3}));
        assert!(e.requests.is_empty());
        assert_eq!(e.events.last().unwrap()["error"], true);
        assert_eq!(e.events.last().unwrap()["token"], 3);
    }
    #[test]
    fn foreign_chat_is_rejected_and_verified_chat_is_searched() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            ..Default::default()
        };
        e.saved_command(&json!({"cmd":"saved","action":"show"}));
        let first = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"chat","id":9,"type":{"@type":"chatTypePrivate","user_id":7},"@extra":first["@extra"]}));
        assert_eq!(e.requests.len(), 1);
        e.saved_command(&json!({"cmd":"saved","action":"search","value":"photo"}));
        let current = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"chat","id":9,"type":{"@type":"chatTypePrivate","user_id":8},"@extra":current["@extra"]}));
        let search = e.requests.last().unwrap();
        assert_eq!(search["@type"], "searchChatMessages");
        assert_eq!(search["chat_id"], 9);
        assert_eq!(search["query"], "photo");
        assert!(search["filter"].is_null());
    }
    #[test]
    fn empty_query_browses_the_saved_history_without_repeating_the_page_boundary() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            ..Default::default()
        };
        e.saved_command(&json!({"cmd":"saved","action":"show","token":1}));
        let chat = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"chat","id":8,"type":{"@type":"chatTypePrivate","user_id":8},"@extra":chat["@extra"]}));
        let first = e.requests.last().unwrap().clone();
        assert_eq!(first["@type"], "getChatHistory");
        assert_eq!(first["from_message_id"], 0);
        let page = |ids: &[i64], req: &V| {
            json!({"@type":"messages",
            "messages":ids.iter().map(|id| json!({"@type":"message","chat_id":8,"id":id,
                "content":{"@type":"messageText","text":{"text":"note"}}})).collect::<Vec<_>>(),
            "@extra":req["@extra"]})
        };
        e.saved_response(&page(&[10, 8], &first));
        e.saved_command(&json!({"cmd":"saved","action":"more","token":1}));
        let next = e.requests.last().unwrap().clone();
        assert_eq!(next["from_message_id"], 8);
        e.saved_response(&page(&[8, 7], &next));
        let event = e.events.last().unwrap();
        assert_eq!(array(&event["items"]).len(), 3);
        assert_eq!(event["items"][2]["message"], 7);
        e.saved_command(&json!({"cmd":"saved","action":"more","token":1}));
        let last = e.requests.last().unwrap().clone();
        e.saved_response(&page(&[], &last));
        assert_eq!(e.events.last().unwrap()["more"], false);
    }
    #[test]
    fn results_never_include_messages_from_another_chat() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            ..Default::default()
        };
        e.saved_command(&json!({"cmd":"saved","action":"show"}));
        let chat = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"chat","id":9,"type":{"@type":"chatTypePrivate","user_id":8},"@extra":chat["@extra"]}));
        let search = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"messages",
            "messages":[{"@type":"message","chat_id":9,"id":2,"content":{"@type":"messageText","text":{"text":"mine"}}},
                        {"@type":"message","chat_id":10,"id":3,"content":{"@type":"messageText","text":{"text":"foreign"}}}],
            "@extra":search["@extra"]}));
        let event = e.events.last().unwrap();
        assert_eq!(array(&event["items"]).len(), 1);
        assert_eq!(event["items"][0]["message"], 2);
    }
    #[test]
    fn only_a_current_result_can_be_opened() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            ..Default::default()
        };
        e.saved_command(&json!({"cmd":"saved","action":"show"}));
        let chat = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"chat","id":9,"type":{"@type":"chatTypePrivate","user_id":8},"@extra":chat["@extra"]}));
        let search = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"messages",
            "messages":[{"@type":"message","chat_id":9,"id":2,"content":{"@type":"messageText","text":{"text":"mine"}}}],
            "@extra":search["@extra"]}));
        e.saved_command(&json!({"cmd":"saved","action":"open","message":3}));
        assert_eq!(e.chat, 0);
        e.saved_command(&json!({"cmd":"saved","action":"open","message":2}));
        assert_eq!(e.chat, 9);
    }
    #[test]
    fn deleted_saved_messages_disappear_from_the_open_list() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            ..Default::default()
        };
        e.saved_command(&json!({"cmd":"saved","action":"show"}));
        let chat = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"chat","id":9,"type":{"@type":"chatTypePrivate","user_id":8},"@extra":chat["@extra"]}));
        let search = e.requests.last().unwrap().clone();
        e.saved_response(&json!({"@type":"messages",
            "messages":[{"@type":"message","chat_id":9,"id":2,"content":{"@type":"messageText","text":{"text":"mine"}}}],
            "@extra":search["@extra"]}));
        e.saved_update(&json!({"@type":"updateDeleteMessages","chat_id":9,"message_ids":[2],"is_permanent":true}));
        assert_eq!(array(&e.events.last().unwrap()["items"]).len(), 0);
    }
}
