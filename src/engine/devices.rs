use super::*;

#[derive(Default)]
pub(super) struct Devices {
    token: Option<i64>,
    serial: u64,
    revision: u64,
    sessions: Vec<Session>,
    phase: Phase,
    selected: Option<(i64, u64)>,
}

#[derive(Default, PartialEq)]
enum Phase {
    #[default]
    Idle,
    Loading,
    Listed,
    Confirming,
    Verifying,
    Terminating,
}

struct Session {
    id: i64,
    current: bool,
    display: V,
}

fn display_text(v: &V) -> String {
    s(v).chars()
        .filter(|c| {
            !c.is_control() && !matches!(*c, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
        })
        .take(80)
        .collect::<String>()
        .trim()
        .to_owned()
}

fn session_id(v: &V) -> Option<i64> {
    let text = v.as_str()?;
    let id = text.parse::<i64>().ok()?;
    (id.to_string() == text).then_some(id)
}

// Reject the whole response if it cannot establish which session is current.
fn parse_sessions(u: &V) -> Option<Vec<Session>> {
    if ty(u) != "sessions" {
        return None;
    }
    let rows = u["sessions"].as_array()?;
    let mut sessions: Vec<Session> = Vec::new();
    for row in rows {
        let id = session_id(&row["id"])?;
        let current = row["is_current"].as_bool()?;
        if ty(row) != "session" || sessions.iter().any(|old| old.id == id) {
            return None;
        }
        let index = sessions.len();
        sessions.push(Session { id, current, display: json!({"index":index,"current":current,
            "device":display_text(&row["device_model"]),"app":display_text(&row["application_name"]),
            "platform":display_text(&row["platform"]),"lastActive":row["last_active_date"].as_i64().unwrap_or(0)}) });
    }
    (sessions.iter().filter(|row| row.current).count() == 1).then_some(sessions)
}

impl Engine {
    fn devices_load(&mut self) {
        self.devices.serial = self.devices.serial.wrapping_add(1);
        self.devices.phase = Phase::Loading;
        self.devices.selected = None;
        self.devices.sessions.clear();
        self.events
            .push(json!({"event":"devices","token":self.devices.token,"phase":"loading"}));
        self.send(json!({"@type":"getActiveSessions","@extra":["devicesList",self.devices.token,self.devices.serial]}));
    }

    fn devices_error(&mut self) {
        self.devices.phase = Phase::Idle;
        self.devices.selected = None;
        self.devices.sessions.clear();
        self.events
            .push(json!({"event":"devices","token":self.devices.token,"phase":"error"}));
    }

    pub(super) fn devices_command(&mut self, c: &V) {
        let cmd = s(&c["cmd"]);
        let token = n(&c["token"]);
        if cmd == "devicesClose" {
            if self.devices.token == Some(token) {
                self.clear_devices();
            }
            return;
        }
        if self.auth != "Ready" || !self.foreground || self.closed || token <= 0 {
            return;
        }
        if cmd == "devicesOpen" {
            self.devices.token = Some(token);
            self.devices_load();
            return;
        }
        if self.devices.token != Some(token) {
            return;
        }
        match cmd {
            "devicesSelect"
                if self.devices.phase == Phase::Listed
                    && c["revision"].as_u64() == Some(self.devices.revision) =>
            {
                let Some(row) = c["index"]
                    .as_u64()
                    .and_then(|i| usize::try_from(i).ok())
                    .and_then(|i| self.devices.sessions.get(i))
                    .filter(|row| !row.current)
                else {
                    return;
                };
                let id = row.id;
                let device = row.display["device"].clone();
                self.devices.serial = self.devices.serial.wrapping_add(1);
                let action = self.devices.serial;
                self.devices.selected = Some((id, action));
                self.devices.phase = Phase::Confirming;
                self.events
                    .push(json!({"event":"devices","token":token,"phase":"confirm",
                    "action":action,"device":device}));
            }
            "devicesCancel"
                if self.devices.phase == Phase::Confirming
                    && self
                        .devices
                        .selected
                        .is_some_and(|(_, a)| c["action"].as_u64() == Some(a)) =>
            {
                self.devices.selected = None;
                self.devices.phase = Phase::Listed;
            }
            "devicesConfirm"
                if self.devices.phase == Phase::Confirming
                    && self
                        .devices
                        .selected
                        .is_some_and(|(_, a)| c["action"].as_u64() == Some(a)) =>
            {
                let (_, action) = self.devices.selected.unwrap();
                self.devices.phase = Phase::Verifying;
                self.events
                    .push(json!({"event":"devices","token":token,"phase":"working"}));
                self.send(
                    json!({"@type":"getActiveSessions","@extra":["devicesVerify",token,action]}),
                );
            }
            _ => {}
        }
    }

    pub(super) fn devices_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        let tag = s(&extra[0]);
        if !matches!(tag, "devicesList" | "devicesVerify" | "devicesTerminate") {
            return false;
        }
        if !self.foreground
            || self.auth != "Ready"
            || self.closed
            || self.devices.token.is_none()
            || extra[1].as_i64() != self.devices.token
        {
            return true;
        }
        match tag {
            "devicesList"
                if self.devices.phase == Phase::Loading
                    && extra[2].as_u64() == Some(self.devices.serial) =>
            {
                let Some(sessions) = parse_sessions(u) else {
                    self.devices_error();
                    return true;
                };
                let visible: Vec<V> = sessions.iter().map(|row| row.display.clone()).collect();
                self.devices.sessions = sessions;
                self.devices.revision = self.devices.serial;
                self.devices.phase = Phase::Listed;
                self.events.push(
                    json!({"event":"devices","token":self.devices.token,"phase":"list",
                    "revision":self.devices.revision,"sessions":visible}),
                );
            }
            "devicesVerify" if self.devices.phase == Phase::Verifying => {
                let Some((id, action)) = self.devices.selected else {
                    return true;
                };
                if extra[2].as_u64() != Some(action) {
                    return true;
                }
                let safe = parse_sessions(u)
                    .is_some_and(|rows| rows.iter().any(|row| row.id == id && !row.current));
                if !safe {
                    self.devices_error();
                    return true;
                }
                self.devices.phase = Phase::Terminating;
                self.send(
                    json!({"@type":"terminateSession","session_id":id.to_string(),
                    "@extra":["devicesTerminate",self.devices.token,action]}),
                );
            }
            "devicesTerminate" if self.devices.phase == Phase::Terminating => {
                if !self
                    .devices
                    .selected
                    .is_some_and(|(_, a)| extra[2].as_u64() == Some(a))
                {
                    return true;
                }
                if ty(u) == "ok" {
                    self.devices_load();
                } else {
                    self.devices_error();
                }
            }
            _ => {}
        }
        true
    }
    pub(super) fn clear_devices(&mut self) {
        let serial = self.devices.serial;
        self.devices = Devices {
            serial,
            ..Default::default()
        };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opening_requests_active_sessions() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"devicesOpen","token":1}));
        assert_eq!(engine.requests.last().map(ty), Some("getActiveSessions"));
    }

    #[test]
    fn list_exposes_only_display_fields_and_current_marker() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"devicesOpen","token":1}));
        let extra = engine.requests.pop().unwrap()["@extra"].clone();
        engine.update(&json!({"@type":"sessions","@extra":extra,"sessions":[
            {"@type":"session","id":"9007199254740993","is_current":true,"device_model":"Phone","ip_address":"secret"},
            {"@type":"session","id":"9007199254740994","is_current":false,"device_model":"Tablet"}
        ]}));
        let events = engine.flush();
        let event = events
            .iter()
            .find(|e| e["event"] == "devices" && e["phase"] == "list")
            .unwrap();
        assert_eq!(event["sessions"].as_array().unwrap().len(), 2);
        assert_eq!(event["sessions"][0]["current"], true);
        assert_eq!(event["sessions"][1]["current"], false);
        assert!(!event.to_string().contains("900719925474099"));
        assert!(!event.to_string().contains("secret"));
    }

    #[test]
    fn termination_requires_selection_confirmation_and_fresh_verification() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"devicesOpen","token":1}));
        let extra = engine.requests.pop().unwrap()["@extra"].clone();
        let rows = json!([
            {"@type":"session","id":"101","is_current":true},
            {"@type":"session","id":"102","is_current":false}
        ]);
        engine.update(&json!({"@type":"sessions","@extra":extra,"sessions":rows}));
        let list = engine
            .flush()
            .into_iter()
            .find(|e| e["event"] == "devices" && e["phase"] == "list")
            .unwrap();
        engine.command(
            &json!({"cmd":"devicesSelect","token":1,"revision":list["revision"],"index":0}),
        );
        assert!(engine.requests.is_empty());
        engine.command(
            &json!({"cmd":"devicesSelect","token":1,"revision":list["revision"],"index":1}),
        );
        let confirm = engine
            .flush()
            .into_iter()
            .find(|e| e["phase"] == "confirm")
            .unwrap();
        assert!(engine.requests.is_empty());
        engine.command(&json!({"cmd":"devicesConfirm","token":1,"action":confirm["action"]}));
        let verify = engine.requests.pop().unwrap();
        assert_eq!(ty(&verify), "getActiveSessions");
        engine.update(&json!({"@type":"sessions","@extra":verify["@extra"],"sessions":rows}));
        let request = engine.requests.pop().unwrap();
        assert_eq!(ty(&request), "terminateSession");
        assert_eq!(request["session_id"], "102");
        engine.command(&json!({"cmd":"devicesConfirm","token":1,"action":confirm["action"]}));
        assert!(engine.requests.is_empty());
    }

    #[test]
    fn closed_and_reopened_scope_rejects_old_responses() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"devicesOpen","token":1}));
        let old = engine.requests.pop().unwrap()["@extra"].clone();
        engine.command(&json!({"cmd":"devicesClose","token":1}));
        engine.command(&json!({"cmd":"devicesOpen","token":1}));
        let fresh = engine.requests.pop().unwrap()["@extra"].clone();
        engine.flush();
        engine.update(&json!({"@type":"sessions","@extra":old,"sessions":[
            {"@type":"session","id":"101","is_current":true}
        ]}));
        assert!(!engine.flush().iter().any(|e| e["event"] == "devices"));
        assert_ne!(old, fresh);
    }

    #[test]
    fn verification_never_terminates_current_missing_or_unproven_sessions() {
        for case in [
            "current",
            "missing",
            "no_flag",
            "numeric_id",
            "duplicate",
            "background",
        ] {
            let mut engine = Engine::new(&json!({}));
            engine.auth = "Ready".into();
            engine.requests.clear();
            engine.command(&json!({"cmd":"devicesOpen","token":1}));
            let extra = engine.requests.pop().unwrap()["@extra"].clone();
            engine.update(&json!({"@type":"sessions","@extra":extra,"sessions":[
                {"@type":"session","id":"101","is_current":true},
                {"@type":"session","id":"102","is_current":false}
            ]}));
            let list = engine
                .flush()
                .into_iter()
                .find(|e| e["phase"] == "list")
                .unwrap();
            engine.command(
                &json!({"cmd":"devicesSelect","token":1,"revision":list["revision"],"index":1}),
            );
            let confirm = engine
                .flush()
                .into_iter()
                .find(|e| e["phase"] == "confirm")
                .unwrap();
            engine.command(&json!({"cmd":"devicesConfirm","token":1,"action":confirm["action"]}));
            let verify = engine.requests.pop().unwrap()["@extra"].clone();
            let rows = match case {
                "current" => {
                    json!([{"@type":"session","id":"101","is_current":false},{"@type":"session","id":"102","is_current":true}])
                }
                "missing" => json!([{"@type":"session","id":"101","is_current":true}]),
                "no_flag" => {
                    json!([{"@type":"session","id":"101","is_current":true},{"@type":"session","id":"102"}])
                }
                "numeric_id" => {
                    json!([{"@type":"session","id":"101","is_current":true},{"@type":"session","id":102,"is_current":false}])
                }
                "duplicate" => {
                    json!([{"@type":"session","id":"101","is_current":true},{"@type":"session","id":"102","is_current":false},{"@type":"session","id":"102","is_current":false}])
                }
                _ => {
                    json!([{"@type":"session","id":"101","is_current":true},{"@type":"session","id":"102","is_current":false}])
                }
            };
            if case == "background" {
                engine.foreground = false;
                engine.clear_devices();
            }
            engine.update(&json!({"@type":"sessions","@extra":verify,"sessions":rows}));
            assert!(
                !engine.requests.iter().any(|r| ty(r) == "terminateSession"),
                "{case}"
            );
        }
    }

    #[test]
    fn current_session_identifier_is_accepted_as_an_int64() {
        let mut engine = Engine::new(&json!({}));
        engine.auth = "Ready".into();
        engine.requests.clear();
        engine.command(&json!({"cmd":"devicesOpen","token":1}));
        let extra = engine.requests.pop().unwrap()["@extra"].clone();
        engine.update(&json!({"@type":"sessions","@extra":extra,"sessions":[
            {"@type":"session","id":"0","is_current":true},
            {"@type":"session","id":"-9223372036854775808","is_current":false}
        ]}));
        assert!(engine.flush().iter().any(|e| e["phase"] == "list"));
    }
}
