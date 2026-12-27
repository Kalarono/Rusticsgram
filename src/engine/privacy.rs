use super::*;
use std::sync::atomic::{AtomicI64, Ordering};

static PRIVACY_ID: AtomicI64 = AtomicI64::new(1);
fn privacy_id() -> i64 {
    PRIVACY_ID.fetch_add(1, Ordering::Relaxed)
}

const SETTINGS: [(&str, &str); 4] = [
    ("phone", "userPrivacySettingShowPhoneNumber"),
    ("status", "userPrivacySettingShowStatus"),
    ("calls", "userPrivacySettingAllowCalls"),
    ("invites", "userPrivacySettingAllowChatInvites"),
];
fn setting(key: &str) -> Option<&'static str> {
    SETTINGS.iter().find(|(k, _)| *k == key).map(|(_, t)| *t)
}
fn setting_key(value: &V) -> Option<&'static str> {
    SETTINGS
        .iter()
        .find(|(_, t)| *t == ty(value))
        .map(|(k, _)| *k)
}
fn privacy_parts(rules: &V) -> Option<(usize, &'static str)> {
    let rows = rules.as_array()?;
    let types: Vec<&str> = rows.iter().map(ty).collect();
    let (prefix, base) = if types.ends_with(&[
        "userPrivacySettingRuleAllowContacts",
        "userPrivacySettingRuleRestrictAll",
    ]) {
        (&types[..types.len() - 2], "contacts")
    } else if types.ends_with(&["userPrivacySettingRuleAllowContacts"]) {
        (&types[..types.len() - 1], "contacts")
    } else if types.ends_with(&["userPrivacySettingRuleAllowAll"]) {
        (&types[..types.len() - 1], "all")
    } else if types.ends_with(&["userPrivacySettingRuleRestrictAll"]) {
        (&types[..types.len() - 1], "nobody")
    } else {
        // TDLib denies unmatched users, even when the rules array is empty.
        // Only a sequence of recognized exceptions is safe to preserve here.
        (&types[..], "nobody")
    };
    if prefix.iter().all(|t| {
        matches!(
            *t,
            "userPrivacySettingRuleAllowUsers"
                | "userPrivacySettingRuleRestrictUsers"
                | "userPrivacySettingRuleAllowChatMembers"
                | "userPrivacySettingRuleRestrictChatMembers"
                | "userPrivacySettingRuleAllowBots"
                | "userPrivacySettingRuleRestrictBots"
                | "userPrivacySettingRuleAllowPremiumUsers"
        )
    }) {
        Some((prefix.len(), base))
    } else {
        None
    }
}
fn privacy_replace(rules: &V, base: &str) -> Option<V> {
    let (prefix, old) = privacy_parts(rules)?;
    if old == base {
        return None;
    }
    let mut rows = rules.as_array()?[..prefix].to_vec();
    match base {
        "all" => rows.push(json!({"@type":"userPrivacySettingRuleAllowAll"})),
        "nobody" => rows.push(json!({"@type":"userPrivacySettingRuleRestrictAll"})),
        "contacts" => {
            rows.push(json!({"@type":"userPrivacySettingRuleAllowContacts"}));
            rows.push(json!({"@type":"userPrivacySettingRuleRestrictAll"}));
        }
        _ => return None,
    }
    Some(json!(rows))
}

enum PrivacyWork {
    Get(&'static str),
    Verify {
        key: &'static str,
        revision: i64,
        base: String,
    },
    Set(&'static str),
    BlockPage {
        offset: i32,
    },
    BlockName {
        revision: i64,
        index: usize,
    },
    VerifyBlock {
        revision: i64,
        sender: V,
        offset: i32,
    },
    Unblock {
        offset: i32,
    },
}
impl PrivacyWork {
    fn key(&self) -> &'static str {
        match self {
            Self::Get(k) | Self::Set(k) | Self::Verify { key: k, .. } => k,
            _ => "__blocked",
        }
    }
}
struct BlockPage {
    offset: i32,
    total: i32,
    revision: i64,
    rows: Vec<V>,
    names_pending: usize,
}

#[derive(Default)]
pub(super) struct Privacy {
    token: Option<i64>,
    offline: bool,
    pending: HashMap<i64, PrivacyWork>,
    snapshots: HashMap<&'static str, (i64, V)>,
    block_offset: Option<i32>,
    block_page: Option<BlockPage>,
}

impl Engine {
    fn privacy_block_publish(&mut self) {
        if let (Some(token), Some(page)) = (self.privacy.token, self.privacy.block_page.as_ref()) {
            let rows: Vec<V> = page
                .rows
                .iter()
                .map(|r| json!({"name":r["name"],"resolved":r["resolved"]}))
                .collect();
            self.events
                .push(json!({"event":"privacy","kind":"blocked","token":token,
                "offset":page.offset,"total":page.total,"revision":page.revision,"rows":rows}));
        }
    }
    fn privacy_block_load(&mut self, offset: i32) {
        if self
            .privacy
            .pending
            .values()
            .any(|w| matches!(w, PrivacyWork::Unblock { .. }))
        {
            return;
        }
        self.privacy.pending.retain(|_, w| w.key() != "__blocked");
        self.privacy.block_offset = Some(offset);
        self.privacy.block_page = None;
        let id = privacy_id();
        self.privacy
            .pending
            .insert(id, PrivacyWork::BlockPage { offset });
        self.privacy_notice("blockBusy", "");
        self.send(
            json!({"@type":"getBlockedMessageSenders","block_list":{"@type":"blockListMain"},
            "offset":offset,"limit":25,"@extra":["privacy",id]}),
        );
    }
    fn privacy_get(&mut self, key: &'static str) {
        let Some(kind) = setting(key) else {
            return;
        };
        if self
            .privacy
            .pending
            .values()
            .any(|w| matches!(w, PrivacyWork::Set(k) if *k == key))
        {
            return;
        }
        self.privacy.pending.retain(|_, w| w.key() != key);
        let id = privacy_id();
        self.privacy.pending.insert(id, PrivacyWork::Get(key));
        self.send(json!({"@type":"getUserPrivacySettingRules","setting":{"@type":kind},"@extra":["privacy",id]}));
    }
    fn privacy_notice(&mut self, kind: &str, key: &str) {
        if let Some(token) = self.privacy.token {
            self.events
                .push(json!({"event":"privacy","kind":kind,"token":token,"key":key}));
        }
    }
    fn privacy_publish(&mut self, key: &'static str, rules: &V) {
        let Some(token) = self.privacy.token else {
            return;
        };
        if !rules.is_array() {
            return;
        }
        let revision = privacy_id();
        self.privacy
            .snapshots
            .insert(key, (revision, rules.clone()));
        let (exceptions, base) = privacy_parts(rules).unwrap_or((0, ""));
        self.events.push(
            json!({"event":"privacy","kind":"rules","token":token,"key":key,
            "revision":revision,"base":base,"exceptions":exceptions>0,"rules":rules}),
        );
    }
    pub(super) fn privacy_update(&mut self, u: &V) {
        let Some(token) = self.privacy.token else {
            return;
        };
        match ty(u) {
            "updateUserPrivacySettingRules" if !self.privacy.offline => {
                if let Some(key) = setting_key(&u["setting"]) {
                    self.privacy
                        .pending
                        .retain(|_, w| w.key() != key || matches!(w, PrivacyWork::Set(_)));
                    self.privacy_publish(key, &u["rules"]["rules"]);
                }
            }
            "updateConnectionState" => {
                let offline = ty(&u["state"]) != "connectionStateReady";
                if offline && !self.privacy.offline {
                    self.privacy.pending.clear();
                    self.privacy.snapshots.clear();
                    self.privacy.block_page = None;
                    self.events
                        .push(json!({"event":"privacy","kind":"offline","token":token}));
                } else if !offline && self.privacy.offline {
                    for (key, _) in SETTINGS {
                        self.privacy_get(key);
                    }
                    if let Some(offset) = self.privacy.block_offset {
                        self.privacy_block_load(offset);
                    }
                }
                self.privacy.offline = offline;
            }
            "updateChatBlockList"
                if !self.privacy.offline
                    && (u["block_list"].is_null() || ty(&u["block_list"]) == "blockListMain") =>
            {
                if let Some(offset) = self.privacy.block_offset {
                    self.privacy_block_load(offset);
                }
            }
            "updateUserFullInfo" if !self.privacy.offline => {
                let listed = self.privacy.block_page.as_ref().is_some_and(|page| {
                    page.rows.iter().any(|r| {
                        ty(&r["sender"]) == "messageSenderUser"
                            && r["sender"]["user_id"] == u["user_id"]
                    })
                });
                if listed || ty(&u["user_full_info"]["block_list"]) == "blockListMain" {
                    if let Some(offset) = self.privacy.block_offset {
                        self.privacy_block_load(offset);
                    }
                }
            }
            _ => {}
        }
    }
    pub(super) fn privacy_command(&mut self, c: &V) {
        match s(&c["cmd"]) {
            "privacyClose" if self.privacy.token == Some(n(&c["token"])) => {
                self.clear_privacy();
            }
            "privacyBlockClose" if self.privacy.token == Some(n(&c["token"])) => {
                self.privacy.block_offset = None;
                self.privacy.block_page = None;
                self.privacy.pending.retain(|_, w| {
                    w.key() != "__blocked" || matches!(w, PrivacyWork::Unblock { .. })
                });
            }
            "privacyOpen" if self.auth == "Ready" && self.foreground && !self.closed => {
                self.clear_privacy();
                self.privacy.token = Some(n(&c["token"]));
                self.privacy.offline = !self.connection_available();
                if self.privacy.offline {
                    self.privacy_notice("offline", "");
                    return;
                }
                for (key, _) in SETTINGS {
                    self.privacy_get(key);
                }
            }
            "privacyGet" if self.privacy.token == Some(n(&c["token"])) && !self.privacy.offline => {
                if let Some((key, _)) = SETTINGS.iter().find(|(k, _)| *k == s(&c["key"])) {
                    self.privacy.snapshots.remove(key);
                    self.privacy_get(key);
                }
            }
            "privacyChange"
                if self.auth == "Ready"
                    && self.foreground
                    && !self.closed
                    && !self.privacy.offline
                    && self.privacy.token == Some(n(&c["token"]))
                    && c["confirmed"] == true =>
            {
                let Some((key, kind)) = SETTINGS.iter().find(|(k, _)| *k == s(&c["key"])) else {
                    return;
                };
                let revision = n(&c["revision"]);
                let base = s(&c["base"]);
                if self.privacy.pending.values().any(|w| w.key() == *key) {
                    return;
                }
                let Some((rev, rules)) = self.privacy.snapshots.get(key) else {
                    return;
                };
                if *rev != revision || privacy_replace(rules, base).is_none() {
                    return;
                }
                let id = privacy_id();
                self.privacy.pending.insert(
                    id,
                    PrivacyWork::Verify {
                        key,
                        revision,
                        base: base.into(),
                    },
                );
                self.privacy_notice("busy", key);
                self.send(json!({"@type":"getUserPrivacySettingRules","setting":{"@type":kind},"@extra":["privacy",id]}));
            }
            "privacyBlocked"
                if self.auth == "Ready"
                    && self.foreground
                    && !self.closed
                    && !self.privacy.offline
                    && self.privacy.token == Some(n(&c["token"])) =>
            {
                let offset = n(&c["offset"]);
                if offset >= 0 && offset <= i32::MAX as i64 {
                    self.privacy_block_load(offset as i32);
                }
            }
            "privacyUnblock"
                if self.auth == "Ready"
                    && self.foreground
                    && !self.closed
                    && !self.privacy.offline
                    && self.privacy.token == Some(n(&c["token"]))
                    && c["confirmed"] == true =>
            {
                let Some(page) = self.privacy.block_page.as_ref() else {
                    return;
                };
                if page.revision != n(&c["revision"])
                    || self.privacy.pending.values().any(|w| {
                        matches!(
                            w,
                            PrivacyWork::VerifyBlock { .. } | PrivacyWork::Unblock { .. }
                        )
                    })
                {
                    return;
                }
                let Some(row) = page.rows.get(n(&c["index"]) as usize) else {
                    return;
                };
                if s(&row["name"]).is_empty() {
                    return;
                }
                let sender = row["sender"].clone();
                let offset = page.offset;
                let revision = page.revision;
                let id = privacy_id();
                self.privacy.pending.insert(
                    id,
                    PrivacyWork::VerifyBlock {
                        revision,
                        sender,
                        offset,
                    },
                );
                self.privacy_notice("blockBusy", "");
                self.send(json!({"@type":"getBlockedMessageSenders","block_list":{"@type":"blockListMain"},
                    "offset":offset,"limit":25,"@extra":["privacy",id]}));
            }
            _ => {}
        }
    }
    pub(super) fn privacy_response(&mut self, u: &V) -> bool {
        if s(&u["@extra"][0]) != "privacy" {
            return false;
        }
        let Some(work) = self.privacy.pending.remove(&n(&u["@extra"][1])) else {
            return true;
        };
        if self.privacy.token.is_none() {
            return true;
        }
        match work {
            PrivacyWork::Get(key) => {
                if ty(u) == "userPrivacySettingRules" && u["rules"].is_array() {
                    self.privacy_publish(key, &u["rules"]);
                } else {
                    self.privacy.snapshots.remove(key);
                    self.privacy_notice("error", key);
                }
            }
            PrivacyWork::Verify {
                key,
                revision,
                base,
            } => {
                let current = self.privacy.snapshots.get(key);
                let same =
                    current.is_some_and(|(rev, rules)| *rev == revision && *rules == u["rules"]);
                let replacement = if same && ty(u) == "userPrivacySettingRules" {
                    privacy_replace(&u["rules"], &base)
                } else {
                    None
                };
                if let Some(rules) = replacement {
                    if self.auth == "Ready"
                        && self.foreground
                        && !self.closed
                        && !self.privacy.offline
                    {
                        let id = privacy_id();
                        self.privacy.pending.insert(id, PrivacyWork::Set(key));
                        self.send(json!({"@type":"setUserPrivacySettingRules","setting":{"@type":setting(key).unwrap()},
                            "rules":{"@type":"userPrivacySettingRules","rules":rules},"@extra":["privacy",id]}));
                    }
                } else {
                    self.privacy_notice(if ty(u) == "error" { "error" } else { "changed" }, key);
                    self.privacy.snapshots.remove(key);
                    self.privacy_get(key);
                }
            }
            PrivacyWork::Set(key) => {
                self.privacy_notice(if ty(u) == "ok" { "saved" } else { "error" }, key);
                self.privacy.snapshots.remove(key);
                self.privacy_get(key);
            }
            PrivacyWork::BlockPage { offset } => {
                if ty(u) != "messageSenders" || !u["senders"].is_array() {
                    self.privacy_notice("blockError", "");
                    return true;
                }
                let revision = privacy_id();
                let rows: Vec<V> = array(&u["senders"])
                    .iter()
                    .filter(|v| matches!(ty(v), "messageSenderUser" | "messageSenderChat"))
                    .map(|v| json!({"sender":v,"name":"","resolved":false}))
                    .collect();
                let total = n(&u["total_count"]).clamp(0, i32::MAX as i64) as i32;
                let lookups: Vec<V> = rows.iter().map(|r| r["sender"].clone()).collect();
                self.privacy.block_page = Some(BlockPage {
                    offset,
                    total,
                    revision,
                    rows,
                    names_pending: lookups.len(),
                });
                self.privacy_block_publish();
                for (index, sender) in lookups.iter().enumerate() {
                    let request = match ty(sender) {
                        "messageSenderUser" => {
                            json!({"@type":"getUser","user_id":sender["user_id"]})
                        }
                        _ => json!({"@type":"getChat","chat_id":sender["chat_id"]}),
                    };
                    let id = privacy_id();
                    self.privacy
                        .pending
                        .insert(id, PrivacyWork::BlockName { revision, index });
                    let mut request = request;
                    request["@extra"] = json!(["privacy", id]);
                    self.send(request);
                }
            }
            PrivacyWork::BlockName { revision, index } => {
                let Some(page) = self.privacy.block_page.as_mut() else {
                    return true;
                };
                if page.revision != revision {
                    return true;
                }
                let Some(row) = page.rows.get_mut(index) else {
                    return true;
                };
                let sender = &row["sender"];
                let name = match ty(u) {
                    "user" if ty(sender) == "messageSenderUser" && u["id"] == sender["user_id"] => {
                        format!("{} {}", s(&u["first_name"]), s(&u["last_name"]))
                            .trim()
                            .to_owned()
                    }
                    "chat" if ty(sender) == "messageSenderChat" && u["id"] == sender["chat_id"] => {
                        s(&u["title"]).to_owned()
                    }
                    _ => String::new(),
                };
                row["name"] = json!(name);
                row["resolved"] = json!(true);
                page.names_pending = page.names_pending.saturating_sub(1);
                if page.names_pending == 0 {
                    self.privacy_block_publish();
                }
            }
            PrivacyWork::VerifyBlock {
                revision,
                sender,
                offset,
            } => {
                let same = self
                    .privacy
                    .block_page
                    .as_ref()
                    .is_some_and(|p| p.revision == revision);
                let present = ty(u) == "messageSenders" && array(&u["senders"]).contains(&sender);
                if same
                    && present
                    && self.auth == "Ready"
                    && self.foreground
                    && !self.closed
                    && !self.privacy.offline
                {
                    let id = privacy_id();
                    self.privacy
                        .pending
                        .insert(id, PrivacyWork::Unblock { offset });
                    self.send(
                        json!({"@type":"setMessageSenderBlockList","sender_id":sender,
                        "block_list":null,"@extra":["privacy",id]}),
                    );
                } else {
                    self.privacy_notice("blockChanged", "");
                    self.privacy_block_load(offset);
                }
            }
            PrivacyWork::Unblock { offset } => {
                if self.privacy.block_offset.is_none() {
                    return true;
                }
                self.privacy_notice(
                    if ty(u) == "ok" {
                        "blockSaved"
                    } else {
                        "blockError"
                    },
                    "",
                );
                self.privacy_block_load(offset);
            }
        }
        true
    }
    pub(super) fn clear_privacy(&mut self) {
        self.privacy = Default::default();
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn opening_requests_phone_rules() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"privacyOpen","token":1}));
        assert_eq!(
            engine.requests.first().map(ty),
            Some("getUserPrivacySettingRules")
        );
        assert_eq!(
            ty(&engine.requests[0]["setting"]),
            "userPrivacySettingShowPhoneNumber"
        );
    }
}

#[cfg(test)]
mod response_tests {
    use super::*;
    #[test]
    fn unmatched_users_are_denied_even_without_an_explicit_final_rule() {
        for (rules, base) in [
            (json!([]), "nobody"),
            (
                json!([{"@type":"userPrivacySettingRuleAllowUsers","user_ids":[12]}]),
                "nobody",
            ),
            (
                json!([{"@type":"userPrivacySettingRuleAllowContacts"}]),
                "contacts",
            ),
        ] {
            let mut engine = Engine::new(&json!({}));
            engine.auth = "Ready".into();
            engine.requests.clear();
            engine.command(&json!({"cmd":"privacyOpen","token":42}));
            let extra = engine.requests[0]["@extra"].clone();
            engine.update(&json!({"@type":"userPrivacySettingRules","@extra":extra,"rules":rules}));
            let events = engine.flush();
            let event = events.iter().find(|e| e["event"] == "privacy").unwrap();
            assert_eq!(event["base"], base);
            assert_eq!(event["rules"], rules);
        }
    }

    #[test]
    fn server_rules_are_displayed_in_order() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"privacyOpen","token":42}));
        let extra = engine.requests[0]["@extra"].clone();
        engine.update(
            &json!({"@type":"userPrivacySettingRules","@extra":extra,"rules":[
                {"@type":"userPrivacySettingRuleRestrictUsers","user_ids":[123]},
                {"@type":"userPrivacySettingRuleAllowContacts"},
                {"@type":"userPrivacySettingRuleRestrictAll"}
            ]}),
        );
        let events = engine.flush();
        let event = events.iter().find(|e| e["event"] == "privacy").unwrap();
        assert_eq!(event["token"], 42);
        assert_eq!(event["key"], "phone");
        assert_eq!(event["base"], "contacts");
        assert_eq!(event["exceptions"], true);
        assert_eq!(event["rules"][0]["user_ids"][0], 123);
    }
}

#[cfg(test)]
mod update_tests {
    use super::*;
    #[test]
    fn newer_update_rejects_an_older_get() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"privacyOpen","token":7}));
        let extra = engine.requests[0]["@extra"].clone();
        engine.privacy_update(&json!({"@type":"updateUserPrivacySettingRules",
            "setting":{"@type":"userPrivacySettingShowPhoneNumber"},
            "rules":{"@type":"userPrivacySettingRules","rules":[{"@type":"userPrivacySettingRuleRestrictAll"}]}}));
        engine.update(&json!({"@type":"userPrivacySettingRules","@extra":extra,
            "rules":[{"@type":"userPrivacySettingRuleAllowAll"}]}));
        let events = engine.flush();
        assert_eq!(events.iter().filter(|e| e["event"] == "privacy").count(), 1);
        assert_eq!(
            events.iter().find(|e| e["event"] == "privacy").unwrap()["base"],
            "nobody"
        );
    }
}

#[cfg(test)]
mod change_tests {
    use super::*;
    #[test]
    fn confirmed_change_rechecks_and_preserves_exceptions() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"privacyOpen","token":8}));
        let extra = engine.requests[0]["@extra"].clone();
        let rules = json!([{"@type":"userPrivacySettingRuleRestrictUsers","user_ids":[123]},
            {"@type":"userPrivacySettingRuleAllowAll"}]);
        engine.update(&json!({"@type":"userPrivacySettingRules","@extra":extra,"rules":rules}));
        let events = engine.flush();
        let revision = events.iter().find(|e| e["event"] == "privacy").unwrap()["revision"].clone();
        engine.requests.clear();
        engine.command(&json!({"cmd":"privacyChange","token":8,"key":"phone","revision":revision,"base":"nobody","confirmed":true}));
        assert_eq!(engine.requests.len(), 1);
        assert_eq!(ty(&engine.requests[0]), "getUserPrivacySettingRules");
        let extra = engine.requests[0]["@extra"].clone();
        engine.update(&json!({"@type":"userPrivacySettingRules","@extra":extra,"rules":rules}));
        let set = engine.requests.last().unwrap();
        assert_eq!(ty(set), "setUserPrivacySettingRules");
        assert_eq!(set["rules"]["rules"][0]["user_ids"][0], 123);
        assert_eq!(
            ty(&set["rules"]["rules"][1]),
            "userPrivacySettingRuleRestrictAll"
        );
    }
}

#[cfg(test)]
mod block_tests {
    use super::*;
    #[test]
    fn unblock_checks_the_current_page_before_mutating() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.command(&json!({"cmd":"privacyOpen","token":9}));
        engine.requests.clear();
        engine.command(&json!({"cmd":"privacyBlocked","token":9,"offset":0}));
        let request = engine.requests.pop().unwrap();
        assert_eq!(ty(&request), "getBlockedMessageSenders");
        let sender = json!({"@type":"messageSenderUser","user_id":123});
        engine.update(&json!({"@type":"messageSenders","@extra":request["@extra"],"total_count":1,"senders":[sender]}));
        let lookup = engine.requests.last().unwrap();
        assert_eq!(ty(lookup), "getUser");
        let extra = lookup["@extra"].clone();
        engine.update(
            &json!({"@type":"user","@extra":extra,"id":123,"first_name":"Ada","last_name":"L"}),
        );
        let events = engine.flush();
        let page = events
            .iter()
            .rev()
            .find(|e| e["kind"] == "blocked")
            .unwrap();
        assert_eq!(page["rows"][0]["name"], "Ada L");
        let revision = page["revision"].clone();
        engine.requests.clear();
        engine.command(&json!({"cmd":"privacyUnblock","token":9,"revision":revision,"index":0,"confirmed":true}));
        let verify = engine.requests.pop().unwrap();
        assert_eq!(ty(&verify), "getBlockedMessageSenders");
        engine.update(&json!({"@type":"messageSenders","@extra":verify["@extra"],"total_count":1,"senders":[sender]}));
        let set = engine.requests.last().unwrap();
        assert_eq!(ty(set), "setMessageSenderBlockList");
        assert_eq!(set["sender_id"], sender);
        assert!(set["block_list"].is_null());
    }
}

#[cfg(test)]
mod classification_tests {
    use super::*;
    #[test]
    fn everyone_except_contacts_is_not_contacts_only() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"privacyOpen","token":10}));
        let extra = engine.requests[0]["@extra"].clone();
        engine.update(
            &json!({"@type":"userPrivacySettingRules","@extra":extra,"rules":[
            {"@type":"userPrivacySettingRuleRestrictContacts"},
            {"@type":"userPrivacySettingRuleAllowAll"}]}),
        );
        let events = engine.flush();
        assert_eq!(
            events.iter().find(|e| e["event"] == "privacy").unwrap()["base"],
            ""
        );
    }
}

#[cfg(test)]
mod close_tests {
    use super::*;
    #[test]
    fn closing_block_list_discards_late_page() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.command(&json!({"cmd":"privacyOpen","token":11}));
        engine.command(&json!({"cmd":"privacyBlocked","token":11,"offset":0}));
        let extra = engine.requests.last().unwrap()["@extra"].clone();
        engine.flush();
        engine.command(&json!({"cmd":"privacyBlockClose","token":11}));
        engine
            .update(&json!({"@type":"messageSenders","@extra":extra,"total_count":0,"senders":[]}));
        assert!(!engine.flush().iter().any(|e| e["kind"] == "blocked"));
    }
}

#[cfg(test)]
mod offline_tests {
    use super::*;
    #[test]
    fn opening_while_disconnected_waits_for_reconnection() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateWaitingForNetwork"}}));
        engine.requests.clear();
        engine.flush();
        engine.command(&json!({"cmd":"privacyOpen","token":12}));
        assert!(!engine
            .requests
            .iter()
            .any(|r| ty(r) == "getUserPrivacySettingRules"));
        assert!(engine.flush().iter().any(|e| e["kind"] == "offline"));
        engine.update(
            &json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}),
        );
        assert_eq!(
            engine
                .requests
                .iter()
                .filter(|r| ty(r) == "getUserPrivacySettingRules")
                .count(),
            4
        );
    }
}

#[cfg(test)]
mod name_tests {
    use super::*;
    #[test]
    fn failed_name_lookup_is_reported_as_unavailable() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.command(&json!({"cmd":"privacyOpen","token":13}));
        engine.command(&json!({"cmd":"privacyBlocked","token":13,"offset":0}));
        let extra = engine.requests.last().unwrap()["@extra"].clone();
        engine.update(
            &json!({"@type":"messageSenders","@extra":extra,"total_count":1,
            "senders":[{"@type":"messageSenderUser","user_id":123}]}),
        );
        let extra = engine.requests.last().unwrap()["@extra"].clone();
        engine.flush();
        engine.update(&json!({"@type":"error","code":400,"message":"synthetic","@extra":extra}));
        let events = engine.flush();
        assert_eq!(
            events.iter().find(|e| e["kind"] == "blocked").unwrap()["rows"][0]["resolved"],
            true
        );
    }
}

#[cfg(test)]
mod unrelated_update_tests {
    use super::*;
    #[test]
    fn unrelated_user_info_does_not_reload_blocked_page() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.command(&json!({"cmd":"privacyOpen","token":14}));
        engine.command(&json!({"cmd":"privacyBlocked","token":14,"offset":0}));
        let extra = engine.requests.last().unwrap()["@extra"].clone();
        engine.update(
            &json!({"@type":"messageSenders","@extra":extra,"total_count":1,
            "senders":[{"@type":"messageSenderUser","user_id":123}]}),
        );
        engine.requests.clear();
        engine.privacy_update(&json!({"@type":"updateUserFullInfo","user_id":456,
            "user_full_info":{"@type":"userFullInfo","block_list":null}}));
        assert!(engine.requests.is_empty());
    }
}
