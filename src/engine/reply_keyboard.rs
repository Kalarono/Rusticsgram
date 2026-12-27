use super::*;

mod bot_share;
mod mini;
pub(super) use bot_share::BotShare;
pub(super) use mini::MiniState;

pub(super) struct Delivery {
    serial: u64,
    one_time: bool,
    local: i64,
    early: HashMap<i64, bool>,
}

pub(super) struct ReplyKeyboard {
    message: i64,
    topic: V,
    rows: Vec<Vec<V>>,
    one_time: bool,
    persistent: bool,
    force_reply: bool,
    placeholder: String,
}

impl Engine {
    pub(super) fn refresh_reply_keyboard(&mut self) {
        self.clear_bot_share();
        self.reply_serial += 1;
        self.reply_keyboard = None;
        self.dirty_history = true;
        let message = self
            .chats
            .get(&self.chat)
            .map_or(0, |c| n(&c["replyMarkupMessage"]));
        if message != 0 && self.reply_hidden.get(&self.chat) != Some(&message) {
            self.send(
                json!({"@type":"getMessage","chat_id":self.chat,"message_id":message,
                "@extra":["replyKeyboard",self.reply_serial,self.chat,message]}),
            );
        }
    }

    pub(super) fn reply_keyboard_response(&mut self, u: &V) {
        let e = &u["@extra"];
        let message = n(&e[3]);
        if n(&e[1]) != self.reply_serial as i64
            || n(&e[2]) != self.chat
            || self
                .chats
                .get(&self.chat)
                .map_or(0, |c| n(&c["replyMarkupMessage"]))
                != message
            || ty(u) != "message"
            || n(&u["chat_id"]) != self.chat
            || n(&u["id"]) != message
        {
            return;
        }
        let markup = &u["reply_markup"];
        if ty(markup) != "replyMarkupShowKeyboard" {
            return;
        }
        let mut rows = self.keyboard_rows(u);
        if self.user_bot(self.chat).is_none() {
            let mut verify = false;
            for button in rows.iter_mut().flatten() {
                if matches!(s(&button["kind"]), "contact" | "location" | "webApp") {
                    button["enabled"] = json!(false);
                    verify = true;
                }
            }
            if verify {
                self.send(json!({"@type":"getUser","user_id":self.chat,
                    "@extra":["keyboardOwner",self.reply_serial,self.chat,message]}));
            }
        }
        if rows.is_empty() {
            return;
        }
        self.reply_keyboard = Some(ReplyKeyboard {
            message,
            topic: u["topic_id"].clone(),
            rows,
            one_time: markup["one_time"] == true,
            persistent: markup["is_persistent"] == true,
            force_reply: markup["force_reply"] == true,
            placeholder: clip(s(&markup["input_field_placeholder"]), 64),
        });
        self.dirty_history = true;
    }

    pub(super) fn reply_keyboard_snapshot(&self) -> V {
        match &self.reply_keyboard {
            Some(k) if self.matches_topic(&k.topic) => json!({"message":k.message,"rows":k.rows,
                "isOneTime":k.one_time,"isPersistent":k.persistent,"placeholder":k.placeholder,"revision":self.reply_serial}),
            _ => V::Null,
        }
    }

    pub(super) fn reply_keyboard_press(&mut self, c: &V) {
        if self.reply_pending()
            || n(&c["revision"]) != self.reply_serial as i64
            || !self.foreground
            || self.auth != "Ready"
            || self.chat == 0
            || self.chat != n(&c["chat"])
            || self.generation as i64 != n(&c["generation"])
        {
            return;
        }
        let Some(k) = &self.reply_keyboard else {
            return;
        };
        if k.message != n(&c["message"])
            || !self.matches_topic(&k.topic)
            || self
                .chats
                .get(&self.chat)
                .map_or(0, |v| n(&v["replyMarkupMessage"]))
                != k.message
        {
            return;
        }
        let Some(button) = c["row"]
            .as_u64()
            .filter(|i| *i < 12)
            .and_then(|i| k.rows.get(i as usize))
            .and_then(|row| {
                c["column"]
                    .as_u64()
                    .filter(|i| *i < 8)
                    .and_then(|i| row.get(i as usize))
            })
        else {
            return;
        };
        if button["enabled"] != true || self.checking_bot_share() {
            return;
        }
        if button["kind"] == "webApp" {
            return;
        }
        if matches!(s(&button["kind"]), "contact" | "location") {
            self.begin_bot_share(c, button["kind"] == "location");
            return;
        }
        let text = s(&button["text"]).to_owned();
        self.clear_bot_share();
        self.send_keyboard_content(json!({"@type":"inputMessageText","text":{"@type":"formattedText","text":text,"entities":[]},"clear_draft":false}));
    }

    fn send_keyboard_content(&mut self, input: V) {
        let Some(k) = &self.reply_keyboard else {
            return;
        };
        if self.keyboard_sends.len() >= 64 {
            self.error(tr!(
                "Дождитесь отправки предыдущих ответов",
                "Wait for earlier replies to finish sending"
            ));
            return;
        }
        self.keyboard_send_serial += 1;
        let serial = self.keyboard_send_serial;
        let one_time = k.one_time;
        let message = k.message;
        let force_reply = k.force_reply;
        let mut req = json!({"@type":"sendMessage","chat_id":self.chat,"topic_id":self.topic_key(),
            "input_message_content":input,"@extra":["replyKeyboardSend",serial,self.chat,message]});
        if force_reply {
            req["reply_to"] = json!({"@type":"inputMessageReplyToMessage","message_id":message});
        }
        self.keyboard_sends.insert(
            (self.chat, message),
            Delivery {
                serial,
                one_time,
                local: 0,
                early: HashMap::new(),
            },
        );
        self.send(req);
    }

    // A queued reply can complete before sendMessage returns its temporary ID.
    // Track only IDs, never the text, phone number or location being sent.
    pub(super) fn reply_keyboard_update(&mut self, u: &V) {
        if self.keyboard_sends.is_empty() {
            return;
        }
        match ty(u) {
            "updateMessageSendSucceeded" | "updateMessageSendFailed" => {
                let chat = n(&u["message"]["chat_id"]);
                let old = n(&u["old_message_id"]);
                if old == 0 || ty(&u["message"]) != "message" {
                    return;
                }
                let ok = ty(u) == "updateMessageSendSucceeded";
                for (&key, d) in &mut self.keyboard_sends {
                    if key.0 != chat {
                        continue;
                    }
                    if d.local == old {
                        self.finish_keyboard_send(key, ok);
                        return;
                    }
                    if d.local == 0 && d.early.len() < 32 {
                        d.early.insert(old, ok);
                    }
                }
            }
            "updateMessageEdited" => {
                self.keyboard_sends
                    .remove(&(n(&u["chat_id"]), n(&u["message_id"])));
            }
            "updateChatReplyMarkup" => {
                self.keyboard_sends
                    .retain(|&(chat, _), _| chat != n(&u["chat_id"]));
            }
            "updateDeleteMessages" if u["from_cache"] != true => {
                let chat = n(&u["chat_id"]);
                for id in array(&u["message_ids"]).iter().map(n).filter(|v| *v != 0) {
                    self.keyboard_sends.remove(&(chat, id));
                    self.keyboard_sends
                        .retain(|&(room, _), d| room != chat || d.local != id);
                    for (&(room, _), d) in &mut self.keyboard_sends {
                        if room == chat && d.local == 0 && d.early.len() < 32 {
                            d.early.entry(id).or_insert(false);
                        }
                    }
                }
            }
            _ => {}
        }
    }

    fn reply_pending(&self) -> bool {
        self.reply_keyboard
            .as_ref()
            .is_some_and(|k| self.keyboard_sends.contains_key(&(self.chat, k.message)))
    }

    pub(super) fn reply_keyboard_sent(&mut self, u: &V) {
        let e = &u["@extra"];
        let key = (n(&e[2]), n(&e[3]));
        let Some(d) = self.keyboard_sends.get_mut(&key) else {
            return;
        };
        if e[1] != d.serial || d.local != 0 {
            return;
        }
        let accepted = ty(u) == "message" && n(&u["chat_id"]) == key.0;
        if accepted && ty(&u["sending_state"]) == "messageSendingStatePending" && n(&u["id"]) != 0 {
            // Persistent text keyboards can be used again as soon as the response is queued.
            if !d.one_time {
                self.keyboard_sends.remove(&key);
                return;
            }
            d.local = n(&u["id"]);
            if let Some(ok) = d.early.get(&d.local).copied() {
                self.finish_keyboard_send(key, ok);
            }
            return;
        }
        self.finish_keyboard_send(key, accepted && u["sending_state"].is_null());
    }

    fn finish_keyboard_send(&mut self, key: (i64, i64), ok: bool) {
        let Some(sent) = self.keyboard_sends.remove(&key) else {
            return;
        };
        let (chat, message) = key;
        if !ok {
            if chat == self.chat
                && self
                    .reply_keyboard
                    .as_ref()
                    .is_some_and(|k| k.message == message)
            {
                self.error(tr!(
                    "Не удалось отправить сообщение",
                    "Couldn't send message"
                ));
            }
            return;
        }
        if !sent.one_time {
            return;
        }
        self.hide_one_time_keyboard(chat, message);
    }

    fn hide_one_time_keyboard(&mut self, chat: i64, message: i64) {
        // The markup may have changed, or the user may have left since tapping.
        // TDLib removes only the markup owned by this exact message.
        self.send(json!({"@type":"deleteChatReplyMarkup","chat_id":chat,"message_id":message,"@extra":["quiet"]}));
        if self
            .chats
            .get(&chat)
            .is_some_and(|c| n(&c["replyMarkupMessage"]) == message)
        {
            if self.reply_hidden.len() >= 512 {
                self.reply_hidden
                    .retain(|id, _| self.chats.contains_key(id));
            }
            if self.reply_hidden.len() >= 512 {
                self.reply_hidden.clear();
            }
            self.reply_hidden.insert(chat, message);
            if self.chat == chat {
                self.reply_keyboard = None;
                self.dirty_history = true;
            }
        }
    }
}

#[cfg(test)]
mod bot_share_tests;

#[cfg(test)]
mod mini_tests;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn authoritative_keyboard_and_literal_action() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 7,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(7, json!({"replyMarkupMessage":42}));
        e.refresh_reply_keyboard();
        let extra = e.requests.last().unwrap()["@extra"].clone();
        e.reply_keyboard_response(
            &json!({"@type":"message","id":42,"chat_id":7,"@extra":extra,
            "reply_markup":{"@type":"replyMarkupShowKeyboard","one_time":true,"rows":[[
                {"text":"*literal*","type":{"@type":"keyboardButtonTypeText"}},
                {"text":"Phone","type":{"@type":"keyboardButtonTypeRequestPhoneNumber"}}
            ]]}}),
        );
        assert_eq!(e.reply_keyboard_snapshot()["rows"][0][1]["enabled"], false);
        e.reply_keyboard_press(
            &json!({"chat":7,"message":42,"generation":3,"revision":1,"row":0,"column":1}),
        );
        assert_eq!(e.requests.len(), 1);
        e.reply_keyboard_press(
            &json!({"chat":7,"message":42,"generation":3,"revision":1,"row":0,"column":0}),
        );
        assert_eq!(
            e.requests.last().unwrap()["input_message_content"]["text"]["text"],
            "*literal*"
        );
        let send_extra = e.requests.last().unwrap()["@extra"].clone();
        e.reply_keyboard_sent(&json!({"@type":"message","chat_id":7,"@extra":send_extra}));
        assert!(e.reply_keyboard_snapshot().is_null());
        assert_eq!(ty(e.requests.last().unwrap()), "deleteChatReplyMarkup");
        e.refresh_reply_keyboard();
        assert_eq!(e.requests.len(), 3);
    }
}
