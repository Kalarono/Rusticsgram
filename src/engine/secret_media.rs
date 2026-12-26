use super::*;

// Never put a TDLib file, path, caption or thumbnail in the history snapshot.
// A private path can cross JNI only after an explicit hold and a live TTL check.
pub(super) struct Viewer {
    token: i64,
    chat: i64,
    message: i64,
    generation: u64,
    stage: &'static str,
    attachment: Attachment,
    path: String,
}

struct Attachment {
    file: i64,
    kind: &'static str,
    limit: i64,
    timer: i64,
    outgoing: bool,
}

fn format(kind: &str) -> Option<(&'static str, i64)> {
    let (kind, mb) = match kind {
        "photo" => ("photo", 16),
        "gif" => ("gif", 16),
        "gifVideo" => ("gifVideo", 16),
        "video" => ("video", 64),
        "videoNote" => ("videoNote", 64),
        "audio" => ("audio", 64),
        "voice" => ("voice", 24),
        _ => return None,
    };
    Some((kind, mb * 1024 * 1024))
}

fn attachment(m: &V) -> Option<Attachment> {
    let timer = n(&m["self_destruct_type"]["self_destruct_time"]);
    if ty(m) != "message"
        || !m["sending_state"].is_null()
        || !m["ephemeral_content"].is_null()
        || ty(&m["self_destruct_type"]) != "messageSelfDestructTypeTimer"
        || timer <= 0
    {
        return None;
    }
    let file = media(&m["content"]);
    // There is no external document hand-off for this viewer. Only accept
    // formats for which we already have an in-process renderer.
    let kind = if file["kind"] == "document" {
        match s(&m["content"]["document"]["mime_type"]) {
            "image/jpeg" | "image/png" | "image/webp" => "photo",
            "image/gif" => "gif",
            "video/mp4" | "video/webm" => "video",
            "audio/mpeg" | "audio/mp4" | "audio/ogg" | "audio/wav" => "audio",
            _ => return None,
        }
    } else {
        s(&file["kind"])
    };
    let (kind, limit) = format(kind)?;
    let id = n(&file["file"]);
    if id <= 0 || !(0..=limit).contains(&n(&file["size"])) {
        return None;
    }
    Some(Attachment {
        file: id,
        kind,
        limit,
        timer,
        outgoing: m["is_outgoing"] == true,
    })
}

impl Viewer {
    fn request(&mut self, engine: &mut Engine, stage: &'static str, mut request: V) {
        self.stage = stage;
        request["@extra"] = json!(["secretMedia", engine.media_token, stage]);
        engine.send(request);
    }

    fn fetch(&mut self, engine: &mut Engine, stage: &'static str) {
        self.request(
            engine,
            stage,
            json!({"@type":"getMessage","chat_id":self.chat,"message_id":self.message}),
        );
    }

    fn event(&self, state: &str) -> V {
        json!({"event":"secretMedia","state":state,"token":self.token,
            "chat":self.chat,"generation":self.generation,"id":self.message})
    }

    fn matches(&self, u: &V) -> bool {
        u["chat_id"] == self.chat
            && u["id"] == self.message
            && attachment(u).is_some_and(|a| {
                a.kind == self.attachment.kind
                    && a.file == self.attachment.file
                    && a.timer == self.attachment.timer
                    && a.outgoing == self.attachment.outgoing
            })
    }

    fn advance(&mut self, e: &mut Engine, u: &V) -> bool {
        match self.stage {
            "lookup" if n(&u["chat_id"]) == self.chat && u["id"] == self.message => {
                let Some(a) = attachment(u) else {
                    return false;
                };
                if a.kind != self.attachment.kind || a.outgoing != self.attachment.outgoing {
                    return false;
                }
                self.attachment = a;
                e.download = self.attachment.file;
                e.download_limit = self.attachment.limit;
                self.request(e,"download",json!({"@type":"downloadFile","file_id":self.attachment.file,
                    "priority":VIEWER_PRIORITY,"offset":0,"limit":self.attachment.limit,"synchronous":true}));
            }
            "download"
                if ty(u) == "file"
                    && u["id"] == self.attachment.file
                    && u["local"]["is_downloading_completed"] == true
                    && !s(&u["local"]["path"]).is_empty()
                    && (1..=self.attachment.limit).contains(&n(&u["size"])) =>
            {
                e.download = 0;
                self.path = s(&u["local"]["path"]).to_owned();
                self.stage = "ready";
                e.events.push(self.event("ready"));
            }
            "hold" if self.matches(u) => {
                if self.attachment.outgoing {
                    return self.show(e, u);
                }
                self.request(e, "read", json!({"@type":"viewMessages","chat_id":self.chat,
                    "message_ids":[self.message],"source":{"@type":"messageSourceChatHistory"},"force_read":false}));
            }
            "read" if ty(u) == "ok" => {
                self.request(e,"open",json!({"@type":"openMessageContent","chat_id":self.chat,"message_id":self.message}));
            }
            "open" if ty(u) == "ok" => self.fetch(e, "deadline"),
            "deadline" if self.matches(u) => return self.show(e, u),
            _ => return false,
        }
        true
    }

    fn show(&mut self, e: &mut Engine, u: &V) -> bool {
        // TDLib reports 0 before the timer starts. A received message must
        // have a running timer *after* viewMessages and openMessageContent.
        let mut seconds = u["self_destruct_in"].as_f64().unwrap_or(-1.0);
        if seconds == 0.0 && self.attachment.outgoing {
            seconds = self.attachment.timer as f64;
        }
        let auto = u["auto_delete_in"].as_f64().unwrap_or_default();
        if auto > 0.0 {
            seconds = seconds.min(auto);
        }
        let ms = (seconds.min(self.attachment.timer as f64) * 1000.0) as i64;
        if ms <= 0 {
            return false;
        }
        self.stage = "show";
        let mut event = self.event("show");
        event["remainingMs"] = json!(ms);
        event["kind"] = json!(self.attachment.kind);
        event["path"] = json!(std::mem::take(&mut self.path));
        e.events.push(event);
        true
    }
}

impl Engine {
    pub(super) fn ordinary_media_allowed(&self, id: i64) -> bool {
        self.history
            .rows
            .get(&id)
            .is_some_and(|row| row["ephemeral"] != true && row["timed"] != true)
    }

    pub(super) fn ordinary_source_allowed(&self, source: &V) -> bool {
        let mid = n(&source["message"]);
        mid == 0
            || (source["chat"] == self.chat
                && source["generation"] == self.generation
                && n(&source["topic"]) == self.topic_id()
                && self.ordinary_media_allowed(mid))
    }

    fn secret_id(&self) -> i64 {
        self.chats.get(&self.chat).map_or(0, |c| n(&c["secret"]))
    }

    pub(super) fn mark_secret_media(&self, row: &mut V, m: &V) {
        if self.secret_id() == 0 || row["ephemeral"] != true {
            return;
        }
        if let Some(a) = attachment(m) {
            row["secretMedia"] = json!(a.kind);
            row["text"] = json!(tr!(
                "Исчезающее вложение · нажмите для просмотра",
                "Disappearing attachment · tap to view"
            ));
        }
    }

    fn can_hold(&self, chat: i64, id: i64, generation: u64) -> bool {
        self.auth == "Ready"
            && !self.closed
            && self.foreground
            && self.chat != 0
            && self.chat == chat
            && self.generation == generation
            && self.topic_id() == 0
            && self.secret_id() != 0
            && self
                .secret
                .get(&self.secret_id())
                .is_some_and(|s| s.0 == "secretChatStateReady")
            && self.history.rows.get(&id).is_some_and(|row| {
                row["ephemeral"] == true && row["pending"] != true && row["secretMedia"].is_string()
            })
    }

    fn valid_secret_view(&self, view: &Viewer) -> bool {
        self.can_hold(view.chat, view.message, view.generation)
            && self.history.rows[&view.message]["secretMedia"] == view.attachment.kind
    }

    pub(super) fn secret_media_command(&mut self, c: &V) {
        let token = n(&c["token"]);
        let id = n(&c["id"]);
        if token <= 0 || id == 0 || c["chat"] != self.chat || c["generation"] != self.generation {
            return;
        }
        if c["action"] == "prepare" {
            if !self.can_hold(self.chat, id, self.generation) {
                return;
            }
            self.cancel_media();
            let row = &self.history.rows[&id];
            let Some((kind, limit)) = format(s(&row["secretMedia"])) else {
                return;
            };
            let mut view = Viewer {
                token,
                chat: self.chat,
                message: id,
                generation: self.generation,
                stage: "",
                attachment: Attachment {
                    file: 0,
                    kind,
                    limit,
                    timer: 0,
                    outgoing: row["out"] == true,
                },
                path: String::new(),
            };
            view.fetch(self, "lookup");
            self.secret_view = Some(view);
            return;
        }
        let Some(view) = &self.secret_view else {
            return;
        };
        if token != view.token
            || id != view.message
            || view.generation != self.generation
            || view.chat != self.chat
        {
            return;
        }
        if c["action"] == "close" || !self.valid_secret_view(view) {
            self.cancel_media();
        } else if c["action"] == "hold" && view.stage == "ready" {
            let mut view = self.secret_view.take().unwrap();
            view.fetch(self, "hold");
            self.secret_view = Some(view);
        }
    }

    pub(super) fn secret_media_result(&mut self, u: &V) {
        let Some(view) = &self.secret_view else {
            return;
        };
        if u["@extra"][1] != self.media_token || u["@extra"][2] != view.stage {
            return;
        }
        if !self.valid_secret_view(view) {
            self.cancel_media();
            return;
        }
        let mut view = self.secret_view.take().unwrap();
        let ok = view.advance(self, u);
        self.secret_view = Some(view);
        if !ok {
            self.drop_secret_view("failed");
            self.cancel_media();
        }
    }

    pub(super) fn secret_media_update(&mut self, u: &V) {
        let Some(view) = &self.secret_view else {
            return;
        };
        if u["chat_id"] != view.chat {
            return;
        }
        let affected = match ty(u) {
            "updateMessageContent" | "updateMessageEdited" | "updateMessageEphemeralContent" => {
                u["message_id"] == view.message
            }
            "updateMessageContentOpened" => {
                view.attachment.outgoing && u["message_id"] == view.message
            }
            "updateDeleteMessages" => array(&u["message_ids"])
                .iter()
                .any(|id| *id == view.message),
            _ => false,
        };
        if affected {
            self.cancel_media();
        }
    }

    pub(super) fn guard_secret_media(&mut self) {
        // A TDLib update can arrive between a successful download and the
        // frame that would have handed its path to the ordinary viewer.
        for i in 0..self.events.len() {
            if self.events[i]["event"] == "media"
                && !self.ordinary_source_allowed(&self.events[i]["source"])
            {
                self.events[i] = json!({"event":"mediaCancelled"});
            }
        }
        if self
            .secret_view
            .as_ref()
            .is_some_and(|view| !self.valid_secret_view(view))
        {
            self.cancel_media();
        }
    }

    pub(super) fn drop_secret_view(&mut self, state: &str) {
        if let Some(view) = self.secret_view.take() {
            self.events
                .retain(|v| v["event"] != "secretMedia" || v["token"] != view.token);
            self.events.push(view.event(state));
        }
    }

    pub(super) fn dismiss_secret_media(&mut self) {
        if self.secret_view.is_some() {
            self.cancel_media();
        }
    }
}
