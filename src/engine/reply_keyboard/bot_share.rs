use super::*;

// Never store an account's phone or a chosen location in a chat snapshot or TDLib @extra.
pub(in crate::engine) struct BotShare {
    token: u64,
    chat: i64,
    owner: i64,
    generation: u64,
    revision: u64,
    message: i64,
    row: usize,
    column: usize,
    location: bool,
    step: &'static str,
    content: V,
}

impl BotShare {
    fn current(&self, e: &Engine) -> bool {
        e.generation == self.generation
            && e.reply_serial == self.revision
            && e.me == self.owner
            && e.chat == self.chat
            && !e.reply_pending()
            && e.can_share_with_bot()
            && e.chats
                .get(&self.chat)
                .is_some_and(|c| n(&c["replyMarkupMessage"]) == self.message)
            && e.reply_keyboard
                .as_ref()
                .is_some_and(|k| k.message == self.message && k.topic.is_null())
    }

    fn matches(&self, c: &V) -> bool {
        c["chat"] == self.chat
            && c["generation"] == self.generation
            && c["revision"] == self.revision
            && c["message"] == self.message
            && c["kind"] == self.kind()
    }

    fn kind(&self) -> &'static str {
        if self.location {
            "location"
        } else {
            "contact"
        }
    }
}

impl Engine {
    pub(super) fn private_bot_sender(&self, m: &V) -> bool {
        self.chat > 0
            && self.chat != self.me
            && self.chats.get(&self.chat).is_some_and(|c| {
                n(&c["user"]) == self.chat && n(&c["secret"]) == 0 && c["channel"] != true
            })
            && self.user_bot(self.chat) != Some(false)
            && ty(&m["sender_id"]) == "messageSenderUser"
            && n(&m["sender_id"]["user_id"]) == self.chat
            && m["is_outgoing"] == false
            && n(&m["via_bot_user_id"]) == 0
            && n(&m["sender_business_bot_user_id"]) == 0
            && m["forward_info"].is_null()
            && m["topic_id"].is_null()
            && m["scheduling_state"].is_null()
            && m["self_destruct_type"].is_null()
            && m["ephemeral_content"].is_null()
    }

    pub(super) fn keyboard_rows(&self, m: &V) -> Vec<Vec<V>> {
        let private = self.private_bot_sender(m);
        array(&m["reply_markup"]["rows"])
            .iter()
            .take(12)
            .map(|row| {
                array(row)
                    .iter()
                    .take(8)
                    .map(|button| {
                        let text = s(&button["text"]);
                        let kind = match ty(&button["type"]) {
                            "keyboardButtonTypeText" => "text",
                            "keyboardButtonTypeRequestPhoneNumber" if private => "contact",
                            "keyboardButtonTypeRequestLocation" if private => "location",
                            "keyboardButtonTypeWebApp"
                                if private
                                    && bot_web_app_host(s(&button["type"]["url"])).is_some() =>
                            {
                                "webApp"
                            }
                            _ => "",
                        };
                        let mut view = json!({"text":clip(text,128),"kind":kind,
                    "enabled":!kind.is_empty() && !text.is_empty() && text.chars().count()<=128});
                        if kind == "webApp" {
                            view["value"] = button["type"]["url"].clone();
                        }
                        view
                    })
                    .collect()
            })
            .filter(|row: &Vec<V>| !row.is_empty())
            .collect()
    }

    pub(super) fn can_share_with_bot(&self) -> bool {
        self.me > 0
            && self.chat > 0
            && self.me != self.chat
            && self.foreground
            && self.auth == "Ready"
            && self.forum.is_none()
            && !self.checking_forum
            && self.comments.is_none()
            && self.user_bot(self.chat) == Some(true)
            && self.composer_chat().is_some_and(|c| {
                n(&c["user"]) == self.chat
                    && n(&c["secret"]) == 0
                    && c["channel"] != true
                    && c["write"] == true
                    && c["mediaOnly"].is_null()
            })
    }

    pub(in crate::engine) fn clear_bot_share(&mut self) {
        self.bot_share = None;
        self.events.retain(|e| e["event"] != "botShare");
    }

    pub(super) fn checking_bot_share(&self) -> bool {
        self.bot_share
            .as_ref()
            .is_some_and(|r| matches!(r.step, "chat" | "permission" | "message"))
    }

    pub(super) fn begin_bot_share(&mut self, c: &V, location: bool) {
        if !self.can_share_with_bot() {
            return;
        }
        self.clear_bot_share();
        self.bot_share_serial += 1;
        let r = BotShare {
            token: self.bot_share_serial,
            chat: self.chat,
            owner: self.me,
            generation: self.generation,
            revision: self.reply_serial,
            message: n(&c["message"]),
            row: n(&c["row"]) as usize,
            column: n(&c["column"]) as usize,
            location,
            step: "bot",
            content: V::Null,
        };
        self.bot_share_check(r, "bot", json!({"@type":"getUser","user_id":self.chat}));
    }

    fn bot_share_check(&mut self, mut r: BotShare, step: &'static str, mut request: V) {
        r.step = step;
        request["@extra"] = json!(["botShare", r.token, step]);
        self.bot_share = Some(r);
        self.send(request);
    }

    fn bot_share_prompt(&mut self, mut r: BotShare) {
        let mut event = json!({"event":"botShare","chat":r.chat,"bot":r.chat,
            "token":r.token,"generation":r.generation,"message":r.message,"revision":r.revision,
            "row":r.row,"column":r.column,"kind":r.kind()});
        if !r.location {
            let contact = &r.content["contact"];
            event["phone"] = contact["phone_number"].clone();
            event["firstName"] = contact["first_name"].clone();
            event["lastName"] = contact["last_name"].clone();
        }
        self.events.push(event);
        r.step = "confirm";
        self.bot_share = Some(r);
    }

    pub(in crate::engine) fn bot_share_command(&mut self, c: &V) {
        let Some(mut r) = self
            .bot_share
            .take_if(|r| c["token"] == r.token && r.step == "confirm")
        else {
            return;
        };
        self.clear_bot_share();
        if c["cmd"] == "botShareCancel" || !r.current(self) || !r.matches(c) {
            return;
        }
        if r.location {
            let Some((lat, lon)) = cards::coordinates(c) else {
                return;
            };
            let accuracy = if c["accuracy"].is_null() {
                0.0
            } else {
                let Some(radius) = c["accuracy"]
                    .as_f64()
                    .filter(|v| (0.0..=1500.0).contains(v))
                else {
                    return;
                };
                radius
            };
            r.content = json!({"@type":"inputMessageLocation","location":{"@type":"location",
                "latitude":lat,"longitude":lon,"horizontal_accuracy":accuracy}});
        }
        self.bot_share_check(r, "chat", json!({"@type":"getChat","chat_id":self.chat}));
    }

    fn bot_share_error(&mut self) {
        self.error(tr!(
            "Не удалось выполнить запрос бота. Ничего не отправлено.",
            "Couldn't complete this bot request. Nothing was sent."
        ));
    }

    pub(in crate::engine) fn bot_share_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        let Some(mut r) = self
            .bot_share
            .take_if(|r| r.step != "confirm" && extra[1] == r.token && extra[2] == r.step)
        else {
            return;
        };
        if !r.current(self) {
            return;
        }
        match r.step {
            "bot"
                if ty(u) == "user"
                    && n(&u["id"]) == r.chat
                    && ty(&u["type"]) == "userTypeBot"
                    && n(&u["paid_message_star_count"]) == 0 =>
            {
                if r.location {
                    self.bot_share_prompt(r)
                } else {
                    self.bot_share_check(r, "me", json!({"@type":"getMe"}));
                }
            }
            "me" if ty(u) == "user" && n(&u["id"]) == r.owner => {
                let Some(number) = cards::phone(&u["phone_number"]) else {
                    return self.bot_share_error();
                };
                let first = cards::label(&u["first_name"], 64);
                if first.is_empty() {
                    return self.bot_share_error();
                }
                let phone = format!("+{}", number.trim_start_matches('+'));
                r.content = json!({"@type":"inputMessageContact","contact":{"@type":"contact","user_id":r.owner,
                    "first_name":first,"last_name":cards::label(&u["last_name"],64),"phone_number":phone,"vcard":""}});
                self.bot_share_prompt(r);
            }
            "chat"
                if ty(u) == "chat"
                    && n(&u["id"]) == r.chat
                    && ty(&u["type"]) == "chatTypePrivate"
                    && n(&u["type"]["user_id"]) == r.chat
                    && n(&u["reply_markup_message_id"]) == r.message
                    && u["permissions"]["can_send_basic_messages"] == true =>
            {
                self.bot_share_check(
                    r,
                    "permission",
                    json!({"@type":"canSendMessageToUser","user_id":self.chat,"only_local":false}),
                );
            }
            "permission" if ty(u) == "canSendMessageToUserResultOk" => {
                let message = r.message;
                self.bot_share_check(
                    r,
                    "message",
                    json!({"@type":"getMessage","chat_id":self.chat,"message_id":message}),
                );
            }
            "message"
                if ty(u) == "message"
                    && n(&u["id"]) == r.message
                    && n(&u["chat_id"]) == r.chat
                    && self.private_bot_sender(u)
                    && ty(&u["reply_markup"]) == "replyMarkupShowKeyboard"
                    && self.reply_keyboard.as_ref().is_some_and(|k| {
                        self.keyboard_rows(u) == k.rows
                            && (u["reply_markup"]["force_reply"] == true) == k.force_reply
                            && (u["reply_markup"]["one_time"] == true) == k.one_time
                    }) =>
            {
                self.send_keyboard_content(r.content);
            }
            _ => self.bot_share_error(),
        }
    }
}
