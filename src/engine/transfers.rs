//! Per-engine transfers. UI actions use opaque keys, never TDLib file IDs or local paths.
use super::*;
use std::collections::VecDeque;
use std::time::{Duration, Instant};

const CAPACITY: usize = 48;
const MAX_FAILED_COPIES: usize = 8;
const KEEP_FOR: Duration = Duration::from_secs(30 * 60);

#[derive(Default)]
pub(super) struct Transfers {
    rows: VecDeque<Row>,
    expected: VecDeque<(i64, Instant)>,
    early: VecDeque<Delivery>,
    detached: Vec<Detached>,
    serial: u64,
    ticket: i64,
}

// On logout the old UI is gone, but a submitted resend can still be accepted.
// Keep only enough to release its private copy or return ownership to TDLib.
struct Detached {
    extra: V,
    chat: i64,
    path: String,
}

// A terminal update can arrive before TDLib tells us the temporary message ID.
// Retain correlation fields only, never the received message or its contents.
struct Delivery {
    chat: i64,
    old: i64,
    message: i64,
    success: bool,
    file: i64,
    kind: &'static str,
    retry: Option<Duration>,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Source {
    Viewer(u64),
    Cache,
    Upload,
}

struct Retry {
    path: String,
    since: Instant,
    delay: Duration,
}

struct Row {
    key: u64,
    owner: i64,
    chat: i64,
    file: i64,
    kind: String,
    message: i64,
    source: Source,
    request: u64,
    stage: &'static str,
    state: &'static str,
    done: i64,
    total: i64,
    sample: (Instant, i64),
    rate: i64,
    cancel_failed: bool,
    retry: Option<Retry>,
}

impl Row {
    fn begin(&mut self, stage: &'static str) -> V {
        self.request += 1;
        self.stage = stage;
        json!(["transfer", self.key, self.request, self.stage, self.owner])
    }

    fn can_retry(&self) -> bool {
        self.stage.is_empty()
            && if self.source == Source::Upload {
                self.state == "failed"
                    && self.retry.as_ref().is_some_and(|r| {
                        let age = r.since.elapsed();
                        age >= r.delay && age < KEEP_FOR
                    })
            } else {
                matches!(self.state, "failed" | "stopped")
            }
    }

    fn matches_upload(&self, m: &V) -> bool {
        let (kind, file) = outgoing_file(m);
        owned(m, self.owner, self.chat)
            && n(&m["id"]) == self.message
            && n(&file["id"]) == self.file
            && kind == self.kind
    }

    fn release(&mut self, events: &mut Vec<V>) {
        if let Some(copy) = self.retry.take() {
            events.push(json!({"event":"cleanup","path":copy.path}));
        }
    }

    fn valid_source(&self, m: &V) -> bool {
        let content = &m["content"];
        let info = media(content);
        ty(m) == "message"
            && n(&m["chat_id"]) == self.chat
            && n(&m["id"]) == self.message
            && m["can_be_saved"] == true
            && m["sending_state"].is_null()
            && m["scheduling_state"].is_null()
            && m["self_destruct_type"].is_null()
            && m["ephemeral_content"].is_null()
            && m["restriction_info"].is_null()
            && m["self_destruct_in"].as_f64().unwrap_or_default() <= 0.0
            && m["auto_delete_in"].as_f64().unwrap_or_default() <= 0.0
            && content["is_secret"] != true
            && content["has_spoiler"] != true
            && !has_spoiler(&content["caption"])
            && n(&info["file"]) == self.file
            && info["kind"] == self.kind
            && n(&info["size"]) <= media_limit(&self.kind)
    }

    fn progress(&mut self, file: &V) {
        let size = n(&file["size"]).max(n(&file["expected_size"]));
        if size > 0 {
            self.total = size;
        }
        let done = if self.source == Source::Upload {
            n(&file["remote"]["uploaded_size"]).max(0)
        } else {
            n(&file["local"]["downloaded_size"]).max(0)
        };
        let elapsed = self.sample.0.elapsed().as_millis() as i64;
        if elapsed >= 250 || done < self.done {
            self.rate = (done - self.sample.1).max(0).saturating_mul(1000) / elapsed.max(1);
            self.sample = (Instant::now(), done);
        }
        self.done = done;
    }

    fn snapshot(&self, chat: &V) -> V {
        let active = self.state == "active";
        let rate = if active && self.sample.0.elapsed() < Duration::from_secs(3) {
            self.rate
        } else {
            0
        };
        let upload = self.source == Source::Upload;
        let error = if self.cancel_failed {
            tr!(
                "Не удалось остановить отправку",
                "Couldn't stop this upload"
            )
        } else if self.state != "failed" {
            ""
        } else if self
            .retry
            .as_ref()
            .is_some_and(|r| r.since.elapsed() < r.delay)
        {
            tr!(
                "Telegram ограничил частоту отправки. Повтор станет доступен позже.",
                "Telegram has limited sending. Retry will become available later."
            )
        } else if upload {
            tr!("Не удалось отправить файл", "Couldn't send file")
        } else {
            tr!("Не удалось загрузить файл", "Couldn't download file")
        };
        json!({"key":self.key,"title":clip(s(&chat["title"]),80),"kind":self.kind,"upload":upload,
            "state":self.state,"done":self.done,"total":self.total,"rate":rate,"canCancel":active,
            "canRetry":self.can_retry(),"error":error})
    }
}

// Pending photos can include several preview sizes. Only the original largest
// size tracks the upload, whereas the viewer deliberately prefers a smaller one.
fn outgoing_file(m: &V) -> (&'static str, &V) {
    let c = &m["content"];
    match ty(c) {
        "messageDocument" => ("document", &c["document"]["document"]),
        "messageVoiceNote" => ("voice", &c["voice_note"]["voice"]),
        "messageVideoNote" => ("videoNote", &c["video_note"]["video"]),
        "messageVideo" => ("video", &c["video"]["video"]),
        "messagePhoto" => (
            "photo",
            array(&c["photo"]["sizes"])
                .iter()
                .max_by_key(|s| n(&s["width"]).saturating_mul(n(&s["height"])))
                .map_or(&V::Null, |s| &s["photo"]),
        ),
        _ => ("", &V::Null),
    }
}

fn owned(m: &V, owner: i64, chat: i64) -> bool {
    ty(m) == "message"
        && n(&m["chat_id"]) == chat
        && n(&m["id"]) != 0
        && m["is_outgoing"] == true
        && ty(&m["sender_id"]) == "messageSenderUser"
        && n(&m["sender_id"]["user_id"]) == owner
        && m["scheduling_state"].is_null()
        && m["self_destruct_type"].is_null()
        && m["content"]["is_secret"] != true
        && m["ephemeral_content"].is_null()
}

fn ordinary(chat: &V) -> bool {
    n(&chat["secret"]) == 0 && chat["protected"] != true && n(&chat["timer"]) == 0
}

// Never silently change the original sender, reply or agreed cost.
fn retry_delay(m: &V) -> Option<Duration> {
    let s = &m["sending_state"];
    if ty(s) != "messageSendingStateFailed"
        || s["can_retry"] != true
        || s["need_another_sender"] == true
        || s["need_another_reply_quote"] == true
        || s["need_drop_reply"] == true
        || n(&s["required_paid_message_star_count"]) != 0
        || n(&m["paid_message_star_count"]) != 0
    {
        return None;
    }
    let seconds = s["retry_after"].as_f64().unwrap_or_default();
    (0.0..KEEP_FOR.as_secs_f64())
        .contains(&seconds)
        .then(|| Duration::from_secs_f64(seconds))
}

impl Transfers {
    // A selected search result can have no position in any chat list. Keep it
    // through preflight and the gap before sendMessage returns its temporary ID.
    pub(super) fn expect_upload(&mut self, chat: i64) {
        self.expected.retain(|(id, _)| *id != chat);
        if self.expected.len() >= CAPACITY {
            self.expected.pop_front();
        }
        self.expected.push_back((chat, Instant::now()));
    }

    pub(super) fn needs_chat(&self, chat: i64) -> bool {
        self.rows.iter().any(|r| r.chat == chat)
            || self
                .expected
                .iter()
                .any(|(id, at)| *id == chat && at.elapsed() < Duration::from_secs(60))
    }

    pub(super) fn has_pending_retry(&self) -> bool {
        self.rows
            .iter()
            .any(|r| matches!(r.stage, "source" | "retry" | "resend"))
    }

    fn reserve(&mut self) -> bool {
        if self.rows.len() >= CAPACITY {
            let Some(i) = self
                .rows
                .iter()
                .position(|r| r.state != "active" && r.stage.is_empty() && r.retry.is_none())
            else {
                return false;
            };
            self.rows.remove(i);
        }
        self.serial += 1;
        true
    }

    pub(super) fn end_upload(&mut self, chat: i64, id: i64, next: &'static str) {
        if let Some(r) = self.rows.iter_mut().find(|r| {
            r.source == Source::Upload
                && r.chat == chat
                && r.message == id
                && r.retry.is_none()
                && matches!(r.state, "active" | "waiting")
        }) {
            r.state = next;
            r.stage = "";
            r.cancel_failed = false;
            if next == "done" {
                r.done = r.total.max(r.done);
            }
        }
    }

    pub(super) fn progress(&mut self, file: &V) {
        let id = n(&file["id"]);
        for row in &mut self.rows {
            if row.file == id && row.state == "active" {
                row.progress(file);
            }
        }
    }

    pub(super) fn end_view(&mut self, token: u64, next: &'static str) {
        if let Some(row) = self
            .rows
            .iter_mut()
            .find(|r| r.source == Source::Viewer(token) && r.state == "active")
        {
            row.state = next;
            if next == "done" {
                row.done = row.total.max(row.done);
            }
        }
    }
}

impl Engine {
    pub(super) fn transfer_downloading(&self, file: Option<i64>) -> bool {
        self.file_consumers
            .iter()
            .any(|(id, tag)| tag[0] == "transfer" && file.is_none_or(|f| f == *id))
    }

    pub(super) fn expire_transfers(&mut self, closing: bool) {
        for r in &mut self.transfers.rows {
            if closing && r.stage == "resend" {
                if let Some(copy) = r.retry.take() {
                    self.transfers.detached.push(Detached {
                        extra: json!(["transfer", r.key, r.request, r.stage, r.owner]),
                        chat: r.chat,
                        path: copy.path,
                    });
                }
            } else if r.stage != "resend"
                && (closing
                    || r.retry
                        .as_ref()
                        .is_some_and(|c| c.since.elapsed() >= KEEP_FOR))
            {
                r.release(&mut self.events);
            }
        }
        if closing {
            self.transfers.expected.clear();
            self.transfers.rows.clear();
            self.transfers.ticket = 0;
            self.transfers
                .early
                .retain(|d| self.transfers.detached.iter().any(|r| r.chat == d.chat));
        }
    }

    pub(super) fn transfer_deleted(&mut self, chat: i64, id: i64) {
        self.transfers.end_upload(chat, id, "stopped");
        for r in &mut self.transfers.rows {
            // TDLib removes the failed message when it accepts resendMessages.
            if r.chat == chat && r.message == id && r.retry.is_some() && r.stage != "resend" {
                r.release(&mut self.events);
                r.state = "stopped";
                r.stage = "";
            }
        }
    }

    pub(super) fn transfer_finished(&mut self, m: &V, old: i64, success: bool) {
        let chat = n(&m["chat_id"]);
        let (kind, data) = outgoing_file(m);
        let file = n(&data["id"]);
        let eligible =
            !success && owned(m, self.me, chat) && self.chats.get(&chat).is_some_and(ordinary);
        let retry = if eligible { retry_delay(m) } else { None };
        let delivery = Delivery {
            chat,
            old,
            message: n(&m["id"]),
            success,
            file,
            kind,
            retry,
        };
        if self.uploads.contains_key(&(chat, old)) {
            self.apply_delivery(delivery);
        } else if old != 0
            && chat != 0
            && !kind.is_empty()
            && ((self.auth == "Ready"
                && self.me > 0
                && owned(m, self.me, chat)
                && self.chats.get(&chat).is_some_and(ordinary))
                || self
                    .transfers
                    .detached
                    .iter()
                    .any(|d| d.chat == chat && owned(m, n(&d.extra[4]), chat)))
        {
            if self.transfers.early.len() >= CAPACITY {
                self.transfers.early.pop_front();
            }
            self.transfers.early.push_back(delivery);
        }
    }

    fn apply_delivery(&mut self, delivery: Delivery) {
        let Delivery {
            chat,
            old,
            message,
            success,
            file,
            kind,
            retry,
        } = delivery;
        self.transfers
            .end_upload(chat, old, if success { "done" } else { "failed" });
        let Some(delay) = retry else { return };
        let Some(index) = self.transfers.rows.iter().position(|r| {
            r.owner == self.me
                && r.chat == chat
                && r.message == old
                && r.source == Source::Upload
                && r.file == file
                && r.kind == kind
                && r.state == "failed"
                && r.retry.is_none()
        }) else {
            return;
        };
        if self
            .transfers
            .rows
            .iter()
            .filter(|r| r.retry.is_some())
            .count()
            >= MAX_FAILED_COPIES
        {
            let Some(row) = self
                .transfers
                .rows
                .iter_mut()
                .find(|r| r.retry.is_some() && r.stage.is_empty())
            else {
                return;
            };
            row.release(&mut self.events);
        }
        let Some(path) = self.uploads.remove(&(chat, old)) else {
            return;
        };
        let row = &mut self.transfers.rows[index];
        row.message = message;
        row.retry = Some(Retry {
            path,
            since: Instant::now(),
            delay,
        });
    }

    fn pending_ack(&mut self, chat: i64, m: &V) -> bool {
        let message = n(&m["id"]);
        if let Some(i) = self
            .transfers
            .early
            .iter()
            .position(|d| d.chat == chat && d.old == message)
        {
            let delivery = self.transfers.early.remove(i).unwrap();
            self.apply_delivery(delivery);
            self.done_upload(chat, message);
            return false;
        }
        if ty(&m["sending_state"]) != "messageSendingStatePending" {
            self.transfer_finished(m, message, m["sending_state"].is_null());
            self.done_upload(chat, message);
        }
        true
    }

    pub(super) fn own_upload(&mut self, chat: i64, m: &V, path: String) -> bool {
        self.uploads.insert((chat, n(&m["id"])), path);
        self.track_upload(chat, m);
        self.pending_ack(chat, m)
    }

    fn track_upload(&mut self, chat: i64, m: &V) {
        let message = n(&m["id"]);
        let (kind, data) = outgoing_file(m);
        let file = n(&data["id"]);
        if self.auth != "Ready"
            || self.me <= 0
            || file <= 0
            || !owned(m, self.me, chat)
            || !self.chats.get(&chat).is_some_and(ordinary)
        {
            return;
        }
        let t = &mut self.transfers;
        if t.rows
            .iter()
            .any(|r| r.source == Source::Upload && r.chat == chat && r.message == message)
            || !t.reserve()
        {
            return;
        }
        let mut row = Row {
            key: t.serial,
            owner: self.me,
            chat,
            message,
            file,
            kind: kind.to_owned(),
            source: Source::Upload,
            request: 0,
            stage: "",
            state: "active",
            done: 0,
            total: 0,
            sample: (Instant::now(), 0),
            rate: 0,
            cancel_failed: false,
            retry: None,
        };
        row.progress(data);
        t.rows.push_back(row);
    }

    pub(super) fn track_viewer(&mut self, info: &V) -> bool {
        let id = n(&info["source"]["message"]);
        if self.me <= 0
            || self.auth != "Ready"
            || !self.foreground
            || self.chat == 0
            || id == 0
            || !matches!(
                s(&info["kind"]),
                "photo"
                    | "audio"
                    | "voice"
                    | "video"
                    | "videoNote"
                    | "gif"
                    | "gifVideo"
                    | "document"
            )
            || !self.chats.get(&self.chat).is_some_and(ordinary)
            || !self.history.rows.get(&id).is_some_and(|r| {
                r["autoDownload"] == true
                    && r["pending"] != true
                    && r["spoiler"] != true
                    && r["ephemeral"] != true
                    && r["timed"] != true
                    && r["media"]["file"] == info["file"]
            })
        {
            return false;
        }
        let t = &mut self.transfers;
        if !t.reserve() {
            return false;
        }
        t.rows.push_back(Row {
            key: t.serial,
            owner: self.me,
            chat: self.chat,
            message: id,
            source: Source::Viewer(self.media_token),
            request: 0,
            stage: "",
            file: n(&info["file"]),
            kind: s(&info["kind"]).to_owned(),
            total: n(&info["size"]).max(0),
            state: "active",
            done: 0,
            sample: (Instant::now(), 0),
            rate: 0,
            cancel_failed: false,
            retry: None,
        });
        true
    }

    pub(super) fn transfers_command(&mut self, c: &V) {
        let ticket = n(&c["ticket"]);
        if self.auth != "Ready" || !self.foreground || self.me <= 0 || ticket <= 0 {
            return;
        }
        if c["action"] == "list" {
            self.transfers.ticket = ticket;
            let items: Vec<_> = self
                .transfers
                .rows
                .iter()
                .rev()
                .filter(|r| r.owner == self.me)
                .filter_map(|r| {
                    self.chats
                        .get(&r.chat)
                        .filter(|chat| ordinary(chat))
                        .map(|chat| r.snapshot(chat))
                })
                .collect();
            self.events
                .push(json!({"event":"transfers","ticket":ticket,"owner":self.me,"items":items}));
            return;
        }
        if ticket != self.transfers.ticket {
            return;
        }
        let Some(row) = self.transfers.rows.iter_mut().find(|r| {
            r.owner == self.me && c["key"] == r.key && self.chats.get(&r.chat).is_some_and(ordinary)
        }) else {
            return;
        };
        if c["action"] == "retry" && row.can_retry() {
            row.state = "waiting";
            let stage = if row.source == Source::Upload {
                "retry"
            } else {
                "source"
            };
            let request = json!({"@type":"getMessage","chat_id":row.chat,"message_id":row.message,"@extra":row.begin(stage)});
            self.send(request);
        } else if c["action"] == "stop" && row.state == "active" {
            match row.source {
                Source::Upload if self.uploads.contains_key(&(row.chat, row.message)) => {
                    row.state = "waiting";
                    row.cancel_failed = false;
                    let request = json!({"@type":"getMessage","chat_id":row.chat,"message_id":row.message,"@extra":row.begin("stop")});
                    self.send(request);
                }
                Source::Viewer(token) if token == self.media_token && row.file == self.download => {
                    self.cancel_media();
                    self.events.push(json!({"event":"mediaCancelled"}));
                }
                Source::Cache if row.stage == "cache" => {
                    let file = row.file;
                    let extra = json!(["transfer", row.key, row.request, row.stage, row.owner]);
                    row.state = "stopped";
                    row.stage = "";
                    self.file_consumers.retain(|(_, tag)| *tag != extra);
                    self.cancel_unused_download(file);
                }
                _ => {}
            }
        }
    }

    pub(super) fn transfer_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        if let Some(i) = self
            .transfers
            .detached
            .iter()
            .position(|d| d.extra == *extra)
        {
            let Detached { chat, path, .. } = self.transfers.detached.swap_remove(i);
            let m = &u["messages"][0];
            let id = n(&m["id"]);
            if ty(u) == "messages"
                && array(&u["messages"]).len() == 1
                && owned(m, n(&extra[4]), chat)
                && ty(&m["sending_state"]) == "messageSendingStatePending"
            {
                if let std::collections::hash_map::Entry::Vacant(slot) =
                    self.uploads.entry((chat, id))
                {
                    slot.insert(path);
                    self.pending_ack(chat, m);
                }
                // Another active transfer with the same ID cannot grant permission to delete.
                // An ambiguous marker remains recoverable on the next cold start.
            } else {
                self.events.push(json!({"event":"cleanup","path":path}));
            }
            return;
        }
        let Some(row) = self.transfers.rows.iter_mut().find(|r| {
            r.key == extra[1]
                && r.request == extra[2]
                && extra[3] == r.stage
                && extra[4] == r.owner
                && r.owner == self.me
                && !r.stage.is_empty()
        }) else {
            return;
        };
        let stage = std::mem::take(&mut row.stage);
        if row.source == Source::Upload {
            let (chat, id) = (row.chat, row.message);
            if stage == "retry" {
                row.state = "failed";
                let kind = if row.kind == "document" {
                    "file"
                } else {
                    &row.kind
                };
                if self.auth != "Ready"
                    || !self.foreground
                    || !row.can_retry()
                    || !row.matches_upload(u)
                    || !self
                        .chats
                        .get(&chat)
                        .is_some_and(|c| ordinary(c) && can_send_composition(c, kind))
                {
                    return;
                }
                let Some(delay) = retry_delay(u) else {
                    row.release(&mut self.events);
                    return;
                };
                if !delay.is_zero() {
                    if let Some(copy) = &mut row.retry {
                        copy.delay = copy.since.elapsed() + delay;
                    }
                    return;
                }
                row.state = "waiting";
                let request = json!({"@type":"resendMessages","chat_id":chat,"message_ids":[id],
                    "paid_message_star_count":0,"@extra":row.begin("resend")});
                self.send(request);
                return;
            }
            if stage == "resend" {
                row.state = "failed";
                let m = &u["messages"][0];
                if ty(u) != "messages"
                    || !owned(m, self.me, chat)
                    || array(&u["messages"]).len() != 1
                {
                    return;
                }
                let Some(copy) = row.retry.take() else { return };
                let new_id = n(&m["id"]);
                row.message = new_id;
                row.file = n(&outgoing_file(m).1["id"]);
                row.state = "active";
                row.done = 0;
                row.rate = 0;
                row.sample = (Instant::now(), 0);
                self.uploads.insert((chat, new_id), copy.path);
                let show = self.pending_ack(chat, m);
                if self.chat == chat && self.foreground {
                    self.history.remove(id);
                    if show {
                        self.put_message(m, false);
                    }
                }
                return;
            }
            row.state = "active";
            row.cancel_failed = true;
            if self.auth != "Ready" || !self.uploads.contains_key(&(chat, id)) {
                return;
            }
            if stage == "delete" && ty(u) == "ok" {
                self.transfers.end_upload(chat, id, "stopped");
                self.done_upload(chat, id);
                return;
            }
            if !self.foreground || !self.chats.get(&chat).is_some_and(ordinary) {
                return;
            }
            let request = match stage {
                "stop"
                    if row.matches_upload(u)
                        && ty(&u["sending_state"]) == "messageSendingStatePending" =>
                {
                    json!({"@type":"getMessageProperties","chat_id":chat,"message_id":id,"@extra":row.begin("rights")})
                }
                "rights"
                    if ty(u) == "messageProperties"
                        && (u["can_be_deleted_only_for_self"] == true
                            || u["can_be_deleted_for_all_users"] == true) =>
                {
                    json!({"@type":"deleteMessages","chat_id":chat,"message_ids":[id],"revoke":false,"@extra":row.begin("delete")})
                }
                _ => return,
            };
            row.state = "waiting";
            row.cancel_failed = false;
            self.send(request);
            return;
        }
        row.state = "failed";
        if self.auth != "Ready" || !self.chats.get(&row.chat).is_some_and(ordinary) {
            return;
        }
        match stage {
            "source"
                if self.foreground
                    && row.valid_source(u)
                    && self.download != row.file
                    && !self.file_consumers.iter().any(|(id, _)| *id == row.file) =>
            {
                row.state = "active";
                row.source = Source::Cache;
                row.done = 0;
                row.rate = 0;
                row.sample = (Instant::now(), 0);
                let request = json!({"@type":"downloadFile","file_id":row.file,"offset":0,"limit":media_limit(&row.kind),
                    "priority":4,"synchronous":true,"@extra":row.begin("cache")});
                self.send(request);
            }
            "cache"
                if ty(u) == "file"
                    && n(&u["id"]) == row.file
                    && u["local"]["is_downloading_completed"] == true
                    && !s(&u["local"]["path"]).is_empty()
                    && n(&u["size"]) <= media_limit(&row.kind) =>
            {
                row.progress(u);
                row.done = row.total.max(row.done);
                row.state = "done";
            }
            _ => {}
        }
    }
}
