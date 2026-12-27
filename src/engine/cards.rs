use super::*;

pub(super) fn coordinates(v: &V) -> Option<(f64, f64)> {
    let lat = v["latitude"].as_f64()?;
    let lon = v["longitude"].as_f64()?;
    (lat.is_finite()
        && lon.is_finite()
        && (-90.0..=90.0).contains(&lat)
        && (-180.0..=180.0).contains(&lon))
    .then_some((lat, lon))
}

fn accuracy(v: &V) -> f64 {
    v.as_f64()
        .filter(|n| (0.0..=1500.0).contains(n))
        .unwrap_or_default()
}

pub(super) fn label(v: &V, limit: usize) -> String {
    s(v).trim()
        .chars()
        .filter(|c| {
            !c.is_control()
                && !matches!(*c,
        '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
        })
        .take(limit)
        .collect()
}

pub(super) fn phone(v: &V) -> Option<String> {
    let mut result = String::new();
    for ch in s(v).trim().chars() {
        match ch {
            '0'..='9' => result.push(ch),
            '+' if result.is_empty() => result.push(ch),
            ' ' | '(' | ')' | '-' | '.' => (),
            _ => return None,
        }
    }
    let digits = result.trim_start_matches('+').len();
    (3..=20).contains(&digits).then_some(result)
}

pub(crate) fn apply(row: &mut V, c: &V) {
    if let Some(obj) = row.as_object_mut() {
        obj.remove("card");
    }
    if row["ephemeral"] == true
        || row["timed"] == true
        || row["spoiler"] == true
        || c["is_secret"] == true
        || c["has_spoiler"] == true
    {
        return;
    }
    let (card, display) = match ty(c) {
        "messageContact" => {
            let contact = &c["contact"];
            let first = label(&contact["first_name"], 64);
            let last = label(&contact["last_name"], 64);
            let number = phone(&contact["phone_number"]).unwrap_or_default();
            if first.is_empty() && last.is_empty() && number.is_empty() {
                return;
            }
            let name = format!("{first} {last}").trim().to_owned();
            let mut display = String::from(tr!("Контакт", "Contact"));
            if !name.is_empty() {
                display.push_str(&format!(" · {name}"));
            }
            if !number.is_empty() {
                display.push_str(&format!("\n{number}"));
            }
            (
                json!({"kind":"contact","firstName":first,"lastName":last,"phone":number}),
                display,
            )
        }
        "messageLocation" | "messageVenue" | "messageLiveLocation" => {
            let (loc, kind, title, address, live) = match ty(c) {
                "messageVenue" => (
                    &c["venue"]["location"],
                    "venue",
                    label(&c["venue"]["title"], 128),
                    label(&c["venue"]["address"], 256),
                    false,
                ),
                "messageLiveLocation" => (
                    &c["location"]["location"],
                    "location",
                    String::new(),
                    String::new(),
                    true,
                ),
                _ => (
                    &c["location"],
                    "location",
                    String::new(),
                    String::new(),
                    false,
                ),
            };
            let Some((lat, lon)) = coordinates(loc) else {
                return;
            };
            let mut display = if live {
                tr!("Геопозиция из трансляции", "Live location from broadcast").to_owned()
            } else if kind == "venue" {
                tr!("Место", "Place").to_owned()
            } else {
                tr!("Геопозиция", "Location").to_owned()
            };
            if !title.is_empty() {
                display.push_str(&format!(" · {title}"));
            }
            if !address.is_empty() {
                display.push_str(&format!("\n{address}"));
            }
            display.push_str(&format!("\n{lat}, {lon}"));
            (
                json!({"kind":kind,"latitude":lat,"longitude":lon,"title":title,
                "address":address,"live":live,"accuracy":accuracy(&loc["horizontal_accuracy"])}),
                display,
            )
        }
        _ => return,
    };
    row["card"] = card;
    row["text"] = json!(display);
    row["textStart"] = V::Null;
}

impl Engine {
    fn card_writable(&self) -> bool {
        self.foreground
            && self.auth == "Ready"
            && self.chat != 0
            && !self.checking_forum
            && (self.forum.is_none() || self.topic_id() != 0)
            && !self
                .topic_snapshot()
                .is_some_and(|t| self.topic_read_only(t))
            && self.composer_chat().is_some_and(|chat| {
                chat["write"] == true && chat["mediaOnly"].is_null() && n(&chat["secret"]) == 0
            })
    }

    pub(super) fn card_command(&mut self, c: &V) {
        if !self.card_writable()
            || n(&c["chat"]) != self.chat
            || c["generation"] != self.generation
            || n(&c["topic"]) != self.topic_id()
        {
            return;
        }
        let input = match s(&c["kind"]) {
            "contact" => {
                let first = label(&c["firstName"], 64);
                let last = label(&c["lastName"], 64);
                let Some(number) = phone(&c["phone"]) else {
                    return;
                };
                if first.is_empty()
                    || first != s(&c["firstName"]).trim()
                    || last != s(&c["lastName"]).trim()
                {
                    return;
                }
                json!({"@type":"inputMessageContact","contact":{"@type":"contact",
                    "phone_number":number,"first_name":first,"last_name":last,"vcard":"","user_id":0}})
            }
            "location" => {
                let Some((lat, lon)) = coordinates(c) else {
                    return;
                };
                json!({"@type":"inputMessageLocation","location":{"@type":"location",
                    "latitude":lat,"longitude":lon,"horizontal_accuracy":accuracy(&c["accuracy"])}})
            }
            _ => return,
        };
        self.send_attachment(c, input);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn projects_contact_and_clears_old_card() {
        let mut row = json!({});
        apply(
            &mut row,
            &json!({"@type":"messageContact","contact":{
            "first_name":"Анна","last_name":"Ли","phone_number":"+123456"}}),
        );
        assert_eq!(row["card"]["kind"], "contact");
        assert_eq!(row["card"]["firstName"], "Анна");
        assert_eq!(row["card"]["phone"], "+123456");
        assert!(row["textStart"].is_null());
        apply(
            &mut row,
            &json!({"@type":"messageText","text":{"text":"other"}}),
        );
        assert!(row["card"].is_null());
    }

    #[test]
    fn projects_venue_and_rejects_bad_coordinates() {
        let mut row = json!({});
        apply(
            &mut row,
            &json!({"@type":"messageVenue","venue":{"title":"Парк",
            "address":"Улица","location":{"latitude":55.5,"longitude":37.5}}}),
        );
        assert_eq!(row["card"]["kind"], "venue");
        assert_eq!(row["card"]["address"], "Улица");
        assert_eq!(row["card"]["latitude"], 55.5);
        apply(
            &mut row,
            &json!({"@type":"messageLocation","location":{"latitude":91,"longitude":0}}),
        );
        assert!(row["card"].is_null());
    }

    #[test]
    fn only_a_savable_card_allows_actions_outside_the_app() {
        for allowed in [true, false] {
            let m = json!({"id":13,"can_be_saved":allowed,"content":{"@type":"messageLocation",
                "location":{"latitude":55.5,"longitude":37.5,"horizontal_accuracy":850.5}}});
            let row = message(&m, "");
            assert_eq!(row["cardExport"], allowed);
            assert_eq!(row["card"]["accuracy"], 850.5);
        }
    }

    #[test]
    fn sends_only_valid_cards_in_current_writable_context() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"write":true}));
        let cmd = json!({"cmd":"sendCard","chat":77,"generation":3,"reply":42,"token":1,
            "kind":"location","latitude":55.5,"longitude":37.5,"accuracy":1250});
        e.card_command(&cmd);
        let req = e.requests.last().unwrap();
        assert_eq!(ty(req), "sendMessage");
        assert_eq!(req["reply_to"]["message_id"], 42);
        assert_eq!(
            req["input_message_content"]["@type"],
            "inputMessageLocation"
        );
        assert_eq!(req["input_message_content"]["location"]["latitude"], 55.5);
        assert_eq!(
            req["input_message_content"]["location"]["horizontal_accuracy"],
            1250.0
        );
    }

    #[test]
    fn rejects_stale_read_only_and_duplicate_sends() {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"write":false}));
        let cmd = json!({"cmd":"sendCard","chat":77,"generation":3,"reply":42,"token":1,
            "kind":"contact","firstName":"Анна","lastName":"Ли","phone":"+1 (234) 567"});
        e.card_command(&cmd);
        assert!(e.requests.is_empty());
        e.chats.get_mut(&77).unwrap()["write"] = json!(true);
        let mut stale = cmd.clone();
        stale["generation"] = json!(2);
        e.card_command(&stale);
        stale = cmd.clone();
        stale["topic"] = json!(9);
        e.card_command(&stale);
        stale = cmd.clone();
        stale["phone"] = json!("*123#");
        e.card_command(&stale);
        assert!(e.requests.is_empty());
        e.card_command(&cmd);
        let req = e.requests.last().unwrap().clone();
        assert_eq!(
            req["input_message_content"]["contact"]["phone_number"],
            "+1234567"
        );
        assert_eq!(req["input_message_content"]["contact"]["user_id"], 0);
        e.card_command(&cmd);
        assert_eq!(e.requests.len(), 1);
        let mut wrong = req["@extra"].clone();
        wrong[1] = json!(999);
        e.update(&json!({"@type":"error","@extra":wrong}));
        e.card_command(&cmd);
        assert_eq!(e.requests.len(), 1);
        let other = json!({"cmd":"sendCard","chat":77,"generation":3,"token":2,
            "kind":"location","latitude":55.5,"longitude":37.5});
        e.command(&other);
        assert_eq!(e.requests.len(), 2, "the first card is still in flight");
        let response = json!({"@type":"error","@extra":e.requests[1]["@extra"]});
        e.update(&response);
        e.update(&response);
        assert_eq!(e.events.len(), 1);
        e.update(&json!({"@type":"error","@extra":req["@extra"]}));
        assert_eq!(e.events.len(), 2);
        e.card_command(&cmd);
        assert_eq!(e.requests.len(), 2);
    }

    #[test]
    fn sensitive_cards_are_removed_and_live_points_are_snapshots() {
        let c = json!({"@type":"messageLiveLocation","location":{"location":{
            "latitude":-90,"longitude":180},"live_period":600},"expires_in":100});
        let mut row = json!({"spoiler":true,"card":{"kind":"contact"}});
        apply(&mut row, &c);
        assert!(row.get("card").is_none());
        row["spoiler"] = json!(false);
        apply(&mut row, &c);
        assert_eq!(row["card"]["live"], true);
        assert_eq!(row["card"]["longitude"], 180.0);
        row["ephemeral"] = json!(true);
        apply(&mut row, &c);
        assert!(row.get("card").is_none());
    }
}
