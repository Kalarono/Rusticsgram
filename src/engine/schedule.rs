use super::*;
use std::time::UNIX_EPOCH;

pub(super) fn valid_date(date: i64) -> bool {
    let now = UNIX_EPOCH.elapsed().unwrap_or_default().as_secs() as i64;
    (now + 60..=now + 367 * 86400).contains(&date) && date <= i32::MAX as i64
}

pub(super) fn at_date(date: i64) -> V {
    json!({"@type":"messageSchedulingStateSendAtDate","send_date":date,"repeat_period":0})
}

pub(super) fn apply_send_options(c: &V, req: &mut V) -> bool {
    if c["silent"] == true {
        req["options"] = json!({"@type":"messageSendOptions","disable_notification":true});
    }
    if let Some(date) = c.get("sendAt") {
        if !valid_date(n(date)) {
            return false;
        }
        req["options"]["@type"] = json!("messageSendOptions");
        req["options"]["scheduling_state"] = at_date(n(date));
    }
    true
}

#[derive(Clone, Eq, Hash, PartialEq)]
pub(super) enum ScheduleKey {
    Text(i64),
    Upload(String),
}

// Keep the draft or upload until Telegram accepts the schedule.
#[derive(Default)]
pub(super) struct PendingSchedule {
    chat: i64,
    generation: u64,
    date: i64,
    upload_draft: Option<V>,
    local_id: Option<i64>,
    early_results: HashMap<i64, bool>,
}

pub(super) fn upload_draft(c: &V) -> V {
    json!({"event":"retryUpload","kind":c["cmd"],"path":c["file"],
        "chat":c["chat"],"generation":c["generation"],"reply":n(&c["reply"]),
        "duration":n(&c["duration"]),"width":n(&c["width"]).max(n(&c["length"])),
        "height":n(&c["height"]).max(n(&c["length"])),"caption":s(&c["caption"])})
}

impl Engine {
    pub(super) fn delivery_options(&mut self, c: &V, req: &mut V) -> bool {
        let upload = matches!(s(&c["cmd"]), "photo" | "file" | "voice" | "videoNote");
        if (!upload && c["cmd"] != "text")
            || (upload && (!self.foreground || c["generation"] != self.generation))
            || self.chats.get(&self.chat).is_none_or(|chat| {
                n(&chat["secret"]) != 0
                    || (chat["write"] == false
                        && (!upload || chat["mediaOnly"][s(&c["cmd"])] != true))
            })
        {
            self.error(tr!(
                "Этот способ отправки недоступен",
                "This sending method is unavailable"
            ));
            return false;
        }
        if !apply_send_options(c, req) {
            self.error(tr!(
                "Выберите время от одной минуты до 367 дней вперёд",
                "Choose a time between one minute and 367 days from now"
            ));
            return false;
        }
        let Some(date) = c.get("sendAt") else {
            return true;
        };
        let key = if upload {
            req["@extra"] = json!(["scheduleUpload", self.chat, c["file"]]);
            ScheduleKey::Upload(s(&c["file"]).into())
        } else {
            req["@extra"] = json!(["schedule", self.chat, c["token"]]);
            ScheduleKey::Text(n(&c["token"]))
        };
        self.pending_schedules.insert(
            key,
            PendingSchedule {
                chat: self.chat,
                generation: self.generation,
                date: n(date),
                upload_draft: upload.then(|| upload_draft(c)),
                ..Default::default()
            },
        );
        true
    }

    pub(super) fn scheduling_upload(&self) -> bool {
        self.pending_schedules
            .keys()
            .any(|key| matches!(key, ScheduleKey::Upload(_)))
    }

    fn finish_schedule(&mut self, key: ScheduleKey, ok: bool) {
        let Some(p) = self.pending_schedules.remove(&key) else {
            return;
        };
        match key {
            ScheduleKey::Text(token) => self
                .events
                .push(json!({"event":"sent","chat":p.chat,"token":token,
                "sendAt":p.date,"ok":ok})),
            ScheduleKey::Upload(path) => {
                let current = self.chat == p.chat && self.generation == p.generation;
                if current && self.foreground && !ok {
                    if let Some(draft) = p.upload_draft {
                        self.events.push(draft);
                        return;
                    }
                }
                self.events.push(json!({"event":"cleanup","path":path}));
                if current {
                    self.events
                        .push(json!({"event":"scheduledUploadResult","chat":p.chat,
                        "generation":p.generation,"sendAt":p.date,"ok":ok,
                        "reply":p.upload_draft.as_ref().map(|draft|n(&draft["reply"]))}));
                }
            }
        }
    }

    pub(super) fn schedule_response(&mut self, u: &V) {
        let token = if u["@extra"][0] == "scheduleUpload" {
            ScheduleKey::Upload(s(&u["@extra"][2]).into())
        } else {
            ScheduleKey::Text(n(&u["@extra"][2]))
        };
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
        for (token, p) in &mut self.pending_schedules {
            if p.chat != chat {
                continue;
            }
            if p.local_id == Some(old) {
                let key = token.clone();
                self.finish_schedule(key, ok);
                return;
            }
            if p.local_id.is_none() && p.early_results.len() < 32 {
                // TDLib can deliver the update before the sendMessage response.
                p.early_results.insert(old, ok);
            }
        }
    }
}
