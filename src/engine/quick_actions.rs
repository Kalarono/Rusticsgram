use super::*;

#[derive(Default)]
pub(super) struct QuickActions {
    pub(super) enabled: bool,
    serial: i64,
    tickets: HashMap<i64, Target>,
    // TDLib sends both group objects before the first chat that references them.
    // Remember only manager roles, solely to decide whether to offer Reply.
    managers: std::collections::HashSet<(bool, i64)>,
}

impl QuickActions {
    pub(super) fn new(enabled: bool) -> Self {
        Self {
            enabled,
            ..Default::default()
        }
    }
}

struct Target {
    group: i64,
    ticket: i64,
    owner: i64,
    notification: i64,
    chat: i64,
    message: i64,
    topic: V,
    title: String,
    waiting: &'static str,
    reply: Option<String>,
    pending_id: i64,
    early: Vec<(i64, bool)>,
    started: Option<std::time::Instant>,
}

fn visible(m: &V, chat: i64) -> bool {
    ty(m) == "message"
        && n(&m["chat_id"]) == chat
        && n(&m["id"]) > 0
        && m["is_outgoing"] == false
        && m["can_be_saved"] == true
        && m["self_destruct_type"].is_null()
        && m["ephemeral_content"].is_null()
        && m["restriction_info"].is_null()
        && m["scheduling_state"].is_null()
        && m["auto_delete_in"].as_f64().unwrap_or_default() <= 0.0
        && m["self_destruct_in"].as_f64().unwrap_or_default() <= 0.0
        && m["sending_state"].is_null()
        && matches!(ty(&m["topic_id"]), "" | "messageTopicForum")
}

impl Engine {
    pub(super) fn clear_quick_actions(&mut self) {
        self.quick.tickets.clear();
    }

    pub(super) fn quick_target(&mut self, u: &V, alert: &mut V) {
        let group = n(&u["notification_group_id"]);
        let removed = array(&u["removed_notification_ids"]);
        let added = array(&u["added_notifications"]);
        // A notification can be replaced while its earlier reply is still being
        // checked. Only replace idle targets; accepted commands own their ticket.
        let mut previous = self
            .quick
            .tickets
            .values()
            .find(|t| t.group == group && t.waiting.is_empty())
            .map(|t| (t.ticket, t.notification));
        if let Some((ticket, id)) = previous {
            if n(&u["total_count"]) <= 0 || removed.iter().any(|r| n(r) == id) {
                self.quick.tickets.remove(&ticket);
                alert["revoke"] = json!(true);
                previous = None;
            }
        }
        let Some(latest) = added.last() else { return };
        let notification = n(&latest["id"]);
        if let Some((ticket, id)) = previous {
            if id != notification {
                self.quick.tickets.remove(&ticket);
            }
        }
        let kind = &latest["type"];
        let chat = n(&u["chat_id"]);
        let m = &kind["message"];
        if !self.quick.enabled
            || self.auth != "Ready"
            || self.me <= 0
            || group <= 0
            || notification <= 0
            || ty(&u["type"]) == "notificationGroupTypeSecretChat"
            || ty(kind) != "notificationTypeNewMessage"
            || kind["show_preview"] != true
            || n(&u["total_count"]) <= 0
            || !visible(m, chat)
        {
            if self
                .quick
                .tickets
                .values()
                .any(|t| t.group == group && t.notification == notification)
            {
                self.revoke_quick(|t| t.group == group && t.notification == notification);
                alert["revoke"] = json!(true);
            }
            return;
        }
        let Some(row) = self.chats.get(&chat) else {
            return;
        };
        let title = s(&row["title"]).trim();
        if title.is_empty() || n(&row["secret"]) != 0 || row["protected"] == true {
            return;
        }
        if self
            .quick
            .tickets
            .values()
            .any(|t| t.group == group && t.notification == notification)
        {
            return;
        }
        let idle = self.quick.tickets.values().filter(|t| t.waiting.is_empty());
        if idle.clone().count() >= 8 {
            if let Some(old) = idle.map(|t| t.ticket).min() {
                self.quick.tickets.remove(&old);
            }
        }
        self.quick.serial = self.quick.serial.wrapping_add(1).max(1);
        let ticket = self.quick.serial;
        let manager = self.quick.managers.contains(&(true, n(&row["supergroup"])))
            || self
                .quick
                .managers
                .contains(&(false, n(&row["basicGroup"])));
        alert["target"] = json!({"ticket":ticket, "title":title,
            "reply":(row["write"]==true || manager) && row["channel"]!=true});
        self.quick.tickets.insert(
            ticket,
            Target {
                group,
                ticket,
                owner: self.me,
                notification,
                chat,
                message: n(&m["id"]),
                topic: m["topic_id"].clone(),
                title: title.to_owned(),
                waiting: "",
                reply: None,
                pending_id: 0,
                early: Vec::new(),
                started: None,
            },
        );
    }
}

impl QuickActions {
    pub(super) fn busy(&self) -> bool {
        self.tickets
            .values()
            .any(|target| !target.waiting.is_empty())
    }
}

impl Engine {
    fn quick_current(&self, group: i64, ticket: i64) -> bool {
        self.alerts
            && self.quick.enabled
            && !self.foreground
            && self.auth == "Ready"
            && self.me > 0
            && self
                .quick
                .tickets
                .get(&ticket)
                .is_some_and(|t| t.group == group && t.owner == self.me)
    }

    fn quick_request(&mut self, ticket: i64, stage: &'static str, mut request: V) {
        let t = self.quick.tickets.get_mut(&ticket).unwrap();
        t.waiting = stage;
        request["@extra"] = json!(["quickAction", t.group, ticket, stage]);
        self.send(request);
    }

    fn quick_done(&mut self, group: i64, ticket: i64, ok: bool) {
        if self
            .quick
            .tickets
            .get(&ticket)
            .is_some_and(|t| t.group == group)
        {
            self.quick.tickets.remove(&ticket);
        }
        self.events
            .push(json!({"event":"quickResult","group":group,"ticket":ticket,"ok":ok}));
    }

    pub(super) fn quick_action(&mut self, c: &V) {
        let group = n(&c["group"]);
        let ticket = n(&c["ticket"]);
        if !self.quick_current(group, ticket) {
            self.quick_done(group, ticket, false);
            return;
        }
        let target = &self.quick.tickets[&ticket];
        if !target.waiting.is_empty() {
            return;
        }
        if self
            .quick
            .tickets
            .values()
            .filter(|t| !t.waiting.is_empty())
            .count()
            >= 8
        {
            self.quick_done(group, ticket, false);
            return;
        }
        let text = s(&c["value"]);
        let reply = c["action"] == "reply";
        if !(c["action"] == "read"
            || (reply
                && !text.trim().is_empty()
                && !text.contains('\0')
                && text.encode_utf16().count() <= 4096))
        {
            self.quick_done(group, ticket, false);
            return;
        }
        let chat = target.chat;
        self.quick.tickets.get_mut(&ticket).unwrap().started = Some(std::time::Instant::now());
        if reply {
            self.quick.tickets.get_mut(&ticket).unwrap().reply = Some(text.to_owned());
        }
        self.resume_network();
        self.quick_request(ticket, "chat", json!({"@type":"getChat","chat_id":chat}));
    }

    pub(super) fn quick_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        if extra[0] != "quickAction" {
            return false;
        }
        self.guard_quick_actions();
        let (group, ticket, stage) = (n(&extra[1]), n(&extra[2]), s(&extra[3]));
        if !self.quick_current(group, ticket) {
            if self
                .quick
                .tickets
                .get(&ticket)
                .is_some_and(|t| t.group == group)
            {
                self.quick_done(group, ticket, false);
            }
            return true;
        }
        let t = &self.quick.tickets[&ticket];
        if t.waiting != stage || stage.is_empty() {
            return true;
        }
        let (chat, id) = (t.chat, t.message);
        match stage {
            "chat"
                if ty(u) == "chat"
                    && n(&u["id"]) == chat
                    && clip(s(&u["title"]), 128).trim() == t.title
                    && matches!(
                        ty(&u["type"]),
                        "chatTypePrivate" | "chatTypeSupergroup" | "chatTypeBasicGroup"
                    )
                    && u["has_protected_content"] != true
                    && n(&u["last_read_inbox_message_id"]) < id
                    && (t.reply.is_none()
                        || (u["type"]["is_channel"] != true
                            && (ty(&u["type"]) != "chatTypePrivate"
                                || u["permissions"]["can_send_basic_messages"] == true)
                            && n(&u["paid_message_star_count"]) == 0)) =>
            {
                if ty(&u["type"]) == "chatTypePrivate" {
                    if n(&u["type"]["user_id"]) != chat || !t.topic.is_null() {
                        self.quick_done(group, ticket, false);
                    } else {
                        self.quick_request(
                            ticket,
                            "message",
                            json!({"@type":"getMessage","chat_id":chat,"message_id":id}),
                        );
                    }
                } else {
                    self.quick_request(
                        ticket,
                        if t.reply.is_some() && u["permissions"]["can_send_basic_messages"] != true
                        {
                            "manager"
                        } else {
                            "member"
                        },
                        json!({"@type":"getChatMember","chat_id":chat,
                        "member_id":{"@type":"messageSenderUser","user_id":self.me}}),
                    );
                }
            }
            "member" | "manager"
                if ty(u) == "chatMember"
                    && ty(&u["member_id"]) == "messageSenderUser"
                    && n(&u["member_id"]["user_id"]) == t.owner
                    && match ty(&u["status"]) {
                        "chatMemberStatusAdministrator" => true,
                        "chatMemberStatusMember" => stage == "member",
                        "chatMemberStatusCreator" => u["status"]["is_member"] == true,
                        "chatMemberStatusRestricted" => {
                            stage == "member"
                                && u["status"]["is_member"] == true
                                && (t.reply.is_none()
                                    || u["status"]["permissions"]["can_send_basic_messages"]
                                        == true)
                        }
                        _ => false,
                    } =>
            {
                self.quick_request(
                    ticket,
                    "message",
                    json!({"@type":"getMessage","chat_id":chat,"message_id":id}),
                )
            }
            "message" if visible(u, chat) && n(&u["id"]) == id && u["topic_id"] == t.topic => {
                if t.reply.is_some() {
                    self.quick_request(
                        ticket,
                        "properties",
                        json!({"@type":"getMessageProperties",
                        "chat_id":chat,"message_id":id}),
                    );
                } else {
                    self.quick_request(ticket,"read",json!({"@type":"viewMessages","chat_id":chat,
                        "message_ids":[id],"source":{"@type":"messageSourceNotification"},"force_read":true}));
                }
            }
            "properties"
                if ty(u) == "messageProperties"
                    && u["can_be_replied"] == true
                    && u["has_protected_content_by_other_user"] != true
                    && u["has_protected_content_by_current_user"] != true =>
            {
                let t = self.quick.tickets.get_mut(&ticket).unwrap();
                let request = json!({"@type":"sendMessage","chat_id":chat,"topic_id":t.topic,
                   "reply_to":{"@type":"inputMessageReplyToMessage","message_id":id},
                   "input_message_content":{"@type":"inputMessageText","clear_draft":false,
                       "link_preview_options":{"@type":"linkPreviewOptions","is_disabled":true},
                       "text":{"@type":"formattedText","text":t.reply.take(),"entities":[]}}});
                self.quick_request(ticket, "send", request);
            }
            "send" if ty(u) == "message" && n(&u["chat_id"]) == chat && n(&u["id"]) != 0 => {
                if ty(&u["sending_state"]) == "messageSendingStatePending" {
                    let t = self.quick.tickets.get_mut(&ticket).unwrap();
                    t.waiting = "delivery";
                    t.pending_id = n(&u["id"]);
                    if let Some((_, ok)) =
                        t.early.iter().copied().find(|&(id, _)| id == t.pending_id)
                    {
                        self.quick_done(group, ticket, ok);
                    }
                } else {
                    self.quick_done(group, ticket, u["sending_state"].is_null());
                }
            }
            "read" => self.quick_done(group, ticket, ty(u) == "ok"),
            _ => self.quick_done(group, ticket, false),
        }
        true
    }
}

impl Engine {
    fn revoke_quick(&mut self, reject: impl Fn(&Target) -> bool) {
        if self.quick.tickets.is_empty() {
            return;
        }
        let mut stale = Vec::new();
        for t in self.quick.tickets.values() {
            if reject(t) {
                stale.push((t.group, t.ticket));
            }
        }
        for (group, ticket) in stale {
            self.quick_done(group, ticket, false);
        }
    }

    pub(super) fn guard_quick_actions(&mut self) {
        self.revoke_quick(|t| {
            t.started
                .is_some_and(|start| start.elapsed().as_secs() >= 7)
        });
    }

    pub(super) fn update_quick_actions(&mut self, u: &V) {
        match ty(u) {
            "updateAuthorizationState"
                if ty(&u["authorization_state"]) != "authorizationStateReady" =>
            {
                self.quick.managers.clear()
            }
            "updateSupergroup" | "updateBasicGroup" => {
                let large = ty(u) == "updateSupergroup";
                let group = if large {
                    &u["supergroup"]
                } else {
                    &u["basic_group"]
                };
                let key = (large, n(&group["id"]));
                let status = &group["status"];
                if key.1 > 0
                    && group["is_channel"] != true
                    && group["is_direct_messages_group"] != true
                    && (large
                        || (group["is_active"] == true
                            && n(&group["upgraded_to_supergroup_id"]) == 0))
                    && (ty(status) == "chatMemberStatusAdministrator"
                        || (ty(status) == "chatMemberStatusCreator" && status["is_member"] == true))
                {
                    self.quick.managers.insert(key);
                } else {
                    self.quick.managers.remove(&key);
                }
            }
            _ => {}
        }
        if self.quick.tickets.is_empty() {
            return;
        }
        let chat = n(&u["chat_id"]);
        match ty(u) {
            "updateMessageSendFailed" | "updateMessageSendSucceeded" => {
                let chat = n(&u["message"]["chat_id"]);
                let id = n(&u["old_message_id"]);
                let delivered = ty(u) == "updateMessageSendSucceeded";
                // A terminal update can precede the response that assigns the temporary ID.
                for t in self
                    .quick
                    .tickets
                    .values_mut()
                    .filter(|t| t.chat == chat && t.waiting == "send")
                {
                    if t.early.len() < 16 {
                        t.early.push((id, delivered));
                    }
                }
                let matched = self
                    .quick
                    .tickets
                    .iter()
                    .find(|(_, t)| t.chat == chat && t.waiting == "delivery" && t.pending_id == id)
                    .map(|(&ticket, t)| (t.group, ticket));
                if let Some((group, ticket)) = matched {
                    self.quick_done(
                        group,
                        ticket,
                        delivered && self.quick_current(group, ticket),
                    );
                }
            }
            "updateChatNotificationSettings"
            | "updateChatHasProtectedContent"
            | "updateChatPermissions"
            | "updateChatTitle" => self.revoke_quick(|t| t.chat == chat),
            "updateForumTopic" | "updateForumTopicInfo" => {
                let info = if ty(u) == "updateForumTopicInfo" {
                    &u["info"]
                } else {
                    u
                };
                self.revoke_quick(|t| {
                    t.chat == n(&info["chat_id"])
                        && n(&t.topic["forum_topic_id"]) == n(&info["forum_topic_id"])
                });
            }
            "updateScopeNotificationSettings" => self.revoke_quick(|_| true),
            "updateDeleteMessages" => self.revoke_quick(|t| {
                t.chat == chat && array(&u["message_ids"]).iter().any(|id| n(id) == t.message)
            }),
            "updateMessageContent" | "updateMessageEphemeralContent" => {
                self.revoke_quick(|t| t.chat == chat && n(&u["message_id"]) == t.message)
            }
            "updateChatReadInbox" => self.revoke_quick(|t| {
                t.chat == chat
                    && t.waiting != "read"
                    && t.waiting != "send"
                    && n(&u["last_read_inbox_message_id"]) >= t.message
            }),
            _ => {}
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn background() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            me: 7,
            ..Default::default()
        };
        e.chats
            .insert(55, json!({"id":55,"title":"Family","user":55,"write":true}));
        e.command(&json!({"cmd":"alerts","enabled":true,"actions":true}));
        e
    }

    fn command(e: &mut Engine, action: &str) -> V {
        e.update(&item());
        let target = e.flush().pop().unwrap()["target"]["ticket"].clone();
        json!({"cmd":"quickAction","group":12,"ticket":target,"action":action,"value":"Hello"})
    }

    fn result(e: &mut Engine, kind: &str, mut value: V) {
        let q = e.requests.last().unwrap();
        assert_eq!(ty(q), kind);
        value["@extra"] = q["@extra"].clone();
        e.update(&value);
    }

    fn contact() -> V {
        json!({"@type":"chat","id":55,"title":"Family","type":{"@type":"chatTypePrivate","user_id":55},
              "permissions":{"can_send_basic_messages":true}})
    }

    fn original() -> V {
        item()["added_notifications"][0]["type"]["message"].clone()
    }

    #[test]
    fn read_targets_the_notified_message_only_after_rechecking_its_chat() {
        let mut e = background();
        let req = command(&mut e, "read");
        e.command(&req);
        result(&mut e, "getChat", contact());
        result(&mut e, "getMessage", original());
        let view = e.requests.last().unwrap();
        assert_eq!(ty(view), "viewMessages");
        assert_eq!(view["message_ids"], json!([888]));
        assert_eq!(view["chat_id"], 55);
        assert_eq!(ty(&view["source"]), "messageSourceNotification");
        assert_eq!(view["force_read"], true);
        result(&mut e, "viewMessages", json!({"@type":"ok"}));
        assert_eq!(e.flush().pop().unwrap()["ok"], true);
        let sent = e.requests.len();
        e.command(&req);
        assert_eq!(sent, e.requests.len(), "ticket already consumed");
    }

    #[test]
    fn replies_are_plain_text_and_do_not_erase_the_open_composer_draft() {
        let mut e = background();
        let mut req = command(&mut e, "reply");
        req["value"] = json!("**Hello**");
        e.command(&req);
        result(&mut e, "getChat", contact());
        result(&mut e, "getMessage", original());
        result(
            &mut e,
            "getMessageProperties",
            json!({"@type":"messageProperties","can_be_replied":true}),
        );
        let sent = e.requests.last().unwrap();
        assert_eq!(ty(sent), "sendMessage");
        assert_eq!(sent["chat_id"], 55);
        assert_eq!(sent["reply_to"]["message_id"], 888);
        assert_eq!(sent["input_message_content"]["text"]["text"], "**Hello**");
        assert_eq!(sent["input_message_content"]["clear_draft"], false);
        assert!(!sent["@extra"].to_string().contains("Hello"));
        result(&mut e, "sendMessage", json!({"@type":"error","code":403}));
        assert_eq!(e.flush().pop().unwrap()["ok"], false);
    }

    #[test]
    fn administrators_may_reply_despite_default_group_restrictions_but_lost_roles_are_rechecked() {
        for role in [
            "chatMemberStatusAdministrator",
            "chatMemberStatusCreator",
            "chatMemberStatusMember",
            "chatMemberStatusRestricted",
        ] {
            let mut e = background();
            e.chats.insert(
                55,
                json!({"id":55,"supergroup":884,"write":false,"title":"Family"}),
            );
            e.update(
                &json!({"@type":"updateSupergroup","supergroup":{"@type":"supergroup","id":884,
                "status":{"@type":"chatMemberStatusAdministrator"}}}),
            );
            e.update(&item());
            let target = e.flush().pop().unwrap()["target"].clone();
            assert_eq!(target["reply"], true);
            e.command(&json!({"cmd":"quickAction","group":12,"ticket":target["ticket"],"action":"reply","value":"Hello"}));
            let mut group = contact();
            group["type"] =
                json!({"@type":"chatTypeSupergroup","supergroup_id":884,"is_channel":false});
            group["permissions"]["can_send_basic_messages"] = json!(false);
            result(&mut e, "getChat", group);
            result(
                &mut e,
                "getChatMember",
                json!({"@type":"chatMember","member_id":{"@type":"messageSenderUser","user_id":7},
                "status":{"@type":role,"is_member":true,"permissions":{"can_send_basic_messages":true}}}),
            );
            if matches!(
                role,
                "chatMemberStatusAdministrator" | "chatMemberStatusCreator"
            ) {
                result(&mut e, "getMessage", original());
                result(
                    &mut e,
                    "getMessageProperties",
                    json!({"@type":"messageProperties","can_be_replied":true}),
                );
                assert_eq!(ty(e.requests.last().unwrap()), "sendMessage");
            } else {
                assert_eq!(e.flush().pop().unwrap()["ok"], false);
                assert!(e.requests.iter().all(|q| ty(q) != "sendMessage"));
            }
        }
    }

    #[test]
    fn lost_group_membership_or_a_change_of_owner_prevents_background_delivery() {
        let mut e = background();
        let reply = command(&mut e, "reply");
        e.command(&reply);
        let mut group = contact();
        group["type"] =
            json!({"@type":"chatTypeSupergroup","supergroup_id":884,"is_channel":false});
        result(&mut e, "getChat", group.clone());
        assert_eq!(e.requests.last().unwrap()["member_id"]["user_id"], 7);
        result(
            &mut e,
            "getChatMember",
            json!({"@type":"chatMember","member_id":{"@type":"messageSenderUser","user_id":7},
            "status":{"@type":"chatMemberStatusLeft"}}),
        );
        assert_eq!(e.flush().pop().unwrap()["ok"], false);
        let read = command(&mut e, "read");
        e.command(&read);
        e.me = 10;
        result(&mut e, "getChat", group);
        assert!(e
            .requests
            .iter()
            .all(|q| !matches!(ty(q), "sendMessage" | "viewMessages" | "getMessage")));
    }

    #[test]
    fn hiding_previews_invalidates_an_in_flight_reply_before_the_write() {
        let mut e = background();
        let reply = command(&mut e, "reply");
        e.command(&reply);
        result(&mut e, "getChat", contact());
        result(&mut e, "getMessage", original());
        e.update(
            &json!({"@type":"updateChatNotificationSettings","chat_id":55,
          "notification_settings":{"@type":"chatNotificationSettings","show_preview":false,
          "use_default_show_preview":false}}),
        );
        let invalid = e.flush().pop().unwrap();
        assert_eq!(invalid["event"], "quickResult");
        assert_eq!(invalid["ticket"], reply["ticket"]);
        assert_eq!(invalid["ok"], false);
        result(
            &mut e,
            "getMessageProperties",
            json!({"@type":"messageProperties","can_be_replied":true}),
        );
        assert!(e.requests.iter().all(|q| ty(q) != "sendMessage"));
    }

    #[test]
    fn short_lived_content_or_disabled_preview_must_never_offer_actions() {
        for (field, value) in [
            (
                "ephemeral_content",
                json!({"@type":"ephemeralMessageContent"}),
            ),
            (
                "self_destruct_type",
                json!({"@type":"messageSelfDestructTypeImmediately"}),
            ),
            ("auto_delete_in", json!(0.5)),
            (
                "scheduling_state",
                json!({"@type":"messageSchedulingStateSendWhenOnline"}),
            ),
        ] {
            let mut e = background();
            let mut notice = item();
            notice["added_notifications"][0]["type"]["message"][field] = value;
            e.update(&notice);
            assert!(
                e.flush().pop().unwrap().get("target").is_none(),
                "unexpected action for {field}"
            );
        }
    }

    #[test]
    fn closing_a_forum_topic_removes_only_its_own_actions() {
        let mut e = background();
        let notice = |topic: i64| {
            let mut u = item();
            u["notification_group_id"] = json!(topic);
            u["added_notifications"][0]["id"] = json!(topic * 100);
            u["added_notifications"][0]["type"]["message"]["topic_id"] =
                json!({"@type":"messageTopicForum","forum_topic_id":topic});
            u
        };
        e.update(&notice(13));
        e.update(&notice(14));
        let targets = e.flush();
        e.update(&json!({"@type":"updateForumTopicInfo","info":{"@type":"forumTopicInfo","is_closed":true,
                "chat_id":55,"forum_topic_id":13}}));
        let events = e.flush();
        assert_eq!(events.len(), 1);
        assert_eq!(events[0]["ticket"], targets[0]["target"]["ticket"]);
        assert_eq!(events[0]["group"], 13);
        assert_eq!(events[0]["ok"], false);
    }

    fn pending_reply() -> (Engine, V) {
        let mut e = background();
        let reply = command(&mut e, "reply");
        e.command(&reply);
        result(&mut e, "getChat", contact());
        result(&mut e, "getMessage", original());
        result(
            &mut e,
            "getMessageProperties",
            json!({"@type":"messageProperties","can_be_replied":true}),
        );
        (e, reply)
    }

    fn queued() -> V {
        json!({"@type":"message","id":12345,"chat_id":55,"sending_state":{"@type":"messageSendingStatePending"}})
    }

    #[test]
    fn pending_quick_reply_waits_for_the_matching_delivery_failure() {
        let (mut e, reply) = pending_reply();
        result(&mut e, "sendMessage", queued());
        assert!(e.flush().iter().all(|v| v["event"] != "quickResult"));
        let mut failed = json!({"@type":"updateMessageSendFailed","old_message_id":12345,
            "message":{"@type":"message","chat_id":56,"id":2},"error":{"@type":"error","code":400}});
        e.update(&failed);
        assert!(e.flush().iter().all(|v| v["event"] != "quickResult"));
        failed["message"]["chat_id"] = json!(55);
        e.update(&failed);
        assert!(e.flush().iter().any(|v| v["event"] == "quickResult"
            && v["ok"] == false
            && v["ticket"] == reply["ticket"]));
        e.command(&reply);
        assert_eq!(
            e.requests.iter().filter(|v| ty(v) == "sendMessage").count(),
            1
        );
    }

    #[test]
    fn early_delivery_is_reconciled_with_the_id_from_send_message() {
        for success in [true, false] {
            let (mut e, reply) = pending_reply();
            let update = if success {
                "updateMessageSendSucceeded"
            } else {
                "updateMessageSendFailed"
            };
            e.update(&json!({"@type":update,"old_message_id":12345,
                 "message":{"@type":"message","chat_id":55,"id":8888}}));
            assert!(e.flush().iter().all(|v| v["event"] != "quickResult"));
            result(&mut e, "sendMessage", queued());
            let events = e.flush();
            assert!(events.iter().any(|v| v["event"] == "quickResult"
                && v["ok"] == success
                && v["ticket"] == reply["ticket"]));
        }
    }

    #[test]
    fn new_alert_in_the_same_group_preserves_the_original_intended_reply() {
        let mut e = background();
        let reply = command(&mut e, "reply");
        e.command(&reply);
        let mut newer = item();
        newer["added_notifications"][0]["id"] = json!(99);
        newer["added_notifications"][0]["type"]["message"]["id"] = json!(889);
        e.update(&newer);
        let alert = e.flush().pop().unwrap();
        let latest = &alert["target"]["ticket"];
        assert_ne!(*latest, reply["ticket"]);
        result(&mut e, "getChat", contact());
        result(&mut e, "getMessage", original());
        result(
            &mut e,
            "getMessageProperties",
            json!({"@type":"messageProperties","can_be_replied":true}),
        );
        assert_eq!(e.requests.last().unwrap()["reply_to"]["message_id"], 888);
        result(
            &mut e,
            "sendMessage",
            json!({"@type":"message","id":890,"chat_id":55}),
        );
        let sent = e.flush().pop().unwrap();
        assert_eq!(sent["ticket"], reply["ticket"]);
        assert_eq!(sent["ok"], true);
        e.command(&json!({"cmd":"quickAction","group":12,"ticket":latest,"action":"read"}));
        result(&mut e, "getChat", contact());
        assert_eq!(e.requests.last().unwrap()["message_id"], 889);
    }

    fn item() -> V {
        json!({"@type":"updateNotificationGroup","notification_group_id":12,"chat_id":55,
          "type":{"@type":"notificationGroupTypeMessages"},"total_count":1,
          "added_notifications":[{"id":98,"type":{"@type":"notificationTypeNewMessage",
           "show_preview":true,"message":{"@type":"message","chat_id":55,"id":888,"is_outgoing":false,
           "can_be_saved":true,"content":{"@type":"messageText","text":{"text":"Private message"}}}}}]})
    }

    #[test]
    fn only_a_visible_incoming_message_can_offer_an_action_and_no_body_is_forwarded() {
        let mut e = background();
        let mut notification = item();
        e.update(&notification);
        let alert = e.flush().pop().unwrap();
        assert_eq!(alert["target"]["title"], "Family");
        assert!(n(&alert["target"]["ticket"]) > 0);
        assert!(alert["target"].get("chat").is_none());
        assert!(!alert.to_string().contains("Private message"));
        notification["added_notifications"][0]["type"]["show_preview"] = json!(false);
        e.update(&notification);
        assert!(e.flush().pop().unwrap().get("target").is_none());
        notification["type"] = json!({"@type":"notificationGroupTypeSecretChat"});
        notification["added_notifications"][0]["type"]["show_preview"] = json!(true);
        e.update(&notification);
        assert!(e.flush().pop().unwrap().get("target").is_none());
    }
}
