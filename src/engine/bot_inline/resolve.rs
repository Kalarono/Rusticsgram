use super::send::forbidden;
use super::*;

fn valid_username(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 32
        && name.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
}

fn same_button(keyboard: &V, source: &V) -> bool {
    let (Some(row), Some(col)) = (source["row"].as_u64(), source["column"].as_u64()) else {
        return false;
    };
    let button = &source["button"];
    row < 16
        && col < 8
        && button["type"] == "inlineKeyboardButtonTypeSwitchInline"
        && button["value"].is_string()
        && keyboard[row as usize][col as usize] == *button
}

impl Session {
    pub(super) fn button_current(e: &Engine, source: &V) -> bool {
        let id = n(&source["id"]);
        id > 0
            && e.history.rows.get(&id).is_some_and(|row| {
                row["timed"] != true
                    && row["pending"] != true
                    && row["ephemeral"] != true
                    && row["spoiler"] != true
                    && same_button(&row["inlineKeyboard"], source)
            })
    }

    pub(super) fn new(e: &Engine, c: &V) -> Option<Self> {
        let session = c["session"].as_i64()?;
        if session <= 0
            || e.chat == 0
            || c["chat"] != e.chat
            || c["generation"] != e.generation
            || c["topic"] != e.topic_id()
            || (e.forum.is_some() && e.topic_id() == 0)
        {
            return None;
        }
        let flow = Self {
            owner: e.me,
            chat: e.chat,
            generation: e.generation,
            topic: e.topic_id(),
            destination_topic_id: 0,
            destination_name: e
                .topic_snapshot()
                .map(|t| s(&t["title"]).to_owned())
                .unwrap_or_default(),
            topic_choices: HashMap::new(),
            topic_offset: (0, 0, 0),
            topic_pages: 0,
            session,
            source: None,
            username: String::new(),
            bot: 0,
            needs_location: false,
            query: String::new(),
            target: e.chat,
            title: String::new(),
            kind: "",
            group: 0,
            elevated: false,
            permissions: None,
            group_update: None,
            recipient_update: None,
            recipient_privacy: None,
            target_forum: None,
            group_checked: false,
            offsets: Vec::new(),
            pages: Vec::new(),
            selection: None,
            step: Step::Resolve,
            ticket: 0,
            pending: 0,
            early: HashMap::new(),
        };
        flow.active(e).then_some(flow)
    }

    pub(super) fn start(&mut self, e: &mut Engine, c: &V) -> Checked {
        let Some(query) = c["query"].as_str().filter(|v| inline_query_text(v)) else {
            return Err(unavailable());
        };
        self.query = query.to_owned();
        if !c["source"].is_null() {
            if !c["username"].is_null() || !Self::button_current(e, &c["source"]) {
                return Err(unavailable());
            }
            self.source = Some(c["source"].clone());
        }
        let chosen = c["source"]["button"]["choose"] == true;
        if chosen {
            self.target = n(&c["target"]);
            if self.target != self.chat {
                self.destination_name.clear();
            }
        } else if !c["target"].is_null() || !c["targetTitle"].is_null() {
            return Err(unavailable());
        }
        let dest = e.forward_destination(self.target).ok_or_else(unavailable)?;
        self.title = s(&dest["title"]).to_owned();
        if self.title.trim().is_empty()
            || (chosen && c["targetTitle"] != self.title)
            || !self.current(e)
        {
            return Err(unavailable());
        }
        if self.source.is_some() {
            self.fetch_source(e);
        } else {
            let input = s(&c["username"]);
            let name = input.strip_prefix('@').unwrap_or(input);
            if !valid_username(name) {
                return Err(unavailable());
            }
            self.username = name.to_owned();
            self.request(
                e,
                Step::Resolve,
                json!({"@type":"searchPublicChat","username":name}),
            );
        }
        Ok(())
    }

    pub(super) fn fetch_source(&mut self, e: &mut Engine) {
        if let Some(source) = &self.source {
            self.request(
                e,
                Step::Source,
                json!({"@type":"getMessage","chat_id":self.chat,"message_id":source["id"]}),
            );
        } else {
            self.fetch_bot(e);
        }
    }

    fn fetch_bot(&mut self, e: &mut Engine) {
        self.request(e, Step::Bot, json!({"@type":"getUser","user_id":self.bot}));
    }

    fn source_sender(&self, e: &Engine, u: &V) -> Option<i64> {
        let source = self.source.as_ref()?;
        if ty(u) != "message"
            || n(&u["chat_id"]) != self.chat
            || u["id"] != source["id"]
            || !e.matches_topic(&u["topic_id"])
            || !u["sending_state"].is_null()
            || !u["scheduling_state"].is_null()
            || !u["ephemeral_content"].is_null()
            || !u["self_destruct_type"].is_null()
            || !u["forward_info"].is_null()
            || n(&u["sender_business_bot_user_id"]) != 0
            || u["content"]["has_spoiler"] == true
            || !same_button(&inline_keyboard(&u["reply_markup"]), source)
        {
            return None;
        }
        let via = n(&u["via_bot_user_id"]);
        let sender = if via > 0 {
            via
        } else if ty(&u["sender_id"]) == "messageSenderUser" {
            n(&u["sender_id"]["user_id"])
        } else {
            return None;
        };
        (sender > 0 && (self.bot == 0 || sender == self.bot)).then_some(sender)
    }

    pub(super) fn identify_bot(&mut self, u: &V) -> Checked {
        if ty(u) != "user"
            || n(&u["id"]) != self.bot
            || ty(&u["type"]) != "userTypeBot"
            || u["type"]["is_inline"] != true
        {
            return Err(tr!(
                "Это не бот с поддержкой поиска",
                "This bot does not support inline search"
            ));
        }
        let name = array(&u["usernames"]["active_usernames"])
            .iter()
            .map(s)
            .find(|v| {
                valid_username(v)
                    && (self.username.is_empty() || self.username.eq_ignore_ascii_case(v))
            });
        self.username = name.ok_or_else(unavailable)?.to_owned();
        self.needs_location = u["type"]["need_location"] == true;
        Ok(())
    }

    pub(super) fn review(&mut self, e: &mut Engine, kind: &'static str) -> Checked {
        if !self.elevated
            && kind != "channel"
            && !self.permissions.as_ref().is_some_and(|p| self.permits(p))
        {
            return Err(forbidden());
        }
        if let Some(source) = self
            .source
            .as_ref()
            .filter(|v| v["button"]["choose"] == true)
        {
            let allowed = &source["button"]["types"];
            let key = match kind {
                "user" | "self" => "allowUserChats",
                "bot" => "allowBotChats",
                "group" => "allowGroupChats",
                "channel" => "allowChannelChats",
                _ => return Err(unavailable()),
            };
            if allowed[key] != true {
                return Err(tr!(
                    "Бот не разрешает этот тип чата",
                    "This bot does not allow this type of chat"
                ));
            }
        }
        self.kind = kind;
        let mut event = self.event("review");
        event["needsLocation"] = json!(self.needs_location);
        e.events.push(event);
        self.step = Step::Review;
        Ok(())
    }

    pub(super) fn target_chat(&self, u: &V) -> bool {
        let sender = &u["message_sender_id"];
        ty(u) == "chat"
            && n(&u["id"]) == self.target
            && clip(s(&u["title"]), 128) == self.title
            && (u["view_as_topics"] != true
                || self.destination_topic() != 0
                || (self.target != self.chat
                    && ty(&u["type"]) == "chatTypeSupergroup"
                    && u["type"]["is_channel"] == false))
            && (sender.is_null()
                || (ty(sender) == "messageSenderUser" && n(&sender["user_id"]) == self.owner)
                || (ty(&u["type"]) == "chatTypeSupergroup"
                    && u["type"]["is_channel"] == true
                    && ty(sender) == "messageSenderChat"
                    && n(&sender["chat_id"]) == self.target))
    }

    fn target(&mut self, e: &mut Engine, u: &V) -> Checked {
        if !self.target_chat(u) {
            return Err(unavailable());
        }
        if self.permissions.is_none() {
            self.permissions = Some(u["permissions"].clone());
        }
        let kind = &u["type"];
        match ty(kind) {
            "chatTypePrivate"
                if self.target > 0
                    && n(&kind["user_id"]) == self.target
                    && self.destination_topic() == 0 =>
            {
                if !self.permissions.as_ref().is_some_and(|p| self.permits(p)) {
                    return Err(forbidden());
                }
                if self.target == self.owner {
                    return self.review(e, "self");
                }
                self.fetch_recipient(e);
                Ok(())
            }
            "chatTypeBasicGroup"
                if n(&kind["basic_group_id"]) > 0 && self.destination_topic() == 0 =>
            {
                self.kind = "group";
                self.group = -n(&kind["basic_group_id"]);
                if self.target == self.chat
                    && self.permissions.as_ref().is_some_and(|p| self.permits(p))
                {
                    self.review(e, "group")
                } else {
                    self.request(
                        e,
                        Step::TargetGroup,
                        json!({"@type":"getBasicGroup","basic_group_id":-self.group}),
                    );
                    Ok(())
                }
            }
            "chatTypeSupergroup"
                if n(&kind["supergroup_id"]) > 0 && kind["is_channel"].is_boolean() =>
            {
                self.kind = if kind["is_channel"] == true {
                    "channel"
                } else {
                    "group"
                };
                self.group = n(&kind["supergroup_id"]);
                if self.target == self.chat
                    && (self.kind == "channel"
                        || self.permissions.as_ref().is_some_and(|p| self.permits(p)))
                {
                    return self.review(e, self.kind);
                }
                self.request(
                    e,
                    Step::TargetGroup,
                    json!({"@type":"getSupergroup","supergroup_id":self.group}),
                );
                Ok(())
            }
            _ => Err(unavailable()),
        }
    }

    pub(super) fn recipient_privacy(u: &V) -> (bool, bool, bool) {
        (
            u["restricts_new_chats"] == true,
            u["is_contact"] == true,
            u["is_mutual_contact"] == true,
        )
    }

    pub(super) fn fetch_recipient(&mut self, e: &mut Engine) {
        self.recipient_update = None;
        self.request(
            e,
            Step::Recipient,
            json!({"@type":"getUser","user_id":self.target}),
        );
    }

    pub(super) fn resolve(&mut self, e: &mut Engine, u: &V) -> Checked {
        let latest = if self.step == Step::Recipient {
            self.recipient_update.take()
        } else {
            None
        };
        let u = latest.as_ref().unwrap_or(u);
        match self.step {
            Step::Resolve
                if ty(u) == "chat"
                    && ty(&u["type"]) == "chatTypePrivate"
                    && n(&u["id"]) > 0
                    && u["id"] == u["type"]["user_id"] =>
            {
                self.bot = n(&u["id"]);
                self.fetch_bot(e);
            }
            Step::Source => {
                self.bot = self.source_sender(e, u).ok_or_else(unavailable)?;
                self.fetch_bot(e);
            }
            Step::Bot => {
                self.identify_bot(u)?;
                if self.selection.is_some() {
                    self.check_permission(e);
                } else {
                    self.request(
                        e,
                        Step::Target,
                        json!({"@type":"getChat","chat_id":self.target}),
                    );
                }
            }
            Step::Target => return self.target(e, u),
            Step::TargetGroup => return self.target_group(e, u),
            Step::Recipient if ty(u) == "user" && n(&u["id"]) == self.target => {
                let kind = match ty(&u["type"]) {
                    "userTypeRegular" => "user",
                    "userTypeBot" => "bot",
                    _ => return Err(unavailable()),
                };
                if n(&u["paid_message_star_count"]) != 0
                    || (self.selection.is_some() && kind != self.kind)
                {
                    return Err(forbidden());
                }
                self.kind = kind;
                self.recipient_privacy = Some(Self::recipient_privacy(u));
                let step = if self.selection.is_some() {
                    Step::Permission
                } else {
                    Step::RecipientPermission
                };
                self.request(e, step, json!({"@type":"canSendMessageToUser","user_id":self.target,"only_local":false}));
            }
            Step::RecipientPermission if ty(u) == "canSendMessageToUserResultOk" => {
                return self.review(e, self.kind);
            }
            _ => return Err(unavailable()),
        }
        Ok(())
    }
}
