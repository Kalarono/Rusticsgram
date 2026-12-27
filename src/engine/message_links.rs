use super::*;

#[derive(Default)]
pub(super) struct MessageLinks {
    serial: u64,
    pending: Option<Pending>,
}

#[derive(Clone)]
struct Pending {
    serial: u64,
    generation: u64,
    account: i64,
    request: u64,
    stage: &'static str,
    chat: i64,
    message: i64,
    topic: i64,
    title: String,
    address: String,
    chat_data: V,
}

impl Engine {
    fn link_ready(&self) -> bool {
        self.foreground && self.auth == "Ready" && self.me > 0
    }

    fn link_online(&self) -> bool {
        self.link_ready() && self.connection_available()
    }

    fn link_copy_allowed(&self, chat: i64, message: i64) -> bool {
        self.link_ready()
            && chat != 0
            && self.chat == chat
            && message > 0
            && self
                .chats
                .get(&chat)
                .is_some_and(|c| n(&c["secret"]) == 0 && c["protected"] != true)
            && self.history.rows.get(&message).is_some_and(|m| {
                m["pending"] != true && m["timed"] != true && m["ephemeral"] != true
            })
    }

    pub(super) fn clear_message_links(&mut self) {
        self.message_links.pending = None;
        self.message_links.serial += 1;
    }

    fn link_request(&mut self, stage: &'static str, mut req: V) {
        let p = self.message_links.pending.as_mut().unwrap();
        p.stage = stage;
        req["@extra"] = json!(["messageLink", p.serial, stage]);
        self.send(req);
    }

    fn link_start(&mut self, chat: i64, message: i64, request: u64) {
        self.clear_message_links();
        self.message_links.pending = Some(Pending {
            serial: self.message_links.serial,
            generation: self.generation,
            account: self.me,
            request,
            stage: "",
            chat,
            message,
            topic: 0,
            title: String::new(),
            address: String::new(),
            chat_data: V::Null,
        });
    }

    pub(super) fn message_link_command(&mut self, c: &V) {
        let chat = n(&c["chat"]);
        let message = n(&c["message"]);
        if s(&c["action"]) == "cancel" {
            if self
                .message_links
                .pending
                .as_ref()
                .is_some_and(|p| c["request"] == p.request && p.account == self.me)
            {
                self.clear_message_links();
            }
            return;
        }
        if s(&c["action"]) == "visit" {
            let Some(p) = self.message_links.pending.clone() else {
                return;
            };
            if p.stage != "confirm"
                || c["token"] != p.serial
                || c["generation"] != self.generation
                || p.generation != self.generation
                || p.account != self.me
                || !self.link_online()
                || chat != p.chat
                || message != p.message
            {
                return;
            }
            self.link_request(
                "visitMessage",
                json!({"@type":"getMessage","chat_id":chat,"message_id":message}),
            );
            return;
        }
        if (s(&c["action"]) == "copy" && !self.link_ready())
            || (s(&c["action"]) == "resolve" && !self.link_online())
        {
            self.clear_message_links();
            self.events
                .push(json!({"event":"messageLink","action":"error","request":c["request"]}));
            return;
        }
        if s(&c["action"]) == "resolve" && self.link_online() && Self::link_valid(s(&c["url"])) {
            self.link_start(0, 0, c["request"].as_u64().unwrap_or_default());
            let path = s(&c["url"]).strip_prefix("https://t.me/").unwrap();
            let parts: Vec<&str> = path.split('/').collect();
            self.message_links.pending.as_mut().unwrap().address =
                if parts[0] == "c" && parts.len() >= 3 {
                    format!("c:{}", parts[1])
                } else {
                    parts[0].to_ascii_lowercase()
                };
            self.link_request(
                "resolve",
                json!({"@type":"getMessageLinkInfo","url":c["url"]}),
            );
            return;
        }
        if s(&c["action"]) == "copy"
            && c["generation"] == self.generation
            && self.link_copy_allowed(chat, message)
        {
            self.link_start(chat, message, c["request"].as_u64().unwrap_or_default());
            self.link_request(
                "copyCheck",
                json!({"@type":"getMessageProperties","chat_id":chat,"message_id":message}),
            );
            return;
        }
        if matches!(s(&c["action"]), "copy" | "resolve") {
            self.events
                .push(json!({"event":"messageLink","action":"error","request":c["request"]}));
        }
    }

    fn link_valid(url: &str) -> bool {
        let Some(path) = url.strip_prefix("https://t.me/") else {
            return false;
        };
        let parts: Vec<&str> = path.split('/').collect();
        let number = |v: &str| {
            !v.is_empty()
                && v.len() <= 15
                && !v.starts_with('0')
                && v.bytes().all(|c| c.is_ascii_digit())
        };
        let username = |v: &str| {
            (5..=32).contains(&v.len())
                && v.as_bytes()[0].is_ascii_alphabetic()
                && v.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_')
        };
        match parts.as_slice() {
            ["c", channel, id] => number(channel) && number(id),
            ["c", channel, topic, id] => number(channel) && number(topic) && number(id),
            [name, id] => username(name) && number(id),
            [name, topic, id] => username(name) && number(topic) && number(id),
            _ => false,
        }
    }

    fn link_opened(&mut self, p: &Pending) {
        self.message_links.pending = None;
        self.events
            .push(json!({"event":"messageLink","action":"opened","request":p.request}));
    }

    fn link_fail(&mut self) {
        let request = self.message_links.pending.as_ref().map_or(0, |p| p.request);
        self.message_links.pending = None;
        self.events.push(json!({"event":"messageLink","action":"error","generation":self.generation,"request":request}));
    }

    fn link_message_ok(m: &V, chat: i64, id: i64) -> bool {
        ty(m) == "message"
            && chat != 0
            && id > 0
            && n(&m["chat_id"]) == chat
            && n(&m["id"]) == id
            && m["sending_state"].is_null()
            && m["scheduling_state"].is_null()
            && m["self_destruct_type"].is_null()
            && m["ephemeral_content"].is_null()
            && m["auto_delete_in"].as_f64().unwrap_or_default() == 0.0
            && matches!(ty(&m["topic_id"]), "" | "messageTopicForum")
    }

    fn link_chat_ok(c: &V, id: i64) -> bool {
        ty(c) == "chat"
            && n(&c["id"]) == id
            && c["has_protected_content"] == false
            && ty(&c["type"]) == "chatTypeSupergroup"
            && n(&c["type"]["supergroup_id"]) > 0
    }

    pub(super) fn message_link_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        if extra[0] != "messageLink" {
            return false;
        }
        let Some(p) = self.message_links.pending.clone() else {
            return true;
        };
        if extra[1] != p.serial || extra[2] != p.stage {
            return true;
        }
        if p.account != self.me
            || p.generation != self.generation
            || !self.foreground
            || self.auth != "Ready"
        {
            self.message_links.pending = None;
            return true;
        }
        if !self.connection_available() && !matches!(p.stage, "copyCheck" | "copyLink") {
            self.link_fail();
            return true;
        }
        match p.stage {
            "copyCheck" => {
                if !self.link_copy_allowed(p.chat, p.message)
                    || ty(u) != "messageProperties"
                    || u["can_get_link"] != true
                    || u["has_protected_content_by_current_user"] == true
                    || u["has_protected_content_by_other_user"] == true
                {
                    self.link_fail();
                } else {
                    self.link_request(
                        "copyLink",
                        json!({"@type":"getMessageLink","chat_id":p.chat,
                        "message_id":p.message,"media_timestamp":0,"checklist_task_id":0,
                        "poll_option_id":"","for_album":false,"in_message_thread":false}),
                    );
                }
            }
            "resolve" => {
                let m = &u["message"];
                let chat = n(&u["chat_id"]);
                let id = n(&m["id"]);
                let topic = &m["topic_id"];
                let link_topic = &u["topic_id"];
                let forum = if ty(topic) == "messageTopicForum" {
                    n(&topic["forum_topic_id"])
                } else {
                    0
                };
                let info_forum = if ty(link_topic) == "messageTopicForum" {
                    n(&link_topic["forum_topic_id"])
                } else {
                    0
                };
                if ty(u) != "messageLinkInfo"
                    || !Self::link_message_ok(m, chat, id)
                    || !matches!(ty(link_topic), "" | "messageTopicForum")
                    || (forum != 0 && info_forum != 0 && forum != info_forum)
                    || n(&u["media_timestamp"]) != 0
                    || n(&u["checklist_task_id"]) != 0
                    || !s(&u["poll_option_id"]).is_empty()
                {
                    self.link_fail();
                } else {
                    let pending = self.message_links.pending.as_mut().unwrap();
                    pending.chat = chat;
                    pending.message = id;
                    pending.topic = forum.max(info_forum);
                    self.link_request("resolveChat", json!({"@type":"getChat","chat_id":chat}));
                }
            }
            "resolveChat" | "visitChat" => {
                if !Self::link_chat_ok(u, p.chat) {
                    self.link_fail();
                } else {
                    let group = n(&u["type"]["supergroup_id"]);
                    let pending = self.message_links.pending.as_mut().unwrap();
                    pending.title = clip(s(&u["title"]), 128);
                    pending.chat_data = u.clone();
                    if let Some(channel) = p.address.strip_prefix("c:") {
                        if channel.parse::<i64>().ok() != Some(group) {
                            self.link_fail();
                        } else {
                            self.link_request(if p.stage=="resolveChat" {"resolveProps"} else {"visitProps"},
                                json!({"@type":"getMessageProperties","chat_id":p.chat,"message_id":p.message}));
                        }
                    } else {
                        self.link_request(
                            if p.stage == "resolveChat" {
                                "resolveAddress"
                            } else {
                                "visitAddress"
                            },
                            json!({"@type":"getSupergroup","supergroup_id":group}),
                        );
                    }
                }
            }
            "resolveAddress" | "visitAddress" => {
                let matches = ty(u) == "supergroup"
                    && n(&u["id"]) == n(&p.chat_data["type"]["supergroup_id"])
                    && array(&u["usernames"]["active_usernames"])
                        .iter()
                        .any(|name| {
                            name.as_str()
                                .is_some_and(|name| name.eq_ignore_ascii_case(&p.address))
                        });
                if !matches {
                    self.link_fail();
                } else {
                    self.link_request(if p.stage=="resolveAddress" {"resolveProps"} else {"visitProps"},
                        json!({"@type":"getMessageProperties","chat_id":p.chat,"message_id":p.message}));
                }
            }
            "resolveProps" | "visitProps" => {
                if ty(u) != "messageProperties"
                    || u["has_protected_content_by_current_user"] != false
                    || u["has_protected_content_by_other_user"] != false
                {
                    self.link_fail();
                } else if p.stage == "resolveProps" {
                    self.message_links.pending.as_mut().unwrap().stage = "confirm";
                    self.events.push(json!({"event":"messageLink","action":"resolved","chat":p.chat,
                        "message":p.message,"generation":p.generation,"token":p.serial,"title":p.title,"request":p.request}));
                } else {
                    self.message_links.pending = None;
                    self.remember_chat(&p.chat_data);
                    self.open(p.chat);
                    let mut nav = p;
                    nav.generation = self.generation;
                    nav.stage = "navForum";
                    self.message_links.pending = Some(nav);
                    if !self.checking_forum {
                        self.message_link_forum_checked();
                    }
                }
            }
            "visitMessage" => {
                if !Self::link_message_ok(u, p.chat, p.message) {
                    self.link_fail();
                } else {
                    let topic = if ty(&u["topic_id"]) == "messageTopicForum" {
                        n(&u["topic_id"]["forum_topic_id"])
                    } else {
                        0
                    };
                    if topic != 0 && p.topic != 0 && topic != p.topic {
                        self.link_fail();
                    } else {
                        self.link_request("visitChat", json!({"@type":"getChat","chat_id":p.chat}));
                    }
                }
            }
            "navTopic" => {
                if ty(u) != "forumTopic"
                    || n(&u["info"]["chat_id"]) != p.chat
                    || n(&u["info"]["forum_topic_id"]) != p.topic
                    || u["info"]["is_hidden"] == true
                {
                    self.link_fail();
                } else {
                    if self.global_topic(u) {
                        self.jump_to_message(p.message);
                        self.link_opened(&p);
                    } else {
                        self.link_fail();
                    }
                }
            }
            "copyLink" => {
                if !self.link_copy_allowed(p.chat, p.message)
                    || ty(u) != "messageLink"
                    || !Self::link_valid(s(&u["link"]))
                {
                    self.link_fail();
                } else {
                    self.message_links.pending = None;
                    self.events.push(json!({"event":"messageLink","action":"copy","url":u["link"],
                        "chat":p.chat,"message":p.message,"generation":p.generation,"request":p.request}));
                }
            }
            _ => {}
        }
        true
    }

    pub(super) fn message_link_forum_checked(&mut self) {
        let Some(p) = self.message_links.pending.clone() else {
            return;
        };
        if p.stage != "navForum"
            || p.chat != self.chat
            || p.generation != self.generation
            || p.account != self.me
            || !self.link_online()
            || self.checking_forum
        {
            return;
        }
        if self.forum.is_some() {
            if p.topic <= 0 {
                self.link_fail();
                return;
            }
            self.link_request(
                "navTopic",
                json!({"@type":"getForumTopic","chat_id":p.chat,"forum_topic_id":p.topic}),
            );
        } else if p.topic != 0 {
            self.link_fail();
        } else {
            self.jump_to_message(p.message);
            self.link_opened(&p);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn ready() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 42,
            chat: 77,
            generation: 3,
            ..Default::default()
        };
        e.chats.insert(
            77,
            json!({"id":77,"secret":0,"protected":false,"title":"Chat"}),
        );
        e.history.rows.insert(
            12,
            json!({"id":12,"pending":false,"timed":false,"ephemeral":false}),
        );
        e
    }
    #[test]
    fn copy_checks_message_permissions_before_generating_link() {
        let mut e = ready();
        e.command(
            &json!({"cmd":"messageLink","action":"copy","chat":77,"message":12,"generation":3}),
        );
        assert_eq!(e.requests.last().unwrap()["@type"], "getMessageProperties");
    }
    #[test]
    fn permitted_copy_requests_tdlib_link() {
        let mut e = ready();
        e.command(
            &json!({"cmd":"messageLink","action":"copy","chat":77,"message":12,"generation":3}),
        );
        let request = e.requests.pop().unwrap();
        e.update(
            &json!({"@type":"messageProperties","can_get_link":true,"@extra":request["@extra"]}),
        );
        assert_eq!(e.requests.last().unwrap()["@type"], "getMessageLink");
    }
    #[test]
    fn resolves_only_allowed_message_links() {
        let mut e = ready();
        e.command(&json!({"cmd":"messageLink","action":"resolve","url":"https://t.me/c/12345/67"}));
        assert_eq!(e.requests.last().unwrap()["@type"], "getMessageLinkInfo");
        e.requests.clear();
        e.command(&json!({"cmd":"messageLink","action":"resolve","url":"tg://join?invite=abc"}));
        assert!(e.requests.is_empty());
    }
    #[test]
    fn resolves_and_checks_access_before_asking_for_confirmation() {
        let mut e = ready();
        e.command(
            &json!({"cmd":"messageLink","action":"resolve","url":"https://t.me/ExampleChannel/15"}),
        );
        let req = e.requests.pop().unwrap();
        e.update(&json!({"@type":"messageLinkInfo","chat_id":-1000000001234i64,
            "message":{"@type":"message","id":12,"chat_id":-1000000001234i64},"@extra":req["@extra"]}));
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getChat");
        e.update(&json!({"@type":"chat","id":-1000000001234i64,"type":{"@type":"chatTypeSupergroup","supergroup_id":123},
            "title":"Channel","has_protected_content":false,"@extra":req["@extra"]}));
        address(&mut e);
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getMessageProperties");
        e.update(
            &json!({"@type":"messageProperties","has_protected_content_by_current_user":false,
            "has_protected_content_by_other_user":false,"@extra":req["@extra"]}),
        );
        assert_eq!(e.events.last().unwrap()["action"], "resolved");
        assert_eq!(e.chat, 77);
    }
    #[test]
    fn disconnected_resolution_reports_failure_for_the_request() {
        let mut e = ready();
        e.network_paused = true;
        e.command(&json!({"cmd":"messageLink","action":"resolve","url":"https://t.me/ExampleChannel/15","request":55}));
        assert!(e.requests.is_empty());
        assert_eq!(e.events.last().unwrap()["action"], "error");
        assert_eq!(e.events.last().unwrap()["request"], 55);
    }
    #[test]
    fn connection_lost_during_resolution_reports_failure() {
        let mut e = ready();
        e.command(&json!({"cmd":"messageLink","action":"resolve","url":"https://t.me/ExampleChannel/15","request":55}));
        let req = e.requests.pop().unwrap();
        e.network_paused = true;
        e.update(&json!({"@type":"error","code":500,"message":"offline","@extra":req["@extra"]}));
        assert_eq!(e.events.last().unwrap()["action"], "error");
        assert_eq!(e.events.last().unwrap()["request"], 55);
    }
    fn address(e: &mut Engine) {
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getSupergroup");
        e.update(&json!({"@type":"supergroup","id":123,"usernames":{"active_usernames":["ExampleChannel"]},
            "@extra":req["@extra"]}));
    }

    fn resolved(e: &mut Engine, forum: bool) -> V {
        e.command(&json!({"cmd":"messageLink","action":"resolve","url":"https://t.me/ExampleChannel/15","request":55}));
        let req = e.requests.pop().unwrap();
        let topic = if forum {
            json!({"@type":"messageTopicForum","forum_topic_id":10})
        } else {
            V::Null
        };
        e.update(&json!({"@type":"messageLinkInfo","chat_id":-1000000001234i64,
            "message":{"@type":"message","id":12,"chat_id":-1000000001234i64,"topic_id":topic},"@extra":req["@extra"]}));
        let req = e.requests.pop().unwrap();
        e.update(&json!({"@type":"chat","id":-1000000001234i64,"type":{"@type":"chatTypeSupergroup",
            "supergroup_id":123,"is_channel":!forum},"title":"Channel","has_protected_content":false,"@extra":req["@extra"]}));
        address(e);
        let req = e.requests.pop().unwrap();
        e.update(
            &json!({"@type":"messageProperties","has_protected_content_by_current_user":false,
            "has_protected_content_by_other_user":false,"@extra":req["@extra"]}),
        );
        e.events.last().unwrap().clone()
    }

    fn visit(e: &mut Engine, event: &V) {
        e.command(
            &json!({"cmd":"messageLink","action":"visit","chat":event["chat"],
            "message":event["message"],"generation":event["generation"],"token":event["token"]}),
        );
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getMessage");
        let topic = if n(&event["topic"]) > 0 {
            json!({"@type":"messageTopicForum","forum_topic_id":event["topic"]})
        } else {
            V::Null
        };
        e.update(&json!({"@type":"message","id":12,"chat_id":event["chat"],"topic_id":topic,"@extra":req["@extra"]}));
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getChat");
        e.update(&json!({"@type":"chat","id":event["chat"],"type":{"@type":"chatTypeSupergroup",
            "supergroup_id":123,"is_channel":false},"title":"Channel","has_protected_content":false,"@extra":req["@extra"]}));
        address(e);
    }

    #[test]
    fn protected_message_after_confirmation_cannot_open() {
        let mut e = ready();
        let event = resolved(&mut e, false);
        visit(&mut e, &event);
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getMessageProperties");
        e.update(
            &json!({"@type":"messageProperties","has_protected_content_by_current_user":true,
            "has_protected_content_by_other_user":false,"@extra":req["@extra"]}),
        );
        assert_eq!(e.chat, 77);
        assert!(e.requests.is_empty());
        assert_eq!(e.events.last().unwrap()["action"], "error");
    }

    #[test]
    fn cancelled_resolution_cannot_publish_late_results() {
        let mut e = ready();
        e.command(&json!({"cmd":"messageLink","action":"resolve","url":"https://t.me/c/12345/67","request":55}));
        let req = e.requests.pop().unwrap();
        e.command(&json!({"cmd":"messageLink","action":"cancel","request":55}));
        e.update(&json!({"@type":"messageLinkInfo","chat_id":-1000000001234i64,
            "message":{"@type":"message","id":12,"chat_id":-1000000001234i64},"@extra":req["@extra"]}));
        assert!(e.requests.is_empty());
        assert!(e.events.is_empty());
    }
    #[test]
    fn forum_message_opens_its_checked_topic_after_confirmation() {
        let mut e = ready();
        let mut event = resolved(&mut e, true);
        event["topic"] = json!(10);
        visit(&mut e, &event);
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getMessageProperties");
        e.update(
            &json!({"@type":"messageProperties","has_protected_content_by_current_user":false,
            "has_protected_content_by_other_user":false,"@extra":req["@extra"]}),
        );
        let req = e
            .requests
            .iter()
            .find(|r| r["@type"] == "getSupergroup")
            .unwrap()
            .clone();
        e.requests.clear();
        e.update(&json!({"@type":"supergroup","id":123,"is_forum":true,"@extra":req["@extra"]}));
        let req = e
            .requests
            .iter()
            .find(|r| r["@type"] == "getForumTopic")
            .unwrap()
            .clone();
        assert_eq!(req["forum_topic_id"], 10);
        e.update(
            &json!({"@type":"forumTopic","info":{"chat_id":event["chat"],"forum_topic_id":10,
            "name":"Topic","is_hidden":false},"@extra":req["@extra"]}),
        );
        assert_eq!(e.chat, -1000000001234);
        assert_eq!(e.topic_id(), 10);
    }
    #[test]
    fn copying_a_cached_link_works_without_a_connection() {
        let mut e = ready();
        e.network_paused = true;
        e.command(&json!({"cmd":"messageLink","action":"copy","chat":77,"message":12,"generation":3,"request":55}));
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getMessageProperties");
        e.update(&json!({"@type":"messageProperties","can_get_link":true,"@extra":req["@extra"]}));
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getMessageLink");
        e.update(
            &json!({"@type":"messageLink","link":"https://t.me/c/12345/67","@extra":req["@extra"]}),
        );
        assert_eq!(e.events.last().unwrap()["action"], "copy");
    }
    #[test]
    fn private_link_cannot_resolve_to_a_different_channel() {
        let mut e = ready();
        e.command(&json!({"cmd":"messageLink","action":"resolve","url":"https://t.me/c/12345/67","request":55}));
        let req = e.requests.pop().unwrap();
        e.update(&json!({"@type":"messageLinkInfo","chat_id":-1000000001234i64,
            "message":{"@type":"message","id":12,"chat_id":-1000000001234i64},"@extra":req["@extra"]}));
        let req = e.requests.pop().unwrap();
        e.update(&json!({"@type":"chat","id":-1000000001234i64,"type":{"@type":"chatTypeSupergroup","supergroup_id":123},
            "title":"Other","has_protected_content":false,"@extra":req["@extra"]}));
        assert!(e.requests.is_empty());
        assert_eq!(e.events.last().unwrap()["action"], "error");
    }
    #[test]
    fn changed_public_username_cannot_redirect_a_confirmed_visit() {
        let mut e = ready();
        let event = resolved(&mut e, false);
        e.command(
            &json!({"cmd":"messageLink","action":"visit","chat":event["chat"],
            "message":event["message"],"generation":event["generation"],"token":event["token"]}),
        );
        let req = e.requests.pop().unwrap();
        e.update(
            &json!({"@type":"message","id":12,"chat_id":event["chat"],"@extra":req["@extra"]}),
        );
        let req = e.requests.pop().unwrap();
        e.update(&json!({"@type":"chat","id":event["chat"],"type":{"@type":"chatTypeSupergroup","supergroup_id":123},
            "title":"Other","has_protected_content":false,"@extra":req["@extra"]}));
        let req = e.requests.pop().unwrap();
        assert_eq!(req["@type"], "getSupergroup");
        e.update(&json!({"@type":"supergroup","id":123,"usernames":{"active_usernames":["OtherChannel"]},"@extra":req["@extra"]}));
        assert_eq!(e.chat, 77);
        assert!(e.requests.is_empty());
        assert_eq!(e.events.last().unwrap()["action"], "error");
    }
}
