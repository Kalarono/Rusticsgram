use super::*;

// Keep the authorised URL out of the history, TDLib correlation data and confirmation dialog.
pub(in crate::engine) struct Login {
    source: Pending,
    attempt: i64,
    owner: i64,
    chat: i64,
    domain: String,
    stage: &'static str,
    mode: &'static str,
    bot: i64,
    request_write: bool,
    url: String,
}

impl Login {
    fn current(&self, e: &Engine) -> bool {
        let p = &self.source;
        e.foreground
            && !e.closed
            && e.auth == "Ready"
            && self.owner > 0
            && self.owner == e.me
            && p.generation == e.generation
            && e.chats.get(&e.chat).is_some_and(|c| n(&c["secret"]) == 0)
            && e.inline_target(p.token, p.message)
                .is_some_and(|(chat, row)| {
                    chat == self.chat
                        && row["timed"] != true
                        && row["pending"] != true
                        && row["ephemeral"] != true
                        && row["spoiler"] != true
                        && row["inlineKeyboard"][p.row][p.column] == p.button
                })
    }

    fn request(&self, method: &str) -> V {
        json!({"@type":method,"chat_id":self.chat,"message_id":self.source.message,
            "button_id":self.source.button["buttonId"],"@extra":["botLogin",self.source.serial,method]})
    }

    fn event(&self) -> V {
        let p = &self.source;
        let mut login = json!({"action":self.stage,"mode":self.mode,"serial":p.serial,"attempt":self.attempt,
            "owner":self.owner,"bot":self.bot,"domain":self.domain,"requestWrite":self.request_write});
        if self.stage == "open" {
            login["url"] = json!(self.url);
        }
        json!({"event":"inlineAnswer","token":p.token,"generation":p.generation,"chat":self.chat,
            "source":{"id":p.message,"row":p.row,"column":p.column,"button":p.button},"login":login})
    }
}

impl Engine {
    pub(in crate::engine) fn clear_bot_login(&mut self) {
        self.bot_login = None;
        self.events.retain(|e| e["login"].is_null());
    }

    // One last check after processing the batch. The source may have been replaced
    // by an edit or removed before the Android thread has seen the result.
    pub(in crate::engine) fn guard_bot_login(&mut self) {
        if let Some(login) = &self.bot_login {
            if !login.current(self) {
                self.clear_bot_login();
            } else if matches!(login.stage, "open" | "failed") {
                self.bot_login = None;
            }
        }
    }

    pub(super) fn start_bot_login(&mut self, chat: i64, source: Pending, attempt: i64) {
        let Some(domain) = bot_https_host(s(&source.button["value"])) else {
            return;
        };
        if attempt <= 0 || !source.button["buttonId"].is_i64() {
            return;
        }
        let login = Login {
            source,
            attempt,
            owner: self.me,
            chat,
            domain,
            stage: "getLoginUrlInfo",
            mode: "login",
            bot: 0,
            request_write: false,
            url: String::new(),
        };
        if !login.current(self) {
            return;
        }
        self.clear_bot_login();
        self.inline_serial = login.source.serial;
        self.send(login.request(login.stage));
        self.bot_login = Some(login);
    }

    fn bot_login_dialog(&mut self, login: Login) {
        self.events.push(login.event());
        self.bot_login = Some(login);
    }

    pub(in crate::engine) fn bot_login_command(&mut self, c: &V) {
        // Android knows the attempt before TDLib has returned a serial to the UI.
        // Cancellation must also invalidate a signed URL still in flight.
        let cancel = c["cmd"] == "botLoginCancel";
        let Some(mut login) = self.bot_login.take_if(|l| {
            c["attempt"] == l.attempt
                && (cancel || (l.stage == "review" && c["serial"] == l.source.serial))
        }) else {
            return;
        };
        self.clear_bot_login();
        if cancel || !login.current(self) {
            return;
        }
        if login.mode == "login" {
            login.stage = "getLoginUrl";
            let mut query = login.request(login.stage);
            query["allow_write_access"] = json!(login.request_write && c["allowWrite"] == true);
            self.send(query);
            self.bot_login = Some(login);
        } else {
            login.stage = "open";
            self.bot_login_dialog(login);
        }
    }

    pub(in crate::engine) fn bot_login_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        let Some(mut login) = self.bot_login.take_if(|l| {
            extra[1] == l.source.serial
                && extra[2] == l.stage
                && matches!(l.stage, "getLoginUrlInfo" | "getLoginUrl")
        }) else {
            return;
        };
        if !login.current(self) {
            return;
        }
        let domain = &login.domain;
        let url = s(&u["url"]);
        let same = bot_https_host(url).as_ref() == Some(domain);
        match (login.stage, ty(u)) {
            ("getLoginUrlInfo", "loginUrlInfoRequestConfirmation")
                if same
                    && s(&u["domain"]).eq_ignore_ascii_case(domain)
                    && n(&u["bot_user_id"]) > 0 =>
            {
                login.bot = n(&u["bot_user_id"]);
                login.request_write = u["request_write_access"] == true;
                login.stage = "review";
            }
            ("getLoginUrlInfo", "loginUrlInfoOpen") if same => {
                login.mode = "direct";
                login.url = url.to_owned();
                login.stage = "review";
            }
            ("getLoginUrl", "httpUrl") if same => {
                login.stage = "open";
                login.url = url.to_owned();
            }
            (_, "error") => {
                // TDLib requires ordinary link handling on failure, with a new
                // prompt even if the user previously agreed to authenticate.
                self.inline_serial += 1;
                login.source.serial = self.inline_serial;
                login.bot = 0;
                login.request_write = false;
                login.stage = "review";
                login.mode = "link";
                login.url = s(&login.source.button["value"]).to_owned();
            }
            _ => login.stage = "failed",
        }
        self.bot_login_dialog(login);
    }
}
