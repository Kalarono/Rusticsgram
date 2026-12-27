use super::*;

#[derive(Default)]
pub(super) struct SharedMedia {
    serial: u64,
    token: i64,
    category: String,
    from: i64,
    next: i64,
    loading: bool,
    pins_changed: bool,
    items: Vec<V>,
    removed_pins: Vec<i64>,
}

fn filter(category: &str) -> Option<&'static str> {
    match category {
        "media" => Some("searchMessagesFilterPhotoAndVideo"),
        "files" => Some("searchMessagesFilterDocument"),
        "links" => Some("searchMessagesFilterUrl"),
        "audio" => Some("searchMessagesFilterAudio"),
        "voice" => Some("searchMessagesFilterVoiceNote"),
        "pinned" => Some("searchMessagesFilterPinned"),
        _ => None,
    }
}

fn item_text(m: &V, category: &str) -> String {
    let c = &m["content"];
    if c["has_spoiler"] == true
        || c["is_secret"] == true
        || !m["ephemeral_content"].is_null()
        || !m["self_destruct_type"].is_null()
        || m["self_destruct_in"].as_f64().unwrap_or_default() > 0.0
    {
        return tr!("Скрытое сообщение", "Hidden message").into();
    }
    if has_spoiler(&c["text"]) || has_spoiler(&c["caption"]) {
        return tr!("Спойлер", "Spoiler").into();
    }
    let mut text = preview(m);
    if category == "audio" {
        if s(&c["audio"]["title"]).is_empty() && !s(&c["audio"]["file_name"]).is_empty() {
            text = tr_format!(
                "Аудио · {}",
                "Audio · {}",
                clip(s(&c["audio"]["file_name"]), 100)
            );
        }
        let duration = n(&c["audio"]["duration"]);
        if duration > 0 {
            text.push_str(&tr_format!(" · {} с", " · {} s", duration));
        }
    }
    if category == "links" {
        for formatted in [&c["text"], &c["caption"]] {
            if let Some(url) = array(&formatted["entities"])
                .iter()
                .find(|e| ty(&e["type"]) == "textEntityTypeTextUrl")
                .map(|e| s(&e["type"]["url"]))
                .filter(|url| !url.is_empty() && !text.contains(url))
            {
                text.push_str(" · ");
                text.push_str(&clip(url, 140));
                break;
            }
        }
    }
    let text = clip(&text, 140).replace(['\n', '\r'], " ");
    if text.trim().is_empty() {
        tr!("Сообщение", "Message").into()
    } else {
        text
    }
}

impl Engine {
    pub(super) fn clear_shared_media(&mut self) {
        self.shared_media.serial = self.shared_media.serial.wrapping_add(1);
        self.shared_media.token = 0;
        self.shared_media.category.clear();
        self.shared_media.from = 0;
        self.shared_media.next = 0;
        self.shared_media.loading = false;
        self.shared_media.pins_changed = false;
        self.shared_media.items.clear();
        self.shared_media.removed_pins.clear();
    }

    pub(super) fn note_new_pin(&mut self, id: i64) {
        let view = &mut self.shared_media;
        if view.category == "pinned"
            && id > 0
            && (view.from == 0 || id <= view.from)
            && !view.items.iter().any(|item| item["id"] == id)
        {
            // The update has no topic or preview. Re-query this page once per batch.
            view.pins_changed = true;
        }
    }

    pub(super) fn flush_pins(&mut self) {
        if self.shared_media.pins_changed && !self.shared_media.loading {
            self.shared_media_page(self.shared_media.from);
        }
    }

    pub(super) fn remove_pins(&mut self, ids: &[V]) {
        let view = &mut self.shared_media;
        if view.category != "pinned" {
            return;
        }
        let before = view.items.len();
        view.items.retain(|item| !ids.contains(&item["id"]));
        // A pending page can still contain the old pin. Drop an obsolete page on mass unpin.
        if view.loading {
            if view.removed_pins.len() + ids.len() > WINDOW {
                view.loading = false;
                self.shared_media_event(tr!(
                    "Список закреплений изменился. Обновите его.",
                    "Pinned messages changed. Refresh the list."
                ));
                return;
            }
            view.removed_pins.extend(ids.iter().map(n));
        }
        if view.items.len() != before {
            self.shared_media_event("");
        }
    }

    pub(super) fn shared_media_command(&mut self, c: &V) {
        if self.auth != "Ready"
            || !self.foreground
            || self.chat == 0
            || self.chat != n(&c["chat"])
            || self.generation != c["generation"].as_u64().unwrap_or_default()
        {
            return;
        }
        match s(&c["cmd"]) {
            "sharedMedia" if filter(s(&c["category"])).is_some() => {
                if c["category"] == "pinned"
                    && !self
                        .chats
                        .get(&self.chat)
                        .is_some_and(|chat| n(&chat["secret"]) == 0)
                {
                    return;
                }
                self.clear_shared_media();
                self.shared_media.token = n(&c["token"]);
                self.shared_media.category = s(&c["category"]).to_owned();
                self.shared_media_page(0);
            }
            "sharedMediaNext"
                if n(&c["token"]) == self.shared_media.token
                    && !self.shared_media.loading
                    && self.shared_media.next != 0 =>
            {
                self.shared_media_page(self.shared_media.next);
            }
            "sharedMediaJump"
                if n(&c["token"]) == self.shared_media.token
                    && self
                        .shared_media
                        .items
                        .iter()
                        .any(|item| n(&item["id"]) == n(&c["id"])) =>
            {
                self.jump_to_message(n(&c["id"]));
            }
            "sharedMediaClose" if n(&c["token"]) == self.shared_media.token => {
                self.clear_shared_media()
            }
            _ => {}
        }
    }

    fn shared_media_page(&mut self, from: i64) {
        let Some(filter) = filter(&self.shared_media.category) else {
            return;
        };
        self.shared_media.serial = self.shared_media.serial.wrapping_add(1);
        self.shared_media.from = from;
        self.shared_media.next = from; // Retry the same page if refreshing it fails.
        self.shared_media.loading = true;
        self.shared_media.pins_changed = false;
        self.shared_media.removed_pins.clear();
        self.send(json!({"@type":"searchChatMessages", "chat_id":self.chat,
            "topic_id":self.topic_key(), "query":"", "sender_id":null,
            "from_message_id":from, "offset":0, "limit":50, "filter":{"@type":filter},
            "@extra":["sharedMedia",self.generation,self.shared_media.serial,from,self.chat]}));
        self.shared_media_event("");
    }

    fn shared_media_event(&mut self, error: &str) {
        self.events.push(json!({"event":"sharedMedia", "chat":self.chat,
            "generation":self.generation, "token":self.shared_media.token,
            "category":self.shared_media.category, "items":self.shared_media.items,
            "loading":self.shared_media.loading, "more":self.shared_media.next != 0, "error":error}));
    }

    pub(super) fn shared_media_response(&mut self, u: &V) {
        let e = &u["@extra"];
        if self.auth != "Ready"
            || !self.foreground
            || !self.shared_media.loading
            || n(&e[1]) != self.generation as i64
            || n(&e[2]) != self.shared_media.serial as i64
            || n(&e[4]) != self.chat
        {
            return;
        }
        self.shared_media.loading = false;
        if self.shared_media.pins_changed {
            // A newer pin arrived while this page was in flight. Wait for the refresh.
            return;
        }
        if ty(u) != "foundChatMessages" {
            self.shared_media_event(tr!(
                "Не удалось загрузить. Повторите попытку.",
                "Couldn't load. Try again."
            ));
            return;
        }
        let mut items = Vec::new();
        for m in array(&u["messages"]).iter().take(50) {
            let id = n(&m["id"]);
            if id > 0
                && n(&m["chat_id"]) == self.chat
                && (self.shared_media.category != "pinned"
                    || (m["is_pinned"] == true && !self.shared_media.removed_pins.contains(&id)))
                && self.matches_topic(&m["topic_id"])
                && !items.iter().any(|v: &V| n(&v["id"]) == id)
            {
                items.push(json!({"id":id,"date":n(&m["date"]),
                    "text":item_text(m, &self.shared_media.category)}));
            }
        }
        self.shared_media.items = items;
        let next = n(&u["next_from_message_id"]);
        self.shared_media.next = if next > 0 && next != n(&e[3]) {
            next
        } else {
            0
        };
        self.shared_media_event("");
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn engine() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"secret":9}));
        e
    }
    fn command(e: &mut Engine, cmd: &str, token: i64, category: &str, id: i64) {
        e.command(
            &json!({"cmd":cmd,"chat":77,"generation":3,"token":token,"category":category,"id":id}),
        );
    }
    fn result(e: &mut Engine, req: &V, messages: V, next: i64) {
        e.update(&json!({"@type":"foundChatMessages","@extra":req["@extra"],"messages":messages,"next_from_message_id":next}));
    }
    #[test]
    fn pinned_messages_use_the_current_chat_and_only_link_to_pinned_results() {
        let mut e = engine();
        command(&mut e, "sharedMedia", 1, "pinned", 0);
        assert!(e.requests.is_empty(), "secret chats have no pinned list");
        e.chats.insert(77, json!({"id":77,"secret":0}));
        command(&mut e, "sharedMedia", 2, "pinned", 0);
        let req = e.requests.pop().unwrap();
        assert_eq!(req["filter"]["@type"], "searchMessagesFilterPinned");
        assert_eq!(req["chat_id"], 77);
        result(
            &mut e,
            &req,
            json!([
                {"id":5,"chat_id":77,"is_pinned":true,"content":{"@type":"messageText","text":{"text":"First"}}},
                {"id":6,"chat_id":77,"is_pinned":false},
                {"id":7,"chat_id":88,"is_pinned":true}
            ]),
            0,
        );
        let rows = &e.events.last().unwrap()["items"];
        assert_eq!(array(rows).len(), 1);
        assert_eq!(rows[0]["text"], "First");
        command(&mut e, "sharedMediaJump", 2, "pinned", 6);
        assert!(e.requests.is_empty());
        command(&mut e, "sharedMediaJump", 2, "pinned", 5);
        assert_eq!(e.requests.last().unwrap()["from_message_id"], 5);
    }

    #[test]
    fn incoming_pins_refresh_the_open_page_once_and_ignore_stale_results() {
        let mut e = engine();
        e.chats.insert(77, json!({"id":77,"secret":0}));
        let pin = |chat: i64, id: i64| {
            json!({"@type":"updateMessageIsPinned",
            "chat_id":chat,"message_id":id,"is_pinned":true})
        };
        command(&mut e, "sharedMedia", 1, "pinned", 0);
        let req = e.requests.pop().unwrap();
        result(&mut e, &req, json!([]), 0);
        e.flush();
        e.update(&pin(77, 9));
        e.update(&pin(77, 8));
        e.flush();
        assert_eq!(e.requests.len(), 1);
        let refresh = e.requests.pop().unwrap();
        assert_eq!(refresh["filter"]["@type"], "searchMessagesFilterPinned");
        assert_eq!(refresh["from_message_id"], 0);
        e.update(&pin(77, 10));
        e.flush();
        assert!(e.requests.is_empty(), "one page request at a time");
        result(&mut e, &refresh, json!([]), 0);
        let events = e.flush();
        assert!(!events
            .iter()
            .any(|v| v["event"] == "sharedMedia" && v["loading"] == false));
        let latest = e.requests.pop().unwrap();
        result(
            &mut e,
            &latest,
            json!([{"id":10,"chat_id":77,"is_pinned":true}]),
            7,
        );
        assert_eq!(e.shared_media.items[0]["id"], 10);
        command(&mut e, "sharedMediaNext", 1, "pinned", 0);
        let older = e.requests.pop().unwrap();
        result(&mut e, &older, json!([]), 0);
        e.update(&pin(77, 6));
        e.flush();
        let page = e.requests.pop().unwrap();
        assert_eq!(page["from_message_id"], 7);
        e.update(&json!({"@type":"error","@extra":page["@extra"],"code":500}));
        command(&mut e, "sharedMediaNext", 1, "", 0);
        let retry = e.requests.pop().unwrap();
        assert_eq!(retry["from_message_id"], 7);
        result(
            &mut e,
            &retry,
            json!([{"id":6,"chat_id":77,"is_pinned":true}]),
            0,
        );
        e.update(&pin(88, 5));
        e.update(&pin(77, 15));
        e.flush();
        assert!(
            e.requests.is_empty(),
            "unrelated chat or newer than this page"
        );
        e.update(&pin(77, 5));
        command(&mut e, "sharedMediaClose", 1, "", 0);
        e.flush();
        assert!(e.requests.is_empty());
        command(&mut e, "sharedMedia", 2, "media", 0);
        let media = e.requests.pop().unwrap();
        e.update(&pin(77, 9));
        result(&mut e, &media, json!([]), 0);
        e.flush();
        assert!(e.requests.is_empty(), "other media tabs do not follow pins");
    }

    #[test]
    fn deleted_or_unpinned_messages_cannot_reappear_from_pending_pages() {
        let mut e = engine();
        e.chats.insert(77, json!({"id":77,"secret":0}));
        command(&mut e, "sharedMedia", 1, "pinned", 0);
        let req = e.requests.pop().unwrap();
        e.update(
            &json!({"@type":"updateMessageIsPinned","chat_id":77,"message_id":5,"is_pinned":false}),
        );
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[6,7],"from_cache":false}));
        result(
            &mut e,
            &req,
            json!([
                {"id":5,"chat_id":77,"is_pinned":true},
                {"id":6,"chat_id":77,"is_pinned":true},
                {"id":7,"chat_id":77,"is_pinned":true},
                {"id":8,"chat_id":77,"is_pinned":true},
                {"id":9,"chat_id":77,"is_pinned":true}
            ]),
            0,
        );
        let rows = &e.events.last().unwrap()["items"];
        assert_eq!(array(rows).len(), 2);
        assert_eq!(rows[0]["id"], 8);
        e.events.clear();
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[8,9],"from_cache":false}));
        assert_eq!(
            e.events
                .iter()
                .filter(|v| v["event"] == "sharedMedia")
                .count(),
            1
        );
        assert_eq!(e.events.last().unwrap()["items"], json!([]));
    }

    #[test]
    fn filters_and_secret_chat_use_empty_chat_search() {
        let mut e = engine();
        for (i, (category, expected)) in [
            ("media", "searchMessagesFilterPhotoAndVideo"),
            ("files", "searchMessagesFilterDocument"),
            ("links", "searchMessagesFilterUrl"),
            ("audio", "searchMessagesFilterAudio"),
            ("voice", "searchMessagesFilterVoiceNote"),
        ]
        .iter()
        .enumerate()
        {
            command(&mut e, "sharedMedia", i as i64 + 1, category, 0);
            let req = e.requests.last().unwrap();
            assert_eq!(ty(req), "searchChatMessages");
            assert_eq!(req["query"], "");
            assert_eq!(req["filter"]["@type"], *expected);
            assert_eq!(req["topic_id"], V::Null);
        }
    }
    #[test]
    fn stale_pages_empty_pages_retry_and_jump_are_scoped() {
        let mut e = engine();
        command(&mut e, "sharedMedia", 1, "media", 0);
        let old = e.requests.last().unwrap().clone();
        command(&mut e, "sharedMedia", 2, "links", 0);
        result(&mut e, &old, json!([{"id":9,"chat_id":77}]), 0);
        assert!(e.shared_media.items.is_empty());
        let req = e.requests.last().unwrap().clone();
        result(&mut e, &req, json!([]), 50);
        command(&mut e, "sharedMediaNext", 2, "", 0);
        let page = e.requests.last().unwrap().clone();
        assert_eq!(page["from_message_id"], 50);
        e.update(&json!({"@type":"error","@extra":page["@extra"],"code":500}));
        command(&mut e, "sharedMediaNext", 2, "", 0);
        let retry = e.requests.last().unwrap().clone();
        assert_eq!(retry["from_message_id"], 50);
        result(
            &mut e,
            &retry,
            json!([{"id":40,"chat_id":77,"date":10,"content":{"text":"secret"}},
            {"id":39,"chat_id":88}]),
            50,
        );
        assert_eq!(
            e.shared_media.items,
            vec![json!({"id":40,"date":10,"text":"Сообщение"})]
        );
        assert_eq!(e.shared_media.next, 0);
        command(&mut e, "sharedMediaJump", 2, "", 39);
        assert_eq!(ty(e.requests.last().unwrap()), "searchChatMessages");
        command(&mut e, "sharedMediaJump", 2, "", 40);
        assert_eq!(ty(e.requests.last().unwrap()), "getChatHistory");
        command(&mut e, "sharedMediaClose", 2, "", 0);
        result(&mut e, &retry, json!([{"id":20,"chat_id":77}]), 0);
        assert!(e.shared_media.items.is_empty());
    }
    #[test]
    fn previews_hide_spoilers_and_expiring_content() {
        let plain =
            json!({"content":{"@type":"messageDocument","document":{"file_name":"report.pdf"}}});
        assert!(item_text(&plain, "files").contains("report.pdf"));
        let audio = json!({"content":{"@type":"messageAudio","audio":{"file_name":"song.ogg","duration":43}}});
        assert!(item_text(&audio, "audio").contains("song.ogg"));
        assert!(item_text(&audio, "audio").contains("43 с"));
        let mut hidden = plain.clone();
        hidden["content"]["has_spoiler"] = json!(true);
        assert!(!item_text(&hidden, "files").contains("report.pdf"));
        hidden = plain.clone();
        hidden["content"]["is_secret"] = json!(true);
        assert!(!item_text(&hidden, "files").contains("report.pdf"));
        hidden = plain.clone();
        hidden["ephemeral_content"] = json!({"@type":"ephemeralMessageContent"});
        assert!(!item_text(&hidden, "files").contains("report.pdf"));
        hidden = plain.clone();
        hidden["self_destruct_type"] = json!({"@type":"messageSelfDestructTypeTimer"});
        assert!(!item_text(&hidden, "files").contains("report.pdf"));
        hidden = plain.clone();
        hidden["content"]["caption"] =
            json!({"text":"hidden","entities":[{"type":{"@type":"textEntityTypeSpoiler"}}]});
        assert_eq!(item_text(&hidden, "files"), "Спойлер");
        let link = json!({"content":{"@type":"messageText","text":{"text":"site","entities":[{"type":{"@type":"textEntityTypeTextUrl","url":"https://example.org"}}]}}});
        assert!(item_text(&link, "links").contains("https://example.org"));
        let mut secret_link = link.clone();
        secret_link["content"]["text"]["entities"][0]["type"] =
            json!({"@type":"textEntityTypeSpoiler"});
        assert_eq!(item_text(&secret_link, "links"), "Спойлер");
    }
}
