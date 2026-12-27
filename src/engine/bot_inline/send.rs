use super::*;

pub(super) fn forbidden() -> &'static str {
    tr!(
        "Проверьте права на отправку. Платные сообщения не поддерживаются.",
        "Check your sending permissions. Paid messages are not supported."
    )
}

fn draft() -> &'static str {
    tr!(
        "В чате есть облачный черновик. Завершите его и повторите поиск.",
        "There is a cloud draft in this chat. Finish it before searching again."
    )
}

fn failed() -> &'static str {
    tr!(
        "Результат не отправлен. Проверьте чат перед повтором.",
        "Could not confirm delivery. Check the chat before retrying."
    )
}

impl Session {
    pub(super) fn select(&mut self, e: &mut Engine, c: &V) -> Checked {
        let item = c["page"]
            .as_u64()
            .and_then(|i| i.checked_sub(1))
            .and_then(|i| usize::try_from(i).ok())
            .and_then(|i| self.pages.get_mut(i))
            .and_then(|p| {
                c["index"]
                    .as_u64()
                    .and_then(|i| usize::try_from(i).ok())
                    .filter(|&i| i < p.len())
                    .map(|i| p.swap_remove(i))
            })
            .ok_or_else(unavailable)?;
        if item.target != self.target
            || item.topic != self.destination_topic()
            || item.topic_name != self.destination_name
        {
            return Err(unavailable());
        }
        self.selection = Some(item);
        self.pages.clear();
        self.offsets.clear();
        self.fetch_source(e);
        Ok(())
    }

    pub(super) fn destination_topic(&self) -> i64 {
        if self.chat == self.target {
            self.topic
        } else {
            self.destination_topic_id
        }
    }

    pub(super) fn check_permission(&mut self, e: &mut Engine) {
        if self.group > 0 {
            self.request(
                e,
                Step::Group,
                json!({"@type":"getSupergroup","supergroup_id":self.group}),
            );
        } else if self.group < 0 {
            self.request(
                e,
                Step::Group,
                json!({"@type":"getBasicGroup","basic_group_id":-self.group}),
            );
        } else if self.target == self.owner {
            self.last_check(e);
        } else {
            self.fetch_recipient(e);
        }
    }

    fn last_check(&mut self, e: &mut Engine) {
        self.request(
            e,
            Step::FinalChat,
            json!({"@type":"getChat","chat_id":self.target}),
        );
    }

    pub(super) fn permits(&self, p: &V) -> bool {
        p["can_send_other_messages"] == true
            && self
                .selection
                .as_ref()
                .is_none_or(|item| item.permission.is_none_or(|key| p[key] == true))
    }

    // An unsolicited update can supersede an earlier getChat/getUser reply
    // while Android is showing a result or TDLib is checking the destination.
    fn apply_change(&mut self, u: &V) -> Checked {
        let target = n(&u["chat_id"]) == self.target;
        let user = &u["user"];
        let info = &u["info"];
        if ty(u) == "updateChatTitle" && target && clip(s(&u["title"]), 128) != self.title {
            return Err(unavailable());
        }
        if ty(u) == "updateUser"
            && self.bot != 0
            && n(&user["id"]) == self.bot
            && !self.username.is_empty()
        {
            self.identify_bot(user)?;
        }
        if ty(u) == "updateForumTopicInfo"
            && self.destination_topic() != 0
            && n(&info["chat_id"]) == self.target
            && n(&info["forum_topic_id"]) == self.destination_topic()
            && (info["is_closed"] == true
                || info["is_hidden"] == true
                || info["name"]
                    .as_str()
                    .is_some_and(|name| name != self.destination_name))
        {
            return Err(forbidden());
        }
        if self.target != self.chat
            && self.destination_topic_id > 0
            && ty(u) == "updateForumTopic"
            && target
            && n(&u["forum_topic_id"]) == self.destination_topic_id
            && !u["draft_message"].is_null()
        {
            return Err(draft());
        }
        match ty(u) {
            "updateChatPermissions" if target => {
                self.permissions = Some(u["permissions"].clone());
                if !self.elevated
                    && !self.kind.is_empty()
                    && self.kind != "channel"
                    && !self.permits(&u["permissions"])
                    && (self.group_checked || self.group == 0 || self.target == self.chat)
                {
                    return Err(forbidden());
                }
                Ok(())
            }
            "updateChatDraftMessage" | "updateForumTopic"
                if target
                    && (ty(u) == "updateChatDraftMessage"
                        || n(&u["forum_topic_id"]) == self.destination_topic())
                    && !u["draft_message"].is_null() =>
            {
                Err(draft())
            }
            "updateChatMessageSender" if target => Err(unavailable()),
            "updateUserFullInfo"
                if n(&u["user_id"]) == self.target
                    && n(&u["user_full_info"]["outgoing_paid_message_star_count"]) != 0 =>
            {
                Err(forbidden())
            }
            "updateUser" if n(&user["id"]) == self.target && self.target != self.owner => {
                let valid_type = match self.kind {
                    "user" => ty(&user["type"]) == "userTypeRegular",
                    "bot" => ty(&user["type"]) == "userTypeBot",
                    "" => matches!(ty(&user["type"]), "userTypeRegular" | "userTypeBot"),
                    _ => false,
                };
                if n(&user["paid_message_star_count"]) != 0 || !valid_type {
                    return Err(forbidden());
                }
                let privacy = Self::recipient_privacy(user);
                if self
                    .recipient_privacy
                    .is_some_and(|previous| (previous.0 || privacy.0) && previous != privacy)
                {
                    return Err(forbidden());
                }
                self.recipient_update = Some(user.clone());
                Ok(())
            }
            "updateBasicGroup" | "updateSupergroup" if self.group != 0 => {
                let g = if ty(u) == "updateSupergroup" {
                    &u["supergroup"]
                } else {
                    &u["basic_group"]
                };
                let correct_type = (self.group > 0) == (ty(u) == "updateSupergroup");
                if correct_type && n(&g["id"]) == self.group.abs() {
                    if self
                        .target_forum
                        .is_some_and(|forum| g["is_forum"] != forum)
                    {
                        return Err(forbidden());
                    }
                    self.membership(g, self.target != self.chat && self.destination_topic() == 0)?;
                    if !self.elevated && !self.permissions.as_ref().is_some_and(|p| self.permits(p))
                    {
                        return Err(forbidden());
                    }
                    self.group_update = Some(g.clone());
                }
                Ok(())
            }
            _ => Ok(()),
        }
    }

    pub(super) fn membership(&mut self, u: &V, allow_unselected_forum: bool) -> Checked {
        self.elevated = false;
        let channel = self.kind == "channel";
        if self.group > 0 {
            if ty(u) != "supergroup"
                || n(&u["id"]) != self.group
                || u["is_channel"] != channel
                || u["is_direct_messages_group"] == true
                || n(&u["paid_message_star_count"]) != 0
                || (!allow_unselected_forum
                    && (u["is_forum"] == true) != (self.destination_topic() != 0))
                || (allow_unselected_forum && !u["is_forum"].is_boolean())
            {
                return Err(forbidden());
            }
        } else if ty(u) != "basicGroup"
            || n(&u["id"]) != -self.group
            || u["is_active"] != true
            || n(&u["upgraded_to_supergroup_id"]) != 0
        {
            return Err(forbidden());
        }
        let status = &u["status"];
        match ty(status) {
            "chatMemberStatusCreator" if status["is_member"] == true => self.elevated = true,
            "chatMemberStatusAdministrator"
                if !channel || status["rights"]["can_post_messages"] == true =>
            {
                self.elevated = true
            }
            "chatMemberStatusMember" if !channel && u["is_broadcast_group"] != true => {}
            "chatMemberStatusRestricted"
                if !channel
                    && u["is_broadcast_group"] != true
                    && status["is_member"] == true
                    && self.permits(&status["permissions"]) => {}
            _ => return Err(forbidden()),
        }
        self.group_checked = true;
        Ok(())
    }

    fn chat_check(&mut self, e: &mut Engine, u: &V) -> Checked {
        let kind = &u["type"];
        if !self.target_chat(u)
            || !match ty(kind) {
                "chatTypePrivate" => self.group == 0 && n(&kind["user_id"]) == self.target,
                "chatTypeBasicGroup" => self.group < 0 && n(&kind["basic_group_id"]) == -self.group,
                "chatTypeSupergroup" => {
                    self.group > 0
                        && n(&kind["supergroup_id"]) == self.group
                        && kind["is_channel"] == (self.kind == "channel")
                }
                _ => false,
            }
        {
            return Err(unavailable());
        }
        if !self.elevated && !self.permits(&u["permissions"]) {
            return Err(forbidden());
        }
        // sendInlineQueryResultMessage clears the destination draft unconditionally.
        if !u["draft_message"].is_null() {
            return Err(draft());
        }
        let topic = self.destination_topic();
        if topic != 0 {
            self.request(
                e,
                Step::Topic,
                json!({"@type":"getForumTopic","chat_id":self.target,"forum_topic_id":topic}),
            );
            return Ok(());
        }
        self.send(e)
    }

    fn send(&mut self, e: &mut Engine) -> Checked {
        let item = self.selection.as_ref().ok_or_else(unavailable)?;
        if item.target != self.target
            || item.topic != self.destination_topic()
            || item.topic_name != self.destination_name
        {
            return Err(unavailable());
        }
        let topic = if self.destination_topic() != 0 {
            json!({"@type":"messageTopicForum","forum_topic_id":self.destination_topic()})
        } else {
            V::Null
        };
        self.request(e,Step::Send,json!({"@type":"sendInlineQueryResultMessage","chat_id":self.target,
            "topic_id":topic,"reply_to":null,"options":{"@type":"messageSendOptions","paid_message_star_count":0},
            "query_id":item.query.to_string(),"result_id":item.result,"hide_via_bot":false}));
        Ok(())
    }

    pub(super) fn send_response(&mut self, e: &mut Engine, u: &V) -> Checked {
        match self.step {
            Step::Permission if ty(u) == "canSendMessageToUserResultOk" => self.last_check(e),
            Step::Group => {
                let latest = self.group_update.take();
                self.membership(latest.as_ref().unwrap_or(u), false)?;
                self.last_check(e);
            }
            Step::FinalChat => return self.chat_check(e, u),
            Step::Topic => {
                let info = &u["info"];
                if ty(u) != "forumTopic"
                    || n(&info["chat_id"]) != self.target
                    || n(&info["forum_topic_id"]) != self.destination_topic()
                    || info["is_closed"] == true
                    || info["is_hidden"] == true
                    || (self.target != self.chat && info["name"] != self.destination_name)
                    || info["name"]
                        .as_str()
                        .is_some_and(|name| name != self.destination_name)
                {
                    return Err(forbidden());
                }
                if !u["draft_message"].is_null() {
                    return Err(draft());
                }
                return self.send(e);
            }
            Step::Send => {
                if ty(u) != "message" || n(&u["chat_id"]) != self.target || n(&u["id"]) == 0 {
                    return Err(failed());
                }
                if u["sending_state"].is_null() {
                    self.finish(e, Ok(()));
                } else if ty(&u["sending_state"]) == "messageSendingStatePending" {
                    self.pending = n(&u["id"]);
                    self.step = Step::Delivery;
                    if let Some(ok) = self.early.remove(&self.pending) {
                        self.finish(e, if ok { Ok(()) } else { Err(failed()) });
                    }
                } else {
                    return Err(failed());
                }
            }
            _ => return Err(forbidden()),
        }
        Ok(())
    }
}

impl Engine {
    pub(in crate::engine) fn bot_inline_update(&mut self, u: &V) {
        let Some(mut f) = self.bot_inline.take() else {
            return;
        };
        let m = &u["message"];
        let old = n(&u["old_message_id"]);
        match ty(u) {
            "updateMessageSendSucceeded" | "updateMessageSendFailed"
                if ty(m) == "message" && n(&m["chat_id"]) == f.target && old != 0 =>
            {
                let ok = ty(u) == "updateMessageSendSucceeded";
                if f.step == Step::Delivery && f.pending == old {
                    f.finish(self, if ok { Ok(()) } else { Err(failed()) });
                } else if f.step == Step::Send && f.early.len() < 32 {
                    f.early.insert(old, ok);
                }
            }
            "updateDeleteMessages" if n(&u["chat_id"]) == f.target && u["from_cache"] != true => {
                for id in array(&u["message_ids"]).iter().map(n).filter(|v| *v != 0) {
                    if f.step == Step::Delivery && f.pending == id {
                        f.finish(self, Err(failed()));
                        break;
                    }
                    if f.step == Step::Send && f.early.len() < 32 {
                        f.early.entry(id).or_insert(false);
                    }
                }
            }
            _ if !matches!(f.step, Step::Send | Step::Delivery | Step::Finished) => {
                if let Err(message) = f.apply_change(u) {
                    f.finish(self, Err(message));
                }
            }
            _ => {}
        }
        self.bot_inline = Some(f);
    }
}
