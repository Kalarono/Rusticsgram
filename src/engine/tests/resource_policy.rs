use super::*;

fn configured(config: V) -> Engine {
    let mut engine = Engine::new(&config);
    state(&mut engine, "Ready");
    add(&mut engine, 77, 100);
    engine.flush();
    engine
}

fn message(id: i64) -> V {
    json!({"@type":"message","id":id,"chat_id":77,"is_outgoing":false,
        "content":{"@type":"messageText","text":{"text":format!("Synthetic message {id}")}}})
}

fn policy(engine: &mut Engine, lightweight: bool, stories_off: bool) {
    engine.command(
        &json!({"cmd":"resourcePolicy","lightweight":lightweight,"storiesOff":stories_off}),
    );
}

fn open(engine: &mut Engine) -> V {
    engine.requests.clear();
    engine.command(&json!({"cmd":"open","id":77}));
    engine
        .requests
        .iter()
        .find(|r| ty(r) == "getChatHistory")
        .unwrap()
        .clone()
}

#[test]
fn resource_policy_defaults_and_startup_requests() {
    for (config, expected_stories, expected_limit) in [
        (json!({}), 1, 40),
        (json!({"lightweight":true}), 0, 20),
        (json!({"storiesOff":true}), 0, 40),
        (json!({"lightweight":true,"storiesOff":true}), 0, 20),
    ] {
        let mut engine = configured(config);
        assert_eq!(
            engine
                .requests
                .iter()
                .filter(|r| ty(r) == "loadActiveStories")
                .count(),
            expected_stories
        );
        assert_eq!(open(&mut engine)["limit"], expected_limit);
    }
}

#[test]
fn resource_policy_changes_before_auth_and_manual_stories() {
    let mut engine = Engine::new(&json!({"background":true}));
    policy(&mut engine, true, true);
    state(&mut engine, "Ready");
    engine.requests.clear();
    engine.command(&json!({"cmd":"foreground","active":true}));
    assert!(!engine.requests.iter().any(|r| ty(r) == "loadActiveStories"));
    engine.requests.clear();
    for c in [
        json!({"cmd":"stories"}),
        json!({"cmd":"story","id":77,"story":5}),
        json!({"cmd":"shown","chat":77,"story":5}),
        json!({"cmd":"hidden","chat":77,"story":5}),
    ] {
        engine.command(&c);
    }
    assert_eq!(
        engine.requests.iter().map(ty).collect::<Vec<_>>(),
        ["closeStory"]
    );
    policy(&mut engine, true, false);
    engine.requests.clear();
    engine.command(&json!({"cmd":"stories"}));
    engine.command(&json!({"cmd":"story","id":77,"story":5}));
    engine.command(&json!({"cmd":"shown","chat":77,"story":5}));
    assert_eq!(
        engine.requests.iter().map(ty).collect::<Vec<_>>(),
        ["loadActiveStories", "getStory", "openStory"]
    );
}

#[test]
fn resource_policy_history_window_changes_on_open() {
    let mut engine = configured(json!({}));
    open(&mut engine);
    for id in 1..=96 {
        engine.put_message(&message(id), true);
    }
    policy(&mut engine, true, false);
    assert_eq!(engine.history.rows.len(), 96);
    assert!(engine.history.rows.contains_key(&1));
    open(&mut engine);
    for id in 1..=60 {
        engine.put_message(&message(id), true);
    }
    engine.history.trim(false);
    assert_eq!(engine.history.rows.len(), 48);
    policy(&mut engine, false, false);
    open(&mut engine);
    for id in 1..=80 {
        engine.put_message(&message(id), true);
    }
    engine.history.trim(false);
    assert_eq!(engine.history.rows.len(), 80);
}

#[test]
fn resource_policy_pages_and_jumps_preserve_anchors() {
    let mut engine = configured(json!({"lightweight":true}));
    let first = open(&mut engine);
    assert_eq!(first["limit"], 20);
    assert_eq!(first["offset"], 0);
    let messages: Vec<_> = (81..=100).rev().map(message).collect();
    engine.update(&json!({"@type":"messages","@extra":first["@extra"],"messages":messages}));
    engine.requests.clear();
    engine.command(&json!({"cmd":"older"}));
    let older = engine.requests.last().unwrap().clone();
    assert_eq!(older["from_message_id"], 81);
    assert_eq!(older["limit"], 20);
    let messages: Vec<_> = (62..=81).rev().map(message).collect();
    engine.update(&json!({"@type":"messages","@extra":older["@extra"],"messages":messages}));
    assert!((62..=100).all(|id| engine.history.rows.contains_key(&id)));

    engine.jump_to_message(30);
    let jump = engine.requests.last().unwrap().clone();
    assert_eq!(jump["from_message_id"], 30);
    assert_eq!(jump["offset"], -10);
    assert_eq!(jump["limit"], 20);
    let messages: Vec<_> = (21..=40).rev().map(message).collect();
    engine.update(&json!({"@type":"messages","@extra":jump["@extra"],"messages":messages}));
    assert!(engine.history.rows.contains_key(&30));
    engine.requests.clear();
    engine.newer_page();
    let newer = engine.requests.last().unwrap().clone();
    assert_eq!(newer["from_message_id"], 40);
    assert_eq!(newer["offset"], -19);
    assert_eq!(newer["limit"], 20);
    let messages: Vec<_> = (40..=59).rev().map(message).collect();
    engine.update(&json!({"@type":"messages","@extra":newer["@extra"],"messages":messages}));
    assert!((21..=59).all(|id| engine.history.rows.contains_key(&id)));
}

#[test]
fn resource_policy_unread_forward_and_backward_keep_boundary() {
    for read in [0, 100] {
        let mut engine = configured(json!({"lightweight":true}));
        let chat = engine.chats.get_mut(&77).unwrap();
        chat["readInbox"] = json!(read);
        chat["unread"] = json!(3);
        chat["last"] = json!(140);
        engine.command(&json!({"cmd":"open","id":77,"openUnread":true}));
        let request = engine.requests.last().unwrap().clone();
        assert_eq!(request["limit"], if read == 0 { 100 } else { 40 });
        if read != 0 {
            assert_eq!(request["offset"], -39);
        }
        let messages = if read == 0 {
            vec![message(140), message(130), message(120)]
        } else {
            vec![message(140), message(130), message(120), message(100)]
        };
        engine.update(&json!({"@type":"messages","@extra":request["@extra"],"messages":messages}));
        if read != 0 {
            assert_eq!(engine.history.unread_focus, 120);
        } else {
            let next = engine.requests.last().unwrap().clone();
            assert_eq!(next["from_message_id"], 120);
            assert_eq!(next["limit"], 100);
            engine.update(
                &json!({"@type":"messages","@extra":next["@extra"],"messages":[message(120)]}),
            );
            assert_eq!(engine.history.unread_focus, 120);
        }
    }
}

#[test]
fn resource_policy_synthetic_history_measurement() {
    let mut measurements = Vec::new();
    for lightweight in [false, true] {
        let mut engine = configured(json!({"lightweight":lightweight}));
        let requests = engine.requests.len();
        let page = open(&mut engine);
        let messages: Vec<_> = (1..=96).rev().map(message).collect();
        engine.update(&json!({"@type":"messages","@extra":page["@extra"],"messages":messages}));
        let event = engine
            .flush()
            .into_iter()
            .find(|e| e["event"] == "history")
            .unwrap();
        let rows = array(&event["items"]).len();
        let bytes = serde_json::to_vec(&event).unwrap().len();
        println!("lightweight={lightweight} rows={rows} history_event_bytes={bytes} startup_requests={requests}");
        measurements.push((rows, bytes, requests));
    }
    assert_eq!(measurements[0].0, 96);
    assert_eq!(measurements[1].0, 48);
    assert!(measurements[1].1 < measurements[0].1);
    assert_eq!(measurements[1].2 + 1, measurements[0].2);
}
