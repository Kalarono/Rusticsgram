use super::*;
use std::collections::{BTreeMap, HashSet};

const LIMIT: usize = 96;

#[derive(Default)]
struct PendingComment {
    local_id: Option<i64>,
    scheduled: bool,
    early_results: BTreeMap<i64, bool>,
}

pub(super) struct Thread {
    token: i64,
    post: i64,
    chat: i64,
    root: i64,
    roots: Vec<i64>,
    rows: BTreeMap<i64, V>,
    deleted: HashSet<i64>,
    page: u64,
    loading: bool,
    older: bool,
    detached: bool,
    discussion_group: bool,
    protected: Option<bool>,
    default_write: bool,
    permissions_ready: bool,
    member_write: Option<bool>,
    sending: Option<PendingComment>,
    dirty: bool,
}

impl Thread {
    fn new(token: i64, post: i64) -> Self {
        Self {
            token,
            post,
            chat: 0,
            root: 0,
            roots: Vec::new(),
            rows: BTreeMap::new(),
            deleted: HashSet::new(),
            page: 0,
            loading: true,
            older: false,
            detached: false,
            discussion_group: false,
            protected: None,
            default_write: false,
            permissions_ready: false,
            member_write: None,
            sending: None,
            dirty: false,
        }
    }

    fn accepts(&self, m: &V) -> bool {
        let id = n(&m["id"]);
        self.chat != 0
            && n(&m["chat_id"]) == self.chat
            && id != 0
            && m["is_channel_post"] != true
            && !self.roots.contains(&id)
            && !self.deleted.contains(&id)
    }

    fn can_write(&self) -> bool {
        self.permissions_ready && self.member_write.unwrap_or(self.default_write)
    }

    fn trim(&mut self, prepend: bool) {
        while self.rows.len() > LIMIT {
            if prepend {
                self.rows.pop_last();
                self.detached = true;
            } else {
                self.rows.pop_first();
                self.older = true;
            }
        }
    }
}

impl Engine {
    // Linked discussions need not have a position in any chat list. Their
    // protection must survive eviction from the bounded chat summary cache.
    pub(super) fn comment_copy_allowed(&self, token: i64) -> bool {
        self.comments.as_ref().is_some_and(|t| {
            t.token == token
                && t.discussion_group
                && t.protected == Some(false)
                && self
                    .chats
                    .get(&t.chat)
                    .is_none_or(|chat| n(&chat["secret"]) == 0 && chat["protected"] != true)
        })
    }

    pub(super) fn comment_inline_target(&self, token: i64, message: i64) -> Option<(i64, &V)> {
        let thread = self
            .comments
            .as_ref()
            .filter(|t| t.token == token && t.chat != 0)?;
        Some((thread.chat, thread.rows.get(&message)?))
    }

    pub(super) fn comment_command(&mut self, c: &V) {
        let token = n(&c["token"]);
        match s(&c["cmd"]) {
            "commentOpen" => {
                let post = n(&c["id"]);
                if token <= 0
                    || self.chat != n(&c["chat"])
                    || !self
                        .chats
                        .get(&self.chat)
                        .is_some_and(|chat| chat["channel"] == true)
                    || !self
                        .history
                        .rows
                        .get(&post)
                        .is_some_and(|row| row["pending"] != true && row["ephemeral"] != true)
                {
                    self.events.push(json!({"event":"commentError","token":token,"text":tr!("Публикация недоступна", "Posting unavailable")}));
                    return;
                }
                self.clear_bot_login();
                self.comments = Some(Thread::new(token, post));
                self.send(
                    json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":post,
                    "@extra":["commentCheck",self.generation,token]}),
                );
            }
            "commentClose" if self.comments.as_ref().is_some_and(|t| t.token == token) => {
                self.clear_bot_login();
                self.comments = None;
            }
            command => {
                let Some(t) = self
                    .comments
                    .as_mut()
                    .filter(|t| t.token == token && t.chat != 0)
                else {
                    return;
                };
                match command {
                    "commentMore" if t.older && !t.loading => {
                        if let Some((&from, _)) =
                            t.rows.iter().find(|(_, row)| row["pending"] != true)
                        {
                            self.comment_page(from);
                        }
                    }
                    "commentLatest" if !t.loading => {
                        t.rows.clear();
                        t.detached = false;
                        self.comment_page(0);
                    }
                    "commentSend" => {
                        if t.sending.is_some() {
                            return;
                        }
                        let reply = n(&c["reply"]);
                        let text = s(&c["text"]);
                        if !t.can_write()
                            || text.trim().is_empty()
                            || text.encode_utf16().count() > 4096
                            || (reply != 0
                                && !t.rows.get(&reply).is_some_and(|row| row["pending"] != true))
                        {
                            self.events
                                .push(json!({"event":"commentSent","token":token,"ok":false}));
                            return;
                        }
                        let mut request = json!({"@type":"sendMessage","chat_id":t.chat,
                            "topic_id":{"@type":"messageTopicThread","message_thread_id":t.root},
                            "reply_to":{"@type":"inputMessageReplyToMessage","message_id":if reply != 0 { reply } else { t.root }},
                            "input_message_content":{"@type":"inputMessageText",
                                "text":markdown::formatted(text,c["markdown"]!=false,true),"clear_draft":false},
                            "@extra":["commentSend",self.generation,token]});
                        if !super::schedule::apply_send_options(c, &mut request) {
                            self.events
                                .push(json!({"event":"commentSent","token":token,"ok":false}));
                            return;
                        }
                        t.sending = Some(PendingComment {
                            scheduled: !request["options"]["scheduling_state"].is_null(),
                            ..PendingComment::default()
                        });
                        self.send(request);
                    }
                    _ => {}
                }
            }
        }
    }

    fn comment_page(&mut self, from: i64) {
        let Some(t) = self.comments.as_mut() else {
            return;
        };
        t.loading = true;
        t.dirty = true;
        t.page += 1;
        t.deleted.clear();
        let request = json!({"@type":"getMessageThreadHistory","chat_id":self.chat,"message_id":t.post,
            "from_message_id":from,"offset":0,"limit":32,
            "@extra":["commentPage",self.generation,t.token,t.page,from]});
        self.send(request);
    }

    fn comment_row(&self, m: &V) -> V {
        let sender = &m["sender_id"];
        let name = match ty(sender) {
            "messageSenderChat" => self
                .chats
                .get(&n(&sender["chat_id"]))
                .map(|chat| s(&chat["title"]))
                .unwrap_or(tr!("Канал", "Channel")),
            _ => self
                .users
                .get(&n(&sender["user_id"]))
                .map(String::as_str)
                .unwrap_or(tr!("Участник", "Member")),
        };
        let mut row = message(m, name);
        row["comments"] = V::Null;
        row
    }

    pub(super) fn comment_response(&mut self, u: &V) {
        let key = &u["@extra"];
        let token = n(&key[2]);
        let Some(t) = self
            .comments
            .as_ref()
            .filter(|t| t.token == token && n(&key[1]) == self.generation as i64)
        else {
            return;
        };
        match s(&key[0]) {
            "commentCheck" if u["can_get_message_thread"] == true => {
                self.send(
                    json!({"@type":"getMessageThread","chat_id":self.chat,"message_id":t.post,
                    "@extra":["commentThread",self.generation,token]}),
                );
            }
            "commentThread"
                if ty(u) == "messageThreadInfo"
                    && n(&u["chat_id"]) != 0
                    && n(&u["message_thread_id"]) > 0 =>
            {
                let t = self.comments.as_mut().unwrap();
                t.chat = n(&u["chat_id"]);
                t.discussion_group = false;
                t.protected = None;
                t.root = n(&u["message_thread_id"]);
                t.roots = array(&u["messages"])
                    .iter()
                    .filter(|m| n(&m["chat_id"]) == t.chat)
                    .map(|m| n(&m["id"]))
                    .collect();
                t.roots.push(t.root);
                let request = json!({"@type":"getChat","chat_id":t.chat,"@extra":["commentChat",self.generation,token]});
                self.send(request);
                self.comment_page(0);
            }
            "commentCheck" | "commentThread" => {
                let text = if ty(u) == "error" {
                    tr!(
                        "Не удалось открыть обсуждение",
                        "Couldn't open the discussion"
                    )
                } else {
                    tr!(
                        "Комментарии к этой публикации недоступны",
                        "Comments on this post are unavailable"
                    )
                };
                self.events
                    .push(json!({"event":"commentError","token":token,"text":text}));
                self.comments = None;
            }
            "commentChat" => {
                let t = self.comments.as_mut().unwrap();
                let current = ty(u) == "chat" && n(&u["id"]) == t.chat;
                t.discussion_group = current
                    && (ty(&u["type"]) == "chatTypeBasicGroup"
                        || (ty(&u["type"]) == "chatTypeSupergroup"
                            && u["type"]["is_channel"] == false));
                // A protection update can arrive while getChat is in flight.
                if t.discussion_group && t.protected.is_none() {
                    t.protected = u["has_protected_content"].as_bool();
                }
                t.default_write = current
                    && u["type"]["is_channel"] != true
                    && u["permissions"]["can_send_basic_messages"] == true;
                t.dirty = true;
                if self.me != 0 {
                    self.check_comment_member(self.me);
                } else {
                    self.send(
                        json!({"@type":"getMe","@extra":["commentMe",self.generation,token]}),
                    );
                }
            }
            "commentMe" => {
                if ty(u) == "user" && n(&u["id"]) > 0 {
                    self.check_comment_member(n(&u["id"]));
                } else {
                    let t = self.comments.as_mut().unwrap();
                    t.permissions_ready = true;
                    t.dirty = true;
                }
            }
            "commentMember" => {
                let status = &u["status"];
                let t = self.comments.as_mut().unwrap();
                t.permissions_ready = true;
                t.member_write = match ty(status) {
                    "chatMemberStatusAdministrator" => Some(true),
                    "chatMemberStatusCreator" if status["is_member"] == true => Some(true),
                    "chatMemberStatusRestricted" => {
                        Some(status["permissions"]["can_send_basic_messages"] == true)
                    }
                    "chatMemberStatusBanned" => Some(false),
                    _ => None,
                };
                t.dirty = true;
            }
            "commentPage" if n(&key[3]) == t.page as i64 => {
                let from = n(&key[4]);
                // This TDLib takes the slice strictly before the anchor at offset zero.
                // A short page with older rows can still have more history.
                let loaded: Vec<_> = array(&u["messages"])
                    .iter()
                    .filter(|m| {
                        m["scheduling_state"].is_null()
                            && t.accepts(m)
                            && (from == 0 || n(&m["id"]) < from)
                    })
                    .map(|m| (n(&m["id"]), self.comment_row(m)))
                    .collect();
                let t = self.comments.as_mut().unwrap();
                t.loading = false;
                t.dirty = true;
                if ty(u) == "messages" {
                    t.older = !loaded.is_empty();
                    t.rows.extend(loaded);
                    t.trim(from != 0);
                } else {
                    self.events
                        .push(json!({"event":"commentPageError","token":token,"retry":from==0}));
                }
            }
            "commentSend" => {
                if t.sending.is_none() {
                    return;
                }
                let accepted = ty(u) == "message"
                    && t.accepts(u)
                    && ty(&u["sending_state"]) != "messageSendingStateFailed";
                let scheduled = t.sending.as_ref().is_some_and(|pending| pending.scheduled);
                if !accepted || (scheduled && u["scheduling_state"].is_null()) {
                    self.finish_comment(false);
                } else if ty(&u["sending_state"]) == "messageSendingStatePending" {
                    let id = n(&u["id"]);
                    let pending = self.comments.as_mut().unwrap().sending.as_mut().unwrap();
                    pending.local_id = Some(id);
                    if let Some(ok) = pending.early_results.remove(&id) {
                        self.finish_comment(ok);
                    } else {
                        self.comment_live_message(u, 0);
                    }
                } else {
                    self.comment_live_message(u, 0);
                    self.finish_comment(true);
                }
            }
            _ => {}
        }
    }

    fn check_comment_member(&mut self, user: i64) {
        if user <= 0 {
            return;
        }
        let t = self.comments.as_ref().unwrap();
        self.send(json!({"@type":"getChatMember","chat_id":t.chat,
            "member_id":{"@type":"messageSenderUser","user_id":user},
            "@extra":["commentMember",self.generation,t.token]}));
    }

    fn finish_comment(&mut self, ok: bool) {
        let t = self.comments.as_mut().unwrap();
        let scheduled = t.sending.as_ref().is_some_and(|pending| pending.scheduled);
        t.sending = None;
        self.events
            .push(json!({"event":"commentSent","token":t.token,"ok":ok}));
        if ok && !scheduled && t.detached {
            t.rows.clear();
            t.detached = false;
            self.comment_page(0);
        }
    }

    fn comment_live_message(&mut self, m: &V, old: i64) {
        let Some(t) = self.comments.as_ref() else {
            return;
        };
        if !m["scheduling_state"].is_null()
            || !t.accepts(m)
            || (n(&m["topic_id"]["message_thread_id"]) != t.root && !t.rows.contains_key(&old))
        {
            return;
        }
        let row = self.comment_row(m);
        let t = self.comments.as_mut().unwrap();
        let replaced = t.rows.remove(&old).is_some();
        if replaced || !t.detached {
            t.rows.insert(n(&m["id"]), row);
            t.trim(false);
            t.dirty = true;
        }
    }

    pub(super) fn comment_update(&mut self, u: &V) {
        let id = n(&u["message_id"]);
        let chat = n(&u["chat_id"]);
        if ty(u) == "updateMessageInteractionInfo" && chat == self.chat {
            if let Some(row) = self.history.rows.get_mut(&id) {
                row["comments"] = json!(comment_count(&u["interaction_info"]));
                self.dirty_history = true;
            }
        }
        let Some(t) = self.comments.as_mut().filter(|t| t.chat != 0) else {
            return;
        };
        match ty(u) {
            "updateNewMessage" => self.comment_live_message(&u["message"], 0),
            "updateMessageSendSucceeded" | "updateMessageSendFailed" => {
                let message = &u["message"];
                let old = n(&u["old_message_id"]);
                let ok = ty(u) == "updateMessageSendSucceeded";
                let same_discussion = t.accepts(message)
                    && (n(&message["topic_id"]["message_thread_id"]) == t.root
                        || t.sending.as_ref().and_then(|pending| pending.local_id) == Some(old)
                        || t.rows.contains_key(&old));
                let mut finished = false;
                if same_discussion && old != 0 {
                    if let Some(pending) = &mut t.sending {
                        if let Some(local) = pending.local_id {
                            finished = local == old;
                        } else if pending.early_results.len() < 32 {
                            pending.early_results.insert(old, ok);
                        }
                    }
                }
                self.comment_live_message(message, old);
                if finished {
                    self.finish_comment(ok);
                }
            }
            "updateChatHasProtectedContent" if chat == t.chat => {
                t.protected = u["has_protected_content"].as_bool();
            }
            "updateChatPermissions" if chat == t.chat => {
                t.default_write = u["permissions"]["can_send_basic_messages"] == true;
                t.dirty = true;
            }
            "updateDeleteMessages" if chat == t.chat && u["from_cache"] != true => {
                for id in array(&u["message_ids"]).iter().map(n) {
                    t.rows.remove(&id);
                    if t.loading && t.deleted.len() < 512 {
                        t.deleted.insert(id);
                    }
                }
                t.dirty = true;
            }
            "updateMessageEphemeralContent"
                if chat == t.chat && !u["ephemeral_content"].is_null() =>
            {
                if let Some(row) = t.rows.get_mut(&id) {
                    row["ephemeral"] = json!(true);
                    content(row, &V::Null);
                    t.dirty = true;
                }
            }
            "updateMessageContent" | "updateMessageEdited" if chat == t.chat => {
                if let Some(row) = t.rows.get_mut(&id) {
                    if ty(u) == "updateMessageContent" {
                        content(row, &u["new_content"]);
                    } else {
                        row["edited"] = json!(true);
                        row["inlineKeyboard"] = inline_keyboard(&u["reply_markup"]);
                    }
                    t.dirty = true;
                }
            }
            _ => {}
        }
    }

    pub(super) fn flush_comments(&mut self) {
        let Some(t) = self.comments.as_mut().filter(|t| t.dirty) else {
            return;
        };
        t.dirty = false;
        let rows: Vec<_> = t.rows.values().collect();
        self.events
            .push(json!({"event":"commentThread","token":t.token,"items":rows,
            "loading":t.loading,"older":t.older,"write":t.can_write(),"detached":t.detached}));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn copy_in_a_discussion_survives_eviction_but_respects_both_chats() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.chat = -100;
        engine.generation = 3;
        engine
            .chats
            .insert(-100, json!({"channel":true,"protected":false}));
        for id in 1..CHAT_LIMIT as i64 {
            engine.chats.insert(
                id,
                json!({"positions":[{"list":{"@type":"chatListMain"},"order":id}]}),
            );
        }
        let discussion = json!({"@type":"chat","id":-200,"has_protected_content":false,
            "type":{"@type":"chatTypeSupergroup","supergroup_id":200,"is_channel":false},
            "@extra":["commentChat",3,1]});
        engine.remember_chat(&discussion);
        assert!(!engine.chats.contains_key(&-200));
        let mut thread = Thread::new(1, 8);
        thread.chat = -200;
        let button = json!({"text":"Код","type":"inlineKeyboardButtonTypeCopyText","value":"demo"});
        thread
            .rows
            .insert(22, json!({"id":22,"inlineKeyboard":[[button]]}));
        engine.comments = Some(thread);
        let command =
            json!({"cmd":"inlineButton","thread":1,"id":22,"row":0,"column":0,"button":button});
        let queue = |e: &mut Engine| {
            e.requests.clear();
            e.command(&command);
            if let Some(req) = e.requests.last() {
                assert_eq!(ty(req), "getMessageProperties");
                assert_eq!(req["chat_id"], -200);
                assert_eq!(req["message_id"], 22);
                e.update(&json!({"@type":"messageProperties","can_be_saved":true,"@extra":req["@extra"]}));
            }
        };
        let copied = |e: &mut Engine| {
            queue(e);
            e.flush().iter().any(|event| event["copy"] == "demo")
        };
        assert!(
            !copied(&mut engine),
            "unknown protection must block copying"
        );
        engine.update(&discussion);
        engine.requests.clear();
        engine.command(&command);
        let req = engine.requests.last().unwrap();
        assert_eq!(ty(req), "getMessageProperties");
        engine.update(
            &json!({"@type":"messageProperties","can_be_saved":false,"@extra":req["@extra"]}),
        );
        assert!(!engine.flush().iter().any(|e| e["copy"].is_string()));
        assert!(
            copied(&mut engine),
            "getChat verified the unprotected discussion"
        );
        for id in [-200, -100] {
            queue(&mut engine);
            engine.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":id,"has_protected_content":true}));
            assert!(
                !engine.flush().iter().any(|e| e["copy"].is_string()),
                "queued copy after protection changed in {id}"
            );
            assert!(!copied(&mut engine));
            engine.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":id,"has_protected_content":false}));
            assert!(copied(&mut engine));
        }
        queue(&mut engine);
        engine.update(
            &json!({"@type":"updateMessageEphemeralContent","chat_id":-200,"message_id":22,
            "ephemeral_content":{"@type":"ephemeralMessageContent","can_be_saved":false}}),
        );
        assert!(!engine.flush().iter().any(|e| e["copy"].is_string()));
        assert!(!copied(&mut engine));
        engine.command(&json!({"cmd":"commentClose","token":1}));
        assert!(!copied(&mut engine));

        // A late getChat snapshot must not override a newer ban.
        let mut next = Thread::new(2, 8);
        next.chat = -200;
        engine.comments = Some(next);
        engine.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":-200,"has_protected_content":true}));
        let mut late = discussion;
        late["@extra"][2] = json!(2);
        engine.update(&late);
        assert!(!engine.comment_copy_allowed(2));
        engine.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":-200,"has_protected_content":false}));
        assert!(engine.comment_copy_allowed(2));
        assert!(!engine.comment_copy_allowed(1));
    }

    #[test]
    fn login_in_a_discussion_cannot_outlive_the_thread() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 18,
            chat: -100,
            generation: 3,
            ..Engine::default()
        };
        engine.chats.insert(-100, json!({"channel":true}));
        let mut thread = Thread::new(1, 8);
        thread.chat = -200;
        let button = json!({"text":"Войти","type":"inlineKeyboardButtonTypeLoginUrl",
            "buttonId":12,"value":"https://shop.example.org/login"});
        thread
            .rows
            .insert(22, json!({"id":22,"inlineKeyboard":[[button]]}));
        engine.comments = Some(thread);
        engine.command(
            &json!({"cmd":"inlineButton","thread":1,"id":22,"row":0,"column":0,"button":button,"loginAttempt":1}),
        );
        let info = engine.requests.pop().unwrap();
        assert_eq!(ty(&info), "getLoginUrlInfo");
        assert_eq!(info["chat_id"], -200);
        assert_eq!(info["button_id"], 12);
        engine.update(
            &json!({"@type":"loginUrlInfoRequestConfirmation","domain":"shop.example.org",
            "url":"https://shop.example.org/login","bot_user_id":55,"@extra":info["@extra"]}),
        );
        let events = engine.flush();
        let event = events
            .iter()
            .find(|e| e["login"]["action"] == "review")
            .unwrap();
        assert_eq!(event["token"], 1);
        assert_eq!(event["chat"], -200);
        engine.command(&json!({"cmd":"botLoginConfirm","serial":event["login"]["serial"],"attempt":event["login"]["attempt"]}));
        let request = engine.requests.pop().unwrap();
        assert_eq!(ty(&request), "getLoginUrl");
        engine.command(&json!({"cmd":"commentClose","token":1}));
        engine.update(&json!({"@type":"httpUrl","url":"https://shop.example.org/?auth=private","@extra":request["@extra"]}));
        assert!(!engine.flush().iter().any(|e| e["login"].is_object()));
    }

    #[test]
    fn inline_button_targets_discussion_and_ignores_reply_after_close() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.chat = -100;
        engine.generation = 3;
        let mut thread = Thread::new(1, 8);
        thread.chat = -200;
        let row = message(
            &json!({"id":22,"chat_id":-200,
            "reply_markup":{"@type":"replyMarkupInlineKeyboard","rows":[[
            {"text":"ОК","type":{"@type":"inlineKeyboardButtonTypeCallback","data":""}}]]}}),
            "Бот",
        );
        let button = row["inlineKeyboard"][0][0].clone();
        thread.rows.insert(22, row);
        engine.comments = Some(thread);
        engine.requests.clear();
        engine.command(
            &json!({"cmd":"inlineButton","thread":2,"id":22,"row":0,"column":0,"button":button}),
        );
        assert!(engine.requests.is_empty());
        engine.command(
            &json!({"cmd":"inlineButton","thread":1,"id":22,"row":0,"column":0,"button":button}),
        );
        let request = engine.requests.last().unwrap().clone();
        assert_eq!(request["chat_id"], -200);
        assert_eq!(ty(&request), "getCallbackQueryAnswer");
        assert_eq!(request["payload"]["data"], "");
        engine.command(&json!({"cmd":"commentClose","token":1}));
        engine.update(
            &json!({"@type":"callbackQueryAnswer","text":"Готово","@extra":request["@extra"]}),
        );
        assert!(!engine
            .flush()
            .iter()
            .any(|event| event["event"] == "inlineAnswer"));
    }

    #[test]
    fn comments_send_only_to_resolved_thread_and_ignore_stale_requests() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.chat = -100;
        engine.me = 7;
        engine.generation = 3;
        engine.chats.insert(-100, json!({"channel":true}));
        engine.history.rows.insert(8, json!({"id":8}));
        engine.requests.clear();
        engine.command(&json!({"cmd":"commentOpen","chat":-100,"id":8,"token":1}));
        assert_eq!(ty(&engine.requests[0]), "getMessageProperties");
        engine.update(
            &json!({"@type":"messageProperties","can_get_message_thread":true,
            "@extra":["commentCheck",2,1]}),
        );
        assert_eq!(engine.requests.len(), 1);
        engine.update(
            &json!({"@type":"messageProperties","can_get_message_thread":true,
            "@extra":["commentCheck",3,1]}),
        );
        assert_eq!(ty(engine.requests.last().unwrap()), "getMessageThread");
        engine.update(
            &json!({"@type":"messageThreadInfo","chat_id":-200,"message_thread_id":20,"messages":[],
            "@extra":["commentThread",3,1]}),
        );
        let page = engine.requests.last().unwrap().clone();
        assert_eq!(ty(&page), "getMessageThreadHistory");
        assert_eq!(page["chat_id"], -100);
        engine.update(
            &json!({"@type":"messages","@extra":page["@extra"],"messages":[
                {"id":20,"chat_id":-200},{"id":22,"chat_id":-200},{"id":99,"chat_id":-300}
            ]}),
        );
        engine.update(
            &json!({"@type":"chat","id":-200,"permissions":{"can_send_basic_messages":false},
            "@extra":["commentChat",3,1]}),
        );
        assert_eq!(ty(engine.requests.last().unwrap()), "getChatMember");
        engine.update(
            &json!({"@type":"chatMember","status":{"@type":"chatMemberStatusAdministrator"},
            "@extra":["commentMember",3,1]}),
        );
        let events = engine.flush();
        let items = array(
            &events
                .iter()
                .find(|e| e["event"] == "commentThread")
                .unwrap()["items"],
        );
        assert_eq!(items.len(), 1);
        assert_eq!(items[0]["id"], 22);
        engine.command(
            &json!({"cmd":"commentSend","token":1,"text":"Привет","reply":22,"chat":-300}),
        );
        let send = engine.requests.last().unwrap();
        assert_eq!(ty(send), "sendMessage");
        assert_eq!(send["chat_id"], -200);
        assert_eq!(send["topic_id"]["message_thread_id"], 20);
        assert_eq!(send["reply_to"]["message_id"], 22);
        let tag = send["@extra"].clone();
        let pending = json!({"@type":"message","id":101,"chat_id":-200,
            "topic_id":{"@type":"messageTopicThread","message_thread_id":20},
            "sending_state":{"@type":"messageSendingStatePending"},"@extra":tag});
        engine.update(&pending);
        assert!(!engine.flush().iter().any(|e| e["event"] == "commentSent"));
        let mut failed = pending.clone();
        failed.as_object_mut().unwrap().remove("@extra");
        failed["sending_state"] = json!({"@type":"messageSendingStateFailed"});
        engine.update(
            &json!({"@type":"updateMessageSendFailed","message":failed,"old_message_id":101}),
        );
        assert!(engine
            .flush()
            .iter()
            .any(|e| e["event"] == "commentSent" && e["ok"] == false));

        engine.command(&json!({"cmd":"commentMore","token":1}));
        let page = engine.requests.last().unwrap();
        assert_eq!(page["from_message_id"], 22);
        let extra = page["@extra"].clone();
        engine.update(
            &json!({"@type":"messages","@extra":extra,"messages":[{"id":21,"chat_id":-200}]}),
        );
        assert!(engine.comments.as_ref().unwrap().older);
        assert_eq!(
            engine
                .comments
                .as_ref()
                .unwrap()
                .rows
                .first_key_value()
                .unwrap()
                .0,
            &21
        );
        let requests = engine.requests.len();
        engine.command(&json!({"cmd":"commentClose","token":1}));
        engine.command(&json!({"cmd":"commentSend","token":1,"text":"Поздно"}));
        assert_eq!(engine.requests.len(), requests);
    }
    #[test]
    fn comment_delivery_options_keep_scheduled_messages_out_of_history() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.generation = 3;
        let mut thread = Thread::new(1, 8);
        thread.chat = -200;
        thread.root = 20;
        thread.permissions_ready = true;
        thread.default_write = true;
        thread.rows.insert(22, json!({"id":22}));
        engine.comments = Some(thread);
        engine.requests.clear();
        let when = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_secs()
            + 3600;
        engine.command(&json!({"cmd":"commentSend","token":1,"text":"later","reply":22,"silent":true,"sendAt":when}));
        let request = engine.requests.last().unwrap().clone();
        assert_eq!(request["reply_to"]["message_id"], 22);
        assert_eq!(request["options"]["disable_notification"], true);
        assert_eq!(request["options"]["scheduling_state"]["send_date"], when);
        let scheduled = json!({"@type":"message","id":101,"chat_id":-200,
            "topic_id":{"@type":"messageTopicThread","message_thread_id":20},
            "scheduling_state":{"@type":"messageSchedulingStateSendAtDate","send_date":when},
            "@extra":request["@extra"]});
        engine.update(&scheduled);
        assert!(engine
            .flush()
            .iter()
            .any(|e| e["event"] == "commentSent" && e["ok"] == true));
        assert!(!engine.comments.as_ref().unwrap().rows.contains_key(&101));
        engine.update(&json!({"@type":"updateNewMessage","message":scheduled}));
        assert!(!engine.comments.as_ref().unwrap().rows.contains_key(&101));
        engine.requests.clear();
        engine.command(&json!({"cmd":"commentSend","token":1,"text":"offline","sendAt":when}));
        let request = engine.requests.last().unwrap().clone();
        let mut pending = scheduled.clone();
        pending["id"] = json!(102);
        pending["@extra"] = request["@extra"].clone();
        pending["sending_state"] = json!({"@type":"messageSendingStatePending"});
        engine.update(&pending);
        assert!(!engine.flush().iter().any(|e| e["event"] == "commentSent"));
        assert!(!engine.comments.as_ref().unwrap().rows.contains_key(&102));
        pending.as_object_mut().unwrap().remove("@extra");
        pending["sending_state"] = json!({"@type":"messageSendingStateFailed"});
        engine.update(
            &json!({"@type":"updateMessageSendFailed","message":pending,"old_message_id":102}),
        );
        assert!(engine
            .flush()
            .iter()
            .any(|e| e["event"] == "commentSent" && e["ok"] == false));
        engine.requests.clear();
        engine.command(&json!({"cmd":"commentSend","token":1,"text":"bad","sendAt":1}));
        assert!(engine.requests.is_empty());
        assert!(engine
            .flush()
            .iter()
            .any(|e| e["event"] == "commentSent" && e["ok"] == false));
        engine.comments.as_mut().unwrap().default_write = false;
        engine.command(&json!({"cmd":"commentSend","token":1,"text":"denied","silent":true}));
        assert!(engine.requests.is_empty());
        engine.command(&json!({"cmd":"commentSend","token":2,"text":"stale","silent":true}));
        assert!(engine.requests.is_empty());
    }
}
