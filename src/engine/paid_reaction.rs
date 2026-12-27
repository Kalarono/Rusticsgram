use super::*;
mod quote;
mod settlement;
use quote::Quote;
use std::time::{Duration, Instant};

const REQUEST: &str = "paidReaction";
const WAIT: Duration = Duration::from_secs(30);
const REVIEW: Duration = Duration::from_secs(90);

#[derive(Default)]
pub(super) struct PaidReactions {
    serial: u64,
    last: i64,
    active: Option<Flow>,
    blocked: std::collections::HashSet<Post>,
    cleanup: std::collections::HashMap<u64, Cleanup>,
}

impl PaidReactions {
    fn next_ticket(&mut self) -> u64 {
        self.serial = self.serial.wrapping_add(1).max(1);
        self.serial
    }
}

type Post = (i64, i64, i64);

struct Cleanup {
    post: Post,
    adding: bool,
}

impl Engine {
    fn cleanup_result(&mut self, ticket: u64, u: &V) -> bool {
        let Some(mut pending) = self.paid_reactions.cleanup.remove(&ticket) else {
            return false;
        };
        let (owner, chat, id) = pending.post;
        if owner != self.me || self.closed || self.auth != "Ready" {
            return true;
        }
        if pending.adding && ty(u) == "ok" {
            let ticket = self.paid_reactions.next_ticket();
            self.send(json!({"@type":"removePendingPaidMessageReactions",
                "chat_id":chat,"message_id":id,"@extra":[REQUEST,ticket]}));
            pending.adding = false;
            self.paid_reactions.cleanup.insert(ticket, pending);
        } else if (pending.adding && ty(u) == "error") || (!pending.adding && ty(u) == "ok") {
            self.paid_reactions.blocked.remove(&pending.post);
        }
        true
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Step {
    Message,
    Available,
    Limit,
    Wallet,
    Senders,
    SenderChat,
    Options,
    Review,
    Adding,
    Pending,
    Committing,
    Verify,
    Removing,
}

struct Approval {
    count: i64,
    sender: i64,
    quote: Quote,
}

struct Flow {
    owner: i64,
    chat: i64,
    id: i64,
    generation: u64,
    session: i64,
    approved: Option<Approval>,
    quote: Quote,
    title: String,
    ticket: u64,
    step: Step,
    since: Instant,
    missing: Vec<i64>,
}

impl Flow {
    fn new(e: &Engine, c: &V) -> Option<Self> {
        let id = c["id"].as_i64()?;
        let session = c["session"].as_i64()?;
        if session <= e.paid_reactions.last
            || c["chat"] != e.chat
            || c["owner"] != e.me
            || c["generation"] != e.generation
        {
            return None;
        }
        let flow = Self {
            approved: None,
            quote: Quote::default(),
            owner: e.me,
            chat: e.chat,
            id,
            generation: e.generation,
            session,
            title: s(&e.chats.get(&e.chat)?["title"]).to_owned(),
            ticket: 0,
            step: Step::Message,
            since: Instant::now(),
            missing: Vec::new(),
        };
        flow.current(e).then_some(flow)
    }

    fn current(&self, e: &Engine) -> bool {
        self.owner > 0
            && self.owner == e.me
            && e.auth == "Ready"
            && !e.closed
            && e.foreground
            && self.chat < 0
            && self.chat == e.chat
            && self.generation == e.generation
            && e.topic_id() == 0
            && e.comments.is_none()
            && !e.checking_forum
            && e.forum.is_none()
            && !self.title.is_empty()
            && e.chats.get(&self.chat).is_some_and(|chat| {
                chat["channel"] == true
                    && chat["direct"] != true
                    && n(&chat["secret"]) == 0
                    && chat["title"] == self.title
            })
            && self.id > 0
            && e.history.rows.get(&self.id).is_some_and(|row| {
                row["id"] == self.id
                    && ["ad", "pending", "ephemeral", "timed", "failed", "spoiler"]
                        .iter()
                        .all(|key| row[*key] != true)
            })
    }

    fn request(&mut self, e: &mut Engine, step: Step, mut request: V) {
        self.ticket = e.paid_reactions.next_ticket();
        self.step = step;
        request["@extra"] = json!([REQUEST, self.ticket]);
        e.send(request);
    }

    fn event(&self, stage: &str) -> V {
        json!({"event":REQUEST,"session":self.session,"owner":self.owner,"chat":self.chat,
            "id":self.id,"generation":self.generation,"stage":stage})
    }

    fn failure(&self, e: &mut Engine) {
        let mut event = self.event("error");
        event["text"] = json!(tr!(
            "Не удалось подтвердить условия реакции. Проверьте пост и баланс звёзд.",
            "Could not verify the reaction details. Check the post and your Stars balance."
        ));
        e.events.push(event);
    }

    fn expired(&self) -> bool {
        let limit = match self.step {
            Step::Options | Step::Review => REVIEW,
            _ if self.settling() => Duration::from_secs(60),
            _ => WAIT,
        };
        self.since.elapsed() > limit
    }

    fn review(&mut self, e: &mut Engine, c: &V) -> Option<()> {
        let count = c["count"].as_i64()?;
        let sender = c["sender"].as_i64()?;
        if count <= 0
            || count > self.quote.stars
            || count > self.quote.max
            || !self.quote.senders.iter().any(|entry| entry.0 == sender)
        {
            return None;
        }
        self.step = Step::Review;
        self.since = Instant::now();
        let mut event = self.event("review");
        self.quote.put(&mut event, &self.title);
        event["count"] = json!(count);
        event["sender"] = json!(sender);
        event["token"] = json!(self.ticket);
        e.events.push(event);
        self.approved = Some(Approval {
            count,
            sender,
            quote: std::mem::take(&mut self.quote),
        });
        Some(())
    }

    fn recheck(&mut self, e: &mut Engine, c: &V) -> Option<()> {
        let approval = self.approved.as_ref()?;
        if c["token"] != self.ticket
            || c["count"] != approval.count
            || c["sender"] != approval.sender
        {
            return None;
        }
        self.since = Instant::now();
        self.check(e);
        Some(())
    }

    fn changed(&self, u: &V) -> bool {
        let here = u["chat_id"] == self.chat;
        match ty(u) {
            "updateDeleteMessages" => here && array(&u["message_ids"]).contains(&json!(self.id)),
            "updateMessageEdited" | "updateMessageContent" | "updateMessageEphemeralContent" => {
                here && u["message_id"] == self.id
            }
            "updateChatTitle" => {
                (here && u["title"] != self.title)
                    || self
                        .approved
                        .as_ref()
                        .is_some_and(|a| a.sender < 0 && u["chat_id"] == a.sender)
            }
            "updateChatAvailableReactions" | "updateChatHasProtectedContent" => here,
            "updateMessageInteractionInfo"
                if here && u["message_id"] == self.id && !self.settling() =>
            {
                self.approved.as_ref().is_some_and(|a| {
                    quote::Receipt::read(&u["interaction_info"]["reactions"], self.owner).as_ref()
                        != Some(&a.quote.previous)
                })
            }
            "updateOwnedStarCount" if !self.settling() => {
                let expected = self.approved.as_ref().map(|a| &a.quote).or_else(|| {
                    matches!(self.step, Step::Senders | Step::SenderChat | Step::Options)
                        .then_some(&self.quote)
                });
                expected
                    .is_some_and(|q| quote::wallet(&u["star_amount"]) != Some((q.stars, q.nanos)))
            }
            _ => false,
        }
    }

    fn read(&mut self, e: &mut Engine, u: &V) -> Option<()> {
        if !self.current(e) {
            return None;
        }
        match self.step {
            Step::Message => {
                let mut quote = Quote::default();
                quote.message(self, e, u)?;
                self.quote = quote;
                self.request(
                    e,
                    Step::Available,
                    json!({"@type":"getMessageAvailableReactions",
                    "chat_id":self.chat,"message_id":self.id,"row_size":8}),
                );
            }
            Step::Available if quote::allowed(u) => {
                self.request(
                    e,
                    Step::Limit,
                    json!({"@type":"getOption","name":"paid_reaction_star_count_max"}),
                );
            }
            Step::Limit
                if ty(u) == "optionValueInteger"
                    && (1..=1_000_000_000).contains(&n(&u["value"])) =>
            {
                self.quote.max = self.quote.max.min(n(&u["value"]));
                if self.quote.max <= 0 {
                    return None;
                }
                self.request(e,Step::Wallet,json!({"@type":"getStarTransactions",
                    "owner_id":{"@type":"messageSenderUser","user_id":self.owner},"subscription_id":"",
                    "direction":null,"offset":"","limit":1}));
            }
            Step::Wallet if ty(u) == "starTransactions" => {
                (self.quote.stars, self.quote.nanos) = quote::wallet(&u["star_amount"])?;
                self.request(e,Step::Senders,json!({"@type":"getChatAvailablePaidMessageReactionSenders","chat_id":self.chat}));
            }
            Step::Senders => {
                self.missing = self.quote.senders(e, u)?;
                return self.resolve_sender(e);
            }
            Step::SenderChat => {
                self.quote.sender_chat(self.missing.pop()?, u);
                return self.resolve_sender(e);
            }
            _ => return None,
        }
        Some(())
    }

    fn resolve_sender(&mut self, e: &mut Engine) -> Option<()> {
        if let Some(&id) = self.missing.last() {
            self.request(e, Step::SenderChat, json!({"@type":"getChat","chat_id":id}));
            return Some(());
        }
        self.quote.senders[2..].sort_unstable_by_key(|v| v.0);
        if self.approved.is_some() {
            return self.reserve(e);
        }
        self.step = Step::Options;
        self.since = Instant::now();
        let mut event = self.event("options");
        self.quote.put(&mut event, &self.title);
        e.events.push(event);
        Some(())
    }

    fn check(&mut self, e: &mut Engine) {
        self.request(
            e,
            Step::Message,
            json!({"@type":"getMessage","chat_id":self.chat,"message_id":self.id}),
        );
    }
}

impl Engine {
    pub(super) fn paid_command(&mut self, c: &V) {
        self.expire_paid_reaction();
        if c["cmd"] == "paidReactionPrepare" {
            if let Some(mut flow) = Flow::new(self, c) {
                self.paid_reactions.last = flow.session;
                if self
                    .paid_reactions
                    .blocked
                    .contains(&(flow.owner, flow.chat, flow.id))
                    || self.paid_reactions.active.is_some()
                {
                    let mut event = flow.event("error");
                    event["text"] = json!(tr!(
                        "Проверьте историю Stars. Есть незавершённая операция.",
                        "Check your Stars history. An operation is still unresolved."
                    ));
                    self.events.push(event);
                    return;
                }
                flow.check(self);
                self.paid_reactions.active = Some(flow);
            }
            return;
        }
        let Some(mut flow) = self
            .paid_reactions
            .active
            .take_if(|f| c["session"] == f.session)
        else {
            return;
        };
        let result = match (s(&c["cmd"]), flow.step) {
            ("paidReactionCancel", _) => {
                flow.interrupted(self, true);
                return;
            }
            ("paidReactionReview", Step::Options) => flow.review(self, c),
            ("paidReactionPay", Step::Review) => flow.recheck(self, c),
            _ => Some(()),
        };
        if result.is_some() {
            self.paid_reactions.active = Some(flow);
        } else {
            flow.failure(self);
        }
    }

    pub(super) fn paid_update(&mut self, u: &V) {
        if let Some(mut flow) = self.paid_reactions.active.take_if(|f| f.changed(u)) {
            flow.interrupted(self, false);
        }
    }

    pub(super) fn clear_paid_reaction(&mut self) {
        if let Some(mut flow) = self.paid_reactions.active.take() {
            flow.interrupted(self, true);
        }
    }

    pub(super) fn expire_paid_reaction(&mut self) {
        if self
            .paid_reactions
            .active
            .as_ref()
            .is_some_and(|f| f.expired() || !f.current(self))
        {
            self.clear_paid_reaction();
        }
    }

    pub(super) fn paid_response(&mut self, u: &V) -> bool {
        if u["@extra"][0] != REQUEST {
            return false;
        }
        if u["@extra"][1]
            .as_u64()
            .is_some_and(|ticket| self.cleanup_result(ticket, u))
        {
            return true;
        }
        let Some(mut flow) = self.paid_reactions.active.take() else {
            return true;
        };
        let keep =
            if u["@extra"][1] != flow.ticket || matches!(flow.step, Step::Options | Step::Review) {
                true
            } else if flow.settling() {
                flow.settle(self, u)
            } else if !flow.expired() && flow.read(self, u).is_some() {
                true
            } else {
                flow.failure(self);
                false
            };
        if keep {
            self.paid_reactions.active = Some(flow);
        }
        true
    }
}

#[cfg(test)]
impl PaidReactions {
    pub(super) fn elapse(&mut self, seconds: u64) {
        self.active.as_mut().expect("stage").since -= Duration::from_secs(seconds);
    }
}
