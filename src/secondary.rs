use crate::engine::tdlib_parameters;
use crate::model::n;
use serde_json::{json, Value as V};
use std::collections::VecDeque;

const MAX_GROUPS: usize = 4;
const MAX_IDS: usize = 64;

#[derive(Default)]
struct Group {
    id: i64,
    count: i64,
    ids: Vec<(i64, bool)>,
}

pub(crate) struct Secondary {
    pub(crate) requests: Vec<V>,
    pub(crate) events: Vec<V>,
    pub(crate) closed: bool,
    slot: V,
    token: V,
    owner: i64,
    params: Option<V>,
    verified: bool,
    checking: bool,
    closing: bool,
    groups: VecDeque<Group>,
}

fn kind(v: &V) -> &str {
    v["@type"].as_str().unwrap_or_default()
}

fn items(v: &V) -> impl Iterator<Item = &V> {
    v.as_array().into_iter().flatten()
}

fn generic(v: &V) -> bool {
    matches!(
        kind(v),
        "notificationTypeNewMessage" | "notificationTypeNewSecretChat"
    )
}

fn group_kind(v: &V) -> bool {
    matches!(
        kind(v),
        "notificationGroupTypeMessages"
            | "notificationGroupTypeMentions"
            | "notificationGroupTypeSecretChat"
    )
}

impl Secondary {
    pub(crate) fn new(start: &V) -> Self {
        Self {
            requests: vec![json!({"@type":"getOption","name":"version"})],
            events: vec![],
            closed: false,
            slot: start["slot"].clone(),
            token: start["token"].clone(),
            owner: start["owner"].as_i64().unwrap_or_default(),
            params: Some(tdlib_parameters(start)),
            verified: false,
            checking: false,
            closing: false,
            groups: VecDeque::new(),
        }
    }

    fn state(&mut self, stage: &str) {
        self.events.push(
            json!({"event":"secondaryState","slot":self.slot,"token":self.token,"stage":stage}),
        );
    }

    fn fail(&mut self, stage: &str) {
        if !self.closing && !self.closed {
            self.state(stage);
            self.close();
        }
    }

    pub(crate) fn close(&mut self) {
        if self.closing || self.closed {
            return;
        }
        self.closing = true;
        self.verified = false;
        self.checking = false;
        self.params = None;
        self.groups.clear();
        self.requests.clear();
        self.requests.push(json!({"@type":"close"}));
    }

    fn alert(&mut self, id: i64, count: i64, ids: &[(i64, bool)], removed: &V) {
        let all: Vec<_> = ids.iter().map(|(id, _)| *id).collect();
        let audible: Vec<_> = ids
            .iter()
            .filter_map(|(id, sound)| sound.then_some(*id))
            .collect();
        let mut event = json!({"event":"secondaryAlert","slot":self.slot,"token":self.token,
            "group":id,"count":count,"added":!all.is_empty(),"ids":all,
            "silent":audible.is_empty(),"audibleIds":audible});
        let removed: Vec<_> = items(removed)
            .filter_map(V::as_i64)
            .filter(|id| *id > 0)
            .take(MAX_IDS + 1)
            .collect();
        if removed.len() > MAX_IDS {
            // Drop this card rather than lose some of an unusually large removal.
            event["reset"] = V::Bool(true);
        } else if !removed.is_empty() {
            event["removedIds"] = json!(removed);
        }
        self.events.push(event);
    }

    fn notifications(&mut self, id: i64, count: i64, added: &V, removed: &V, sound: bool) {
        if id <= 0 {
            return;
        }
        let mut incoming = Vec::new();
        for item in items(added).filter(|item| generic(&item["type"])) {
            if let Some(id) = item["id"].as_i64().filter(|id| *id > 0) {
                if incoming.len() == MAX_IDS {
                    incoming.remove(0);
                }
                incoming.push((id, sound && item["is_silent"] != true));
            }
        }
        if self.verified {
            if !incoming.is_empty() || items(removed).next().is_some() || count == 0 {
                self.alert(id, count.max(0), &incoming, removed);
            }
            return;
        }
        let index = self.groups.iter().position(|g| g.id == id);
        let mut group = index.and_then(|i| self.groups.remove(i)).unwrap_or(Group {
            id,
            ..Default::default()
        });
        group.count = count.max(0);
        group
            .ids
            .retain(|(id, _)| !items(removed).any(|r| r.as_i64() == Some(*id)));
        for item in incoming {
            group.ids.retain(|(id, _)| *id != item.0);
            if group.ids.len() == MAX_IDS {
                group.ids.remove(0);
            }
            group.ids.push(item);
        }
        if group.count > 0 && !group.ids.is_empty() {
            if self.groups.len() == MAX_GROUPS {
                self.groups.pop_front();
            }
            self.groups.push_back(group);
        }
    }

    pub(crate) fn update(&mut self, u: &V) {
        if self.closed {
            return;
        }
        if kind(u) == "updateAuthorizationState" {
            let state = kind(&u["authorization_state"]);
            if state == "authorizationStateClosed" {
                self.closed = true;
                self.closing = true;
                self.verified = false;
                self.checking = false;
                self.params = None;
                self.groups.clear();
                self.state("closed");
                return;
            }
            if self.closing {
                return;
            }
            if (self.verified || self.checking)
                && state != "authorizationStateReady"
                && state != "authorizationStateClosing"
            {
                self.fail("invalid");
                return;
            }
            match state {
                "authorizationStateWaitTdlibParameters" => {
                    if let Some(params) = self.params.take() {
                        self.requests.push(params);
                    }
                }
                "authorizationStateReady" => {
                    if !self.verified && !self.checking {
                        self.checking = true;
                        self.requests
                            .push(json!({"@type":"setOption","name":"online",
                            "value":{"@type":"optionValueBoolean","value":false}}));
                        self.requests.push(
                            json!({"@type":"setOption","name":"notification_group_count_max",
                            "value":{"@type":"optionValueInteger","value":4}}),
                        );
                        self.requests
                            .push(json!({"@type":"getMe","@extra":["secondaryMe"]}));
                    }
                }
                "authorizationStateClosing" => {
                    self.close();
                }
                _ => self.fail("invalid"),
            }
            return;
        }
        if self.closing {
            return;
        }
        let extra = &u["@extra"][0];
        if extra == "secondaryMe" && self.checking {
            self.checking = false;
            if kind(u) == "error" {
                self.fail("error");
            } else if kind(u) != "user" || u["id"].as_i64() != Some(self.owner) || self.owner <= 0 {
                self.fail("invalid");
            } else {
                self.verified = true;
                self.state("ready");
                while let Some(group) = self.groups.pop_front() {
                    self.alert(group.id, group.count, &group.ids, &V::Null);
                }
            }
            return;
        }
        if extra == "init" && kind(u) == "error" {
            self.fail("error");
            return;
        }
        match kind(u) {
            "updateNotificationGroup" if group_kind(&u["type"]) => {
                self.notifications(
                    u["notification_group_id"].as_i64().unwrap_or_default(),
                    u["total_count"].as_i64().unwrap_or_default(),
                    &u["added_notifications"],
                    &u["removed_notification_ids"],
                    n(&u["notification_sound_id"]) != 0,
                );
            }
            "updateActiveNotifications" => {
                if !self.verified {
                    self.groups.clear();
                }
                for g in items(&u["groups"]) {
                    if group_kind(&g["type"]) {
                        self.notifications(
                            g["id"].as_i64().unwrap_or_default(),
                            g["total_count"].as_i64().unwrap_or_default(),
                            &g["notifications"],
                            &V::Null,
                            false,
                        );
                    }
                }
            }
            _ => {}
        }
    }
}

#[cfg(test)]
mod tests;
