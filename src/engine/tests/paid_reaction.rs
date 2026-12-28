use super::*;
const ROOM: i64 = -1000000000042;
const POST: i64 = 72456683683840;
const ME: i64 = 44;
const ALIAS: i64 = -1000000000064;

fn room() -> Engine {
    let mut e = Engine {
        auth: "Ready".into(),
        foreground: true,
        me: ME,
        chat: ROOM,
        generation: 7,
        ..Engine::default()
    };
    e.chats.insert(
        ROOM,
        json!({"id":ROOM,"channel":true,"title":"News","supergroup":42,"write":false}),
    );
    e.chats.insert(
        ALIAS,
        json!({"id":ALIAS,"channel":true,"title":"Alias","supergroup":64,"write":true}),
    );
    e.users.insert(ME, "Me".to_owned());
    e.history.rows.insert(
        POST,
        json!({"id":POST,"text":"News item","date":1700000000}),
    );
    e
}

fn prepare(session: i64) -> V {
    json!({"cmd":"paidReactionPrepare","session":session,"owner":ME,"chat":ROOM,"generation":7,"id":POST})
}

fn message(stars: i64) -> V {
    json!({"@type":"message","chat_id":ROOM,"id":POST,"is_channel_post":true,"date":1700000000,
        "edit_date":0,"can_be_saved":true,"sender_id":{"@type":"messageSenderChat","chat_id":ROOM},
        "content":{"@type":"messageText","text":{"@type":"formattedText","text":"News item"}},
        "interaction_info":{"@type":"messageInteractionInfo","reactions":{"@type":"messageReactions",
        "paid_reactors":if stars==0{json!([])}else{json!([{"@type":"paidReactor","sender_id":
        {"@type":"messageSenderUser","user_id":ME},"is_me":true,"is_anonymous":true,"star_count":stars}])}}}})
}

fn available() -> V {
    json!({"@type":"availableReactions","top_reactions":[{"@type":"availableReaction",
        "type":{"@type":"reactionTypePaid"},"needs_premium":false}]})
}
fn balance(n: i64) -> V {
    json!({"@type":"starTransactions","star_amount":{"@type":"starAmount","star_count":n,"nanostar_count":1234},"transactions":[]})
}
fn senders() -> V {
    json!({"@type":"messageSenders","total_count":2,"senders":[
        {"@type":"messageSenderUser","user_id":ME},{"@type":"messageSenderChat","chat_id":ALIAS}]})
}
fn take(e: &mut Engine, method: &str) -> V {
    let i = e
        .requests
        .iter()
        .position(|v| ty(v) == method)
        .unwrap_or_else(|| panic!("no {method} in {:?}", e.requests));
    e.requests.remove(i)
}
fn answer(e: &mut Engine, method: &str, mut u: V) -> V {
    let r = take(e, method);
    u["@extra"] = r["@extra"].clone();
    e.update(&u);
    r
}
fn event(e: &mut Engine, stage: &str) -> V {
    let i = e
        .events
        .iter()
        .position(|v| v["event"] == "paidReaction")
        .unwrap_or_else(|| panic!("expected {stage} in {:?}", e.events));
    let v = e.events.remove(i);
    assert_eq!(v["stage"], stage, "{v}");
    assert_eq!(v["owner"], ME);
    assert_eq!(v["session"], 1);
    assert_eq!(v["chat"], ROOM);
    assert_eq!(v["id"], POST);
    assert_eq!(v["generation"], 7);
    v
}

fn no_charge(e: &Engine) {
    assert!(
        e.requests.iter().all(|v| !matches!(
            ty(v),
            "addPendingPaidMessageReaction"
                | "commitPendingPaidMessageReactions"
                | "addMessageReaction"
        )),
        "{:?}",
        e.requests
    );
}

#[test]
fn preparing_a_paid_reaction_checks_the_visible_post_before_asking_for_an_amount() {
    let mut e = room();
    e.command(&prepare(1));
    let first = take(&mut e, "getMessage");
    assert_eq!(first["chat_id"], ROOM);
    assert_eq!(first["message_id"], POST);
    assert!(!first["@extra"].to_string().contains("News"));
    no_charge(&e);
}

fn max_option() -> V {
    json!({"@type":"optionValueInteger","value":"500"})
}

fn details(e: &mut Engine, stars: i64) {
    details_for(e, stars, message(7));
}

fn details_for(e: &mut Engine, stars: i64, post: V) {
    let req = answer(e, "getMessage", post);
    assert_eq!(req["chat_id"], ROOM);
    assert_eq!(req["message_id"], POST);
    let req = answer(e, "getMessageAvailableReactions", available());
    assert_eq!(req["chat_id"], ROOM);
    assert_eq!(req["message_id"], POST);
    assert_eq!(req["row_size"], 8);
    assert_eq!(
        answer(e, "getOption", max_option())["name"],
        "paid_reaction_star_count_max"
    );
    let mut wallet = balance(stars);
    wallet["transactions"] = json!([{"id":"PRIVATE_TRANSACTION","is_refund":false}]);
    let req = answer(e, "getStarTransactions", wallet);
    assert_eq!(
        req["owner_id"],
        json!({"@type":"messageSenderUser","user_id":ME})
    );
    assert_eq!((n(&req["limit"]), s(&req["offset"])), (1, ""));
    assert_eq!(
        answer(e, "getChatAvailablePaidMessageReactionSenders", senders())["chat_id"],
        ROOM
    );
}

fn options(e: &mut Engine) -> V {
    e.command(&prepare(1));
    details(e, 58);
    event(e, "options")
}

#[test]
fn the_quote_includes_the_exact_wallet_limit_and_sender_choices_but_no_transactions() {
    let mut e = room();
    let data = options(&mut e);
    assert_eq!(data["title"], "News");
    assert_eq!(data["post"], "News item");
    assert_eq!(data["max"], 500);
    assert_eq!(data["stars"], 58);
    assert_eq!(data["nanos"], 1234);
    let choices = array(&data["senders"]);
    assert_eq!(choices.len(), 3);
    assert!(choices
        .iter()
        .any(|v| v["id"] == 0 && !s(&v["name"]).is_empty()));
    assert!(choices.iter().any(|v| v["id"] == ME && v["name"] == "Me"));
    assert!(choices
        .iter()
        .any(|v| v["id"] == ALIAS && v["name"] == "Alias"));
    assert!(!data.to_string().contains("PRIVATE_TRANSACTION"));
    assert!(data["token"].is_null());
    no_charge(&e);
}

#[test]
fn only_a_real_current_available_channel_post_can_reach_an_amount_dialog() {
    for case in [
        "deleted",
        "wrong_chat",
        "changed",
        "not_post",
        "unsent",
        "paid_media",
        "unsupported",
        "paid_missing",
        "premium",
        "tags",
        "blocked",
        "bad_max",
        "bad_balance",
        "no_self",
    ] {
        let mut e = room();
        e.command(&prepare(1));
        let mut m = message(7);
        let mut choices = available();
        let mut max = max_option();
        let mut wallet = balance(58);
        let mut ids = senders();
        match case {
            "deleted" => m = json!({"@type":"error","message":"secret error"}),
            "wrong_chat" => m["chat_id"] = json!(-100),
            "changed" => m["edit_date"] = json!(1700000001),
            "not_post" => m["is_channel_post"] = json!(false),
            "unsent" => m["sending_state"] = json!({"@type":"messageSendingStatePending"}),
            "paid_media" => m["content"] = json!({"@type":"messagePaidMedia"}),
            "unsupported" => m["content"] = json!({"@type":"messageUnsupported"}),
            "paid_missing" => choices["top_reactions"] = json!([]),
            "premium" => choices["top_reactions"][0]["needs_premium"] = json!(true),
            "tags" => choices["are_tags"] = json!(true),
            "blocked" => {
                choices["unavailability_reason"] =
                    json!({"@type":"reactionUnavailabilityReasonAnonymousAdministrator"})
            }
            "bad_max" => max["value"] = json!("0"),
            "bad_balance" => wallet["star_amount"]["nanostar_count"] = json!(1000000000),
            "no_self" => ids["senders"][0]["user_id"] = json!(22),
            _ => unreachable!(),
        }
        for (method, value) in [
            ("getMessage", m),
            ("getMessageAvailableReactions", choices),
            ("getOption", max),
            ("getStarTransactions", wallet),
            ("getChatAvailablePaidMessageReactionSenders", ids),
        ] {
            if e.requests.iter().any(|r| ty(r) == method) {
                answer(&mut e, method, value);
            }
        }
        let error = event(&mut e, "error");
        assert!(!error.to_string().contains("secret error"));
        assert!(!s(&error["text"]).is_empty());
        no_charge(&e);
    }
}

fn review_command(count: V, sender: V) -> V {
    json!({"cmd":"paidReactionReview","session":1,"count":count,"sender":sender})
}

fn confirm(e: &mut Engine, sender: i64) -> V {
    let base = options(e);
    e.command(&review_command(json!(10), json!(sender)));
    let review = event(e, "review");
    for key in ["title", "post", "stars", "nanos", "max", "senders"] {
        assert_eq!(review[key], base[key], "{key}");
    }
    assert_eq!(review["sender"], sender);
    assert_eq!(review["count"], 10);
    assert!(review["token"].as_u64().unwrap() > 0);
    no_charge(e);
    json!({"cmd":"paidReactionPay","session":1,"count":10,"sender":sender,"token":review["token"]})
}

#[test]
fn no_default_amount_or_identity_or_charge_by_pretending_to_have_reviewed() {
    let mut e = room();
    options(&mut e);
    e.command(&json!({"cmd":"paidReactionPay","session":1,"count":1,"sender":0,"token":1}));
    no_charge(&e);
    assert!(e.requests.is_empty());
    for (count, sender) in [
        (V::Null, json!(0)),
        (json!(0), json!(ME)),
        (json!(-1), json!(ME)),
        (json!(1.0), json!(0)),
        (json!("7"), json!(0)),
        (json!(59), json!(ME)),
        (json!(1), json!(-9)),
        (json!(7), json!(42)),
        (json!(3), json!("0")),
        (json!(3), V::Null),
    ] {
        let mut e = room();
        options(&mut e);
        e.command(&review_command(count, sender));
        event(&mut e, "error");
        no_charge(&e);
    }
    let mut e = room();
    e.command(&prepare(1));
    details(&mut e, 1000);
    event(&mut e, "options");
    e.command(&review_command(json!(501), json!(ME)));
    event(&mut e, "error");
    no_charge(&e);
}

#[test]
fn confirmation_binds_the_exact_sender_count_scope_and_token_once() {
    for change in [
        "sender", "count", "token", "owner", "title", "gone", "account", "session", "reuse",
        "pause",
    ] {
        let mut e = room();
        let original = confirm(&mut e, ALIAS);
        let mut cmd = original.clone();
        match change {
            "sender" => cmd["sender"] = json!(ME),
            "count" => cmd["count"] = json!(1),
            "token" => cmd["token"] = json!(0),
            "owner" => e.me += 1,
            "title" => e.chats.get_mut(&ROOM).unwrap()["title"] = json!("Another"),
            "gone" => {
                e.history.rows.clear();
            }
            "account" => e.generation += 1,
            "session" => cmd["session"] = json!(3),
            "reuse" => e.command(&json!({"cmd":"paidReactionCancel","session":1})),
            _ => e.foreground = false,
        }
        e.command(&cmd);
        if matches!(change, "count" | "sender" | "token" | "reuse") {
            e.command(&original);
        }
        assert!(e.requests.is_empty(), "{change} {:?}", e.requests);
        no_charge(&e);
    }
}

#[test]
fn after_consent_recheck_the_available_reaction_balance_sender_and_existing_stars() {
    for change in [
        "available",
        "previous",
        "post",
        "limit",
        "balance",
        "alias",
        "alias_name",
        "newer_wallet",
        "deleted",
        "edit",
    ] {
        let mut e = room();
        let pay = confirm(&mut e, ALIAS);
        e.command(&pay);
        e.command(&pay);
        assert_eq!(e.requests.len(), 1);
        let mut post = message(7);
        let mut offers = available();
        let mut limit = max_option();
        let mut money = balance(58);
        let mut channels = senders();
        match change{
            "available"=>offers["top_reactions"]=json!([]),
            "previous"=>post=message(8),
            "post"=>post["content"]["text"]["text"]=json!("Changed"),
            "limit"=>limit["value"]=json!(9),
            "balance"=>money=balance(6),
            "alias"=>channels["senders"]=json!([{"@type":"messageSenderUser","user_id":ME}]),
            "alias_name"=>e.chats.get_mut(&ALIAS).unwrap()["title"]=json!("Changed"),
            "newer_wallet"=>e.update(&json!({"@type":"updateOwnedStarCount","star_amount":balance(7)["star_amount"]})),
            "deleted"=>e.update(&json!({"@type":"updateDeleteMessages","chat_id":ROOM,"message_ids":[POST],"is_permanent":true})),
            _=>e.update(&json!({"@type":"updateMessageEdited","chat_id":ROOM,"message_id":POST,"edit_date":1700000003})),
        }
        for (ty_name, item) in [
            ("getMessage", post),
            ("getMessageAvailableReactions", offers),
            ("getOption", limit),
            ("getStarTransactions", money),
            ("getChatAvailablePaidMessageReactionSenders", channels),
        ] {
            if e.requests.iter().any(|r| ty(r) == ty_name) {
                answer(&mut e, ty_name, item);
            }
        }
        e.command(&pay);
        no_charge(&e);
        assert!(!e.events.iter().any(|v| v["stage"] == "sent"));
    }
}

fn after_consent(e: &mut Engine, sender: i64) -> V {
    let pay = confirm(e, sender);
    e.command(&pay);
    details(e, 58);
    pay
}

fn receipt(count: i64, sender: i64) -> V {
    let mut m = message(count);
    let reactor = &mut m["interaction_info"]["reactions"]["paid_reactors"][0];
    reactor["is_anonymous"] = json!(sender == 0);
    if sender < 0 {
        reactor["sender_id"] = json!({"@type":"messageSenderChat","chat_id":sender});
    }
    m
}

fn ok() -> V {
    json!({"@type":"ok"})
}

fn approve_pending(e: &mut Engine, sender: i64) {
    let add = answer(e, "addPendingPaidMessageReaction", ok());
    assert_eq!(add["chat_id"], ROOM);
    assert_eq!(add["message_id"], POST);
    assert_eq!(add["star_count"], 10);
    let kind = if sender == 0 {
        json!({"@type":"paidReactionTypeAnonymous"})
    } else if sender == ME {
        json!({"@type":"paidReactionTypeRegular"})
    } else {
        json!({"@type":"paidReactionTypeChat","chat_id":sender})
    };
    assert_eq!(add["type"], kind);
    no_charge(e);
    answer(e, "getMessage", receipt(17, sender));
}

#[test]
fn pay_once_only_after_the_post_limit_balance_and_sender_are_checked_again() {
    for sender in [ME, ALIAS, 0] {
        let mut e = room();
        let pay = after_consent(&mut e, sender);
        e.command(&pay);
        e.update(&json!({"@type":"updateOwnedStarCount","star_amount":balance(48)["star_amount"]}));
        approve_pending(&mut e, sender);
        e.command(&pay);
        let commit = answer(&mut e, "commitPendingPaidMessageReactions", ok());
        assert_eq!(commit["chat_id"], ROOM);
        assert_eq!(commit["message_id"], POST);
        assert!(!e.events.iter().any(|ev| ev["stage"] == "sent"));
        e.command(&pay);
        answer(&mut e, "getMessage", receipt(17, sender));
        event(&mut e, "sent");
        e.command(&pay);
        e.command(&prepare(1));
        assert!(e.requests.is_empty());
    }
}

#[test]
fn a_mismatched_pending_amount_or_identity_is_removed_without_committing() {
    for unexpected in [
        message(7),
        receipt(17, ME),
        receipt(18, ALIAS),
        json!({"@type":"error","code":400,"message":"secret"}),
    ] {
        let mut e = room();
        let pay = after_consent(&mut e, ALIAS);
        answer(&mut e, "addPendingPaidMessageReaction", ok());
        answer(&mut e, "getMessage", unexpected);
        let remove = answer(&mut e, "removePendingPaidMessageReactions", ok());
        assert_eq!(remove["chat_id"], ROOM);
        assert_eq!(remove["message_id"], POST);
        event(&mut e, "error");
        e.command(&pay);
        no_charge(&e);
    }
}

#[test]
fn cancellation_during_add_awaits_a_late_ok_then_removes_only_its_own_pending_amount() {
    for case in ["cancel", "leave", "edited", "hidden", "after_add", "paused"] {
        let mut e = room();
        let pay = after_consent(&mut e, 0);
        if case == "after_add" {
            answer(&mut e, "addPendingPaidMessageReaction", ok());
        }
        match case {
            "leave" => e.leave(),
            "edited" => {
                e.update(&json!({"@type":"updateMessageEdited","chat_id":ROOM,"message_id":POST}))
            }
            "hidden" => e.update(
                &json!({"@type":"updateDeleteMessages","chat_id":ROOM,"message_ids":[POST]}),
            ),
            "paused" => e.command(&json!({"cmd":"foreground","active":false})),
            _ => e.command(&json!({"cmd":"paidReactionCancel","session":1})),
        }
        e.command(&prepare(2));
        if case != "after_add" {
            assert!(!e
                .requests
                .iter()
                .any(|r| ty(r) == "removePendingPaidMessageReactions"));
            answer(&mut e, "addPendingPaidMessageReaction", ok());
        } else {
            answer(&mut e, "getMessage", receipt(17, 0));
        }
        e.command(&pay);
        let remove = answer(&mut e, "removePendingPaidMessageReactions", ok());
        assert_eq!(remove["message_id"], POST);
        no_charge(&e);
        assert!(!e.requests.iter().any(|r| ty(r) == "getMessage"));
    }
}

#[test]
fn confirmed_or_ambiguous_payments_are_never_retried_or_recalled() {
    for case in [
        "error",
        "silent_drop",
        "bad_receipt",
        "cancelled",
        "failed_add",
        "late_error",
    ] {
        let mut e = room();
        let pay = after_consent(&mut e, 0);
        let error = json!({"@type":"error","message":"secret receipt error"});
        if matches!(case, "failed_add" | "late_error") {
            if case == "late_error" {
                e.command(&json!({"cmd":"paidReactionCancel","session":1}));
            }
            answer(&mut e, "addPendingPaidMessageReaction", error);
            if case == "failed_add" {
                event(&mut e, "error");
            }
        } else {
            approve_pending(&mut e, 0);
            if case == "cancelled" {
                e.command(&json!({"cmd":"paidReactionCancel","session":1}));
            }
            if case == "error" {
                answer(&mut e, "commitPendingPaidMessageReactions", error);
            } else {
                answer(&mut e, "commitPendingPaidMessageReactions", ok());
                if case != "cancelled" {
                    answer(
                        &mut e,
                        "getMessage",
                        if case == "silent_drop" {
                            message(7)
                        } else {
                            receipt(17, ALIAS)
                        },
                    );
                }
            }
            if case != "cancelled" {
                event(&mut e, "unknown");
            }
        }
        e.command(&pay);
        assert!(e.requests.is_empty(), "{case} {:?}", e.requests);
        assert!(e
            .events
            .iter()
            .all(|v| !v.to_string().contains("secret receipt error") && v["stage"] != "sent"));
    }
}

#[test]
fn reservations_never_cross_accounts_even_during_cleanup() {
    for stage in ["choose", "adding", "pending"] {
        let mut e = room();
        if stage == "choose" {
            options(&mut e);
        } else {
            after_consent(&mut e, ALIAS);
        }
        if stage == "pending" {
            answer(&mut e, "addPendingPaidMessageReaction", ok());
        }
        e.me += 1;
        e.flush();
        if stage == "adding" {
            answer(&mut e, "addPendingPaidMessageReaction", ok());
        }
        if stage == "pending" {
            answer(&mut e, "getMessage", receipt(17, ALIAS));
        }
        assert!(!e
            .requests
            .iter()
            .any(|r| ty(r) == "removePendingPaidMessageReactions"));
        no_charge(&e);
    }
}

#[test]
fn a_failed_reservation_cleanup_prevents_charging_an_aggregate_on_the_next_try() {
    let mut e = room();
    after_consent(&mut e, ME);
    answer(&mut e, "addPendingPaidMessageReaction", ok());
    answer(&mut e, "getMessage", receipt(27, ME));
    answer(
        &mut e,
        "removePendingPaidMessageReactions",
        json!({"@type":"error","message":"secret"}),
    );
    event(&mut e, "unknown");
    e.command(&prepare(2));
    assert!(e.requests.is_empty());
    assert!(e
        .events
        .iter()
        .any(|v| v["session"] == 2 && v["stage"] == "error"));
}

#[test]
fn normal_and_quick_reactions_cannot_charge_stars() {
    let mut e = room();
    for cmd in ["reaction", "quickReaction"] {
        e.command(&json!({"cmd":cmd,"chat":ROOM,"generation":7,"id":POST,"reaction":{"@type":"reactionTypePaid"}}));
    }
    assert!(e.requests.is_empty());
}

#[test]
fn a_protected_channel_never_copies_the_post_text_to_a_payment_quote() {
    let mut e = room();
    e.chats.get_mut(&ROOM).unwrap()["protected"] = json!(true);
    let options = options(&mut e);
    assert_eq!(options["post"], "");
    assert!(!options.to_string().contains("News item"));
    no_charge(&e);
}

#[test]
fn timed_out_checks_do_not_authorize_late_confirmations_or_commit_an_unverified_add() {
    for phase in [
        "prepare", "review", "recheck", "adding", "pending", "commit",
    ] {
        let mut e = room();
        if phase == "prepare" {
            e.command(&prepare(1));
            e.paid_reactions.elapse(31);
            answer(&mut e, "getMessage", message(7));
            assert!(e.requests.is_empty());
            continue;
        }
        let pay = confirm(&mut e, ME);
        if phase == "review" {
            e.paid_reactions.elapse(91);
            e.command(&pay);
            assert!(e.requests.is_empty());
            continue;
        }
        e.command(&pay);
        if phase == "recheck" {
            e.paid_reactions.elapse(31);
            answer(&mut e, "getMessage", message(7));
            assert!(e.requests.is_empty());
            continue;
        }
        details(&mut e, 58);
        if phase == "commit" {
            approve_pending(&mut e, ME);
        } else if phase == "pending" {
            answer(&mut e, "addPendingPaidMessageReaction", ok());
        }
        e.paid_reactions.elapse(61);
        let expired = e.flush();
        assert!(!expired.iter().any(|v| v["stage"] == "sent"));
        match phase {
            "adding" => {
                answer(&mut e, "addPendingPaidMessageReaction", ok());
            }
            "pending" => {
                answer(&mut e, "getMessage", receipt(17, ME));
            }
            _ => {
                assert!(expired.iter().any(|v| v["stage"] == "unknown"));
                answer(&mut e, "commitPendingPaidMessageReactions", ok());
            }
        }
        if phase != "commit" {
            answer(&mut e, "removePendingPaidMessageReactions", ok());
        }
        e.command(&pay);
        assert!(e.requests.is_empty());
    }
}

#[test]
fn role_and_visibility_changes_after_review_require_starting_again() {
    for change in [
        json!({"@type":"updateChatAvailableReactions","chat_id":ROOM}),
        json!({"@type":"updateChatHasProtectedContent","chat_id":ROOM,"has_protected_content":true}),
        json!({"@type":"updateMessageInteractionInfo","chat_id":ROOM,"message_id":POST,
            "interaction_info":receipt(7,ME)["interaction_info"]}),
        json!({"@type":"updateChatTitle","chat_id":ALIAS,"title":"Other"}),
    ] {
        let mut e = room();
        let pay = confirm(&mut e, ALIAS);
        e.update(&change);
        e.command(&pay);
        event(&mut e, "error");
        no_charge(&e);
        assert!(e.requests.is_empty());
    }
}

#[test]
fn an_uncertain_commit_cannot_be_charged_again_in_a_fresh_dialog() {
    for stage in ["error", "receipt", "paused"] {
        let mut e = room();
        after_consent(&mut e, 0);
        approve_pending(&mut e, 0);
        if stage == "paused" {
            e.command(&json!({"cmd":"paidReactionCancel","session":1}));
        }
        answer(
            &mut e,
            "commitPendingPaidMessageReactions",
            if stage == "error" {
                json!({"@type":"error","code":400})
            } else {
                ok()
            },
        );
        if stage == "receipt" {
            answer(&mut e, "getMessage", message(7));
        }
        e.command(&prepare(2));
        assert!(e.requests.is_empty(), "{stage}: {:?}", e.requests);
        assert!(e
            .events
            .iter()
            .any(|v| v["session"] == 2 && v["stage"] == "error"));
    }
}

#[test]
fn the_local_tdlib_counters_must_fit_the_post_and_the_reactor_even_for_int53_amounts() {
    for (mine, remaining) in [(true, 9), (false, 9), (false, 10)] {
        let mut e = room();
        let used = i64::from(i32::MAX) - remaining;
        let mut post = message(if mine { used } else { 7 });
        if !mine {
            post["interaction_info"]["reactions"]["reactions"] = json!([{
                "@type":"messageReaction","type":{"@type":"reactionTypePaid"},"total_count":used
            }]);
        }
        e.command(&prepare(1));
        details_for(&mut e, 58, post);
        let quote = event(&mut e, "options");
        assert_eq!(quote["max"], remaining);
        e.command(&review_command(json!(10), json!(ME)));
        event(&mut e, if remaining == 10 { "review" } else { "error" });
        no_charge(&e);
    }
}

#[test]
fn stalled_payment_only_blocks_that_post_and_late_cleanup_never_touches_a_new_one() {
    for stage in ["commit", "cancel_commit", "add", "remove", "cancel_add"] {
        let mut e = room();
        after_consent(&mut e, 0);
        let method = match stage {
            "commit" | "cancel_commit" => {
                approve_pending(&mut e, 0);
                "commitPendingPaidMessageReactions"
            }
            "remove" => {
                answer(&mut e, "addPendingPaidMessageReaction", ok());
                answer(&mut e, "getMessage", receipt(19, 0));
                "removePendingPaidMessageReactions"
            }
            _ => "addPendingPaidMessageReaction",
        };
        let request = take(&mut e, method);
        if stage.starts_with("cancel") {
            e.command(&json!({"cmd":"paidReactionCancel","session":1}));
        } else {
            e.paid_reactions.elapse(61);
        }
        e.flush();
        e.command(&prepare(2));
        assert!(e.requests.is_empty());
        e.history.rows.insert(
            POST + 1,
            json!({"id":POST+1,"text":"Next","date":1700000000}),
        );
        let mut next = prepare(3);
        next["id"] = json!(POST + 1);
        e.command(&next);
        assert_eq!(take(&mut e, "getMessage")["message_id"], POST + 1);
        let late = json!({"@type":"ok","@extra":request["@extra"]});
        e.update(&late);
        e.update(&late);
        if method == "addPendingPaidMessageReaction" {
            let removed = answer(&mut e, "removePendingPaidMessageReactions", ok());
            assert_eq!(removed["message_id"], POST);
        }
        assert!(e.requests.is_empty(), "{stage}: {:?}", e.requests);
        assert!(!e.events.iter().any(|v| v["stage"] == "sent"));
        e.command(&json!({"cmd":"paidReactionCancel","session":3}));
        e.command(&prepare(4));
        if method == "commitPendingPaidMessageReactions" {
            assert!(e.requests.is_empty());
        } else {
            assert_eq!(take(&mut e, "getMessage")["message_id"], POST);
        }
    }
}

#[test]
fn allowed_channel_missing_from_the_trimmed_cache_is_looked_up_and_checked_twice() {
    for case in ["valid", "renamed", "substituted", "group", "unavailable"] {
        let mut e = room();
        e.chats.remove(&ALIAS);
        e.command(&prepare(1));
        details(&mut e, 58);
        let mut channel = json!({"@type":"chat","id":ALIAS,"title":"Sender",
            "type":{"@type":"chatTypeSupergroup","supergroup_id":64,"is_channel":true}});
        let lookup = answer(&mut e, "getChat", channel.clone());
        assert_eq!(lookup["chat_id"], ALIAS);
        let data = event(&mut e, "options");
        assert_eq!(data["senders"][2], json!({"id":ALIAS,"name":"Sender"}));
        e.command(&review_command(json!(10), json!(ALIAS)));
        let review = event(&mut e, "review");
        let pay = json!({"cmd":"paidReactionPay","session":1,"count":10,"sender":ALIAS,"token":review["token"]});
        e.command(&pay);
        details(&mut e, 58);
        match case {
            "renamed" => channel["title"] = json!("Someone else"),
            "substituted" => channel["id"] = json!(ROOM),
            "group" => channel["type"]["is_channel"] = json!(false),
            "unavailable" => channel = json!({"@type":"error","code":404}),
            _ => {}
        }
        let lookup = answer(&mut e, "getChat", channel);
        assert_eq!(lookup["chat_id"], ALIAS);
        if case == "valid" {
            let req = take(&mut e, "addPendingPaidMessageReaction");
            assert_eq!(req["type"]["chat_id"], ALIAS);
        } else {
            no_charge(&e);
            event(&mut e, "error");
        }
    }
}

#[test]
fn sender_choices_keep_the_whole_deduplicated_tdlib_list() {
    let mut e = room();
    e.command(&prepare(1));
    answer(&mut e, "getMessage", message(7));
    answer(&mut e, "getMessageAvailableReactions", available());
    answer(&mut e, "getOption", max_option());
    answer(&mut e, "getStarTransactions", balance(58));
    let mut list = senders();
    let ids = list["senders"].as_array_mut().unwrap();
    for offset in 1..=100 {
        let id = ALIAS - offset;
        e.chats.insert(
            id,
            json!({"id":id,"channel":true,"title":format!("Sender {offset}")}),
        );
        ids.push(json!({"@type":"messageSenderChat","chat_id":id}));
    }
    ids.push(ids[1].clone());
    list["total_count"] = json!(ids.len());
    answer(&mut e, "getChatAvailablePaidMessageReactionSenders", list);
    let data = event(&mut e, "options");
    assert_eq!(array(&data["senders"]).len(), 103);
    let last = ALIAS - 100;
    e.command(&review_command(json!(1), json!(last)));
    assert_eq!(event(&mut e, "review")["sender"], last);
    no_charge(&e);
}
