use super::*;
use std::time::UNIX_EPOCH;

// The composer waits for Telegram to accept the schedule, not just for a local ID.
#[derive(Default)]
pub(super) struct PendingSchedule {
    chat: i64,
    date: i64,
    local_id: Option<i64>,
    early_results: HashMap<i64, bool>,
}

impl Engine {
    pub(super) fn schedule_text(&mut self, c: &V, req: &mut V, date: i64) -> bool {
        let now = UNIX_EPOCH.elapsed().unwrap_or_default().as_secs() as i64;
        if c["cmd"] != "text"
            || self
                .chats
                .get(&self.chat)
                .is_none_or(|chat| n(&chat["secret"]) != 0)
        {
            self.error("Отложенная отправка недоступна");
            return false;
        }
        if !(now + 60..=now + 367 * 86400).contains(&date) || date > i32::MAX as i64 {
            self.error("Выберите время от одной минуты до 367 дней вперёд");
            return false;
        }
        let token = n(&c["token"]);
        req["@extra"] = json!(["schedule", self.chat, token]);
        req["options"]["@type"] = json!("messageSendOptions");
        req["options"]["scheduling_state"] = json!({
            "@type":"messageSchedulingStateSendAtDate","send_date":date,"repeat_period":0
        });
        self.pending_schedules.insert(
            token,
            PendingSchedule {
                chat: self.chat,
                date,
                ..Default::default()
            },
        );
        true
    }

    fn finish_schedule(&mut self, token: i64, ok: bool) {
        if let Some(p) = self.pending_schedules.remove(&token) {
            self.events
                .push(json!({"event":"sent","chat":p.chat,"token":token,
                "sendAt":p.date,"ok":ok}));
        }
    }

    pub(super) fn schedule_response(&mut self, u: &V) {
        let token = n(&u["@extra"][2]);
        let Some(p) = self.pending_schedules.get_mut(&token) else {
            return;
        };
        if n(&u["@extra"][1]) != p.chat {
            return;
        }
        if ty(u) != "message" || n(&u["chat_id"]) != p.chat || u["scheduling_state"].is_null() {
            self.finish_schedule(token, false);
        } else if ty(&u["sending_state"]) == "messageSendingStatePending" {
            let id = n(&u["id"]);
            p.local_id = Some(id);
            if let Some(ok) = p.early_results.remove(&id) {
                self.finish_schedule(token, ok);
            }
        } else {
            self.finish_schedule(token, u["sending_state"].is_null());
        }
    }

    pub(super) fn schedule_result(&mut self, u: &V) {
        let old = n(&u["old_message_id"]);
        if old == 0 || self.pending_schedules.is_empty() {
            return;
        }
        let chat = n(&u["message"]["chat_id"]);
        let ok = ty(u) == "updateMessageSendSucceeded";
        for (&token, p) in &mut self.pending_schedules {
            if p.chat != chat {
                continue;
            }
            if p.local_id == Some(old) {
                self.finish_schedule(token, ok);
                return;
            }
            if p.local_id.is_none() && p.early_results.len() < 32 {
                // TDLib can deliver the update before the sendMessage response.
                p.early_results.insert(old, ok);
            }
        }
    }
}
