use super::*;

struct Fetch {
    request: i64,
    clock: bool,
    started: Instant,
}

#[derive(Default)]
pub(super) struct Stream {
    last: i64,
    pending: HashMap<u64, Fetch>,
}

fn segment(c: &V) -> Option<V> {
    let time = positive(&c["time"]).filter(|n| *n <= 9_007_199_254_740_991)?;
    let scale = c["scale"].as_i64().filter(|n| (0..=1).contains(n))?;
    let channel = i32::try_from(c["channel"].as_u64()?).ok()?;
    let quality = match c["quality"].as_str()? {
        "" => V::Null,
        "thumbnail" => json!({"@type":"groupCallVideoQualityThumbnail"}),
        "medium" => json!({"@type":"groupCallVideoQualityMedium"}),
        "full" => json!({"@type":"groupCallVideoQualityFull"}),
        _ => return None,
    };
    Some(
        json!({"@type":"getGroupCallStreamSegment","time_offset":time,"scale":scale,
        "channel_id":channel,"video_quality":quality}),
    )
}

impl Session {
    pub(super) fn request_stream(&mut self, e: &mut Engine, c: &V) {
        let Some(request) = positive(&c["request"]).filter(|n| *n > self.stream.last) else {
            return;
        };
        self.stream.last = request;
        let clock = c["op"] == "clock";
        let fetch = Fetch {
            request,
            clock,
            started: Instant::now(),
        };
        let req = if clock {
            Some(json!({"@type":"getGroupCallStreams"}))
        } else {
            segment(c)
        };
        if let Some(mut req) = req.filter(|_| self.stream.pending.len() < 32) {
            req["group_call_id"] = json!(self.video.id);
            let ticket = send(e, req);
            self.stream.pending.insert(ticket, fetch);
        } else {
            self.answer_stream(e, fetch, &V::Null);
        }
    }

    pub(super) fn stream_result(&mut self, e: &mut Engine, ticket: u64, u: &V) {
        if let Some(fetch) = self.stream.pending.remove(&ticket) {
            self.answer_stream(e, fetch, u);
        }
    }

    pub(super) fn expire_stream(&mut self, e: &mut Engine) {
        if self.stream.pending.is_empty() {
            return;
        }
        let expired: Vec<_> = self
            .stream
            .pending
            .iter()
            .filter(|(_, r)| r.started.elapsed() >= Duration::from_secs(8))
            .map(|(ticket, _)| *ticket)
            .collect();
        for ticket in expired {
            self.stream_result(e, ticket, &V::Null);
        }
    }

    fn answer_stream(&self, e: &mut Engine, fetch: Fetch, u: &V) {
        let mut v = self.event(if fetch.clock { "clock" } else { "segment" });
        v["request"] = json!(fetch.request);
        if fetch.clock {
            let time = if ty(u) == "groupCallStreams" {
                array(&u["streams"])
                    .iter()
                    .filter(|s| ty(s) == "groupCallStream")
                    .filter_map(|s| positive(&s["time_offset"]))
                    .max()
                    .unwrap_or_default()
            } else {
                0
            };
            v["time"] = json!(time);
        } else {
            // TDLib has already fetched an entire segment. Never expose a raw
            // server error to the player, and bound the size of one JNI event.
            let data = s(&u["data"]);
            let valid = ty(u) == "data"
                && !data.is_empty()
                && data.len() <= 2 * 1024 * 1024
                && data.is_ascii();
            let status = if valid {
                "success"
            } else if u.is_null()
                || ty(u) == "data" && data.is_empty()
                || matches!(s(&u["message"]), "TIME_TOO_BIG" | "FLOOD_WAIT" | "TIMEOUT")
                || n(&u["code"]) == 429
            {
                "notReady"
            } else {
                "resync"
            };
            v["status"] = json!(status);
            v["data"] = json!(if valid { data } else { "" });
        }
        e.events.push(v);
    }
}
