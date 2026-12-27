use super::*;

#[derive(Default)]
pub(super) struct OwnProfile {
    owner: i64,
    session: i64,
    generation: u64,
    sequence: i64,
    pending: Option<(i64, String)>,
    photo_path: Option<String>,
}

impl Engine {
    pub(super) fn own_profile_command(&mut self, c: &V) {
        let owner = n(&c["owner"]);
        let session = n(&c["session"]);
        let action = s(&c["action"]);
        let path = if action == "photo" { s(&c["file"]) } else { "" };
        let discard = |engine: &mut Self| {
            if !path.is_empty() && engine.own_profile.photo_path.as_deref() != Some(path) {
                engine.events.push(json!({"event":"cleanup","path":path}));
            }
        };
        if s(&c["action"]) == "open"
            && self.foreground
            && self.auth == "Ready"
            && owner > 0
            && owner == self.me
            && session > 0
        {
            if self.own_profile_active() && self.own_profile.session == session {
                return;
            }
            self.own_profile = OwnProfile {
                owner,
                session,
                generation: self.generation,
                ..Default::default()
            };
            self.send(json!({"@type":"getMe","@extra":["ownProfile",self.generation,owner,session,"base"]}));
            return;
        }
        if !self.own_profile_active() || owner != self.me || session != self.own_profile.session {
            discard(self);
            return;
        }
        if action == "close" {
            self.clear_own_profile();
            return;
        }
        if self.own_profile.pending.is_some() {
            discard(self);
            return;
        }
        let request = if action == "name" {
            let first = s(&c["first"]);
            let last = s(&c["last"]);
            if first.trim().is_empty()
                || first.chars().count() > 64
                || last.chars().count() > 64
                || first.contains(['\n', '\r'])
                || last.contains(['\n', '\r'])
            {
                self.own_profile_emit(json!({"kind":"error","field":action}));
                return;
            }
            json!({"@type":"setName","first_name":first,"last_name":last})
        } else if action == "bio" {
            let bio = s(&c["bio"]);
            if bio.contains(['\n', '\r']) || bio.chars().count() > 4096 {
                self.own_profile_emit(json!({"kind":"error","field":action}));
                return;
            }
            json!({"@type":"setBio","bio":bio})
        } else if action == "username" {
            let username = s(&c["username"]);
            if username.len() > 32
                || !username
                    .chars()
                    .all(|ch| ch.is_ascii_alphanumeric() || ch == '_')
            {
                self.own_profile_emit(json!({"kind":"error","field":action}));
                return;
            }
            json!({"@type":"setUsername","username":username})
        } else if action == "photo" && !path.is_empty() {
            self.own_profile.photo_path = Some(path.to_owned());
            json!({"@type":"setProfilePhoto","is_public":false,
                "photo":{"@type":"inputChatPhotoStatic","photo":{"@type":"inputFileLocal","path":path}}})
        } else {
            return;
        };
        let mut request = request;
        self.own_profile.sequence += 1;
        let seq = self.own_profile.sequence;
        self.own_profile.pending = Some((seq, action.to_owned()));
        request["@extra"] = json!([
            "ownProfile",
            self.generation,
            owner,
            session,
            "save",
            action,
            seq,
            path
        ]);
        self.send(request);
    }
    fn own_profile_active(&self) -> bool {
        self.foreground
            && self.auth == "Ready"
            && self.me > 0
            && self.own_profile.owner == self.me
            && self.own_profile.session > 0
            && self.own_profile.generation == self.generation
    }

    fn own_profile_emit(&mut self, mut event: V) {
        if !self.own_profile_active() {
            return;
        }
        event["event"] = json!("ownProfile");
        event["owner"] = json!(self.me);
        event["session"] = json!(self.own_profile.session);
        self.events.push(event);
    }

    fn own_profile_base(&mut self, user: &V) {
        if ty(user) != "user" || n(&user["id"]) != self.me {
            return;
        }
        self.own_profile_emit(json!({"kind":"base","first":user["first_name"],
            "last":user["last_name"],"username":s(&user["usernames"]["editable_username"]),
            "avatar":s(&user["profile_photo"]["minithumbnail"]["data"])}));
    }

    fn own_profile_bio(&mut self, info: &V) {
        if ty(info) == "userFullInfo" {
            self.own_profile_emit(json!({"kind":"bio","bio":s(&info["bio"]["text"])}));
        }
    }

    pub(super) fn own_profile_update(&mut self, u: &V) {
        if !self.own_profile_active() {
            return;
        }
        match ty(u) {
            "updateUser" => self.own_profile_base(&u["user"]),
            "updateUserFullInfo" if n(&u["user_id"]) == self.me => {
                self.own_profile_bio(&u["user_full_info"])
            }
            _ => {}
        }
    }

    pub(super) fn own_profile_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        if s(&extra[0]) != "ownProfile" {
            return false;
        }
        if s(&extra[4]) == "save" && s(&extra[5]) == "photo" && !s(&extra[7]).is_empty() {
            self.events.push(json!({"event":"cleanup","path":extra[7]}));
        }
        if !self.own_profile_active()
            || n(&extra[1]) != self.generation as i64
            || n(&extra[2]) != self.me
            || n(&extra[3]) != self.own_profile.session
        {
            return true;
        }
        match s(&extra[4]) {
            "base" if ty(u) == "user" && n(&u["id"]) == self.me => {
                self.own_profile_base(u);
                self.send(json!({"@type":"getUserFullInfo","user_id":self.me,
                    "@extra":["ownProfile",self.generation,self.me,self.own_profile.session,"bio"]}));
            }
            "bio" if ty(u) == "userFullInfo" => self.own_profile_bio(u),
            "base" | "bio" => self.own_profile_emit(json!({"kind":"loadError"})),
            "save" => {
                let action = s(&extra[5]);
                let seq = n(&extra[6]);
                if !self
                    .own_profile
                    .pending
                    .as_ref()
                    .is_some_and(|(id, op)| *id == seq && op == action)
                {
                    return true;
                }
                self.own_profile.pending = None;
                self.own_profile.photo_path = None;
                if ty(u) == "ok" {
                    self.own_profile_emit(json!({"kind":"saved","field":action}));
                    self.send(json!({"@type":"getMe","@extra":["ownProfile",self.generation,self.me,self.own_profile.session,"base"]}));
                } else {
                    self.own_profile_emit(
                        json!({"kind":"error","field":action,"message":s(&u["message"])}),
                    );
                }
            }
            _ => {}
        }
        true
    }
    pub(super) fn clear_own_profile(&mut self) {
        self.own_profile = Default::default();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn own_profile_open_reads_only_the_current_account() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        engine.command(&json!({"cmd":"ownProfile","action":"open","owner":8,"session":10}));
        assert_eq!(
            ty(engine.requests.last().expect("get current user")),
            "getMe"
        );
    }

    #[test]
    fn own_profile_loads_names_and_bio_from_server() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        engine.command(&json!({"cmd":"ownProfile","action":"open","owner":8,"session":10}));
        let extra = engine.requests.pop().unwrap()["@extra"].clone();
        engine.update(
            &json!({"@type":"user","id":8,"first_name":"Ada","last_name":"L",
            "usernames":{"editable_username":"ada"},"@extra":extra}),
        );
        assert_eq!(
            ty(engine.requests.last().expect("full info")),
            "getUserFullInfo"
        );
        assert_eq!(engine.events.last().unwrap()["first"], "Ada");
        let extra = engine.requests.pop().unwrap()["@extra"].clone();
        engine.update(&json!({"@type":"userFullInfo","bio":{"text":"Hello"},"@extra":extra}));
        assert_eq!(engine.events.last().unwrap()["bio"], "Hello");
    }

    #[test]
    fn own_profile_name_is_confirmed_by_tdlib_before_reporting_saved() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        engine.command(&json!({"cmd":"ownProfile","action":"open","owner":8,"session":10}));
        engine.requests.clear();
        engine.command(
            &json!({"cmd":"ownProfile","action":"name","owner":8,"session":10,
            "first":"Ada","last":"L"}),
        );
        let req = engine.requests.pop().expect("set name");
        assert_eq!(ty(&req), "setName");
        assert_eq!(req["first_name"], "Ada");
        assert!(engine.events.is_empty());
        engine.update(&json!({"@type":"ok","@extra":req["@extra"]}));
        assert_eq!(engine.events.last().unwrap()["kind"], "saved");
        assert_eq!(ty(engine.requests.last().unwrap()), "getMe");
    }

    #[test]
    fn own_profile_bio_failure_preserves_the_server_value() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        engine.command(&json!({"cmd":"ownProfile","action":"open","owner":8,"session":10}));
        engine.requests.clear();
        engine.command(
            &json!({"cmd":"ownProfile","action":"bio","owner":8,"session":10,"bio":"New"}),
        );
        let req = engine.requests.pop().expect("set bio");
        assert_eq!(ty(&req), "setBio");
        assert_eq!(req["bio"], "New");
        engine.update(
            &json!({"@type":"error","code":400,"message":"BIO_TOO_LONG","@extra":req["@extra"]}),
        );
        assert_eq!(engine.events.last().unwrap()["kind"], "error");
        assert!(engine.requests.is_empty());
    }

    #[test]
    fn own_profile_username_can_be_cleared() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        engine.command(&json!({"cmd":"ownProfile","action":"open","owner":8,"session":10}));
        engine.requests.clear();
        engine.command(
            &json!({"cmd":"ownProfile","action":"username","owner":8,"session":10,"username":""}),
        );
        let req = engine.requests.pop().expect("set username");
        assert_eq!(ty(&req), "setUsername");
        assert_eq!(req["username"], "");
    }

    #[test]
    fn own_profile_photo_is_released_after_the_server_answers_even_if_account_changed() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        engine.command(&json!({"cmd":"ownProfile","action":"open","owner":8,"session":10}));
        engine.requests.clear();
        engine.command(
            &json!({"cmd":"ownProfile","action":"photo","owner":8,"session":10,"file":"owned.jpg"}),
        );
        let req = engine.requests.pop().expect("set profile photo");
        assert_eq!(ty(&req), "setProfilePhoto");
        assert_eq!(ty(&req["photo"]), "inputChatPhotoStatic");
        assert_eq!(req["photo"]["photo"]["path"], "owned.jpg");
        engine.clear_own_profile();
        engine.me = 9;
        engine.update(&json!({"@type":"ok","@extra":req["@extra"]}));
        assert_eq!(
            engine.events,
            vec![json!({"event":"cleanup","path":"owned.jpg"})]
        );
        assert!(engine.requests.is_empty());
    }

    #[test]
    fn own_profile_reports_load_failure_without_exposing_another_user() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        engine.command(&json!({"cmd":"ownProfile","action":"open","owner":8,"session":10}));
        let req = engine.requests.pop().unwrap();
        engine.update(
            &json!({"@type":"error","code":500,"message":"offline","@extra":req["@extra"]}),
        );
        assert_eq!(engine.events.last().unwrap()["kind"], "loadError");
        engine.own_profile_update(
            &json!({"@type":"updateUser","user":{"@type":"user","id":9,"first_name":"Other"}}),
        );
        assert_eq!(engine.events.len(), 1);
    }

    #[test]
    fn own_profile_repeated_open_cannot_duplicate_an_inflight_change() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        let open = json!({"cmd":"ownProfile","action":"open","owner":8,"session":10});
        let name = json!({"cmd":"ownProfile","action":"name","owner":8,"session":10,
            "first":"Ada","last":"L"});
        engine.command(&open);
        engine.command(&name);
        engine.requests.clear();
        engine.command(&open);
        engine.command(&name);
        assert!(engine.requests.is_empty());
    }

    #[test]
    fn own_profile_rejects_invalid_bio_with_a_terminal_event() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            me: 8,
            generation: 3,
            ..Default::default()
        };
        engine.command(&json!({"cmd":"ownProfile","action":"open","owner":8,"session":10}));
        engine.requests.clear();
        engine.command(
            &json!({"cmd":"ownProfile","action":"bio","owner":8,"session":10,"bio":"A\nB"}),
        );
        assert!(engine.requests.is_empty());
        assert_eq!(engine.events.last().unwrap()["kind"], "error");
        assert_eq!(engine.events.last().unwrap()["field"], "bio");
    }
}
