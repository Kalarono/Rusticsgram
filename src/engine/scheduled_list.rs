use super::*;

#[derive(Default)]
pub(super) struct ScheduledView {
    token: i64,
    generation: u64,
    items: Vec<V>,
    selected: Option<(V, Option<i64>)>,
}

// TDLib only accepts a repeat period when first sending a message. Never drop it on edit.
fn movable(state: &V) -> bool {
    matches!(
        ty(state),
        "messageSchedulingStateSendAtDate" | "messageSchedulingStateSendWhenOnline"
    ) && n(&state["repeat_period"]) == 0
}

impl Engine {
    fn scheduled_row(&self, m: &V) -> Option<V> {
        let state = &m["scheduling_state"];
        if n(&m["chat_id"]) != self.chat
            || n(&m["id"]) == 0
            || m["is_outgoing"] != true
            || !m["sending_state"].is_null()
            || ty(state).is_empty()
            || !self.matches_topic(&m["topic_id"])
        {
            return None;
        }
        let content = &m["content"];
        let text = if has_spoiler(&content["text"])
            || has_spoiler(&content["caption"])
            || content["has_spoiler"] == true
        {
            tr!("Спойлер", "Spoiler").to_string()
        } else {
            description(content)
        };
        Some(
            json!({"id":m["id"],"state":state,"text":text,"edited":n(&m["edit_date"]),
            "movable":movable(state),"grouped":n(&m["media_album_id"])!=0 || !m["forward_info"].is_null()}),
        )
    }

    pub(super) fn scheduled_command(&mut self, c: &V) {
        let token = n(&c["token"]);
        if self.auth != "Ready"
            || !self.foreground
            || self.chat == 0
            || self.chat != n(&c["chat"])
            || c["generation"] != self.generation
            || self.topic_id() != n(&c["topic"])
            || self.checking_forum
            || (self.forum.is_some() && self.topic_id() == 0)
            || self
                .chats
                .get(&self.chat)
                .is_none_or(|chat| n(&chat["secret"]) != 0)
            || token == 0
        {
            return;
        }
        if c["cmd"] != "scheduledList" {
            let view = &mut self.scheduled_view;
            if view.token != token || view.generation != self.generation {
                return;
            }
            let Some(index) = view.items.iter().position(|row| row["id"] == c["id"]) else {
                return;
            };
            let date = (c["cmd"] == "reschedule").then(|| n(&c["sendAt"]));
            let item = view.items.swap_remove(index);
            if date.is_some_and(|at| !movable(&item["state"]) || !schedule::valid_date(at)) {
                self.scheduled_result(token, true, false);
                return;
            }
            view.selected = Some((item, date));
            view.items.clear();
            self.send(
                json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":c["id"],
                "@extra":["scheduledPermissions",self.generation,self.chat,token]}),
            );
            return;
        }
        self.scheduled_view = ScheduledView {
            token,
            generation: self.generation,
            ..Default::default()
        };
        self.send(
            json!({"@type":"getChatScheduledMessages","chat_id":self.chat,
            "@extra":["scheduledList",self.generation,self.chat,token]}),
        );
    }

    pub(super) fn scheduled_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        let token = n(&extra[3]);
        if !self.foreground
            || self.auth != "Ready"
            || extra[1] != self.generation
            || n(&extra[2]) != self.chat
            || token == 0
            || token != self.scheduled_view.token
        {
            return;
        }
        let tag = s(&extra[0]);
        if tag == "scheduledList" {
            let mut items: Vec<_> = array(&u["messages"])
                .iter()
                .filter_map(|m| self.scheduled_row(m))
                .collect();
            items.sort_by_key(|row| row["state"]["send_date"].as_i64().unwrap_or(i64::MAX));
            self.events.push(
                json!({"event":"scheduledList","chat":self.chat,"generation":self.generation,
                "token":token,"ok":ty(u)=="messages","items":items}),
            );
            self.scheduled_view.items = items;
            return;
        }
        let Some((selected, date)) = self.scheduled_view.selected.as_ref() else {
            return;
        };
        let revoke = u["can_be_deleted_for_all_users"] == true;
        let allowed = if date.is_some() {
            u["can_edit_scheduling_state"] == true
        } else {
            revoke || u["can_be_deleted_only_for_self"] == true
        };
        if tag == "scheduledPermissions" && ty(u) == "messageProperties" && allowed {
            // A message may have been sent or rescheduled from another device.
            self.send(
                json!({"@type":"getChatScheduledMessages","chat_id":self.chat,
                "@extra":["scheduledRecheck",self.generation,self.chat,token,revoke]}),
            );
            return;
        }
        if tag == "scheduledRecheck"
            && ty(u) == "messages"
            && array(&u["messages"]).iter().any(|m| {
                m["id"] == selected["id"] && self.scheduled_row(m).as_ref() == Some(selected)
            })
        {
            if let Some(at) = *date {
                // Permission and list requests may have taken us past the deadline.
                if !schedule::valid_date(at) {
                    self.scheduled_result(token, true, false);
                    return;
                }
                self.send(
                    json!({"@type":"editMessageSchedulingState","chat_id":self.chat,
                    "message_id":selected["id"],"scheduling_state":schedule::at_date(at),
                    "@extra":["scheduledMove",self.generation,self.chat,token]}),
                );
            } else {
                self.send(json!({"@type":"deleteMessages","chat_id":self.chat,
                    "message_ids":[selected["id"]],"revoke":extra[4],
                    "@extra":["scheduledDelete",self.generation,self.chat,token]}));
            }
            return;
        }
        let expected = if date.is_some() {
            "scheduledMove"
        } else {
            "scheduledDelete"
        };
        self.scheduled_result(token, date.is_some(), tag == expected && ty(u) == "ok");
    }

    fn scheduled_result(&mut self, token: i64, moving: bool, ok: bool) {
        self.scheduled_view = Default::default();
        self.events.push(
            json!({"event":if moving {"scheduledMoveResult"} else {"scheduledCancelResult"},
            "chat":self.chat,"generation":self.generation,"token":token,"ok":ok}),
        );
    }
}
