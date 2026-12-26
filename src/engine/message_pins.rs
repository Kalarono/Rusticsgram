use super::*;

impl Engine {
    fn can_change_pin(&self, id: i64, pinned: bool) -> bool {
        self.chats
            .get(&self.chat)
            .is_some_and(|chat| n(&chat["secret"]) == 0)
            && self.history.rows.get(&id).is_some_and(|row| {
                row["pending"] != true
                    && row["timed"] != true
                    && row["ephemeral"] != true
                    && row["pinned"] != pinned
            })
    }

    pub(super) fn pin_message(&mut self, c: &V) {
        let id = n(&c["id"]);
        let Some(pinned) = c["pinned"].as_bool() else {
            return;
        };
        if !self.foreground
            || self.auth != "Ready"
            || self.chat == 0
            || self.chat != n(&c["chat"])
            || c["generation"] != self.generation
            || id <= 0
            || !self.can_change_pin(id, pinned)
            || self.pending_pins.contains_key(&(id, pinned))
        {
            return;
        }
        let private = n(&self.chats[&self.chat]["user"]) != 0;
        let only_self = private && c["onlySelf"] == true;
        self.pin_serial += 1;
        self.pending_pins.insert((id, pinned), self.pin_serial);
        self.send(
            json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,
            "@extra":["pinCheck",self.generation,self.chat,self.pin_serial,id,pinned,only_self]}),
        );
    }

    pub(super) fn pin_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        let id = n(&extra[4]);
        let pinned = extra[5] == true;
        let Some(&serial) = self.pending_pins.get(&(id, pinned)) else {
            return;
        };
        if !self.foreground
            || self.auth != "Ready"
            || extra[1] != self.generation
            || extra[2] != self.chat
            || extra[3] != serial
        {
            return;
        }
        self.pending_pins.remove(&(id, pinned));
        if extra[0] == "pinResult" {
            if ty(u) != "ok" {
                self.error(tr!(
                    "Не удалось изменить закрепление сообщения",
                    "Couldn't change message pin"
                ));
            }
            return;
        }
        if !self.can_change_pin(id, pinned) {
            return;
        }
        if ty(u) != "messageProperties" || u["can_be_pinned"] != true {
            self.error(if ty(u) == "error" {
                tr!(
                    "Не удалось проверить права на закрепление",
                    "Couldn't check pin permissions"
                )
            } else {
                tr!(
                    "Закрепление этого сообщения недоступно",
                    "This message can't be pinned"
                )
            });
            return;
        }
        // Consume each check once. Other messages can still have outstanding checks or results.
        self.pin_serial += 1;
        self.pending_pins.insert((id, pinned), self.pin_serial);
        let mut req = json!({"@type":"unpinChatMessage","chat_id":self.chat,"message_id":id,
            "@extra":["pinResult",self.generation,self.chat,self.pin_serial,id,pinned]});
        if pinned {
            req["@type"] = json!("pinChatMessage");
            req["disable_notification"] = json!(true);
            req["only_for_self"] = extra[6].clone();
        }
        self.send(req);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn engine() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"user":77,"secret":0}));
        e.update(
            &json!({"@type":"updateNewMessage","message":{"id":12,"chat_id":77,
            "is_pinned":false,"content":{"@type":"messageText","text":{"text":"Hello"}}}}),
        );
        e
    }

    fn set_pin(e: &mut Engine, pinned: bool) {
        e.command(&json!({"cmd":"pinMessage","chat":77,"generation":3,"id":12,
            "pinned":pinned,"onlySelf":pinned}));
    }

    fn properties(e: &mut Engine, req: &V, allowed: bool) {
        e.update(
            &json!({"@type":"messageProperties","@extra":req["@extra"],"can_be_pinned":allowed}),
        );
    }

    #[test]
    fn overlapping_pins_keep_both_checks_and_report_each_result_once() {
        let mut e = engine();
        e.update(
            &json!({"@type":"updateNewMessage","message":{"id":13,"chat_id":77,
            "content":{"@type":"messageText","text":{"text":"Second"}}}}),
        );
        set_pin(&mut e, true);
        let first = e.requests.pop().unwrap();
        e.command(&json!({"cmd":"pinMessage","chat":77,"generation":3,"id":13,"pinned":true}));
        let second = e.requests.pop().unwrap();
        properties(&mut e, &second, true);
        properties(&mut e, &first, true);
        assert_eq!(e.requests.len(), 2);
        let pin_first = e.requests.pop().unwrap();
        let pin_second = e.requests.pop().unwrap();
        assert_eq!(pin_first["message_id"], 12);
        assert_eq!(pin_second["message_id"], 13);
        assert_eq!(pin_first["only_for_self"], true);
        assert_eq!(pin_second["only_for_self"], false);
        properties(&mut e, &first, true);
        set_pin(&mut e, true);
        assert!(e.requests.is_empty());
        e.events.clear();
        e.update(&json!({"@type":"ok","@extra":pin_first["@extra"]}));
        let failure = json!({"@type":"error","code":400,"@extra":pin_second["@extra"]});
        e.update(&failure);
        e.update(&failure);
        assert_eq!(e.events.len(), 1);
        assert_eq!(e.events[0]["event"], "error");
        e.command(&json!({"cmd":"pinMessage","chat":77,"generation":3,"id":13,"pinned":true}));
        assert_eq!(ty(&e.requests.pop().unwrap()), "getMessageProperties");
    }

    #[test]
    fn denied_stale_or_replayed_checks_cannot_change_a_pin() {
        let mut e = engine();
        set_pin(&mut e, true);
        let denied = e.requests.pop().unwrap();
        properties(&mut e, &denied, false);
        assert!(e.requests.is_empty());
        assert_eq!(e.events.last().unwrap()["event"], "error");
        properties(&mut e, &denied, true);
        assert!(e.requests.is_empty());

        set_pin(&mut e, true);
        let old = e.requests.pop().unwrap();
        e.command(&json!({"cmd":"foreground","active":false}));
        e.command(&json!({"cmd":"foreground","active":true}));
        e.requests.clear();
        properties(&mut e, &old, true);
        assert!(e.requests.is_empty());
        set_pin(&mut e, true);
        let changed = e.requests.pop().unwrap();
        e.update(
            &json!({"@type":"updateMessageIsPinned","chat_id":77,"message_id":12,"is_pinned":true}),
        );
        properties(&mut e, &changed, true);
        assert!(e.requests.is_empty());
        set_pin(&mut e, false);
        let check = e.requests.pop().unwrap();
        e.generation += 1;
        properties(&mut e, &check, true);
        assert!(e.requests.is_empty());
    }

    #[test]
    fn group_pins_are_quiet_and_failures_never_optimistically_change_history() {
        let mut e = engine();
        e.chats.insert(77, json!({"id":77,"supergroup":9}));
        set_pin(&mut e, true);
        let check = e.requests.pop().unwrap();
        properties(&mut e, &check, true);
        let pin = e.requests.pop().unwrap();
        assert_eq!(pin["only_for_self"], false);
        assert_eq!(pin["disable_notification"], true);
        e.update(&json!({"@type":"error","code":400,"message":"CHAT_ADMIN_REQUIRED","@extra":pin["@extra"]}));
        assert_eq!(e.events.last().unwrap()["event"], "error");
        assert_eq!(e.history.rows[&12]["pinned"], false);
        set_pin(&mut e, true);
        let req = e.requests.pop().unwrap();
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[12]}));
        properties(&mut e, &req, true);
        assert!(e.requests.is_empty());
        let mut e = engine();
        e.chats.get_mut(&77).unwrap()["secret"] = json!(7);
        set_pin(&mut e, true);
        assert!(e.requests.is_empty());
    }

    #[test]
    fn pin_and_unpin_check_rights_and_follow_telegram_updates() {
        let mut e = engine();
        set_pin(&mut e, true);
        let check = e.requests.pop().unwrap();
        assert_eq!(ty(&check), "getMessageProperties");
        assert_eq!(check["message_id"], 12);
        properties(&mut e, &check, true);
        let pin = e.requests.pop().unwrap();
        assert_eq!(ty(&pin), "pinChatMessage");
        assert_eq!(pin["only_for_self"], true);
        assert_eq!(pin["disable_notification"], true);
        assert_eq!(e.history.rows[&12]["pinned"], false);
        e.update(
            &json!({"@type":"updateMessageIsPinned","chat_id":77,"message_id":12,"is_pinned":true}),
        );
        assert_eq!(e.history.rows[&12]["pinned"], true);
        set_pin(&mut e, false);
        let check = e.requests.pop().unwrap();
        properties(&mut e, &check, true);
        let unpin = e.requests.pop().unwrap();
        assert_eq!(ty(&unpin), "unpinChatMessage");
        assert_eq!(unpin["chat_id"], 77);
        assert_eq!(unpin["message_id"], 12);
    }
}
