use super::*;
use std::collections::{HashMap, HashSet};

#[derive(Default)]
pub(super) struct Recipients {
    session: i64,
    serial: i64,
    forward: bool,
    ids: Vec<i64>,
    pending: HashSet<i64>,
    items: HashMap<i64, V>,
    error: bool,
    active: bool,
    searches: usize,
    fetched: usize,
    truncated: bool,
    forward_ticket: Option<ForwardTicket>,
}

#[derive(Clone, Copy)]
struct ForwardTicket {
    serial: u64,
    generation: u64,
    source: i64,
    message: i64,
    target: i64,
    checked_membership: bool,
}

pub(super) fn is_group_or_channel(row: &V) -> bool {
    n(&row["user"]) == 0 || row["channel"] == true || n(&row["supergroup"]) != 0
}

impl Engine {
    pub(super) fn recipients_search(&mut self, c: &V) {
        let session = n(&c["session"]);
        let serial = n(&c["serial"]);
        if session <= 0 || serial <= 0 {
            return;
        }
        let query = s(&c["query"]).trim();
        let forward = c["forward"] == true;
        let mut state = Recipients {
            session,
            serial,
            forward,
            active: true,
            searches: if query.is_empty() { 1 } else { 2 },
            ..Recipients::default()
        };
        if query.is_empty() && !forward {
            // Reserve every existing folder entry before filling the remaining
            // slots with recent chats. A failed lookup must still allow removal.
            for id in array(&c["selected"]).iter().map(n).filter(|id| *id != 0) {
                if state.items.contains_key(&id) {
                    continue;
                }
                state.ids.push(id);
                state
                    .items
                    .insert(id, json!({"id":id,"title":format!("Чат {id}")}));
                if let Some(row) = self.chats.get(&id) {
                    state.add(row);
                } else if state.fetched < 30 && state.pending.insert(id) {
                    state.fetched += 1;
                    self.send(json!({"@type":"getChat","chat_id":id,"@extra":["recipientChat",session,serial,id]}));
                } else if !state.pending.contains(&id) {
                    state.truncated = true;
                }
            }
        }
        if query.is_empty() {
            let mut rows: Vec<_> = self.chats.values().filter(|v| n(&v["order"]) > 0).collect();
            rows.sort_by_key(|v| std::cmp::Reverse(n(&v["order"])));
            for row in rows.into_iter().take(101) {
                state.add(row);
            }
        }
        self.recipients = state;
        for method in if query.is_empty() {
            vec!["searchChats"]
        } else {
            vec!["searchChats", "searchChatsOnServer"]
        } {
            self.send(
                json!({"@type":method,"query":query,"type_filter":null,"limit":50,
                "@extra":["recipientSearch",session,serial]}),
            );
        }
    }

    pub(super) fn recipients_close(&mut self, session: i64) {
        if self.recipients.session == session {
            self.recipients.active = false;
        }
    }

    // Only the chosen group needs a membership request; list searches never fetch rights.
    pub(super) fn forward_destination(&self, target: i64) -> Option<&V> {
        self.chats
            .get(&target)
            .or_else(|| self.recipients.items.get(&target))
            .filter(|row| {
                target != 0
                    && n(&row["secret"]) == 0
                    && (is_group_or_channel(row) || row["write"] == true)
            })
    }

    pub(super) fn recipient_forward(&mut self, target: i64, mid: i64) {
        self.recipient_forward_serial = self.recipient_forward_serial.wrapping_add(1);
        self.recipients.forward_ticket = None;
        let Some(row) = self.forward_destination(target) else {
            self.error("Пересылка недоступна");
            return;
        };
        let group = is_group_or_channel(row);
        let ticket = ForwardTicket {
            serial: self.recipient_forward_serial,
            generation: self.generation,
            source: self.chat,
            message: mid,
            target,
            checked_membership: false,
        };
        if !group {
            self.check_forward_source(ticket);
            return;
        }
        if self.me == 0 {
            self.error("Не удалось проверить права в чате");
            return;
        }
        self.recipients.forward_ticket = Some(ticket);
        self.send(json!({"@type":"getChatMember","chat_id":target,
            "member_id":{"@type":"messageSenderUser","user_id":self.me},
            "@extra":["recipientForward",ticket.serial,ticket.generation,ticket.source,ticket.message,ticket.target]}));
    }

    pub(super) fn recipient_forward_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        let Some(ticket) = self.recipients.forward_ticket else {
            return;
        };
        if ticket.checked_membership {
            return;
        }
        if n(&extra[1]) != ticket.serial as i64
            || n(&extra[2]) != ticket.generation as i64
            || n(&extra[3]) != ticket.source
            || n(&extra[4]) != ticket.message
            || n(&extra[5]) != ticket.target
            || !self.foreground
            || self.generation != ticket.generation
            || self.chat != ticket.source
            || !self.history.rows.contains_key(&ticket.message)
        {
            return;
        }
        if ty(u) == "error" {
            self.recipients.forward_ticket = None;
            self.error("Не удалось проверить права в чате");
            return;
        }
        if !self.member_can_forward(u, ticket.target, &[ticket.message]) {
            self.recipients.forward_ticket = None;
            self.error("Нет права пересылать сообщения в этот чат");
            return;
        }
        self.check_forward_source(ticket);
    }

    pub(super) fn member_can_forward(&self, u: &V, target: i64, ids: &[i64]) -> bool {
        let Some(row) = self.forward_destination(target) else {
            return false;
        };
        let channel = row["channel"] == true;
        let status = &u["status"];
        let all_allowed = |restricted: bool| {
            ids.iter().all(|id| {
                let Some(message) = self.history.rows.get(id) else {
                    return false;
                };
                let permission = message["sendPermission"]
                    .as_str()
                    .unwrap_or("can_send_basic_messages");
                if restricted {
                    status["permissions"][permission] == true
                } else if permission == "can_send_basic_messages" {
                    row["write"] == true
                } else {
                    !array(&row["deniedMedia"])
                        .iter()
                        .any(|key| key == permission)
                }
            })
        };
        ty(u) == "chatMember"
            && ty(&u["member_id"]) == "messageSenderUser"
            && n(&u["member_id"]["user_id"]) == self.me
            && match ty(status) {
                "chatMemberStatusCreator" => status["is_member"] == true,
                "chatMemberStatusAdministrator" => {
                    !channel || status["rights"]["can_post_messages"] == true
                }
                "chatMemberStatusMember" => !channel && all_allowed(false),
                "chatMemberStatusRestricted" => {
                    !channel && status["is_member"] == true && all_allowed(true)
                }
                _ => false,
            }
    }

    fn check_forward_source(&mut self, ticket: ForwardTicket) {
        self.recipients.forward_ticket = Some(ForwardTicket {
            checked_membership: true,
            ..ticket
        });
        self.send(
            json!({"@type":"getMessageProperties","chat_id":ticket.source,"message_id":ticket.message,
            "@extra":["forwardCheck",ticket.generation,ticket.message,ticket.target,ticket.source,ticket.serial]}),
        );
    }

    pub(super) fn recipient_forward_matches(&self, target: i64, mid: i64, token: &V) -> bool {
        self.recipients.forward_ticket.is_some_and(|ticket| {
            !token.is_null()
                && ticket.serial as i64 == n(token)
                && ticket.generation == self.generation
                && ticket.source == self.chat
                && ticket.message == mid
                && ticket.target == target
                && ticket.checked_membership
        })
    }

    pub(super) fn recipient_forward_allowed(&mut self, target: i64, mid: i64, token: &V) -> bool {
        if !self.recipient_forward_matches(target, mid, token) {
            return false;
        }
        self.recipients.forward_ticket = None;
        self.forward_destination(target).is_some()
    }

    pub(super) fn recipient_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        if !self.recipients.active
            || n(&extra[1]) != self.recipients.session
            || n(&extra[2]) != self.recipients.serial
        {
            return;
        }
        let tag = s(&extra[0]);
        if ty(u) == "error" {
            self.recipients.error = true;
            if tag == "recipientChat" {
                self.recipients.pending.remove(&n(&extra[3]));
            } else {
                self.recipients.searches = self.recipients.searches.saturating_sub(1);
            }
            self.recipient_emit();
            return;
        }
        if tag == "recipientSearch" {
            self.recipients.searches = self.recipients.searches.saturating_sub(1);
            if ty(u) != "chats" {
                self.recipients.error = true;
                self.recipient_emit();
                return;
            }
            for id in array(&u["chat_ids"]).iter().map(n).filter(|id| *id != 0) {
                if let Some(row) = self.chats.get(&id) {
                    self.recipients.add(row);
                } else if self.recipients.fetched < 30 && self.recipients.pending.insert(id) {
                    self.recipients.fetched += 1;
                    self.send(json!({"@type":"getChat","chat_id":id,"@extra":["recipientChat",extra[1],extra[2],id]}));
                } else if !self.recipients.pending.contains(&id) {
                    self.recipients.truncated = true;
                }
            }
        } else if tag == "recipientChat" {
            let id = n(&extra[3]);
            self.recipients.pending.remove(&id);
            if ty(u) == "chat" && n(&u["id"]) == id {
                if let Some(row) = self.chats.get(&id) {
                    self.recipients.add(row);
                } else {
                    let kind = &u["type"];
                    let row = json!({"id":id,"title":clip(s(&u["title"]),128),
                        "secret":n(&kind["secret_chat_id"]), "user":n(&kind["user_id"]),
                        "channel":kind["is_channel"] == true, "supergroup":n(&kind["supergroup_id"]),
                        "write":u["permissions"]["can_send_basic_messages"] != false && kind["is_channel"] != true});
                    self.recipients.add(&row);
                }
            } else {
                self.recipients.error = true;
            }
        }
        self.recipient_emit();
    }

    fn recipient_emit(&mut self) {
        if self.recipients.searches != 0 || !self.recipients.pending.is_empty() {
            return;
        }
        let items: Vec<_> = self
            .recipients
            .ids
            .iter()
            .filter_map(|id| self.recipients.items.get(id))
            .map(|row| json!({"id":row["id"],"title":row["title"]}))
            .collect();
        self.events.push(json!({"event":"recipients","session":self.recipients.session,
            "serial":self.recipients.serial,"items":items,"error":self.recipients.error,"truncated":self.recipients.truncated}));
    }
}

impl Recipients {
    // A search result can be the only copy of a destination, even after the picker closes.
    pub(super) fn update_permissions(&mut self, id: i64, permissions: &V) {
        if let Some(row) = self.items.get_mut(&id) {
            row["write"] =
                json!(permissions["can_send_basic_messages"] == true && row["channel"] != true);
            row["deniedMedia"] = denied_media(permissions);
        }
    }

    fn add(&mut self, row: &V) {
        let id = n(&row["id"]);
        let group = is_group_or_channel(row);
        if id == 0 || (self.forward && (n(&row["secret"]) != 0 || (!group && row["write"] != true)))
        {
            return;
        }
        if !self.items.contains_key(&id) {
            if self.ids.len() >= 100 {
                self.truncated = true;
                return;
            }
            self.ids.push(id);
        }
        self.items.insert(
            id,
            json!({"id":id,"title":row["title"],"secret":row["secret"],"write":row["write"],
            "user":row["user"],"supergroup":row["supergroup"],"channel":row["channel"],"deniedMedia":row["deniedMedia"]}),
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn rejects_stale_responses_and_keeps_search_separate() {
        let mut e = Engine::default();
        e.recipients_search(&json!({"session":1,"serial":1,"query":"a"}));
        e.recipients_search(&json!({"session":1,"serial":2,"query":"b"}));
        e.recipient_response(
            &json!({"@type":"chats","chat_ids":[8],"@extra":["recipientSearch",1,1]}),
        );
        assert!(!e.requests.iter().any(|r| ty(r) == "getChat"));
        assert!(e.results.is_empty());
        e.recipient_response(
            &json!({"@type":"chats","chat_ids":[8],"@extra":["recipientSearch",1,2]}),
        );
        assert_eq!(ty(e.requests.last().unwrap()), "getChat");
    }
    #[test]
    fn existing_folder_selections_take_precedence_over_a_full_recent_list() {
        let mut e = Engine::default();
        for id in 1..=101 {
            e.chats
                .insert(id, json!({"id":id,"order":id,"title":format!("Chat {id}")}));
        }
        e.recipients_search(&json!({"session":4,"serial":5,"query":"","selected":[1,999]}));
        e.recipient_response(
            &json!({"@type":"chats","chat_ids":[101,100],"@extra":["recipientSearch",4,5]}),
        );
        e.recipient_response(
            &json!({"@type":"chat","id":999,"title":"Older","@extra":["recipientChat",4,5,999]}),
        );
        let items = array(&e.events.last().unwrap()["items"]);
        assert_eq!(items[0]["id"], 1);
        assert_eq!(items[1]["title"], "Older");
        assert_eq!(items.len(), 100);
        assert!(e.recipients.truncated);
    }

    #[test]
    fn selected_folder_entries_remain_removable_when_lookups_fail() {
        let mut e = Engine::default();
        let selected: Vec<i64> = (1..=105).collect();
        e.recipients_search(&json!({"session":4,"serial":5,"query":"","selected":selected}));
        assert_eq!(e.recipients.pending.len(), 30);
        for id in 1..=30 {
            e.recipient_response(&json!({"@type":"error","@extra":["recipientChat",4,5,id]}));
        }
        e.recipient_response(
            &json!({"@type":"chats","chat_ids":[],"@extra":["recipientSearch",4,5]}),
        );
        let items = array(&e.events.last().unwrap()["items"]);
        assert_eq!(items.len(), 105);
        assert_eq!(items[104]["id"], 105);
        assert_eq!(items[0]["title"], "Чат 1");
    }

    #[test]
    fn unloaded_chat_stays_out_of_shared_cache_and_close_rejects_replies() {
        let mut e = Engine::default();
        e.recipients_search(&json!({"session":9,"serial":1,"query":"chat","forward":true}));
        e.recipient_response(
            &json!({"@type":"chats","chat_ids":[8],"@extra":["recipientSearch",9,1]}),
        );
        e.recipient_response(
            &json!({"@type":"chats","chat_ids":[],"@extra":["recipientSearch",9,1]}),
        );
        e.recipient_response(
            &json!({"@type":"chat","id":8,"title":"Chat", "type":{"@type":"chatTypePrivate","user_id":8},
            "permissions":{"can_send_basic_messages":true},"@extra":["recipientChat",9,1,8]}),
        );
        assert!(!e.chats.contains_key(&8));
        e.recipient_forward(8, 1);
        assert_eq!(ty(e.requests.last().unwrap()), "getMessageProperties");
        assert_eq!(e.events.last().unwrap()["items"][0]["id"], 8);
        assert!(e.events.last().unwrap()["items"][0].get("write").is_none());
        e.recipients_close(9);
        let count = e.events.len();
        e.recipient_response(&json!({"@type":"error","@extra":["recipientSearch",9,1]}));
        assert_eq!(e.events.len(), count);
    }
    fn group_engine(channel: bool, write: bool) -> Engine {
        let mut e = Engine {
            foreground: true,
            me: 42,
            generation: 4,
            chat: 77,
            ..Engine::default()
        };
        e.chats
            .insert(77, json!({"id":77,"user":77,"secret":0,"write":true}));
        e.chats.insert(
            5,
            json!({"id":5,"user":0,"secret":0,"supergroup":1,"channel":channel,"write":write}),
        );
        e.history.rows.insert(
            8,
            message(
                &json!({"id":8,"content":{"@type":"messageText","text":{"text":"hello"}}}),
                "",
            ),
        );
        e
    }
    fn reply_member(e: &mut Engine, extra: V, status: V) {
        e.recipient_forward_response(&json!({"@type":"chatMember",
            "member_id":{"@type":"messageSenderUser","user_id":42},"status":status,"@extra":extra}));
    }
    #[test]
    fn selected_channel_and_group_rights_are_checked_without_changing_chat() {
        for (channel, write, status, allowed) in [
            (
                true,
                false,
                json!({"@type":"chatMemberStatusAdministrator","rights":{"can_post_messages":true}}),
                true,
            ),
            (
                true,
                false,
                json!({"@type":"chatMemberStatusAdministrator","rights":{"can_post_messages":false}}),
                false,
            ),
            (
                false,
                false,
                json!({"@type":"chatMemberStatusRestricted","is_member":true,"permissions":{"can_send_basic_messages":true}}),
                true,
            ),
            (
                false,
                true,
                json!({"@type":"chatMemberStatusRestricted","is_member":true,"permissions":{"can_send_basic_messages":false}}),
                false,
            ),
            (false, true, json!({"@type":"chatMemberStatusLeft"}), false),
        ] {
            let mut e = group_engine(channel, write);
            let mut chooser = Recipients {
                forward: true,
                ..Recipients::default()
            };
            chooser.add(&e.chats[&5]);
            assert_eq!(chooser.ids, vec![5]);
            e.recipient_forward(5, 8);
            assert_eq!(ty(e.requests.last().unwrap()), "getChatMember");
            let extra = e.requests.last().unwrap()["@extra"].clone();
            reply_member(&mut e, extra, status);
            assert_eq!(
                ty(e.requests.last().unwrap()) == "getMessageProperties",
                allowed
            );
            assert_eq!(e.chats[&5]["write"], json!(write));
        }
        let mut folder = Recipients::default();
        folder.add(&json!({"id":10,"secret":99,"write":false}));
        assert_eq!(folder.ids, vec![10]);
    }
    #[test]
    fn groups_can_allow_photos_when_basic_messages_are_disabled() {
        for status in [
            json!({"@type":"chatMemberStatusMember"}),
            json!({"@type":"chatMemberStatusRestricted","is_member":true,
                "permissions":{"can_send_basic_messages":false,"can_send_photos":true}}),
        ] {
            let mut e = group_engine(false, false);
            e.recipient_forward(5, 8);
            let extra = e.requests.last().unwrap()["@extra"].clone();
            reply_member(&mut e, extra, status.clone());
            assert_eq!(ty(e.requests.last().unwrap()), "getChatMember");
            content(
                e.history.rows.get_mut(&8).unwrap(),
                &json!({"@type":"messagePhoto"}),
            );
            e.recipient_forward(5, 8);
            let extra = e.requests.last().unwrap()["@extra"].clone();
            reply_member(&mut e, extra, status);
            let check = e.requests.last().unwrap().clone();
            assert_eq!(ty(&check), "getMessageProperties");
            e.update(&json!({"@type":"messageProperties","can_be_forwarded":true,"@extra":check["@extra"]}));
            assert_eq!(ty(e.requests.last().unwrap()), "forwardMessages");
        }
    }
    #[test]
    fn stale_permission_and_protected_message_do_not_forward() {
        let mut e = group_engine(true, false);
        e.recipient_forward(5, 8);
        let stale = e.requests.last().unwrap()["@extra"].clone();
        e.recipient_forward(5, 8);
        let current = e.requests.last().unwrap()["@extra"].clone();
        let admin =
            json!({"@type":"chatMemberStatusAdministrator","rights":{"can_post_messages":true}});
        reply_member(&mut e, stale, admin.clone());
        assert_eq!(ty(e.requests.last().unwrap()), "getChatMember");
        reply_member(&mut e, current, admin);
        let check = e.requests.last().unwrap()["@extra"].clone();
        assert_eq!(ty(e.requests.last().unwrap()), "getMessageProperties");
        e.update(&json!({"@type":"messageProperties","can_be_forwarded":false,"@extra":check}));
        assert!(!e.requests.iter().any(|r| ty(r) == "forwardMessages"));
    }
    #[test]
    fn forwarding_excludes_secret_and_unwritable_chats() {
        let mut r = Recipients {
            forward: true,
            ..Recipients::default()
        };
        r.add(&json!({"id":1,"user":1,"secret":1,"write":true}));
        r.add(&json!({"id":2,"user":2,"secret":0,"write":false}));
        r.add(&json!({"id":3,"user":3,"secret":0,"write":true}));
        assert_eq!(r.ids, vec![3]);
    }
}
