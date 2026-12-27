//! Both accounts share TDLib's single receive queue. Never reopen a database until its
//! previous client has actually reached authorizationStateClosed.
use crate::{
    engine::Engine,
    model::{n, s},
    secondary::Secondary,
};
use serde_json::{json, Value as V};
use std::path::Path;

#[derive(Clone, Copy, PartialEq, Eq)]
struct Watch {
    slot: i64,
    token: i64,
}

impl Watch {
    fn from(c: &V) -> Self {
        Self {
            slot: n(&c["slot"]),
            token: n(&c["token"]),
        }
    }
}

struct Other {
    id: i32,
    watch: Watch,
    engine: Secondary,
}

pub(crate) struct Transport {
    id: i32,
    slot: i64,
    dir: String,
    primary: Engine,
    closing: bool,
    secondary: Option<Other>,
    replacement: Option<V>,
    events: Vec<V>,
}

impl Transport {
    pub(crate) fn new(id: i32, start: &V) -> Self {
        Self {
            id,
            slot: n(&start["slot"]),
            dir: s(&start["dir"]).to_owned(),
            primary: Engine::new(start),
            closing: false,
            secondary: None,
            replacement: None,
            events: Vec::new(),
        }
    }

    fn eligible(&self) -> bool {
        !self.closing && self.primary.allows_secondary()
    }

    fn allowed(&self, c: &V) -> bool {
        let w = Watch::from(c);
        let dir = Path::new(&self.dir);
        self.eligible()
            && (1..=3).contains(&self.slot)
            && (1..=3).contains(&w.slot)
            && w.slot != self.slot
            && w.token > 0
            && (1..(1i64 << 53)).contains(&n(&c["owner"]))
            && !s(&c["key"]).is_empty()
            && dir.ends_with(format!("account-{}", self.slot))
            && dir.with_file_name(format!("account-{}", w.slot)) == Path::new(s(&c["dir"]))
    }

    fn rejected(&mut self, w: Watch) {
        self.events
            .push(json!({"event":"secondaryState","stage":"error","slot":w.slot,"token":w.token}));
    }

    fn open(&mut self, c: V, create: impl FnOnce() -> i32) {
        let watch = Watch::from(&c);
        if !self.allowed(&c) {
            self.rejected(watch);
            return;
        }
        if let Some(other) = &mut self.secondary {
            if other.watch != watch {
                other.engine.close();
                self.replacement = Some(c);
            }
            return;
        }
        let id = create();
        if id <= 0 || id == self.id {
            self.rejected(watch);
            return;
        }
        self.secondary = Some(Other {
            id,
            watch,
            engine: Secondary::new(&c),
        });
    }

    fn stop(&mut self, watch: Option<Watch>) {
        if let Some(c) = &self.replacement {
            if watch.is_none() || watch == Some(Watch::from(c)) {
                self.replacement = None;
            }
        }
        if let Some(other) = &mut self.secondary {
            if watch.is_none() || watch == Some(other.watch) {
                other.engine.close();
            }
        }
    }

    pub(crate) fn command(&mut self, c: V, create: impl FnOnce() -> i32) {
        match s(&c["cmd"]) {
            "secondaryStart" => self.open(c, create),
            "secondaryStop" => self.stop(Some(Watch::from(&c))),
            "start" => {}
            _ if !self.primary.closed => {
                if matches!(s(&c["cmd"]), "close" | "logout") {
                    self.closing = true;
                }
                self.primary.command(&c);
                if !self.eligible() {
                    self.stop(None);
                }
            }
            _ => {}
        }
    }

    pub(crate) fn update(&mut self, u: &V, create: impl FnOnce() -> i32) {
        let client = n(&u["@client_id"]);
        if client == i64::from(self.id) {
            if !self.primary.closed {
                self.primary.update(u);
                if !self.eligible() {
                    self.stop(None);
                }
            }
            return;
        }
        let Some(other) = &mut self.secondary else {
            return;
        };
        if client != i64::from(other.id) {
            return;
        }
        other.engine.update(u);
        self.events.append(&mut other.engine.events);
        if other.engine.closed {
            self.secondary = None;
            if let Some(next) = self.replacement.take() {
                self.open(next, create);
            }
        }
    }

    pub(crate) fn send(&mut self, mut send: impl FnMut(i32, V)) {
        if !self.primary.closed {
            for request in self.primary.requests.drain(..) {
                send(self.id, request);
            }
        }
        if let Some(other) = &mut self.secondary {
            for request in other.engine.requests.drain(..) {
                send(other.id, request);
            }
        }
    }

    pub(crate) fn drained(&mut self) {
        if !self.primary.closed {
            self.primary.td_queue_drained();
        }
    }

    pub(crate) fn has_events(&self) -> bool {
        !self.events.is_empty() || (!self.primary.closed && !self.primary.events.is_empty())
    }

    pub(crate) fn flush(&mut self) -> Vec<V> {
        // Java may switch to the companion's slot immediately on receipt of Closed.
        let mut events = std::mem::take(&mut self.events);
        if !self.primary.closed || self.secondary.is_none() {
            events.append(&mut self.primary.flush());
        }
        events
    }

    pub(crate) fn wake_id(&self) -> i32 {
        if self.primary.closed {
            self.secondary.as_ref().map_or(0, |other| other.id)
        } else {
            self.id
        }
    }

    pub(crate) fn done(&self) -> bool {
        self.primary.closed && self.secondary.is_none()
    }
}

#[cfg(test)]
mod tests;
