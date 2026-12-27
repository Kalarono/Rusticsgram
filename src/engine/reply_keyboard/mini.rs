use super::*;
use std::collections::HashSet;

#[derive(Default)]
pub(in crate::engine) struct MiniState {
    flow: Option<Flow>,
    menu: Menu,
    ticket: u64,
    last: Option<(i64, u64, i64)>,
    launches: HashSet<u64>,
    closed: HashSet<i64>,
}

#[derive(Default)]
struct Menu {
    scope: (i64, i64, u64),
    pending: u64,
    failed: bool,
    available: bool,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Kind {
    Keyboard,
    Inline,
    Menu,
}

impl Kind {
    fn name(self) -> &'static str {
        match self {
            Self::Keyboard => "keyboard",
            Self::Inline => "inline",
            Self::Menu => "menu",
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Action {
    Review,
    Open,
    Send,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Step {
    User,
    Chat,
    Permission,
    Source,
    Review,
    Launch,
    Open,
    Send,
}

struct Flow {
    owner: i64,
    chat: i64,
    generation: u64,
    session: i64,
    kind: Kind,
    source: V,
    url: String,
    host: String,
    label: String,
    action: Action,
    step: Step,
    ticket: u64,
    launch: i64,
    data: String,
}

fn safe_label(label: &str) -> String {
    label
        .chars()
        .filter(|c| {
            !c.is_control()
                && !matches!(c, '\u{061c}' | '\u{200e}' | '\u{200f}' |
                    '\u{2028}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
        })
        .take(128)
        .collect::<String>()
        .trim()
        .to_owned()
}

fn inline_button(keyboard: &V, source: &V) -> bool {
    let (Some(row), Some(col)) = (source["row"].as_u64(), source["column"].as_u64()) else {
        return false;
    };
    row < 16
        && col < 8
        && source["button"]["type"] == "inlineKeyboardButtonTypeWebApp"
        && source["button"]["value"].is_string()
        && keyboard[row as usize][col as usize] == source["button"]
}

impl Flow {
    fn current(&self, e: &Engine) -> bool {
        if self.owner != e.me
            || self.chat != e.chat
            || self.generation != e.generation
            || e.closed
            || !e.can_share_with_bot()
        {
            return false;
        }
        match self.kind {
            Kind::Keyboard => {
                let src = &self.source;
                let (Some(row), Some(col)) = (src["row"].as_u64(), src["column"].as_u64()) else {
                    return false;
                };
                !e.reply_pending()
                    && !e.checking_bot_share()
                    && src["revision"] == e.reply_serial
                    && e.chats
                        .get(&self.chat)
                        .is_some_and(|c| c["replyMarkupMessage"] == src["id"])
                    && e.reply_keyboard.as_ref().is_some_and(|k| {
                        k.message == n(&src["id"])
                            && k.topic.is_null()
                            && row < 12
                            && col < 8
                            && k.rows
                                .get(row as usize)
                                .and_then(|r| r.get(col as usize))
                                .is_some_and(|b| {
                                    b == &src["button"]
                                        && b["enabled"] == true
                                        && b["kind"] == "webApp"
                                })
                    })
            }
            Kind::Inline => e
                .history
                .rows
                .get(&n(&self.source["id"]))
                .is_some_and(|row| {
                    row["timed"] != true
                        && row["pending"] != true
                        && row["ephemeral"] != true
                        && row["spoiler"] != true
                        && inline_button(&row["inlineKeyboard"], &self.source)
                }),
            Kind::Menu => true,
        }
    }

    fn event(&self, stage: &str) -> V {
        json!({"event":"botMini","chat":self.chat,"generation":self.generation,
            "session":self.session,"owner":self.owner,"bot":self.chat,
            "kind":self.kind.name(),"stage":stage})
    }

    fn source_message(&self, e: &Engine, u: &V) -> bool {
        if ty(u) != "message"
            || n(&u["id"]) != n(&self.source["id"])
            || n(&u["chat_id"]) != self.chat
            || !e.private_bot_sender(u)
            || !u["sending_state"].is_null()
            || !u["restriction_info"].is_null()
            || !u["import_info"].is_null()
            || u["content"]["has_spoiler"] == true
        {
            return false;
        }
        match self.kind {
            Kind::Keyboard => {
                let (Some(row), Some(col)) =
                    (self.source["row"].as_u64(), self.source["column"].as_u64())
                else {
                    return false;
                };
                ty(&u["reply_markup"]) == "replyMarkupShowKeyboard"
                    && e.reply_keyboard.as_ref().is_some_and(|k| {
                        (u["reply_markup"]["one_time"] == true) == k.one_time
                            && (u["reply_markup"]["is_persistent"] == true) == k.persistent
                    })
                    && row < 12
                    && col < 8
                    && e.keyboard_rows(u)
                        .get(row as usize)
                        .and_then(|r| r.get(col as usize))
                        .is_some_and(|b| b == &self.source["button"])
            }
            Kind::Inline => inline_button(&inline_keyboard(&u["reply_markup"]), &self.source),
            Kind::Menu => false,
        }
    }

    fn request(&mut self, e: &mut Engine, step: Step, mut req: V) {
        e.bot_mini.ticket = e.bot_mini.ticket.wrapping_add(1).max(1);
        self.ticket = e.bot_mini.ticket;
        self.step = step;
        req["@extra"] = json!(["botMini", self.ticket]);
        e.send(req);
    }

    fn check(&mut self, e: &mut Engine, action: Action) {
        self.action = action;
        self.request(
            e,
            Step::User,
            json!({"@type":"getUser","user_id":self.chat}),
        );
    }

    fn reviewed(&mut self, e: &mut Engine) {
        match self.action {
            Action::Review => {
                self.step = Step::Review;
                let mut event = self.event("review");
                event["domain"] = json!(self.host);
                event["label"] = json!(safe_label(&self.label));
                e.events.push(event);
            }
            Action::Open => {
                let parameters = json!({"@type":"webAppOpenParameters","theme":null,
                    "application_name":"Rusticsgram","mode":{"@type":"webAppOpenModeFullSize"}});
                let req = if self.kind == Kind::Keyboard {
                    json!({"@type":"getWebAppUrl","bot_user_id":self.chat,"url":self.url,"parameters":parameters})
                } else {
                    json!({"@type":"openWebApp","chat_id":self.chat,"bot_user_id":self.chat,
                        "url":self.url,"topic_id":null,"reply_to":null,"parameters":parameters})
                };
                self.request(e, Step::Launch, req);
                if self.kind != Kind::Keyboard {
                    e.bot_mini.launches.insert(self.ticket);
                }
            }
            Action::Send => {
                let data = std::mem::take(&mut self.data);
                self.request(
                    e,
                    Step::Send,
                    json!({"@type":"sendWebAppData",
                    "bot_user_id":self.chat,"button_text":self.label,"data":data}),
                );
            }
        }
    }
}

impl Engine {
    // Cache availability only, never the menu URL or the signed launch address.
    // The full button is independently verified on tap and after confirmation.
    fn mini_scope(&self) -> (i64, i64, u64) {
        (self.me, self.chat, self.generation)
    }

    pub(in crate::engine) fn has_mini_menu(&mut self) -> bool {
        if self.closed || !self.can_share_with_bot() {
            return false;
        }
        if self.bot_mini.menu.scope != self.mini_scope() {
            self.bot_mini.ticket = self.bot_mini.ticket.wrapping_add(1).max(1);
            self.bot_mini.menu = Menu {
                scope: self.mini_scope(),
                pending: self.bot_mini.ticket,
                failed: false,
                available: false,
            };
            self.send(json!({"@type":"getUserFullInfo","user_id":self.chat,
                "@extra":["miniMenu",self.me,self.chat,self.generation,self.bot_mini.ticket]}));
        }
        self.bot_mini.menu.available
    }

    fn set_mini_menu(&mut self, u: &V) {
        let button = &u["bot_info"]["menu_button"];
        let available = ty(u) == "userFullInfo"
            && ty(button) == "botMenuButton"
            && bot_web_app_host(s(&button["url"])).is_some()
            && !safe_label(s(&button["text"])).is_empty();
        self.dirty_history |= available != self.bot_mini.menu.available
            || self.bot_mini.menu.scope != self.mini_scope();
        self.bot_mini.menu = Menu {
            scope: self.mini_scope(),
            pending: 0,
            failed: ty(u) != "userFullInfo",
            available,
        };
    }

    pub(in crate::engine) fn mini_menu_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        if self.bot_mini.menu.pending != 0
            && extra[4] == self.bot_mini.menu.pending
            && self.bot_mini.menu.scope == self.mini_scope()
            && extra[1] == self.me
            && extra[2] == self.chat
            && extra[3] == self.generation
        {
            self.set_mini_menu(u);
        }
    }

    fn mini_close_launch(&mut self, launch: i64) {
        if launch == 0 || !self.bot_mini.closed.insert(launch) {
            return;
        }
        self.send(json!({"@type":"closeWebApp","web_app_launch_id":launch,"@extra":["quiet"]}));
    }

    fn mini_remove_events(&mut self) {
        self.events.retain(|v| v["event"] != "botMini");
    }

    pub(in crate::engine) fn clear_bot_mini(&mut self) {
        let Some(flow) = self.bot_mini.flow.take() else {
            return;
        };
        // A request still in the local queue has never reached TDLib.
        let queued: Vec<u64> = self
            .requests
            .iter()
            .filter_map(|r| {
                (r["@extra"][0] == "botMini" && ty(r) == "openWebApp")
                    .then(|| r["@extra"][1].as_u64())
                    .flatten()
            })
            .collect();
        for ticket in queued {
            self.bot_mini.launches.remove(&ticket);
        }
        self.requests.retain(|r| r["@extra"][0] != "botMini");
        self.mini_remove_events();
        self.mini_close_launch(flow.launch);
        self.events.push(flow.event("closed"));
    }

    fn mini_error(&mut self, flow: Flow) {
        self.mini_remove_events();
        self.mini_close_launch(flow.launch);
        let mut event = flow.event("error");
        event["text"] = json!(tr!(
            "Не удалось проверить мини-приложение бота. Попробуйте ещё раз.",
            "Couldn't verify the bot's mini app. Please try again."
        ));
        self.events.push(event);
    }

    fn mini_prepare(&mut self, c: &V) {
        let Some(session) = c["session"].as_i64().filter(|v| *v > 0) else {
            return;
        };
        if c["chat"] != self.chat
            || c["generation"] != self.generation
            || !self.can_share_with_bot()
            || self.closed
            || self.bot_mini.launches.len() >= 64
            || self.bot_mini.last.is_some_and(|(owner, generation, last)| {
                owner == self.me && generation == self.generation && session <= last
            })
        {
            return;
        }
        let kind = match s(&c["kind"]) {
            "keyboard" => Kind::Keyboard,
            "inline" => Kind::Inline,
            "menu" if c["source"].is_null() => Kind::Menu,
            _ => return,
        };
        let source = c["source"].clone();
        let (url, label) = if kind == Kind::Menu {
            (String::new(), String::new())
        } else {
            let button = &source["button"];
            if n(&source["id"]) <= 0
                || !button["text"].is_string()
                || (kind == Kind::Keyboard
                    && (button["kind"] != "webApp" || button["enabled"] != true))
                || (kind == Kind::Inline && button["type"] != "inlineKeyboardButtonTypeWebApp")
            {
                return;
            }
            (
                s(&button["value"]).to_owned(),
                s(&button["text"]).to_owned(),
            )
        };
        let host = bot_web_app_host(&url).unwrap_or_default();
        if kind != Kind::Menu && (host.is_empty() || safe_label(&label).is_empty()) {
            return;
        }
        let mut flow = Flow {
            owner: self.me,
            chat: self.chat,
            generation: self.generation,
            session,
            kind,
            source,
            url,
            host,
            label,
            action: Action::Review,
            step: Step::User,
            ticket: 0,
            launch: 0,
            data: String::new(),
        };
        if !flow.current(self) {
            return;
        }
        self.clear_bot_mini();
        self.mini_remove_events();
        self.bot_mini.last = Some((self.me, self.generation, session));
        flow.check(self, Action::Review);
        self.bot_mini.flow = Some(flow);
    }

    pub(in crate::engine) fn bot_mini_command(&mut self, c: &V) {
        match s(&c["cmd"]) {
            "botMiniPrepare" => return self.mini_prepare(c),
            "botMiniClose" | "botMiniOpen" | "botMiniSend" => {}
            _ => return,
        }
        if !self
            .bot_mini
            .flow
            .as_ref()
            .is_some_and(|f| c["session"] == f.session)
        {
            return;
        }
        if c["cmd"] == "botMiniClose" {
            self.clear_bot_mini();
            return;
        }
        let Some(mut flow) = self.bot_mini.flow.take() else {
            return;
        };
        if !flow.current(self) {
            self.bot_mini.flow = Some(flow);
            self.clear_bot_mini();
            return;
        }
        match (s(&c["cmd"]), flow.step) {
            ("botMiniOpen", Step::Review)
                if flow.kind == Kind::Keyboard || c["allowMessage"] == true =>
            {
                flow.check(self, Action::Open)
            }
            ("botMiniSend", Step::Open) if flow.kind == Kind::Keyboard => {
                let Some(data) = c["data"]
                    .as_str()
                    .filter(|v| (1..=4096).contains(&v.len()) && !v.contains('\0'))
                else {
                    self.bot_mini.flow = Some(flow);
                    return;
                };
                flow.data = data.to_owned();
                flow.check(self, Action::Send);
            }
            _ => {
                self.bot_mini.flow = Some(flow);
                return;
            }
        }
        self.bot_mini.flow = Some(flow);
    }

    pub(in crate::engine) fn bot_mini_response(&mut self, u: &V) {
        let ticket = u["@extra"][1].as_u64().unwrap_or_default();
        let launch_response = self.bot_mini.launches.remove(&ticket);
        let launch = if launch_response && ty(u) == "webAppInfo" {
            n(&u["launch_id"])
        } else {
            0
        };
        let Some(mut flow) = self.bot_mini.flow.take_if(|f| f.ticket == ticket) else {
            self.mini_close_launch(launch);
            return;
        };
        if !flow.current(self) {
            self.mini_close_launch(launch);
            self.bot_mini.flow = Some(flow);
            self.clear_bot_mini();
            return;
        }
        match flow.step {
            Step::User
                if ty(u) == "user"
                    && n(&u["id"]) == flow.chat
                    && ty(&u["type"]) == "userTypeBot"
                    && u["type"]["is_guard"] != true
                    && u["have_access"] == true
                    && u["restriction_info"].is_null()
                    && n(&u["paid_message_star_count"]) == 0 =>
            {
                flow.request(
                    self,
                    Step::Chat,
                    json!({"@type":"getChat","chat_id":flow.chat}),
                );
            }
            Step::Chat
                if ty(u) == "chat"
                    && n(&u["id"]) == flow.chat
                    && ty(&u["type"]) == "chatTypePrivate"
                    && n(&u["type"]["user_id"]) == flow.chat
                    && u["block_list"].is_null()
                    && u["permissions"]["can_send_basic_messages"] == true
                    && (flow.kind != Kind::Keyboard
                        || u["reply_markup_message_id"] == flow.source["id"]) =>
            {
                flow.request(
                    self,
                    Step::Permission,
                    json!({"@type":"canSendMessageToUser",
                    "user_id":flow.chat,"only_local":false}),
                );
            }
            Step::Permission if ty(u) == "canSendMessageToUserResultOk" => {
                let req = if flow.kind == Kind::Menu {
                    json!({"@type":"getUserFullInfo","user_id":flow.chat})
                } else {
                    json!({"@type":"getMessage","chat_id":flow.chat,"message_id":flow.source["id"]})
                };
                flow.request(self, Step::Source, req);
            }
            Step::Source => {
                if flow.kind == Kind::Menu {
                    self.set_mini_menu(u);
                    let button = &u["bot_info"]["menu_button"];
                    let url = s(&button["url"]);
                    let label = s(&button["text"]);
                    let Some(host) = bot_web_app_host(url).filter(|_| {
                        ty(u) == "userFullInfo"
                            && ty(button) == "botMenuButton"
                            && !safe_label(label).is_empty()
                    }) else {
                        return self.mini_error(flow);
                    };
                    if flow.action != Action::Review && (flow.url != url || flow.label != label) {
                        return self.mini_error(flow);
                    }
                    flow.url = url.to_owned();
                    flow.host = host;
                    flow.label = label.to_owned();
                } else if !flow.source_message(self, u) {
                    return self.mini_error(flow);
                }
                flow.reviewed(self);
            }
            Step::Launch => {
                let result = if flow.kind == Kind::Keyboard && ty(u) == "webAppUrl" {
                    Some(s(&u["url"]))
                } else if flow.kind != Kind::Keyboard
                    && launch_response
                    && launch != 0
                    && ty(&u["url"]) == "webAppUrl"
                {
                    Some(s(&u["url"]["url"]))
                } else {
                    None
                };
                flow.launch = launch;
                let Some(url) =
                    result.filter(|url| bot_web_app_host(url).as_ref() == Some(&flow.host))
                else {
                    return self.mini_error(flow);
                };
                flow.step = Step::Open;
                self.mini_remove_events();
                let mut event = flow.event("open");
                event["domain"] = json!(flow.host);
                event["url"] = json!(url);
                self.events.push(event);
            }
            Step::Send if ty(u) == "ok" => {
                if flow.kind == Kind::Keyboard
                    && self.reply_keyboard.as_ref().is_some_and(|k| k.one_time)
                {
                    self.hide_one_time_keyboard(flow.chat, n(&flow.source["id"]));
                }
                self.mini_remove_events();
                self.events.push(flow.event("sent"));
                self.mini_close_launch(flow.launch);
                return;
            }
            _ => {
                self.mini_close_launch(launch);
                return self.mini_error(flow);
            }
        }
        self.bot_mini.flow = Some(flow);
    }

    pub(in crate::engine) fn guard_bot_mini(&mut self) {
        if self
            .bot_mini
            .flow
            .as_ref()
            .is_some_and(|f| !f.current(self))
        {
            self.clear_bot_mini();
        }
    }

    pub(in crate::engine) fn retry_mini_menu(&mut self) {
        let menu = &self.bot_mini.menu;
        // A successful lookup without a button is authoritative. Retry only
        // a failed or interrupted connection, never every history redraw.
        if menu.scope == self.mini_scope() && (menu.failed || menu.pending != 0) {
            self.bot_mini.menu = Menu::default();
            self.dirty_history = true;
        }
    }

    pub(in crate::engine) fn bot_mini_update(&mut self, u: &V) {
        if ty(u) == "updateUserFullInfo"
            && self.chat > 0
            && n(&u["user_id"]) == self.chat
            && self.can_share_with_bot()
        {
            self.set_mini_menu(&u["user_full_info"]);
        }
        let Some(flow) = self.bot_mini.flow.as_ref() else {
            return;
        };
        let kind = ty(u);
        if kind == "updateWebAppMessageSent"
            && flow.launch != 0
            && n(&u["web_app_launch_id"]) == flow.launch
        {
            let flow = self.bot_mini.flow.take().unwrap();
            self.mini_remove_events();
            self.events.push(flow.event("sent"));
            self.mini_close_launch(flow.launch);
            return;
        }
        let source = n(&flow.source["id"]);
        let revoke = match kind {
            "updateMessageEdited" | "updateMessageContent" | "updateMessageEphemeralContent" => {
                n(&u["chat_id"]) == flow.chat && source > 0 && n(&u["message_id"]) == source
            }
            "updateDeleteMessages" => {
                n(&u["chat_id"]) == flow.chat
                    && source > 0
                    && array(&u["message_ids"]).iter().any(|id| n(id) == source)
            }
            "updateChatReplyMarkup" => n(&u["chat_id"]) == flow.chat && flow.kind == Kind::Keyboard,
            "updateChatBlockList" => n(&u["chat_id"]) == flow.chat && !u["block_list"].is_null(),
            "updateChatPermissions" => {
                n(&u["chat_id"]) == flow.chat && u["permissions"]["can_send_basic_messages"] != true
            }
            "updateUser" => {
                n(&u["user"]["id"]) == flow.chat
                    && (ty(&u["user"]["type"]) != "userTypeBot"
                        || u["user"]["have_access"] != true
                        || !u["user"]["restriction_info"].is_null()
                        || n(&u["user"]["paid_message_star_count"]) != 0
                        || u["user"]["type"]["is_guard"] == true)
            }
            "updateUserFullInfo" => {
                // getUserFullInfo can itself trigger this update. Revoke a reviewed
                // menu only when the actual button changed or disappeared.
                let button = &u["user_full_info"]["bot_info"]["menu_button"];
                flow.kind == Kind::Menu
                    && n(&u["user_id"]) == flow.chat
                    && !flow.url.is_empty()
                    && (ty(button) != "botMenuButton"
                        || button["url"] != flow.url
                        || button["text"] != flow.label)
            }
            _ => false,
        };
        if revoke {
            self.clear_bot_mini();
        }
    }
}
