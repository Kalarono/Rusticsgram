use super::*;

#[derive(Default)]
pub(super) struct ChatSearch {
    serial: u64,
    query: String,
    sender: V,
    filter: V,
    date: i64,
    topic: V,
    token: i64,
    ids: Vec<i64>,
    index: usize,
    next: i64,
    secret_offset: String,
    loading: bool,
    sender_serial: u64,
    sender_pending: Option<(i64, V)>,
    pub(super) focus: i64,
    pub(super) pending_jump: bool,
}

fn search_filter(value: &str) -> Option<V> {
    let name = match value {
        "photo" => "searchMessagesFilterPhoto",
        "video" => "searchMessagesFilterVideo",
        "photoVideo" => "searchMessagesFilterPhotoAndVideo",
        "document" => "searchMessagesFilterDocument",
        "audio" => "searchMessagesFilterAudio",
        "voice" => "searchMessagesFilterVoiceNote",
        "videoNote" => "searchMessagesFilterVideoNote",
        "animation" => "searchMessagesFilterAnimation",
        "url" => "searchMessagesFilterUrl",
        _ => return None,
    };
    Some(json!({"@type":name}))
}

fn search_sender(value: &V) -> V {
    let id = n(&value["id"]);
    match (s(&value["type"]), id) {
        ("user", id) if id > 0 => json!({"@type":"messageSenderUser","user_id":id}),
        ("chat", id) if id != 0 => json!({"@type":"messageSenderChat","chat_id":id}),
        _ => V::Null,
    }
}

impl Engine {
    pub(super) fn clear_chat_search(&mut self) {
        self.chat_search.serial += 1;
        self.chat_search.query.clear();
        self.chat_search.date = 0;
        self.chat_search.sender = V::Null;
        self.chat_search.filter = V::Null;
        self.chat_search.ids.clear();
        self.chat_search.secret_offset.clear();
        self.chat_search.next = 0;
        self.chat_search.loading = false;
        self.chat_search.sender_serial += 1;
        self.chat_search.sender_pending = None;
        self.chat_search.focus = 0;
        if self.chat_search.pending_jump {
            self.history.page += 1;
            self.history.loading = false;
            self.dirty_history = true;
            self.chat_search.pending_jump = false;
        }
    }
    pub(super) fn chat_search_command(&mut self, c: &V) {
        if self.auth != "Ready"
            || !self.foreground
            || self.chat == 0
            || self.chat != n(&c["chat"])
            || !self.chats.contains_key(&self.chat)
            || self.generation != c["generation"].as_u64().unwrap_or_default()
        {
            return;
        }
        match s(&c["cmd"]) {
            "chatSearch" if c["listSenders"] == true => {
                self.chat_search.sender_serial += 1;
                self.chat_search.sender_pending = None;
                let query = clip(s(&c["senderQuery"]).trim(), 128);
                if !query.is_empty() {
                    let chat = &self.chats[&self.chat];
                    if n(&chat["secret"]) != 0
                        || (n(&chat["basicGroup"]) == 0 && n(&chat["supergroup"]) == 0)
                    {
                        self.events.push(json!({"event":"chatSearch","chat":self.chat,
                            "generation":self.generation,"token":n(&c["token"]),"senderList":true,
                            "error":tr!("Поиск участников недоступен", "Member search unavailable")}));
                        return;
                    }
                    self.chat_search.sender_pending = Some((n(&c["token"]), self.topic_key()));
                    self.send(json!({"@type":"searchChatMembers","chat_id":self.chat,
                        "query":query,"limit":50,"filter":{"@type":"chatMembersFilterMembers"},
                        "@extra":["chatSearch",self.generation,self.chat_search.sender_serial,0,false,"senders",self.chat]}));
                    return;
                }
                let mut senders = Vec::new();
                if n(&self.chats[&self.chat]["secret"]) == 0 {
                    let mut seen = std::collections::HashSet::new();
                    for row in self.history.rows.values().rev() {
                        let user = n(&row["senderUser"]);
                        let chat = n(&row["senderChat"]);
                        let (kind, id, name) = if user > 0 {
                            (
                                "user",
                                user,
                                self.users.get(&user).map_or("", String::as_str),
                            )
                        } else if chat != 0 {
                            (
                                "chat",
                                chat,
                                self.chats.get(&chat).map_or("", |v| s(&v["title"])),
                            )
                        } else {
                            continue;
                        };
                        if !name.is_empty() && seen.insert((kind, id)) {
                            senders.push(json!({"type":kind,"id":id,"name":clip(name,80)}));
                        }
                    }
                }
                senders.sort_by(|a, b| {
                    s(&a["name"])
                        .to_lowercase()
                        .cmp(&s(&b["name"]).to_lowercase())
                        .then_with(|| n(&a["id"]).cmp(&n(&b["id"])))
                });
                senders.truncate(100);
                self.events.push(
                    json!({"event":"chatSearch","chat":self.chat,"generation":self.generation,
                    "token":n(&c["token"]),"senderList":true,"senders":senders}),
                );
            }
            "chatSearchClose" if n(&c["token"]) == self.chat_search.token => {
                self.clear_chat_search()
            }
            "chatSearch" => {
                self.clear_chat_search();
                self.chat_search.token = n(&c["token"]);
                self.chat_search.query = clip(s(&c["query"]).trim(), 256);
                self.chat_search.sender = search_sender(&c["sender"]);
                self.chat_search.filter = search_filter(s(&c["filter"])).unwrap_or(V::Null);
                self.chat_search.topic = self.topic_key();
                self.chat_search.ids.clear();
                self.chat_search.index = 0;
                self.chat_search.next = 0;
                self.chat_search.loading = false;
                let date = n(&c["date"]);
                let secret = n(&self.chats[&self.chat]["secret"]) != 0;
                if (!c["sender"].is_null() && self.chat_search.sender.is_null())
                    || (!s(&c["filter"]).is_empty() && self.chat_search.filter.is_null())
                    || (secret && !self.chat_search.sender.is_null())
                    || (date != 0
                        && (date < 0
                            || date > i32::MAX as i64
                            || !self.chat_search.query.is_empty()
                            || !self.chat_search.sender.is_null()
                            || !self.chat_search.filter.is_null()))
                {
                    self.chat_search_event(tr!(
                        "Эти фильтры недоступны",
                        "These filters are unavailable"
                    ));
                    return;
                }
                if date > 0 && date <= i32::MAX as i64 {
                    self.chat_search.date = date;
                    self.chat_search.loading = true;
                    self.send(json!({"@type":"getChatMessageByDate","chat_id":self.chat,"date":date,
                        "@extra":["chatSearch",self.generation,self.chat_search.serial,0,false,"date",self.chat]}));
                    self.chat_search_event("");
                    return;
                }
                if self.chat_search.query.is_empty()
                    && self.chat_search.filter.is_null()
                    && self.chat_search.sender.is_null()
                {
                    self.chat_search_event("");
                    return;
                }
                self.chat_search_page(0);
            }
            "chatSearchStep"
                if n(&c["token"]) == self.chat_search.token
                    && !self.chat_search.loading
                    && (!self.chat_search.query.is_empty()
                        || !self.chat_search.filter.is_null()
                        || !self.chat_search.sender.is_null()
                        || self.chat_search.date > 0) =>
            {
                if self.chat_search.ids.is_empty() {
                    if self.chat_search.next != 0 {
                        self.chat_search_page(self.chat_search.next);
                    }
                    return;
                }
                if n(&c["direction"]) < 0 {
                    if self.chat_search.index > 0 {
                        self.chat_search.index -= 1;
                    }
                } else if self.chat_search.index + 1 < self.chat_search.ids.len() {
                    self.chat_search.index += 1;
                } else if self.chat_search.next != 0 && self.chat_search.ids.len() < 500 {
                    self.chat_search_page(self.chat_search.next);
                    return;
                }
                let id = self.chat_search.ids[self.chat_search.index];
                self.jump_to_message(id);
                self.chat_search_event("");
            }
            _ => {}
        }
    }
    fn chat_search_page(&mut self, from: i64) {
        let Some(chat) = self.chats.get(&self.chat) else {
            self.clear_chat_search();
            return;
        };
        self.chat_search.loading = true;
        let secret = n(&chat["secret"]) != 0;
        if secret && !self.chat_search.query.is_empty() {
            self.send(json!({"@type":"searchSecretMessages", "chat_id":self.chat,
                "query":self.chat_search.query, "offset":self.chat_search.secret_offset,
                "limit":50, "filter":self.chat_search.filter,
                "@extra":["chatSearch",self.generation,self.chat_search.serial,self.chat_search.secret_offset,true]}));
        } else {
            self.send(json!({"@type":"searchChatMessages", "chat_id":self.chat,
                "topic_id":self.topic_key(), "query":self.chat_search.query, "sender_id":self.chat_search.sender,
                "from_message_id":from, "offset":0, "limit":50, "filter":self.chat_search.filter,
                "@extra":["chatSearch",self.generation,self.chat_search.serial,from,false]}));
        }
        self.chat_search_event("");
    }
    fn chat_search_event(&mut self, error: &str) {
        self.events.push(json!({"event":"chatSearch", "chat":self.chat,"generation":self.generation,
            "token":self.chat_search.token, "index":if self.chat_search.ids.is_empty(){0}else{self.chat_search.index+1},
            "count":self.chat_search.ids.len(), "more":self.chat_search.next!=0, "limited":self.chat_search.ids.len()>=500,
            "loading":self.chat_search.loading, "error":error}));
    }
    pub(super) fn chat_search_response(&mut self, u: &V) {
        let e = &u["@extra"];
        if s(&e[5]) == "senders" {
            let Some((token, topic)) = self.chat_search.sender_pending.as_ref() else {
                return;
            };
            if self.auth != "Ready"
                || !self.foreground
                || n(&e[1]) != self.generation as i64
                || n(&e[2]) != self.chat_search.sender_serial as i64
                || n(&e[6]) != self.chat
                || !self.chats.contains_key(&self.chat)
                || *topic != self.topic_key()
            {
                return;
            }
            let token = *token;
            self.chat_search.sender_pending = None;
            let mut senders = Vec::new();
            if ty(u) == "chatMembers" {
                let mut seen = std::collections::HashSet::new();
                for member in array(&u["members"]).iter().take(50) {
                    let id = n(&member["member_id"]["user_id"]);
                    if ty(&member["member_id"]) != "messageSenderUser"
                        || id <= 0
                        || !seen.insert(id)
                    {
                        continue;
                    }
                    let name = self.users.get(&id).map_or("", String::as_str);
                    if !name.is_empty() {
                        senders.push(json!({"type":"user","id":id,"name":clip(name,80)}));
                    }
                }
            }
            let error = if ty(u) == "chatMembers" {
                ""
            } else {
                tr!(
                    "Поиск участников недоступен или нет прав",
                    "Member search unavailable or access denied"
                )
            };
            self.events.push(
                json!({"event":"chatSearch","chat":self.chat,"generation":self.generation,
                "token":token,"senderList":true,"senders":senders,"error":error}),
            );
            return;
        }
        if self.auth != "Ready"
            || !self.foreground
            || n(&e[1]) != self.generation as i64
            || n(&e[2]) != self.chat_search.serial as i64
            || !self.chat_search.loading
            || !self.chats.contains_key(&self.chat)
            || self.chat_search.topic != self.topic_key()
        {
            return;
        }
        self.chat_search.loading = false;
        if s(&e[5]) == "date" {
            if n(&e[6]) != self.chat {
                return;
            }
            if ty(u) != "message"
                || n(&u["chat_id"]) != self.chat
                || n(&u["id"]) <= 0
                || n(&u["date"]) > self.chat_search.date
            {
                self.chat_search_event(tr!("Не удалось перейти к дате", "Couldn't jump to date"));
                return;
            }
            let id = n(&u["id"]);
            if self.matches_topic(&u["topic_id"]) {
                self.chat_search.ids.push(id);
                self.jump_to_message(id);
                self.chat_search_event("");
            } else {
                // The date API is chat-wide. Use its ID only as an anchor for a topic-scoped search.
                self.chat_search_page(id);
            }
            return;
        }
        let secret = e[4] == true;
        if ty(u)
            != if secret {
                "foundMessages"
            } else {
                "foundChatMessages"
            }
        {
            self.chat_search_event(tr!("Не удалось выполнить поиск", "Couldn't search"));
            return;
        }
        let before = self.chat_search.ids.len();
        for m in array(&u["messages"]) {
            let id = n(&m["id"]);
            if id > 0
                && n(&m["chat_id"]) == self.chat
                && self.matches_topic(&m["topic_id"])
                && (self.chat_search.sender.is_null() || m["sender_id"] == self.chat_search.sender)
                && (self.chat_search.date == 0 || n(&m["date"]) <= self.chat_search.date)
                && !self.chat_search.ids.contains(&id)
                && self.chat_search.ids.len() < 500
            {
                self.chat_search.ids.push(id);
            }
        }
        if secret {
            let next = s(&u["next_offset"]);
            self.chat_search.secret_offset =
                if next == s(&e[3]) || self.chat_search.ids.len() >= 500 {
                    String::new()
                } else {
                    next.to_owned()
                };
            self.chat_search.next = if self.chat_search.secret_offset.is_empty() {
                0
            } else {
                1
            };
        } else {
            let next = n(&u["next_from_message_id"]);
            self.chat_search.next = if next == n(&e[3]) || self.chat_search.ids.len() >= 500 {
                0
            } else {
                next
            };
        }
        if self.chat_search.ids.len() > before {
            self.chat_search.index = before;
            let id = self.chat_search.ids[before];
            self.jump_to_message(id);
        }
        self.chat_search_event("");
    }
    pub(super) fn jump_to_message(&mut self, id: i64) {
        if self.chat == 0 || id <= 0 {
            return;
        }
        self.history.seeking_unread = false;
        self.history.unread_focus = 0;
        self.history.suppress_seen = false;
        if self.history.rows.contains_key(&id) {
            self.history.page += 1;
            self.history.loading = false;
            self.chat_search.pending_jump = false;
            self.chat_search.focus = id;
            self.dirty_history = true;
            return;
        }
        self.history.page += 1;
        self.history.loading = true;
        self.chat_search.pending_jump = true;
        self.history.deleted.clear();
        let limit = self.history_page_size();
        self.request_history(
            id,
            -(limit / 2),
            limit,
            json!(["history", self.generation, self.history.page, id, true]),
        );
        self.dirty_history = true;
    }
}
#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn results_from_other_senders_are_not_shown_or_jumped_to() {
        let mut e = engine();
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":1,
            "query":"hello","sender":{"type":"user","id":42}}),
        );
        let req = e.requests.last().unwrap().clone();
        result(
            &mut e,
            &req,
            json!([
                {"id":90,"chat_id":77,"sender_id":{"@type":"messageSenderUser","user_id":43}},
                {"id":80,"chat_id":77,"sender_id":{"@type":"messageSenderUser","user_id":42}}
            ]),
            0,
        );
        assert_eq!(e.chat_search.ids, vec![80]);
        assert_eq!(e.requests.last().unwrap()["from_message_id"], 80);
    }

    #[test]
    fn unsupported_secret_sender_never_broadens_the_search() {
        let mut e = engine();
        e.chats.get_mut(&77).unwrap()["secret"] = json!(9);
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":1,
            "query":"hello","sender":{"type":"user","id":42}}),
        );
        assert!(e.requests.is_empty());
        assert!(!s(&e.events.last().unwrap()["error"]).is_empty());
    }

    #[test]
    fn sender_picker_uses_actual_senders_even_for_namesakes_and_private_chats() {
        let mut e = engine();
        e.users.insert(42, "Alice".into());
        e.users.insert(43, "Alice".into());
        e.chats.get_mut(&77).unwrap()["user"] = json!(42);
        for id in [10, 11] {
            e.update(
                &json!({"@type":"updateNewMessage","message":{"id":id,"chat_id":77,
                "sender_id":{"@type":"messageSenderUser","user_id":42},
                "content":{"@type":"messageText","text":{"text":"hi"}}}}),
            );
        }
        e.requests.clear();
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":0,"listSenders":true}),
        );
        assert!(e.requests.is_empty());
        let event = e.events.last().unwrap();
        assert_eq!(
            event["senders"],
            json!([{"type":"user","id":42,"name":"Alice"}])
        );
    }

    #[test]
    fn member_lookup_is_explicit_scoped_and_uses_the_tdlib_members_filter() {
        let mut e = engine();
        e.users.insert(42, "Alice".into());
        e.chats.get_mut(&77).unwrap()["supergroup"] = json!(9);
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":1,"listSenders":true}),
        );
        assert!(e.requests.is_empty());
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":2,
            "listSenders":true,"senderQuery":" alice "}),
        );
        let req = e.requests.last().expect("explicit member search").clone();
        assert_eq!(req["@type"], "searchChatMembers");
        assert_eq!(req["chat_id"], 77);
        assert_eq!(req["query"], "alice");
        assert_eq!(req["limit"], 50);
        assert_eq!(req["filter"]["@type"], "chatMembersFilterMembers");
        e.update(&json!({"@type":"chatMembers","@extra":req["@extra"],"members":[
            {"member_id":{"@type":"messageSenderUser","user_id":42},"status":{"secret":"unused"}},
            {"member_id":{"@type":"messageSenderChat","chat_id":99}}
        ]}));
        assert_eq!(
            e.events.last().unwrap()["senders"],
            json!([{"type":"user","id":42,"name":"Alice"}])
        );
    }

    #[test]
    fn member_lookup_rejects_secret_chats_and_ignores_superseded_results() {
        let mut e = engine();
        e.chats.get_mut(&77).unwrap()["supergroup"] = json!(9);
        e.chats.get_mut(&77).unwrap()["secret"] = json!(1);
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":1,
            "listSenders":true,"senderQuery":"alice"}),
        );
        assert!(e.requests.is_empty());
        assert!(!s(&e.events.last().unwrap()["error"]).is_empty());
        e.chats.get_mut(&77).unwrap()["secret"] = json!(0);
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":2,
            "listSenders":true,"senderQuery":"alice"}),
        );
        let old = e.requests.last().unwrap().clone();
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":3,
            "listSenders":true,"senderQuery":"bob"}),
        );
        let current = e.requests.last().unwrap().clone();
        e.events.clear();
        e.update(&json!({"@type":"chatMembers","@extra":old["@extra"],"members":[]}));
        assert!(e.events.is_empty());
        e.update(
            &json!({"@type":"error","code":403,"message":"CHAT_ADMIN_REQUIRED",
            "@extra":current["@extra"]}),
        );
        let event = e.events.last().unwrap();
        assert_eq!(event["token"], 3);
        assert!(!s(&event["error"]).is_empty());
        assert_eq!(event["senders"], json!([]));
    }

    #[test]
    fn picker_and_query_fail_closed_when_the_chat_is_gone() {
        let mut e = engine();
        e.chats.clear();
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":1,"listSenders":true}),
        );
        command(&mut e, "chatSearch", 2, "query");
        assert!(e.requests.is_empty());
    }

    #[test]
    fn date_search_jumps_to_a_bounded_history_window() {
        let mut e = engine();
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":1,"date":1700000000}),
        );
        let req = e.requests.last().unwrap().clone();
        assert_eq!(ty(&req), "getChatMessageByDate");
        assert_eq!(req["date"], 1700000000);
        e.update(&json!({"@type":"message","@extra":req["@extra"],"chat_id":77,"id":80,"date":1699999999}));
        let jump = e.requests.last().unwrap();
        assert_eq!(ty(jump), "getChatHistory");
        assert_eq!(jump["from_message_id"], 80);
        assert_eq!(jump["limit"], 40);
    }

    #[test]
    fn search_sends_selected_sender_and_attachment_filter() {
        let mut e = engine();
        e.command(
            &json!({"cmd":"chatSearch","chat":77,"generation":3,"token":1,
            "query":"holiday","sender":{"type":"user","id":42},"filter":"photo"}),
        );
        let req = e.requests.last().unwrap();
        assert_eq!(
            req["sender_id"],
            json!({"@type":"messageSenderUser","user_id":42})
        );
        assert_eq!(req["filter"], json!({"@type":"searchMessagesFilterPhoto"}));
        assert_eq!(req["chat_id"], 77);
    }

    fn engine() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Default::default()
        };
        e.chats.insert(77, json!({"id":77,"secret":0}));
        e
    }
    fn command(e: &mut Engine, cmd: &str, token: i64, query: &str) {
        e.command(
            &json!({"cmd":cmd,"chat":77,"generation":3,"token":token,"query":query,"direction":1}),
        );
    }
    fn result(e: &mut Engine, req: &V, messages: V, next: i64) {
        e.update(&json!({"@type":"foundChatMessages","@extra":req["@extra"],"messages":messages,"next_from_message_id":next}));
    }
    #[test]
    fn paginates_and_cancels_stale_search_and_jump() {
        let mut e = engine();
        command(&mut e, "chatSearch", 1, "first");
        let old = e.requests.last().unwrap().clone();
        assert_eq!(ty(&old), "searchChatMessages");
        assert_eq!(old["topic_id"], V::Null);
        command(&mut e, "chatSearch", 2, "second");
        result(&mut e, &old, json!([{"id":90,"chat_id":77}]), 0);
        assert!(e.chat_search.ids.is_empty());
        let req = e.requests.last().unwrap().clone();
        result(&mut e, &req, json!([{"id":80,"chat_id":77}]), 70);
        let jump = e.requests.last().unwrap().clone();
        assert_eq!(ty(&jump), "getChatHistory");
        assert_eq!(jump["offset"], -20);
        command(&mut e, "chatSearch", 3, "third");
        e.update(&json!({"@type":"messages","@extra":jump["@extra"],"messages":[{"id":80,"chat_id":77}]}));
        assert!(!e.history.rows.contains_key(&80));
        let req = e.requests.last().unwrap().clone();
        result(&mut e, &req, json!([]), 70);
        command(&mut e, "chatSearchStep", 3, "");
        let next = e.requests.last().unwrap().clone();
        assert_eq!(next["from_message_id"], 70);
        result(&mut e, &next, json!([{"id":60,"chat_id":77}]), 0);
        assert_eq!(e.chat_search.ids, vec![60]);
    }
    #[test]
    fn missing_search_hit_restores_initial_history_once() {
        for reply in [
            json!({"@type":"messages","messages":[]}),
            json!({"@type":"error","code":404}),
        ] {
            let mut e = engine();
            e.history_page(0);
            e.jump_to_message(42);
            let mut response = reply;
            response["@extra"] = e.requests.last().unwrap()["@extra"].clone();
            e.update(&response);
            let req = e.requests.last().unwrap();
            assert_eq!(ty(req), "getChatHistory");
            assert_eq!(req["from_message_id"], 0);
            let extra = req["@extra"].clone();
            let count = e.requests.len();
            e.update(&json!({"@type":"messages","@extra":extra,"messages":[]}));
            assert_eq!(e.requests.len(), count);
            assert!(!e.history.loading);
        }
    }
    #[test]
    fn search_jump_to_the_latest_page_keeps_live_updates() {
        let mut e = engine();
        e.chats.get_mut(&77).unwrap()["last"] = json!(42);
        e.history.detached = true;
        e.history.newer = true;
        e.jump_to_message(41);
        let extra = e.requests.last().unwrap()["@extra"].clone();
        e.update(&json!({"@type":"messages","@extra":extra,"messages":[
            {"id":42,"chat_id":77},{"id":41,"chat_id":77}]}));
        let page = e
            .flush()
            .into_iter()
            .find(|r| r["event"] == "history")
            .unwrap();
        assert_eq!(page["focus"], 41);
        assert_eq!(page["newer"], false);
        e.update(
            &json!({"@type":"updateNewMessage","message":{"id":43,"chat_id":77,
            "content":{"@type":"messageText","text":{"text":"new"}}}}),
        );
        assert!(e.history.rows.contains_key(&43));
        assert!(!e.history.detached);
    }

    #[test]
    fn jump_loads_context_and_latest_invalidates_pending_page() {
        let mut e = engine();
        e.jump_to_message(42);
        let req = e.requests.last().unwrap().clone();
        e.update(
            &json!({"@type":"messages","@extra":req["@extra"],"messages":[
            {"id":42,"chat_id":77,"content":{"@type":"messageText","text":{"text":"found"}}},
            {"id":41,"chat_id":77,"content":{"@type":"messageText","text":{"text":"context"}}}]}),
        );
        assert!(e.history.rows.contains_key(&42));
        assert!(e.history.rows.contains_key(&41));
        assert!(e.history.detached);
        assert_eq!(
            e.flush().iter().find(|v| v["event"] == "history").unwrap()["focus"],
            42
        );
        e.jump_to_message(20);
        let stale = e.requests.last().unwrap().clone();
        e.command(&json!({"cmd":"latest"}));
        e.update(&json!({"@type":"messages","@extra":stale["@extra"],"messages":[{"id":20,"chat_id":77}]}));
        assert!(!e.history.rows.contains_key(&20));
    }
    #[test]
    fn ignores_foreign_tokens_and_responses_after_background() {
        let mut e = engine();
        command(&mut e, "chatSearch", 5, "hello");
        let req = e.requests.last().unwrap().clone();
        command(&mut e, "chatSearchClose", 4, "");
        assert!(e.chat_search.loading);
        e.command(&json!({"cmd":"foreground","active":false}));
        result(&mut e, &req, json!([{"id":10,"chat_id":77}]), 0);
        assert!(e.chat_search.ids.is_empty());
    }
    #[test]
    fn secret_search_is_scoped_and_uses_string_cursor() {
        let mut e = engine();
        e.chats.get_mut(&77).unwrap()["secret"] = json!(9);
        command(&mut e, "chatSearch", 1, "secret");
        let req = e.requests.last().unwrap().clone();
        assert_eq!(ty(&req), "searchSecretMessages");
        assert_eq!(req["chat_id"], 77);
        assert_eq!(req["offset"], "");
        e.update(&json!({"@type":"foundMessages","@extra":req["@extra"],"messages":[{"id":10,"chat_id":88}],"next_offset":"cursor"}));
        assert!(e.chat_search.ids.is_empty());
        command(&mut e, "chatSearchStep", 1, "");
        let page = e.requests.last().unwrap().clone();
        assert_eq!(page["offset"], "cursor");
        assert_eq!(page["chat_id"], 77);
        command(&mut e, "chatSearchClose", 1, "");
        e.update(&json!({"@type":"foundMessages","@extra":page["@extra"],"messages":[{"id":11,"chat_id":77}],"next_offset":""}));
        assert!(e.chat_search.ids.is_empty());
        assert!(e.chat_search.secret_offset.is_empty());
    }
}
