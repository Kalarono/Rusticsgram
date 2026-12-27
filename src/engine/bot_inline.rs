use super::*;

mod preview;
mod resolve;
mod results;
mod send;
mod topics;

const MAX_ITEMS: usize = 100;
const MAX_PAGES: usize = 10;

// TDLib's switch button carries a query and target filter, but no bot ID.
// A channel post is actionable only if the message identifies an inline bot.
// Keep the original cells so callbacks on neighbouring buttons retain their indices.
pub(super) fn restrict_switch(row: &mut V) {
    if row["inlineKeyboard"].is_null()
        || ((n(&row["senderUser"]) > 0 || row["viaInlineBot"] == true)
            && row["businessBot"] != true
            && row["forward"].is_null()
            && row["pending"] != true
            && row["timed"] != true
            && row["ephemeral"] != true
            && row["spoiler"] != true)
    {
        return;
    }
    if let Some(lines) = row["inlineKeyboard"].as_array_mut() {
        for buttons in lines.iter_mut().filter_map(V::as_array_mut) {
            for button in buttons {
                if button["type"] == "inlineKeyboardButtonTypeSwitchInline" {
                    button["value"] = V::Null;
                }
            }
        }
    }
}

fn unavailable() -> &'static str {
    tr!(
        "Не удалось проверить бота или получателя",
        "Could not verify the bot or recipient"
    )
}

type Checked = Result<(), &'static str>;

#[derive(PartialEq, Eq, Clone, Copy)]
enum Step {
    Resolve,
    Source,
    Bot,
    Target,
    TargetGroup,
    TopicList,
    ChooseTopic,
    ChosenTopic,
    Recipient,
    RecipientPermission,
    Review,
    Query,
    Results,
    Preview,
    Confirm,
    Permission,
    Group,
    FinalChat,
    Topic,
    Send,
    Delivery,
    Finished,
}

#[derive(Clone)]
struct Selection {
    query: i64,
    result: String,
    permission: String,
    target: i64,
    topic: i64,
    topic_name: String,
}

pub(super) struct Session {
    owner: i64,
    chat: i64,
    generation: u64,
    topic: i64,
    destination_topic_id: i64,
    destination_name: String,
    topic_choices: HashMap<i64, String>,
    topic_offset: (i64, i64, i64),
    topic_pages: usize,
    session: i64,
    source: Option<V>,
    username: String,
    bot: i64,
    needs_location: bool,
    query: String,
    target: i64,
    title: String,
    kind: &'static str,
    group: i64,
    elevated: bool,
    permissions: Option<V>,
    group_update: Option<V>,
    recipient_update: Option<V>,
    recipient_privacy: Option<(bool, bool, bool)>,
    target_forum: Option<bool>,
    group_checked: bool,
    offsets: Vec<String>,
    pages: Vec<Vec<Selection>>,
    selection: Option<Selection>,
    preview: Option<preview::Preview>,
    step: Step,
    ticket: u64,
    pending: i64,
    early: HashMap<i64, bool>,
}

impl Session {
    fn active(&self, e: &Engine) -> bool {
        self.owner == e.me
            && self.owner > 0
            && self.chat == e.chat
            && self.generation == e.generation
            && self.topic == e.topic_id()
            && (self.target != self.chat
                || self.topic == 0
                || e.topic_snapshot()
                    .is_some_and(|t| s(&t["title"]) == self.destination_name))
            && e.auth == "Ready"
            && !e.closed
            && e.foreground
            && e.comments.is_none()
            && e.chats
                .get(&self.chat)
                .is_some_and(|c| n(&c["secret"]) == 0 && c["direct"] != true)
    }

    fn current(&self, e: &Engine) -> bool {
        self.active(e)
            && (self.target != self.chat
                || (e.composer_chat().is_some_and(|c| {
                    if c["channel"] == true {
                        c["inlinePost"] == true
                    } else {
                        can_send_composition(&c, "sticker")
                    }
                }) && e.topic_snapshot().is_none_or(|t| !e.topic_read_only(t))))
            && self.source.as_ref().is_none_or(|p| {
                e.chats[&self.chat]["protected"] != true && Self::button_current(e, p)
            })
            && e.forward_destination(self.target)
                .is_some_and(|c| c["title"] == self.title && c["direct"] != true)
    }

    fn request(&mut self, e: &mut Engine, step: Step, mut request: V) {
        e.bot_inline_serial = e.bot_inline_serial.wrapping_add(1).max(1);
        self.ticket = e.bot_inline_serial;
        self.step = step;
        if step == Step::Target {
            self.permissions = None;
        }
        if matches!(step, Step::Group | Step::TargetGroup) {
            self.group_update = None;
        }
        request["@extra"] = json!(["botInline", self.ticket]);
        e.send(request);
    }

    fn event(&self, stage: &str) -> V {
        let mut event = json!({"event":"botInline","chat":self.chat,"topic":self.topic,
            "generation":self.generation,"owner":self.owner,"session":self.session,"stage":stage});
        if matches!(stage, "review" | "results" | "topics" | "preview") {
            event["target"] = json!(self.target);
            event["title"] = json!(self.title);
        }
        if matches!(stage, "review" | "results" | "preview") {
            event["username"] = json!(self.username);
            event["bot"] = json!(self.bot);
            event["targetType"] = json!(self.kind);
            event["query"] = json!(self.query);
            event["destinationTopic"] = json!(self.destination_topic());
            event["destinationTopicName"] = json!(self.destination_name);
        }
        event
    }

    fn finish(&mut self, e: &mut Engine, result: Checked) {
        self.step = Step::Finished;
        self.ticket = 0;
        e.events.retain(|v| v["event"] != "botInline");
        let mut event = self.event(if result.is_ok() { "sent" } else { "error" });
        if let Err(message) = result {
            event["text"] = json!(message);
        }
        e.events.push(event);
    }

    fn search(&mut self, e: &mut Engine) {
        let offset = self.offsets.last().map(String::as_str).unwrap_or_default();
        self.request(
            e,
            Step::Query,
            json!({"@type":"getInlineQueryResults","bot_user_id":self.bot,
            "chat_id":self.target,"query":self.query,"offset":offset,"user_location":null}),
        );
    }

    fn results(&mut self, e: &mut Engine, u: &V) -> Checked {
        let query = n(&u["inline_query_id"]);
        if ty(u) != "inlineQueryResults" || query == 0 || !u["results"].is_array() {
            return Err(tr!(
                "Бот не вернул результаты. Повторите поиск.",
                "No response from the bot. Try searching again."
            ));
        }
        let remaining = MAX_ITEMS - self.pages.iter().map(Vec::len).sum::<usize>();
        let mut page = Vec::new();
        let mut items = Vec::new();
        for row in array(&u["results"]).iter().take(50) {
            if page.len() == remaining {
                break;
            }
            let Some(item) = results::parse(row) else {
                continue;
            };
            if page.iter().any(|r: &Selection| r.result == item.id) {
                continue;
            }
            items.push(item.view);
            page.push(Selection {
                query,
                result: item.id,
                permission: String::new(),
                target: self.target,
                topic: self.destination_topic(),
                topic_name: self.destination_name.clone(),
            });
        }
        let next = s(&u["next_offset"]);
        let more = page.len() < remaining
            && self.pages.len() + 1 < MAX_PAGES
            && !next.is_empty()
            && next.len() <= 64
            && !self.offsets.iter().any(|prev| prev == next);
        self.pages.push(page);
        if more {
            self.offsets.push(next.to_owned());
        }
        let mut ev = self.event("results");
        ev["page"] = json!(self.pages.len());
        ev["more"] = json!(more);
        ev["items"] = V::Array(items);
        e.events.push(ev);
        self.step = Step::Results;
        Ok(())
    }
}

impl Engine {
    pub(super) fn clear_bot_inline(&mut self) {
        self.bot_inline = None;
        self.events.retain(|v| v["event"] != "botInline");
    }

    pub(super) fn guard_bot_inline(&mut self) {
        let Some(mut flow) = self.bot_inline.take() else {
            return;
        };
        if !flow.active(self) {
            self.clear_bot_inline();
        } else if flow.step != Step::Finished {
            if flow.current(self) {
                self.bot_inline = Some(flow);
            } else {
                self.clear_bot_inline();
                flow.finish(self, Err(unavailable()));
            }
        }
    }

    pub(super) fn bot_inline_command(&mut self, c: &V) {
        let cmd = s(&c["cmd"]);
        if cmd == "botInlinePrepare" {
            if let Some(mut flow) = Session::new(self, c) {
                self.clear_bot_inline();
                if let Err(msg) = flow.start(self, c) {
                    flow.finish(self, Err(msg));
                }
                self.bot_inline = Some(flow);
            }
            return;
        }
        let Some(mut flow) = self.bot_inline.take_if(|f| c["session"] == f.session) else {
            return;
        };
        if cmd == "botInlineClose" || !flow.active(self) {
            self.clear_bot_inline();
            return;
        }
        if !flow.current(self) {
            self.clear_bot_inline();
            flow.finish(self, Err(unavailable()));
            return;
        }
        match (cmd, flow.step) {
            ("botInlineSearch", Step::Review) => flow.search(self),
            ("botInlineTopic", Step::ChooseTopic) | ("botInlineMoreTopics", Step::ChooseTopic) => {
                if let Err(msg) = flow.choose_topic(self, c) {
                    flow.finish(self, Err(msg));
                }
            }
            ("botInlineMore", Step::Results)
                if c["page"] == flow.pages.len() && flow.offsets.len() == flow.pages.len() =>
            {
                flow.search(self)
            }
            ("botInlinePreview", Step::Results) => {
                if let Err(msg) = flow.preview(self, c) {
                    flow.finish(self, Err(msg));
                }
            }
            ("botInlineBack", Step::Confirm) => {
                flow.preview = None;
                flow.step = Step::Results;
            }
            ("botInlineSend", Step::Confirm) => {
                if let Err(msg) = flow.select(self, c) {
                    flow.finish(self, Err(msg));
                }
            }
            _ => {}
        }
        self.bot_inline = Some(flow);
    }

    pub(super) fn bot_inline_response(&mut self, u: &V) {
        let Some(mut flow) = self
            .bot_inline
            .take_if(|f| f.ticket != 0 && u["@extra"][1] == f.ticket)
        else {
            return;
        };
        flow.ticket = 0;
        if !flow.active(self) {
            self.clear_bot_inline();
            return;
        }
        let result = if !flow.current(self) {
            Err(unavailable())
        } else {
            match flow.step {
                Step::Query => flow.results(self, u),
                Step::Preview => flow.preview_response(self, u),
                Step::Resolve
                | Step::Source
                | Step::Bot
                | Step::Target
                | Step::TargetGroup
                | Step::Recipient
                | Step::RecipientPermission => flow.resolve(self, u),
                Step::TopicList | Step::ChosenTopic => flow.topic_response(self, u),
                _ => flow.send_response(self, u),
            }
        };
        if let Err(msg) = result {
            flow.finish(self, Err(msg));
        }
        self.bot_inline = Some(flow);
    }
}
