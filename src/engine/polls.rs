use super::*;
use std::hash::{DefaultHasher, Hash, Hasher};

#[derive(Default)]
pub(super) struct Polls {
    serial: u64,
    votes: HashMap<(i64, i64), (u64, String)>,
}

impl Polls {
    pub(super) fn clear(&mut self) {
        self.votes.clear();
    }

    fn next(&mut self) -> u64 {
        self.serial += 1;
        self.serial
    }
}

// A formatted spoiler is never copied into the row or into its revision.
fn visible_text(text: &V) -> String {
    if has_spoiler(text) {
        tr!("Спойлер", "Spoiler").into()
    } else {
        clip(s(&text["text"]), 1024)
    }
}

pub(crate) fn apply(row: &mut V, c: &V) {
    if let Some(fields) = row.as_object_mut() {
        fields.remove("poll");
    }
    if ty(c) != "messagePoll" {
        return;
    }
    if row["ephemeral"] == true || row["timed"] == true || c["is_secret"] == true {
        row["text"] = json!(tr!(
            "Исчезающее сообщение · просмотр недоступен",
            "Disappearing message · preview unavailable"
        ));
        row["textStart"] = V::Null;
        row["entities"] = json!([]);
        return;
    }
    if c["has_spoiler"] == true {
        row["text"] = json!(tr!("Опрос · Спойлер", "Poll · Spoiler"));
        row["textStart"] = V::Null;
        row["entities"] = json!([]);
        return;
    }
    let p = &c["poll"];
    if !p.is_object() {
        return;
    }
    let question = visible_text(&p["question"]);
    let results = p["can_see_results"] == true;
    let quiz = ty(&p["type"]) == "pollTypeQuiz";
    let correct = if quiz
        && results
        && (p["is_closed"] == true || array(&p["options"]).iter().any(|o| o["is_chosen"] == true))
    {
        array(&p["type"]["correct_option_ids"])
    } else {
        &[]
    };
    let mut options = Vec::new();
    // A vote refers to a particular set of choices. Other people's votes don't
    // change that set and must not invalidate an already open ballot.
    let mut revision = DefaultHasher::new();
    (n(&p["id"]), &question, quiz).hash(&mut revision);
    for (i, o) in array(&p["options"]).iter().enumerate() {
        let mut option = json!({"text":visible_text(&o["text"]),"chosen":o["is_chosen"] == true,
            "choosing":o["is_being_chosen"] == true});
        if results {
            option["count"] = json!(n(&o["voter_count"]).max(0));
            option["percent"] = json!(n(&o["vote_percentage"]).clamp(0, 100));
            if correct.iter().any(|v| v.as_i64() == Some(i as i64)) {
                option["correct"] = json!(true);
            }
        }
        (s(&o["id"]), s(&option["text"]), o["is_chosen"] == true).hash(&mut revision);
        options.push(option);
    }
    let raw_order = array(&p["option_order"]);
    let mut order = Vec::new();
    let mut order_ok = raw_order.is_empty() || raw_order.len() == options.len();
    for v in raw_order {
        match v.as_u64().and_then(|i| usize::try_from(i).ok()) {
            Some(i) if i < options.len() && !order.contains(&i) => order.push(i),
            _ => order_ok = false,
        }
    }
    if !order_ok || order.is_empty() {
        order = (0..options.len()).collect();
    }
    let restriction = &p["vote_restriction_reason"];
    let reason = match ty(restriction) {
        "pollVoteRestrictionReasonClosed" => tr!("Опрос закрыт", "Poll closed"),
        "pollVoteRestrictionReasonYetUnsent" => {
            tr!("Опрос ещё не отправлен", "Poll hasn't been sent yet")
        }
        "pollVoteRestrictionReasonScheduled" => tr!("Запланированный опрос", "Scheduled poll"),
        "pollVoteRestrictionReasonCountryRestricted" => {
            tr!("Недоступно в вашей стране", "Unavailable in your country")
        }
        "pollVoteRestrictionReasonMembershipRequired" => tr!(
            "Нужно дольше состоять в чате",
            "You need to be a member of the chat longer"
        ),
        _ => tr!("Голосование недоступно", "Voting unavailable"),
    };
    let hidden =
        has_spoiler(&p["question"]) || array(&p["options"]).iter().any(|o| has_spoiler(&o["text"]));
    let restricted = !restriction.is_null() || !order_ok || n(&p["id"]) == 0 || hidden;
    let mut card = json!({"id":p["id"],"question":question,"options":options,"order":order,
        "closed":p["is_closed"] == true,"restricted":restricted,
        "reason":if hidden {tr!("Варианты скрыты спойлером", "Options hidden by spoiler")} else if restricted {reason} else {""},
        "multiple":p["allows_multiple_answers"] == true,"revote":p["allows_revoting"] == true,
        "quiz":quiz,"anonymous":p["is_anonymous"] == true,"results":results});
    if results {
        card["total"] = json!(n(&p["total_voter_count"]).max(0));
    }
    if !correct.is_empty() && p["type"]["explanation"].is_object() {
        card["explanation"] = json!(visible_text(&p["type"]["explanation"]));
    }
    (
        &order,
        restricted,
        card["closed"] == true,
        card["multiple"] == true,
        card["revote"] == true,
        card["anonymous"] == true,
    )
        .hash(&mut revision);
    card["key"] = json!(revision.finish().to_string());
    let kind = match (quiz, card["anonymous"] == true) {
        (true, true) => tr!("Анонимная викторина", "Anonymous quiz"),
        (true, false) => tr!("Публичная викторина", "Public quiz"),
        (false, true) => tr!("Анонимный опрос", "Anonymous poll"),
        (false, false) => tr!("Публичный опрос", "Public poll"),
    };
    let mut label = format!("{kind} · {question}");
    for &i in &order {
        let o = &card["options"][i];
        label.push_str(if o["chosen"] == true {
            "\n✓ "
        } else {
            "\n• "
        });
        label.push_str(s(&o["text"]));
        if results {
            label.push_str(&format!(" · {}%", n(&o["percent"])));
        }
    }
    if card["closed"] == true {
        label.push_str(tr!("\nОпрос закрыт", "\nPoll closed"));
    } else if results {
        label.push_str(&tr_format!(
            "\nГолосов: {}",
            "\nVotes: {}",
            n(&card["total"])
        ));
    }
    row["poll"] = card;
    row["text"] = json!(label);
    row["textStart"] = V::Null;
    row["entities"] = json!([]);
}

fn selection(p: &V, value: &V) -> Option<Vec<i32>> {
    if p["closed"] == true || p["restricted"] == true || !value.is_array() {
        return None;
    }
    let options = array(&p["options"]);
    if options.is_empty() || options.iter().any(|o| o["choosing"] == true) {
        return None;
    }
    let mut chosen = Vec::new();
    for v in array(value) {
        let i = v.as_i64().and_then(|i| usize::try_from(i).ok())?;
        if i >= options.len() || chosen.contains(&(i as i32)) {
            return None;
        }
        chosen.push(i as i32);
    }
    chosen.sort_unstable();
    if p["multiple"] != true && chosen.len() > 1 {
        return None;
    }
    let mut old: Vec<i32> = options
        .iter()
        .enumerate()
        .filter_map(|(i, o)| (o["chosen"] == true).then_some(i as i32))
        .collect();
    old.sort_unstable();
    if old == chosen || (p["revote"] != true && (!old.is_empty() || chosen.is_empty())) {
        return None;
    }
    Some(chosen)
}

fn draft_options(c: &V) -> Option<V> {
    let question = s(&c["question"]).trim();
    let options = c["options"].as_array()?;
    if question.is_empty() || question.chars().count() > 255 || !(2..=12).contains(&options.len()) {
        return None;
    }
    let mut input = Vec::new();
    for o in options {
        let text = o.as_str()?.trim();
        if text.is_empty() || text.chars().count() > 100 {
            return None;
        }
        input.push(json!({"@type":"inputPollOption","text":{"@type":"formattedText","text":text,"entities":[]}}));
    }
    Some(json!(input))
}

impl Engine {
    fn poll_context(&self, c: &V) -> bool {
        self.auth == "Ready"
            && self.foreground
            && self.chat != 0
            && n(&c["chat"]) == self.chat
            && c["generation"].as_u64() == Some(self.generation)
            && n(&c["topic"]) == self.topic_id()
            && !self.checking_forum
            && (self.forum.is_none() || self.topic_id() != 0)
    }

    fn can_send_poll(&self) -> bool {
        if self
            .topic_snapshot()
            .is_some_and(|t| self.topic_read_only(t))
        {
            return false;
        }
        let Some(chat) = self.chats.get(&self.chat) else {
            return false;
        };
        if n(&chat["secret"]) != 0 || chat["channel"] == true || chat["direct"] == true {
            return false;
        }
        let user = n(&chat["user"]);
        if user != 0
            && user != self.me
            && self.bots.get(&user) != Some(&true)
            && chat["bot"] != true
        {
            return false;
        }
        if chat["write"] != true {
            return chat["mediaOnly"]["poll"] == true;
        }
        !array(&chat["deniedMedia"])
            .iter()
            .any(|v| s(v) == "can_send_polls")
    }

    pub(super) fn poll_command(&mut self, c: &V) {
        if !self.poll_context(c) {
            return;
        }
        match s(&c["cmd"]) {
            "votePoll" => {
                let id = n(&c["id"]);
                let Some(row) = self.history.rows.get(&id) else {
                    return;
                };
                let p = &row["poll"];
                if row["pending"] == true
                    || row["ephemeral"] == true
                    || row["timed"] == true
                    || row["ad"] == true
                    || s(&p["key"]).is_empty()
                    || c["key"] != p["key"]
                    || self.polls.votes.contains_key(&(self.chat, id))
                {
                    return;
                }
                let Some(options) = selection(p, &c["options"]) else {
                    return;
                };
                let key = s(&p["key"]).to_owned();
                let serial = self.polls.next();
                self.polls.votes.insert((self.chat, id), (serial, key));
                self.send(json!({"@type":"setPollAnswer","chat_id":self.chat,"message_id":id,"option_ids":options,
                    "@extra":["poll","vote",serial,self.generation,self.chat,self.topic_id(),id]}));
            }
            "sendPoll" => {
                if !self.can_send_poll() {
                    return;
                }
                let Some(options) = draft_options(c) else {
                    return;
                };
                let correct = c["correct"].as_array().cloned().unwrap_or_default();
                if correct.len() > 1
                    || correct
                        .iter()
                        .any(|v| v.as_u64().is_none_or(|i| i >= array(&options).len() as u64))
                {
                    return;
                }
                let reply = n(&c["reply"]);
                if reply != 0
                    && !self.history.rows.get(&reply).is_some_and(|r| {
                        r["pending"] != true && r["ephemeral"] != true && r["ad"] != true
                    })
                {
                    return;
                }
                let quiz = !correct.is_empty();
                if quiz && c["multiple"] == true {
                    return;
                }
                let kind = if quiz {
                    json!({"@type":"inputPollTypeQuiz","correct_option_ids":correct,
                        "explanation":null,"explanation_media":null})
                } else {
                    json!({"@type":"inputPollTypeRegular","allow_adding_options":false})
                };
                let content = json!({"@type":"inputMessagePoll",
                    "question":{"@type":"formattedText","text":s(&c["question"]).trim(),"entities":[]},
                    "options":options,"description":null,"media":null,
                    "is_anonymous":c["anonymous"] != false,"allows_multiple_answers":c["multiple"] == true,
                    "allows_revoting":!quiz,"members_only":false,"country_codes":[],"shuffle_options":false,
                    "hide_results_until_closes":false,"type":kind,"open_period":0,"close_date":0,"is_closed":false});
                self.send_attachment(c, content);
            }
            _ => {}
        }
    }

    pub(super) fn poll_response(&mut self, u: &V) {
        let extra = &u["@extra"];
        let serial = extra[2].as_u64().unwrap_or_default();
        let generation = extra[3].as_u64();
        let chat = n(&extra[4]);
        let topic = n(&extra[5]);
        let active = self.auth == "Ready"
            && self.foreground
            && self.chat == chat
            && generation == Some(self.generation)
            && self.topic_id() == topic;
        if extra[1] == "vote" {
            let id = n(&extra[6]);
            let Some((pending, key)) = self.polls.votes.get(&(chat, id)) else {
                return;
            };
            if *pending != serial {
                return;
            }
            let same = self
                .history
                .rows
                .get(&id)
                .is_some_and(|r| s(&r["poll"]["key"]) == key);
            self.polls.votes.remove(&(chat, id));
            if active && same && ty(u) == "error" {
                self.error(tr!("Не удалось проголосовать", "Couldn't vote"));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn poll() -> V {
        json!({"@type":"messagePoll","poll":{
            "id":"1234","question":{"text":"Выбор?","entities":[]},
            "options":[
                {"id":"a","text":{"text":"Первый","entities":[]},"voter_count":3,"vote_percentage":75,"is_chosen":true},
                {"id":"b","text":{"text":"Второй","entities":[]},"voter_count":1,"vote_percentage":25,"is_chosen":false}
            ],"option_order":[1,0],"total_voter_count":4,"can_see_results":true,
            "is_anonymous":true,"allows_multiple_answers":false,"allows_revoting":true,
            "type":{"@type":"pollTypeRegular"},"is_closed":false
        }})
    }

    #[test]
    fn projects_poll_and_clears_old_card_on_edit() {
        let mut row = json!({"text":"старое"});
        apply(&mut row, &poll());
        assert_eq!(row["poll"]["question"], "Выбор?");
        assert_eq!(row["poll"]["order"], json!([1, 0]));
        assert_eq!(row["poll"]["options"][0]["percent"], 75);
        assert_eq!(row["textStart"], V::Null);
        apply(
            &mut row,
            &json!({"@type":"messageText","text":{"text":"новое"}}),
        );
        assert!(row.get("poll").is_none());
    }

    #[test]
    fn does_not_expose_hidden_results_or_ephemeral_polls() {
        let mut content = poll();
        content["poll"]["can_see_results"] = json!(false);
        content["poll"]["type"] = json!({"@type":"pollTypeQuiz","correct_option_ids":[1],
            "explanation":{"text":"секрет"}});
        let mut row = json!({});
        apply(&mut row, &content);
        assert!(row["poll"]["options"][0].get("percent").is_none());
        assert!(!row["poll"].to_string().contains("секрет"));
        assert!(!row["poll"].to_string().contains("correct_option_ids"));
        row["ephemeral"] = json!(true);
        apply(&mut row, &content);
        assert!(row.get("poll").is_none());
    }

    #[test]
    fn masks_spoilers_in_questions_and_options() {
        let mut content = poll();
        let spoiler = json!([{"offset":0,"length":6,"type":{"@type":"textEntityTypeSpoiler"}}]);
        content["poll"]["question"] = json!({"text":"секрет","entities":spoiler});
        content["poll"]["options"][0]["text"] = json!({"text":"секрет","entities":spoiler});
        let mut row = json!({});
        apply(&mut row, &content);
        assert!(!row.to_string().contains("секрет"));
        assert_eq!(row["poll"]["restricted"], true);
    }

    fn engine() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"write":true}));
        let mut row = json!({"id":10});
        apply(&mut row, &poll());
        e.history.rows.insert(10, row);
        e
    }

    fn vote(e: &Engine) -> V {
        json!({"cmd":"votePoll","chat":77,"generation":3,"id":10,
            "key":e.history.rows[&10]["poll"]["key"],"options":[1]})
    }

    #[test]
    fn voting_survives_new_counts_but_not_substituted_options_or_changed_privacy() {
        let mut e = engine();
        let c = vote(&e);
        let mut content = poll();
        content["poll"]["total_voter_count"] = json!(5);
        content["poll"]["options"][1]["voter_count"] = json!(2);
        content["poll"]["options"][1]["vote_percentage"] = json!(40);
        let row = e.history.rows.get_mut(&10).unwrap();
        apply(row, &content);
        assert_eq!(row["poll"]["key"], c["key"]);
        assert!(s(&c["key"]).len() <= 20);
        content["poll"]["options"][1]["id"] = json!("c");
        apply(row, &content);
        assert_ne!(row["poll"]["key"], c["key"]);
        content["poll"]["options"][1]["id"] = json!("b");
        content["poll"]["is_anonymous"] = json!(false);
        apply(row, &content);
        assert_ne!(row["poll"]["key"], c["key"]);
        assert!(s(&row["text"]).contains("Публичный"));
        content["poll"]["is_anonymous"] = json!(true);
        apply(row, &content);
        e.command(&c);
        assert_eq!(e.requests[0]["option_ids"], json!([1]));
    }

    #[test]
    fn quiz_explanation_is_shown_only_after_answering_and_is_spoiler_safe() {
        let mut content = poll();
        content["poll"]["type"] = json!({"@type":"pollTypeQuiz","correct_option_ids":[1],
            "explanation":{"text":"Почему так"}});
        content["poll"]["options"][0]["is_chosen"] = json!(false);
        let mut row = json!({});
        apply(&mut row, &content);
        assert!(!row.to_string().contains("Почему так"));
        content["poll"]["options"][1]["is_chosen"] = json!(true);
        apply(&mut row, &content);
        assert_eq!(row["poll"]["explanation"], "Почему так");
        assert_eq!(row["poll"]["options"][1]["correct"], true);
        content["poll"]["type"]["explanation"]["entities"] =
            json!([{"offset":0,"length":6,"type":{"@type":"textEntityTypeSpoiler"}}]);
        apply(&mut row, &content);
        assert!(!row.to_string().contains("Почему так"));
    }

    #[test]
    fn voting_validates_revision_context_and_original_indices() {
        let mut e = engine();
        let command = vote(&e);
        let mut invalid = command.clone();
        invalid["generation"] = json!(2);
        e.command(&invalid);
        invalid = command.clone();
        invalid["key"] = json!("stale");
        e.command(&invalid);
        invalid = command.clone();
        invalid["options"] = json!([0, 1]);
        e.command(&invalid);
        invalid["options"] = json!([1, 1]);
        e.command(&invalid);
        assert!(e.requests.is_empty());
        e.command(&command);
        assert_eq!(e.requests[0]["@type"], "setPollAnswer");
        assert_eq!(e.requests[0]["option_ids"], json!([1]));
        e.command(&command);
        assert_eq!(e.requests.len(), 1);
        let extra = e.requests[0]["@extra"].clone();
        e.history.rows.get_mut(&10).unwrap()["poll"]["key"] = json!("new");
        e.poll_response(&json!({"@type":"error","@extra":extra}));
        assert!(e.events.is_empty());
        assert!(e.polls.votes.is_empty());
    }

    #[test]
    fn multiple_answers_are_sorted_and_a_vote_can_be_withdrawn_only_when_allowed() {
        let mut e = engine();
        let row = e.history.rows.get_mut(&10).unwrap();
        row["poll"]["multiple"] = json!(true);
        let mut cmd = vote(&e);
        cmd["options"] = json!([1, 0]);
        e.command(&cmd);
        assert_eq!(e.requests[0]["option_ids"], json!([0, 1]));
        let extra = e.requests[0]["@extra"].clone();
        e.update(&json!({"@type":"ok","@extra":extra}));
        cmd["options"] = json!([]);
        e.command(&cmd);
        assert_eq!(e.requests[1]["option_ids"], json!([]));
        let extra = e.requests[1]["@extra"].clone();
        e.update(&json!({"@type":"error","@extra":extra}));
        e.update(&json!({"@type":"error","@extra":extra}));
        assert_eq!(e.events.len(), 1);
        e.history.rows.get_mut(&10).unwrap()["poll"]["revote"] = json!(false);
        e.command(&cmd);
        assert_eq!(e.requests.len(), 2);
    }

    #[test]
    fn restrictions_revoting_and_hidden_results_are_respected() {
        let mut e = engine();
        let command = vote(&e);
        e.history.rows.get_mut(&10).unwrap()["poll"]["revote"] = json!(false);
        e.command(&command);
        assert!(e.requests.is_empty());
        e.history.rows.get_mut(&10).unwrap()["poll"]["revote"] = json!(true);
        e.history.rows.get_mut(&10).unwrap()["poll"]["restricted"] = json!(true);
        e.command(&command);
        assert!(e.requests.is_empty());
        let mut content = poll();
        content["poll"]["can_see_results"] = json!(false);
        let mut row = json!({});
        apply(&mut row, &content);
        assert!(row["poll"].get("total").is_none());
        assert!(row["poll"]["options"][0].get("count").is_none());
        assert!(row["poll"]["options"][0].get("percent").is_none());
    }

    fn send() -> V {
        json!({"cmd":"sendPoll","chat":77,"generation":3,"reply":10,"token":1,"question":"Вопрос?",
            "options":["Первый","Второй"],"anonymous":true,"multiple":false,"correct":[1]})
    }

    #[test]
    fn sending_checks_rights_and_builds_exact_tdlib_content() {
        let mut e = engine();
        for chat in [
            json!({"write":true,"secret":1}),
            json!({"write":true,"channel":true}),
            json!({"write":true,"direct":true}),
            json!({"write":true,"user":5}),
            json!({"write":true,"deniedMedia":["can_send_polls"]}),
            json!({"write":false,"mediaOnly":{"poll":false}}),
        ] {
            e.chats.insert(77, chat);
            e.command(&send());
        }
        assert!(e.requests.is_empty());
        e.chats
            .insert(77, json!({"write":false,"mediaOnly":{"poll":true}}));
        e.command(&send());
        assert_eq!(e.requests.len(), 1);
        let request = &e.requests[0];
        assert_eq!(request["@type"], "sendMessage");
        assert_eq!(request["reply_to"]["message_id"], 10);
        let p = &request["input_message_content"];
        assert_eq!(p["@type"], "inputMessagePoll");
        assert_eq!(p["type"]["@type"], "inputPollTypeQuiz");
        assert_eq!(p["type"]["correct_option_ids"], json!([1]));
        assert_eq!(p["options"][1]["text"]["text"], "Второй");
        let extra = request["@extra"].clone();
        e.command(&send());
        assert_eq!(e.requests.len(), 1);
        let mut other = send();
        other["token"] = json!(2);
        other["question"] = json!("Другой вопрос?");
        e.command(&other);
        assert_eq!(e.requests.len(), 2);
        e.clear_message_actions();
        e.generation += 1;
        e.update(&json!({"@type":"error","@extra":extra}));
        assert!(e.events.is_empty());
    }

    #[test]
    fn sends_only_to_known_private_destinations_and_rejects_bad_drafts() {
        let mut e = engine();
        e.chats.insert(77, json!({"write":true,"user":5}));
        e.bots.insert(5, true);
        let mut cmd = send();
        cmd["correct"] = json!([2]);
        e.command(&cmd);
        cmd["correct"] = json!([]);
        cmd["options"] = json!(["А", " "]);
        e.command(&cmd);
        assert!(e.requests.is_empty());
        cmd["options"] = json!(["А", "Б"]);
        e.command(&cmd);
        assert_eq!(
            e.requests[0]["input_message_content"]["type"]["@type"],
            "inputPollTypeRegular"
        );
        e.clear_message_actions();
        e.requests.clear();
        e.bots.clear();
        e.me = 5;
        cmd["token"] = json!(2);
        e.command(&cmd);
        assert_eq!(e.requests.len(), 1);
    }
}
