use super::*;
use std::collections::BTreeSet;

#[derive(Clone, Copy, PartialEq)]
enum Action {
    Copy,
    DeleteOptions,
    Delete(bool),
    Forward(i64),
}

pub(super) struct Selection {
    generation: u64,
    token: i64,
    action: Action,
    ids: Vec<i64>,
    pending: BTreeSet<i64>,
    submitted: bool,
    local: bool,
    all: bool,
}

impl Engine {
    pub(super) fn export_allowed(&self) -> bool {
        self.chats
            .get(&self.chat)
            .is_some_and(|chat| n(&chat["secret"]) == 0 && chat["protected"] != true)
    }

    fn copy_selection(&mut self, batch: &Selection) {
        if !self.export_allowed()
            || batch
                .ids
                .iter()
                .any(|id| self.history.rows[id]["spoiler"] == true)
        {
            self.selection_result(
                batch.token,
                tr!(
                    "Не все сообщения можно скопировать",
                    "Not all messages can be copied"
                ),
                None,
            );
            return;
        }
        // Keep both the JNI event and the Android clipboard transaction bounded.
        let mut text = String::new();
        for id in &batch.ids {
            let row = &self.history.rows[id];
            let Some(start) = row["textStart"].as_u64() else {
                continue;
            };
            let part = s(&row["text"]).get(start as usize..).unwrap_or_default();
            if part.is_empty() {
                continue;
            }
            if text.len() + part.len() + usize::from(!text.is_empty()) > 192 * 1024 {
                self.selection_result(
                    batch.token,
                    tr!(
                        "Слишком много текста. Выберите меньше сообщений",
                        "Too much text. Select fewer messages"
                    ),
                    None,
                );
                return;
            }
            if !text.is_empty() {
                text.push('\n');
            }
            text.push_str(part);
        }
        if text.is_empty() {
            self.selection_result(
                batch.token,
                tr!(
                    "В выбранных сообщениях нет текста",
                    "Selected messages contain no text"
                ),
                None,
            );
        } else {
            self.selection_result(batch.token, "", Some((text, &batch.ids)));
        }
    }

    fn selection_result(&mut self, token: i64, error: &str, copy: Option<(String, &[i64])>) {
        let mut result = json!({"event":"selectionResult","chat":self.chat,
            "generation":self.generation,"token":token,"ok":error.is_empty(),"error":error,"text":null});
        if let Some((text, ids)) = copy {
            result["text"] = V::String(text);
            result["copyIds"] = json!(ids);
        }
        self.events.push(result);
    }

    // TDLib can revoke a permission, replace a button or delete a message
    // after a copy was approved but before this frame is handed to Android.
    pub(super) fn guard_clipboard(&mut self) {
        for index in 0..self.events.len() {
            let event = &self.events[index];
            let selection = event["event"] == "selectionResult" && event["text"].is_string();
            let inline = event["event"] == "inlineAnswer" && event["copy"].is_string();
            if !selection && !inline && event["event"] != "copied" {
                continue;
            }
            let allowed = self.foreground
                && !self.closed
                && event["generation"] == self.generation
                && self.export_allowed()
                && if inline {
                    self.inline_copy_current(event)
                } else {
                    let ids: Vec<_> = array(&event["copyIds"]).iter().map(n).collect();
                    event["chat"] == self.chat
                        && self.selectable(&ids)
                        && ids
                            .iter()
                            .all(|id| self.history.rows[id]["spoiler"] != true)
                };
            let event = &mut self.events[index];
            if let Some(fields) = event.as_object_mut() {
                fields.remove("copyIds");
                if inline {
                    fields.remove("source");
                }
            }
            if allowed {
                continue;
            }
            let error = tr!("Копирование запрещено", "Copying is prohibited");
            if selection {
                event["text"] = V::Null;
                event["ok"] = json!(false);
                event["error"] = json!(error);
            } else {
                *event = json!({"event":"error","text":error});
            }
        }
    }

    fn selection_receipt(&mut self, token: i64, error: &str) {
        self.events
            .push(json!({"event":"selectionResult","chat":self.chat,
            "generation":self.generation,"token":token,"ok":error.is_empty(),"error":error,
            "receipt":true}));
    }

    pub(super) fn pause_selection(&mut self) {
        // A background app may receive a result, but must never start a new mutation.
        if let Some(batch) = self.selection.take_if(|batch| !batch.submitted) {
            if matches!(batch.action, Action::Forward(_) | Action::Delete(_)) {
                self.selection_receipt(
                    batch.token,
                    tr!(
                        "Действие отменено до отправки запроса",
                        "Action canceled before the request was sent"
                    ),
                );
            }
        }
    }

    fn selectable(&self, ids: &[i64]) -> bool {
        !ids.is_empty()
            && ids.len() <= WINDOW
            && ids.iter().all(|id| {
                *id > 0
                    && self.history.rows.get(id).is_some_and(|row| {
                        row["pending"] != true
                            && row["timed"] != true
                            && row["ephemeral"] != true
                            && row["ad"] != true
                    })
            })
    }

    pub(super) fn selection_command(&mut self, c: &V) {
        let token = n(&c["token"]);
        if !self.foreground
            || self.auth != "Ready"
            || self.chat == 0
            || c["chat"] != self.chat
            || c["generation"] != self.generation
            || token <= 0
        {
            return;
        }
        // A submitted TDLib operation is not cancellable. Keep its receipt until the
        // result arrives or the conversation changes, even if Android closes selection.
        if self
            .selection
            .as_ref()
            .is_some_and(|s| s.submitted && s.generation == self.generation)
        {
            if c["action"] != "cancel" && token > self.last_selection_token {
                self.last_selection_token = token;
                self.selection_result(
                    token,
                    tr!(
                        "Дождитесь ответа Telegram на предыдущее действие",
                        "Wait for Telegram to respond to the previous action"
                    ),
                    None,
                );
            }
            return;
        }
        if c["action"] == "cancel" {
            if self.selection.as_ref().is_some_and(|s| s.token == token) {
                self.selection = None;
            }
            return;
        }
        let raw = array(&c["ids"]);
        // Android assigns increasing tokens. Only a confirmed delete continues the same request.
        if c["action"] != "delete" && token <= self.last_selection_token {
            return;
        }
        let mut ids: Vec<_> = raw.iter().take(WINDOW + 1).map(n).collect();
        ids.sort_unstable();
        let action = match s(&c["action"]) {
            "copy" => Action::Copy,
            "forward" => Action::Forward(n(&c["target"])),
            "deleteOptions" => Action::DeleteOptions,
            "delete" => {
                let Some(revoke) = c["revoke"].as_bool() else {
                    return;
                };
                let Some(previous) = &self.selection else {
                    return;
                };
                if previous.generation != self.generation
                    || previous.token != token
                    || previous.action != Action::DeleteOptions
                    || !previous.pending.is_empty()
                    || previous.ids != ids
                    || !(if revoke { previous.all } else { previous.local })
                {
                    return;
                }
                Action::Delete(revoke)
            }
            _ => return,
        };
        self.last_selection_token = token;
        self.selection = None;
        if !self.selectable(&ids) || ids.windows(2).any(|p| p[0] == p[1]) {
            self.selection_result(
                token,
                tr!(
                    "Выбранные сообщения изменились",
                    "Selected messages changed"
                ),
                None,
            );
            return;
        }
        self.selection_serial += 1;
        for id in &ids {
            self.send(
                json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,
                "@extra":["selectionCheck",self.generation,self.chat,self.selection_serial,id]}),
            );
        }
        self.selection = Some(Selection {
            token,
            generation: self.generation,
            action,
            pending: ids.iter().copied().collect(),
            submitted: false,
            ids,
            local: true,
            all: true,
        });
    }

    pub(super) fn selection_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        if self.auth != "Ready"
            || extra[1] != self.generation
            || extra[2] != self.chat
            || extra[3] != self.selection_serial
        {
            return;
        }
        if extra[0] == "selectionSent" {
            if let Some(batch) = self.selection.take_if(|batch| batch.submitted) {
                self.selection_sent(u, batch);
            }
            return;
        }
        if !self.foreground {
            return;
        }
        if extra[0] == "selectionMember" {
            let Some(batch) = self.selection.take() else {
                return;
            };
            let Action::Forward(target) = batch.action else {
                return;
            };
            if self.export_allowed()
                && self.selectable(&batch.ids)
                && self.member_can_forward(u, target, &batch.ids)
            {
                self.forward_selection(batch, target);
            } else {
                self.selection_result(
                    batch.token,
                    tr!(
                        "Пересылка в этот чат недоступна",
                        "Forwarding to this chat is unavailable"
                    ),
                    None,
                );
            }
            return;
        }
        let Some(batch) = self.selection.as_mut() else {
            return;
        };
        let token = batch.token;
        if !batch.pending.remove(&n(&extra[4])) {
            return;
        }
        if ty(u) != "messageProperties" {
            self.selection = None;
            self.selection_result(
                token,
                tr!(
                    "Не удалось проверить права на сообщения",
                    "Couldn't check message permissions"
                ),
                None,
            );
            return;
        }
        let protected = protected_message(u);
        if batch.action == Action::Copy && (u["can_be_copied"] != true || !local_save_allowed(u)) {
            self.selection = None;
            self.selection_result(
                token,
                tr!(
                    "Не все сообщения можно скопировать",
                    "Not all messages can be copied"
                ),
                None,
            );
            return;
        }
        if matches!(batch.action, Action::Forward(_))
            && (u["can_be_forwarded"] != true || protected)
        {
            self.selection = None;
            self.selection_result(
                token,
                tr!(
                    "Не все сообщения можно переслать",
                    "Not all messages can be forwarded"
                ),
                None,
            );
            return;
        }
        batch.local &= u["can_be_deleted_only_for_self"] == true;
        batch.all &= u["can_be_deleted_for_all_users"] == true;
        if batch.pending.is_empty() {
            let batch = self.selection.take().unwrap();
            self.selection_checked(batch);
        }
    }

    fn selection_checked(&mut self, mut batch: Selection) {
        let token = batch.token;
        if !self.selectable(&batch.ids) {
            self.selection_result(
                token,
                tr!(
                    "Выбранные сообщения изменились",
                    "Selected messages changed"
                ),
                None,
            );
            return;
        }
        match batch.action {
            Action::Copy => self.copy_selection(&batch),
            Action::Forward(target) => {
                let destination = self.forward_destination(target);
                if !self.export_allowed() || destination.is_none() {
                    self.selection_result(
                        token,
                        tr!("Пересылка недоступна", "Forwarding unavailable"),
                        None,
                    );
                } else if !destination.is_some_and(recipients::is_group_or_channel) {
                    self.forward_selection(batch, target);
                } else if self.me == 0 {
                    self.selection_result(
                        token,
                        tr!("Пересылка недоступна", "Forwarding unavailable"),
                        None,
                    );
                } else {
                    self.send(json!({"@type":"getChatMember","chat_id":target,
                        "member_id":{"@type":"messageSenderUser","user_id":self.me},
                        "@extra":["selectionMember",self.generation,self.chat,self.selection_serial]}));
                    self.selection = Some(batch);
                }
            }
            Action::DeleteOptions => {
                self.events.push(json!({"event":"selectionDeleteChoices","chat":self.chat,
                    "generation":self.generation,"token":token,"local":batch.local,"all":batch.all}));
                self.selection = Some(batch);
            }
            Action::Delete(revoke) => {
                if (revoke && !batch.all) || (!revoke && !batch.local) {
                    self.selection_result(
                        token,
                        tr!(
                            "Не все сообщения можно удалить этим способом",
                            "Not all messages can be deleted this way"
                        ),
                        None,
                    );
                    return;
                }
                batch.submitted = true;
                self.send(json!({"@type":"deleteMessages","chat_id":self.chat,
                    "message_ids":batch.ids,"revoke":revoke,
                    "@extra":["selectionSent",self.generation,self.chat,self.selection_serial]}));
                self.selection = Some(batch);
            }
        }
    }

    fn forward_selection(&mut self, mut batch: Selection, target: i64) {
        batch.submitted = true;
        self.selection_serial += 1;
        self.send(
            json!({"@type":"forwardMessages","chat_id":target,"from_chat_id":self.chat,
            "message_ids":batch.ids,"send_copy":false,"remove_caption":false,
            "@extra":["selectionSent",self.generation,self.chat,self.selection_serial]}),
        );
        self.selection = Some(batch);
    }

    fn selection_sent(&mut self, u: &V, batch: Selection) {
        if matches!(batch.action, Action::Delete(_)) {
            let error = if ty(u) == "ok" {
                ""
            } else {
                tr!("Удаление не подтверждено", "Deletion wasn't confirmed")
            };
            self.selection_receipt(batch.token, error);
            return;
        }
        // TDLib can return a null entry for any message it was unable to forward.
        let total = batch.ids.len();
        let forwarded = if ty(u) == "messages" {
            array(&u["messages"])
                .iter()
                .take(total)
                .filter(|m| {
                    n(&m["id"]) != 0 && ty(&m["sending_state"]) != "messageSendingStateFailed"
                })
                .count()
        } else {
            0
        };
        self.events
            .push(json!({"event":"selectionResult","chat":self.chat,
            "generation":self.generation,"token":batch.token,"ok":forwarded == total,
            "receipt":true,"forwarded":forwarded,"total":total}));
    }
}

#[cfg(test)]
mod tests {
    use super::super::*;

    fn engine() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            me: 42,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"user":77,"secret":0}));
        for (mid, text) in [(12, "Первое"), (23, "Второе")] {
            e.update(
                &json!({"@type":"updateNewMessage","message":{"id":mid,"chat_id":77,
                "content":{"@type":"messageText","text":{"text":text}}}}),
            );
        }
        e
    }

    fn command(e: &mut Engine, action: &str, token: i64) {
        e.command(
            &json!({"cmd":"selection","action":action,"ids":[23,12],"chat":77,
            "generation":3,"token":token,"revoke":true,"target":55}),
        );
    }

    fn props(e: &mut Engine, req: &V, mut rights: V) {
        assert_eq!(ty(req), "getMessageProperties");
        assert_eq!(req["chat_id"], 77);
        rights["@type"] = json!("messageProperties");
        rights["@extra"] = req["@extra"].clone();
        e.update(&rights);
    }

    #[test]
    fn clipboard_delivery_rechecks_protection_even_after_properties_passed() {
        for update in [
            json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}),
            json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[12],"from_cache":false}),
            json!({"@type":"updateMessageEphemeralContent","chat_id":77,"message_id":12,
                "ephemeral_content":{"@type":"ephemeralMessageContent","can_be_saved":false}}),
        ] {
            for batch in [false, true] {
                let mut e = engine();
                if batch {
                    command(&mut e, "copy", 10);
                } else {
                    e.command(&json!({"cmd":"copy","id":12,"chat":77}));
                }
                for check in std::mem::take(&mut e.requests) {
                    props(
                        &mut e,
                        &check,
                        json!({"can_be_copied":true,"can_be_saved":true}),
                    );
                }
                assert!(e
                    .events
                    .iter()
                    .any(|event| s(&event["text"]).contains("Первое")));
                e.update(&update);
                let frame = e.flush();
                assert!(!frame.iter().any(|v| v["event"] == "copied"
                    || (v["event"] == "selectionResult" && v["text"].is_string())));
                if batch {
                    assert!(frame.iter().any(|v| v["event"] == "selectionResult"
                        && v["ok"] == false
                        && v["token"] == 10));
                }
            }
        }
    }

    #[test]
    fn copying_never_exports_protected_hidden_or_oversize_content() {
        for case in [
            "secret",
            "protected",
            "newlyProtected",
            "spoiler",
            "pending",
            "ephemeral",
            "timed",
            "denied",
            "noLocalSave",
            "currentUser",
            "otherUser",
            "gone",
            "huge",
            "expired",
        ] {
            let mut e = engine();
            match case {
                "secret" => e.chats.get_mut(&77).unwrap()["secret"] = json!(9),
                "protected" => e.chats.get_mut(&77).unwrap()["protected"] = json!(true),
                "huge" => e.history.rows.get_mut(&23).unwrap()["text"] = json!("x".repeat(300_000)),
                "spoiler" | "pending" | "timed" | "ephemeral" => {
                    e.history.rows.get_mut(&23).unwrap()[case] = json!(true);
                }
                _ => {}
            }
            command(&mut e, "copy", 10);
            let checks = std::mem::take(&mut e.requests);
            match case {
                "newlyProtected" => e.update(&json!({"@type":"updateChatHasProtectedContent",
                    "chat_id":77,"has_protected_content":true})),
                "gone" => e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,
                    "message_ids":[12],"from_cache":false})),
                "expired" => e.command(&json!({"cmd":"selection","action":"cancel","token":10,
                    "chat":77,"generation":3})),
                _ => {}
            }
            for check in checks {
                props(
                    &mut e,
                    &check,
                    json!({"can_be_copied":case!="denied" || check["message_id"]!=23,
                    "can_be_saved":case!="noLocalSave" || check["message_id"]!=23,
                    "has_protected_content_by_current_user":case=="currentUser",
                    "has_protected_content_by_other_user":case=="otherUser"}),
                );
            }
            assert!(
                e.events
                    .iter()
                    .all(|v| v["text"].is_null() && v["ok"] != true),
                "{case}"
            );
            if case != "expired" {
                assert!(e.events.iter().any(|v| v["ok"] == false), "{case}");
            }
        }
    }

    #[test]
    fn deletion_uses_common_rights_and_rechecks_after_confirmation() {
        for case in [
            "success", "revoked", "mismatch", "noCommon", "stale", "offline",
        ] {
            let mut e = engine();
            command(&mut e, "deleteOptions", 3);
            let checks = std::mem::take(&mut e.requests);
            assert_eq!(checks.len(), 2);
            for req in checks {
                props(
                    &mut e,
                    &req,
                    json!({"can_be_deleted_only_for_self":req["message_id"]==12,
                    "can_be_deleted_for_all_users":case!="noCommon" || req["message_id"]!=12}),
                );
            }
            let choice = e.events.pop().unwrap();
            assert_eq!(choice["event"], "selectionDeleteChoices");
            assert_eq!(choice["local"], false);
            assert_eq!(choice["all"], case != "noCommon");
            assert!(e.requests.is_empty());
            if case == "mismatch" {
                e.command(
                    &json!({"cmd":"selection","action":"delete","ids":[12],"chat":77,
                    "generation":3,"token":3,"revoke":true}),
                );
                assert!(e.requests.is_empty());
                continue;
            }
            command(&mut e, "delete", 3);
            if case == "noCommon" {
                assert!(e.requests.is_empty());
                continue;
            }
            let checks = std::mem::take(&mut e.requests);
            assert_eq!(checks.len(), 2);
            if case == "stale" {
                e.generation += 1;
            }
            for req in checks {
                props(
                    &mut e,
                    &req,
                    json!({"can_be_deleted_for_all_users":
                    case!="revoked" || req["message_id"]!=12}),
                );
            }
            if case == "revoked" || case == "stale" {
                assert!(e.requests.is_empty());
                continue;
            }
            assert_eq!(e.requests.len(), 1);
            let del = e.requests.pop().unwrap();
            assert_eq!(ty(&del), "deleteMessages");
            assert_eq!(del["message_ids"], json!([12, 23]));
            assert_eq!(del["revoke"], true);
            command(&mut e, "delete", 3);
            assert!(e.requests.is_empty());
            e.update(
                &json!({"@type":if case=="offline" {"error"} else {"ok"},"@extra":del["@extra"]}),
            );
            let result = e.events.pop().unwrap();
            assert_eq!(result["ok"], case != "offline");
            assert_eq!(result["token"], 3);
            assert_eq!(
                e.history.rows.len(),
                2,
                "only updateDeleteMessages removes rows"
            );
        }
    }

    #[test]
    fn forwarding_is_one_ordered_request_and_reports_partial_results() {
        for case in [
            "success",
            "protected",
            "secret",
            "denied",
            "partial",
            "error",
            "old",
        ] {
            let mut e = engine();
            e.chats.insert(
                55,
                json!({"id":55,"user":55,"secret":if case=="secret"{9}else{0},"write":true}),
            );
            command(&mut e, "forward", 8);
            let checks = std::mem::take(&mut e.requests);
            if case == "old" {
                e.generation += 1;
            }
            for check in checks {
                props(
                    &mut e,
                    &check,
                    json!({"can_be_forwarded":case!="denied" || check["message_id"]!=12,
                    "has_protected_content_by_other_user":case=="protected"}),
                );
            }
            if matches!(case, "protected" | "secret" | "denied" | "old") {
                assert!(e.requests.is_empty());
                if case != "old" {
                    assert_eq!(e.events.last().unwrap()["ok"], false);
                }
                continue;
            }
            assert_eq!(e.requests.len(), 1);
            let req = e.requests.pop().unwrap();
            assert_eq!(ty(&req), "forwardMessages");
            assert_eq!(req["message_ids"], json!([12, 23]));
            assert_eq!(req["chat_id"], 55);
            assert_eq!(req["from_chat_id"], 77);
            assert_eq!(req["send_copy"], false);
            let second = if case == "partial" {
                V::Null
            } else {
                json!({"id":8})
            };
            e.update(
                &json!({"@type":if case=="error" {"error"} else {"messages"},
                "@extra":req["@extra"],"messages":[{"id":7},second]}),
            );
            let result = e.events.pop().unwrap();
            assert_eq!(result["ok"], case == "success");
            if case == "partial" {
                assert_eq!(result["forwarded"], 1);
            }
            assert!(e.requests.is_empty());
        }
    }

    #[test]
    fn forwarding_mixed_messages_checks_group_media_and_channel_rights() {
        for case in [
            "channel",
            "member",
            "noPhoto",
            "noText",
            "restricted",
            "admin",
            "wrongUser",
            "late",
            "revoked",
        ] {
            let mut e = engine();
            let channel = matches!(case, "admin" | "channel");
            e.chats.insert(55, chat(&json!({"id":55,"type":{"@type":"chatTypeSupergroup",
                "supergroup_id":4,"is_channel":channel},
                "permissions":{"can_send_basic_messages":case!="noText","can_send_photos":case!="noPhoto"}})));
            content(
                e.history.rows.get_mut(&12).unwrap(),
                &json!({"@type":"messagePhoto"}),
            );
            command(&mut e, "forward", 8);
            for check in std::mem::take(&mut e.requests) {
                props(&mut e, &check, json!({"can_be_forwarded":true}));
            }
            let check = e.requests.pop().unwrap();
            assert_eq!(ty(&check), "getChatMember");
            assert_eq!(check["member_id"]["user_id"], 42);
            let status = match case {
                "restricted" => json!({"@type":"chatMemberStatusRestricted","is_member":true,
                    "permissions":{"can_send_basic_messages":true,"can_send_photos":false}}),
                "admin" => {
                    json!({"@type":"chatMemberStatusAdministrator","rights":{"can_post_messages":true}})
                }
                _ => json!({"@type":"chatMemberStatusMember"}),
            };
            if case == "late" {
                e.command(&json!({"cmd":"selection","action":"cancel","chat":77,"generation":3,"token":8}));
            }
            if case == "revoked" {
                e.update(
                    &json!({"@type":"updateChatPermissions","chat_id":55,"permissions":
                    {"can_send_basic_messages":true,"can_send_photos":false}}),
                );
            }
            let reply = json!({"@type":"chatMember","member_id":{"@type":"messageSenderUser",
                "user_id":if case=="wrongUser" {8} else {42}},"status":status,"@extra":check["@extra"]});
            e.update(&reply);
            e.update(&reply);
            assert_eq!(
                e.requests
                    .iter()
                    .filter(|r| ty(r) == "forwardMessages")
                    .count(),
                usize::from(matches!(case, "member" | "admin")),
                "{case}"
            );
        }
    }

    #[test]
    fn command_replays_and_invalid_ids_never_forward_twice() {
        let mut e = engine();
        e.chats
            .insert(55, json!({"id":55,"user":55,"secret":0,"write":true}));
        for (i, ids) in [
            json!([]),
            json!([12, 12]),
            json!([12, 0]),
            json!([12, 34]),
            json!(vec![12; WINDOW + 1]),
        ]
        .into_iter()
        .enumerate()
        {
            e.command(
                &json!({"cmd":"selection","action":"forward","chat":77,"generation":3,
                "token": i+1,"target":55,"ids":ids}),
            );
            assert!(e.requests.is_empty());
        }
        command(&mut e, "forward", 8);
        let checks = std::mem::take(&mut e.requests);
        assert_eq!(checks.len(), 2);
        for req in &checks {
            props(&mut e, req, json!({"can_be_forwarded":true}));
        }
        let req = e.requests.pop().unwrap();
        assert_eq!(ty(&req), "forwardMessages");
        command(&mut e, "forward", 8);
        e.update(&json!({"@type":"error","@extra":req["@extra"]}));
        command(&mut e, "forward", 8);
        for check in &checks {
            props(&mut e, check, json!({"can_be_forwarded":true}));
        }
        assert!(e.requests.is_empty());
    }

    #[test]
    fn export_restrictions_also_apply_if_a_single_message_is_already_being_checked() {
        for case in ["copy", "forward"] {
            let mut e = engine();
            e.chats
                .insert(55, json!({"id":55,"user":55,"secret":0,"write":true}));
            e.command(&json!({"cmd":case,"chat":77,"generation":3,"id":12,"target":55}));
            let check = e.requests.pop().unwrap();
            e.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}));
            props(
                &mut e,
                &check,
                json!({"can_be_copied":true,"can_be_saved":true,"can_be_forwarded":true}),
            );
            assert!(e.events.iter().all(|v| v["event"] != "copied"));
            assert!(e.requests.is_empty());
        }
    }

    fn search_group(can_send_photos: bool) -> Engine {
        let mut e = engine();
        e.command(
            &json!({"cmd":"recipientsSearch","forward":true,"session":9,"serial":1,"query":"Test"}),
        );
        for search in std::mem::take(&mut e.requests) {
            e.update(&json!({"@type":"chats","chat_ids":[55],"@extra":search["@extra"]}));
        }
        let req = e.requests.pop().unwrap();
        assert_eq!(ty(&req), "getChat");
        e.update(&json!({"@type":"chat","id":55,"title":"Test","type":{"@type":"chatTypeBasicGroup","basic_group_id":7},
            "permissions":{"can_send_basic_messages":true,"can_send_photos":can_send_photos},"@extra":req["@extra"]}));
        e.command(&json!({"cmd":"recipientsClose","session":9}));
        assert!(!e.chats.contains_key(&55));
        e
    }

    #[test]
    fn search_results_respect_initial_media_permissions_without_waiting_for_updates() {
        for photo_allowed in [false, true] {
            let mut e = search_group(photo_allowed);
            content(
                e.history.rows.get_mut(&12).unwrap(),
                &json!({"@type":"messagePhoto"}),
            );
            command(&mut e, "forward", 8);
            for check in std::mem::take(&mut e.requests) {
                props(&mut e, &check, json!({"can_be_forwarded":true}));
            }
            let check = e.requests.pop().unwrap();
            assert_eq!(ty(&check), "getChatMember");
            e.update(
                &json!({"@type":"chatMember","member_id":{"@type":"messageSenderUser","user_id":42},
                "status":{"@type":"chatMemberStatusMember"},"@extra":check["@extra"]}),
            );
            assert_eq!(
                e.requests.iter().any(|r| ty(r) == "forwardMessages"),
                photo_allowed
            );
        }
    }

    #[test]
    fn forwarding_rechecks_permissions_for_a_destination_found_only_by_search() {
        let mut e = search_group(true);
        command(&mut e, "forward", 8);
        for check in std::mem::take(&mut e.requests) {
            props(&mut e, &check, json!({"can_be_forwarded":true}));
        }
        let check = e.requests.pop().unwrap();
        assert_eq!(ty(&check), "getChatMember");
        e.update(&json!({"@type":"updateChatPermissions","chat_id":55,"permissions":{"can_send_basic_messages":false}}));
        e.update(
            &json!({"@type":"chatMember","member_id":{"@type":"messageSenderUser","user_id":42},
            "status":{"@type":"chatMemberStatusMember"},"@extra":check["@extra"]}),
        );
        assert!(!e.requests.iter().any(|r| ty(r) == "forwardMessages"));
        assert_eq!(e.events.last().unwrap()["ok"], false);
    }

    #[test]
    fn clearing_highlights_never_withdraws_an_already_submitted_request() {
        for action in ["forward", "delete"] {
            let mut e = engine();
            e.chats
                .insert(55, json!({"id":55,"user":55,"secret":0,"write":true}));
            if action == "delete" {
                command(&mut e, "deleteOptions", 8);
                for check in std::mem::take(&mut e.requests) {
                    props(&mut e, &check, json!({"can_be_deleted_for_all_users":true}));
                }
                e.events.clear();
            }
            command(&mut e, action, 8);
            for check in std::mem::take(&mut e.requests) {
                props(
                    &mut e,
                    &check,
                    json!({"can_be_deleted_for_all_users":true, "can_be_forwarded":true}),
                );
            }
            let request = e.requests.pop().unwrap();
            assert_eq!(
                ty(&request),
                if action == "delete" {
                    "deleteMessages"
                } else {
                    "forwardMessages"
                }
            );
            command(&mut e, "cancel", 8);
            command(&mut e, "forward", 9);
            assert!(e.requests.is_empty());
            let busy = e.events.pop().unwrap();
            assert_eq!(busy["token"], 9);
            assert_eq!(busy["ok"], false);
            if action == "delete" {
                e.command(&json!({"cmd":"foreground","active":false}));
            }
            e.update(
                &json!({"@type":if action=="delete" {"error"} else {"messages"},
                "@extra":request["@extra"], "messages":[{"id":7},null]}),
            );
            let result = e.events.last().unwrap();
            assert_eq!(result["token"], 8);
            assert_eq!(result["receipt"], true);
            assert_eq!(result["ok"], false);
            if action == "forward" {
                assert_eq!(result["forwarded"], 1);
            } else {
                assert_eq!(result["error"], "Удаление не подтверждено");
                e.command(&json!({"cmd":"foreground","active":true}));
                e.requests.clear();
            }
            command(&mut e, "copy", 10);
            assert_eq!(e.requests.len(), 2);
        }
    }

    #[test]
    fn backgrounding_cancels_checks_but_keeps_submitted_receipts() {
        for stage in ["checking", "background", "resumed", "logged_out"] {
            let mut e = engine();
            e.chats
                .insert(55, json!({"id":55,"user":55,"secret":0,"write":true}));
            command(&mut e, "forward", 8);
            let checks = std::mem::take(&mut e.requests);
            if stage != "checking" {
                for check in &checks {
                    props(&mut e, check, json!({"can_be_forwarded":true}));
                }
            }
            let sent = e.requests.pop();
            e.events.clear();
            e.command(&json!({"cmd":"foreground","active":false}));
            if stage == "checking" {
                for check in &checks {
                    props(&mut e, check, json!({"can_be_forwarded":true}));
                }
                assert!(e.selection.is_none());
                assert!(!e.requests.iter().any(|r| ty(r) == "forwardMessages"));
            } else {
                if stage == "resumed" {
                    e.command(&json!({"cmd":"foreground","active":true}));
                    command(&mut e, "forward", 9);
                    assert!(!e.requests.iter().any(|r| ty(r) == "getMessageProperties"));
                } else if stage == "logged_out" {
                    e.command(&json!({"cmd":"logout"}));
                }
                let result = json!({"@type":"messages","@extra":sent.unwrap()["@extra"],
                    "messages":[{"id":7},null]});
                e.update(&result);
                e.update(&result);
            }
            let receipts: Vec<_> = e
                .flush()
                .into_iter()
                .filter(|ev| ev["event"] == "selectionResult" && ev["receipt"] == true)
                .collect();
            if stage == "logged_out" {
                assert!(receipts.is_empty());
                continue;
            }
            assert_eq!(receipts.len(), 1, "{stage}");
            let ev = &receipts[0];
            assert_eq!(ev["token"], 8);
            assert_eq!(ev["ok"], false);
            assert!(ev["text"].is_null());
            if stage == "checking" {
                assert!(!s(&ev["error"]).is_empty());
            } else {
                assert_eq!(ev["forwarded"], 1);
            }
        }
    }

    #[test]
    fn copying_uses_authored_text_and_captions_without_attachment_labels() {
        let mut e = engine();
        for (token, photo, expected) in [
            (1, "Лето\nна даче", "Первое\nЛето\nна даче"),
            (2, "", "Первое"),
        ] {
            content(
                e.history.rows.get_mut(&23).unwrap(),
                &json!({"@type":"messagePhoto","caption":{"text":photo}}),
            );
            command(&mut e, "copy", token);
            for req in std::mem::take(&mut e.requests) {
                props(
                    &mut e,
                    &req,
                    json!({"can_be_copied":true,"can_be_saved":true}),
                );
            }
            let result = e.events.pop().unwrap();
            assert_eq!(result["text"], expected);
        }
        content(
            e.history.rows.get_mut(&12).unwrap(),
            &json!({"@type":"messageDocument","document":{"file_name":"private\nfile.txt"}}),
        );
        command(&mut e, "copy", 3);
        for req in std::mem::take(&mut e.requests) {
            props(
                &mut e,
                &req,
                json!({"can_be_copied":true,"can_be_saved":true}),
            );
        }
        let empty = e.events.pop().unwrap();
        assert_eq!(empty["ok"], false);
        assert!(empty["text"].is_null());
    }

    #[test]
    fn copy_waits_for_every_unique_check_and_preserves_history_order() {
        let mut e = engine();
        command(&mut e, "copy", 10);
        let checks = std::mem::take(&mut e.requests);
        assert_eq!(checks.len(), 2);
        for _ in 0..2 {
            props(
                &mut e,
                &checks[1],
                json!({"can_be_copied":true,"can_be_saved":true}),
            );
            assert!(e.events.is_empty());
        }
        props(
            &mut e,
            &checks[0],
            json!({"can_be_copied":true,"can_be_saved":true}),
        );
        let copy = e.events.pop().unwrap();
        assert_eq!(copy["event"], "selectionResult");
        assert_eq!(copy["text"], "Первое\nВторое");
        assert_eq!(copy["token"], 10);
        assert_eq!(copy["generation"], 3);
        assert_eq!(copy["ok"], true);
    }
}
