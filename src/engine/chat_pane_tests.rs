use super::*;

fn pane_engine() -> Engine {
    let mut e = Engine {
        auth: "Ready".into(),
        foreground: true,
        chat: 1,
        generation: 7,
        ..Engine::default()
    };
    for (id, order) in [(1, 50), (2, 40), (3, 30), (4, 20)] {
        e.chats.insert(
            id,
            json!({
                "id":id,"title":format!("Chat {id}"),"unread":id,"secret":0,
                "text":"private preview","avatar":"private image",
                "positions":[{"list":{"@type":"chatListMain"},"order":order}]
            }),
        );
    }
    e
}

fn pane_command(e: &mut Engine, enabled: bool, token: i64) {
    e.command(&json!({"cmd":"chatPane","enabled":enabled,"chat":1,"generation":7,"token":token}));
}

fn pane_events(e: &mut Engine) -> Vec<V> {
    e.flush()
        .into_iter()
        .filter(|v| v["event"] == "chatPane")
        .collect()
}

#[test]
fn chat_pane_protocol_and_private_rows() {
    let mut e = pane_engine();
    assert!(pane_events(&mut e).is_empty());
    pane_command(&mut e, true, 11);
    let events = pane_events(&mut e);
    assert_eq!(
        events,
        vec![
            json!({"event":"chatPane","chat":1,"generation":7,"token":11,
        "items":[{"id":1,"title":"Chat 1","unread":1},{"id":2,"title":"Chat 2","unread":2},
                 {"id":3,"title":"Chat 3","unread":3},{"id":4,"title":"Chat 4","unread":4}]})
        ]
    );
    assert!(pane_events(&mut e).is_empty());
    pane_command(&mut e, false, 10);
    e.dirty_list = true;
    assert_eq!(pane_events(&mut e).len(), 1);
    pane_command(&mut e, false, 11);
    e.dirty_list = true;
    assert!(pane_events(&mut e).is_empty());
    assert!(pane_events(&mut e).is_empty());
    assert!(e.requests.is_empty());
}

#[test]
fn chat_pane_rejects_invalid_scopes_and_resets() {
    for case in 0..6 {
        let mut e = pane_engine();
        match case {
            0 => e.foreground = false,
            1 => e.auth = "WaitPhoneNumber".into(),
            2 => e.lightweight = true,
            3 => e.chats.get_mut(&1).unwrap()["secret"] = json!(42),
            4 => e.checking_forum = true,
            5 => e.forum = Some(forum::Forum::default()),
            _ => unreachable!(),
        }
        pane_command(&mut e, true, 11);
        assert!(pane_events(&mut e).is_empty(), "case {case}");
    }
    let mut e = pane_engine();
    for c in [
        json!({"cmd":"chatPane","enabled":true,"chat":2,"generation":7,"token":11}),
        json!({"cmd":"chatPane","enabled":true,"chat":1,"generation":6,"token":11}),
        json!({"cmd":"chatPane","enabled":true,"chat":1,"generation":7,"token":0}),
    ] {
        e.command(&c);
        assert!(pane_events(&mut e).is_empty());
    }
    for reset in [
        json!({"cmd":"foreground","active":false}),
        json!({"cmd":"resourcePolicy","lightweight":true}),
        json!({"cmd":"back"}),
    ] {
        let mut e = pane_engine();
        pane_command(&mut e, true, 11);
        assert_eq!(pane_events(&mut e).len(), 1);
        e.command(&reset);
        e.foreground = true;
        e.lightweight = false;
        e.chat = 1;
        e.generation = 7;
        e.dirty_list = true;
        assert!(pane_events(&mut e).is_empty());
        e.command(&json!({"cmd":"chatPaneOpen","chat":1,"generation":7,"token":11,"id":2,"openUnread":false}));
        assert_eq!(e.chat, 1);
    }
}

#[test]
fn chat_pane_folder_order_limit_search_and_return() {
    let mut e = pane_engine();
    for id in 5..=60 {
        e.chats.insert(
            id,
            json!({"id":id,"title":"Extra","unread":0,"secret":0,
            "positions":[{"list":{"@type":"chatListMain"},"order":100+id}]}),
        );
    }
    e.chats.get_mut(&3).unwrap()["secret"] = json!(33);
    e.chats.get_mut(&2).unwrap()["positions"] = json!([
        {"list":{"@type":"chatListMain"},"order":40},
        {"list":{"@type":"chatListFolder","chat_folder_id":9},"order":100}
    ]);
    e.chats.get_mut(&4).unwrap()["positions"] = json!([
        {"list":{"@type":"chatListFolder","chat_folder_id":9},"order":200}
    ]);
    e.folder_id = 9;
    e.query = "search".into();
    e.results = vec![1];
    pane_command(&mut e, true, 11);
    let events = pane_events(&mut e);
    assert_eq!(
        events[0]["items"],
        json!([{"id":4,"title":"Chat 4","unread":4},{"id":2,"title":"Chat 2","unread":2}])
    );
    e.folder_id = 0;
    e.dirty_list = true;
    let events = pane_events(&mut e);
    assert_eq!(array(&events[0]["items"]).len(), 48);
    assert_eq!(events[0]["items"][0]["id"], 60);
    assert!(!array(&events[0]["items"]).iter().any(|v| v["id"] == 3));
    e.command(&json!({"cmd":"back"}));
    let events = e.flush();
    let chats = events.iter().find(|v| v["event"] == "chats").unwrap();
    assert_eq!(chats["query"], "search");
    assert_eq!(chats["items"][0]["id"], 1);
}

#[test]
fn chat_pane_open_rejects_stale_or_ineligible_targets() {
    let mut e = pane_engine();
    e.chats.get_mut(&3).unwrap()["secret"] = json!(33);
    e.chats.get_mut(&4).unwrap()["positions"] = json!([]);
    pane_command(&mut e, true, 11);
    pane_events(&mut e);
    for (chat, generation, token, id) in [
        (2, 7, 11, 2),
        (1, 6, 11, 2),
        (1, 7, 10, 2),
        (1, 7, 11, 1),
        (1, 7, 11, 3),
        (1, 7, 11, 4),
    ] {
        e.command(&json!({"cmd":"chatPaneOpen","chat":chat,"generation":generation,"token":token,"id":id,"openUnread":true}));
        assert_eq!(e.chat, 1);
        assert!(e.requests.is_empty());
    }
    e.command(
        &json!({"cmd":"chatPaneOpen","chat":1,"generation":7,"token":11,"id":2,"openUnread":true}),
    );
    assert_eq!(e.chat, 2);
    assert!(e
        .requests
        .iter()
        .any(|r| ty(r) == "openChat" && r["chat_id"] == 2));
    e.requests.clear();
    e.command(
        &json!({"cmd":"chatPaneOpen","chat":1,"generation":7,"token":11,"id":1,"openUnread":false}),
    );
    assert_eq!(e.chat, 2);
    assert!(e.requests.is_empty());
}

#[test]
fn chat_pane_updates_and_forum_navigation() {
    let mut e = pane_engine();
    e.chats.get_mut(&2).unwrap()["supergroup"] = json!(123);
    pane_command(&mut e, true, 11);
    pane_events(&mut e);
    e.update(&json!({"@type":"updateChatPosition","chat_id":4,
        "position":{"list":{"@type":"chatListMain"},"order":100}}));
    e.update(&json!({"@type":"updateChatReadInbox","chat_id":4,
        "unread_count":25,"last_read_inbox_message_id":10}));
    let events = pane_events(&mut e);
    assert_eq!(
        events[0]["items"][0],
        json!({"id":4,"title":"Chat 4","unread":25})
    );
    assert!(e.requests.is_empty());
    e.command(
        &json!({"cmd":"chatPaneOpen","chat":1,"generation":7,"token":11,"id":2,"openUnread":true}),
    );
    assert_eq!(e.chat, 2);
    let check = e
        .requests
        .iter()
        .find(|r| ty(r) == "getSupergroup")
        .unwrap();
    assert_eq!(check["@extra"], json!(["forumCheck", e.generation, true]));
    let extra = check["@extra"].clone();
    e.update(&json!({"@type":"supergroup","id":123,"is_forum":true,"@extra":extra}));
    assert!(e.forum.is_some());
    assert!(pane_events(&mut e).is_empty());
}
