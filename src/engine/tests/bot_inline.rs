use super::*;

fn room() -> Engine {
    let mut e = active();
    e.me = 18;
    open(&mut e, 77);
    e.flush();
    e.requests.clear();
    e
}

fn prepare(e: &Engine) -> V {
    json!({"cmd":"botInlinePrepare","chat":e.chat,"generation":e.generation,
        "topic":e.topic_id(),"session":7,"username":"@PicBot","query":"кот"})
}

#[test]
fn bot_and_recipient_are_checked_before_disclosing_the_query() {
    let mut e = room();
    e.command(&prepare(&e));
    assert_eq!(e.requests.len(), 1);
    assert_eq!(ty(&e.requests[0]), "searchPublicChat");
    assert!(!e.requests[0].to_string().contains("кот"));
}

fn take(e: &mut Engine, method: &str) -> V {
    let at = e
        .requests
        .iter()
        .position(|v| v["@extra"][0] == "botInline")
        .unwrap_or_else(|| panic!("no request {method}"));
    let req = e.requests.remove(at);
    assert_eq!(ty(&req), method);
    assert_eq!(array(&req["@extra"]).len(), 2);
    assert!(req["@extra"][1].is_u64());
    if method != "getInlineQueryResults" {
        assert!(!req.to_string().contains("кот"));
    }
    req
}

fn reply(e: &mut Engine, method: &str, mut value: V) -> V {
    let req = take(e, method);
    value["@extra"] = req["@extra"].clone();
    e.update(&value);
    req
}

fn event(e: &mut Engine, stage: &str) -> V {
    let events = e.flush();
    let v = events
        .iter()
        .find(|v| v["event"] == "botInline")
        .unwrap_or_else(|| panic!("no event {stage}"));
    assert_eq!(v["stage"], stage, "{v}");
    assert_eq!(v["session"], 7);
    assert_eq!(v["owner"], 18);
    assert_eq!(v["chat"], e.chat);
    assert_eq!(v["generation"], e.generation);
    v.clone()
}

fn rights() -> V {
    json!({"can_send_basic_messages":true,"can_send_other_messages":true,"can_send_photos":true})
}
fn direct(id: i64) -> V {
    json!({"@type":"chat","id":id,"type":{"@type":"chatTypePrivate","user_id":id},
        "title":format!("Чат {id}"),"permissions":rights()})
}
fn user(id: i64) -> V {
    json!({"@type":"user","id":id,"type":{"@type":"userTypeRegular"}})
}
fn bot() -> V {
    json!({"@type":"user","id":91,"usernames":{"active_usernames":["picbot","other"]},
        "type":{"@type":"userTypeBot","is_inline":true,"need_location":true}})
}
fn allow_recipient(e: &mut Engine, id: i64) {
    let req = reply(
        e,
        "canSendMessageToUser",
        json!({"@type":"canSendMessageToUserResultOk"}),
    );
    assert_eq!(req["user_id"], id);
    assert_eq!(req["only_local"], false);
}

fn review(e: &mut Engine) -> V {
    e.command(&prepare(e));
    assert_eq!(
        reply(e, "searchPublicChat", direct(91))["username"],
        "PicBot"
    );
    assert_eq!(reply(e, "getUser", bot())["user_id"], 91);
    assert_eq!(reply(e, "getChat", direct(77))["chat_id"], 77);
    assert_eq!(reply(e, "getUser", user(77))["user_id"], 77);
    allow_recipient(e, 77);
    event(e, "review")
}
fn query(e: &mut Engine) {
    e.command(&json!({"cmd":"botInlineSearch","session":7}));
}
fn page(id: &str, next: &str) -> V {
    json!({"@type":"inlineQueryResults","inline_query_id":id,"next_offset":next,"results":[
        {"@type":"inlineQueryResultArticle","id":"server-a","title":"Article","url":"https://private.org/token"},
        {"@type":"inlineQueryResultPhoto","id":"server-b","title":"Picture","photo":{"minithumbnail":{"data":"AA=="}}}
    ]})
}
fn results(e: &mut Engine) -> V {
    let origin = review(e);
    assert_eq!(origin["username"], "picbot");
    assert_eq!(origin["targetType"], "user");
    assert_eq!(origin["needsLocation"], true);
    assert_eq!(origin["title"], "Чат 77");
    query(e);
    let req = reply(
        e,
        "getInlineQueryResults",
        page("-9007199254740993", "cursor"),
    );
    assert_eq!(req["offset"], "");
    assert_eq!(req["bot_user_id"], 91);
    assert_eq!(req["chat_id"], 77);
    assert_eq!(req["query"], "кот");
    assert!(req["user_location"].is_null());
    let ev = event(e, "results");
    assert_eq!(ev["items"][1]["thumb"], "AA==");
    for secret in ["server-b", "cursor", "9007199254740993", "private.org"] {
        assert!(!ev.to_string().contains(secret));
    }
    ev
}
fn send(e: &mut Engine, index: usize) {
    send_content(e, index, if index == 1 { "Photo" } else { "Text" });
}

fn send_content(e: &mut Engine, index: usize, kind: &str) {
    e.command(&json!({"cmd":"botInlinePreview","session":7,"page":1,"index":index}));
    let mut token = V::Null;
    if e.requests
        .iter()
        .any(|r| ty(r) == "sendInlineQueryResultMessage" && r["options"]["only_preview"] == true)
    {
        let req = take(e, "sendInlineQueryResultMessage");
        let preview = match kind {
            "Article" | "Text" => json!({"@type":"messageText","text":{"text":"actual text"}}),
            "Contact" => {
                json!({"@type":"messageContact","contact":{"first_name":"Ada","phone_number":"123"}})
            }
            "Location" => {
                json!({"@type":"messageLocation","location":{"latitude":40.3,"longitude":34.1}})
            }
            "Venue" => {
                json!({"@type":"messageVenue","venue":{"title":"Park","address":"Place","location":{"latitude":40.3,"longitude":34.1}}})
            }
            _ => json!({"@type":format!("message{kind}"),"caption":{"text":"Some caption"}}),
        };
        e.update(
            &json!({"@type":"message","chat_id":req["chat_id"],"via_bot_user_id":91,
            "content":preview,"@extra":req["@extra"]}),
        );
        token = event(e, "preview")["token"].clone();
    }
    e.command(
        &json!({"cmd":"botInlineSend","session":7,"page":1,"index":index,"token":token,
        "query_id":123,"result_id":"fake","target":55,"hide_via_bot":true}),
    );
}
fn permission(e: &mut Engine) {
    assert_eq!(reply(e, "getUser", bot())["user_id"], 91);
    assert_eq!(reply(e, "getUser", user(77))["user_id"], 77);
    let req = reply(
        e,
        "canSendMessageToUser",
        json!({"@type":"canSendMessageToUserResultOk"}),
    );
    assert_eq!(req["only_local"], false);
    assert_eq!(req["user_id"], 77);
}
fn no_request(e: &Engine) {
    assert!(
        e.requests.iter().all(|v| v["@extra"][0] != "botInline"),
        "{:?}",
        e.requests.iter().map(ty).collect::<Vec<_>>()
    );
}

#[test]
fn pages_keep_their_own_double_precision_unsafe_ids_and_never_resend() {
    let mut e = room();
    let first = results(&mut e);
    assert_eq!(first["more"], true);
    let more = json!({"cmd":"botInlineMore","session":7,"page":1});
    e.command(&more);
    e.command(&more);
    let req = reply(&mut e, "getInlineQueryResults", page("29", "cursor"));
    assert_eq!(req["offset"], "cursor");
    let next = event(&mut e, "results");
    assert_eq!(next["page"], 2);
    assert_eq!(next["more"], false);
    e.command(&more);
    no_request(&e);
    send(&mut e, 1);
    send(&mut e, 0);
    permission(&mut e);
    reply(&mut e, "getChat", direct(77));
    let req = reply(&mut e, "sendInlineQueryResultMessage", msg(77, 202));
    assert_eq!(req["query_id"], "-9007199254740993");
    assert_eq!(req["result_id"], "server-b");
    assert_eq!(req["chat_id"], 77);
    assert_eq!(req["hide_via_bot"], false);
    assert!(req["topic_id"].is_null() && req["reply_to"].is_null());
    assert_eq!(req["options"]["paid_message_star_count"], 0);
    event(&mut e, "sent");
    send(&mut e, 1);
    no_request(&e);
}

#[test]
fn no_query_without_exact_bot_name_inline_capability_and_confirmation() {
    for problem in 0..5 {
        let mut e = room();
        e.command(&prepare(&e));
        reply(&mut e, "searchPublicChat", direct(91));
        let mut u = bot();
        match problem {
            0 => u["id"] = json!(90),
            1 => u["type"]["is_inline"] = json!(false),
            2 => u["usernames"]["active_usernames"] = json!(["p1cbot"]),
            3 => u["type"]["@type"] = json!("userTypeRegular"),
            _ => u["usernames"]["active_usernames"] = V::Null,
        }
        reply(&mut e, "getUser", u);
        event(&mut e, "error");
        query(&mut e);
        no_request(&e);
    }
    let mut e = room();
    review(&mut e);
    e.command(&json!({"cmd":"botInlineSearch","session":8}));
    send(&mut e, 1);
    no_request(&e);
}

#[test]
fn invalid_scopes_and_input_never_reach_a_public_search() {
    for value in [
        json!({"generation":0}),
        json!({"session":0}),
        json!({"topic":999}),
        json!({"chat":55}),
        json!({"username":"abc/def"}),
        json!({"username":"  "}),
        json!({"query":"x".repeat(257)}),
        json!({"query":"👩".repeat(129)}),
        json!({"target":55}),
        json!({"query":"bad\u{202e}query"}),
    ] {
        let mut e = room();
        let mut cmd = prepare(&e);
        for (k, v) in value.as_object().unwrap() {
            cmd[k] = v.clone();
        }
        e.command(&cmd);
        no_request(&e);
    }
}

fn switch_source(e: &mut Engine, chosen: bool) -> (V, V) {
    let mut m = msg(77, 42);
    m["sender_id"] = json!({"@type":"messageSenderUser","user_id":28});
    m["via_bot_user_id"] = json!(91);
    let target = if chosen {
        json!({"@type":"targetChatChosen","types":{"@type":"targetChatTypes","allow_user_chats":true}})
    } else {
        json!({"@type":"targetChatCurrent"})
    };
    m["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"Find","type":{"@type":"inlineKeyboardButtonTypeSwitchInline","query":"new","target_chat":target}}
    ]]});
    post(e, m.clone());
    e.flush();
    e.requests.clear();
    let button = &e.history.rows[&42]["inlineKeyboard"][0][0];
    assert_eq!(button["value"], "new");
    assert_eq!(button["choose"], chosen);
    let mut c = prepare(e);
    c.as_object_mut().unwrap().remove("username");
    c["source"] = json!({"id":42,"row":0,"column":0,"button":button});
    if chosen {
        c["target"] = json!(55);
        c["targetTitle"] = json!("Чат 55");
    }
    (c, m)
}

#[test]
fn switch_inline_respects_the_message_sender_and_the_chosen_chat_filter() {
    for recipient in [
        user(55),
        json!({"@type":"user","id":55,"type":{"@type":"userTypeBot"}}),
    ] {
        let mut e = room();
        let (cmd, m) = switch_source(&mut e, true);
        e.command(&cmd);
        assert_eq!(reply(&mut e, "getMessage", m)["message_id"], 42);
        assert_eq!(reply(&mut e, "getUser", bot())["user_id"], 91);
        assert_eq!(reply(&mut e, "getChat", direct(55))["chat_id"], 55);
        reply(&mut e, "getUser", recipient.clone());
        allow_recipient(&mut e, 55);
        if ty(&recipient["type"]) == "userTypeBot" {
            event(&mut e, "error");
            query(&mut e);
            no_request(&e);
        } else {
            assert_eq!(event(&mut e, "review")["target"], 55);
            query(&mut e);
            assert_eq!(take(&mut e, "getInlineQueryResults")["chat_id"], 55);
        }
    }
}

#[test]
fn switch_inline_cannot_substitute_target_or_outlive_the_keyboard() {
    for issue in 0..4 {
        let mut e = room();
        let (mut cmd, mut m) = switch_source(&mut e, false);
        if issue == 0 {
            cmd["target"] = json!(55);
        }
        if issue == 1 {
            cmd["source"]["button"]["value"] = json!("other");
        }
        e.command(&cmd);
        if issue >= 2 {
            if issue == 2 {
                m["reply_markup"] = V::Null;
            } else {
                e.history.rows.get_mut(&42).unwrap()["pending"] = json!(true);
            }
            reply(&mut e, "getMessage", m);
        }
        no_request(&e);
        assert!(!e.flush().iter().any(|v| v["stage"] == "review"));
    }
}

#[test]
fn cloud_draft_revoked_rights_renames_and_fees_block_sending() {
    for issue in 0..7 {
        let mut e = room();
        results(&mut e);
        send(&mut e, 1);
        if issue == 0 {
            let mut u = bot();
            u["usernames"]["active_usernames"] = json!(["new_name"]);
            reply(&mut e, "getUser", u);
        } else if issue == 1 {
            reply(&mut e, "getUser", bot());
            reply(&mut e, "getUser", user(77));
            reply(
                &mut e,
                "canSendMessageToUser",
                json!({"@type":"canSendMessageToUserResultUserHasPaidMessages","outgoing_paid_message_star_count":4}),
            );
        } else {
            permission(&mut e);
            let mut chat = direct(77);
            match issue {
                2 => {
                    chat["draft_message"] =
                        json!({"@type":"draftMessage","input_message_text":{"text":"hidden draft"}})
                }
                3 => chat["permissions"]["can_send_photos"] = json!(false),
                4 => chat["permissions"]["can_send_other_messages"] = json!(false),
                5 => chat["title"] = json!("renamed"),
                _ => chat["message_sender_id"] = json!({"@type":"messageSenderChat","chat_id":41}),
            }
            reply(&mut e, "getChat", chat);
        }
        let failure = event(&mut e, "error");
        assert!(!s(&failure["text"]).is_empty());
        assert!(!failure.to_string().contains("hidden draft"));
        no_request(&e);
    }
}

#[test]
fn changing_context_or_cancelling_drops_stale_queries() {
    for change in 0..6 {
        let mut e = room();
        review(&mut e);
        query(&mut e);
        let mut response = page("8", "");
        response["@extra"] = take(&mut e, "getInlineQueryResults")["@extra"].clone();
        match change {
            0 => e.command(&json!({"cmd":"botInlineClose","session":7})),
            1 => {
                e.me += 1;
            }
            2 => {
                open(&mut e, 55);
            }
            3 => {
                e.command(&json!({"cmd":"foreground","active":false}));
                e.foreground = true;
            }
            4 => {
                e.chats.get_mut(&77).unwrap()["secret"] = json!(77);
            }
            _ => {
                e.command(&prepare(&e));
                take(&mut e, "searchPublicChat");
            }
        }
        e.update(&response);
        assert!(!e
            .flush()
            .iter()
            .any(|v| v["event"] == "botInline" && v["stage"] == "results"));
        send(&mut e, 0);
        no_request(&e);
    }
}

#[test]
fn pending_results_report_delivery_once_even_when_updates_arrive_first() {
    for early in [true, false] {
        for ok in [true, false] {
            let mut e = room();
            results(&mut e);
            send(&mut e, 0);
            permission(&mut e);
            reply(&mut e, "getChat", direct(77));
            let update = json!({"@type":if ok {"updateMessageSendSucceeded"}else{"updateMessageSendFailed"},
                "old_message_id":441,"message":msg(77,222)});
            let mut pending = msg(77, 441);
            pending["sending_state"] = json!({"@type":"messageSendingStatePending"});
            if early {
                e.update(&update);
            }
            reply(&mut e, "sendInlineQueryResultMessage", pending);
            if !early {
                assert!(!e.flush().iter().any(|v| v["event"] == "botInline"));
                send(&mut e, 1);
                no_request(&e);
                e.update(&update);
            }
            event(&mut e, if ok { "sent" } else { "error" });
            e.update(&update);
            assert!(!e.flush().iter().any(|v| v["event"] == "botInline"));
            no_request(&e);
        }
    }
}

fn forum() -> Engine {
    let mut e = active();
    e.me = 18;
    let row = e.chats.get_mut(&77).unwrap();
    row["user"] = json!(0);
    row["supergroup"] = json!(42);
    let lookup = open(&mut e, 77);
    e.update(&json!({"@type":"supergroup","id":42,"is_forum":true,"@extra":lookup}));
    let list = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"forumTopics","topics":[{"info":{"forum_topic_id":2,"name":"Topic"}}],"@extra":list}));
    e.open_topic(2);
    assert_eq!(e.topic_id(), 2);
    e.flush();
    e.requests.clear();
    e
}

fn group_chat() -> V {
    json!({"@type":"chat","id":77,"type":{"@type":"chatTypeSupergroup","supergroup_id":42,"is_channel":false},
        "view_as_topics":true,"title":"Чат 77","permissions":rights()})
}

fn send_to_topic(e: &mut Engine) {
    e.command(&prepare(e));
    reply(e, "searchPublicChat", direct(91));
    reply(e, "getUser", bot());
    reply(e, "getChat", group_chat());
    current_member(e);
    let review = event(e, "review");
    assert_eq!(review["targetType"], "group");
    assert_eq!(review["topic"], 2);
    query(e);
    reply(e, "getInlineQueryResults", page("12", ""));
    event(e, "results");
    send(e, 1);
    reply(e, "getUser", bot());
}

#[test]
fn forum_sends_require_membership_current_rights_and_an_open_topic_without_a_draft() {
    for issue in 0..8 {
        let mut e = forum();
        send_to_topic(&mut e);
        let mut group = json!({"@type":"supergroup","id":42,"is_channel":false,"is_forum":true,"status":{"@type":"chatMemberStatusMember"}});
        match issue {
            0 => group["status"]["@type"] = json!("chatMemberStatusLeft"),
            1 => {
                group["status"] = json!({"@type":"chatMemberStatusRestricted","is_member":true,"permissions":{"can_send_basic_messages":true,"can_send_other_messages":true,"can_send_photos":false}})
            }
            2 => group["paid_message_star_count"] = json!(7),
            3 => group["is_direct_messages_group"] = json!(true),
            _ => {}
        }
        reply(&mut e, "getSupergroup", group);
        if issue >= 4 {
            reply(&mut e, "getChat", group_chat());
            let mut t = json!({"@type":"forumTopic","info":{"chat_id":77,"forum_topic_id":2}});
            match issue {
                4 => t["info"]["is_closed"] = json!(true),
                5 => t["draft_message"] = json!({"@type":"draftMessage"}),
                6 => t["info"]["forum_topic_id"] = json!(1),
                _ => {}
            }
            let req = reply(&mut e, "getForumTopic", t);
            assert_eq!(req["forum_topic_id"], 2);
        }
        if issue == 7 {
            let req = take(&mut e, "sendInlineQueryResultMessage");
            assert_eq!(
                req["topic_id"],
                json!({"@type":"messageTopicForum","forum_topic_id":2})
            );
        } else {
            event(&mut e, "error");
        }
        no_request(&e);
    }
}

#[test]
fn final_checks_never_override_a_newer_draft_or_permission_change() {
    for update in [
        json!({"@type":"updateChatDraftMessage","chat_id":77,"draft_message":{"@type":"draftMessage"}}),
        json!({"@type":"updateChatPermissions","chat_id":77,"permissions":{"can_send_basic_messages":true,"can_send_other_messages":false}}),
        json!({"@type":"updateChatPermissions","chat_id":77,"permissions":{"can_send_basic_messages":true,"can_send_other_messages":true,"can_send_photos":false}}),
    ] {
        let mut e = room();
        results(&mut e);
        send(&mut e, 1);
        permission(&mut e);
        let req = take(&mut e, "getChat");
        e.update(&update);
        let mut stale = direct(77);
        stale["@extra"] = req["@extra"].clone();
        e.update(&stale);
        no_request(&e);
        event(&mut e, "error");
    }
}

#[test]
fn an_admin_demotion_or_topic_closure_while_waiting_for_a_topic_cancels_the_send() {
    for change in [
        json!({"@type":"updateSupergroup","supergroup":{"id":42,"is_channel":false,"is_forum":true,"status":{"@type":"chatMemberStatusBanned"}}}),
        json!({"@type":"updateForumTopicInfo","info":{"chat_id":77,"forum_topic_id":2,"is_closed":true}}),
        json!({"@type":"updateChatPermissions","chat_id":77,"permissions":{"can_send_basic_messages":true,"can_send_other_messages":false}}),
    ] {
        let mut e = forum();
        send_to_topic(&mut e);
        reply(
            &mut e,
            "getSupergroup",
            json!({"@type":"supergroup","id":42,"is_channel":false,"is_forum":true,"status":{"@type":"chatMemberStatusMember"}}),
        );
        reply(&mut e, "getChat", group_chat());
        let ticket = take(&mut e, "getForumTopic")["@extra"].clone();
        e.update(&change);
        e.update(
            &json!({"@type":"forumTopic","info":{"chat_id":77,"forum_topic_id":2},"@extra":ticket}),
        );
        no_request(&e);
    }
}

#[test]
fn a_new_username_or_recipient_cannot_inherit_consent() {
    for change in [
        json!({"@type":"updateUser","user":{"@type":"user","id":91,"usernames":{"active_usernames":["changed"]},"type":{"@type":"userTypeBot","is_inline":true}}}),
        json!({"@type":"updateChatTitle","chat_id":77,"title":"Other"}),
    ] {
        let mut e = room();
        review(&mut e);
        e.update(&change);
        query(&mut e);
        no_request(&e);
        event(&mut e, "error");
    }
}

#[test]
fn media_only_groups_allow_photos_and_stickers_but_not_text_results() {
    for (kind, allowed) in [
        ("Photo", true),
        ("Sticker", true),
        ("Article", false),
        ("Contact", false),
        ("Location", false),
        ("Venue", false),
    ] {
        let mut e = forum();
        let row = e.chats.get_mut(&77).unwrap();
        row["write"] = json!(false);
        row["mediaOnly"] = json!({"sticker":true,"photo":true});
        let mut chat = group_chat();
        chat["permissions"]["can_send_basic_messages"] = json!(false);
        e.command(&prepare(&e));
        reply(&mut e, "searchPublicChat", direct(91));
        reply(&mut e, "getUser", bot());
        reply(&mut e, "getChat", chat.clone());
        current_member(&mut e);
        event(&mut e, "review");
        query(&mut e);
        let mut p = page("89", "");
        p["results"][0]["@type"] = json!(format!("inlineQueryResult{kind}"));
        reply(&mut e, "getInlineQueryResults", p);
        event(&mut e, "results");
        send_content(&mut e, 0, kind);
        reply(&mut e, "getUser", bot());
        reply(
            &mut e,
            "getSupergroup",
            json!({"@type":"supergroup","id":42,"is_channel":false,"is_forum":true,"status":{"@type":"chatMemberStatusMember"}}),
        );
        reply(&mut e, "getChat", chat);
        if allowed {
            reply(
                &mut e,
                "getForumTopic",
                json!({"@type":"forumTopic","info":{"chat_id":77,"forum_topic_id":2,"name":"Topic"}}),
            );
            assert_eq!(
                take(&mut e, "sendInlineQueryResultMessage")["result_id"],
                "server-a"
            );
        } else {
            event(&mut e, "error");
        }
        no_request(&e);
    }
}

#[test]
fn choose_a_different_destination_from_a_read_only_chat_but_never_a_protected_button() {
    for protected in [false, true] {
        let mut e = room();
        let (cmd, m) = switch_source(&mut e, true);
        let row = e.chats.get_mut(&77).unwrap();
        row["write"] = json!(false);
        row["channel"] = json!(true);
        row["protected"] = json!(protected);
        e.command(&cmd);
        if !protected {
            reply(&mut e, "getMessage", m);
            reply(&mut e, "getUser", bot());
            reply(&mut e, "getChat", direct(55));
            reply(&mut e, "getUser", user(55));
            allow_recipient(&mut e, 55);
            assert_eq!(event(&mut e, "review")["target"], 55);
        }
        no_request(&e);
        let mut current = cmd.clone();
        current["target"] = json!(77);
        current["targetTitle"] = json!("Чат 77");
        e.command(&current);
        no_request(&e);
        e.command(&prepare(&e));
        no_request(&e);
    }
}

fn chosen_chat(chat: V) -> Engine {
    let mut e = room();
    let (mut cmd, mut m) = switch_source(&mut e, true);
    m["reply_markup"]["rows"][0][0]["type"]["target_chat"]["types"] =
        json!({"@type":"targetChatTypes","allow_group_chats":true,"allow_channel_chats":true});
    post(&mut e, m);
    cmd["source"]["button"] = e.history.rows[&42]["inlineKeyboard"][0][0].clone();
    let mut dest = e.chats[&77].clone();
    dest["title"] = json!("Чат 55");
    dest["user"] = json!(0);
    dest["supergroup"] = json!(42);
    e.chats.insert(55, dest);
    e.command(&cmd);
    reply(&mut e, "getMessage", {
        let mut m = msg(77, 42);
        m["sender_id"] = json!({"@type":"messageSenderUser","user_id":28});
        m["via_bot_user_id"] = json!(91);
        m["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
            {"text":"Find","type":{"@type":"inlineKeyboardButtonTypeSwitchInline","query":"new",
            "target_chat":{"@type":"targetChatChosen","types":{"@type":"targetChatTypes","allow_group_chats":true,"allow_channel_chats":true}}}}
        ]]});
        m
    });
    reply(&mut e, "getUser", bot());
    reply(&mut e, "getChat", chat);
    e
}

fn chosen_group_chat(channel: bool, permissions: V) -> V {
    json!({"@type":"chat","id":55,"title":"Чат 55","view_as_topics":false,
        "type":{"@type":"chatTypeSupergroup","supergroup_id":42,"is_channel":channel},
        "permissions":permissions})
}

fn chosen_forum() -> Engine {
    chosen_chat(chosen_group_chat(false, rights()))
}

#[test]
fn chosen_forum_requires_an_explicit_open_topic_before_query() {
    let mut e = chosen_forum();
    reply(
        &mut e,
        "getSupergroup",
        json!({"@type":"supergroup","id":42,"is_channel":false,
        "is_forum":true,"status":{"@type":"chatMemberStatusMember"}}),
    );
    let req = reply(
        &mut e,
        "getForumTopics",
        json!({"@type":"forumTopics","topics":[
            {"@type":"forumTopic","info":{"chat_id":55,"forum_topic_id":2,"name":"Open","is_closed":false,"is_hidden":false}},
            {"@type":"forumTopic","info":{"chat_id":55,"forum_topic_id":3,"name":"Closed","is_closed":true,"is_hidden":false}}
        ]}),
    );
    assert_eq!(req["chat_id"], 55);
    let topics = event(&mut e, "topics");
    assert_eq!(array(&topics["topics"]).len(), 1);
    query(&mut e);
    no_request(&e);
    e.command(&json!({"cmd":"botInlineTopic","session":7,"topic":2,"page":1}));
    reply(
        &mut e,
        "getForumTopic",
        json!({"@type":"forumTopic","info":{
        "chat_id":55,"forum_topic_id":2,"name":"Open","is_closed":false,"is_hidden":false}}),
    );
    let review = event(&mut e, "review");
    assert_eq!(review["destinationTopic"], 2);
    assert_eq!(review["destinationTopicName"], "Open");
    query(&mut e);
    assert_eq!(take(&mut e, "getInlineQueryResults")["chat_id"], 55);
}

#[test]
fn chosen_forum_pages_reject_stale_choices_and_changed_topics() {
    let mut e = chosen_forum();
    reply(
        &mut e,
        "getSupergroup",
        json!({"@type":"supergroup","id":42,"is_channel":false,
        "is_forum":true,"status":{"@type":"chatMemberStatusMember"}}),
    );
    reply(
        &mut e,
        "getForumTopics",
        json!({"@type":"forumTopics","topics":[
        {"@type":"forumTopic","info":{"chat_id":55,"forum_topic_id":2,"name":"First","is_closed":false,"is_hidden":false}}
    ],"next_offset_date":4,"next_offset_message_id":5,"next_offset_forum_topic_id":6}),
    );
    event(&mut e, "topics");
    e.command(&json!({"cmd":"botInlineMoreTopics","session":7,"page":1}));
    let req = reply(
        &mut e,
        "getForumTopics",
        json!({"@type":"forumTopics","topics":[
            {"@type":"forumTopic","info":{"chat_id":55,"forum_topic_id":8,"name":"Second","is_closed":false,"is_hidden":false}}
        ]}),
    );
    assert_eq!(req["offset_forum_topic_id"], 6);
    event(&mut e, "topics");
    e.command(&json!({"cmd":"botInlineTopic","session":7,"page":1,"topic":2}));
    no_request(&e);
    e.command(&json!({"cmd":"botInlineTopic","session":7,"page":2,"topic":8}));
    reply(
        &mut e,
        "getForumTopic",
        json!({"@type":"forumTopic","info":{
        "chat_id":55,"forum_topic_id":8,"name":"Renamed","is_closed":false,"is_hidden":false}}),
    );
    event(&mut e, "error");
    query(&mut e);
    no_request(&e);
}

#[test]
fn chosen_forum_sends_only_to_the_confirmed_unchanged_topic() {
    for changed in 0..4 {
        let mut e = chosen_forum();
        reply(
            &mut e,
            "getSupergroup",
            json!({"@type":"supergroup","id":42,"is_channel":false,
            "is_forum":true,"status":{"@type":"chatMemberStatusMember"}}),
        );
        reply(
            &mut e,
            "getForumTopics",
            json!({"@type":"forumTopics","topics":[
                {"@type":"forumTopic","info":{"chat_id":55,"forum_topic_id":2,"name":"Open","is_closed":false,"is_hidden":false}}
            ]}),
        );
        event(&mut e, "topics");
        e.command(&json!({"cmd":"botInlineTopic","session":7,"page":1,"topic":2}));
        let topic = json!({"@type":"forumTopic","info":{"chat_id":55,"forum_topic_id":2,
            "name":"Open","is_closed":false,"is_hidden":false}});
        reply(&mut e, "getForumTopic", topic.clone());
        event(&mut e, "review");
        query(&mut e);
        reply(&mut e, "getInlineQueryResults", page("12", ""));
        event(&mut e, "results");
        send(&mut e, 1);
        reply(&mut e, "getMessage", {
            let mut m = msg(77, 42);
            m["sender_id"] = json!({"@type":"messageSenderUser","user_id":28});
            m["via_bot_user_id"] = json!(91);
            m["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
                {"text":"Find","type":{"@type":"inlineKeyboardButtonTypeSwitchInline","query":"new",
                "target_chat":{"@type":"targetChatChosen","types":{"@type":"targetChatTypes","allow_group_chats":true,"allow_channel_chats":true}}}}
            ]]});
            m
        });
        reply(&mut e, "getUser", bot());
        reply(
            &mut e,
            "getSupergroup",
            json!({"@type":"supergroup","id":42,"is_channel":false,
            "is_forum":true,"status":{"@type":"chatMemberStatusMember"}}),
        );
        reply(
            &mut e,
            "getChat",
            json!({"@type":"chat","id":55,"title":"Чат 55","view_as_topics":false,
            "type":{"@type":"chatTypeSupergroup","supergroup_id":42,"is_channel":false},"permissions":rights()}),
        );
        let mut final_topic = topic;
        match changed {
            0 => final_topic["info"]["name"] = json!("Renamed"),
            1 => final_topic["info"]["is_closed"] = json!(true),
            2 => final_topic["draft_message"] = json!({"@type":"draftMessage"}),
            _ => {}
        }
        reply(&mut e, "getForumTopic", final_topic);
        if changed == 3 {
            let req = take(&mut e, "sendInlineQueryResultMessage");
            assert_eq!(req["chat_id"], 55);
            assert_eq!(
                req["topic_id"],
                json!({"@type":"messageTopicForum","forum_topic_id":2})
            );
        } else {
            event(&mut e, "error");
        }
        no_request(&e);
    }
}

#[test]
fn chosen_forum_rejects_restricted_members_without_inline_permission_before_review() {
    let mut e = chosen_forum();
    reply(
        &mut e,
        "getSupergroup",
        json!({"@type":"supergroup","id":42,"is_channel":false,"is_forum":true,
            "status":{"@type":"chatMemberStatusRestricted","is_member":true,
                "permissions":{"can_send_basic_messages":true,"can_send_other_messages":false}}}),
    );
    event(&mut e, "error");
    query(&mut e);
    no_request(&e);
}

#[test]
fn chosen_groups_require_inline_permission_before_review_without_requiring_text() {
    for basic in [true, false] {
        for allowed in [true, false] {
            let permissions = json!({"can_send_basic_messages":false,
                "can_send_other_messages":allowed,"can_send_photos":true});
            let mut chat = chosen_group_chat(false, permissions);
            if basic {
                chat["type"] = json!({"@type":"chatTypeBasicGroup","basic_group_id":42});
            }
            let mut e = chosen_chat(chat);
            let group = if basic {
                json!({"@type":"basicGroup","id":42,"is_active":true,
                    "status":{"@type":"chatMemberStatusMember"}})
            } else {
                json!({"@type":"supergroup","id":42,"is_channel":false,"is_forum":false,
                    "status":{"@type":"chatMemberStatusMember"}})
            };
            reply(
                &mut e,
                if basic {
                    "getBasicGroup"
                } else {
                    "getSupergroup"
                },
                group,
            );
            event(&mut e, if allowed { "review" } else { "error" });
            query(&mut e);
            if allowed {
                assert_eq!(take(&mut e, "getInlineQueryResults")["chat_id"], 55);
            }
            no_request(&e);
        }
    }
}

#[test]
fn chosen_channels_require_post_rights_and_reject_paid_messages_before_review() {
    for (post_right, paid, allowed) in [(true, 0, true), (false, 0, false), (true, 5, false)] {
        let mut e = chosen_chat(chosen_group_chat(true, rights()));
        reply(
            &mut e,
            "getSupergroup",
            json!({"@type":"supergroup","id":42,
            "is_channel":true,"is_forum":false,"paid_message_star_count":paid,
            "status":{"@type":"chatMemberStatusAdministrator","rights":{"can_post_messages":post_right}}}),
        );
        event(&mut e, if allowed { "review" } else { "error" });
        query(&mut e);
        if allowed {
            assert_eq!(take(&mut e, "getInlineQueryResults")["chat_id"], 55);
        }
        no_request(&e);
    }
}

#[test]
fn permission_and_membership_updates_supersede_late_group_replies() {
    for update in [
        json!({"@type":"updateChatPermissions","chat_id":55,"permissions":{"can_send_basic_messages":true,"can_send_other_messages":false}}),
        json!({"@type":"updateSupergroup","supergroup":{"@type":"supergroup","id":42,"is_channel":false,
            "is_forum":false,"status":{"@type":"chatMemberStatusBanned"}}}),
    ] {
        let mut e = chosen_chat(chosen_group_chat(false, rights()));
        let ticket = take(&mut e, "getSupergroup")["@extra"].clone();
        e.update(&update);
        e.update(
            &json!({"@type":"supergroup","id":42,"is_channel":false,"is_forum":false,
            "status":{"@type":"chatMemberStatusMember"},"@extra":ticket}),
        );
        event(&mut e, "error");
        query(&mut e);
        no_request(&e);
        assert!(!e.flush().iter().any(|v| v["stage"] == "review"));
    }
}

#[test]
fn personal_restrictions_and_paid_recipients_are_checked_before_review() {
    for result in [
        json!({"@type":"canSendMessageToUserResultUserHasPaidMessages","outgoing_paid_message_star_count":4}),
        json!({"@type":"canSendMessageToUserResultUserRestrictsNewChats"}),
        json!({"@type":"canSendMessageToUserResultUserIsDeleted"}),
    ] {
        let mut e = room();
        e.command(&prepare(&e));
        reply(&mut e, "searchPublicChat", direct(91));
        reply(&mut e, "getUser", bot());
        reply(&mut e, "getChat", direct(77));
        reply(&mut e, "getUser", user(77));
        query(&mut e);
        let req = reply(&mut e, "canSendMessageToUser", result);
        assert_eq!(req["only_local"], false);
        event(&mut e, "error");
        query(&mut e);
        no_request(&e);
    }
}

#[test]
fn recipient_updates_and_permission_revocation_cancel_late_responses() {
    let mut e = room();
    e.command(&prepare(&e));
    reply(&mut e, "searchPublicChat", direct(91));
    reply(&mut e, "getUser", bot());
    reply(&mut e, "getChat", direct(77));
    let ticket = take(&mut e, "getUser")["@extra"].clone();
    e.update(&json!({"@type":"updateUser","user":{"@type":"user","id":77,
        "type":{"@type":"userTypeDeleted"}}}));
    event(&mut e, "error");
    let mut stale = user(77);
    stale["@extra"] = ticket;
    e.update(&stale);
    no_request(&e);
    let mut e = room();
    review(&mut e);
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
        "permissions":{"can_send_basic_messages":true,"can_send_other_messages":false}}));
    event(&mut e, "error");
    query(&mut e);
    no_request(&e);
}

#[test]
fn paid_recipient_update_cancels_review_and_ignores_late_results() {
    let mut e = room();
    review(&mut e);
    query(&mut e);
    let ticket = take(&mut e, "getInlineQueryResults")["@extra"].clone();
    e.update(&json!({"@type":"updateUserFullInfo","user_id":77,
        "user_full_info":{"outgoing_paid_message_star_count":4}}));
    event(&mut e, "error");
    let mut response = page("12", "");
    response["@extra"] = ticket;
    e.update(&response);
    assert!(!e.flush().iter().any(|v| v["stage"] == "results"));
    no_request(&e);
}

#[test]
fn a_chosen_forum_that_changes_while_topics_load_cannot_be_searched() {
    let mut e = chosen_forum();
    reply(
        &mut e,
        "getSupergroup",
        json!({"@type":"supergroup","id":42,
        "is_channel":false,"is_forum":true,"status":{"@type":"chatMemberStatusMember"}}),
    );
    let ticket = take(&mut e, "getForumTopics")["@extra"].clone();
    e.update(
        &json!({"@type":"updateSupergroup","supergroup":{"@type":"supergroup",
        "id":42,"is_channel":false,"is_forum":false,"status":{"@type":"chatMemberStatusMember"}}}),
    );
    event(&mut e, "error");
    e.update(&json!({"@type":"forumTopics","topics":[],"@extra":ticket}));
    query(&mut e);
    no_request(&e);
}

#[test]
fn a_new_personal_restriction_invalidates_the_previous_permission_check() {
    let mut e = room();
    review(&mut e);
    let mut restricted = user(77);
    restricted["restricts_new_chats"] = json!(true);
    e.update(&json!({"@type":"updateUser","user":restricted}));
    event(&mut e, "error");
    query(&mut e);
    no_request(&e);
}

#[test]
fn channel_switch_requires_an_identifiable_bot_on_first_render_and_after_edits() {
    for (via, forwarded) in [(0, false), (91, false), (91, true)] {
        let mut e = room();
        let mut m = msg(77, 42);
        m["sender_id"] = json!({"@type":"messageSenderChat","chat_id":77});
        m["via_bot_user_id"] = json!(via);
        if forwarded {
            m["forward_info"] = json!({"@type":"messageForwardInfo"});
        }
        let markup = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
            {"text":"Find","type":{"@type":"inlineKeyboardButtonTypeSwitchInline","query":"q",
                "target_chat":{"@type":"targetChatChosen","types":{"@type":"targetChatTypes","allow_user_chats":true}}}},
            {"text":"Copy","type":{"@type":"inlineKeyboardButtonTypeCopyText","text":"ok"}}
        ]]});
        m["reply_markup"] = markup.clone();
        post(&mut e, m.clone());
        e.flush();
        e.requests.clear();
        let available = via > 0 && !forwarded;
        for edited in [false, true] {
            if edited {
                e.update(
                    &json!({"@type":"updateMessageEdited","chat_id":77,"message_id":42,
                    "edit_date":1,"reply_markup":markup}),
                );
            }
            let buttons = &e.history.rows[&42]["inlineKeyboard"][0];
            assert_eq!(
                buttons[0]["value"].is_string(),
                available,
                "via={via}, forwarded={forwarded}, edited={edited}"
            );
            assert_eq!(buttons[1]["value"], "ok");
        }
        let button = &e.history.rows[&42]["inlineKeyboard"][0][0];
        let command = json!({"cmd":"botInlinePrepare","chat":77,"generation":e.generation,
            "topic":0,"session":7,"target":55,"targetTitle":"Чат 55","query":"q",
            "source":{"id":42,"row":0,"column":0,"button":button}});
        e.command(&command);
        if available {
            reply(&mut e, "getMessage", m);
            assert_eq!(take(&mut e, "getUser")["user_id"], 91);
        }
        no_request(&e);
    }
}

fn current_member(e: &mut Engine) {
    reply(
        e,
        "getSupergroup",
        json!({"@type":"supergroup","id":42,"is_channel":false,
        "is_forum":true,"status":{"@type":"chatMemberStatusMember"}}),
    );
    assert_eq!(
        reply(e, "getForumTopic", current_topic())["forum_topic_id"],
        2
    );
}

fn current_topic() -> V {
    json!({"@type":"forumTopic","info":{"chat_id":77,"forum_topic_id":2,"name":"Topic",
        "is_closed":false,"is_hidden":false}})
}

#[test]
fn current_chat_cannot_disclose_queries_based_on_default_permissions_alone() {
    for case in [
        "basic",
        "channel",
        "supergroup",
        "closed",
        "changed",
        "draft",
        "fee",
        "not_member",
    ] {
        let mut e = if matches!(case, "basic" | "channel") {
            room()
        } else {
            forum()
        };
        let mut chat = group_chat();
        if matches!(case, "basic" | "channel") {
            chat["view_as_topics"] = json!(false);
            let row = e.chats.get_mut(&77).unwrap();
            row["user"] = json!(0);
            row["write"] = json!(true);
            if case == "channel" {
                approved_publisher(&mut e);
                chat["type"]["is_channel"] = json!(true);
            } else {
                row["basic"] = json!(42);
                chat["type"] = json!({"@type":"chatTypeBasicGroup","basic_group_id":42});
            }
        }
        e.command(&prepare(&e));
        reply(&mut e, "searchPublicChat", direct(91));
        reply(&mut e, "getUser", bot());
        reply(&mut e, "getChat", chat);
        assert!(
            !e.events.iter().any(|v| v["stage"] == "review"),
            "early review: {case}"
        );
        let restricted = json!({"@type":"chatMemberStatusRestricted","is_member":true,
            "permissions":{"can_send_basic_messages":true,"can_send_other_messages":false}});
        let mut g = json!({"@type":"supergroup","id":42,"is_channel":case=="channel",
            "is_forum":case!="channel","status":{"@type":"chatMemberStatusMember"}});
        match case {
            "basic" => {
                g = json!({"@type":"basicGroup","id":42,"is_active":true,"status":restricted});
            }
            "channel" => {
                g["status"] = json!({"@type":"chatMemberStatusAdministrator","rights":{"can_post_messages":false}})
            }
            "supergroup" => g["status"] = restricted,
            "fee" => g["paid_message_star_count"] = json!(7),
            "not_member" => g["status"] = json!({"@type":"chatMemberStatusLeft"}),
            _ => {}
        }
        reply(
            &mut e,
            if case == "basic" {
                "getBasicGroup"
            } else {
                "getSupergroup"
            },
            g,
        );
        if matches!(case, "closed" | "changed" | "draft") {
            let mut t = current_topic();
            match case {
                "closed" => t["info"]["is_closed"] = json!(true),
                "changed" => t["info"]["name"] = json!("Changed"),
                _ => t["draft_message"] = json!({"@type":"draftMessage"}),
            }
            reply(&mut e, "getForumTopic", t);
        }
        event(&mut e, "error");
        query(&mut e);
        no_request(&e);
    }
}

fn open_channel(e: &mut Engine) -> V {
    let c = e.chats.get_mut(&77).unwrap();
    c["user"] = json!(0);
    c["write"] = json!(false);
    c["channel"] = json!(true);
    c["supergroup"] = json!(42);
    e.requests.clear();
    open(e, 77);
    e.flush();
    e.requests
        .iter()
        .find(|r| ty(r) == "getSupergroup" && r["supergroup_id"] == 42)
        .expect("current channel membership")["@extra"]
        .clone()
}

fn publisher(allowed: bool) -> V {
    json!({"@type":"supergroup","id":42,"is_channel":true,"is_forum":false,
        "status":{"@type":"chatMemberStatusAdministrator","rights":{"can_post_messages":allowed}}})
}

fn approved_publisher(e: &mut Engine) {
    let mut group = publisher(true);
    group["@extra"] = open_channel(e);
    e.update(&group);
    let events = e.flush();
    let chat = &events.iter().find(|v| v["event"] == "history").unwrap()["chat"];
    assert_eq!(chat["inlinePost"], true);
    assert_eq!(chat["write"], false);
}

#[test]
fn current_topic_preserves_the_group_name_used_for_bot_review() {
    let mut e = forum();
    e.dirty_history = true;
    let history = e
        .flush()
        .into_iter()
        .find(|v| v["event"] == "history")
        .unwrap();
    assert_eq!(history["chat"]["title"], "Topic");
    e.command(&prepare(&e));
    reply(&mut e, "searchPublicChat", direct(91));
    reply(&mut e, "getUser", bot());
    reply(&mut e, "getChat", group_chat());
    current_member(&mut e);
    let review = event(&mut e, "review");
    assert_eq!(history["chat"]["inlineChatTitle"], review["title"]);
    assert_eq!(review["destinationTopicName"], "Topic");
    assert_eq!(review["title"], "Чат 77");
}

#[test]
fn current_channel_accepts_only_live_post_rights_without_enabling_text() {
    let mut e = room();
    approved_publisher(&mut e);
    e.command(&prepare(&e));
    reply(&mut e, "searchPublicChat", direct(91));
    reply(&mut e, "getUser", bot());
    let mut chat = group_chat();
    chat["type"]["is_channel"] = json!(true);
    chat["view_as_topics"] = json!(false);
    reply(&mut e, "getChat", chat);
    reply(&mut e, "getSupergroup", publisher(true));
    assert_eq!(event(&mut e, "review")["targetType"], "channel");
    e.update(&json!({"@type":"updateSupergroup","supergroup":publisher(false)}));
    query(&mut e);
    no_request(&e);
    assert_ne!(e.composer_chat().unwrap()["inlinePost"], true);
}

#[test]
fn a_delayed_grant_cannot_override_newer_channel_rights_or_reopening() {
    for case in ["reopen", "demotion", "paid", "direct", "left", "mismatch"] {
        let mut e = room();
        let tag = open_channel(&mut e);
        let mut response = publisher(true);
        response["@extra"] = tag;
        match case {
            "reopen" => {
                open_channel(&mut e);
            }
            "demotion" => {
                e.update(&json!({"@type":"updateSupergroup","supergroup":publisher(false)}))
            }
            "paid" => response["paid_message_star_count"] = json!(7),
            "direct" => response["is_direct_messages_group"] = json!(true),
            "left" => {
                response["status"] = json!({"@type":"chatMemberStatusCreator","is_member":false})
            }
            _ => response["id"] = json!(43),
        }
        e.update(&response);
        assert_ne!(e.composer_chat().unwrap()["inlinePost"], true, "{case}");
        e.command(&prepare(&e));
        no_request(&e);
    }
}

fn preview_at(e: &mut Engine, index: usize, content: V) -> V {
    e.command(&json!({"cmd":"botInlinePreview","session":7,"page":1,"index":index}));
    let req = take(e, "sendInlineQueryResultMessage");
    assert_eq!(req["options"]["only_preview"], true);
    assert_eq!(req["options"]["paid_message_star_count"], 0);
    assert_eq!(req["hide_via_bot"], false);
    e.update(
        &json!({"@type":"message","chat_id":req["chat_id"],"via_bot_user_id":91,
        "content":content,"@extra":req["@extra"]}),
    );
    event(e, "preview")
}

#[test]
fn card_media_does_not_determine_the_rights_for_the_actual_message() {
    for as_text in [true, false] {
        let mut e = room();
        results(&mut e);
        let index = usize::from(as_text);
        let content = if as_text {
            json!({"@type":"messageText","text":{"text":"Actual message"}})
        } else {
            json!({"@type":"messagePhoto","caption":{"text":"caption"}})
        };
        let preview = preview_at(&mut e, index, content);
        no_request(&e);
        assert_eq!(preview["target"], 77);
        assert_eq!(preview["page"], 1);
        assert_eq!(preview["index"], index);
        let token = preview["token"].as_u64().unwrap();
        assert_ne!(token, 0);
        if as_text {
            assert_eq!(preview["summary"], "Actual message");
        }
        assert!(!preview.to_string().contains("server-"));
        e.command(&json!({"cmd":"botInlineSend","session":7,"page":1,"index":index,"token":token}));
        permission(&mut e);
        let mut destination = direct(77);
        destination["permissions"]["can_send_photos"] = json!(false);
        reply(&mut e, "getChat", destination);
        if as_text {
            let sent = take(&mut e, "sendInlineQueryResultMessage");
            assert_eq!(sent["options"]["only_preview"], false);
            assert_eq!(sent["result_id"], "server-b");
        } else {
            event(&mut e, "error");
        }
        no_request(&e);
    }
}

#[test]
fn preview_must_be_current_match_the_recipient_and_precede_explicit_consent() {
    for case in [
        "bypass",
        "wrong",
        "other_bot",
        "error",
        "closed",
        "cancelled",
        "other_item",
        "old_token",
    ] {
        let mut e = room();
        results(&mut e);
        let mut send = json!({"cmd":"botInlineSend","session":7,"page":1,"index":0,"token":123});
        if case != "bypass" {
            e.command(&json!({"cmd":"botInlinePreview","session":7,"page":1,"index":0}));
            let req = take(&mut e, "sendInlineQueryResultMessage");
            assert_eq!(req["options"]["only_preview"], true);
            let mut answer = msg(77, 0);
            answer["via_bot_user_id"] = json!(91);
            match case {
                "wrong" => answer["chat_id"] = json!(55),
                "other_bot" => answer["via_bot_user_id"] = json!(17),
                "error" => answer = json!({"@type":"error","message":"secret"}),
                "closed" => e.command(&json!({"cmd":"botInlineClose","session":7})),
                _ => {}
            }
            answer["@extra"] = req["@extra"].clone();
            e.update(&answer);
            if matches!(case, "cancelled" | "other_item" | "old_token") {
                let preview = event(&mut e, "preview");
                send["token"] = preview["token"].clone();
                match case {
                    "cancelled" => e.command(&json!({"cmd":"botInlineBack","session":7})),
                    "other_item" => send["index"] = json!(1),
                    _ => send["token"] = json!(n(&preview["token"]) + 1),
                }
            } else {
                assert!(!e.events.iter().any(|ev| ev["stage"] == "preview"));
            }
        }
        e.command(&send);
        no_request(&e);
    }
}

#[test]
fn preview_keeps_long_text_caption_hidden_links_and_the_real_media_thumbnail() {
    for as_text in [true, false] {
        let mut e = room();
        results(&mut e);
        let full = format!("{}\nEND https://example.org/end", "я".repeat(3500));
        let formatted = json!({"@type":"formattedText","text":full,"entities":[
            {"offset":0,"length":4,"type":{"@type":"textEntityTypeTextUrl","url":"https://example.org/actual"}}]});
        let msg = if as_text {
            json!({"@type":"messageText","text":formatted})
        } else {
            json!({"@type":"messagePhoto","photo":{"minithumbnail":{"data":"AQ=="},"sizes":[
                {"photo":{"local":{"path":"SECRET_FILE"}}}]},"caption":formatted})
        };
        let event = preview_at(&mut e, 1, msg);
        let summary = s(&event["summary"]);
        assert!(summary.contains(&full));
        assert!(summary.contains("https://example.org/actual"));
        assert!(!event.to_string().contains("SECRET_FILE"));
        assert_eq!(event["media"], !as_text);
        assert_eq!(s(&event["thumb"]), if as_text { "" } else { "AQ==" });
        no_request(&e);
    }
}

#[test]
fn a_spoiler_is_flagged_for_explicit_reveal_before_confirmation() {
    let mut e = room();
    results(&mut e);
    let note = "Also review this line";
    let p = preview_at(
        &mut e,
        0,
        json!({"@type":"messageText","text":{"text":note,
        "entities":[{"offset":0,"length":4,"type":{"@type":"textEntityTypeSpoiler"}}]}}),
    );
    assert_eq!(p["spoiler"], true);
    assert_eq!(p["summary"], note);
    no_request(&e);
}

#[test]
fn preview_identifies_the_actual_contact_and_the_meeting_point() {
    let mut e = room();
    results(&mut e);
    let contact = preview_at(
        &mut e,
        0,
        json!({"@type":"messageContact","contact":{
        "first_name":"Ada","last_name":"Lovelace","phone_number":"123456789","vcard":"BEGIN:VCARD"}}),
    );
    assert!(s(&contact["summary"]).contains("Ada Lovelace"));
    assert!(s(&contact["summary"]).contains("123456789"));
    assert!(s(&contact["summary"]).contains("BEGIN:VCARD"));
    e.command(&json!({"cmd":"botInlineBack","session":7}));
    let place = preview_at(
        &mut e,
        1,
        json!({"@type":"messageVenue","venue":{
        "title":"Park","address":"Meeting point","location":{"latitude":53.2,"longitude":44.1}}}),
    );
    for expected in ["Park", "Meeting point", "53.2", "44.1"] {
        assert!(s(&place["summary"]).contains(expected));
    }
    assert_ne!(place["token"], contact["token"]);
    no_request(&e);
}
