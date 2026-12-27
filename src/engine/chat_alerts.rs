use super::*;

#[derive(Default)]
pub(super) struct ChatAlerts {
    serial: u64,
    pending: Option<Pending>,
}

struct Pending {
    profile: i64,
    chat: i64,
    topic: i64,
    generation: u64,
    token: i64,
    serial: u64,
    change: Option<(String, String)>,
    writing: bool,
}

impl Engine {
    pub(super) fn clear_chat_alerts(&mut self) {
        self.chat_alerts.serial = self.chat_alerts.serial.wrapping_add(1);
        self.chat_alerts.pending = None;
    }

    fn chat_alerts_allowed(&self, chat: i64, topic: i64, generation: u64) -> bool {
        self.auth == "Ready"
            && self.foreground
            && self.me > 0
            && chat != 0
            && self.chat == chat
            && self.generation == generation
            && self.topic_id() == topic
            && self.chats.get(&chat).is_some_and(|c| n(&c["secret"]) == 0)
    }

    pub(super) fn chat_alerts_command(&mut self, c: &V) {
        let chat = n(&c["chat"]);
        let topic = n(&c["topic"]);
        let generation = c["generation"].as_u64().unwrap_or_default();
        if !self.chat_alerts_allowed(chat, topic, generation) {
            return;
        }
        let action = s(&c["action"]);
        if action == "close" {
            if self
                .chat_alerts
                .pending
                .as_ref()
                .is_some_and(|p| p.token == n(&c["token"]))
            {
                self.clear_chat_alerts();
            }
            return;
        }
        let change = match action {
            "load" => None,
            "set" => {
                let field = s(&c["field"]);
                let value = s(&c["value"]);
                if !matches!(
                    (field, value),
                    ("mute", "on" | "off" | "default" | "hour" | "day")
                        | ("preview", "on" | "off" | "default")
                ) {
                    return;
                }
                Some((field.to_owned(), value.to_owned()))
            }
            _ => return,
        };
        self.clear_chat_alerts();
        let serial = self.chat_alerts.serial;
        self.chat_alerts.pending = Some(Pending {
            profile: self.me,
            chat,
            topic,
            generation,
            token: n(&c["token"]),
            serial,
            change,
            writing: false,
        });
        let extra = json!(["chatAlerts", serial]);
        if topic == 0 {
            self.send(json!({"@type":"getChat","chat_id":chat,"@extra":extra}));
        } else {
            self.send(json!({"@type":"getForumTopic","chat_id":chat,"forum_topic_id":topic,"@extra":extra}));
        }
    }

    pub(super) fn chat_alerts_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        if s(&extra[0]) != "chatAlerts" {
            return false;
        }
        let Some(p) = self.chat_alerts.pending.as_ref() else {
            return true;
        };
        if extra[1].as_u64() != Some(p.serial) {
            return true;
        }
        if p.profile != self.me || !self.chat_alerts_allowed(p.chat, p.topic, p.generation) {
            self.clear_chat_alerts();
            return true;
        }
        let (chat, topic, generation, token, serial, writing, change) = (
            p.chat,
            p.topic,
            p.generation,
            p.token,
            p.serial,
            p.writing,
            p.change.clone(),
        );
        let mut event = json!({"event":"chatAlerts","chat":chat,"topic":topic,
            "generation":generation,"token":token,"ok":false,
            "stage":if writing {"saved"} else {"settings"}});
        if ty(u) == "error" {
            event["error"] = json!(tr!(
                "Не удалось изменить или загрузить уведомления",
                "Could not load or change notifications"
            ));
        } else if writing {
            if ty(u) == "ok" {
                event["ok"] = json!(true);
            } else {
                event["error"] = json!(tr!("Неожиданный ответ", "Unexpected response"));
            }
        } else {
            let identity_ok = if topic == 0 {
                ty(u) == "chat" && n(&u["id"]) == chat
            } else {
                ty(u) == "forumTopic"
                    && n(&u["info"]["chat_id"]) == chat
                    && n(&u["info"]["forum_topic_id"]) == topic
            };
            let settings = &u["notification_settings"];
            let valid = identity_ok
                && ty(settings) == "chatNotificationSettings"
                && settings["use_default_mute_for"].is_boolean()
                && settings["mute_for"].is_number()
                && settings["use_default_show_preview"].is_boolean()
                && settings["show_preview"].is_boolean();
            if !valid {
                event["error"] = json!(tr!("Неожиданный ответ", "Unexpected response"));
            } else if let Some((field, value)) = change {
                // Keep the entire TDLib settings object, including int64 strings and unrelated fields.
                let mut updated = settings.clone();
                if field == "mute" {
                    updated["use_default_mute_for"] = json!(value == "default");
                    if value != "default" {
                        updated["mute_for"] = json!(match value.as_str() {
                            "on" => i32::MAX,
                            "hour" => 3600,
                            "day" => 86400,
                            _ => 0,
                        });
                    }
                } else {
                    updated["use_default_show_preview"] = json!(value == "default");
                    if value != "default" {
                        updated["show_preview"] = json!(value == "on");
                    }
                }
                self.chat_alerts.pending.as_mut().unwrap().writing = true;
                let req = if topic == 0 {
                    json!({"@type":"setChatNotificationSettings","chat_id":chat,
                        "notification_settings":updated,"@extra":["chatAlerts",serial]})
                } else {
                    json!({"@type":"setForumTopicNotificationSettings","chat_id":chat,"forum_topic_id":topic,
                        "notification_settings":updated,"@extra":["chatAlerts",serial]})
                };
                self.send(req);
                return true;
            } else {
                let seconds = n(&settings["mute_for"]);
                let mute = if settings["use_default_mute_for"] == true {
                    "default"
                } else if seconds == 0 {
                    "off"
                } else if seconds >= 31536000 {
                    "on"
                } else if seconds == 3600 {
                    "hour"
                } else if seconds == 86400 {
                    "day"
                } else {
                    "custom"
                };
                let preview = if settings["use_default_show_preview"] == true {
                    "default"
                } else if settings["show_preview"] == true {
                    "on"
                } else {
                    "off"
                };
                event["ok"] = json!(true);
                event["mute"] = json!(mute);
                event["muteFor"] = json!(seconds);
                event["preview"] = json!(preview);
            }
        }
        self.chat_alerts.pending = None;
        self.events.push(event);
        true
    }
}
#[cfg(test)]
mod tests {
    use super::*;

    fn active() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            me: 42,
            ..Default::default()
        };
        e.chats.insert(77, json!({"id":77,"secret":0}));
        e
    }

    #[test]
    fn changing_preview_fetches_latest_settings_and_preserves_other_fields() {
        let mut e = active();
        e.chat_alerts_command(&json!({"cmd":"chatAlerts","action":"set","chat":77,"topic":0,"generation":3,"token":1,"field":"preview","value":"off"}));
        let req = e.requests.last().unwrap().clone();
        assert_eq!(ty(&req), "getChat");
        let settings = json!({"@type":"chatNotificationSettings","use_default_show_preview":true,"show_preview":true,
            "use_default_mute_for":false,"mute_for":123,"sound_id":"9223372036854775806","other":true});
        assert!(e.chat_alerts_response(
            &json!({"@type":"chat","id":77,"notification_settings":settings,"@extra":req["@extra"]})
        ));
        let set = e.requests.last().unwrap();
        assert_eq!(ty(set), "setChatNotificationSettings");
        assert_eq!(set["notification_settings"]["show_preview"], false);
        assert_eq!(
            set["notification_settings"]["use_default_show_preview"],
            false
        );
        assert_eq!(set["notification_settings"]["mute_for"], 123);
        assert_eq!(
            set["notification_settings"]["sound_id"],
            "9223372036854775806"
        );
        assert_eq!(set["notification_settings"]["other"], true);
    }

    #[test]
    fn topic_changes_use_topic_settings_and_ignore_stale_or_foreign_responses() {
        let mut e = active();
        e.forum = Some(Default::default());
        assert!(e.global_topic(&json!({"info":{"chat_id":77,"forum_topic_id":8,"name":"Topic"}})));
        let generation = e.generation;
        e.chat_alerts_command(
            &json!({"cmd":"chatAlerts","action":"set","chat":77,"topic":8,
            "generation":generation,"token":1,"field":"mute","value":"hour"}),
        );
        let req = e.requests.last().unwrap().clone();
        assert_eq!(ty(&req), "getForumTopic");
        assert_eq!(req["forum_topic_id"], 8);
        let settings = json!({"@type":"chatNotificationSettings","use_default_mute_for":true,"mute_for":0,
            "use_default_show_preview":false,"show_preview":false,"story_sound_id":"9007199254740993"});
        let response = json!({"@type":"forumTopic","info":{"chat_id":77,"forum_topic_id":8},
            "notification_settings":settings,"@extra":req["@extra"]});
        e.me = 43;
        let count = e.requests.len();
        assert!(e.chat_alerts_response(&response));
        assert_eq!(e.requests.len(), count);
        e.me = 42;
        e.chat_alerts_command(
            &json!({"cmd":"chatAlerts","action":"set","chat":77,"topic":8,
            "generation":generation,"token":2,"field":"mute","value":"hour"}),
        );
        let new_req = e.requests.last().unwrap().clone();
        assert!(e.chat_alerts_response(&response));
        assert_eq!(e.requests.last().unwrap(), &new_req);
        let mut fresh = response;
        fresh["@extra"] = new_req["@extra"].clone();
        assert!(e.chat_alerts_response(&fresh));
        let set = e.requests.last().unwrap();
        assert_eq!(ty(set), "setForumTopicNotificationSettings");
        assert_eq!(set["forum_topic_id"], 8);
        assert_eq!(set["notification_settings"]["mute_for"], 3600);
        assert_eq!(set["notification_settings"]["show_preview"], false);
        assert_eq!(
            set["notification_settings"]["story_sound_id"],
            "9007199254740993"
        );
    }

    #[test]
    fn rejects_secret_chats_and_failed_fetch_never_writes() {
        let mut e = active();
        e.chats.get_mut(&77).unwrap()["secret"] = json!(9);
        let cmd = json!({"cmd":"chatAlerts","action":"set","chat":77,"topic":0,"generation":3,
            "token":1,"field":"preview","value":"on"});
        e.chat_alerts_command(&cmd);
        assert!(e.requests.is_empty());
        e.chats.get_mut(&77).unwrap()["secret"] = json!(0);
        e.chat_alerts_command(&cmd);
        let req = e.requests.last().unwrap().clone();
        let count = e.requests.len();
        assert!(e.chat_alerts_response(
            &json!({"@type":"error","code":403,"message":"Denied","@extra":req["@extra"]})
        ));
        assert_eq!(e.requests.len(), count);
        assert_eq!(e.events.last().unwrap()["ok"], false);
    }

    #[test]
    fn mute_and_preview_inheritance_keep_the_other_settings() {
        for (field, value, flag, value_key, expected_flag, expected_value) in [
            (
                "mute",
                "off",
                "use_default_mute_for",
                "mute_for",
                false,
                json!(0),
            ),
            (
                "mute",
                "on",
                "use_default_mute_for",
                "mute_for",
                false,
                json!(i32::MAX),
            ),
            (
                "mute",
                "default",
                "use_default_mute_for",
                "mute_for",
                true,
                json!(123),
            ),
            (
                "preview",
                "on",
                "use_default_show_preview",
                "show_preview",
                false,
                json!(true),
            ),
            (
                "preview",
                "default",
                "use_default_show_preview",
                "show_preview",
                true,
                json!(false),
            ),
        ] {
            let mut e = active();
            e.chat_alerts_command(
                &json!({"cmd":"chatAlerts","action":"set","chat":77,"topic":0,
                "generation":3,"token":1,"field":field,"value":value}),
            );
            let req = e.requests.last().unwrap().clone();
            let settings = json!({"@type":"chatNotificationSettings","use_default_mute_for":false,"mute_for":123,
                "use_default_show_preview":false,"show_preview":false,"sound_id":"9223372036854775806",
                "use_default_sound":false});
            e.chat_alerts_response(&json!({"@type":"chat","id":77,"notification_settings":settings,"@extra":req["@extra"]}));
            let set = e.requests.last().unwrap().clone();
            assert_eq!(set["notification_settings"][flag], expected_flag);
            assert_eq!(set["notification_settings"][value_key], expected_value);
            assert_eq!(
                set["notification_settings"]["sound_id"],
                "9223372036854775806"
            );
            let count = e.requests.len();
            e.chat_alerts_response(
                &json!({"@type":"error","code":403,"message":"Denied","@extra":set["@extra"]}),
            );
            assert_eq!(e.requests.len(), count);
            assert_eq!(e.events.last().unwrap()["stage"], "saved");
            assert_eq!(e.events.last().unwrap()["ok"], false);
        }
    }
}
