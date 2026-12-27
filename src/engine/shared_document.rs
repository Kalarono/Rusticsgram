use super::*;

use std::time::{Duration, Instant};

#[derive(Default)]
pub(super) struct Shares {
    last: i64,
    pending: Option<CheckedShare>,
}

struct CheckedShare {
    token: i64,
    generation: u64,
    owner: i64,
    chat: i64,
    title: String,
    path: String,
    step: &'static str,
    group: i64,
    default_documents: bool,
    deadline: Instant,
}

impl Engine {
    fn share_target_current(&self, share: &CheckedShare) -> bool {
        self.foreground
            && self.auth == "Ready"
            && share.owner > 0
            && share.owner == self.me
            && share.generation == self.generation
            && !share.title.is_empty()
            && Instant::now() < share.deadline
            && self
                .forward_destination(share.chat)
                .is_some_and(|row| s(&row["title"]) == share.title && row["channel"] != true)
    }

    fn allow_default_documents(&self, share: &CheckedShare) -> bool {
        share.default_documents
            && self.forward_destination(share.chat).is_some_and(|row| {
                !array(&row["deniedMedia"])
                    .iter()
                    .any(|v| v == "can_send_documents")
            })
    }

    fn reject_share(&mut self, share: CheckedShare) {
        self.events
            .push(json!({"event":"cleanup","path":share.path}));
        if self.foreground && self.me == share.owner && self.auth == "Ready" {
            self.error(tr!(
                "Не удалось подтвердить получателя и права. Файл не отправлен",
                "Could not verify the recipient and permissions. File not sent"
            ));
        }
    }

    pub(super) fn cancel_share(&mut self) {
        if let Some(share) = self.shares.pending.take() {
            self.events
                .push(json!({"event":"cleanup","path":share.path}));
        }
    }

    pub(super) fn expire_share(&mut self) {
        if self
            .shares
            .pending
            .as_ref()
            .is_some_and(|p| Instant::now() >= p.deadline)
        {
            let share = self.shares.pending.take().unwrap();
            self.reject_share(share);
        }
    }

    fn share_check(&mut self, mut share: CheckedShare, step: &'static str, mut query: V) {
        share.step = step;
        query["@extra"] = json!(["shareDocument", share.token, step]);
        self.shares.pending = Some(share);
        self.send(query);
    }

    pub(super) fn share_document(&mut self, c: &V) {
        let path = s(&c["file"]);
        if path.is_empty()
            || self.shares.pending.as_ref().is_some_and(|p| p.path == path)
            || self.uploads.values().any(|owned| owned == path)
        {
            return;
        }
        let share = CheckedShare {
            token: n(&c["token"]),
            generation: self.generation,
            owner: n(&c["owner"]),
            chat: n(&c["id"]),
            title: s(&c["title"]).to_owned(),
            path: path.to_owned(),
            step: "",
            group: 0,
            default_documents: false,
            deadline: Instant::now() + Duration::from_secs(30),
        };
        if share.token <= self.shares.last
            || self.shares.pending.is_some()
            || !self.share_target_current(&share)
        {
            self.reject_share(share);
            return;
        }
        self.shares.last = share.token;
        self.share_check(share, "chat", json!({"@type":"getChat","chat_id":c["id"]}));
    }

    fn share_member(&mut self, share: CheckedShare) {
        let chat = share.chat;
        self.share_check(
            share,
            "member",
            json!({"@type":"getChatMember","chat_id":chat,
            "member_id":{"@type":"messageSenderUser","user_id":self.me}}),
        );
    }

    fn share_chat(&mut self, mut share: CheckedShare, u: &V) {
        let sender = &u["message_sender_id"];
        if ty(u) != "chat"
            || n(&u["id"]) != share.chat
            || clip(s(&u["title"]), 128) != share.title
            || u["view_as_topics"] == true
            || (!sender.is_null()
                && (ty(sender) != "messageSenderUser" || n(&sender["user_id"]) != self.me))
        {
            self.reject_share(share);
            return;
        }
        // Group defaults apply to ordinary members. The authenticated member check
        // below determines whether the sender is an administrator.
        share.default_documents = u["permissions"]["can_send_documents"] == true;
        self.transfers.expect_upload(share.chat);
        if !self.chats.contains_key(&share.chat) {
            self.remember_chat(u);
        }
        let kind = &u["type"];
        match ty(kind) {
            "chatTypePrivate"
                if n(&kind["user_id"]) == share.chat
                    && share.chat > 0
                    && self.allow_default_documents(&share) =>
            {
                if share.chat == self.me {
                    self.send_shared_file(share);
                } else {
                    self.share_check(
                        share,
                        "user",
                        json!({"@type":"canSendMessageToUser",
                        "user_id":kind["user_id"],"only_local":false}),
                    );
                }
            }
            "chatTypeBasicGroup" if n(&kind["basic_group_id"]) > 0 => self.share_member(share),
            "chatTypeSupergroup"
                if kind["is_channel"] == false && n(&kind["supergroup_id"]) > 0 =>
            {
                share.group = n(&kind["supergroup_id"]);
                self.share_check(
                    share,
                    "group",
                    json!({"@type":"getSupergroup","supergroup_id":kind["supergroup_id"]}),
                );
            }
            _ => self.reject_share(share),
        }
    }

    pub(super) fn share_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        if extra[0] == "upload" && extra[5] == "sharedDocument" {
            let valid = ty(u) == "message" && n(&u["id"]) != 0 && u["chat_id"] == extra[1];
            if self.foreground && self.auth == "Ready" && self.me == n(&extra[6]) {
                if valid && ty(&u["sending_state"]) != "messageSendingStateFailed" {
                    self.events.push(json!({"event":"notice","text":tr!(
                        "Telegram принял файл к отправке",
                        "Telegram accepted the file for sending"
                    )}));
                } else {
                    self.error(tr!("Не удалось отправить файл", "Could not send file"));
                }
            }
            if !valid {
                self.events.push(json!({"event":"cleanup","path":extra[2]}));
                return true;
            }
            // Let the regular upload handler own the file until its terminal update.
            return false;
        }
        if s(&extra[0]) != "shareDocument" {
            return false;
        }
        if !self
            .shares
            .pending
            .as_ref()
            .is_some_and(|p| p.token == n(&extra[1]) && p.step == s(&extra[2]))
        {
            return true;
        }
        let share = self.shares.pending.take().unwrap();
        if !self.share_target_current(&share) {
            self.reject_share(share);
            return true;
        }
        match share.step {
            "chat" => self.share_chat(share, u),
            "user"
                if ty(u) == "canSendMessageToUserResultOk"
                    && self.allow_default_documents(&share) =>
            {
                self.send_shared_file(share)
            }
            "group"
                if ty(u) == "supergroup"
                    && n(&u["id"]) == share.group
                    && u["is_forum"] == false
                    && u["is_channel"] == false
                    && u["is_direct_messages_group"] == false
                    && u["paid_message_star_count"] == 0 =>
            {
                self.share_member(share)
            }
            "member" if can_send_document(u, self.me, self.allow_default_documents(&share)) => {
                self.send_shared_file(share)
            }
            _ => self.reject_share(share),
        }
        true
    }

    fn send_shared_file(&mut self, share: CheckedShare) {
        // Reuse the normal upload lifetime, without inheriting the open room's reply, topic or draft.
        self.send(json!({"@type":"sendMessage","chat_id":share.chat,
            "input_message_content":{"@type":"inputMessageDocument","document":{"@type":"inputDocument",
                "document":{"@type":"inputFileLocal","path":share.path},"disable_content_type_detection":true}},
            "@extra":["upload",share.chat,share.path,share.generation,0,"sharedDocument",share.owner]}));
    }
}

fn can_send_document(member: &V, owner: i64, default_allowed: bool) -> bool {
    if ty(member) != "chatMember"
        || ty(&member["member_id"]) != "messageSenderUser"
        || n(&member["member_id"]["user_id"]) != owner
    {
        return false;
    }
    let status = &member["status"];
    match ty(status) {
        "chatMemberStatusMember" => default_allowed,
        "chatMemberStatusAdministrator" => true,
        "chatMemberStatusCreator" => status["is_member"] == true,
        "chatMemberStatusRestricted" => {
            default_allowed
                && status["is_member"] == true
                && status["permissions"]["can_send_documents"] == true
        }
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const FILE: &str = "/private/uploads/share-1/attachment.pdf";

    fn recipient(kind: V) -> V {
        json!({"@type":"chat","id":43,"title":"Chosen","type":kind,
            "permissions":{"can_send_basic_messages":true,"can_send_documents":true}})
    }

    fn private() -> V {
        recipient(json!({"@type":"chatTypePrivate","user_id":43}))
    }

    fn setup(raw: &V) -> Engine {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            chat: 12,
            generation: 4,
            ..Default::default()
        };
        engine.chats.insert(43, chat(raw));
        engine
    }

    fn command() -> V {
        json!({"cmd":"shareDocument","token":1,"id":43,"owner":8,"title":"Chosen",
            "file":FILE, "caption":"untrusted", "reply":45, "topic":77})
    }

    fn answer(engine: &mut Engine, kind: &str, mut reply: V) -> V {
        let request = engine.requests.pop().expect("expected TDLib request");
        assert_eq!(ty(&request), kind);
        reply["@extra"] = request["@extra"].clone();
        engine.update(&reply);
        reply
    }

    fn rejected(engine: &Engine) {
        assert!(!engine.requests.iter().any(|r| ty(r) == "sendMessage"));
        assert_eq!(
            engine
                .events
                .iter()
                .filter(|e| e["event"] == "cleanup" && e["path"] == FILE)
                .count(),
            1
        );
    }

    #[test]
    fn confirmed_document_uses_only_the_chosen_recipient_and_a_fresh_free_send_check() {
        let mut e = setup(&private());
        e.command(&command());
        assert_eq!(e.requests[0]["chat_id"], 43);
        assert!(!e.requests[0].to_string().contains(FILE));
        answer(&mut e, "getChat", private());
        assert_eq!(e.requests[0]["user_id"], 43);
        assert_eq!(e.requests[0]["only_local"], false);
        let reply = answer(
            &mut e,
            "canSendMessageToUser",
            json!({"@type":"canSendMessageToUserResultOk"}),
        );
        e.update(&reply);
        assert_eq!(e.requests.len(), 1);
        let send = &e.requests[0];
        assert_eq!(ty(send), "sendMessage");
        assert_eq!(send["chat_id"], 43);
        assert!(send["topic_id"].is_null() && send["reply_to"].is_null());
        let content = &send["input_message_content"];
        assert_eq!(ty(content), "inputMessageDocument");
        assert_eq!(content["document"]["document"]["path"], FILE);
        assert!(content["caption"].is_null());
        assert_eq!(send["@extra"][0], "upload");
        assert_eq!(send["@extra"][2], FILE);
        answer(
            &mut e,
            "sendMessage",
            json!({"@type":"message","id":404,"chat_id":43,
            "sending_state":{"@type":"messageSendingStatePending"}}),
        );
        assert_eq!(e.uploads.get(&(43, 404)).map(String::as_str), Some(FILE));
        assert!(!e.events.iter().any(|event| event["event"] == "cleanup"));
        e.update(
            &json!({"@type":"updateMessageSendSucceeded","old_message_id":404,
            "message":{"@type":"message","chat_id":43,"id":405}}),
        );
        rejected(&e);
    }

    #[test]
    fn successful_offscreen_upload_is_visible_in_transfers_without_exposing_a_path() {
        let mut e = setup(&private());
        verify_upload(&mut e);
    }

    #[test]
    fn recipient_only_search_survives_chat_cache_pressure_during_upload() {
        let mut e = setup(&private());
        e.chats.remove(&43);
        for id in 100..100 + CHAT_LIMIT as i64 {
            e.chats.insert(
                id,
                json!({"id":id,"positions":[{"list":{"@type":"chatListMain"},"order":id}]}),
            );
        }
        e.recipients_search(&json!({"session":1,"serial":1,"query":"","forward":true}));
        answer(
            &mut e,
            "searchChats",
            json!({"@type":"chats","chat_ids":[43]}),
        );
        answer(&mut e, "getChat", private());
        e.recipients_close(1);
        assert!(!e.chats.contains_key(&43));
        assert!(e.forward_destination(43).is_some());
        verify_upload(&mut e);
    }

    fn verify_upload(e: &mut Engine) {
        e.command(&command());
        answer(e, "getChat", private());
        e.remember_chat(&json!({"id":9099,"title":"Other","positions":[]}));
        answer(
            e,
            "canSendMessageToUser",
            json!({"@type":"canSendMessageToUserResultOk"}),
        );
        answer(
            e,
            "sendMessage",
            json!({"@type":"message","id":400,"chat_id":43,"is_outgoing":true,
            "sender_id":{"@type":"messageSenderUser","user_id":8},
            "content":{"@type":"messageDocument","document":{"document":{"id":91,"size":1048576}}},
            "sending_state":{"@type":"messageSendingStatePending"}}),
        );
        assert!(e
            .events
            .iter()
            .any(|v| v["event"] == "notice" && !v.to_string().contains(FILE)));
        e.command(&json!({"cmd":"transfers","ticket":52,"action":"list"}));
        let row = &e.events.last().unwrap()["items"][0];
        assert_eq!(row["upload"], true);
        assert_eq!(row["kind"], "document");
        assert_eq!(row["title"], "Chosen");
        assert!(!row.to_string().contains(FILE));
    }

    #[test]
    fn offscreen_refusal_and_preflight_timeout_report_failure_without_leaking_details() {
        for expired in [true, false] {
            let mut e = setup(&private());
            e.command(&command());
            if expired {
                e.shares.pending.as_mut().unwrap().deadline = Instant::now();
                e.expire_share();
                answer(&mut e, "getChat", private());
            } else {
                answer(&mut e, "getChat", private());
                answer(
                    &mut e,
                    "canSendMessageToUser",
                    json!({"@type":"canSendMessageToUserResultOk"}),
                );
                answer(
                    &mut e,
                    "sendMessage",
                    json!({"@type":"error","message":FILE}),
                );
            }
            rejected(&e);
            assert!(e
                .events
                .iter()
                .any(|v| v["event"] == "error" && !v.to_string().contains(FILE)));
        }
    }

    #[test]

    fn rejects_changed_destination_secret_sender_or_paid_private_messages() {
        for (field, value) in [
            ("id", json!(67)),
            ("title", json!("Different")),
            ("type", json!({"@type":"chatTypeSecret","secret_chat_id":5})),
            (
                "message_sender_id",
                json!({"@type":"messageSenderChat","chat_id":-2}),
            ),
            ("view_as_topics", json!(true)),
            ("permissions", json!({"can_send_documents":false})),
        ] {
            let mut e = setup(&private());
            e.command(&command());
            let mut changed = private();
            changed[field] = value;
            answer(&mut e, "getChat", changed);
            rejected(&e);
        }
        for kind in [
            "canSendMessageToUserResultUserHasPaidMessages",
            "error",
            "canSendMessageToUserResultUserIsDeleted",
        ] {
            let mut e = setup(&private());
            e.command(&command());
            answer(&mut e, "getChat", private());
            answer(&mut e, "canSendMessageToUser", json!({"@type":kind}));
            rejected(&e);
        }
    }

    #[test]
    fn changed_account_logout_or_pause_cancels_the_preflight_and_cleans_the_private_copy_once() {
        for reason in ["owner", "background", "logout", "renamed", "generation"] {
            let mut e = setup(&private());
            e.command(&command());
            answer(&mut e, "getChat", private());
            let check = e.requests.pop().unwrap();
            match reason {
                "owner" => e.me = 11,
                "generation" => e.generation += 1,
                "renamed" => e.chats.get_mut(&43).unwrap()["title"] = json!("Another"),
                "logout" => e.command(&json!({"cmd":"logout"})),
                _ => e.command(&json!({"cmd":"foreground","active":false})),
            }
            let reply = json!({"@type":"canSendMessageToUserResultOk","@extra":check["@extra"]});
            e.update(&reply);
            e.update(&reply);
            rejected(&e);
        }
    }

    #[test]
    fn refuses_missing_or_stale_owner_and_unauthorized_destinations() {
        for (key, value) in [
            ("owner", json!(9)),
            ("id", json!(0)),
            ("id", json!(14)),
            ("token", json!(0)),
            ("title", json!("Renamed")),
        ] {
            let mut e = setup(&private());
            let mut send = command();
            send[key] = value;
            e.command(&send);
            rejected(&e);
            assert!(e.requests.is_empty());
        }
    }

    #[test]
    fn group_defaults_do_not_override_the_current_administrator_or_a_late_revocation() {
        for (role, default_allowed, revoked, expected) in [
            ("chatMemberStatusAdministrator", false, false, true),
            ("chatMemberStatusCreator", false, false, true),
            ("chatMemberStatusMember", false, false, false),
            ("chatMemberStatusMember", true, true, false),
            ("chatMemberStatusRestricted", false, false, false),
        ] {
            let mut raw = recipient(json!({"@type":"chatTypeBasicGroup","basic_group_id":32}));
            raw["permissions"]["can_send_documents"] = json!(default_allowed);
            let mut e = setup(&raw);
            e.command(&command());
            answer(&mut e, "getChat", raw);
            if revoked {
                e.update(
                    &json!({"@type":"updateChatPermissions","chat_id":43,"permissions":{
                    "can_send_basic_messages":true,"can_send_documents":false}}),
                );
            }
            answer(
                &mut e,
                "getChatMember",
                json!({"@type":"chatMember","member_id":{"@type":"messageSenderUser","user_id":8},
                "status":{"@type":role,"is_member":true,"permissions":{"can_send_documents":true}}}),
            );
            assert_eq!(
                e.requests.iter().any(|r| ty(r) == "sendMessage"),
                expected,
                "{role}"
            );
            if !expected {
                rejected(&e);
            }
        }
    }

    #[test]

    fn group_membership_and_document_rights_are_checked_before_the_only_send() {
        for (member, status, ok) in [
            (8, json!({"@type":"chatMemberStatusMember"}), true),
            (
                8,
                json!({"@type":"chatMemberStatusRestricted","is_member":true,"permissions":{"can_send_documents":false}}),
                false,
            ),
            (8, json!({"@type":"chatMemberStatusBanned"}), false),
            (17, json!({"@type":"chatMemberStatusAdministrator"}), false),
        ] {
            let group = recipient(json!({"@type":"chatTypeBasicGroup","basic_group_id":32}));
            let mut e = setup(&group);
            e.command(&command());
            answer(&mut e, "getChat", group);
            assert_eq!(e.requests[0]["member_id"]["user_id"], 8);
            answer(
                &mut e,
                "getChatMember",
                json!({"@type":"chatMember","member_id":{"@type":"messageSenderUser","user_id":member},"status":status}),
            );
            if ok {
                assert_eq!(ty(&e.requests[0]), "sendMessage");
                assert_eq!(e.requests[0]["chat_id"], 43);
            } else {
                rejected(&e);
            }
        }
    }

    #[test]
    fn paid_and_forum_groups_never_receive_an_unscoped_document() {
        for field in [
            "paid_message_star_count",
            "is_forum",
            "is_direct_messages_group",
            "is_channel",
        ] {
            let group = recipient(
                json!({"@type":"chatTypeSupergroup","supergroup_id":87,"is_channel":false}),
            );
            let mut e = setup(&group);
            e.command(&command());
            answer(&mut e, "getChat", group);
            let mut info = json!({"@type":"supergroup","id":87,"paid_message_star_count":0,
                "is_forum":false,"is_channel":false,"is_direct_messages_group":false});
            info[field] = if field == "paid_message_star_count" {
                json!(12)
            } else {
                json!(true)
            };
            answer(&mut e, "getSupergroup", info);
            rejected(&e);
        }
    }
}
