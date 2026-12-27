use super::*;

const PAGE: usize = 40;
const MAX_RESULTS: usize = 200;

#[derive(Default)]
pub(super) struct GlobalSearch {
    serial: u64,
    query: String,
    rows: Vec<V>,
    offset: String,
    loading: bool,
    error: bool,
    more: bool,
    pub(super) pending: Option<(i64, i64, i64)>,
    nav_serial: u64,
    lookups: std::collections::HashSet<i64>,
}

impl Engine {
    pub(super) fn global_reset(&mut self) {
        self.global_search.serial = self.global_search.serial.wrapping_add(1);
        self.global_search.nav_serial = self.global_search.nav_serial.wrapping_add(1);
        self.global_search.pending = None;
        self.global_search.query.clear();
        self.global_search.rows.clear();
        self.global_search.offset.clear();
        self.global_search.loading = false;
        self.global_search.error = false;
        self.global_search.more = false;
        self.global_search.lookups.clear();
    }
    fn global_emit(&mut self, error: bool) {
        self.global_search.error = error;
        self.events.push(
            json!({"event":"globalSearch","query":self.global_search.query,
            "items":self.global_search.rows,"loading":self.global_search.loading,
            "more":self.global_search.more,"error":error,
            "limitReached":self.global_search.rows.len()>=MAX_RESULTS}),
        );
    }

    fn global_page(&mut self) {
        let state = &mut self.global_search;
        if state.loading || !state.more || state.query.is_empty() || state.rows.len() >= MAX_RESULTS
        {
            return;
        }
        state.loading = true;
        let request = json!({"@type":"searchMessages","chat_list":null,"query":state.query,
            "offset":state.offset,"limit":PAGE,"filter":null,"chat_type_filter":null,
            "min_date":0,"max_date":0,"@extra":["globalSearchPage",state.serial,state.offset]});
        self.send(request);
        self.global_emit(false);
    }

    pub(super) fn global_command(&mut self, c: &V) {
        if !self.foreground || self.auth != "Ready" {
            return;
        }
        match s(&c["cmd"]) {
            "globalSearch" => {
                self.global_reset();
                self.global_search.query = clip(s(&c["value"]).trim(), 128);
                self.global_search.more = !self.global_search.query.is_empty();
                if self.global_search.more {
                    self.global_page();
                } else {
                    self.global_emit(false);
                }
            }
            "globalMore" => self.global_page(),
            "globalClose" => {
                self.global_reset();
            }
            "globalOpen" if self.chat == 0 => {
                let chat = n(&c["chat"]);
                let message = n(&c["message"]);
                let row = self
                    .global_search
                    .rows
                    .iter()
                    .find(|row| n(&row["chat"]) == chat && n(&row["message"]) == message);
                if let Some(row) = row {
                    let topic = n(&row["topic"]);
                    self.global_reset();
                    self.global_search.pending = Some((chat, message, topic));
                    self.send(json!({"@type":"getChat","chat_id":chat,"@extra":["globalOpenChat",self.generation,chat,message,topic,self.global_search.nav_serial]}));
                }
            }
            _ => {}
        }
    }

    pub(super) fn global_response(&mut self, value: &V) {
        let extra = &value["@extra"];
        match s(&extra[0]) {
            "globalSearchPage" => {
                if extra[1].as_u64() != Some(self.global_search.serial)
                    || !self.global_search.loading
                    || s(&extra[2]) != self.global_search.offset
                {
                    return;
                }
                self.global_search.loading = false;
                if ty(value) != "foundMessages" {
                    self.global_emit(true);
                    return;
                }
                let mut lookups = Vec::new();
                for message in array(&value["messages"]) {
                    let chat = n(&message["chat_id"]);
                    let id = n(&message["id"]);
                    if chat == 0
                        || id <= 0
                        || self
                            .global_search
                            .rows
                            .iter()
                            .any(|r| n(&r["chat"]) == chat && n(&r["message"]) == id)
                    {
                        continue;
                    }
                    if self.global_search.rows.len() >= MAX_RESULTS {
                        break;
                    }
                    let topic = if ty(&message["topic_id"]) == "messageTopicForum" {
                        n(&message["topic_id"]["forum_topic_id"])
                    } else {
                        0
                    };
                    let title = self
                        .chats
                        .get(&chat)
                        .map(|v| s(&v["title"]))
                        .filter(|v| !v.is_empty())
                        .unwrap_or(tr!("Чат", "Chat"));
                    let text = if message["content"]["has_spoiler"] == true
                        || message["content"]["is_secret"] == true
                    {
                        tr!("Скрытое сообщение", "Hidden message").into()
                    } else {
                        preview(message)
                    };
                    self.global_search.rows.push(
                        json!({"chat":chat,"message":id,"topic":topic,"title":title,"text":text}),
                    );
                    if !self.chats.contains_key(&chat) && self.global_search.lookups.insert(chat) {
                        lookups.push(chat);
                    }
                }
                let next = s(&value["next_offset"]);
                self.global_search.more = !next.is_empty()
                    && next.len() <= 4096
                    && next != self.global_search.offset
                    && self.global_search.rows.len() < MAX_RESULTS;
                self.global_search.offset = clip(next, 4096);
                for chat in lookups {
                    self.send(json!({"@type":"getChat","chat_id":chat,"@extra":["globalSearchChat",self.global_search.serial,chat]}));
                }
                self.global_emit(false);
            }
            "globalSearchChat" => {
                if extra[1].as_u64() != Some(self.global_search.serial) {
                    return;
                }
                let id = n(&extra[2]);
                if !self.global_search.lookups.remove(&id) {
                    return;
                }
                if ty(value) == "chat" && n(&value["id"]) == id {
                    let title = clip(s(&value["title"]), 128);
                    for row in &mut self.global_search.rows {
                        if n(&row["chat"]) == id && !title.is_empty() {
                            row["title"] = json!(title);
                        }
                    }
                }
                // Refresh titles once per batch without inserting search hits into the inbox.
                if self.global_search.lookups.is_empty() {
                    self.global_emit(self.global_search.error);
                }
            }
            "globalOpenChat" => {
                let target = (n(&extra[2]), n(&extra[3]), n(&extra[4]));
                if !self.foreground
                    || self.global_search.pending != Some(target)
                    || self.chat != 0
                    || extra[1].as_u64() != Some(self.generation)
                    || extra[5].as_u64() != Some(self.global_search.nav_serial)
                {
                    return;
                }
                if ty(value) != "chat" || n(&value["id"]) != target.0 {
                    self.global_search.pending = None;
                    self.error(tr!("Не удалось открыть чат", "Couldn't open the chat"));
                    return;
                }
                self.remember_chat(value);
                self.open(target.0);
                self.global_search.pending = Some(target);
                if !self.checking_forum {
                    self.global_forum_checked();
                }
            }
            "globalOpenTopic" => {
                let target = (n(&extra[2]), n(&extra[3]), n(&extra[4]));
                if !self.foreground
                    || self.global_search.pending != Some(target)
                    || self.chat != target.0
                    || extra[1].as_u64() != Some(self.generation)
                    || extra[5].as_u64() != Some(self.global_search.nav_serial)
                {
                    return;
                }
                self.global_search.pending = None;
                if ty(value) != "forumTopic"
                    || n(&value["info"]["forum_topic_id"]) != target.2
                    || !self.global_topic(value)
                {
                    self.error(tr!("Не удалось открыть тему", "Couldn't open topic"));
                    return;
                }
                self.jump_to_message(target.1);
            }
            _ => {}
        }
    }

    pub(super) fn global_forum_checked(&mut self) {
        let Some((chat, message, topic)) = self.global_search.pending else {
            return;
        };
        if self.chat != chat {
            self.global_search.pending = None;
            return;
        }
        if self.forum.is_some() {
            if topic <= 0 {
                self.global_search.pending = None;
                self.error(tr!(
                    "Не удалось определить тему сообщения",
                    "Couldn't identify the message topic"
                ));
                return;
            }
            self.send(json!({"@type":"getForumTopic","chat_id":chat,"forum_topic_id":topic,
                "@extra":["globalOpenTopic",self.generation,chat,message,topic,self.global_search.nav_serial]}));
        } else {
            self.global_search.pending = None;
            self.jump_to_message(message);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ready() -> Engine {
        Engine {
            auth: "Ready".into(),
            foreground: true,
            ..Default::default()
        }
    }
    fn response(request: &V, messages: V, next: &str) -> V {
        json!({"@type":"foundMessages","messages":messages,"next_offset":next,"@extra":request["@extra"]})
    }
    fn message(id: i64, text: &str) -> V {
        json!({"@type":"message","chat_id":10,"id":id,"content":{"@type":"messageText","text":{"text":text,"entities":[]}}})
    }
    #[test]
    fn pages_are_serialized_deduplicated_and_stale_answers_ignored() {
        let mut e = ready();
        e.global_command(&json!({"cmd":"globalSearch","value":"one"}));
        let old = e.requests.last().unwrap().clone();
        assert_eq!(old["@type"], "searchMessages");
        assert_eq!(old["chat_list"], V::Null);
        e.global_command(&json!({"cmd":"globalSearch","value":"two"}));
        let current = e.requests.last().unwrap().clone();
        e.global_response(&response(&old, json!([message(1, "old")]), ""));
        assert!(e.global_search.rows.is_empty());
        e.global_response(&response(&current, json!([message(2, "new")]), "next"));
        e.global_command(&json!({"cmd":"globalMore"}));
        let next = e.requests.last().unwrap().clone();
        assert_eq!(next["offset"], "next");
        let count = e.requests.len();
        e.global_command(&json!({"cmd":"globalMore"}));
        assert_eq!(e.requests.len(), count);
        e.global_response(&response(
            &next,
            json!([message(2, "new"), message(3, "other")]),
            "next",
        ));
        assert_eq!(e.global_search.rows.len(), 2);
        assert!(!e.global_search.more);
    }
    #[test]
    fn title_lookups_update_the_page_together_without_populating_the_inbox() {
        let mut e = ready();
        e.global_command(&json!({"cmd":"globalSearch","value":"query"}));
        let request = e.requests.pop().unwrap();
        let mut other = message(7, "second");
        other["chat_id"] = json!(11);
        e.global_response(&response(&request, json!([message(9, "first"), other]), ""));
        let lookups = std::mem::take(&mut e.requests);
        e.events.clear();
        for request in lookups {
            e.global_response(&json!({"@type":"chat","id":request["chat_id"],"title":"Название","@extra":request["@extra"]}));
        }
        assert_eq!(e.events.len(), 1);
        assert_eq!(e.events[0]["items"][0]["title"], "Название");
        assert_eq!(e.events[0]["items"][1]["title"], "Название");
        assert!(e.chats.is_empty());
    }

    #[test]
    fn hides_spoilers_and_errors_can_be_retried() {
        let mut e = ready();
        e.global_command(&json!({"cmd":"globalSearch","value":"query"}));
        let request = e.requests.last().unwrap().clone();
        e.global_response(&json!({"@type":"error","code":500,"@extra":request["@extra"]}));
        assert!(e.events.last().unwrap()["error"] == true);
        e.global_command(&json!({"cmd":"globalMore"}));
        let retry = e.requests.last().unwrap().clone();
        let mut hidden = message(7, "private spoiler");
        hidden["content"]["text"]["entities"] =
            json!([{"type":{"@type":"textEntityTypeSpoiler"},"offset":0,"length":7}]);
        e.global_response(&response(&retry, json!([hidden]), ""));
        assert_eq!(e.global_search.rows[0]["text"], "Спойлер");
    }
    #[test]
    fn opens_unloaded_chat_and_ignores_cancelled_open() {
        let mut e = ready();
        e.global_command(&json!({"cmd":"globalSearch","value":"x"}));
        let search = e.requests.last().unwrap().clone();
        e.global_response(&response(&search, json!([message(9, "hit")]), ""));
        e.global_command(&json!({"cmd":"globalOpen","chat":10,"message":9}));
        let open = e.requests.last().unwrap().clone();
        assert_eq!(open["@type"], "getChat");
        assert!(e.global_search.rows.is_empty());
        e.global_response(&json!({"@type":"chat","id":10,"title":"Chat", "type":{"@type":"chatTypePrivate","user_id":1},"@extra":open["@extra"]}));
        assert_eq!(e.chat, 10);
        assert!(e
            .requests
            .iter()
            .any(|r| r["@type"] == "getChatHistory" && r["from_message_id"] == 9));
        e.leave();
        e.global_response(&json!({"@type":"chat","id":10,"@extra":open["@extra"]}));
        assert_eq!(e.chat, 0);
    }
    #[test]
    fn limits_results_and_rejects_an_oversized_cursor() {
        let mut e = ready();
        e.global_command(&json!({"cmd":"globalSearch","value":"x"}));
        let request = e.requests.last().unwrap().clone();
        let messages: Vec<V> = (1..=250).map(|id| message(id, "x")).collect();
        e.global_response(&response(&request, json!(messages), &"x".repeat(5000)));
        assert_eq!(e.global_search.rows.len(), 200);
        assert!(!e.global_search.more);
    }
    #[test]
    fn opens_unloaded_forum_topic_before_jumping() {
        let mut e = ready();
        e.global_command(&json!({"cmd":"globalSearch","value":"x"}));
        let request = e.requests.last().unwrap().clone();
        let mut hit = message(9, "hit");
        hit["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":42});
        e.global_response(&response(&request, json!([hit]), ""));
        e.global_command(&json!({"cmd":"globalOpen","chat":10,"message":9}));
        let open = e.requests.last().unwrap().clone();
        e.global_response(&json!({"@type":"chat","id":10,"title":"Forum",
            "type":{"@type":"chatTypeSupergroup","supergroup_id":100,"is_channel":false},"@extra":open["@extra"]}));
        let check = e
            .requests
            .iter()
            .find(|r| r["@type"] == "getSupergroup")
            .unwrap()
            .clone();
        e.forum_response(
            &json!({"@type":"supergroup","id":100,"is_forum":true,"@extra":check["@extra"]}),
        );
        let topic = e.requests.last().unwrap().clone();
        assert_eq!(topic["@type"], "getForumTopic");
        assert_eq!(topic["forum_topic_id"], 42);
        e.global_response(&json!({"@type":"forumTopic","info":{"forum_topic_id":42,"name":"Topic"},"@extra":topic["@extra"]}));
        assert_eq!(e.topic_id(), 42);
        assert!(e
            .requests
            .iter()
            .any(|r| r["@type"] == "getForumTopicHistory" && r["from_message_id"] == 9));
    }
}
