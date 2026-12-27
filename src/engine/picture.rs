use super::*;

#[derive(Clone, Copy, PartialEq, Eq)]
enum Phase {
    Message,
    Properties,
    Ready,
}

#[derive(Clone)]
struct Check {
    token: i64,
    chat: i64,
    generation: u64,
    topic: i64,
    message: i64,
    file: i64,
    phase: Phase,
    // Kept privately to detect replacement of the completed local file.
    path: String,
    size: i64,
}

#[derive(Default)]
pub(super) struct Picture {
    last_token: i64,
    check: Option<Check>,
}

fn picture_event(token: i64, state: &str) -> V {
    json!({"event":"picture","token":token,"state":state})
}

fn ordinary_message(m: &V, check: &Check) -> bool {
    let content = &m["content"];
    let file = &content["video"]["video"];
    ty(m) == "message"
        && m["chat_id"] == check.chat
        && m["id"] == check.message
        && m["can_be_saved"] == true
        && m["sending_state"].is_null()
        && m["scheduling_state"].is_null()
        && m["self_destruct_type"].is_null()
        && m["ephemeral_content"].is_null()
        && [
            "self_destruct_in",
            "auto_delete_in",
            "paid_message_star_count",
        ]
        .iter()
        .all(|key| m[*key].is_null() || m[*key].as_f64() == Some(0.0))
        && ((check.topic == 0 && m["topic_id"].is_null())
            || (check.topic != 0
                && ty(&m["topic_id"]) == "messageTopicForum"
                && n(&m["topic_id"]["forum_topic_id"]) == check.topic))
        && ty(content) == "messageVideo"
        && content["has_spoiler"] != true
        && content["is_secret"] != true
        && !has_spoiler(&content["caption"])
        && ty(&content["video"]) == "video"
        && ty(file) == "file"
        && n(&file["id"]) == check.file
        && file["local"]["is_downloading_completed"] == true
        && file["local"]["path"] == check.path
        && n(&file["size"]) == check.size
}

impl Engine {
    pub(super) fn picture_active(&self) -> bool {
        self.picture
            .check
            .as_ref()
            .is_some_and(|c| c.phase == Phase::Ready)
    }

    fn picture_scope_allowed(&self, check: &Check) -> bool {
        self.auth == "Ready"
            && !self.closed
            && (self.foreground || check.phase == Phase::Ready)
            && self.chat != 0
            && self.chat == check.chat
            && self.generation == check.generation
            && self.topic_id() == check.topic
            && self.export_allowed()
            && self
                .chats
                .get(&check.chat)
                .is_some_and(|chat| n(&chat["timer"]) == 0)
            && self.history.rows.get(&check.message).is_some_and(|row| {
                row["picture"] == true
                    && row["ephemeral"] != true
                    && row["timed"] != true
                    && row["pending"] != true
                    && row["failed"] != true
                    && row["spoiler"] != true
                    && row["media"]["kind"] == "video"
                    && n(&row["media"]["file"]) == check.file
            })
    }

    fn end_picture(&mut self, state: &str) {
        if let Some(check) = self.picture.check.take() {
            // A ready event may still be waiting for flush when protection changes.
            self.events.retain(|event| {
                !(event["event"] == "picture"
                    && event["token"] == check.token
                    && event["state"] == "ready")
            });
            self.events.push(picture_event(check.token, state));
        }
    }

    pub(super) fn stop_picture(&mut self) {
        self.end_picture("stop");
    }

    pub(super) fn pause_picture_check(&mut self) {
        if self
            .picture
            .check
            .as_ref()
            .is_some_and(|c| c.phase != Phase::Ready)
        {
            self.stop_picture();
        }
    }

    pub(super) fn picture_command(&mut self, c: &V) {
        let token = c["token"].as_i64().unwrap_or_default();
        match s(&c["action"]) {
            "stop" => {
                if self
                    .picture
                    .check
                    .as_ref()
                    .is_some_and(|check| check.token == token)
                {
                    self.stop_picture();
                }
            }
            "open" if token > self.picture.last_token && token > 0 => {
                self.stop_picture();
                self.picture.last_token = token;
                let check = Check {
                    token,
                    chat: n(&c["chat"]),
                    generation: c["generation"].as_u64().unwrap_or(u64::MAX),
                    topic: c["topic"].as_i64().unwrap_or(i64::MIN),
                    message: n(&c["id"]),
                    file: n(&c["file"]),
                    phase: Phase::Message,
                    path: s(&c["path"]).to_owned(),
                    size: n(&c["size"]),
                };
                if check.message <= 0
                    || check.file <= 0
                    || check.path.is_empty()
                    || check.size <= 0
                    || check.size > media_limit("video")
                    || !self.picture_scope_allowed(&check)
                {
                    self.events.push(picture_event(token, "denied"));
                    return;
                }
                self.send(json!({"@type":"getMessage","chat_id":check.chat,
                    "message_id":check.message,"@extra":["pictureCheck",token,"message"]}));
                self.picture.check = Some(check);
            }
            _ => {}
        }
    }

    pub(super) fn picture_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        if extra[0] != "pictureCheck" {
            return false;
        }
        let Some(check) = self.picture.check.clone() else {
            return true;
        };
        if extra[1] != check.token {
            return true;
        }
        let expected = match check.phase {
            Phase::Message => "message",
            Phase::Properties => "properties",
            Phase::Ready => return true,
        };
        if extra[2] != expected {
            return true;
        }
        if !self.picture_scope_allowed(&check) {
            self.end_picture("denied");
            return true;
        }
        match check.phase {
            Phase::Message if ordinary_message(u, &check) => {
                self.picture.check.as_mut().unwrap().phase = Phase::Properties;
                self.send(json!({"@type":"getMessageProperties","chat_id":check.chat,
                    "message_id":check.message,"@extra":["pictureCheck",check.token,"properties"]}));
            }
            Phase::Properties if local_save_allowed(u) => {
                self.picture.check.as_mut().unwrap().phase = Phase::Ready;
                self.events.push(picture_event(check.token, "ready"));
            }
            _ => self.end_picture("denied"),
        }
        true
    }

    pub(super) fn picture_update(&mut self, u: &V) {
        let Some(check) = self.picture.check.as_ref() else {
            return;
        };
        let same_chat = u["chat_id"] == check.chat;
        let same_message = same_chat && u["message_id"] == check.message;
        let revoked = match ty(u) {
            "updateChatHasProtectedContent" => same_chat && u["has_protected_content"] == true,
            "updateChatMessageAutoDeleteTime" => {
                same_chat && n(&u["message_auto_delete_time"]) != 0
            }
            "updateDeleteMessages" => {
                same_chat
                    && array(&u["message_ids"])
                        .iter()
                        .any(|id| n(id) == check.message)
            }
            // An edit may be followed by a content update. Recheck on the next open.
            "updateMessageContent"
            | "updateMessageEphemeralContent"
            | "updateMessageEdited"
            | "updateMessageContentOpened" => same_message,
            "updateMessageSendSucceeded" | "updateMessageSendFailed" => {
                u["message"]["chat_id"] == check.chat && u["old_message_id"] == check.message
            }
            "updateNewChat" if u["chat"]["id"] == check.chat => {
                let chat = &u["chat"];
                chat["has_protected_content"] == true
                    || ty(&chat["type"]) == "chatTypeSecret"
                    || n(&chat["message_auto_delete_time"]) != 0
            }
            // Before the message reply there is no file snapshot to compare against.
            "updateFile" if u["file"]["id"] == check.file && check.phase == Phase::Message => true,
            "updateFile" if u["file"]["id"] == check.file && !check.path.is_empty() => {
                let file = &u["file"];
                file["local"]["is_downloading_completed"] != true
                    || file["local"]["path"] != check.path
                    || n(&file["size"]) != check.size
            }
            _ => false,
        };
        if revoked {
            self.stop_picture();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn setup() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"write":true}));
        e.history.rows.insert(
            5,
            json!({"id":5,"picture":true,
            "media":{"kind":"video","file":101}}),
        );
        e
    }

    fn open(token: i64) -> V {
        json!({"cmd":"picture","action":"open","token":token,"chat":77,
            "generation":3,"topic":0,"id":5,"file":101,"path":"video.mp4","size":150})
    }

    fn message() -> V {
        json!({"@type":"message","chat_id":77,"id":5,"can_be_saved":true,
            "content":{"@type":"messageVideo","video":{"@type":"video","video":{"@type":"file","id":101,"size":150,
                "local":{"is_downloading_completed":true,"path":"video.mp4"}}}}})
    }

    fn reply(e: &mut Engine, mut value: V) {
        let request = e.requests.pop().expect("expected TDLib request");
        value["@extra"] = request["@extra"].clone();
        assert!(e.picture_response(&value));
    }

    #[test]
    fn viewer_background_dispatch_keeps_revocation_updates_enabled_until_stop() {
        let mut e = setup();
        e.command(&open(1));
        for mut response in [
            message(),
            json!({"@type":"messageProperties","can_be_saved":true}),
        ] {
            response["@extra"] = e.requests.pop().unwrap()["@extra"].clone();
            e.update(&response);
        }
        assert!(e.flush().contains(&picture_event(1, "ready")));
        e.command(&json!({"cmd":"foreground","active":false}));
        e.command(&json!({"cmd":"idle"}));
        e.flush();
        assert!(!e.network_paused);
        e.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}));
        assert!(e.flush().contains(&picture_event(1, "stop")));
        assert!(e.network_paused);
    }

    #[test]
    fn picture_rechecks_the_exact_path_and_size_of_the_current_player() {
        for (field, changed) in [("path", json!("old.mp4")), ("size", json!(5))] {
            let mut e = setup();
            let mut request = open(1);
            request[field] = changed;
            e.command(&request);
            reply(&mut e, message());
            assert!(e.picture.check.is_none());
            assert!(!e.requests.iter().any(|r| ty(r) == "getMessageProperties"));
            assert!(e.events.iter().any(|r| r["state"] == "denied"));
        }
    }

    #[test]
    fn picture_requires_message_and_properties_before_ready() {
        let mut e = setup();
        e.picture_command(&open(1));
        assert_eq!(e.requests.last().unwrap()["@type"], "getMessage");
        reply(&mut e, message());
        assert_eq!(e.requests.last().unwrap()["@type"], "getMessageProperties");
        assert!(e.events.is_empty());
        reply(
            &mut e,
            json!({"@type":"messageProperties","can_be_saved":true}),
        );
        assert_eq!(
            e.events.last().unwrap(),
            &json!({"event":"picture","token":1,"state":"ready"})
        );
    }

    fn ready(e: &mut Engine, token: i64) {
        e.picture_command(&open(token));
        reply(e, message());
        reply(e, json!({"@type":"messageProperties","can_be_saved":true}));
        assert_eq!(e.events.last(), Some(&picture_event(token, "ready")));
    }

    #[test]
    fn picture_rejects_unsafe_message_variants() {
        for case in 0..15 {
            let mut e = setup();
            let mut m = message();
            match case {
                0 => m["can_be_saved"] = json!(false),
                1 => m["self_destruct_type"] = json!({"@type":"messageSelfDestructTypeTimer"}),
                2 => m["self_destruct_in"] = json!(1.0),
                3 => m["auto_delete_in"] = json!(5.0),
                4 => m["ephemeral_content"] = json!({"@type":"ephemeralMessageContent"}),
                5 => m["sending_state"] = json!({"@type":"messageSendingStatePending"}),
                6 => {
                    m["scheduling_state"] = json!({"@type":"messageSchedulingStateSendWhenOnline"})
                }
                7 => m["content"]["has_spoiler"] = json!(true),
                8 => m["content"]["is_secret"] = json!(true),
                9 => m["content"]["@type"] = json!("messagePaidMedia"),
                10 => m["content"]["@type"] = json!("messageStory"),
                11 => m["content"]["video"]["video"]["id"] = json!(102),
                12 => {
                    m["content"]["video"]["video"]["local"]["is_downloading_completed"] =
                        json!(false)
                }
                13 => m["content"]["video"]["video"]["local"]["path"] = json!(""),
                14 => {
                    m["content"]["caption"] =
                        json!({"entities":[{"type":{"@type":"textEntityTypeSpoiler"}}]})
                }
                _ => unreachable!(),
            }
            e.picture_command(&open(1));
            reply(&mut e, m);
            assert!(e.requests.is_empty(), "case {case}");
            assert_eq!(
                e.events.last(),
                Some(&picture_event(1, "denied")),
                "case {case}"
            );
        }
    }

    #[test]
    fn picture_rejects_scope_and_local_permission_changes() {
        for case in 0..9 {
            let mut e = setup();
            e.picture_command(&open(1));
            reply(&mut e, message());
            match case {
                0 => e.chats.get_mut(&77).unwrap()["protected"] = json!(true),
                1 => e.chats.get_mut(&77).unwrap()["secret"] = json!(9),
                2 => e.chats.get_mut(&77).unwrap()["timer"] = json!(10),
                3 => e.generation += 1,
                4 => e.chat = 78,
                5 => e.history.rows.get_mut(&5).unwrap()["media"]["file"] = json!(102),
                6 => e.history.rows.get_mut(&5).unwrap()["spoiler"] = json!(true),
                7 => e.history.rows.get_mut(&5).unwrap()["picture"] = json!(false),
                8 => e.foreground = false,
                _ => unreachable!(),
            }
            reply(
                &mut e,
                json!({"@type":"messageProperties","can_be_saved":true}),
            );
            assert_eq!(
                e.events.last(),
                Some(&picture_event(1, "denied")),
                "case {case}"
            );
        }
        for properties in [
            json!({"@type":"messageProperties","can_be_saved":false}),
            json!({"@type":"messageProperties","can_be_saved":true,"has_protected_content_by_other_user":true}),
            json!({"@type":"messageProperties","can_be_saved":true,"has_protected_content_by_current_user":true}),
            json!({"@type":"error","code":400}),
        ] {
            let mut e = setup();
            e.picture_command(&open(1));
            reply(&mut e, message());
            reply(&mut e, properties);
            assert_eq!(e.events.last(), Some(&picture_event(1, "denied")));
        }
    }

    #[test]
    fn picture_tokens_ignore_stale_replies_and_stops() {
        let mut e = setup();
        e.picture_command(&open(1));
        let old = e.requests.pop().unwrap()["@extra"].clone();
        e.picture_command(&open(2));
        let current = e.requests.pop().unwrap()["@extra"].clone();
        let mut stale = message();
        stale["@extra"] = old;
        assert!(e.picture_response(&stale));
        e.picture_command(&json!({"action":"stop","token":1}));
        assert!(e.requests.is_empty());
        let mut m = message();
        m["@extra"] = current;
        assert!(e.picture_response(&m));
        reply(
            &mut e,
            json!({"@type":"messageProperties","can_be_saved":true}),
        );
        e.picture_command(&json!({"action":"stop","token":2}));
        let count = e.events.len();
        e.picture_command(&json!({"action":"stop","token":2}));
        e.picture_command(&open(2));
        assert_eq!(e.events.len(), count);
        assert!(e.requests.is_empty());
        assert!(!e.picture_response(&json!({"@extra":["other",2]})));
    }

    #[test]
    fn picture_background_revokes_on_updates_and_never_flushes_a_stale_ready() {
        let updates = [
            json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}),
            json!({"@type":"updateChatMessageAutoDeleteTime","chat_id":77,"message_auto_delete_time":30}),
            json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[5],"from_cache":false}),
            json!({"@type":"updateMessageContent","chat_id":77,"message_id":5,
                "new_content":{"@type":"messageVideo","has_spoiler":true}}),
            json!({"@type":"updateMessageEphemeralContent","chat_id":77,"message_id":5,
                "ephemeral_content":{"@type":"ephemeralMessageContent"}}),
            json!({"@type":"updateMessageEdited","chat_id":77,"message_id":5}),
            json!({"@type":"updateFile","file":{"id":101,"size":150,
                "local":{"is_downloading_completed":true,"path":"replacement.mp4"}}}),
        ];
        for update in updates {
            let mut e = setup();
            ready(&mut e, 1);
            e.foreground = false;
            e.pause_picture_check();
            assert_eq!(e.events.last(), Some(&picture_event(1, "ready")));
            e.update(&update);
            assert!(!e.events.contains(&picture_event(1, "ready")), "{update}");
            assert!(e.events.contains(&picture_event(1, "stop")), "{update}");
        }
    }

    #[test]
    fn picture_background_cancels_pending_and_ignores_late_response() {
        let mut e = setup();
        e.picture_command(&open(1));
        let extra = e.requests.pop().unwrap()["@extra"].clone();
        e.pause_picture_check();
        e.foreground = false;
        let mut m = message();
        m["@extra"] = extra;
        assert!(e.picture_response(&m));
        assert!(e.requests.is_empty());
        assert_eq!(e.events.last(), Some(&picture_event(1, "stop")));
    }

    #[test]
    fn picture_unrelated_updates_do_not_interrupt_active_session() {
        let mut e = setup();
        ready(&mut e, 1);
        e.foreground = false;
        e.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":78,"has_protected_content":true}));
        e.update(
            &json!({"@type":"updateMessageContent","chat_id":77,"message_id":6,
            "new_content":{"@type":"messageText"}}),
        );
        e.update(&json!({"@type":"updateFile","file":{"id":101,"size":150,
            "local":{"is_downloading_completed":true,"path":"video.mp4"}}}));
        assert!(!e.events.contains(&picture_event(1, "stop")));
    }

    #[test]
    fn picture_checks_command_identity_and_topic() {
        for field in ["chat", "generation", "topic", "id", "file"] {
            let mut e = setup();
            let mut cmd = open(1);
            cmd[field] = json!(999);
            e.picture_command(&cmd);
            assert!(e.requests.is_empty(), "{field}");
            assert_eq!(
                e.events.last(),
                Some(&picture_event(1, "denied")),
                "{field}"
            );
        }
        let mut e = setup();
        e.picture_command(&open(1));
        let mut wrong = message();
        wrong["chat_id"] = json!(78);
        reply(&mut e, wrong);
        assert_eq!(e.events.last(), Some(&picture_event(1, "denied")));
    }

    #[test]
    fn picture_rejects_mismatched_message_topics_and_malformed_files() {
        let check = Check {
            token: 1,
            chat: 77,
            generation: 3,
            topic: 12,
            message: 5,
            file: 101,
            phase: Phase::Message,
            path: "video.mp4".into(),
            size: 150,
        };
        let mut m = message();
        assert!(!ordinary_message(&m, &check));
        m["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":12});
        assert!(ordinary_message(&m, &check));
        m["topic_id"]["forum_topic_id"] = json!(13);
        assert!(!ordinary_message(&m, &check));
        m["topic_id"] = json!({"@type":"messageTopicThread","message_thread_id":12});
        assert!(!ordinary_message(&m, &check));
        m["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":12});
        m["content"]["video"]["video"]["@type"] = json!("localFile");
        assert!(!ordinary_message(&m, &check));
    }

    #[test]
    fn picture_file_update_during_first_check_rejects_late_message() {
        let mut e = setup();
        e.picture_command(&open(1));
        let extra = e.requests.pop().unwrap()["@extra"].clone();
        e.update(&json!({"@type":"updateFile","file":{"id":101,"size":150,
            "local":{"is_downloading_completed":false}}}));
        let mut m = message();
        m["@extra"] = extra;
        assert!(e.picture_response(&m));
        assert!(e.requests.is_empty());
        assert_eq!(e.events.last(), Some(&picture_event(1, "stop")));
    }
}
