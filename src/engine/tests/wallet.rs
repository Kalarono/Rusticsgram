use super::*;

const OWNER: i64 = 44;
const CHANNEL: i64 = -1000000034;
const CONFIDENTIAL: &str = "PRIVATE_REFERENCE";

fn account() -> Engine {
    let mut e = Engine {
        auth: "Ready".into(),
        foreground: true,
        me: OWNER,
        ..Engine::default()
    };
    e.chats
        .insert(CHANNEL, json!({"title":"News","id":CHANNEL,"channel":true}));
    e
}

fn open(e: &mut Engine, session: i64, section: &str) {
    e.command(&json!({"cmd":"walletOpen","session":session,"section":section,"owner":OWNER}));
}

fn take(e: &mut Engine, method: &str) -> V {
    let pos = e
        .requests
        .iter()
        .position(|v| ty(v) == method)
        .unwrap_or_else(|| panic!("expected {method}, got {:?}", e.requests));
    let req = e.requests.remove(pos);
    assert_eq!(req["@extra"][0], "wallet");
    assert_eq!(array(&req["@extra"]).len(), 2);
    assert!(req["@extra"][1].as_u64().unwrap() > 0);
    req
}

fn reply(e: &mut Engine, req: &V, mut u: V) {
    u["@extra"] = req["@extra"].clone();
    e.update(&u);
}

fn answer(e: &mut Engine, method: &str, u: V) -> V {
    let req = take(e, method);
    reply(e, &req, u);
    req
}

fn event(e: &mut Engine, stage: &str) -> V {
    assert!(!format!("{:?}", e.events).contains(CONFIDENTIAL));
    let at = e
        .events
        .iter()
        .position(|v| v["event"] == "wallet")
        .unwrap_or_else(|| panic!("expected {stage}, got {:?}", e.events));
    let result = e.events.remove(at);
    assert_eq!(result["stage"], stage, "{result}");
    assert_eq!(result["owner"], OWNER);
    result
}

fn failure() -> V {
    json!({"@type":"error","code":500,"message":CONFIDENTIAL})
}

fn transactions() -> V {
    json!({"@type":"starTransactions","star_amount":{"@type":"starAmount","star_count":500,
        "nanostar_count":123456789},"transactions":[{"@type":"starTransaction","id":CONFIDENTIAL,
        "star_amount":{"@type":"starAmount","star_count":-17,"nanostar_count":-2},"is_refund":false,
        "date":1700000000,"type":{"@type":"starTransactionTypeChannelPaidReactionSend",
        "chat_id":CHANNEL,"message_id":88}}],"next_offset":CONFIDENTIAL})
}

#[test]
fn balance_and_premium_are_read_only_scoped_and_can_fail_independently() {
    for case in ["success", "no_user", "no_stars", "no_either"] {
        let mut e = account();
        open(&mut e, 1, "home");
        let known_user = !matches!(case, "no_user" | "no_either");
        let known_stars = !matches!(case, "no_stars" | "no_either");
        answer(
            &mut e,
            "getMe",
            if known_user {
                json!({"@type":"user","id":OWNER,"is_premium":true,"phone_number":CONFIDENTIAL})
            } else {
                failure()
            },
        );
        let req = answer(
            &mut e,
            "getStarTransactions",
            if known_stars {
                transactions()
            } else {
                failure()
            },
        );
        assert_eq!(
            req["owner_id"],
            json!({"@type":"messageSenderUser","user_id":OWNER})
        );
        assert_eq!((n(&req["limit"]), s(&req["offset"])), (1, ""));
        let data = event(&mut e, "data");
        assert_eq!(data["session"], 1);
        assert_eq!(data["section"], "home");
        assert_eq!(data["premiumKnown"], known_user);
        assert_eq!(data["premium"], known_user);
        assert_eq!(data["starsKnown"], known_stars);
        assert_eq!(data["stars"], if known_stars { 500 } else { 0 });
        assert_eq!(data["nanos"], if known_stars { 123456789 } else { 0 });
        assert!(data["transactions"].is_null());
        assert!(e.requests.is_empty());
    }
}

#[test]
fn history_uses_private_cursor_and_preserves_every_signed_nanostar_with_refunds() {
    let mut e = account();
    open(&mut e, 1, "history");
    let r = answer(&mut e, "getStarTransactions", transactions());
    assert_eq!(
        r["owner_id"],
        json!({"@type":"messageSenderUser","user_id":OWNER})
    );
    assert!(r["direction"].is_null());
    assert_eq!(r["subscription_id"], "");
    assert_eq!(r["offset"], "");
    assert!((1..=100).contains(&n(&r["limit"])));
    let data = event(&mut e, "data");
    let first = &data["items"][0];
    assert_eq!(data["page"], 1);
    assert_eq!(data["more"], true);
    assert_eq!(first["stars"], -17);
    assert_eq!(first["nanos"], -2);
    assert_eq!(first["peer"], CHANNEL);
    assert_eq!(first["name"], "News");
    assert_eq!(first["message"], 88);
    assert!(!s(&first["title"]).is_empty());
    assert_eq!(first["refund"], false);
    assert_eq!(first["date"], 1700000000);
    let more = json!({"cmd":"walletMore","page":1,"session":1});
    e.command(&more);
    e.command(&more);
    let mut tx = transactions();
    tx["transactions"][0]["is_refund"] = json!(true);
    tx["transactions"][0]["star_amount"]["star_count"] = json!(0);
    tx["transactions"][0]["type"] =
        json!({"@type":"starTransactionTypeUnsupported","api_key":CONFIDENTIAL});
    let next = answer(&mut e, "getStarTransactions", tx);
    assert_eq!(next["offset"], CONFIDENTIAL);
    let data = event(&mut e, "data");
    assert_eq!(data["page"], 2);
    assert_eq!(data["more"], false);
    assert_eq!(data["items"][0]["refund"], true);
    assert_eq!(data["items"][0]["nanos"], -2);
    assert_eq!(data["items"][0]["peer"], 0);
    assert!(!s(&data["items"][0]["title"]).is_empty());
    e.command(&json!({"cmd":"walletMore","page":2,"session":1}));
    assert!(e.requests.is_empty());
}

fn packages() -> V {
    json!({"@type":"starPaymentOptions","options":[{"@type":"starPaymentOption","currency":"KWD",
        "amount":1234,"star_count":75,"store_product_id":CONFIDENTIAL,"is_additional":true}]})
}

fn premium() -> V {
    json!({"@type":"premiumState","state":{"@type":"formattedText","text":"Telegram Premium",
        "entities":[{"url":CONFIDENTIAL}]},"payment_options":[{"@type":"premiumStatePaymentOption",
        "is_current":false,"is_upgrade":true,"last_transaction_id":CONFIDENTIAL,
        "payment_option":{"@type":"premiumPaymentOption","currency":"JPY","amount":4500,
        "discount_percentage":25,"month_count":12,"store_product_id":CONFIDENTIAL,
        "payment_link":{"@type":"internalLinkTypeInvoice","invoice_name":CONFIDENTIAL}}}]})
}

fn choose(page: i64) -> V {
    json!({"cmd":"walletChoose","session":1,"page":page,"index":0})
}

fn decision(v: &V) -> V {
    assert!(v["token"].as_u64().unwrap() > 0);
    json!({"cmd":"walletConfirm","session":v["session"],"page":v["page"],
        "token":v["token"],"index":v["item"]["index"]})
}

fn assert_result(v: &V, cmd: &V) {
    for key in ["session", "page", "token", "index"] {
        assert_eq!(v[key], cmd[key], "{key}");
    }
}

#[test]
fn fixed_official_bot_handoff_requires_two_user_steps_and_fresh_identical_terms() {
    for plans in [true, false] {
        let mut e = account();
        let (section, method, offers) = if plans {
            ("premium", "getPremiumState", premium())
        } else {
            ("packs", "getStarPaymentOptions", packages())
        };
        open(&mut e, 1, section);
        answer(&mut e, method, offers.clone());
        if plans {
            let req = answer(
                &mut e,
                "getPremiumFeatures",
                json!({"@type":"premiumFeatures",
             "features":[{"@type":"premiumFeatureVoiceRecognition"},{"@type":"premiumFeatureCustomEmoji"}],
             "payment_link":{"url":CONFIDENTIAL}}),
            );
            assert_eq!(ty(&req["source"]), "premiumSourceSettings");
        }
        let data = event(&mut e, "data");
        assert_eq!(data["section"], section);
        let item = &data["items"][0];
        if plans {
            assert_eq!(
                item,
                &json!({"index":0,"months":12,"currency":"JPY","amount":4500,
               "discount":25,"current":false,"upgrade":true})
            );
            assert_eq!(array(&data["features"]).len(), 2);
            assert_eq!(data["description"], "Telegram Premium");
        } else {
            assert_eq!(
                item,
                &json!({"index":0,"currency":"KWD","amount":1234,"stars":75,"additional":true})
            );
        }
        assert!(e.requests.is_empty());
        e.command(&choose(1));
        answer(&mut e, method, offers.clone());
        let review = event(&mut e, "review");
        assert_eq!(&review["item"], item);
        assert_eq!(review["page"], 1);
        assert!(e.requests.is_empty());
        let cmd = decision(&review);
        e.command(&cmd);
        e.command(&cmd);
        let req = answer(&mut e, method, offers.clone());
        reply(&mut e, &req, offers);
        let external = event(&mut e, "external");
        assert_result(&external, &cmd);
        assert!(external["url"].is_null());
        assert!(!e.events.iter().any(|v| v["stage"] == "external"));
        assert!(e.requests.is_empty());
    }
}

fn subscriptions(canceled: bool) -> V {
    json!({"@type":"starSubscriptions","subscriptions":[{"@type":"starSubscription",
        "id":CONFIDENTIAL,"chat_id":CHANNEL,"expiration_date":2100000000,"is_canceled":canceled,
        "is_expiring":false,"pricing":{"@type":"starSubscriptionPricing","period":2592000,
        "star_count":150},"type":{"@type":"starSubscriptionTypeChannel","can_reuse":true,
        "invite_link":CONFIDENTIAL}}],"next_offset":""})
}

fn subscribe(e: &mut Engine, canceled: bool) -> V {
    open(e, 1, "subscriptions");
    let r = answer(e, "getStarSubscriptions", subscriptions(canceled));
    assert_eq!(r["only_expiring"], false);
    assert_eq!(r["offset"], "");
    let data = event(e, "data");
    let item = &data["items"][0];
    assert_eq!(
        item,
        &json!({"index":0,"chat":CHANNEL,"title":"News","stars":150,"period":2592000,
        "expires":2100000000,"canceled":canceled,"editable":true,"expiring":false})
    );
    e.command(&choose(1));
    e.command(&choose(1));
    answer(e, "getStarSubscriptions", subscriptions(canceled));
    let review = event(e, "review");
    assert_eq!(review["page"], 1);
    assert_eq!(&review["item"], item);
    assert!(e.requests.is_empty());
    decision(&review)
}

#[test]
fn cancel_or_resume_a_renewal_once_only_after_fresh_confirmation() {
    for canceled in [true, false] {
        let mut e = account();
        let cmd = subscribe(&mut e, canceled);
        e.command(&cmd);
        e.command(&cmd);
        let last = answer(&mut e, "getStarSubscriptions", subscriptions(canceled));
        reply(&mut e, &last, subscriptions(canceled));
        let edit = take(&mut e, "editStarSubscription");
        assert_eq!(edit["subscription_id"], CONFIDENTIAL);
        assert_eq!(edit["is_canceled"], !canceled);
        assert!(e.events.is_empty());
        reply(&mut e, &edit, json!({"@type":"ok"}));
        reply(&mut e, &edit, json!({"@type":"ok"}));
        assert_result(&event(&mut e, "changed"), &cmd);
        e.command(&cmd);
        assert!(e.requests.is_empty() && e.events.is_empty());
    }
}

#[test]
fn same_row_and_amount_cannot_replace_the_confirmed_subscription_behind_the_scenes() {
    for kind in [
        "id",
        "price",
        "chat",
        "term",
        "date",
        "flag",
        "recipient",
        "revoked",
        "error",
    ] {
        let mut e = account();
        let cmd = subscribe(&mut e, true);
        e.command(&cmd);
        let mut fresh = subscriptions(true);
        let row = &mut fresh["subscriptions"][0];
        match kind {
            "id" => row["id"] = json!("switch"),
            "price" => row["pricing"]["star_count"] = json!(151),
            "chat" => row["chat_id"] = json!(CHANNEL - 1),
            "term" => row["pricing"]["period"] = json!(86400),
            "date" => row["expiration_date"] = json!(2099999999),
            "flag" => row["is_canceled"] = json!(false),
            "recipient" => e.chats.get_mut(&CHANNEL).unwrap()["title"] = json!("Other"),
            "revoked" => {
                row["type"] = json!({"@type":"starSubscriptionTypeBot","title":"News",
                      "is_canceled_by_bot":true})
            }
            _ => fresh = failure(),
        }
        answer(&mut e, "getStarSubscriptions", fresh);
        assert!(!s(&event(&mut e, "error")["text"]).is_empty());
        assert!(e.requests.is_empty(), "{kind}");
    }
}

#[test]
fn non_renewable_subscriptions_are_read_only_and_load_more_binds_to_the_selected_page() {
    let mut e = account();
    open(&mut e, 1, "subscriptions");
    let mut list = subscriptions(true);
    list["next_offset"] = json!("PRIVATE_REFERENCE-page");
    list["subscriptions"][0]["expiration_date"] = json!(1);
    let mut bot = subscriptions(true)["subscriptions"][0].take();
    bot["id"] = json!("PRIVATE_REFERENCE-bot");
    bot["chat_id"] = json!(31);
    bot["type"] = json!({"@type":"starSubscriptionTypeBot","title":"Monthly",
        "is_canceled_by_bot":true,"invoice_link":CONFIDENTIAL});
    list["subscriptions"].as_array_mut().unwrap().push(bot);
    answer(&mut e, "getStarSubscriptions", list);
    let page = event(&mut e, "data");
    assert_eq!(page["more"], true);
    assert!(array(&page["items"]).iter().all(|v| v["editable"] == false));
    e.command(&json!({"cmd":"walletMore","session":1,"page":1}));
    let req = answer(&mut e, "getStarSubscriptions", subscriptions(false));
    assert_eq!(req["offset"], "PRIVATE_REFERENCE-page");
    let data = event(&mut e, "data");
    assert_eq!(data["page"], 2);
    assert_eq!(data["more"], false);
    e.command(&choose(1));
    assert!(e.requests.is_empty());
    e.command(&choose(2));
    let req = answer(&mut e, "getStarSubscriptions", subscriptions(false));
    assert_eq!(req["offset"], "PRIVATE_REFERENCE-page");
    let cmd = decision(&event(&mut e, "review"));
    assert_eq!(cmd["page"], 2);
    e.command(&cmd);
    let req = answer(&mut e, "getStarSubscriptions", subscriptions(false));
    assert_eq!(req["offset"], "PRIVATE_REFERENCE-page");
    assert_eq!(take(&mut e, "editStarSubscription")["is_canceled"], true);
}

#[test]
fn wrong_token_dismissal_pause_or_account_switch_never_authorizes_a_charge() {
    for case in [
        "close",
        "background",
        "owner",
        "auth",
        "chat",
        "generation",
        "token",
        "page",
        "index",
        "superseded",
    ] {
        let mut e = account();
        let mut cmd = subscribe(&mut e, true);
        match case {
            "close" => e.command(&json!({"cmd":"walletClose","session":1})),
            "background" => e.command(&json!({"cmd":"foreground","active":false})),
            "owner" => e.me += 1,
            "auth" => e.auth = "Closing".to_owned(),
            "chat" => e.chat = CHANNEL,
            "generation" => e.generation += 1,
            "token" => cmd["token"] = json!(0),
            "page" => cmd["page"] = json!(2),
            "index" => cmd["index"] = json!(1),
            _ => open(&mut e, 2, "history"),
        };
        e.command(&cmd);
        assert!(
            !e.requests
                .iter()
                .any(|r| matches!(ty(r), "getStarSubscriptions" | "editStarSubscription")),
            "{case}"
        );
    }
}

#[test]
fn ambiguous_renewal_status_is_never_retried_or_replaced_by_a_late_success() {
    let mut e = account();
    let cmd = subscribe(&mut e, true);
    e.command(&cmd);
    answer(&mut e, "getStarSubscriptions", subscriptions(true));
    let req = answer(&mut e, "editStarSubscription", failure());
    assert_result(&event(&mut e, "unknown"), &cmd);
    e.command(&cmd);
    reply(&mut e, &req, json!({"@type":"ok"}));
    assert!(e.events.is_empty() && e.requests.is_empty());
    open(&mut e, 2, "subscriptions");
    answer(&mut e, "getStarSubscriptions", subscriptions(true));
    assert_eq!(event(&mut e, "data")["items"][0]["editable"], false);
}

#[test]
fn refreshes_live_home_without_sending_personal_fields_or_stale_navigation() {
    let mut e = account();
    open(&mut e, 1, "home");
    answer(
        &mut e,
        "getMe",
        json!({"@type":"user","id":OWNER,"is_premium":false}),
    );
    answer(&mut e, "getStarTransactions", transactions());
    event(&mut e, "data");
    let amount = json!({"@type":"updateOwnedStarCount","star_amount":{"@type":"starAmount",
        "star_count":501,"nanostar_count":0}});
    e.update(&amount);
    let change = event(&mut e, "balance");
    assert_eq!(change["stars"], 501);
    assert_eq!(change["starsKnown"], true);
    assert!(change["premium"].is_null());
    e.update(
        &json!({"@type":"updateUser","user":{"@type":"user","id":OWNER,
        "is_premium":true,"first_name":"Demo","phone_number":CONFIDENTIAL}}),
    );
    let change = event(&mut e, "balance");
    assert_eq!(change["premium"], true);
    assert!(change["stars"].is_null());
    open(&mut e, 2, "history");
    e.command(&json!({"cmd":"walletClose","session":1}));
    e.update(&amount);
    answer(&mut e, "getStarTransactions", transactions());
    assert_eq!(event(&mut e, "data")["session"], 2);
    assert!(!e.events.iter().any(|v| v["event"] == "wallet"));
}

#[test]
fn account_locked_or_in_a_conversation_cannot_query_a_wallet() {
    for case in [
        "me",
        "owner",
        "auth",
        "background",
        "chat",
        "closed",
        "invalid",
    ] {
        let mut e = account();
        let mut cmd = json!({"cmd":"walletOpen","section":"home","session":1,"owner":OWNER});
        match case {
            "me" => e.me = 0,
            "owner" => cmd["owner"] = json!(OWNER + 1),
            "auth" => e.auth = "WaitPassword".into(),
            "background" => e.foreground = false,
            "chat" => e.chat = CHANNEL,
            "closed" => e.closed = true,
            _ => cmd["session"] = json!(1.5),
        }
        e.command(&cmd);
        assert!(e.requests.is_empty());
    }
}

#[test]
fn stale_and_malformed_offers_never_handoff_a_payment() {
    for case in [
        "changed",
        "currency",
        "amount",
        "negative",
        "not_an_integer",
        "nanos",
        "missing",
        "stale",
        "repeat",
    ] {
        let mut e = account();
        open(&mut e, 1, "packs");
        answer(&mut e, "getStarPaymentOptions", packages());
        event(&mut e, "data");
        e.command(&choose(1));
        answer(&mut e, "getStarPaymentOptions", packages());
        let cmd = decision(&event(&mut e, "review"));
        e.command(&cmd);
        let mut options = packages();
        let row = &mut options["options"][0];
        match case {
            "changed" => row["amount"] = json!(1235),
            "currency" => row["currency"] = json!("EUR"),
            "amount" => row["amount"] = json!(0),
            "negative" => row["star_count"] = json!(-1),
            "not_an_integer" => row["amount"] = json!("1234"),
            "nanos" => row["amount"] = json!(1234.1),
            "missing" => options["options"] = json!([]),
            "stale" => e.command(&json!({"cmd":"walletClose","session":1})),
            _ => open(&mut e, 2, "home"),
        }
        let req = answer(&mut e, "getStarPaymentOptions", options);
        reply(&mut e, &req, packages());
        e.command(&cmd);
        assert!(!e.events.iter().any(|v| v["stage"] == "external"), "{case}");
        assert!(!e.requests.iter().any(|v| ty(v) != "getMe"));
    }
}

#[test]
fn request_review_and_edit_timeouts_fail_closed_without_replaying_payments() {
    for step in ["load", "review", "confirm", "edit"] {
        let mut e = account();
        if step == "load" {
            open(&mut e, 1, "history");
            e.wallet.elapse(31);
            answer(&mut e, "getStarTransactions", transactions());
            event(&mut e, "error");
        } else {
            let cmd = subscribe(&mut e, false);
            if step == "review" {
                e.wallet.elapse(91);
            }
            e.command(&cmd);
            if step == "review" {
                event(&mut e, "closed");
            } else if step == "confirm" {
                e.wallet.elapse(31);
                answer(&mut e, "getStarSubscriptions", subscriptions(false));
                event(&mut e, "error");
            } else {
                answer(&mut e, "getStarSubscriptions", subscriptions(false));
                e.wallet.elapse(31);
                let result = e.flush();
                let unknown = result.iter().find(|v| v["stage"] == "unknown").unwrap();
                assert_result(unknown, &cmd);
                answer(&mut e, "editStarSubscription", json!({"@type":"ok"}));
                assert!(!e.events.iter().any(|v| v["stage"] == "changed"));
            }
            e.command(&cmd);
        }
        assert!(e.requests.is_empty());
    }
}

#[test]
fn an_old_closed_dialog_cannot_edit_or_open_the_browser_from_queued_replies() {
    for close in ["before", "after", "switch", "pause"] {
        let mut e = account();
        open(&mut e, 1, "packs");
        answer(&mut e, "getStarPaymentOptions", packages());
        event(&mut e, "data");
        e.command(&choose(1));
        answer(&mut e, "getStarPaymentOptions", packages());
        let cmd = decision(&event(&mut e, "review"));
        e.command(&cmd);
        if close == "before" {
            e.command(&json!({"cmd":"walletClose","session":1}));
        }
        answer(&mut e, "getStarPaymentOptions", packages());
        match close {
            "after" => e.command(&json!({"cmd":"walletClose","session":1})),
            "switch" => e.me += 1,
            "pause" => e.command(&json!({"cmd":"foreground","active":false})),
            _ => {}
        }
        assert!(!e.flush().iter().any(|v| v["stage"] == "external"));
    }
}

#[test]
fn a_new_subscription_view_protects_only_the_edit_in_flight() {
    let mut e = account();
    let cmd = subscribe(&mut e, true);
    e.command(&cmd);
    answer(&mut e, "getStarSubscriptions", subscriptions(true));
    let edit = take(&mut e, "editStarSubscription");
    e.command(&json!({"cmd":"walletClose","session":1}));
    open(&mut e, 2, "subscriptions");
    let mut list = subscriptions(true);
    let mut other = list["subscriptions"][0].clone();
    other["id"] = json!("another");
    list["subscriptions"].as_array_mut().unwrap().push(other);
    answer(&mut e, "getStarSubscriptions", list);
    let data = event(&mut e, "data");
    assert_eq!(data["items"][0]["editable"], false);
    assert_eq!(data["items"][1]["editable"], true);
    reply(&mut e, &edit, json!({"@type":"ok"}));
    assert!(e.events.is_empty());
    open(&mut e, 3, "subscriptions");
    answer(&mut e, "getStarSubscriptions", subscriptions(false));
    assert_eq!(event(&mut e, "data")["items"][0]["editable"], true);
}

#[test]
fn subscription_and_offer_data_ignore_duplicate_ids_and_corrupt_star_amounts() {
    let mut e = account();
    open(&mut e, 1, "subscriptions");
    let mut list = subscriptions(true);
    let dup = list["subscriptions"][0].clone();
    list["subscriptions"].as_array_mut().unwrap().push(dup);
    answer(&mut e, "getStarSubscriptions", list);
    event(&mut e, "error");
    e.command(&choose(1));
    for (i, key, invalid) in [
        (2, "nanostar_count", json!(1_000_000_000)),
        (3, "star_count", json!("9")),
        (4, "star_count", json!(1)),
    ] {
        open(&mut e, i, "history");
        let mut tx = transactions();
        tx["transactions"][0]["star_amount"][key] = invalid;
        answer(&mut e, "getStarTransactions", tx);
        event(&mut e, "error");
    }
    assert!(e.requests.is_empty());
}

#[test]
fn the_home_snapshot_includes_updates_received_while_the_balance_was_loading() {
    let mut e = account();
    open(&mut e, 1, "home");
    answer(
        &mut e,
        "getMe",
        json!({"@type":"user","id":OWNER,"is_premium":false}),
    );
    e.update(
        &json!({"@type":"updateUser","user":{"@type":"user","id":OWNER,
        "is_premium":true,"first_name":"Demo"}}),
    );
    e.update(
        &json!({"@type":"updateOwnedStarCount","star_amount":{"@type":"starAmount",
        "star_count":220,"nanostar_count":765}}),
    );
    answer(&mut e, "getStarTransactions", failure());
    let data = event(&mut e, "data");
    assert_eq!(data["premium"], true);
    assert_eq!(data["starsKnown"], true);
    assert_eq!(data["stars"], 220);
    assert_eq!(data["nanos"], 765);
    assert!(!e.events.iter().any(|v| v["event"] == "wallet"));
}

#[test]
fn expired_and_bot_terminated_plans_do_not_look_like_ongoing_renewals() {
    let mut e = account();
    open(&mut e, 1, "subscriptions");
    let mut list = subscriptions(false);
    list["subscriptions"][0]["expiration_date"] = json!(1);
    let mut bot = subscriptions(false)["subscriptions"][0].take();
    bot["id"] = json!("PRIVATE_REFERENCE-bot");
    bot["chat_id"] = json!(31);
    bot["type"] = json!({"@type":"starSubscriptionTypeBot","title":"Monthly",
        "is_canceled_by_bot":true,"invoice_link":CONFIDENTIAL});
    list["subscriptions"].as_array_mut().unwrap().push(bot);
    answer(&mut e, "getStarSubscriptions", list);
    let page = event(&mut e, "data");
    assert_eq!(page["items"][0]["expired"], true);
    assert_eq!(page["items"][1]["stoppedByBot"], true);
    for i in [0, 1] {
        e.command(&json!({"cmd":"walletChoose","session":1,"page":1,"index":i}));
    }
    assert!(e.requests.is_empty());
}

#[test]
fn the_ledger_uses_tdlib_gift_owners_and_giveaway_post_ids_without_exposing_gift_payloads() {
    let mut e = account();
    e.users.insert(31, "Maria".into());
    open(&mut e, 1, "history");
    let mut tx = transactions();
    let mut rows = Vec::new();
    for kind in [
        json!({"@type":"starTransactionTypeGiftPurchase","owner_id":{"@type":"messageSenderUser","user_id":31},"gift":{"text":CONFIDENTIAL}}),
        json!({"@type":"starTransactionTypeGiftTransfer","owner_id":{"@type":"messageSenderChat","chat_id":CHANNEL}}),
        json!({"@type":"starTransactionTypeGiveawayDeposit","chat_id":CHANNEL,"giveaway_message_id":441}),
    ] {
        let mut row = tx["transactions"][0].clone();
        row["type"] = kind;
        rows.push(row);
    }
    tx["transactions"] = V::Array(rows);
    answer(&mut e, "getStarTransactions", tx);
    let data = event(&mut e, "data");
    let rows = array(&data["items"]);
    assert_eq!(rows[0]["peer"], 31);
    assert_eq!(rows[0]["name"], "Maria");
    assert_eq!(rows[1]["peer"], CHANNEL);
    assert_eq!(rows[1]["name"], "News");
    assert_eq!(rows[2]["message"], 441);
}

#[test]
fn explicit_server_rejection_does_not_lock_a_subscription_after_a_manual_refresh() {
    for code in [400, 403, 404, 429] {
        let mut e = account();
        let cmd = subscribe(&mut e, true);
        e.command(&cmd);
        answer(&mut e, "getStarSubscriptions", subscriptions(true));
        answer(
            &mut e,
            "editStarSubscription",
            json!({"@type":"error","code":code,"message":CONFIDENTIAL}),
        );
        assert!(!s(&event(&mut e, "error")["text"]).is_empty());
        e.command(&cmd);
        assert!(e.requests.is_empty());
        open(&mut e, 2, "subscriptions");
        answer(&mut e, "getStarSubscriptions", subscriptions(true));
        assert_eq!(event(&mut e, "data")["items"][0]["editable"], true);
        e.command(&cmd);
        assert!(e.requests.is_empty());
    }
}
