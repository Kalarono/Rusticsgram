use super::*;

struct Request {
    op: &'static str,
    seq: i64,
    since: Instant,
}

#[derive(Default)]
pub(super) struct Controls {
    seq: i64,
    page: Option<(u64, Instant)>,
    pending: HashMap<u64, Request>,
    self_seen: bool,
    can_speak: bool,
    sharing: bool,
    presentation_source: Option<i32>,
    cancel_share: Option<i64>,
}

fn video(u: &V) -> Option<V> {
    let endpoint = u["endpoint_id"].as_str()?;
    if ty(u) != "groupCallParticipantVideoInfo"
        || endpoint.is_empty()
        || endpoint.len() > 512
        || endpoint.chars().any(|c| c.is_control())
    {
        return None;
    }
    let paused = u["is_paused"].as_bool()?;
    let list = u["source_groups"].as_array()?;
    if list.is_empty() || list.len() > 32 {
        return None;
    }
    let mut groups = Vec::new();
    for g in list {
        let semantics = g["semantics"].as_str()?;
        let ids = g["source_ids"].as_array()?;
        if ty(g) != "groupCallVideoSourceGroup"
            || semantics.is_empty()
            || semantics.len() > 64
            || ids.is_empty()
            || ids.len() > 32
            || !ids.iter().all(|n| {
                n.as_i64()
                    .is_some_and(|id| id != 0 && i32::try_from(id).is_ok())
            })
        {
            return None;
        }
        groups.push(json!({"semantics":semantics,"source_ids":ids}));
    }
    Some(json!({"endpoint_id":endpoint,"source_groups":groups,"is_paused":paused}))
}

impl Session {
    pub(super) fn participant(&mut self, e: &mut Engine, p: &V) {
        let Some(id) = actor(&p["participant_id"]) else {
            return;
        };
        let mine = p["is_current_user"] == true;
        if ty(p) != "groupCallParticipant" || mine != (id == self.owner) {
            return;
        }
        let removed = s(&p["order"]).is_empty();
        let muted = p["is_muted_for_all_users"] != false;
        let allowed = !removed && (!muted || p["can_unmute_self"] == true);
        if mine {
            self.controls.self_seen = !removed;
            self.controls.can_speak = allowed;
        }
        let mut v = self.event("participant");
        v["id"] = json!(id);
        v["name"] = json!(name(e, id));
        v["source"] = json!(i32::try_from(n(&p["audio_source_id"])).unwrap_or_default());
        v["self"] = json!(mine);
        v["removed"] = json!(removed);
        v["muted"] = json!(muted);
        v["canSpeak"] = json!(allowed);
        v["raised"] = json!(p["is_hand_raised"] == true);
        if mine {
            let screen = &p["screen_sharing_video_info"];
            let ours = self.controls.presentation_source.is_some_and(|source| {
                p["screen_sharing_audio_source_id"] == source
                    && ty(screen) == "groupCallParticipantVideoInfo"
                    && screen["is_paused"] == false
            });
            v["screenActive"] = json!(!removed && ours);
        } else if !removed {
            for (key, field) in [
                ("screen", "screen_sharing_video_info"),
                ("video", "video_info"),
            ] {
                if let Some(info) = video(&p[field]) {
                    v[key] = info;
                }
            }
        }
        e.events.push(v);
    }

    pub(super) fn load(&mut self, e: &mut Engine) {
        if self.controls.page.is_some() || self.video.all {
            return;
        }
        let ticket = send(
            e,
            json!({"@type":"loadGroupCallParticipants","group_call_id":self.video.id,"limit":24}),
        );
        self.controls.page = Some((ticket, Instant::now()));
    }

    fn answer(&self, e: &mut Engine, op: &str, seq: i64, ok: bool, payload: Option<&str>) {
        let mut v = self.event("action");
        v["op"] = json!(op);
        v["seq"] = json!(seq);
        v["ok"] = json!(ok);
        if let Some(value) = payload {
            v["payload"] = json!(value);
        }
        e.events.push(v);
    }

    fn dispatch(&mut self, e: &mut Engine, op: &'static str, seq: i64, mut req: V) {
        req["group_call_id"] = json!(self.video.id);
        let ticket = send(e, req);
        self.controls.pending.insert(
            ticket,
            Request {
                op,
                seq,
                since: Instant::now(),
            },
        );
    }

    fn stop_share(&mut self, e: &mut Engine, seq: i64) {
        self.controls.presentation_source = None;
        if self.controls.pending.values().any(|r| r.op == "share") {
            self.controls.cancel_share = Some(seq);
        } else if self.controls.sharing {
            self.controls.sharing = false;
            self.dispatch(
                e,
                "endShare",
                seq,
                json!({"@type":"endGroupCallScreenSharing"}),
            );
        } else {
            self.answer(e, "endShare", seq, true, None);
        }
    }

    fn may_broadcast(&self) -> bool {
        self.video.can_video && self.controls.can_speak
    }

    pub(super) fn control(&mut self, e: &mut Engine, c: &V) {
        let op = match s(&c["op"]) {
            "clock" | "segment" => return self.request_stream(e, c),
            "participants" => return self.load(e),
            "endShare" => "endShare",
            "share" => "share",
            "camera" => "camera",
            "mic" => "mic",
            "hand" => "hand",
            _ => return,
        };
        let Some(seq) = positive(&c["seq"]).filter(|n| *n > self.controls.seq) else {
            return;
        };
        self.controls.seq = seq;
        if op == "endShare" {
            return self.stop_share(e, seq);
        }
        let Some(enable) = c["enable"].as_bool() else {
            return self.answer(e, op, seq, false, None);
        };
        if self.video.stream || (enable && !e.foreground) {
            return self.answer(e, op, seq, false, None);
        }
        if self
            .controls
            .pending
            .values()
            .any(|pending| pending.op == op)
        {
            if enable {
                return self.answer(e, op, seq, false, None);
            }
            // Mute and camera-off may race a delayed enable response.
            self.controls.pending.retain(|_, r| r.op != op);
        }
        let req = match op {
            "mic" if !enable || self.controls.can_speak => {
                json!({"@type":"toggleGroupCallParticipantIsMuted",
                "participant_id":sender(self.owner),"is_muted":!enable})
            }
            "hand" if self.controls.self_seen => {
                json!({"@type":"toggleGroupCallParticipantIsHandRaised",
                "participant_id":sender(self.owner),"is_hand_raised":enable})
            }
            "camera" if !enable || self.may_broadcast() => {
                json!({"@type":"toggleGroupCallIsMyVideoEnabled",
                "is_my_video_enabled":enable})
            }
            "share"
                if enable
                    && self.may_broadcast()
                    && !self.controls.sharing
                    && !self.controls.pending.values().any(|r| r.op == "endShare") =>
            {
                let Some(audio) = source(s(&c["payload"])) else {
                    return self.answer(e, op, seq, false, None);
                };
                self.controls.presentation_source = Some(audio);
                json!({"@type":"startGroupCallScreenSharing","audio_source_id":audio,"payload":c["payload"]})
            }
            _ => return self.answer(e, op, seq, false, None),
        };
        self.dispatch(e, op, seq, req);
    }

    pub(super) fn result(&mut self, e: &mut Engine, ticket: u64, u: &V) {
        if self.controls.page.is_some_and(|p| p.0 == ticket) {
            self.controls.page = None;
            let mut v = self.event("page");
            v["ok"] = json!(ty(u) == "ok");
            e.events.push(v);
        } else if let Some(req) = self.controls.pending.remove(&ticket) {
            if req.op == "share" {
                self.controls.sharing = ty(u) == "text";
                if let Some(cancel) = self.controls.cancel_share.take() {
                    self.stop_share(e, cancel);
                    return;
                }
                // The admitted presentation may itself have filled the last video slot.
                // A moderator mute or leaving the foreground still cancels it.
                let payload = response(u).filter(|_| self.controls.can_speak && e.foreground);
                if payload.is_none() {
                    self.controls.presentation_source = None;
                }
                if self.controls.sharing && payload.is_none() {
                    self.stop_share(e, req.seq);
                }
                self.answer(e, req.op, req.seq, payload.is_some(), payload);
            } else {
                self.answer(e, req.op, req.seq, ty(u) == "ok", None);
            }
        } else {
            self.stream_result(e, ticket, u);
        }
    }

    pub(super) fn tick(&mut self, e: &mut Engine) -> bool {
        if self.controls.page.is_some_and(|v| v.1.elapsed() >= WAIT) {
            self.controls.page = None;
            let mut v = self.event("page");
            v["ok"] = json!(false);
            e.events.push(v);
        }
        self.expire_stream(e);
        // Missing capture state is unsafe to recover by retrying an enable.
        !self
            .controls
            .pending
            .values()
            .any(|r| r.since.elapsed() >= WAIT)
    }
}
