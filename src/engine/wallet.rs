use super::*;
use std::collections::HashSet;
use std::time::{Duration, Instant};

mod data;
mod labels;

const TAG: &str = "wallet";
const WAIT: Duration = Duration::from_secs(30);
const REVIEW: Duration = Duration::from_secs(90);

#[derive(Default)]
pub(super) struct Wallet {
    serial: u64,
    last: i64,
    active: Option<Sheet>,
    // While an edit is unresolved, a second dialog must not issue it again.
    editing: HashMap<u64, (i64, String)>,
    uncertain: HashSet<(i64, String)>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Step {
    Load,
    Balance,
    Features,
    Data,
    Check,
    Review,
    Confirm,
    Edit,
    Done,
}

#[derive(PartialEq, Eq)]
struct Entry {
    view: V,
    // The subscription id stays on this side of JNI.
    id: String,
}

struct Sheet {
    owner: i64,
    generation: u64,
    session: i64,
    section: &'static str,
    step: Step,
    ticket: u64,
    since: Instant,
    page: u32,
    offset: String,
    next: String,
    seen: HashSet<String>,
    items: Vec<Entry>,
    premium: Option<bool>,
    live_balance: Option<(i64, i64)>,
    description: String,
    index: usize,
    token: u64,
}

impl Sheet {
    fn open(e: &Engine, c: &V) -> Option<Self> {
        let session = c["session"].as_i64()?;
        if session <= e.wallet.last || c["owner"] != e.me {
            return None;
        }
        let section = ["home", "history", "subscriptions", "premium", "packs"]
            .into_iter()
            .find(|v| c["section"] == *v)?;
        let sheet = Self {
            session,
            section,
            owner: e.me,
            generation: e.generation,
            step: Step::Load,
            ticket: 0,
            since: Instant::now(),
            page: 1,
            offset: String::new(),
            next: String::new(),
            seen: HashSet::new(),
            items: Vec::new(),
            premium: None,
            live_balance: None,
            description: String::new(),
            index: 0,
            token: 0,
        };
        sheet.current(e).then_some(sheet)
    }

    fn current(&self, e: &Engine) -> bool {
        self.owner > 0
            && e.me == self.owner
            && e.generation == self.generation
            && e.auth == "Ready"
            && e.foreground
            && !e.closed
            && e.chat == 0
            && e.forum.is_none()
            && !e.checking_forum
            && e.comments.is_none()
    }

    fn expired(&self) -> bool {
        let timeout = match self.step {
            Step::Data | Step::Done => return false,
            Step::Review => REVIEW,
            _ => WAIT,
        };
        self.since.elapsed() >= timeout
    }

    fn event(&self, stage: &str) -> V {
        json!({"event":TAG,"section":self.section,"owner":self.owner,
            "session":self.session,"stage":stage,"page":self.page})
    }

    fn finish(&mut self, e: &mut Engine, stage: &str) {
        let mut v = self.event(stage);
        if matches!(stage, "changed" | "unknown" | "external") {
            v["token"] = json!(self.token);
            v["index"] = json!(self.index);
        } else if stage == "error" {
            v["text"] = json!(tr!(
                "Не удалось подтвердить данные. Обновите список и проверьте условия.",
                "Could not verify these details. Refresh the list and check the terms."
            ));
        }
        e.events.retain(|v| v["event"] != TAG);
        e.events.push(v);
        self.items.clear();
        self.step = Step::Done;
    }

    fn send(&mut self, e: &mut Engine, step: Step, mut req: V) {
        e.wallet.serial = e.wallet.serial.wrapping_add(1).max(1);
        self.ticket = e.wallet.serial;
        self.step = step;
        self.since = Instant::now();
        req["@extra"] = json!([TAG, self.ticket]);
        e.send(req);
    }

    fn transactions(&self, limit: i32) -> V {
        json!({"@type":"getStarTransactions","owner_id":{"@type":"messageSenderUser",
            "user_id":self.owner},"subscription_id":"","direction":null,"offset":self.offset,"limit":limit})
    }

    fn request(&mut self, e: &mut Engine, step: Step) {
        let req = match self.section {
            "home" => json!({"@type":"getMe"}),
            "history" => self.transactions(20),
            "subscriptions" => {
                json!({"@type":"getStarSubscriptions","only_expiring":false,"offset":self.offset})
            }
            "packs" => json!({"@type":"getStarPaymentOptions"}),
            "premium" => json!({"@type":"getPremiumState"}),
            _ => return,
        };
        self.send(e, step, req);
    }

    fn show(&mut self, e: &mut Engine, mut v: V) {
        if self.section != "home" {
            v["items"] = V::Array(self.items.iter().map(|entry| entry.view.clone()).collect());
            v["more"] = json!(!self.next.is_empty());
        }
        self.step = Step::Data;
        e.events.push(v);
    }

    fn home(&mut self, e: &mut Engine, u: &V) -> Option<()> {
        if self.step == Step::Load {
            if ty(u) == "user" {
                if u["id"] != self.owner {
                    return None;
                }
                self.premium = self.premium.or_else(|| u["is_premium"].as_bool());
            }
            self.send(e, Step::Balance, self.transactions(1));
        } else {
            let balance = if ty(u) == "starTransactions" {
                data::amount(&u["star_amount"])
            } else {
                None
            };
            self.show_balance(e, self.live_balance.or(balance));
        }
        Some(())
    }

    fn show_balance(&mut self, e: &mut Engine, balance: Option<(i64, i64)>) {
        let (stars, nanos) = balance.unwrap_or_default();
        let mut v = self.event("data");
        v["premiumKnown"] = json!(self.premium.is_some());
        v["premium"] = json!(self.premium.unwrap_or_default());
        v["starsKnown"] = json!(balance.is_some());
        v["stars"] = json!(stars);
        v["nanos"] = json!(nanos);
        self.show(e, v);
    }

    fn read(&mut self, e: &mut Engine, u: &V) -> Option<()> {
        if self.section == "home" {
            return self.home(e, u);
        }
        if self.step == Step::Features {
            let mut v = self.event("data");
            v["description"] = json!(self.description);
            v["features"] = json!(labels::features(u));
            self.show(e, v);
            return Some(());
        }
        self.items = data::entries(e, self.section, u)?;
        if self.section == "premium" {
            self.description = data::plain(s(&u["state"]["text"]), 480);
            self.send(
                e,
                Step::Features,
                json!({"@type":"getPremiumFeatures",
                "source":{"@type":"premiumSourceSettings"}}),
            );
            return Some(());
        }
        if matches!(self.section, "history" | "subscriptions") {
            let next = s(&u["next_offset"]);
            if !next.is_empty() && next.len() <= 4096 && self.seen.insert(next.to_owned()) {
                self.next = next.to_owned();
            }
        }
        self.show(e, self.event("data"));
        Some(())
    }

    fn input(&mut self, e: &mut Engine, c: &V) {
        if c["page"] != self.page {
            return;
        }
        match (s(&c["cmd"]), self.step) {
            ("walletMore", Step::Data) if !self.next.is_empty() && self.page < u32::MAX => {
                self.page += 1;
                self.offset = std::mem::take(&mut self.next);
                self.items.clear();
                self.request(e, Step::Load);
            }
            ("walletChoose", Step::Data)
                if matches!(self.section, "premium" | "packs" | "subscriptions") =>
            {
                let Some(i) = c["index"].as_u64().and_then(|v| usize::try_from(v).ok()) else {
                    return;
                };
                if let Some(item) = self.items.get(i) {
                    if item.view["current"] == true || item.view["editable"] == false {
                        return;
                    }
                    self.index = i;
                    self.request(e, Step::Check);
                }
            }
            ("walletConfirm", Step::Review)
                if c["token"] == self.token && c["index"] == self.index =>
            {
                self.request(e, Step::Confirm);
            }
            _ => {}
        }
    }

    fn validate(&mut self, e: &mut Engine, u: &V) -> Option<()> {
        let selected = self.items.get(self.index)?;
        let fresh = data::entries(e, self.section, u)?;
        if fresh.get(self.index)? != selected {
            return None;
        }
        if self.step == Step::Check {
            self.token = self.ticket;
            self.step = Step::Review;
            self.since = Instant::now();
            let mut v = self.event("review");
            v["token"] = json!(self.token);
            v["item"] = selected.view.clone();
            e.events.push(v);
        } else if self.section == "subscriptions" {
            let id = selected.id.clone();
            let cancel = !selected.view["canceled"].as_bool()?;
            self.send(
                e,
                Step::Edit,
                json!({"@type":"editStarSubscription",
                "subscription_id":id,"is_canceled":cancel}),
            );
            e.wallet.editing.insert(self.ticket, (self.owner, id));
        } else {
            // The UI can open only the fixed official bot. An offer is never an invoice.
            self.finish(e, "external");
        }
        Some(())
    }
}

impl Engine {
    pub(super) fn clear_wallet(&mut self) {
        self.wallet.active = None;
        self.events.retain(|v| v["event"] != TAG);
    }

    pub(super) fn guard_wallet(&mut self) {
        let Some(mut sheet) = self.wallet.active.take() else {
            return;
        };
        if !sheet.current(self) {
            self.clear_wallet();
            if sheet.owner == self.me && self.foreground {
                self.events.push(sheet.event("closed"));
            }
            return;
        }
        if sheet.expired() {
            match sheet.step {
                Step::Edit => sheet.finish(self, "unknown"),
                Step::Review => sheet.finish(self, "closed"),
                _ => sheet.finish(self, "error"),
            }
        }
        self.wallet.active = Some(sheet);
    }

    pub(super) fn wallet_command(&mut self, c: &V) {
        self.guard_wallet();
        if c["cmd"] == "walletOpen" {
            if let Some(mut sheet) = Sheet::open(self, c) {
                self.clear_wallet();
                self.wallet.last = sheet.session;
                sheet.request(self, Step::Load);
                self.wallet.active = Some(sheet);
            }
            return;
        }
        if let Some(mut sheet) = self.wallet.active.take_if(|v| c["session"] == v.session) {
            if c["cmd"] == "walletClose" {
                self.clear_wallet();
                return;
            }
            sheet.input(self, c);
            self.wallet.active = Some(sheet);
        }
    }

    pub(super) fn wallet_response(&mut self, u: &V) -> bool {
        if u["@extra"][0] != TAG {
            return false;
        }
        self.guard_wallet();
        let Some(ticket) = u["@extra"][1].as_u64() else {
            return true;
        };
        // A server-side refusal is definitive. A transport failure may
        // instead hide a successful change, so keep that subscription locked.
        let rejected =
            ty(u) == "error" && matches!(u["code"].as_i64(), Some(400 | 403 | 404 | 429));
        if let Some(key) = self.wallet.editing.remove(&ticket) {
            if ty(u) != "ok" && !rejected {
                self.wallet.uncertain.insert(key);
            }
        }
        let Some(mut sheet) = self.wallet.active.take_if(|v| v.ticket == ticket) else {
            return true;
        };
        let result = match sheet.step {
            Step::Load | Step::Features | Step::Balance => sheet.read(self, u),
            Step::Check | Step::Confirm => sheet.validate(self, u),
            Step::Edit => {
                let stage = if ty(u) == "ok" {
                    "changed"
                } else if rejected {
                    "error"
                } else {
                    "unknown"
                };
                sheet.finish(self, stage);
                Some(())
            }
            _ => Some(()),
        };
        if result.is_none() {
            sheet.finish(self, "error");
        }
        self.wallet.active = Some(sheet);
        true
    }

    pub(super) fn wallet_update(&mut self, u: &V) {
        let Some(sheet) = self.wallet.active.as_mut().filter(|v| {
            v.section == "home"
                && v.owner == self.me
                && matches!(v.step, Step::Load | Step::Balance | Step::Data)
        }) else {
            return;
        };
        let mut v = sheet.event("balance");
        match ty(u) {
            "updateOwnedStarCount" => {
                let balance = data::amount(&u["star_amount"]);
                sheet.live_balance = balance;
                v["starsKnown"] = json!(balance.is_some());
                let (stars, nanos) = balance.unwrap_or_default();
                v["stars"] = json!(stars);
                v["nanos"] = json!(nanos);
            }
            "updateUser" if u["user"]["id"] == self.me => {
                sheet.premium = u["user"]["is_premium"].as_bool();
                v["premiumKnown"] = json!(sheet.premium.is_some());
                v["premium"] = json!(sheet.premium.unwrap_or_default());
            }
            _ => return,
        }
        if sheet.step == Step::Data {
            self.events.push(v);
        }
    }
}

#[cfg(test)]
impl Wallet {
    pub(super) fn elapse(&mut self, seconds: u64) {
        self.active.as_mut().unwrap().since -= Duration::from_secs(seconds);
    }
}
