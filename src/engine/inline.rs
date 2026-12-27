use super::*;

mod login;
pub(super) use login::Login;

pub(super) struct Pending {
    generation: u64,
    token: i64,
    pub(super) serial: u64,
    message: i64,
    row: usize,
    column: usize,
    button: V,
}

impl Engine {
    fn inline_target(&self, token: i64, message: i64) -> Option<(i64, &V)> {
        if token != 0 {
            return self.comment_inline_target(token, message);
        }
        if self.comments.is_some() {
            return None;
        }
        Some((self.chat, self.history.rows.get(&message)?))
    }

    pub(super) fn click_inline(&mut self, command: &V) {
        if !self.foreground || self.chat == 0 {
            return;
        }
        let token = n(&command["thread"]);
        if token == 0
            && (self.chat != n(&command["chat"])
                || self.generation != command["generation"].as_u64().unwrap_or_default())
        {
            return;
        }
        let message = n(&command["id"]);
        let Some((chat, row)) = self.inline_target(token, message) else {
            return;
        };
        if row["pending"] == true || row["ephemeral"] == true || row["timed"] == true {
            return;
        }
        let indexes = (command["row"].as_u64(), command["column"].as_u64());
        let (Some(row_index), Some(column)) = indexes else {
            return;
        };
        if row_index >= 16 || column >= 8 {
            return;
        }
        let button = &row["inlineKeyboard"][row_index as usize][column as usize];
        if !button.is_object() || button != &command["button"] {
            return;
        }
        let Some(value) = button["value"].as_str() else {
            return;
        };
        let serial = self.inline_serial + 1;
        let pending = || Pending {
            generation: self.generation,
            token,
            serial,
            message,
            row: row_index as usize,
            column: column as usize,
            button: button.clone(),
        };
        match s(&button["type"]) {
            "inlineKeyboardButtonTypeLoginUrl" => {
                let source = pending();
                self.start_bot_login(chat, source, n(&command["loginAttempt"]));
            }
            "inlineKeyboardButtonTypeCallback" => {
                if self.inline_pending.as_ref().is_some_and(|pending| {
                    pending.generation == self.generation && pending.token == token
                }) {
                    return;
                }
                let request = json!({"@type":"getCallbackQueryAnswer","chat_id":chat,"message_id":message,
                    "payload":{"@type":"callbackQueryPayloadData","data":value},
                    "@extra":["inlineAnswer",self.generation,chat,message,token,serial]});
                self.inline_pending = Some(pending());
                self.inline_serial = serial;
                self.send(request);
            }
            "inlineKeyboardButtonTypeUrl" if !value.is_empty() => {
                self.events.push(json!({"event":"inlineAnswer","chat":chat,"generation":self.generation,"token":token,"url":value,
                    "source":{"id":message,"row":row_index,"column":column,"button":button}}));
            }
            "inlineKeyboardButtonTypeCopyText" if !value.is_empty() => {
                if !self.export_allowed() || (token != 0 && !self.comment_copy_allowed(token)) {
                    self.error(tr!("Копирование запрещено", "Copying is prohibited"));
                    return;
                }
                // A bot can protect a single message even in an unprotected chat.
                self.inline_copy_pending = Some(pending());
                self.inline_serial = serial;
                self.send(
                    json!({"@type":"getMessageProperties","chat_id":chat,"message_id":message,
                    "@extra":["inlineCopy",self.generation,chat,message,token,serial]}),
                );
            }
            _ => {}
        }
    }

    pub(super) fn inline_copy_current(&self, event: &V) -> bool {
        let token = n(&event["token"]);
        let source = &event["source"];
        let Some((chat, row)) = self.inline_target(token, n(&source["id"])) else {
            return false;
        };
        let button =
            &row["inlineKeyboard"][n(&source["row"]) as usize][n(&source["column"]) as usize];
        event["chat"] == chat
            && (token == 0 || self.comment_copy_allowed(token))
            && row["pending"] != true
            && row["timed"] != true
            && row["ephemeral"] != true
            && button == &source["button"]
            && button["value"] == event["copy"]
    }

    pub(super) fn inline_answer(&mut self, value: &V) {
        let extra = &value["@extra"];
        let generation = extra[1].as_u64().unwrap_or_default();
        let chat = n(&extra[2]);
        let token = n(&extra[4]);
        let serial = extra[5].as_u64().unwrap_or_default();
        let copy = extra[0] == "inlineCopy";
        let slot = if copy {
            &mut self.inline_copy_pending
        } else {
            &mut self.inline_pending
        };
        let Some(pending) = slot.take_if(|pending| {
            pending.generation == generation
                && pending.token == token
                && pending.serial == serial
                && pending.message == n(&extra[3])
        }) else {
            return;
        };
        if !self.foreground
            || generation != self.generation
            || !self
                .inline_target(token, pending.message)
                .is_some_and(|(target, row)| {
                    target == chat
                        && row["timed"] != true
                        && row["ephemeral"] != true
                        && row["pending"] != true
                        && row["inlineKeyboard"][pending.row][pending.column] == pending.button
                })
        {
            return;
        }
        if copy {
            if !local_save_allowed(value)
                || !self.export_allowed()
                || (token != 0 && !self.comment_copy_allowed(token))
            {
                self.error(tr!("Копирование запрещено", "Copying is prohibited"));
                return;
            }
            self.events.push(json!({"event":"inlineAnswer","chat":chat,"generation":self.generation,
                "token":token,"copy":pending.button["value"],
                "source":{"id":pending.message,"row":pending.row,"column":pending.column,"button":pending.button}}));
            return;
        }
        if ty(value) != "callbackQueryAnswer" {
            self.events.push(
                json!({"event":"inlineAnswer","chat":chat,"generation":self.generation,"token":token,
                "text":tr!("Бот не ответил на кнопку", "Bot didn't respond to the button")}),
            );
            return;
        }
        let url = s(&value["url"]);
        self.events.push(
            json!({"event":"inlineAnswer","chat":chat,"generation":self.generation,"token":token,
            "text":clip(s(&value["text"]),512),"alert":value["show_alert"]==true,
            "source":{"id":pending.message,"row":pending.row,"column":pending.column,"button":pending.button},
            "url":if url.len()<=4096 {url} else {""}}),
        );
    }
}
