use super::*;
use std::time::{Duration, Instant};

mod active;
mod transport;

const TAG: &str = "groupCall";
const WAIT: Duration = Duration::from_secs(30);

#[derive(Default)]
pub(super) struct GroupCalls {
    serial: u64,
    last: i64,
    current: Option<Session>,
    leaving: HashMap<u64, Departure>,
}

struct Departure {
    owner: i64,
    id: i32,
    joining: bool,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Step {
    Chat,
    Access,
    Info,
    Identity,
    Offer,
    Creating,
    Joining,
    Live,
}

#[derive(Default)]
struct Video {
    id: i32,
    unique: i64,
    label: String,
    count: i64,
    stream: bool,
    can_video: bool,
    all: bool,
}

struct Session {
    owner: i64,
    chat: i64,
    generation: u64,
    session: i64,
    title: String,
    channel: bool,
    basic: bool,
    group: i64,
    since: Instant,
    step: Step,
    ticket: u64,
    token: u64,
    payload: String,
    video: Video,
    controls: active::Controls,
    stream: transport::Stream,
}

fn positive(v: &V) -> Option<i64> {
    v.as_i64().filter(|n| *n > 0)
}

fn source(payload: &str) -> Option<i32> {
    if payload.is_empty() || payload.len() > 65536 {
        return None;
    }
    let v: V = serde_json::from_str(payload).ok()?;
    // WebRTC SSRCs are uint32. TDLib takes the same 32 bits as a signed int.
    let id = v["ssrc"].as_i64()?;
    if id == 0 || id < i64::from(i32::MIN) || id > i64::from(u32::MAX) {
        return None;
    }
    Some(id as i32)
}

fn response(u: &V) -> Option<&str> {
    let text = u["text"].as_str()?;
    (ty(u) == "text" && text.len() <= 262144 && serde_json::from_str::<V>(text).ok()?.is_object())
        .then_some(text)
}

fn actor(v: &V) -> Option<i64> {
    match ty(v) {
        "messageSenderUser" => positive(&v["user_id"]),
        "messageSenderChat" => v["chat_id"].as_i64().filter(|id| *id < 0),
        _ => None,
    }
}

fn sender(owner: i64) -> V {
    json!({"@type":"messageSenderUser","user_id":owner})
}

fn name(e: &Engine, id: i64) -> String {
    let title = if id > 0 {
        e.users.get(&id).map(String::as_str)
    } else {
        e.chats.get(&id).map(|c| s(&c["title"]))
    };
    clip(title.unwrap_or_default(), 160)
}

fn send(e: &mut Engine, mut req: V) -> u64 {
    let serial = e.group_calls.serial.wrapping_add(1).max(1);
    e.group_calls.serial = serial;
    req["@extra"] = json!([TAG, serial]);
    e.send(req);
    serial
}

impl Session {
    fn new(e: &Engine, c: &V) -> Option<Self> {
        let row = e.chats.get(&e.chat)?;
        let session = positive(&c["session"])?;
        let basic = positive(&row["basicGroup"]).is_some();
        let group = positive(&row[if basic { "basicGroup" } else { "supergroup" }])?;
        let title = row["title"].as_str()?.to_owned();
        if title.is_empty() || session <= e.group_calls.last {
            return None;
        }
        let call = Self {
            owner: e.me,
            chat: e.chat,
            generation: e.generation,
            session,
            title,
            channel: row["channel"] == true,
            basic,
            group,
            since: Instant::now(),
            step: Step::Chat,
            ticket: 0,
            token: 0,
            payload: String::new(),
            video: Video::default(),
            controls: Default::default(),
            stream: Default::default(),
        };
        (call.matches(c) && call.visible(e)).then_some(call)
    }

    fn matches(&self, c: &V) -> bool {
        c["session"] == self.session
            && c["owner"] == self.owner
            && c["chat"] == self.chat
            && c["generation"] == self.generation
    }

    fn account(&self, e: &Engine) -> bool {
        self.owner > 0 && self.owner == e.me && e.auth == "Ready" && !e.closed
    }

    fn visible(&self, e: &Engine) -> bool {
        self.account(e)
            && e.foreground
            && self.chat < 0
            && self.chat == e.chat
            && self.generation == e.generation
            && e.topic_id() == 0
            && e.forum.is_none()
            && !e.checking_forum
            && e.comments.is_none()
            && e.chats.get(&self.chat).is_some_and(|row| {
                row["title"] == self.title
                    && n(&row["secret"]) == 0
                    && row["direct"] != true
                    && (row["channel"] == true) == self.channel
                    && row[if self.basic {
                        "basicGroup"
                    } else {
                        "supergroup"
                    }] == self.group
            })
    }

    fn event(&self, stage: &str) -> V {
        json!({"event":TAG,"owner":self.owner,"session":self.session,"chat":self.chat,
            "generation":self.generation,"stage":stage,"callId":self.video.id})
    }

    fn status(&self, stage: &str) -> V {
        let mut v = self.event(stage);
        v["stream"] = json!(self.video.stream);
        v["count"] = json!(self.video.count);
        v["canVideo"] = json!(self.video.can_video);
        v["all"] = json!(self.video.all);
        v
    }

    fn request(&mut self, e: &mut Engine, step: Step, req: V) {
        self.since = Instant::now();
        self.step = step;
        self.ticket = send(e, req);
    }

    fn start(&mut self, e: &mut Engine) {
        self.request(
            e,
            Step::Chat,
            json!({"@type":"getChat","chat_id":self.chat}),
        );
    }

    fn chat(&mut self, e: &mut Engine, u: &V) -> Option<()> {
        if ty(u) != "chat"
            || u["id"] != self.chat
            || u["title"] != self.title
            || ty(&u["video_chat"]) != "videoChat"
        {
            return None;
        }
        let id = i32::try_from(u["video_chat"]["group_call_id"].as_i64()?).ok()?;
        if id < 0
            || (self.token != 0 && self.video.id != id)
            || e.group_calls
                .leaving
                .values()
                .any(|p| p.owner == self.owner && p.id == id)
        {
            return None;
        }
        self.video.id = id;
        let kind = &u["type"];
        let req = match ty(kind) {
            "chatTypeBasicGroup"
                if self.basic && !self.channel && kind["basic_group_id"] == self.group =>
            {
                json!({"@type":"getBasicGroup","basic_group_id":self.group})
            }
            "chatTypeSupergroup"
                if !self.basic
                    && kind["supergroup_id"] == self.group
                    && kind["is_channel"] == self.channel =>
            {
                json!({"@type":"getSupergroup","supergroup_id":self.group})
            }
            _ => return None,
        };
        self.request(e, Step::Access, req);
        Some(())
    }

    fn membership(&self, u: &V) -> Option<bool> {
        if u["id"] != self.group {
            return None;
        }
        if self.basic {
            if ty(u) != "basicGroup"
                || u["is_active"] != true
                || n(&u["upgraded_to_supergroup_id"]) != 0
            {
                return None;
            }
        } else if ty(u) != "supergroup"
            || u["is_channel"] != self.channel
            || u["is_direct_messages_group"] == true
        {
            return None;
        }
        let status = &u["status"];
        match ty(status) {
            "chatMemberStatusCreator" if status["is_member"] == true => Some(true),
            "chatMemberStatusAdministrator" => {
                Some(status["rights"]["can_manage_video_chats"] == true)
            }
            "chatMemberStatusMember" => Some(false),
            "chatMemberStatusRestricted" if status["is_member"] == true => Some(false),
            _ => None,
        }
    }

    fn offer(&mut self, e: &mut Engine) {
        self.step = Step::Offer;
        self.since = Instant::now();
        self.token = self.ticket;
        let mut v = self.status("offer");
        v["name"] = json!(name(e, self.owner));
        v["token"] = json!(self.token);
        v["title"] = json!(self.title);
        v["label"] = json!(self.video.label);
        v["channel"] = json!(self.channel);
        v["create"] = json!(self.video.id == 0);
        e.events.push(v);
    }

    fn get_info(&mut self, e: &mut Engine) {
        self.request(
            e,
            Step::Info,
            json!({"@type":"getGroupCall","group_call_id":self.video.id}),
        );
    }

    fn info(&mut self, u: &V) -> Option<()> {
        let unique = n(&u["unique_id"]);
        let label = s(&u["title"]);
        let stream = u["is_rtmp_stream"].as_bool()?;
        if ty(u) != "groupCall"
            || u["id"] != self.video.id
            || unique == 0
            || u["is_video_chat"] != true
            || u["is_live_story"] == true
            || u["is_active"] != true
            || n(&u["scheduled_start_date"]) != 0
            || u["need_rejoin"] == true
            || (self.video.unique != 0
                && (unique != self.video.unique
                    || stream != self.video.stream
                    || (self.step != Step::Live && label != self.video.label)))
        {
            return None;
        }
        self.video.unique = unique;
        self.video.label = label.into();
        self.video.count = n(&u["participant_count"]).max(0);
        self.video.stream = stream;
        self.video.can_video = !stream && u["can_enable_video"] == true;
        self.video.all = u["loaded_all_participants"] == true;
        Some(())
    }

    fn join(&mut self, e: &mut Engine, c: &V) -> Option<()> {
        if c["token"] != self.token {
            return None;
        }
        let payload = c["payload"].as_str()?;
        source(payload)?;
        self.payload = payload.to_owned();
        self.start(e);
        Some(())
    }

    fn advance(&mut self, e: &mut Engine, u: &V) -> Option<()> {
        match self.step {
            Step::Chat => self.chat(e, u)?,
            Step::Access => {
                let manager = self.membership(u)?;
                if self.video.id > 0 {
                    self.get_info(e);
                } else if !manager {
                    return None;
                } else if self.token == 0 {
                    self.offer(e);
                } else {
                    self.request(
                        e,
                        Step::Creating,
                        json!({"@type":"createVideoChat","chat_id":self.chat,
                        "title":"","start_date":0,"is_rtmp_stream":false}),
                    );
                }
            }
            Step::Creating if ty(u) == "groupCallId" => {
                self.video.id = i32::try_from(positive(&u["id"])?).ok()?;
                self.get_info(e);
            }
            Step::Info => {
                if u["is_joined"] != false
                    || (self.token != 0 && self.video.unique == 0 && u["is_rtmp_stream"] != false)
                {
                    return None;
                }
                self.info(u)?;
                self.request(
                    e,
                    Step::Identity,
                    json!({"@type":"getVideoChatAvailableParticipants","chat_id":self.chat}),
                );
            }
            Step::Identity if ty(u) == "messageSenders" => {
                if !array(&u["senders"])
                    .iter()
                    .any(|v| actor(v) == Some(self.owner))
                {
                    return None;
                }
                if self.token == 0 {
                    self.offer(e);
                } else {
                    let audio = source(&self.payload)?;
                    let payload = std::mem::take(&mut self.payload);
                    self.request(e,Step::Joining,json!({"@type":"joinVideoChat","group_call_id":self.video.id,
                        "participant_id":sender(self.owner),"invite_hash":"",
                        "join_parameters":{"@type":"groupCallJoinParameters","audio_source_id":audio,
                        "payload":payload,"is_muted":true,"is_my_video_enabled":false}}));
                }
            }
            Step::Joining => {
                if ty(u) == "error" {
                    self.step = Step::Info;
                    return None;
                }
                self.step = Step::Live;
                let mut joined = self.status("joined");
                joined["payload"] = json!(response(u)?);
                e.events.push(joined);
                self.load(e);
            }
            _ => return None,
        }
        Some(())
    }
}

impl Departure {
    fn send(mut self, e: &mut Engine) {
        self.joining = false;
        let ticket = send(e, json!({"@type":"leaveGroupCall","group_call_id":self.id}));
        e.group_calls.leaving.insert(ticket, self);
    }
}

impl Session {
    fn finish(self, e: &mut Engine, failed: bool, depart: bool) {
        e.events
            .retain(|v| v["event"] != TAG || v["session"] != self.session);
        if !self.account(e) {
            return;
        }
        if depart && matches!(self.step, Step::Joining | Step::Live) {
            let departure = Departure {
                owner: self.owner,
                id: self.video.id,
                joining: self.step == Step::Joining,
            };
            if departure.joining {
                // We don't yet know whether this account actually joined.
                e.group_calls.leaving.insert(self.ticket, departure);
            } else {
                departure.send(e);
            }
        }
        let mut v = self.event(if failed { "error" } else { "closed" });
        if failed {
            v["text"] = json!(tr!(
                "Звонок недоступен. Проверьте права, состояние чата и подключение.",
                "Call unavailable. Check your permissions, chat status and connection."
            ));
        }
        e.events.push(v);
    }

    fn observe(&mut self, e: &mut Engine, u: &V) -> bool {
        match ty(u) {
            "updateChatTitle" if u["chat_id"] == self.chat && self.step != Step::Live => {
                u["title"] == self.title
            }
            "updateChatVideoChat"
                if u["chat_id"] == self.chat
                    && !matches!(self.step, Step::Creating | Step::Chat) =>
            {
                u["video_chat"]["group_call_id"] == self.video.id
            }
            "updateSupergroup" if !self.basic && u["supergroup"]["id"] == self.group => {
                self.allowed(&u["supergroup"])
            }
            "updateBasicGroup" if self.basic && u["basic_group"]["id"] == self.group => {
                self.allowed(&u["basic_group"])
            }
            "updateGroupCall" if self.video.id > 0 && u["group_call"]["id"] == self.video.id => {
                let g = &u["group_call"];
                if !matches!(self.step, Step::Joining | Step::Live) {
                    return g["is_active"] == true
                        && g["is_joined"] != true
                        && n(&g["scheduled_start_date"]) == 0
                        && (self.video.unique == 0
                            || (n(&g["unique_id"]) == self.video.unique
                                && g["is_rtmp_stream"] == self.video.stream
                                && g["title"] == self.video.label));
                }
                if self.info(g).is_none() || (self.step == Step::Live && g["is_joined"] != true) {
                    return false;
                }
                if self.step == Step::Live {
                    // TDLib acknowledges a toggle before a possible asynchronous server refusal.
                    let mut status = self.status("info");
                    status["cameraActive"] =
                        json!(g["is_my_video_enabled"] == true && g["is_my_video_paused"] == false);
                    e.events.push(status);
                }
                true
            }
            "updateGroupCallParticipant"
                if u["group_call_id"] == self.video.id
                    && matches!(self.step, Step::Joining | Step::Live) =>
            {
                self.participant(e, &u["participant"]);
                true
            }
            _ => true,
        }
    }

    fn allowed(&self, g: &V) -> bool {
        self.membership(g)
            .is_some_and(|manager| manager || self.video.id > 0 || self.step == Step::Chat)
    }
}

impl Engine {
    pub(super) fn guard_group_call(&mut self) {
        let Some(mut call) = self.group_calls.current.take() else {
            return;
        };
        if !call.account(self) || (call.step != Step::Live && !call.visible(self)) {
            call.finish(self, false, true);
            return;
        }
        if call.step == Step::Live {
            if !call.tick(self) {
                call.finish(self, true, true);
                return;
            }
        } else {
            let limit = if call.step == Step::Offer {
                Duration::from_secs(90)
            } else {
                WAIT
            };
            if call.since.elapsed() > limit {
                call.finish(self, true, true);
                return;
            }
        }
        self.group_calls.current = Some(call);
    }

    pub(super) fn group_command(&mut self, c: &V) {
        self.guard_group_call();
        let op = s(&c["op"]);
        if op == "prepare" {
            if self.group_calls.current.is_none() {
                if let Some(mut call) = Session::new(self, c) {
                    self.group_calls.last = call.session;
                    call.start(self);
                    self.group_calls.current = Some(call);
                }
            }
            return;
        }
        let Some(mut call) = self.group_calls.current.take_if(|v| v.matches(c)) else {
            return;
        };
        match op {
            "leave" => {
                call.finish(self, false, true);
                return;
            }
            "join" if call.step == Step::Offer => {
                if call.join(self, c).is_none() {
                    call.finish(self, true, false);
                    return;
                }
            }
            _ if call.step == Step::Live => call.control(self, c),
            _ => {}
        }
        self.group_calls.current = Some(call);
    }

    pub(super) fn group_response(&mut self, u: &V) -> bool {
        if u["@extra"][0] != TAG {
            return false;
        }
        self.guard_group_call();
        let Some(ticket) = u["@extra"][1].as_u64() else {
            return true;
        };
        if let Some(old) = self.group_calls.leaving.remove(&ticket) {
            if old.joining
                && self.me == old.owner
                && self.auth == "Ready"
                && !self.closed
                && ty(u) == "text"
            {
                old.send(self);
            }
            return true;
        }
        let Some(mut call) = self.group_calls.current.take() else {
            return true;
        };
        if call.step == Step::Live {
            call.result(self, ticket, u);
        } else if ticket == call.ticket
            && call.step != Step::Offer
            && call.advance(self, u).is_none()
        {
            call.finish(self, true, true);
            return true;
        }
        self.group_calls.current = Some(call);
        true
    }

    pub(super) fn group_update(&mut self, u: &V) {
        if self.group_calls.current.is_none()
            || !matches!(
                ty(u),
                "updateGroupCall"
                    | "updateGroupCallParticipant"
                    | "updateChatVideoChat"
                    | "updateChatTitle"
                    | "updateSupergroup"
                    | "updateBasicGroup"
            )
        {
            return;
        }
        self.guard_group_call();
        let Some(mut call) = self.group_calls.current.take() else {
            return;
        };
        if !call.observe(self, u) {
            let already_left = ty(u) == "updateGroupCall"
                && (u["group_call"]["is_active"] == false
                    || (call.step == Step::Live && u["group_call"]["is_joined"] == false));
            call.finish(self, false, !already_left);
        } else {
            self.group_calls.current = Some(call);
        }
    }

    pub(super) fn stop_group_call(&mut self) {
        if let Some(call) = self.group_calls.current.take() {
            call.finish(self, false, true);
        }
    }
}

#[cfg(test)]
impl GroupCalls {
    pub(super) fn elapse(&mut self, seconds: u64) {
        self.current.as_mut().unwrap().since -= Duration::from_secs(seconds);
    }
}
