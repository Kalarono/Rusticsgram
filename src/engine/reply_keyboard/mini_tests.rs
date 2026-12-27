use super::*;

fn web_button(url: &str) -> V {
    json!({"text":"Open app","type":{"@type":"keyboardButtonTypeWebApp","url":url}})
}

fn message(url: &str) -> V {
    json!({"@type":"message","id":42,"chat_id":77,"is_outgoing":false,
        "sender_id":{"@type":"messageSenderUser","user_id":77},
        "reply_markup":{"@type":"replyMarkupShowKeyboard","rows":[[web_button(url)]]}})
}

fn room() -> Engine {
    let mut e = Engine {
        auth: "Ready".into(),
        foreground: true,
        chat: 77,
        me: 8,
        generation: 3,
        ..Engine::default()
    };
    e.chats.insert(
        77,
        json!({"id":77,"user":77,"bot":true,"write":true,"replyMarkupMessage":42}),
    );
    e
}

#[test]
fn keyboard_web_app_is_visible_only_for_safe_private_bot_message() {
    let e = room();
    let mut m = message("https://example.com/app");
    let rows = e.keyboard_rows(&m);
    assert_eq!(rows[0][0]["kind"], "webApp");
    assert_eq!(rows[0][0]["enabled"], true);
    assert_eq!(rows[0][0]["value"], "https://example.com/app");
    m["sender_id"]["user_id"] = json!(99);
    assert_ne!(e.keyboard_rows(&m)[0][0]["enabled"], true);
    for url in [
        "http://example.com",
        "https://t.me/foo",
        "tg://resolve?domain=foo",
    ] {
        assert_ne!(e.keyboard_rows(&message(url))[0][0]["enabled"], true);
    }
}

#[test]
fn inline_web_app_exposes_only_safe_url() {
    let markup = |url: &str| {
        json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"Open","type":{"@type":"inlineKeyboardButtonTypeWebApp","url":url}}]]})
    };
    let rows = inline_keyboard(&markup("https://example.com/app"));
    assert_eq!(rows[0][0]["type"], "inlineKeyboardButtonTypeWebApp");
    assert_eq!(rows[0][0]["value"], "https://example.com/app");
    assert!(inline_keyboard(&markup("https://t.me/foo"))[0][0]["value"].is_null());
}

fn answer(e: &mut Engine, expected: &str, mut response: V) {
    let request = e.requests.pop().expect("expected TDLib request");
    assert_eq!(ty(&request), expected);
    response["@extra"] = request["@extra"].clone();
    e.update(&response);
}

fn check(e: &mut Engine, source: V, menu: bool) {
    answer(
        e,
        "getUser",
        json!({"@type":"user","id":77,"have_access":true,
        "type":{"@type":"userTypeBot"}}),
    );
    answer(
        e,
        "getChat",
        json!({"@type":"chat","id":77,
        "type":{"@type":"chatTypePrivate","user_id":77},
        "permissions":{"can_send_basic_messages":true},"reply_markup_message_id":42}),
    );
    answer(
        e,
        "canSendMessageToUser",
        json!({"@type":"canSendMessageToUserResultOk"}),
    );
    if menu {
        answer(
            e,
            "getUserFullInfo",
            json!({"@type":"userFullInfo","bot_info":{
            "@type":"botInfo","menu_button":{"@type":"botMenuButton","text":"Menu",
            "url":"https://example.com/app"}}}),
        );
    } else {
        answer(e, "getMessage", source);
    }
}

fn keyboard_room() -> (Engine, V) {
    let mut e = room();
    e.refresh_reply_keyboard();
    answer(&mut e, "getMessage", message("https://example.com/app"));
    let button = e.reply_keyboard_snapshot()["rows"][0][0].clone();
    let command = json!({"cmd":"botMiniPrepare","chat":77,"generation":3,"session":1,
        "kind":"keyboard","source":{"id":42,"row":0,"column":0,"button":button,"revision":1}});
    (e, command)
}

#[test]
fn keyboard_requires_review_and_rechecks_before_single_send() {
    let (mut e, prepare) = keyboard_room();
    assert!(e.requests.is_empty());
    e.command(&prepare);
    check(&mut e, message("https://example.com/app"), false);
    let review = e.events.pop().unwrap();
    assert_eq!(review["stage"], "review");
    assert_eq!(review["domain"], "example.com");
    assert!(review.get("url").is_none());
    e.command(&json!({"cmd":"botMiniOpen","session":1}));
    check(&mut e, message("https://example.com/app"), false);
    answer(
        &mut e,
        "getWebAppUrl",
        json!({"@type":"webAppUrl",
        "url":"https://example.com/app?signature=secret"}),
    );
    assert_eq!(e.events.last().unwrap()["stage"], "open");
    e.command(&json!({"cmd":"botMiniSend","session":1,"data":"hello"}));
    e.command(&json!({"cmd":"botMiniSend","session":1,"data":"again"}));
    check(&mut e, message("https://example.com/app"), false);
    assert_eq!(ty(&e.requests[0]), "sendWebAppData");
    assert_eq!(e.requests[0]["button_text"], "Open app");
    assert_eq!(e.requests[0]["data"], "hello");
    assert!(!e.requests[0]["@extra"].to_string().contains("hello"));
    answer(&mut e, "sendWebAppData", json!({"@type":"ok"}));
    assert_eq!(e.events.last().unwrap()["stage"], "sent");
    e.command(&prepare);
    assert!(e.requests.is_empty());
}

#[test]
fn changed_keyboard_and_paid_permission_never_launch_or_send() {
    let (mut e, prepare) = keyboard_room();
    e.command(&prepare);
    check(&mut e, message("https://example.com/app"), false);
    e.command(&json!({"cmd":"botMiniOpen","session":1}));
    answer(
        &mut e,
        "getUser",
        json!({"@type":"user","id":77,"have_access":true,
        "paid_message_star_count":5,"type":{"@type":"userTypeBot"}}),
    );
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["stage"], "error");
    let (mut e, prepare) = keyboard_room();
    e.command(&prepare);
    check(&mut e, message("https://example.com/app"), false);
    e.command(&json!({"cmd":"botMiniOpen","session":1}));
    check(&mut e, message("https://other.example/app"), false);
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["stage"], "error");
}

#[test]
fn menu_closes_late_or_wrong_domain_launch_exactly_once() {
    let mut e = room();
    e.command(&json!({"cmd":"botMiniPrepare","chat":77,"generation":3,"session":1,"kind":"menu"}));
    check(&mut e, V::Null, true);
    assert_eq!(e.events.last().unwrap()["stage"], "review");
    e.command(&json!({"cmd":"botMiniOpen","session":1,"allowMessage":true}));
    check(&mut e, V::Null, true);
    let req = e.requests.pop().unwrap();
    assert_eq!(ty(&req), "openWebApp");
    e.command(&json!({"cmd":"botMiniClose","session":1}));
    let response = json!({"@type":"webAppInfo","launch_id":123,
        "url":{"@type":"webAppUrl","url":"https://other.example/app"},"@extra":req["@extra"]});
    e.update(&response);
    e.update(&response);
    assert_eq!(
        e.requests.iter().filter(|r| ty(r) == "closeWebApp").count(),
        1
    );
    assert!(!e.events.iter().any(|v| v["stage"] == "open"));
}

#[test]
fn menu_rechecks_the_exact_button_after_review() {
    let mut e = room();
    e.command(&json!({"cmd":"botMiniPrepare","chat":77,"generation":3,"session":1,"kind":"menu"}));
    check(&mut e, V::Null, true);
    e.command(&json!({"cmd":"botMiniOpen","session":1,"allowMessage":true}));
    answer(
        &mut e,
        "getUser",
        json!({"@type":"user","id":77,"have_access":true,
        "type":{"@type":"userTypeBot"}}),
    );
    answer(
        &mut e,
        "getChat",
        json!({"@type":"chat","id":77,
        "type":{"@type":"chatTypePrivate","user_id":77},
        "permissions":{"can_send_basic_messages":true}}),
    );
    answer(
        &mut e,
        "canSendMessageToUser",
        json!({"@type":"canSendMessageToUserResultOk"}),
    );
    answer(
        &mut e,
        "getUserFullInfo",
        json!({"@type":"userFullInfo","bot_info":{
        "@type":"botInfo","menu_button":{"@type":"botMenuButton","text":"Menu",
        "url":"https://example.com/changed"}}}),
    );
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["stage"], "error");
}

#[test]
fn inline_launch_is_closed_on_edit_and_queued_url_is_removed() {
    let mut e = room();
    let mut m = message("https://example.com/app");
    m["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"Open\u{202e} app","type":{"@type":"inlineKeyboardButtonTypeWebApp",
        "url":"https://example.com/app"}}]]});
    let buttons = inline_keyboard(&m["reply_markup"]);
    e.history.rows.insert(42, json!({"inlineKeyboard":buttons}));
    let command = json!({"cmd":"botMiniPrepare","chat":77,"generation":3,"session":1,
        "kind":"inline","source":{"id":42,"row":0,"column":0,"button":buttons[0][0]}});
    e.command(&command);
    check(&mut e, m.clone(), false);
    let review = e.events.last().unwrap();
    assert_eq!(review["label"], "Open app");
    e.command(&json!({"cmd":"botMiniOpen","session":1,"allowMessage":true}));
    check(&mut e, m, false);
    let req = &e.requests[0];
    assert_eq!(ty(req), "openWebApp");
    assert_eq!(req["parameters"]["mode"]["@type"], "webAppOpenModeFullSize");
    answer(
        &mut e,
        "openWebApp",
        json!({"@type":"webAppInfo","launch_id":123,
        "url":{"@type":"webAppUrl","url":"https://example.com/app?signature=secret"}}),
    );
    assert_eq!(e.events.last().unwrap()["stage"], "open");
    e.update(&json!({"@type":"updateMessageEdited","chat_id":77,"message_id":42}));
    assert_eq!(e.events.last().unwrap()["stage"], "closed");
    assert!(!e.events.iter().any(|v| v.get("url").is_some()));
    assert_eq!(
        e.requests.iter().filter(|r| ty(r) == "closeWebApp").count(),
        1
    );
}

#[test]
fn wrong_domain_launch_is_closed_without_exposing_url() {
    let mut e = room();
    e.command(&json!({"cmd":"botMiniPrepare","chat":77,"generation":3,"session":1,"kind":"menu"}));
    check(&mut e, V::Null, true);
    e.command(&json!({"cmd":"botMiniOpen","session":1,"allowMessage":true}));
    check(&mut e, V::Null, true);
    answer(
        &mut e,
        "openWebApp",
        json!({"@type":"webAppInfo","launch_id":124,
        "url":{"@type":"webAppUrl","url":"https://other.example/app?signature=secret"}}),
    );
    assert_eq!(e.events.last().unwrap()["stage"], "error");
    assert!(!e.events.iter().any(|v| v.get("url").is_some()));
    assert_eq!(e.requests[0]["web_app_launch_id"], 124);
}

#[test]
fn keyboard_send_enforces_utf8_limit_and_revocation() {
    let (mut e, prepare) = keyboard_room();
    e.command(&prepare);
    check(&mut e, message("https://example.com/app"), false);
    e.command(&json!({"cmd":"botMiniOpen","session":1}));
    check(&mut e, message("https://example.com/app"), false);
    answer(
        &mut e,
        "getWebAppUrl",
        json!({"@type":"webAppUrl","url":"https://example.com/app?s=1"}),
    );
    e.command(&json!({"cmd":"botMiniSend","session":1,"data":"я".repeat(2049)}));
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"botMiniSend","session":1,"data":"я".repeat(2048)}));
    answer(
        &mut e,
        "getUser",
        json!({"@type":"user","id":77,"have_access":true,
        "type":{"@type":"userTypeBot"}}),
    );
    e.update(
        &json!({"@type":"updateChatBlockList","chat_id":77,"block_list":{"@type":"blockListMain"}}),
    );
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["stage"], "closed");
}

#[test]
fn harmless_menu_refresh_must_not_abort_a_launch_but_replacing_the_button_does() {
    let mut e = room();
    let mut update = json!({"@type":"updateUserFullInfo","user_id":77,"user_full_info":{
        "@type":"userFullInfo","bot_info":{"@type":"botInfo","menu_button":{
        "@type":"botMenuButton","text":"Menu","url":"https://example.com/app"}}}});
    e.command(&json!({"cmd":"botMiniPrepare","chat":77,"generation":3,"session":1,"kind":"menu"}));
    e.update(&update);
    check(&mut e, V::Null, true);
    e.update(&update);
    assert_eq!(
        e.events.iter().filter(|v| v["stage"] == "review").count(),
        1
    );
    e.command(&json!({"cmd":"botMiniOpen","session":1,"allowMessage":true}));
    check(&mut e, V::Null, true);
    answer(
        &mut e,
        "openWebApp",
        json!({"@type":"webAppInfo","launch_id":"-55000781007987",
        "url":{"@type":"webAppUrl","url":"https://example.com/app#signed"}}),
    );
    e.update(&update);
    assert!(e.requests.is_empty());
    update["user_full_info"]["bot_info"]["menu_button"]["url"] =
        json!("https://example.com/changed");
    e.update(&update);
    assert_eq!(ty(&e.requests[0]), "closeWebApp");
    assert_eq!(n(&e.requests[0]["web_app_launch_id"]), -55000781007987);
    assert!(!e.events.iter().any(|v| v["stage"] == "open"));
}

fn open_keyboard(one_time: bool) -> (Engine, V) {
    let mut m = message("https://example.com/app");
    m["reply_markup"]["one_time"] = json!(one_time);
    let mut e = room();
    e.refresh_reply_keyboard();
    answer(&mut e, "getMessage", m.clone());
    let button = e.reply_keyboard_snapshot()["rows"][0][0].clone();
    e.command(
        &json!({"cmd":"botMiniPrepare","chat":77,"generation":3,"session":1,
        "kind":"keyboard","source":{"id":42,"row":0,"column":0,"button":button,"revision":1}}),
    );
    check(&mut e, m.clone(), false);
    e.command(&json!({"cmd":"botMiniOpen","session":1}));
    check(&mut e, m.clone(), false);
    answer(
        &mut e,
        "getWebAppUrl",
        json!({"@type":"webAppUrl","url":"https://example.com/app#signed"}),
    );
    (e, m)
}

#[test]
fn one_time_web_keyboard_hides_only_after_tdlib_accepts_the_data() {
    for success in [true, false] {
        let (mut e, m) = open_keyboard(true);
        e.command(&json!({"cmd":"botMiniSend","session":1,"data":"a"}));
        check(&mut e, m, false);
        assert!(e.reply_keyboard.is_some());
        assert_eq!(e.requests.len(), 1);
        answer(
            &mut e,
            "sendWebAppData",
            json!({"@type":if success{"ok"}else{"error"}}),
        );
        assert_eq!(e.reply_keyboard.is_none(), success);
        assert_eq!(
            e.requests.iter().any(|r| ty(r) == "deleteChatReplyMarkup"
                && r["chat_id"] == 77
                && r["message_id"] == 42),
            success
        );
    }
}

#[test]
fn web_data_rejects_nul_and_changed_one_time_flag() {
    let (mut e, mut m) = open_keyboard(false);
    e.command(&json!({"cmd":"botMiniSend","session":1,"data":"a\0b"}));
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"botMiniSend","session":1,"data":"a"}));
    m["reply_markup"]["one_time"] = json!(true);
    check(&mut e, m, false);
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["stage"], "error");
}

#[test]
fn the_bot_may_post_to_the_chat_only_after_separate_consent() {
    let mut e = room();
    e.command(&json!({"cmd":"botMiniPrepare","chat":77,"generation":3,"session":1,"kind":"menu"}));
    check(&mut e, V::Null, true);
    e.command(&json!({"cmd":"botMiniOpen","session":1}));
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"botMiniOpen","session":1,"allowMessage":false}));
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"botMiniOpen","session":1,"allowMessage":true}));
    check(&mut e, V::Null, true);
    assert_eq!(ty(&e.requests[0]), "openWebApp");
}

fn mini_history(e: &mut Engine) -> V {
    e.dirty_history = true;
    e.flush()
        .into_iter()
        .find(|r| r["event"] == "history")
        .expect("bot chat")
}

#[test]
fn offer_the_menu_action_only_for_a_fresh_direct_https_web_app() {
    for url in [
        "https://example.com/app",
        "https://t.me/which_bot/app",
        "http://example.com/",
        "",
    ] {
        let mut e = room();
        assert_ne!(mini_history(&mut e)["chat"]["botMiniMenu"], true);
        assert_ne!(mini_history(&mut e)["chat"]["botMiniMenu"], true);
        let count = e
            .requests
            .iter()
            .filter(|r| ty(r) == "getUserFullInfo")
            .count();
        assert_eq!(count, 1);
        let button = json!({"@type":"botMenuButton","text":"Menu","url":url});
        let full =
            json!({"@type":"userFullInfo","bot_info":{"@type":"botInfo","menu_button":button}});
        answer(&mut e, "getUserFullInfo", full);
        let current = mini_history(&mut e);
        assert_eq!(
            current["chat"]["botMiniMenu"] == true,
            url == "https://example.com/app"
        );
        assert!(!current.to_string().contains("example.com"));
        assert!(!e
            .requests
            .iter()
            .any(|r| ty(r) == "getUserFullInfo" || ty(r) == "openWebApp"));
    }
}

#[test]
fn a_new_menu_update_wins_over_the_initial_lookup_and_never_leaks_to_the_next_chat() {
    let mut e = room();
    mini_history(&mut e);
    let req = e.requests.pop().expect("menu request");
    let full = json!({"@type":"userFullInfo","bot_info":{"@type":"botInfo","menu_button":{
        "@type":"botMenuButton","text":"App","url":"https://example.com/mini"}}});
    e.update(&json!({"@type":"updateUserFullInfo","user_id":77,"user_full_info":full}));
    assert_eq!(mini_history(&mut e)["chat"]["botMiniMenu"], true);
    e.update(&json!({"@type":"userFullInfo","@extra":req["@extra"]}));
    assert_eq!(mini_history(&mut e)["chat"]["botMiniMenu"], true);
    e.update(&json!({"@type":"updateUserFullInfo","user_id":77,
        "user_full_info":{"@type":"userFullInfo","bot_info":{"@type":"botInfo"}}}));
    assert_ne!(mini_history(&mut e)["chat"]["botMiniMenu"], true);
    e.generation += 1;
    let mut stale = full;
    stale["@extra"] = req["@extra"].clone();
    e.update(&stale);
    assert_ne!(mini_history(&mut e)["chat"]["botMiniMenu"], true);
}

#[test]
fn retry_a_failed_menu_lookup_once_on_reconnect_even_if_the_error_is_late() {
    for late in [false, true] {
        let mut e = room();
        e.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateWaitingForNetwork"}}));
        mini_history(&mut e);
        let first = e.requests.pop().expect("menu lookup");
        assert_eq!(ty(&first), "getUserFullInfo");
        let failure =
            json!({"@type":"error","code":500,"message":"offline","@extra":first["@extra"]});
        if !late {
            e.update(&failure);
            for _ in 0..3 {
                mini_history(&mut e);
            }
            assert!(!e.requests.iter().any(|r| ty(r) == "getUserFullInfo"));
        }
        let ready =
            json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}});
        e.update(&ready);
        if late {
            e.update(&failure);
        }
        e.flush();
        e.update(&ready);
        mini_history(&mut e);
        let mut retries = e.requests.iter().filter(|r| ty(r) == "getUserFullInfo");
        let next = retries
            .next()
            .expect("one retry after a transient network failure")
            .clone();
        assert_ne!(next["@extra"], first["@extra"]);
        assert!(retries.next().is_none());
        e.update(&failure);
        e.update(&json!({"@type":"userFullInfo","bot_info":{"@type":"botInfo","menu_button":{
            "@type":"botMenuButton","text":"App","url":"https://example.com/mini"}},"@extra":next["@extra"]}));
        assert_eq!(mini_history(&mut e)["chat"]["botMiniMenu"], true);
        assert!(e.requests.iter().all(|v| ty(v) != "openWebApp"));
    }
}
