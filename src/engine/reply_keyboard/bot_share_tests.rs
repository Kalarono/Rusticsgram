use super::*;

fn markup() -> V {
    json!({"@type":"message","id":42,"chat_id":77,"is_outgoing":false,
        "sender_id":{"@type":"messageSenderUser","user_id":77},
        "reply_markup":{"@type":"replyMarkupShowKeyboard","one_time":true,"force_reply":true,
        "rows":[[{"text":"Show map","type":{"@type":"keyboardButtonTypeRequestLocation"}},
        {"text":"My number","type":{"@type":"keyboardButtonTypeRequestPhoneNumber"}}]]}})
}

fn answer(e: &mut Engine, expected: &str, mut reply: V) {
    let request = e.requests.pop().expect("expected TDLib request");
    assert_eq!(ty(&request), expected);
    reply["@extra"] = request["@extra"].clone();
    e.update(&reply);
}

fn room(message: V) -> Engine {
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
    e.refresh_reply_keyboard();
    answer(&mut e, "getMessage", message);
    e
}

fn press(e: &mut Engine, column: i64) {
    e.command(&json!({"cmd":"replyKeyboardPress","chat":77,"generation":3,"revision":1,"message":42,"row":0,"column":column}));
}

fn prompt(e: &mut Engine, column: i64) -> V {
    press(e, column);
    answer(
        e,
        "getUser",
        json!({"@type":"user","id":77,"type":{"@type":"userTypeBot"}}),
    );
    if column == 1 {
        answer(
            e,
            "getMe",
            json!({"@type":"user","id":8,"first_name":"Anna","last_name":"Lee","phone_number":"1234567890"}),
        );
    }
    assert!(e.requests.is_empty());
    let mut c = e.events.pop().expect("only a prompt");
    assert_eq!(c["event"], "botShare");
    assert_eq!(c["bot"], 77);
    assert_eq!(c["column"], column);
    assert!(n(&c["token"]) > 0);
    c["cmd"] = json!("botShareConfirm");
    c
}

fn chat() -> V {
    json!({"@type":"chat","id":77,"reply_markup_message_id":42,
        "permissions":{"can_send_basic_messages":true},"type":{"@type":"chatTypePrivate","user_id":77}})
}

fn finish_checks(e: &mut Engine) {
    answer(e, "getChat", chat());
    answer(
        e,
        "canSendMessageToUser",
        json!({"@type":"canSendMessageToUserResultOk"}),
    );
    answer(e, "getMessage", markup());
}

#[test]
fn phone_requires_confirmation_and_sends_only_the_authenticated_contact_once() {
    let mut e = room(markup());
    let keys = e.reply_keyboard_snapshot();
    assert_eq!(keys["rows"][0][1]["kind"], "contact");
    assert_eq!(keys["rows"][0][1]["enabled"], true);
    assert!(!keys.to_string().contains("1234567890"));
    let mut c = prompt(&mut e, 1);
    assert_eq!(c["firstName"], "Anna");
    assert_eq!(c["phone"], "+1234567890");
    c["phone"] = json!("wrong");
    c["firstName"] = json!("wrong");
    e.command(&c);
    e.command(&c);
    assert_eq!(e.requests.len(), 1);
    finish_checks(&mut e);
    assert_eq!(e.requests.len(), 1);
    let send = &e.requests[0];
    assert_eq!(ty(send), "sendMessage");
    assert_eq!(send["reply_to"]["message_id"], 42);
    let content = &send["input_message_content"];
    assert_eq!(ty(content), "inputMessageContact");
    assert_eq!(
        content["contact"],
        json!({"@type":"contact","user_id":8,"phone_number":"+1234567890","first_name":"Anna","last_name":"Lee","vcard":""})
    );
    answer(
        &mut e,
        "sendMessage",
        json!({"@type":"message","chat_id":77}),
    );
    e.command(&c);
    assert_eq!(e.requests.len(), 1);
    assert_eq!(ty(&e.requests[0]), "deleteChatReplyMarkup");
    assert!(e.reply_keyboard_snapshot().is_null());
}

#[test]
fn location_is_one_reviewed_point_not_a_live_share() {
    let mut e = room(markup());
    let keys = e.reply_keyboard_snapshot();
    assert_eq!(keys["rows"][0][0]["kind"], "location");
    let mut request = prompt(&mut e, 0);
    assert!(request.get("phone").is_none());
    request["latitude"] = json!(52.21);
    request["longitude"] = json!(-12.2);
    request["accuracy"] = json!(910);
    e.command(&request);
    finish_checks(&mut e);
    assert_eq!(e.requests.len(), 1);
    let send = &e.requests[0];
    assert_eq!(ty(send), "sendMessage");
    assert_eq!(
        send["input_message_content"],
        json!({"@type":"inputMessageLocation",
        "location":{"@type":"location","latitude":52.21,"longitude":-12.2,"horizontal_accuracy":910.0}})
    );
    answer(&mut e, "sendMessage", json!({"@type":"error","code":403}));
    assert!(!e.reply_keyboard_snapshot().is_null());
    assert_eq!(e.events.last().unwrap()["event"], "error");
    e.command(&request);
    assert!(e.requests.is_empty());
    assert!(!e.reply_pending);
}

#[test]
fn location_needs_valid_numbers_and_an_unchanged_kind() {
    for values in [
        json!({"latitude":91,"longitude":3}),
        json!({"latitude":0,"longitude":-181}),
        json!({"latitude":"0","longitude":4}),
        json!({"latitude":0,"longitude":4,"accuracy":1700}),
        json!({"latitude":50,"longitude":2,"kind":"contact"}),
    ] {
        let mut e = room(markup());
        let mut c = prompt(&mut e, 0);
        c.as_object_mut()
            .unwrap()
            .extend(values.as_object().unwrap().clone());
        e.command(&c);
        assert!(e.requests.is_empty());
    }
}

#[test]
fn removing_the_keyboard_message_invalidates_a_share_even_in_flight() {
    let mut e = room(markup());
    let c = prompt(&mut e, 1);
    e.command(&c);
    answer(&mut e, "getChat", chat());
    answer(
        &mut e,
        "canSendMessageToUser",
        json!({"@type":"canSendMessageToUserResultOk"}),
    );
    e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[3,42],"from_cache":false,"is_permanent":true}));
    answer(&mut e, "getMessage", markup());
    assert!(e.reply_keyboard_snapshot().is_null());
    assert!(e.requests.iter().all(|r| ty(r) != "sendMessage"));
}

#[test]
fn shares_reject_forwarded_misattributed_and_outgoing_buttons() {
    for values in [
        json!({"via_bot_user_id":77}),
        json!({"sender_business_bot_user_id":1}),
        json!({"forward_info":{}}),
        json!({"is_outgoing":true}),
        json!({"topic_id":{"@type":"messageTopicThread","message_thread_id":89}}),
        json!({"sender_id":{"@type":"messageSenderChat","chat_id":77}}),
        json!({"sender_id":{"@type":"messageSenderUser","user_id":23}}),
    ] {
        let mut m = markup();
        m.as_object_mut()
            .unwrap()
            .extend(values.as_object().unwrap().clone());
        let mut e = room(m);
        assert_eq!(e.reply_keyboard_snapshot()["rows"][0][1]["enabled"], false);
        press(&mut e, 1);
        assert!(e.requests.is_empty());
    }
    for values in [
        json!({"secret":123}),
        json!({"write":false}),
        json!({"channel":true}),
        json!({"bot":false}),
        json!({"user":78}),
    ] {
        let mut e = room(markup());
        e.chats
            .get_mut(&77)
            .unwrap()
            .as_object_mut()
            .unwrap()
            .extend(values.as_object().unwrap().clone());
        press(&mut e, 0);
        assert!(e.requests.is_empty());
    }
}

#[test]
fn no_contact_for_a_regular_user_another_account_or_a_failed_lookup() {
    for response in [
        json!({"@type":"error","code":400}),
        json!({"@type":"user","id":77,"type":{"@type":"userTypeRegular"}}),
        json!({"@type":"user","id":90,"type":{"@type":"userTypeBot"}}),
        json!({"@type":"user","id":77,"type":{"@type":"userTypeBot"},"paid_message_star_count":2}),
    ] {
        let mut e = room(markup());
        press(&mut e, 1);
        answer(&mut e, "getUser", response);
        assert!(e.requests.is_empty());
        assert_eq!(e.events.pop().unwrap()["event"], "error");
    }
    for response in [
        json!({"@type":"error"}),
        json!({"@type":"user","id":8,"first_name":"Anna","phone_number":"123//4"}),
        json!({"@type":"user","id":4,"first_name":"John","phone_number":"1234567890"}),
    ] {
        let mut e = room(markup());
        press(&mut e, 1);
        answer(
            &mut e,
            "getUser",
            json!({"@type":"user","id":77,"type":{"@type":"userTypeBot"}}),
        );
        answer(&mut e, "getMe", response);
        assert!(e.requests.is_empty());
        assert!(e.events.iter().all(|v| v["event"] != "botShare"));
    }
}

#[test]
fn share_consent_expires_on_cancel_navigation_account_change_or_new_prompt() {
    for action in 0..8 {
        let mut e = room(markup());
        let c = prompt(&mut e, 1);
        match action {
            0 => e.command(&json!({"cmd":"botShareCancel","token":c["token"]})),
            1 => {
                e.generation += 1;
            }
            2 => {
                e.me = 15;
            }
            3 => {
                e.chat = 76;
            }
            4 => {
                e.command(&json!({"cmd":"foreground","active":false}));
                e.foreground = true;
            }
            5 => {
                e.update(&json!({"@type":"updateChatReplyMarkup","chat_id":77,"reply_markup_message":null}));
            }
            6 => {
                e.update(&json!({"@type":"updateMessageEdited","chat_id":77,"message_id":42}));
            }
            _ => {
                let later = prompt(&mut e, 0);
                assert_ne!(later["token"], c["token"]);
            }
        };
        e.requests.clear();
        e.command(&c);
        assert!(e.requests.is_empty(), "late share after {action}");
    }
}

#[test]
fn rechecks_the_recipient_permissions_and_original_button_after_consent() {
    for step in 0..7 {
        let mut e = room(markup());
        let c = prompt(&mut e, 1);
        e.command(&c);
        let mut target = chat();
        if step == 0 {
            target["reply_markup_message_id"] = json!(58);
        }
        if step == 1 {
            target["type"]["user_id"] = json!(78);
        }
        if step == 2 {
            target["permissions"]["can_send_basic_messages"] = json!(false);
        }
        answer(&mut e, "getChat", target);
        if step >= 3 {
            answer(
                &mut e,
                "canSendMessageToUser",
                if step == 3 {
                    json!({"@type":"canSendMessageToUserResultUserHasPaidMessages","outgoing_paid_message_star_count":1})
                } else {
                    json!({"@type":"canSendMessageToUserResultOk"})
                },
            );
        }
        if step >= 4 {
            let mut m = markup();
            match step {
                4 => m["reply_markup"]["rows"][0][1]["text"] = json!("Changed"),
                5 => m["sender_id"]["user_id"] = json!(33),
                _ => m = json!({"@type":"error","code":400}),
            }
            answer(&mut e, "getMessage", m);
        }
        assert!(e.requests.is_empty());
        assert_eq!(e.events.pop().unwrap()["event"], "error");
        assert!(!e.reply_pending && !e.reply_keyboard_snapshot().is_null());
    }
}

#[test]
fn missing_bot_metadata_is_resolved_before_enabling_a_personal_request() {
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
        json!({"id":77,"user":77,"write":true,"replyMarkupMessage":42}),
    );
    e.refresh_reply_keyboard();
    answer(&mut e, "getMessage", markup());
    assert_ne!(e.reply_keyboard_snapshot()["rows"][0][1]["enabled"], true);
    answer(
        &mut e,
        "getUser",
        json!({"@type":"user","id":77,"type":{"@type":"userTypeBot"}}),
    );
    assert_eq!(e.chats[&77]["bot"], true);
    answer(&mut e, "getMessage", markup());
    assert_eq!(e.reply_keyboard_snapshot()["rows"][0][1]["enabled"], true);
    assert!(e.requests.is_empty());
}

#[test]
fn a_newer_request_supersedes_a_late_contact_and_no_private_prompt_survives_background() {
    let mut e = room(markup());
    press(&mut e, 1);
    let known = json!({"@type":"user","id":77,"type":{"@type":"userTypeBot"}});
    answer(&mut e, "getUser", known.clone());
    let old = e.requests.pop().unwrap();
    press(&mut e, 0);
    e.update(&json!({"@type":"user","id":8,"phone_number":"1234567890","first_name":"Anna","@extra":old["@extra"]}));
    assert!(e.events.is_empty());
    answer(&mut e, "getUser", known);
    assert_eq!(e.events.last().unwrap()["kind"], "location");
    e.command(&json!({"cmd":"foreground","active":false}));
    assert!(!e.flush().iter().any(|e| e["event"] == "botShare"));
}
