use super::*;

fn screen() -> Engine {
    let mut e = active();
    e.me = 91;
    e.command(&json!({"cmd":"open","id":77}));
    post(&mut e, msg(77, 8));
    assert!(e.history.rows.contains_key(&8));
    e.events.clear();
    e.requests.clear();
    e
}

fn tap(e: &mut Engine) {
    e.command(&json!({"cmd":"quickReaction","chat":77,"id":8,
        "generation":e.generation,"topic":0,"emoji":"❤"}));
}

fn choices() -> V {
    json!({"@type":"availableReactions","recent_reactions":[{"@type":"availableReaction",
      "type":{"@type":"reactionTypeEmoji","emoji":"❤️"},"needs_premium":false}]})
}

fn reply(e: &mut Engine, req: &V, mut response: V) {
    response["@extra"] = req["@extra"].clone();
    e.update(&response);
}

fn take(e: &mut Engine, expected: &str) -> V {
    let req = e.requests.pop().expect("expected TDLib request");
    assert_eq!(ty(&req), expected);
    assert_eq!(req["chat_id"], 77);
    assert_eq!(req["message_id"], 8);
    req
}

#[test]
fn one_attempt_survives_repeated_taps_and_duplicate_callbacks_until_telegram_acknowledges() {
    let mut e = screen();
    tap(&mut e);
    tap(&mut e);
    assert_eq!(e.requests.len(), 1);
    let list = take(&mut e, "getMessageAvailableReactions");
    reply(&mut e, &list, choices());
    tap(&mut e);
    reply(&mut e, &list, choices());
    assert_eq!(e.requests.len(), 1);
    let add = take(&mut e, "addMessageReaction");
    assert_eq!(
        add["reaction_type"],
        choices()["recent_reactions"][0]["type"]
    );
    assert_eq!(add["is_big"], false);
    assert!(e.events.is_empty());
    assert!(e.history.rows[&8]["reactions"].is_null());
    reply(&mut e, &add, json!({"@type":"ok"}));
    reply(&mut e, &add, json!({"@type":"ok"}));
    tap(&mut e);
    assert!(e.requests.is_empty());
    assert_eq!(
        e.events.iter().filter(|v| v["event"] == "notice").count(),
        1
    );
    assert!(e.history.rows[&8]["reactions"].is_null());
    e.update(&json!({"@type":"updateMessageInteractionInfo","chat_id":77,"message_id":8,
        "interaction_info":{"reactions":{"reactions":[{"type":add["reaction_type"],"is_chosen":true}]}}}));
    tap(&mut e);
    assert!(e.requests.is_empty());
    e.update(
        &json!({"@type":"updateMessageInteractionInfo","chat_id":77,"message_id":8,
        "interaction_info":{"reactions":{"reactions":[]}}}),
    );
    tap(&mut e);
    take(&mut e, "getMessageAvailableReactions");
}

#[test]
fn no_unavailable_paid_tag_premium_or_locked_reaction_is_submitted() {
    for case in 0..8 {
        let mut e = screen();
        tap(&mut e);
        let list = take(&mut e, "getMessageAvailableReactions");
        let mut available = choices();
        match case {
            0 => available["recent_reactions"][0]["needs_premium"] = json!(true),
            1 => available["recent_reactions"][0]["type"]["@type"] = json!("reactionTypePaid"),
            2 => {
                available["unavailability_reason"] =
                    json!({"@type":"reactionUnavailabilityReasonAnonymousAdministrator"})
            }
            3 => available["are_tags"] = json!(true),
            4 => available["recent_reactions"][0]["type"]["emoji"] = json!("👍"),
            5 => available = json!({"@type":"error","code":403,"message":"DO_NOT_DISPLAY"}),
            6 => available = json!({"@type":"ok"}),
            _ => {
                available["recent_reactions"][0]["type"]["@type"] = json!("reactionTypeCustomEmoji")
            }
        }
        reply(&mut e, &list, available);
        assert!(e.requests.is_empty(), "{case}");
        assert!(e.events.iter().any(|v| v["event"] == "error"), "{case}");
        assert!(!format!("{:?}", e.events).contains("DO_NOT_DISPLAY"));
        tap(&mut e);
        take(&mut e, "getMessageAvailableReactions");
    }
}

#[test]
fn a_rejection_allows_a_fresh_manual_attempt_and_a_stale_response_cannot_finish_it() {
    let mut e = screen();
    tap(&mut e);
    let list = take(&mut e, "getMessageAvailableReactions");
    reply(&mut e, &list, choices());
    let add = take(&mut e, "addMessageReaction");
    reply(
        &mut e,
        &add,
        json!({"@type":"error","code":403,"message":"NOT_ALLOWED"}),
    );
    assert!(e.requests.is_empty());
    assert!(e.events.iter().any(|v| v["event"] == "error"));
    assert!(!format!("{:?}", e.events).contains("NOT_ALLOWED"));
    e.events.clear();
    tap(&mut e);
    let second = take(&mut e, "getMessageAvailableReactions");
    reply(&mut e, &list, choices());
    reply(&mut e, &add, json!({"@type":"ok"}));
    assert!(e.requests.is_empty() && e.events.is_empty());
    reply(&mut e, &second, choices());
    take(&mut e, "addMessageReaction");
}

#[test]
fn quick_reactions_require_a_live_ordinary_text_message_in_the_exact_active_view() {
    for case in 0..12 {
        let mut e = screen();
        match case {
            0 => e.chats.get_mut(&77).unwrap()["secret"] = json!(42),
            1 => e.foreground = false,
            2 => e.history.rows.get_mut(&8).unwrap()["ad"] = json!(true),
            3 => e.history.rows.get_mut(&8).unwrap()["ephemeral"] = json!(true),
            4 => e.history.rows.get_mut(&8).unwrap()["timed"] = json!(true),
            5 => e.history.rows.get_mut(&8).unwrap()["pending"] = json!(true),
            6 => e.history.rows.get_mut(&8).unwrap()["media"] = json!({"kind":"photo"}),
            7 => e.history.rows.get_mut(&8).unwrap()["card"] = json!({"kind":"location"}),
            8 => e.history.rows.get_mut(&8).unwrap()["poll"] = json!({"id":1}),
            9 => {
                e.history.rows.get_mut(&8).unwrap()["reactions"] =
                    json!([{"type":{"@type":"reactionTypeEmoji","emoji":"❤"},"is_chosen":true}])
            }
            10 => e.me = 0,
            _ => e.auth = "WaitPhoneNumber".into(),
        }
        tap(&mut e);
        assert!(e.requests.is_empty(), "{case}");
    }
    let mut e = screen();
    for (chat, topic, generation, emoji) in [
        (55, 0, e.generation, "❤"),
        (77, 1, e.generation, "❤"),
        (77, 0, e.generation + 1, "❤"),
        (77, 0, e.generation, ""),
    ] {
        e.command(&json!({"cmd":"quickReaction","chat":chat,"id":8,"topic":topic,"generation":generation,"emoji":emoji}));
    }
    assert!(e.requests.is_empty());
}

#[test]
fn choices_and_confirmation_can_arrive_in_either_order_without_another_send() {
    for key in ["top_reactions", "recent_reactions", "popular_reactions"] {
        let mut e = screen();
        tap(&mut e);
        let query = take(&mut e, "getMessageAvailableReactions");
        let mut allowed = json!({"@type":"availableReactions"});
        allowed[key] = choices()["recent_reactions"].clone();
        reply(&mut e, &query, allowed);
        let add = take(&mut e, "addMessageReaction");
        e.command(
            &json!({"cmd":"reaction","id":8,"chat":77,"generation":e.generation,
            "reaction":add["reaction_type"],"remove":false}),
        );
        assert!(e.requests.is_empty());
        e.update(&json!({"@type":"updateMessageInteractionInfo","chat_id":77,"message_id":8,
            "interaction_info":{"reactions":{"reactions":[{"type":add["reaction_type"],"is_chosen":true}]}}}));
        reply(&mut e, &add, json!({"@type":"ok"}));
        tap(&mut e);
        assert!(e.requests.is_empty());
        e.command(
            &json!({"cmd":"reaction","id":8,"chat":77,"generation":e.generation,
            "reaction":add["reaction_type"],"remove":true}),
        );
        take(&mut e, "removeMessageReaction");
    }
}

#[test]
fn manual_selection_supersedes_a_late_lookup_and_a_changed_topic_is_rejected() {
    let mut e = screen();
    tap(&mut e);
    let list = take(&mut e, "getMessageAvailableReactions");
    e.command(
        &json!({"cmd":"reaction","id":8,"chat":77,"generation":e.generation,
        "reaction":choices()["recent_reactions"][0]["type"],"remove":false}),
    );
    take(&mut e, "addMessageReaction");
    reply(&mut e, &list, choices());
    assert!(e.requests.is_empty());
    e.command(
        &json!({"cmd":"quickReaction","id":8,"chat":77,"generation":e.generation,
        "topic":515,"emoji":"❤"}),
    );
    assert!(e.requests.is_empty());
}

#[test]
fn stale_queries_do_not_act_on_a_replaced_or_closed_screen() {
    for case in 0..7 {
        let mut e = screen();
        tap(&mut e);
        let query = take(&mut e, "getMessageAvailableReactions");
        match case {
            0 => e.generation += 1,
            1 => e.chat = 55,
            2 => e.me = 92,
            3 => {
                e.history.rows.remove(&8);
            }
            4 => e.history.rows.get_mut(&8).unwrap()["timed"] = json!(true),
            5 => e.command(&json!({"cmd":"foreground","active":false})),
            _ => {
                e.history.rows.get_mut(&8).unwrap()["reactions"] =
                    json!([{"type":choices()["recent_reactions"][0]["type"],"is_chosen":true}])
            }
        }
        e.requests.clear();
        e.events.clear();
        reply(&mut e, &query, choices());
        assert!(e.requests.is_empty() && e.events.is_empty(), "{case}");
    }
}
