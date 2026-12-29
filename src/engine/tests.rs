use super::*;

#[test]
fn reaction_emoji_requests_choose_only_small_animated_originals_when_enabled() {
    for format in ["stickerFormatTgs", "stickerFormatWebm"] {
        for (animate, size, want) in [
            (true, 131072, 42),
            (false, 131072, 12),
            (true, 0, 12),
            (true, 131073, 12),
        ] {
            let mut e = active();
            let id = "5700000000000000001";
            e.command(&json!({"cmd":"emojiThumb","emoji":id,"token":17,"reaction":true,"animate":animate}));
            let meta = e.requests.pop().unwrap();
            assert_eq!(meta["custom_emoji_ids"][0], id);
            e.update(&json!({"@type":"stickers","@extra":meta["@extra"],"stickers":[
                {"format":{"@type":format},"full_type":{"custom_emoji_id":"123"},
                 "sticker":{"id":99,"size":128}},
                {"format":{"@type":format},"full_type":{"custom_emoji_id":id,"needs_repainting":true},
                 "thumbnail":{"format":{"@type":"thumbnailFormatWebp"},"file":{"id":12,"size":100}},
                 "sticker":{"id":42,"size":size}}
            ]}));
            let file = e.requests.pop().unwrap();
            assert_eq!(file["file_id"], want);
            assert_eq!(file["limit"], 131072);
            e.update(
                &json!({"@type":"file","@extra":file["@extra"],"id":want,"size":100,
                    "local":{"is_downloading_completed":true,"path":"/private/emoji"}}),
            );
            let result = e.flush().pop().unwrap();
            assert_eq!(result["path"], "/private/emoji");
            assert_eq!(result["emoji"], id);
            assert_eq!(result["repaint"], true);
            assert_eq!(result["format"], if want == 42 { format } else { "image" });
        }
    }
}

#[test]
fn reaction_emoji_stale_or_invalid_downloads_never_reach_the_decoder() {
    for case in [
        "power",
        "cancel",
        "background",
        "changed",
        "wrong_id",
        "large",
        "incomplete",
        "error",
        "old_file",
        "unknown",
    ] {
        let mut e = active();
        e.command(&json!({"cmd":"emojiThumb","emoji":"123","reaction":true,"animate":case!="power","token":7}));
        let meta = e.requests.pop().unwrap();
        match case {
            "cancel" => e.command(&json!({"cmd":"cancelEmojiMotion","token":7})),
            "background" => e.foreground = false,
            "changed" => e.generation += 1,
            _ => {}
        }
        let size = if case == "unknown" { 0 } else { 110 };
        e.update(
            &json!({"@type":"stickers","@extra":meta["@extra"],"stickers":[
                {"format":{"@type":"stickerFormatTgs"},"full_type":{"custom_emoji_id":"123"},
                 "sticker":{"id":12,"size":size}}
            ]}),
        );
        if matches!(
            case,
            "power" | "cancel" | "background" | "changed" | "unknown"
        ) {
            assert!(e.requests.is_empty(), "{case}");
        } else {
            let req = e.requests.pop().unwrap();
            if case == "old_file" {
                e.generation += 1;
            }
            e.update(
                &json!({"@type":if case=="error" {"error"} else {"file"},"@extra":req["@extra"],
                "id":if case=="wrong_id"{13}else{12},"size":if case=="large"{131073}else{110},
                "local":{"is_downloading_completed":case!="incomplete","path":"/private/emoji"}}),
            );
        }
        let result = e
            .flush()
            .into_iter()
            .find(|r| r["event"] == "emojiThumb")
            .unwrap();
        assert_eq!(result["path"], "", "{case}");
        assert_eq!(result["token"], 7);
    }
}

#[test]
fn cancelling_an_inflight_reaction_releases_only_the_last_file_consumer() {
    for other in ["none", "reaction", "sticker", "viewer", "background"] {
        let mut e = active();
        let start = |e: &mut Engine, token: i64| {
            e.command(&json!({"cmd":"emojiThumb","emoji":"123","token":token,"reaction":true,"animate":true}));
            let meta = e.requests.pop().unwrap();
            e.update(
                &json!({"@type":"stickers","@extra":meta["@extra"],"stickers":[
                    {"format":{"@type":"stickerFormatTgs"},"full_type":{"custom_emoji_id":"123"},
                     "sticker":{"id":12,"size":128}}
                ]}),
            );
            e.requests.pop().unwrap()
        };
        let first = start(&mut e, 7);
        assert_eq!(ty(&first), "downloadFile");
        match other {
            "reaction" => {
                start(&mut e, 8);
            }
            "sticker" => e.send(
                json!({"@type":"downloadFile","file_id":12,"priority":1,"synchronous":true,
                "@extra":["stickerThumbFile",2,3,4,"stickerFormatTgs",12]}),
            ),
            "viewer" => e.download(json!({"file":12,"kind":"tgs","size":128}), V::Null),
            _ => {}
        }
        e.requests.clear();
        if other == "background" {
            e.command(&json!({"cmd":"foreground","active":false}));
        } else {
            e.command(&json!({"cmd":"cancelEmojiMotion","token":7}));
        }
        let cancels = |e: &Engine| {
            e.requests
                .iter()
                .filter(|r| {
                    ty(r) == "cancelDownloadFile"
                        && r["file_id"] == 12
                        && r["only_if_pending"] == false
                })
                .count()
        };
        assert_eq!(
            cancels(&e),
            usize::from(matches!(other, "none" | "background")),
            "{other}"
        );
        if other == "reaction" {
            e.command(&json!({"cmd":"cancelEmojiMotion","token":8}));
            assert_eq!(cancels(&e), 1);
        }
        e.update(
            &json!({"@type":"file","@extra":first["@extra"],"id":12,"size":128,
            "local":{"is_downloading_completed":true,"path":"/private/late"}}),
        );
        let events = e.flush();
        let replies: Vec<_> = events
            .iter()
            .filter(|ev| ev["event"] == "emojiThumb" && ev["token"] == 7)
            .collect();
        assert_eq!(replies.len(), 1, "{other}");
        assert_eq!(replies[0]["cancelled"], true, "{other}");
        assert_eq!(replies[0]["path"], "", "{other}");
    }
}

#[test]
fn emoji_viewer_and_reaction_share_a_download_window_in_either_order() {
    for viewer_first in [true, false] {
        for cancel_viewer in [true, false] {
            let mut e = active();
            open(&mut e, 77);
            post(&mut e, msg(77, 42));
            e.requests.clear();
            e.flush();
            let mut files = vec![];
            for viewer in [viewer_first, !viewer_first] {
                if viewer {
                    e.command(&json!({"cmd":"openCustomEmoji","chat":77,"id":42,"emoji":"123"}));
                } else {
                    e.command(&json!({"cmd":"emojiThumb","token":7,"emoji":"123","reaction":true,"animate":true}));
                }
                let meta = e.requests.pop().unwrap();
                assert_eq!(ty(&meta), "getCustomEmojiStickers");
                e.update(&json!({"@type":"stickers","@extra":meta["@extra"],"stickers":[
                    {"format":{"@type":"stickerFormatWebm"},"full_type":{"custom_emoji_id":"123"},
                     "sticker":{"id":12,"size":0,"expected_size":128}}
                ]}));
                let file = e.requests.pop().unwrap();
                assert_eq!(ty(&file), "downloadFile");
                assert_eq!(file["file_id"], 12);
                files.push(file);
            }
            assert_eq!(files[0]["offset"], files[1]["offset"]);
            assert_eq!(files[0]["limit"], files[1]["limit"]);
            assert_eq!(files[1]["limit"], 131072);
            assert_eq!(files[1]["priority"], 24);
            if cancel_viewer {
                e.cancel_media();
                assert!(!e.requests.iter().any(|r| ty(r) == "cancelDownloadFile"));
            }
            for file in files {
                e.update(
                    &json!({"@type":"file","@extra":file["@extra"],"id":12,"size":128,
                    "local":{"is_downloading_completed":true,"path":"/private/emoji"}}),
                );
            }
            let events = e.flush();
            assert!(events
                .iter()
                .any(|v| v["event"] == "emojiThumb" && v["path"] == "/private/emoji"));
            assert_eq!(events.iter().any(|v| v["event"] == "media"), !cancel_viewer);
            assert!(!events.iter().any(|v| v["event"] == "error"));
            assert!(e.file_consumers.is_empty());
        }
    }
}

#[test]
fn unknown_emoji_sizes_use_one_bounded_window_for_preview_and_viewer() {
    for (format, kind, reaction) in [
        ("stickerFormatWebp", "webp", true),
        ("stickerFormatTgs", "tgs", false),
        ("stickerFormatWebm", "webm", false),
    ] {
        for viewer_first in [true, false] {
            let mut e = active();
            for viewer in [viewer_first, !viewer_first] {
                if viewer {
                    e.download(json!({"file":12,"kind":kind,"size":0}), V::Null);
                } else {
                    e.command(&json!({"cmd":"emojiThumb","token":7,"emoji":"123",
                        "reaction":reaction,"animate":reaction}));
                    let meta = e.requests.pop().unwrap();
                    e.update(
                        &json!({"@type":"stickers","@extra":meta["@extra"],"stickers":[
                            {"format":{"@type":format},"full_type":{"custom_emoji_id":"123"},
                             "sticker":{"id":12,"size":0,"expected_size":0}}
                        ]}),
                    );
                }
            }
            assert_eq!(e.requests.len(), 2);
            for request in &e.requests {
                assert_eq!(request["file_id"], 12);
                assert_eq!(request["offset"], 0);
                assert_eq!(
                    request["limit"], 131072,
                    "{format}, viewer_first={viewer_first}"
                );
            }
            assert_eq!(e.requests[1]["priority"], 24);
        }
    }
}

#[test]
fn only_a_current_explicit_viewer_can_continue_beyond_the_preview_limit() {
    for cancel in [false, true] {
        let mut e = active();
        e.download(json!({"file":12,"kind":"tgs","size":0}), V::Null);
        let initial = e.requests.pop().unwrap();
        assert_eq!(initial["limit"], 131072);
        if cancel {
            e.cancel_media();
            e.requests.clear();
        }
        e.update(
            &json!({"@type":"file","@extra":initial["@extra"],"id":12,"size":200000,
            "local":{"is_downloading_completed":false,"downloaded_prefix_size":131072}}),
        );
        if cancel {
            assert!(e.requests.is_empty());
            continue;
        }
        let full = e.requests.pop().unwrap();
        assert_eq!(full["limit"], 2 * 1024 * 1024);
        assert_eq!(full["file_id"], 12);
        assert_eq!(full["@extra"][1], initial["@extra"][1]);
        // A late preview with stale size metadata must not interrupt the continuation.
        e.command(&json!({"cmd":"emojiThumb","token":8,"emoji":"123"}));
        let meta = e.requests.pop().unwrap();
        e.update(
            &json!({"@type":"stickers","@extra":meta["@extra"],"stickers":[
                {"format":{"@type":"stickerFormatTgs"},"full_type":{"custom_emoji_id":"123"},
                 "sticker":{"id":12,"size":0}}
            ]}),
        );
        assert!(e.requests.is_empty());
        assert!(e
            .events
            .iter()
            .any(|r| r["event"] == "emojiThumb" && r["token"] == 8 && r["path"] == ""));
        e.update(
            &json!({"@type":"file","@extra":full["@extra"],"id":12,"size":200000,
            "local":{"is_downloading_completed":true,"path":"/private/full"}}),
        );
        assert!(e.requests.is_empty());
        let events = e.flush();
        assert!(events
            .iter()
            .any(|r| r["event"] == "media" && r["path"] == "/private/full"));
        assert!(!events.iter().any(|r| r["event"] == "error"));
    }
}

#[test]
fn emoji_thumbnail_requests_are_bounded_and_use_static_thumbnail() {
    let mut e = active();
    e.command(&json!({"cmd":"emojiThumb","emoji":"123","token":17}));
    let meta = e.requests.last().unwrap().clone();
    assert_eq!(ty(&meta), "getCustomEmojiStickers");
    e.update(
        &json!({"@type":"stickers","@extra":meta["@extra"],"stickers":[{
        "format":{"@type":"stickerFormatTgs"},"full_type":{"custom_emoji_id":"123"},
        "thumbnail":{"format":{"@type":"thumbnailFormatWebp"},"file":{"id":12,"size":100}}}]}),
    );
    let file = e.requests.last().unwrap().clone();
    assert_eq!(ty(&file), "downloadFile");
    assert_eq!(file["file_id"], 12);
    assert_eq!(file["limit"], 131072);
    e.update(
        &json!({"@type":"file","@extra":file["@extra"],"id":12,"size":100,
        "local":{"is_downloading_completed":true,"path":"thumb.webp"}}),
    );
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "emojiThumb" && v["token"] == 17 && v["path"] == "thumb.webp"));
}

#[test]
fn emoji_without_thumbnail_requests_bounded_original() {
    for format in ["stickerFormatTgs", "stickerFormatWebm"] {
        let mut e = active();
        e.command(&json!({"cmd":"emojiThumb","emoji":"123","token":17}));
        let meta = e.requests.last().unwrap().clone();
        e.update(
            &json!({"@type":"stickers","@extra":meta["@extra"],"stickers":[{
            "format":{"@type":format},"full_type":{"custom_emoji_id":"123"},
            "sticker":{"id":42,"size":100}}]}),
        );
        let file = e.requests.last().unwrap().clone();
        assert_eq!(file["file_id"], 42);
        assert_eq!(file["limit"], 131072);
        e.update(
            &json!({"@type":"file","@extra":file["@extra"],"id":42,"size":100,
            "local":{"is_downloading_completed":true,"path":"asset"}}),
        );
        assert!(e
            .events
            .iter()
            .any(|v| v["event"] == "emojiThumb" && v["format"] == format));
    }
}

#[test]
fn custom_emoji_send_remaps_utf16_offsets_with_markdown() {
    let mut e = active();
    e.chat = 77;
    for (enabled, visible, offset) in [(true, "😀 A⭐ 🦀", 4), (false, "😀 **A⭐ 🦀**", 6)]
    {
        e.command(
            &json!({"cmd":"text","chat":77,"text":"😀 **A⭐ 🦀**","markdown":enabled,"token":1,
            "customEmoji":[{"offset":6,"length":1,"id":"9223372036854775807"},
                           {"offset":8,"length":2,"id":"123"}]}),
        );
        let formatted = &e.requests.last().unwrap()["input_message_content"]["text"];
        assert_eq!(formatted["text"], visible);
        let entities = array(&formatted["entities"]);
        if enabled {
            assert_eq!(ty(&entities[0]["type"]), "textEntityTypeBold");
        }
        let custom = &entities[usize::from(enabled)..];
        assert_eq!(custom.len(), 2);
        assert_eq!(custom[0]["offset"], offset);
        assert_eq!(custom[0]["length"], 1);
        assert_eq!(custom[0]["type"]["custom_emoji_id"], "9223372036854775807");
        assert_eq!(custom[1]["offset"], offset + 2);
        assert_eq!(custom[1]["length"], 2);
    }
}

#[test]
fn custom_emoji_set_exposes_full_type_identifier() {
    let mut e = active();
    e.chat = 77;
    e.command(&json!({"cmd":"emojiSet","chat":77,"set":"123"}));
    let req = e.requests.last().unwrap().clone();
    assert_eq!(ty(&req), "getStickerSet");
    e.update(&json!({"@type":"stickerSet","@extra":req["@extra"],"stickers":[{
        "emoji":"⭐","full_type":{"@type":"stickerFullTypeCustomEmoji","custom_emoji_id":"9223372036854775807"},
        "sticker":{"id":12}}]}));
    let event = e.events.iter().find(|v| v["event"] == "emojiSet").unwrap();
    assert_eq!(event["items"][0]["customId"], "9223372036854775807");
}

#[test]
fn installed_sticker_sets_preserve_int64_ids_and_ignore_stale_results() {
    let mut e = active();
    e.chat = 77;
    e.command(&json!({"cmd":"stickerSets","chat":77}));
    let request = e.requests.last().unwrap().clone();
    assert_eq!(ty(&request), "getInstalledStickerSets");
    e.update(&json!({"@type":"stickerSets","sets":[{"id":"9223372036854775807","title":"Pack"}],"@extra":request["@extra"]}));
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "stickerSets" && v["items"][0]["id"] == "9223372036854775807"));
    e.command(&json!({"cmd":"stickerSet","chat":77,"set":"9223372036854775807"}));
    let request = e.requests.last().unwrap().clone();
    assert_eq!(request["set_id"], "9223372036854775807");
    e.events.clear();
    e.generation += 1;
    e.update(&json!({"@type":"stickerSet","stickers":[],"@extra":request["@extra"]}));
    assert!(e.events.iter().all(|v| v["event"] != "stickers"));
}

#[test]
fn avatar_loads_only_on_request_and_rejects_replaced_photo() {
    let mut e = active();
    e.update(&json!({"@type":"updateChatPhoto","chat_id":77,"photo":{"small":{"id":12}}}));
    assert!(e.requests.iter().all(|v| ty(v) != "downloadFile"));
    e.command(&json!({"cmd":"avatar","id":77,"file":12,"token":7}));
    let req = e.requests.last().unwrap().clone();
    assert_eq!(ty(&req), "downloadFile");
    assert_eq!(req["file_id"], 12);
    e.update(&json!({"@type":"updateChatPhoto","chat_id":77,"photo":null}));
    e.update(&json!({"@type":"file","@extra":req["@extra"],"local":{"is_downloading_completed":true,"path":"old.jpg"}}));
    let event = e.events.iter().find(|v| v["event"] == "avatar").unwrap();
    assert_eq!(event["path"], "");
    assert_eq!(event["token"], 7);
    assert_eq!(e.chats[&77]["avatarFile"], 0);
}

#[test]
fn push_sleeps_only_in_background_and_resumes_with_signal_or_window() {
    let mut e = active();
    e.command(&json!({"cmd":"idle"}));
    e.flush();
    assert!(!e.network_paused);
    e.command(&json!({"cmd":"foreground","active":false}));
    e.uploads.insert((77, 1), "pending".into());
    e.command(&json!({"cmd":"idle"}));
    e.flush();
    assert!(!e.network_paused);
    e.uploads.clear();
    e.flush();
    assert!(e.network_paused);
    assert_eq!(ty(&e.requests.last().unwrap()["type"]), "networkTypeNone");
    e.command(&json!({"cmd":"wake"}));
    assert!(e
        .requests
        .iter()
        .any(|r| ty(&r["type"]) == "networkTypeOther"));
    assert!(!e.network_paused);
    e.command(&json!({"cmd":"idle"}));
    e.flush();
    e.command(&json!({"cmd":"foreground","active":true}));
    assert!(!e.network_paused);
}
#[test]
fn web_push_registration_and_revocation_use_the_same_type() {
    let mut e = active();
    e.command(
        &json!({"cmd":"push","web":true,"value":"https://host.example/a",
        "publicKey":"pk","authKey":"auth","token":"m","revision":"r"}),
    );
    let r = e.requests.last().unwrap().clone();
    assert_eq!(ty(&r["device_token"]), "deviceTokenWebPush");
    assert_eq!(r["device_token"]["p256dh_base64url"], "pk");
    assert_eq!(r["device_token"]["auth_base64url"], "auth");
    e.update(&json!({"@type":"pushReceiverId","id":0,"@extra":r["@extra"]}));
    assert_eq!(e.flush()[0]["revision"], "r");
    e.command(&json!({"cmd":"push","web":true,"value":""}));
    let d = &e.requests.last().unwrap()["device_token"];
    assert_eq!(ty(d), "deviceTokenWebPush");
    assert_eq!(d["endpoint"], "");
}
#[test]
fn push_before_auth_wakes_once_and_defers_inbox_until_visible() {
    let mut e = Engine::new(&json!({"background":true,"alerts":true}));
    e.command(&json!({"cmd":"wake"}));
    e.command(&json!({"cmd":"wake"}));
    state(&mut e, "Ready");
    assert_eq!(
        e.requests
            .iter()
            .filter(|v| v["name"] == "online" && v["value"]["value"] == false)
            .count(),
        1
    );
    e.command(&json!({"cmd":"wake"}));
    let wake = e.requests.last().unwrap();
    assert_eq!(wake["name"], "online");
    assert_eq!(wake["value"]["value"], false);
    assert!(!e
        .requests
        .iter()
        .any(|v| matches!(ty(v), "loadChats" | "loadActiveStories")));
    e.command(&json!({"cmd":"foreground","active":true}));
    e.command(&json!({"cmd":"foreground","active":true}));
    assert_eq!(
        e.requests.iter().filter(|v| ty(v) == "loadChats").count(),
        1
    );
}
#[test]
fn hidden_window_defers_snapshots_but_forwards_events() {
    let mut e = active();
    e.command(&json!({"cmd":"foreground","active":false}));
    add(&mut e, 89, 15);
    e.update(&json!({"@type":"updateCall","call":{"id":12}}));
    let events = e.flush();
    assert_eq!(events.len(), 1);
    assert_eq!(events[0]["event"], "call");
    assert!(e.flush().is_empty());
    e.command(&json!({"cmd":"foreground","active":true}));
    assert_eq!(e.flush()[0]["items"].as_array().unwrap().len(), 3);
    open(&mut e, 77);
    e.flush();
    e.command(&json!({"cmd":"foreground","active":false}));
    post(&mut e, msg(77, 8));
    assert!(e.flush().is_empty());
    e.command(&json!({"cmd":"foreground","active":true}));
    assert_eq!(e.flush()[0]["items"][0]["id"], 8);
}

fn state(e: &mut Engine, stage: &str) {
    e.update(&json!({"@type":"updateAuthorizationState","authorization_state":{"@type":format!("authorizationState{stage}")}}));
}
fn add(e: &mut Engine, id: i64, order: i64) {
    e.update(
        &json!({"@type":"updateNewChat","chat":{"id":id,"title":format!("Чат {id}"),
          "positions":[{"list":{"@type":"chatListMain"},"order":order.to_string()}],
          "type":{"@type":"chatTypePrivate","user_id":id}}}),
    );
}
mod auto_download;
mod bot_inline;
mod bot_login;
mod cache;
mod document_viewer;
mod group_call;
mod paid_reaction;
mod proxy_list;
mod quick_reaction;
mod resource_policy;
mod secret_media;
mod sign_in;
mod transfers;
mod wallet;

fn active() -> Engine {
    let mut e = Engine::new(&json!({"dir":"account-1","api":42,"hash":"private","key":"key"}));
    state(&mut e, "Ready");
    add(&mut e, 77, 9007199254740993);
    add(&mut e, 55, 9007199254740992);
    e.flush();
    e.requests.clear();
    e
}
#[test]
fn forum_topics_paginate_and_isolate_history_and_outgoing_messages() {
    let mut e = active();
    e.chats.get_mut(&77).unwrap()["supergroup"] = json!(42);
    e.command(&json!({"cmd":"open","id":77}));
    let lookup = e.requests.last().unwrap().clone();
    assert_eq!(ty(&lookup), "getSupergroup");
    e.update(&json!({"@type":"supergroup","id":42,"is_forum":true,"@extra":lookup["@extra"]}));
    let first = e.requests.last().unwrap().clone();
    assert_eq!(ty(&first), "getForumTopics");
    let generation = e.generation;
    let mut first_page = json!({"@type":"forumTopics","next_offset_date":4,"next_offset_message_id":40,
        "next_offset_forum_topic_id":2,"topics":[{"info":{"forum_topic_id":2,"name":"Topic"},"unread_count":3,
        "last_message":{"id":80}}],"@extra":first["@extra"]});
    e.update(&first_page);
    assert!(e
        .flush()
        .iter()
        .any(|v| v["event"] == "forum" && v["more"] == true));
    e.command(&json!({"cmd":"forumPage","chat":77,"generation":generation,"refresh":true}));
    first_page["@extra"] = e.requests.last().unwrap()["@extra"].clone();
    first_page["topics"]
        .as_array_mut()
        .unwrap()
        .push(json!({"info":{"forum_topic_id":1,"name":"General"}}));
    e.update(&json!({"@type":"updateForumTopicInfo","info":{"chat_id":77,"forum_topic_id":1,"is_hidden":true}}));
    e.update(&first_page);
    assert!(e
        .flush()
        .iter()
        .any(|v| v["event"] == "forum" && v["more"] == true && array(&v["items"]).len() == 1));
    e.update(
        &json!({"@type":"updateForumTopic","chat_id":77,"forum_topic_id":2,
        "last_read_inbox_message_id":0,"is_pinned":true}),
    );
    assert!(e
        .flush()
        .iter()
        .any(|v| v["event"] == "forum" && v["items"][0]["unread"] == 3));
    let mut incoming = msg(77, 82);
    incoming["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":2});
    incoming["date"] = json!(42);
    post(&mut e, incoming.clone());
    post(&mut e, incoming);
    e.update(
        &json!({"@type":"updateForumTopic","chat_id":77,"forum_topic_id":2,
        "last_read_inbox_message_id":80,"is_pinned":true}),
    );
    let remaining = e.requests.last().unwrap().clone();
    assert_eq!(ty(&remaining), "getForumTopic");
    e.update(
        &json!({"@type":"forumTopic","last_message":{"id":80},"last_read_inbox_message_id":80,
        "unread_count":0,"@extra":remaining["@extra"]}),
    );
    let remaining = e.requests.last().unwrap().clone();
    assert_eq!(remaining["@extra"][3], true);
    e.update(
        &json!({"@type":"forumTopic","last_message":{"id":82},"last_read_inbox_message_id":80,
        "unread_count":1,"@extra":remaining["@extra"]}),
    );
    assert!(e
        .flush()
        .iter()
        .any(|v| v["event"] == "forum" && v["items"][0]["unread"] == 1));
    e.command(&json!({"cmd":"forumPage","chat":77,"generation":generation}));
    let next = e.requests.last().unwrap().clone();
    assert_eq!(next["offset_forum_topic_id"], 2);
    e.command(&json!({"cmd":"forumOpen","chat":77,"id":2,"generation":generation}));
    let history = e.requests.last().unwrap().clone();
    assert_eq!(ty(&history), "getForumTopicHistory");
    assert_eq!(history["forum_topic_id"], 2);
    let mut first_topic = msg(77, 80);
    first_topic["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":2});
    let mut other_topic = msg(77, 81);
    other_topic["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":3});
    post(&mut e, first_topic);
    post(&mut e, other_topic);
    assert!(e.history.rows.contains_key(&80));
    assert!(!e.history.rows.contains_key(&81));
    let mut unread = msg(77, 83);
    unread["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":2});
    post(&mut e, unread);
    e.command(&json!({"cmd":"seen","chat":77,"ids":[80,81,83]}));
    assert_eq!(e.requests.last().unwrap()["message_ids"], json!([83]));
    assert_eq!(
        ty(&e.requests.last().unwrap()["source"]),
        "messageSourceForumTopicHistory"
    );
    e.command(&json!({"cmd":"text","chat":77,"topic":2,"text":"hi","token":1}));
    let send = e.requests.last().unwrap();
    assert_eq!(send["topic_id"]["forum_topic_id"], 2);
    e.update(
        &json!({"@type":"updateForumTopicInfo","info":{"chat_id":77,"forum_topic_id":2,
        "name":"New title","is_closed":true}}),
    );
    e.requests.clear();
    e.command(&json!({"cmd":"text","chat":77,"topic":2,"text":"closed","token":2}));
    assert!(e.requests.is_empty());
    e.update(&json!({"@type":"updateSupergroup","supergroup":{"id":42,
        "status":{"@type":"chatMemberStatusAdministrator","rights":{"can_manage_topics":true}}}}));
    e.command(&json!({"cmd":"text","chat":77,"topic":2,"text":"admin","token":3}));
    assert_eq!(ty(e.requests.last().unwrap()), "sendMessage");
    e.update(&json!({"@type":"updateForumTopicInfo","info":{"chat_id":77,"forum_topic_id":2,"is_hidden":true}}));
    assert_eq!(e.chat, 77);
    assert_eq!(e.topic_id(), 0);
    assert!(e
        .flush()
        .iter()
        .any(|v| v["event"] == "forum" && v["items"] == json!([])));
    e.requests.clear();
    e.command(&json!({"cmd":"text","chat":77,"topic":2,"text":"stale","token":4}));
    assert!(e.requests.is_empty());
}

fn open(e: &mut Engine, id: i64) -> V {
    e.command(&json!({"cmd":"open","id":id}));
    e.requests.last().unwrap()["@extra"].clone()
}
fn msg(chat: i64, id: i64) -> V {
    json!({"@type":"message","id":id,"chat_id":chat,"content":{"@type":"messageText","text":{"text":format!("№ {id} 🦀")}}})
}
fn post(e: &mut Engine, m: V) {
    e.update(&json!({"@type":"updateNewMessage","message":m}));
}

#[test]
fn folders_use_their_own_positions_and_ignore_stale_loads() {
    let mut e = active();
    e.update(&json!({"@type":"updateChatFolders","chat_folders":[{"id":7,"name":{"text":{"text":"Работа"}}}],"main_chat_list_position":1}));
    e.update(&json!({"@type":"updateChatPosition","chat_id":55,"position":{"list":{"@type":"chatListFolder","chat_folder_id":7},"order":"20"}}));
    e.update(&json!({"@type":"updateChatPosition","chat_id":77,"position":{"list":{"@type":"chatListFolder","chat_folder_id":7},"order":"10"}}));
    e.command(&json!({"cmd":"folder","id":7}));
    let event = e
        .flush()
        .into_iter()
        .find(|v| v["event"] == "chats")
        .unwrap();
    assert_eq!(event["items"][0]["id"], 55);
    assert_eq!(event["items"][1]["id"], 77);
    e.command(&json!({"cmd":"folder","id":-1}));
    e.update(&json!({"@type":"error","code":404,"@extra":["load",1]}));
    assert!(!e.list_end);
    assert!(e.loading_list);
    e.update(&json!({"@type":"error","code":404,"@extra":["load",2]}));
    assert!(e.list_end);
    assert!(!e.loading_list);
}

#[test]
fn folder_edit_round_trips_unexposed_settings() {
    let mut e = active();
    e.command(&json!({"cmd":"folderEdit","id":7}));
    assert_eq!(e.requests.last().unwrap()["@type"], "getChatFolder");
    let folder = json!({"@type":"chatFolder","name":{"@type":"chatFolderName","text":{"@type":"formattedText","text":"Work","entities":[]},"animate_custom_emoji":true},
        "icon":{"@type":"chatFolderIcon","name":"Work"},"color_id":3,"is_shareable":false,
        "pinned_chat_ids":[11],"included_chat_ids":[22],"excluded_chat_ids":[33],"exclude_muted":true});
    let mut response = folder.clone();
    response["@extra"] = json!(["folderEditor", 7]);
    e.update(&response);
    let event = e
        .flush()
        .into_iter()
        .find(|v| v["event"] == "folderEditor")
        .unwrap();
    assert_eq!(event["folder"]["pinned_chat_ids"], json!([11]));
    e.command(&json!({"cmd":"folderSave","id":7,"folder":folder}));
    let request = e.requests.last().unwrap();
    assert_eq!(request["@type"], "editChatFolder");
    assert_eq!(request["folder"]["excluded_chat_ids"], json!([33]));
    assert_eq!(request["folder"]["color_id"], 3);
}

#[test]
fn chat_cache_keeps_positions_from_other_lists() {
    let mut e = active();
    e.update(&json!({"@type":"updateChatFolders","chat_folders":[{"id":7}]}));
    add(&mut e, 77, 1);
    e.update(&json!({"@type":"updateChatPosition","chat_id":77,"position":{"list":{"@type":"chatListFolder","chat_folder_id":7},"order":"20"}}));
    for id in 1000..(1000 + CHAT_LIMIT as i64 + 1) {
        add(&mut e, id, id);
    }
    assert!(e.chats.contains_key(&77));
    e.command(&json!({"cmd":"folder","id":7}));
    let event = e
        .flush()
        .into_iter()
        .find(|v| v["event"] == "chats")
        .unwrap();
    assert_eq!(event["items"][0]["id"], 77);
    assert_eq!(event["more"], false); // A load is currently in flight.
}

#[test]
fn forward_origin_is_displayed_for_hidden_users_and_chats() {
    let mut e = active();
    open(&mut e, 77);
    for (id, origin, expected) in [
        (
            1,
            json!({"@type":"messageOriginHiddenUser","sender_name":"Скрытый автор"}),
            "Скрытый автор",
        ),
        (
            2,
            json!({"@type":"messageOriginChannel","chat_id":55}),
            "Чат 55",
        ),
        (
            3,
            json!({"@type":"messageOriginUser","sender_user_id":999}),
            "Пользователь",
        ),
    ] {
        let mut m = msg(77, id);
        m["forward_info"] = json!({"origin":origin});
        post(&mut e, m);
        assert_eq!(e.history.rows[&id]["forward"], expected);
    }
}

#[test]
fn forwarding_checks_properties_and_ignores_stale_and_null_results() {
    let mut e = active();
    open(&mut e, 77);
    post(&mut e, msg(77, 1));
    let generation = e.generation;
    e.command(&json!({"cmd":"forward","chat":77,"id":1,"target":55,"generation":generation}));
    let check = e.requests.last().unwrap().clone();
    assert_eq!(ty(&check), "getMessageProperties");
    e.update(
        &json!({"@type":"messageProperties","can_be_forwarded":false,"@extra":check["@extra"]}),
    );
    assert!(!e.requests.iter().any(|r| ty(r) == "forwardMessages"));
    e.command(&json!({"cmd":"forward","chat":77,"id":1,"target":55,"generation":generation}));
    let check = e.requests.last().unwrap().clone();
    e.update(
        &json!({"@type":"messageProperties","can_be_forwarded":true,"@extra":check["@extra"]}),
    );
    let request = e.requests.last().unwrap().clone();
    assert_eq!(ty(&request), "forwardMessages");
    e.update(&json!({"@type":"messages","messages":[null],"@extra":request["@extra"]}));
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "forwardResult" && v["ok"] == false));
    open(&mut e, 55);
    let count = e.requests.len();
    e.update(
        &json!({"@type":"messageProperties","can_be_forwarded":true,"@extra":check["@extra"]}),
    );
    assert_eq!(e.requests.len(), count);
}

#[test]
fn login_steps_and_encrypted_parameters() {
    let mut e = Engine::new(&json!({"dir":"account-3","api":42,"hash":"private","key":"key"}));
    state(&mut e, "WaitTdlibParameters");
    let p = e.requests.last().unwrap();
    assert_eq!(p["database_directory"], "account-3/db");
    assert_eq!(p["files_directory"], "account-3/files");
    assert_eq!(p["database_encryption_key"], "key");
    assert_eq!(p["use_file_database"], true);
    assert_eq!(p["use_chat_info_database"], true);
    assert_eq!(p["use_message_database"], true);
    assert_eq!(p["use_secret_chats"], true);
    assert!(e.params.is_null());
    for (stage, method) in [
        ("WaitPhoneNumber", "setAuthenticationPhoneNumber"),
        ("WaitCode", "checkAuthenticationCode"),
        ("WaitEmailAddress", "setAuthenticationEmailAddress"),
        ("WaitEmailCode", "checkAuthenticationEmailCode"),
        ("WaitPassword", "checkAuthenticationPassword"),
    ] {
        state(&mut e, stage);
        e.command(&json!({"cmd":"auth","value":" private "}));
        assert_eq!(ty(e.requests.last().unwrap()), method);
    }
    assert_eq!(e.requests.last().unwrap()["password"], " private ");
    assert!(!json!(e.flush()).to_string().contains("private"));
    state(&mut e, "Closed");
    assert!(e.closed);
}
#[test]
fn mtproxy_can_be_set_before_login_and_rejects_bad_ports() {
    let mut e = Engine::default();
    e.command(&json!({"cmd":"proxy","host":"test.invalid","secret":"xyz","port":"443"}));
    assert_eq!(e.requests[0]["proxy"]["type"]["@type"], "proxyTypeMtproto");
    assert_eq!(e.requests[0]["proxy"]["port"], 443);
    e.command(&json!({"cmd":"proxy","host":"test.invalid","secret":"xyz","port":"70000"}));
    assert_eq!(e.requests.len(), 1);
    assert_eq!(e.flush()[0]["event"], "error");
}
#[test]
fn positions_sort_as_int64_and_archive_removes_row() {
    let mut e = active();
    e.command(&json!({"cmd":"find","value":""}));
    assert_eq!(e.flush()[0]["items"][0]["id"], 77);
    e.update(&json!({"@type":"updateChatPosition","chat_id":77,"position":{"list":{"@type":"chatListMain"},"order":"0"}}));
    assert_eq!(e.flush()[0]["items"][0]["id"], 55);
}
#[test]
fn stale_history_and_deleted_messages_do_not_return() {
    let mut e = active();
    let old = open(&mut e, 55);
    let next = open(&mut e, 77);
    e.update(&json!({"@type":"messages","@extra":old,"messages":[msg(55,1)]}));
    assert!(e.history.rows.is_empty() && e.history.loading);
    e.update(
        &json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[3],"from_cache":false}),
    );
    e.update(&json!({"@type":"messages","@extra":next,"messages":[msg(77,2),msg(77,3)]}));
    assert_eq!(e.history.rows.len(), 1);
    assert_eq!(e.history.rows[&2]["text"], "№ 2 🦀");
    e.update(&json!({"@type":"updateMessageContent","chat_id":77,"message_id":2,"new_content":{"@type":"messageText","text":{"text":"правка"}}}));
    assert_eq!(e.history.rows[&2]["text"], "правка");
}
#[test]
fn bounded_timeline_paginates_and_returns_to_live_edge() {
    let mut e = active();
    let initial = open(&mut e, 77);
    let page: Vec<_> = (91..=130).rev().map(|id| msg(77, id)).collect();
    e.update(&json!({"@type":"messages","@extra":initial,"messages":page}));
    for id in 131..=220 {
        post(&mut e, msg(77, id));
    }
    assert_eq!(e.history.rows.len(), WINDOW);
    e.command(&json!({"cmd":"older"}));
    let req = e.requests.last().unwrap();
    assert_eq!(req["from_message_id"], 125);
    let older: Vec<_> = (86..=125).map(|id| msg(77, id)).collect();
    e.update(&json!({"@type":"messages","@extra":req["@extra"],"messages":older}));
    assert_eq!(e.history.rows.len(), WINDOW);
    assert!(e.history.detached);
    post(&mut e, msg(77, 221));
    assert_eq!(e.history.rows.first_key_value().unwrap().0, &86);
    e.command(&json!({"cmd":"latest"}));
    assert!(!e.history.detached && e.history.loading);
}
#[test]
fn visible_receipts_only_when_active_and_no_self_destruct_download() {
    let mut e = active();
    open(&mut e, 77);
    let mut temp = msg(77, 9);
    temp["self_destruct_type"] = json!({"@type":"messageSelfDestructTypeImmediately"});
    temp["content"] = json!({"@type":"messageVoiceNote","voice_note":{"voice":{"id":123}}});
    post(&mut e, temp);
    post(&mut e, msg(77, 8));
    e.command(
        &json!({"cmd":"media","id":9,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}),
    );
    assert!(e.requests.iter().all(|v| ty(v) != "downloadFile"));
    e.command(&json!({"cmd":"foreground","active":false}));
    let seen = json!({"cmd":"seen","chat":77,"ids":[8,9,10]});
    e.command(&seen);
    assert!(e.requests.iter().all(|v| ty(v) != "viewMessages"));
    e.command(&json!({"cmd":"foreground","active":true}));
    e.command(&seen);
    e.command(&seen);
    let views: Vec<_> = e
        .requests
        .iter()
        .filter(|v| ty(v) == "viewMessages")
        .collect();
    assert_eq!(views.len(), 1);
    assert_eq!(views[0]["message_ids"], json!([8]));
}
#[test]
fn rejected_text_always_releases_the_matching_composer() {
    let mut e = active();
    open(&mut e, 77);
    e.flush();
    e.requests.clear();
    for (chat, text) in [
        (77, "\u{00a0}".into()),
        (77, "🦀".repeat(2049)),
        (55, "wrong chat".into()),
    ] {
        e.command(&json!({"cmd":"text","chat":chat,"text":text,"token":48}));
        assert!(e
            .flush()
            .contains(&json!({"event":"sent","ok":false,"token":48,"chat":chat})));
    }
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"text","chat":77,"text":"Повтор","token":49}));
    assert_eq!(e.requests[0]["@extra"][0], "text");
    assert_eq!(e.requests[0]["@extra"][1], 77);
    assert_eq!(e.requests[0]["@extra"][2], 49);
    state(&mut e, "Closing");
    e.flush();
    e.command(&json!({"cmd":"text","chat":77,"text":"Поздно","token":50}));
    assert_eq!(
        e.flush()[0],
        json!({"event":"sent","ok":false,"token":50,"chat":77})
    );
}
#[test]
fn hidden_poll_questions_are_redacted_in_chat_list_previews() {
    let mut m = msg(77, 12);
    m["content"] = json!({"@type":"messagePoll","poll":{"question":{"text":"hidden",
        "entities":[{"offset":0,"length":6,"type":{"@type":"textEntityTypeSpoiler"}}]}}});
    assert_eq!(preview(&m), "Спойлер");
    m["content"]["poll"]["question"]["entities"] = json!([]);
    assert_eq!(preview(&m), "Опрос · hidden");
    m["ephemeral_content"] = json!({"@type":"ephemeralMessageContent"});
    assert_eq!(preview(&m), "Исчезающее сообщение");
}

#[test]
fn pinned_search_and_message_actions_follow_the_selected_topic() {
    let mut e = active();
    e.chats.get_mut(&77).unwrap()["supergroup"] = json!(42);
    let lookup = open(&mut e, 77);
    e.update(&json!({"@type":"supergroup","id":42,"is_forum":true,"@extra":lookup}));
    let page = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"forumTopics","@extra":page,"topics":[
        {"info":{"forum_topic_id":2,"name":"Задачи"}},{"info":{"forum_topic_id":3,"name":"Встречи"}}
    ]}));
    e.command(&json!({"cmd":"forumOpen","chat":77,"id":2,"generation":e.generation}));
    let generation = e.generation;
    let mut item = msg(77, 12);
    item["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":2});
    item["is_pinned"] = json!(true);
    post(&mut e, item.clone());
    let mut other = msg(77, 13);
    other["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":3});
    other["is_pinned"] = json!(true);
    e.command(&json!({"cmd":"sharedMedia","category":"pinned","chat":77,"generation":generation,"token":1}));
    let search = e.requests.pop().unwrap();
    assert_eq!(search["topic_id"], item["topic_id"]);
    e.update(
        &json!({"@type":"foundChatMessages","messages":[item,other],"@extra":search["@extra"]}),
    );
    assert_eq!(array(&e.events.last().unwrap()["items"]).len(), 1);
    e.update(
        &json!({"@type":"updateMessageIsPinned","chat_id":77,"message_id":13,"is_pinned":true}),
    );
    e.flush();
    let refresh = e.requests.pop().unwrap();
    assert_eq!(refresh["filter"]["@type"], "searchMessagesFilterPinned");
    assert_eq!(refresh["topic_id"], item["topic_id"]);
    e.update(
        &json!({"@type":"foundChatMessages","messages":[item,other],"@extra":refresh["@extra"]}),
    );
    assert_eq!(array(&e.events.last().unwrap()["items"]).len(), 1);
    e.command(
        &json!({"cmd":"pinMessage","id":12,"chat":77,"generation":generation,"pinned":false}),
    );
    let pin = e.requests.pop().unwrap();
    assert_eq!(ty(&pin), "getMessageProperties");
    e.command(&json!({"cmd":"selection","action":"copy","ids":[12],"chat":77,"generation":generation,"token":3}));
    let copy = e.requests.pop().unwrap();
    assert_eq!(ty(&copy), "getMessageProperties");
    e.update(
        &json!({"@type":"updateMessageIsPinned","chat_id":77,"message_id":12,"is_pinned":false}),
    );
    e.command(
        &json!({"cmd":"sharedMediaJump","chat":77,"generation":generation,"token":1,"id":12}),
    );
    assert!(
        !e.flush().iter().any(|ev| ev["focus"] == 12),
        "a removed pin is no longer a search hit"
    );
    e.command(&json!({"cmd":"back"}));
    e.command(&json!({"cmd":"forumOpen","chat":77,"id":3,"generation":e.generation}));
    assert_eq!(e.topic_id(), 3);
    e.requests.clear();
    e.events.clear();
    for req in [pin, copy] {
        e.update(
            &json!({"@type":"messageProperties","can_be_copied":true,"can_be_saved":true,
            "can_be_pinned":true,"@extra":req["@extra"]}),
        );
    }
    assert!(e.requests.is_empty());
    assert!(e.events.is_empty());
}

#[test]
fn scheduled_list_stays_in_the_selected_topic_and_ignores_old_results() {
    let mut e = active();
    e.chats.get_mut(&77).unwrap()["supergroup"] = json!(42);
    let lookup = open(&mut e, 77);
    e.update(&json!({"@type":"supergroup","id":42,"is_forum":true,"@extra":lookup}));
    let page = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"forumTopics","@extra":page,"topics":[
        {"info":{"forum_topic_id":2,"name":"Задачи"}},{"info":{"forum_topic_id":3,"name":"Встречи"}}
    ]}));
    e.command(&json!({"cmd":"forumOpen","chat":77,"id":2,"generation":e.generation}));
    let mut item = scheduled(77, 12, 300);
    item["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":2});
    let mut other = scheduled(77, 13, 400);
    other["topic_id"] = json!({"@type":"messageTopicForum","forum_topic_id":3});
    e.events.clear();
    for token in [1, 2] {
        e.command(&json!({"cmd":"scheduledList","chat":77,"generation":e.generation,"topic":2,"token":token}));
    }
    let fresh = e.requests.pop().unwrap();
    let old = e.requests.pop().unwrap();
    e.update(&json!({"@type":"messages","@extra":old["@extra"],"messages":[other]}));
    assert!(e.events.is_empty());
    e.update(&json!({"@type":"messages","@extra":fresh["@extra"],"messages":[other,item]}));
    let event = e.events.last().unwrap();
    assert_eq!(event["items"].as_array().unwrap().len(), 1);
    assert_eq!(event["items"][0]["id"], 12);
    e.requests.clear();
    e.command(&json!({"cmd":"cancelScheduled","chat":77,"generation":e.generation,"topic":2,"token":2,"id":13}));
    assert!(e.requests.is_empty());
}

#[test]
fn scheduled_list_is_separate_from_history_and_sorted_by_delivery_time() {
    let mut e = active();
    open(&mut e, 77);
    e.command(&json!({"cmd":"scheduledList","chat":77,"generation":e.generation,"token":9}));
    let request = e.requests.last().unwrap();
    assert_eq!(ty(request), "getChatScheduledMessages");
    assert_eq!(request["chat_id"], 77);
    let mut later = scheduled(77, 12, 300);
    later["content"]["text"]["entities"] = json!([{"type":{"@type":"textEntityTypeSpoiler"}}]);
    let mut incoming = scheduled(77, 15, 400);
    incoming["is_outgoing"] = json!(false);
    e.update(
        &json!({"@type":"messages","@extra":request["@extra"],"messages":[
            later, msg(77, 13), scheduled(55, 14, 100), incoming, scheduled(77, 11, 200)
        ]}),
    );
    let event = e.events.last().unwrap();
    assert_eq!(event["event"], "scheduledList");
    assert_eq!(event["token"], 9);
    assert_eq!(event["items"].as_array().unwrap().len(), 2);
    assert_eq!(event["items"][0]["id"], 11);
    assert_eq!(event["items"][0]["text"], "№ 11 🦀");
    assert_eq!(event["items"][1]["text"], "Спойлер");
    assert!(!event.to_string().contains("№ 12"));
    assert!(e.history.rows.is_empty());
}

fn scheduled(chat: i64, id: i64, date: i64) -> V {
    let mut m = msg(chat, id);
    m["is_outgoing"] = json!(true);
    m["scheduling_state"] = json!({"@type":"messageSchedulingStateSendAtDate","send_date":date});
    m
}

fn load_scheduled(e: &mut Engine, item: &V) {
    e.command(&json!({"cmd":"scheduledList","chat":77,"generation":e.generation,"token":9}));
    let request = e.requests.pop().unwrap();
    e.update(&json!({"@type":"messages","@extra":request["@extra"],"messages":[item]}));
}

fn select_scheduled(e: &mut Engine, item: &V) {
    load_scheduled(e, item);
    e.command(&json!({"cmd":"cancelScheduled","chat":77,"generation":e.generation,"token":9,"id":item["id"]}));
    assert_eq!(ty(e.requests.last().unwrap()), "getMessageProperties");
}

#[test]
fn reschedule_waits_for_permission_recheck_and_server_confirmation() {
    let mut e = active();
    open(&mut e, 77);
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    let item = scheduled(77, 12, 300);
    load_scheduled(&mut e, &item);
    e.events.clear();
    e.requests.clear();
    e.command(&json!({"cmd":"reschedule","chat":77,"generation":e.generation,"token":9,"id":12,"sendAt":date}));
    let check = e.requests.pop().unwrap();
    assert_eq!(ty(&check), "getMessageProperties");
    assert_eq!(check["message_id"], 12);
    e.update(&json!({"@type":"messageProperties","@extra":check["@extra"],"can_edit_scheduling_state":true}));
    let list = e.requests.pop().unwrap();
    assert_eq!(ty(&list), "getChatScheduledMessages");
    e.update(&json!({"@type":"messages","@extra":list["@extra"],"messages":[item]}));
    let edit = e.requests.pop().unwrap();
    assert_eq!(ty(&edit), "editMessageSchedulingState");
    assert_eq!(edit["chat_id"], 77);
    assert_eq!(edit["message_id"], 12);
    assert_eq!(
        edit["scheduling_state"],
        json!({"@type":"messageSchedulingStateSendAtDate","send_date":date,"repeat_period":0})
    );
    assert!(e.events.is_empty());
    e.update(&json!({"@type":"ok","@extra":edit["@extra"]}));
    let result = e.events.last().unwrap();
    assert_eq!(result["event"], "scheduledMoveResult");
    assert_eq!(result["token"], 9);
    assert_eq!(result["ok"], true);
}

#[test]
fn reschedule_never_sends_immediately_or_overwrites_a_changed_message() {
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    for case in [
        "expired", "repeat", "video", "denied", "changed", "offline", "stale",
    ] {
        let mut e = active();
        open(&mut e, 77);
        let mut item = scheduled(77, 12, 300);
        if case == "repeat" {
            item["scheduling_state"]["repeat_period"] = json!(86400);
        } else if case == "video" {
            item["scheduling_state"]["@type"] =
                json!("messageSchedulingStateSendWhenVideoProcessed");
        }
        load_scheduled(&mut e, &item);
        e.requests.clear();
        e.events.clear();
        e.command(
            &json!({"cmd":"reschedule","chat":77,"generation":e.generation,"token":9,
            "id":12,"sendAt":if case=="expired" {0} else {date}}),
        );
        if !matches!(case, "expired" | "repeat" | "video") {
            let check = e.requests.pop().unwrap();
            assert_eq!(ty(&check), "getMessageProperties");
            e.update(
                &json!({"@type":"messageProperties","@extra":check["@extra"],
                "can_be_deleted_for_all_users":true,"can_edit_scheduling_state":case!="denied"}),
            );
            if case != "denied" {
                let list = e.requests.pop().unwrap();
                if case == "changed" {
                    item["scheduling_state"]["send_date"] = json!(301);
                }
                e.update(&json!({"@type":"messages","@extra":list["@extra"],"messages":[item]}));
                if matches!(case, "offline" | "stale") {
                    let edit = e.requests.pop().unwrap();
                    assert_eq!(ty(&edit), "editMessageSchedulingState");
                    if case == "stale" {
                        open(&mut e, 55);
                        e.update(&json!({"@type":"ok","@extra":edit["@extra"]}));
                        assert!(!e.events.iter().any(|v| v["event"] == "scheduledMoveResult"));
                        continue;
                    }
                    e.update(&json!({"@type":"error","code":500,"@extra":edit["@extra"]}));
                }
            }
        }
        assert!(e.requests.is_empty(), "{case}");
        let result = e.events.last().unwrap();
        assert_eq!(result["event"], "scheduledMoveResult");
        assert_eq!(result["ok"], false, "{case}");
    }
}

#[test]
fn cancelling_uses_current_permissions_and_rechecks_the_scheduled_message() {
    for revoke in [true, false] {
        let mut e = active();
        open(&mut e, 77);
        let item = scheduled(77, 12, 300);
        select_scheduled(&mut e, &item);
        let permissions = e.requests.pop().unwrap();
        assert_eq!(permissions["message_id"], 12);
        e.update(
            &json!({"@type":"messageProperties","@extra":permissions["@extra"],
            "can_be_deleted_for_all_users":revoke,"can_be_deleted_only_for_self":!revoke}),
        );
        let fresh = e.requests.pop().unwrap();
        assert_eq!(ty(&fresh), "getChatScheduledMessages");
        e.update(&json!({"@type":"messages","@extra":fresh["@extra"],"messages":[scheduled(77, 13, 400),item]}));
        let delete = e.requests.pop().unwrap();
        assert_eq!(ty(&delete), "deleteMessages");
        assert_eq!(delete["chat_id"], 77);
        assert_eq!(delete["message_ids"], json!([12]));
        assert_eq!(delete["revoke"], revoke);
        e.update(&json!({"@type":"ok","@extra":delete["@extra"]}));
        let result = e.events.last().unwrap();
        assert_eq!(result["event"], "scheduledCancelResult");
        assert_eq!(result["ok"], true);
    }
}

#[test]
fn scheduled_cancel_refuses_edited_delivered_and_missing_messages() {
    let mut edited = scheduled(77, 12, 300);
    edited["content"]["text"]["text"] = json!("Другая встреча");
    for messages in [
        json!([edited]),
        json!([scheduled(77, 12, 400)]),
        json!([msg(77, 12)]),
        json!([]),
    ] {
        let mut e = active();
        open(&mut e, 77);
        select_scheduled(&mut e, &scheduled(77, 12, 300));
        let permissions = e.requests.pop().unwrap();
        e.update(&json!({"@type":"messageProperties","@extra":permissions["@extra"],"can_be_deleted_for_all_users":true}));
        let fresh = e.requests.pop().unwrap();
        e.update(&json!({"@type":"messages","@extra":fresh["@extra"],"messages":messages}));
        assert!(!e.requests.iter().any(|r| ty(r) == "deleteMessages"));
        let result = e.events.last().unwrap();
        assert_eq!(result["event"], "scheduledCancelResult");
        assert_eq!(result["ok"], false);
    }
}

#[test]
fn scheduled_cancel_requires_permission_and_the_original_chat() {
    let mut e = active();
    open(&mut e, 77);
    select_scheduled(&mut e, &scheduled(77, 12, 300));
    let permissions = e.requests.pop().unwrap();
    e.requests.clear();
    e.update(&json!({"@type":"messageProperties","@extra":permissions["@extra"]}));
    assert!(e.requests.is_empty());
    assert_eq!(e.events.last().unwrap()["ok"], false);
    select_scheduled(&mut e, &scheduled(77, 12, 300));
    let permissions = e.requests.pop().unwrap();
    open(&mut e, 55);
    e.requests.clear();
    e.update(&json!({"@type":"messageProperties","@extra":permissions["@extra"],"can_be_deleted_for_all_users":true}));
    assert!(e.requests.is_empty());
}

#[test]
fn scheduled_reply_is_hidden_until_telegram_delivers_it() {
    let mut e = active();
    open(&mut e, 77);
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    e.command(
        &json!({"cmd":"text","chat":77,"text":"**Утром**","reply":18,"sendAt":date,"token":42}),
    );
    let request = e.requests.last().unwrap();
    let schedule =
        json!({"@type":"messageSchedulingStateSendAtDate","send_date":date,"repeat_period":0});
    assert_eq!(ty(request), "sendMessage");
    assert_eq!(ty(&request["options"]), "messageSendOptions");
    assert_eq!(request["options"]["scheduling_state"], schedule);
    assert_eq!(request["reply_to"]["message_id"], 18);
    assert_eq!(request["input_message_content"]["text"]["text"], "Утром");
    let mut pending = msg(77, 33);
    pending["scheduling_state"] = schedule.clone();
    pending["sending_state"] = json!({"@type":"messageSendingStatePending"});
    let extra = request["@extra"].clone();
    post(&mut e, pending.clone());
    pending["@extra"] = extra;
    e.update(&pending);
    assert!(!e.events.iter().any(|v| v["event"] == "sent"));
    let mut queued = msg(77, 34);
    queued["scheduling_state"] = schedule;
    e.update(&json!({"@type":"updateMessageSendSucceeded","old_message_id":33,"message":queued}));
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "sent" && v["token"] == 42 && v["ok"] == true));
    assert!(e.history.rows.is_empty());
    let mut delivered = msg(77, 35);
    delivered["is_from_scheduled"] = json!(true);
    post(&mut e, delivered);
    assert!(e.history.rows.contains_key(&35));
}

#[test]
fn rejected_schedules_never_fall_back_to_immediate_send() {
    let mut e = active();
    open(&mut e, 77);
    e.requests.clear();
    let now = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs();
    for date in [now - 60, now + 5, now + 368 * 86400] {
        e.command(&json!({"cmd":"text","chat":77,"text":"Позже","sendAt":date,"token":date}));
        assert!(e
            .events
            .iter()
            .any(|v| v["event"] == "sent" && v["token"] == date && v["ok"] == false));
    }
    e.chats.get_mut(&77).unwrap()["secret"] = json!(1);
    e.command(&json!({"cmd":"text","chat":77,"text":"Секрет","sendAt":now+3600,"token":9}));
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "sent" && v["token"] == 9 && v["ok"] == false));
    assert!(e.requests.is_empty());
}

#[test]
fn scheduling_in_another_chat_does_not_replace_an_in_flight_request() {
    let mut e = active();
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    let mut responses = Vec::new();
    for chat in [77, 55] {
        open(&mut e, chat);
        e.command(&json!({"cmd":"text","chat":chat,"text":"Позже","sendAt":date,"token":chat}));
        let req = e.requests.last().unwrap();
        let mut m = msg(chat, 33);
        m["scheduling_state"] = req["options"]["scheduling_state"].clone();
        m["@extra"] = req["@extra"].clone();
        responses.push(m);
    }
    for m in responses {
        e.update(&m);
        assert!(e
            .events
            .iter()
            .any(|v| v["event"] == "sent" && v["token"] == m["chat_id"] && v["ok"] == true));
    }
}

#[test]
fn failed_schedule_matches_the_local_message_even_if_updates_arrive_first() {
    let mut e = active();
    open(&mut e, 77);
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    e.command(&json!({"cmd":"text","chat":77,"text":"Позже","sendAt":date,"token":73}));
    let req = e.requests.last().unwrap();
    let mut m = msg(77, 41);
    m["scheduling_state"] = req["options"]["scheduling_state"].clone();
    let extra = req["@extra"].clone();
    e.update(&json!({"@type":"updateMessageSendSucceeded","message":m,"old_message_id":40}));
    e.update(&json!({"@type":"updateMessageSendFailed","message":m,"old_message_id":41}));
    assert!(!e.events.iter().any(|v| v["event"] == "sent"));
    m["sending_state"] = json!({"@type":"messageSendingStatePending"});
    m["@extra"] = extra;
    e.update(&m);
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "sent" && v["token"] == 73 && v["ok"] == false));
    assert!(e.history.rows.is_empty());
}

#[test]
fn scheduled_uploads_keep_the_file_until_the_server_decides() {
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    for (kind, ok, early) in [
        ("photo", true, false),
        ("file", false, false),
        ("voice", true, true),
        ("videoNote", false, true),
    ] {
        let mut e = active();
        open(&mut e, 77);
        e.requests.clear();
        e.events.clear();
        e.command(&json!({"cmd":kind,"chat":77,"generation":e.generation,"reply":14,
            "file":"copy","duration":5,"length":240,"caption":"caption","silent":true,"sendAt":date}));
        let req = e.requests.pop().expect("upload request");
        assert_eq!(ty(&req), "sendMessage");
        assert_eq!(req["reply_to"]["message_id"], 14);
        assert_eq!(req["options"]["disable_notification"], true);
        assert_eq!(req["options"]["scheduling_state"]["send_date"], date);
        let mut pending = scheduled(77, 50, date as i64);
        pending["@extra"] = req["@extra"].clone();
        pending["sending_state"] = json!({"@type":"messageSendingStatePending"});
        let result = json!({"@type":if ok {"updateMessageSendSucceeded"}else{"updateMessageSendFailed"},
            "old_message_id":50,"message":scheduled(77,51,date as i64)});
        if early {
            e.update(&result);
        } else {
            e.update(&pending);
        }
        assert!(!e.events.iter().any(|v| v["event"] == "cleanup"));
        if early {
            e.update(&pending);
        } else {
            e.update(&result);
        }
        let mut actions = e.events.iter().filter(|v| v["path"] == "copy");
        let action = actions.next().unwrap();
        assert_eq!(action["event"], if ok { "cleanup" } else { "retryUpload" });
        if !ok {
            assert_eq!(action["kind"], kind);
            assert_eq!(action["reply"], 14);
            assert_eq!(action["caption"], "caption");
        }
        assert!(actions.next().is_none());
        assert!(e.history.rows.is_empty());
        assert!(e.uploads.is_empty() && e.pending_schedules.is_empty());
    }
}

#[test]
fn media_only_group_can_schedule_photos_but_cannot_send_text_or_revoked_media() {
    let mut e = active();
    open(&mut e, 77);
    e.requests.clear();
    let perms = json!({"can_send_basic_messages":false,"can_send_photos":true});
    let row = chat(&json!({"id":77,"type":{"@type":"chatTypeBasicGroup"},"permissions":perms}));
    assert_eq!(row["write"], false);
    assert_eq!(row["mediaOnly"]["photo"], true);
    e.chats.insert(77, row);
    let channel = chat(
        &json!({"id":77,"type":{"@type":"chatTypeSupergroup","is_channel":true},"permissions":perms}),
    );
    assert!(channel["mediaOnly"].is_null());
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,"permissions":perms}));
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    let photo = json!({"cmd":"photo","chat":77,"generation":e.generation,"file":"photo",
        "width":10,"height":10,"silent":true,"sendAt":date});
    e.command(&photo);
    let req = e.requests.pop().unwrap();
    assert_eq!(req["options"]["disable_notification"], true);
    assert_eq!(req["options"]["scheduling_state"]["send_date"], date);
    e.command(&json!({"cmd":"text","chat":77,"text":"no","silent":true}));
    e.command(
        &json!({"cmd":"file","chat":77,"generation":e.generation,"file":"doc","silent":true}),
    );
    assert!(e.requests.is_empty());
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,"permissions":{"can_send_basic_messages":false}}));
    assert!(e.chats[&77]["mediaOnly"].is_null());
    e.command(
        &json!({"cmd":"photo","chat":77,"generation":e.generation,"file":"second","silent":true}),
    );
    assert!(e.requests.is_empty());
}

#[test]
fn failed_scheduled_voice_returns_to_the_same_conversation_only() {
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    for changed in [false, true] {
        let mut e = active();
        open(&mut e, 77);
        e.command(&json!({"cmd":"voice","chat":77,"generation":e.generation,
            "file":"voice.ogg","duration":5,"reply":14,"sendAt":date}));
        let req = e.requests.pop().unwrap();
        if changed {
            open(&mut e, 55);
        }
        e.events.clear();
        e.update(&json!({"@type":"error","code":400,"@extra":req["@extra"]}));
        assert_eq!(e.events.iter().any(|e| e["event"] == "cleanup"), changed);
        let retry = e.events.iter().find(|e| e["event"] == "retryUpload");
        assert_eq!(retry.is_some(), !changed);
        if let Some(event) = retry {
            assert_eq!(event["path"], "voice.ogg");
            assert_eq!(event["duration"], 5);
            assert_eq!(event["reply"], 14);
        }
    }
}

#[test]
fn upload_options_reject_stale_secret_and_invalid_requests_without_fallback() {
    let mut e = active();
    open(&mut e, 77);
    e.requests.clear();
    let date = std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600;
    let c = json!({"cmd":"file","chat":77,"generation":e.generation,"file":"copy","silent":true});
    e.command(&c);
    let req = e.requests.pop().unwrap();
    assert_eq!(req["options"]["disable_notification"], true);
    assert!(req["options"].get("scheduling_state").is_none());
    assert_eq!(req["@extra"][0], "upload");
    for field in ["generation", "sendAt", "topic", "secret"] {
        let mut bad = c.clone();
        match field {
            "generation" => bad["generation"] = json!(e.generation + 1),
            "sendAt" => bad["sendAt"] = json!(date + 368 * 86400),
            "topic" => bad["topic"] = json!(7),
            _ => e.chats.get_mut(&77).unwrap()["secret"] = json!(1),
        }
        e.events.clear();
        e.command(&bad);
        assert!(e.requests.is_empty());
        let expected = if field == "sendAt" {
            "retryUpload"
        } else {
            "cleanup"
        };
        assert!(e
            .events
            .iter()
            .any(|v| v["event"] == expected && v["path"] == "copy"));
    }
}

#[test]
fn silent_send_applies_to_one_text_message() {
    let mut e = active();
    open(&mut e, 77);
    e.command(
        &json!({"cmd":"text","chat":77,"text":"**Привет**","reply":18,"silent":true,"token":1}),
    );
    let request = e.requests.last().unwrap();
    assert_eq!(ty(request), "sendMessage");
    assert_eq!(ty(&request["options"]), "messageSendOptions");
    assert_eq!(request["options"]["disable_notification"], true);
    assert_eq!(request["reply_to"]["message_id"], 18);
    assert_eq!(request["input_message_content"]["text"]["text"], "Привет");

    e.command(&json!({"cmd":"text","chat":77,"text":"Обычно","token":2}));
    let regular = e.requests.last().unwrap();
    assert_eq!(ty(regular), "sendMessage");
    assert!(regular.get("options").is_none());
}

#[test]
fn send_reply_and_ack_replace_local_id() {
    let mut e = active();
    open(&mut e, 77);
    e.command(&json!({"cmd":"text","chat":77,"text":"Привет!","reply":18,"token":1}));
    let r = e.requests.last().unwrap();
    assert_eq!(r["input_message_content"]["text"]["text"], "Привет!");
    assert_eq!(r["reply_to"]["message_id"], 18);
    let mut sent = msg(77, 33);
    sent["@extra"] = r["@extra"].clone();
    sent["sending_state"] = json!({"@type":"messageSendingStatePending"});
    e.update(&sent);
    e.update(
        &json!({"@type":"updateMessageSendSucceeded","message":msg(77,34),"old_message_id":33}),
    );
    assert!(!e.history.rows.contains_key(&33));
    assert_eq!(e.history.rows[&34]["pending"], false);
}
#[test]
fn visible_sticker_can_request_a_bounded_original_beside_its_thumbnail() {
    let mut e = active();
    open(&mut e, 77);
    for (i, format) in ["stickerFormatTgs", "stickerFormatWebm"].iter().enumerate() {
        let id = i as i64 + 1;
        let mut m = msg(77, id);
        m["content"] = json!({"@type":"messageSticker","sticker":{"format":{"@type":format},
            "sticker":{"id":12,"size":262144},"thumbnail":{"format":{"@type":"thumbnailFormatWebp"},
                "file":{"id":13,"size":1024}}}});
        post(&mut e, m);
        let media = &e.history.rows[&id]["media"];
        assert_eq!(media["preview"]["file"], 13);
        assert_eq!(media["motion"]["file"], 12);
        assert_eq!(media["motion"]["format"], *format);
        e.requests.clear();
        e.flush();
        e.command(&json!({"cmd":"stickerThumb","id":id,"file":12,"chat":77,"token":9}));
        let req = e.requests.pop().unwrap();
        assert_eq!(req["file_id"], 12);
        assert_eq!(req["limit"], 262144);
        e.update(
            &json!({"@type":"file","@extra":req["@extra"],"id":12,"size":262144,
            "local":{"is_downloading_completed":true,"path":"/private/12"}}),
        );
        let done = e.flush().pop().unwrap();
        assert_eq!(done["path"], "/private/12");
        assert_eq!(done["format"], *format);
    }
}

#[test]
fn sticker_motion_wins_over_a_duplicate_preview_and_rejects_stale_results() {
    let mut e = active();
    open(&mut e, 77);
    let mut sticker = msg(77, 42);
    sticker["content"] = json!({"@type":"messageSticker","sticker":{"format":{"@type":"stickerFormatTgs"},
        "sticker":{"id":12,"size":65536},"thumbnail":{"format":{"@type":"thumbnailFormatWebp"},
        "file":{"id":12,"size":65536}}}});
    post(&mut e, sticker);
    e.flush();
    e.requests.clear();
    e.command(&json!({"cmd":"stickerThumb","id":42,"file":12,"chat":77,"token":9}));
    let req = e.requests.pop().unwrap();
    assert_eq!(req["@extra"][4], "stickerFormatTgs");
    assert_eq!(req["limit"], 131072);
    e.update(
        &json!({"@type":"updateMessageContent","chat_id":77,"message_id":42,
        "new_content":{"@type":"messageText","text":{"text":"замена"}}}),
    );
    e.update(
        &json!({"@type":"file","@extra":req["@extra"],"id":12,"size":65536,
        "local":{"is_downloading_completed":true,"path":"/private/12"}}),
    );
    let result = e
        .flush()
        .into_iter()
        .find(|r| r["event"] == "stickerThumb")
        .unwrap();
    assert_eq!(result["path"], "");
}

#[test]
fn animations_download_only_on_tap_with_a_bound_and_a_separate_caption() {
    let mut e = active();
    open(&mut e, 77);
    for (mime, name, kind) in [
        ("image/gif", "a", "gif"),
        ("video/mp4", "a.gif", "gifVideo"),
        ("", "SAMPLE.GIF", "gif"),
        ("application/octet-stream", "clip.mp4", "gifVideo"),
    ] {
        let mut m = msg(77, 42);
        m["content"] = json!({"@type":"messageAnimation","animation":{"mime_type":mime,
            "file_name":name,"animation":{"id":12,"size":150}},"caption":{"text":"Подпись"}});
        e.requests.clear();
        post(&mut e, m);
        e.flush();
        assert!(!e.requests.iter().any(|r| ty(r) == "downloadFile"));
        e.command(&json!({"cmd":"media","id":42,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}));
        let req = e.requests.last().expect("GIF tap should start a download");
        assert_eq!(ty(req), "downloadFile");
        assert_eq!(req["file_id"], 12);
        assert_eq!(req["limit"], 16 * 1024 * 1024);
        let extra = req["@extra"].clone();
        e.update(&json!({"@type":"file","id":12,"size":150,"@extra":extra,
            "local":{"is_downloading_completed":true,"path":"/private/12"}}));
        let ready = e
            .flush()
            .into_iter()
            .find(|r| r["event"] == "media")
            .unwrap();
        assert_eq!(ready["kind"], kind);
        assert_eq!(ready["source"]["caption"], "Подпись");
    }
}

#[test]
fn animation_does_not_open_after_replacement_or_with_mismatched_downloads() {
    for reason in [
        "replaced",
        "oversize",
        "wrong_file",
        "spoiler",
        "large_before",
        "hidden",
    ] {
        let mut e = active();
        open(&mut e, 77);
        let mut m = msg(77, 42);
        m["content"] = json!({"@type":"messageAnimation","animation":{"mime_type":"image/gif",
            "animation":{"id":12,"size":150}},"caption":{"text":"hidden","entities":[
                {"offset":0,"length":6,"type":{"@type":"textEntityTypeSpoiler"}}]}});
        if reason == "large_before" {
            m["content"]["animation"]["animation"]["size"] = json!(16 * 1024 * 1024 + 1);
        }
        if reason == "hidden" {
            m["content"]["is_secret"] = json!(true);
        }
        post(&mut e, m);
        e.flush();
        e.requests.clear();
        e.command(&json!({"cmd":"media","id":42,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}));
        if matches!(reason, "large_before" | "hidden") {
            assert!(!e.requests.iter().any(|r| ty(r) == "downloadFile"));
            continue;
        }
        let req = e.requests.pop().unwrap();
        if reason == "replaced" {
            e.update(
                &json!({"@type":"updateMessageContent","chat_id":77,"message_id":42,
                "new_content":{"@type":"messageText","text":{"text":"edited"}}}),
            );
        }
        e.update(
            &json!({"@type":"file","@extra":req["@extra"],"id":if reason=="wrong_file"{11}else{12},
            "size":if reason=="oversize"{16*1024*1024+1}else{150},
            "local":{"is_downloading_completed":true,"path":"/private/12"}}),
        );
        let events = e.flush();
        let shown = events.iter().find(|r| r["event"] == "media");
        if reason == "spoiler" {
            assert_eq!(shown.unwrap()["source"]["caption"], "");
        } else {
            assert!(shown.is_none(), "{reason}");
            assert!(events
                .iter()
                .any(|r| r["event"] == "error" || r["event"] == "mediaCancelled"));
        }
    }
}

#[test]
fn tapping_music_builds_a_chat_queue_without_downloading_the_other_tracks() {
    let mut e = active();
    open(&mut e, 77);
    for (id, kind, save, size) in [
        (7, "messageAudio", true, 42),
        (3, "messageAudio", true, 41),
        (8, "messageAudio", false, 21),
        (6, "messageVoiceNote", true, 31),
        (10, "messageAudio", true, 64 * 1024 * 1024 + 1),
        (9, "messageAudio", true, 91),
    ] {
        let mut track = msg(77, id);
        track["can_be_saved"] = json!(save);
        track["content"] = json!({"@type":kind,"audio":{"audio":{"id":100+id,"size":size},
            "title":format!("Трек {id}"),"performer":"Исполнитель"},"caption":{"text":"Личная подпись"}});
        post(&mut e, track);
    }
    e.flush();
    e.requests.clear();
    let mut play =
        json!({"cmd":"media","playlist":true,"id":7,"chat":77,"generation":e.generation+1});
    e.command(&play);
    assert!(e.requests.is_empty() && e.events.is_empty());
    play["generation"] = json!(e.generation);
    e.command(&play);
    let queue = e
        .flush()
        .into_iter()
        .find(|r| r["event"] == "musicQueue")
        .unwrap();
    assert_eq!(queue["index"], 1);
    assert_eq!(queue["chat"], 77);
    assert_eq!(queue["generation"], e.generation);
    assert_eq!(
        array(&queue["tracks"])
            .iter()
            .map(|t| n(&t["id"]))
            .collect::<Vec<_>>(),
        [3, 7, 9]
    );
    assert_eq!(queue["tracks"][1]["title"], "Трек 7");
    assert_eq!(queue["tracks"][1]["performer"], "Исполнитель");
    assert!(!queue.to_string().contains("подпись"));
    assert!(e.requests.is_empty());
    play["id"] = json!(8);
    e.command(&play);
    assert_eq!(
        e.requests.last().unwrap()["file_id"],
        108,
        "private audio stays in the foreground viewer"
    );
    assert!(!e.events.iter().any(|r| r["event"] == "musicQueue"));
}

#[test]
fn audio_download_propagates_metadata_and_honors_limits_and_spoilers() {
    let mut e = active();
    open(&mut e, 77);
    let mut track = msg(77, 8);
    track["content"] = json!({
        "@type":"messageAudio",
        "audio":{"audio":{"id":12,"size":150},"title":"Трек","performer":"Артист"},
        "caption":{"text":"Описание"}
    });
    post(&mut e, track.clone());
    assert_eq!(
        e.history.rows[&8]["text"],
        "Аудио · Артист — Трек\nОписание"
    );
    e.command(
        &json!({"cmd":"media","id":8,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}),
    );
    let request = e.requests.last().unwrap();
    assert_eq!(ty(request), "downloadFile");
    assert_eq!(request["limit"], 64 * 1024 * 1024);
    let info = &request["@extra"][2];
    assert_eq!(info["kind"], "audio");
    assert_eq!(info["source"]["title"], "Трек");
    assert_eq!(info["source"]["performer"], "Артист");
    assert_eq!(info["source"]["caption"], "Описание");

    track["id"] = json!(9);
    track["content"]["caption"]["entities"] = json!([
        {"offset":0,"length":8,"type":{"@type":"textEntityTypeSpoiler"}}
    ]);
    post(&mut e, track.clone());
    e.command(
        &json!({"cmd":"media","id":9,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}),
    );
    let request = e.requests.last().unwrap();
    assert_eq!(ty(request), "downloadFile");
    assert_eq!(request["@extra"][2]["source"]["caption"], "");

    track["id"] = json!(10);
    track["content"]["audio"]["audio"]["size"] = json!(64 * 1024 * 1024 + 1);
    post(&mut e, track);
    e.requests.clear();
    e.command(&json!({"cmd":"media","id":10,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}));
    assert!(!e.requests.iter().any(|v| ty(v) == "downloadFile"));
}

#[test]
fn document_export_requires_fresh_permission_for_same_file() {
    let mut e = active();
    open(&mut e, 77);
    let mut m = msg(77, 8);
    m["content"] = json!({"@type":"messageDocument","document":{"document":{"id":12,"size":150},"file_name":"report.pdf"}});
    post(&mut e, m);
    e.flush();
    e.command(
        &json!({"cmd":"media","id":8,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}),
    );
    let check = e.requests.last().unwrap();
    assert_eq!(ty(check), "getMessageProperties");
    let tag = check["@extra"].clone();
    e.update(&json!({"@type":"messageProperties","can_be_saved":false,"@extra":tag}));
    assert_eq!(e.flush()[0]["event"], "error");
    assert!(!e.requests.iter().any(|v| ty(v) == "downloadFile"));
    e.update(&json!({"@type":"messageProperties","can_be_saved":true,"@extra":tag}));
    let get = e.requests.last().unwrap();
    assert_eq!(ty(get), "downloadFile");
    assert_eq!(get["file_id"], 12);
    assert_eq!(get["limit"], 33554432);
    e.update(&json!({"@type":"file","id":12,"@extra":get["@extra"],"local":{"is_downloading_completed":true,"path":"/tmp/test"}}));
    let event = e.flush().pop().unwrap();
    assert_eq!(event["source"]["name"], "report.pdf");
    e.command(
        &json!({"cmd":"export","id":8,"file":12,"chat":77,"ticket":567,
        "generation":event["source"]["generation"],"topic":event["source"]["topic"]}),
    );
    let second = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"messageProperties","can_be_saved":true,"@extra":second}));
    assert_eq!(e.flush()[0], json!({"event":"export","ticket":567}));
    e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[8]}));
    e.update(&json!({"@type":"messageProperties","can_be_saved":true,"@extra":second}));
    assert!(!e.flush().iter().any(|v| v["event"] == "export"));
}
#[test]
fn timer_only_targets_selected_secret_chat_and_text_can_be_read() {
    let mut e = active();
    open(&mut e, 77);
    e.command(&json!({"cmd":"timer","chat":77,"seconds":10}));
    assert!(!e
        .requests
        .iter()
        .any(|v| ty(v) == "setChatMessageAutoDeleteTime"));
    e.update(&json!({"@type":"updateNewChat","chat":{"id":90,"type":{"@type":"chatTypeSecret","secret_chat_id":4}}}));
    open(&mut e, 90);
    e.command(&json!({"cmd":"timer","chat":90,"seconds":10}));
    assert_eq!(e.requests.last().unwrap()["message_auto_delete_time"], 10);
    e.update(&json!({"@type":"updateChatMessageAutoDeleteTime","chat_id":90,"message_auto_delete_time":10}));
    let mut m = msg(90, 23);
    m["self_destruct_type"] =
        json!({"@type":"messageSelfDestructTypeTimer","self_destruct_time":10});
    post(&mut e, m);
    let screen = e.flush().pop().unwrap();
    assert_eq!(screen["chat"]["timer"], 10);
    assert_eq!(screen["items"][0]["text"], "№ 23 🦀");
    assert_eq!(screen["items"][0]["timed"], true);
    e.command(&json!({"cmd":"seen","chat":90,"ids":[23]}));
    assert_eq!(ty(e.requests.last().unwrap()), "viewMessages");
}
#[test]
fn background_start_stays_offline_and_registers_only_selected_endpoint() {
    let mut e = Engine::new(&json!({"background":true,"alerts":true}));
    state(&mut e, "Ready");
    assert!(e
        .requests
        .iter()
        .any(|r| r["name"] == "online" && r["value"]["value"] == false));
    e.requests.clear();
    e.command(&json!({"cmd":"push","value":"http://bad","token":"m"}));
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"push","value":"https://host.example/a","token":"m"}));
    let req = &e.requests[0];
    assert_eq!(ty(req), "registerDevice");
    assert_eq!(ty(&req["device_token"]), "deviceTokenSimplePush");
    assert_eq!(req["device_token"]["endpoint"], "https://host.example/a");
    e.update(&json!({"@type":"pushReceiverId","id":123,"@extra":req["@extra"]}));
    assert!(e.flush().contains(
        &json!({"event":"push","ok":true,"retryable":false,"token":"m","revision":null})
    ));
    e.command(&json!({"cmd":"push","value":""}));
    assert_eq!(e.requests.last().unwrap()["device_token"]["endpoint"], "");
}
#[test]
fn push_registration_retries_rate_limits_and_server_errors() {
    let mut e = active();
    let command = json!({"cmd":"push","value":"https://host.example/a","token":"token","revision":"revision"});
    for (code, retryable) in [
        (500, true),
        (502, true),
        (400, false),
        (401, false),
        (403, false),
        (429, true),
    ] {
        e.command(&command);
        let tag = e.requests.last().unwrap()["@extra"].clone();
        e.update(&json!({"@type":"error","code":code,"message":"synthetic","@extra":tag}));
        assert_eq!(e.flush()[0]["retryable"], retryable, "error {code}");
    }
    e.command(&command);
    let tag = e.requests.last().unwrap()["@extra"].clone();
    e.update(
        &json!({"@type":"error","code":429,"message":"Too Many Requests: retry after 90",
        "@extra":tag}),
    );
    let response = e.flush().pop().unwrap();
    assert_eq!(response["retryAfter"], 90);
    assert!(!response.to_string().contains("Too Many Requests"));
}
#[test]
fn deletion_checks_permissions_again_and_ignores_stale_chat() {
    let mut e = active();
    open(&mut e, 77);
    post(&mut e, msg(77, 8));
    e.flush();
    e.command(&json!({"cmd":"deleteChoices","chat":77,"id":8,"token":4}));
    let check = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"messageProperties","can_be_deleted_only_for_self":true,"can_be_deleted_for_all_users":false,"@extra":check}));
    let choices = e.flush();
    assert!(choices
        .iter()
        .any(|v| v["event"] == "deleteChoices" && v["local"] == true && v["all"] == false));
    e.requests.clear();
    e.command(
        &json!({"cmd":"deleteMessage","chat":77,"id":8,"generation":e.generation,"revoke":true}),
    );
    let confirm = e.requests.last().unwrap()["@extra"].clone();
    e.requests.clear();
    e.update(
        &json!({"@type":"messageProperties","can_be_deleted_for_all_users":false,"@extra":confirm}),
    );
    assert!(!e.requests.iter().any(|v| ty(v) == "deleteMessages"));
    e.command(
        &json!({"cmd":"deleteMessage","chat":77,"id":8,"generation":e.generation,"revoke":false}),
    );
    let confirm = e.requests.last().unwrap()["@extra"].clone();
    e.requests.clear();
    e.update(
        &json!({"@type":"messageProperties","can_be_deleted_only_for_self":true,"@extra":confirm}),
    );
    assert!(e
        .requests
        .iter()
        .any(|v| ty(v) == "deleteMessages" && v["revoke"] == false));
    e.requests.clear();
    open(&mut e, 55);
    e.update(
        &json!({"@type":"messageProperties","can_be_deleted_only_for_self":true,"@extra":confirm}),
    );
    assert!(!e.requests.iter().any(|v| ty(v) == "deleteMessages"));
}
#[test]
fn closing_window_releases_open_chat_and_copy_checks_permissions() {
    let mut e = active();
    open(&mut e, 77);
    post(&mut e, msg(77, 8));
    e.flush();
    e.command(&json!({"cmd":"copy","id":8,"chat":77}));
    let req = e.requests.last().unwrap();
    assert_eq!(ty(req), "getMessageProperties");
    let tag = req["@extra"].clone();
    e.update(&json!({"@type":"messageProperties","can_be_copied":false,"can_be_saved":true,"@extra":tag}));
    assert_eq!(e.flush()[0]["event"], "error");
    e.update(&json!({"@type":"messageProperties","can_be_copied":true,"can_be_saved":false,"@extra":tag}));
    assert_eq!(e.flush()[0]["event"], "error");
    e.update(
        &json!({"@type":"messageProperties","can_be_copied":true,"can_be_saved":true,"@extra":tag}),
    );
    assert_eq!(e.flush()[0]["event"], "copied");
    e.requests.clear();
    e.command(&json!({"cmd":"foreground","active":false}));
    assert_eq!(ty(&e.requests[0]), "closeChat");
    e.command(&json!({"cmd":"foreground","active":true}));
    assert!(e.requests.iter().any(|v| ty(v) == "openChat"));
}
#[test]
fn alerts_are_opt_in_background_only_and_never_contain_chat_data() {
    let mut e = active();
    let mut item = json!({"@type":"updateNotificationGroup","notification_group_id":12,"chat_id":55,
      "notification_sound_id":"-1","total_count":2,"type":{"@type":"notificationGroupTypeMessages"},
      "added_notifications":[{"id":100,"is_silent":false,"type":{"@type":"notificationTypeNewMessage","message":msg(55,123)}}]});
    e.command(&json!({"cmd":"foreground","active":false}));
    e.update(&item);
    assert!(e.flush().is_empty());
    e.command(&json!({"cmd":"alerts","enabled":true}));
    let option = e.requests.last().unwrap();
    assert_eq!(option["name"], "notification_group_count_max");
    assert_eq!(option["value"]["value"], 8);
    e.update(&item);
    assert_eq!(
        e.flush(),
        vec![
            json!({"event":"alert","group":12,"count":2,"silent":false,"added":true,"ids":[100],"audibleIds":[100]})
        ]
    );
    item["added_notifications"][0]["is_silent"] = json!(true);
    e.update(&item);
    assert_eq!(e.flush()[0]["silent"], true);
    item["added_notifications"] = json!([]);
    item["total_count"] = json!(0);
    e.update(&item);
    assert_eq!(e.flush()[0]["count"], 0);
    e.command(&json!({"cmd":"foreground","active":true}));
    e.update(&item);
    assert!(e.flush().is_empty());
}
#[test]
fn alert_events_identify_only_new_message_notifications_without_chat_data() {
    let mut e = active();
    e.command(&json!({"cmd":"foreground","active":false}));
    e.command(&json!({"cmd":"alerts","enabled":true}));
    let mut item = json!({"@type":"updateNotificationGroup","notification_group_id":12,"chat_id":55,
        "notification_sound_id":"-1","total_count":1,"type":{"@type":"notificationGroupTypeMessages"},
        "added_notifications":[{"id":101,"is_silent":false,"type":{"@type":"notificationTypeNewMessage","message":msg(55,123)}},
            {"id":102,"is_silent":false,"type":{"@type":"notificationTypeNewCall"}}]});
    e.update(&item);
    assert_eq!(
        e.flush(),
        vec![
            json!({"event":"alert","group":12,"count":1,"silent":false,"added":true,"ids":[101],"audibleIds":[101]})
        ]
    );
    item["added_notifications"][0]["id"] = json!(103);
    e.update(&item);
    assert_eq!(e.flush()[0]["ids"], json!([103]));
}
#[test]
fn restart_rebinds_queued_uploads_and_only_sweeps_unclaimed_old_copies() {
    let mut e = Engine::new(
        &json!({"pending":[{"path":"voice.ogg","stale":true},{"path":"doc","stale":false},
        {"path":"story.jpg","stale":true},{"path":"orphan","stale":true},{"path":"recent","stale":false},
        {"path":"busy","stale":true}]}),
    );
    state(&mut e, "Ready");
    assert!(e
        .requests
        .iter()
        .any(|r| ty(r) == "setAlarm" && r["seconds"] == 60.0));
    for (id, content) in [
        (
            800,
            json!({"@type":"messageVoiceNote","voice_note":{"voice":{"local":{"path":"voice.ogg"}}}}),
        ),
        (
            801,
            json!({"@type":"messageDocument","document":{"document":{"local":{"path":"doc"}}}}),
        ),
    ] {
        post(
            &mut e,
            json!({"id":id,"chat_id":77,"content":content,"sending_state":{"@type":"messageSendingStatePending"}}),
        );
    }
    e.update(&json!({"@type":"updateStory","story":{"id":900,"poster_chat_id":9,"is_being_posted":true,
        "content":{"@type":"storyContentPhoto","photo":{"sizes":[{"photo":{"local":{"path":"story.jpg"}}}]}}}}));
    e.update(&json!({"@type":"updateFile","file":{"local":{"path":"busy"},"remote":{"is_uploading_active":true}}}));
    e.flush();
    e.update(&json!({"@type":"ok","@extra":["sweep"]}));
    assert_eq!(e.flush(), vec![json!({"event":"cleanup","path":"orphan"})]);
    e.update(
        &json!({"@type":"updateMessageSendSucceeded","old_message_id":800,"message":msg(77,10)}),
    );
    e.update(&json!({"@type":"updateMessageSendFailed","old_message_id":801,"message":msg(77,11)}));
    e.update(&json!({"@type":"updateStoryPostSucceeded","old_story_id":900,"story":{"poster_chat_id":9,"id":2}}));
    let cleaned: Vec<_> = e
        .flush()
        .into_iter()
        .filter(|v| v["event"] == "cleanup")
        .map(|v| v["path"].clone())
        .collect();
    assert_eq!(
        cleaned,
        vec![json!("voice.ogg"), json!("doc"), json!("story.jpg")]
    );
    assert!(e.uploads.is_empty() && e.story_uploads.is_empty());
}
#[test]
fn voice_file_is_kept_until_terminal_update() {
    let mut e = active();
    open(&mut e, 77);
    e.command(&json!({"cmd":"voice","chat":77,"file":"voice.ogg","duration":5}));
    let req = e.requests.last().unwrap();
    assert_eq!(
        req["input_message_content"]["voice_note"]["voice_note"]["path"],
        "voice.ogg"
    );
    e.update(&json!({"@type":"message","id":5,"chat_id":77,"@extra":req["@extra"],"sending_state":{"@type":"messageSendingStatePending"}}));
    assert_eq!(e.uploads.len(), 1);
    e.command(&json!({"cmd":"back"}));
    e.update(&json!({"@type":"updateMessageSendSucceeded","old_message_id":5,"message":msg(77,9)}));
    assert!(e.uploads.is_empty());
    assert!(e.flush().iter().any(|e| e["event"] == "cleanup"));
}
#[test]
fn video_note_request_and_validation() {
    let mut e = active();
    open(&mut e, 77);
    e.command(&json!({"cmd":"videoNote","chat":77,"file":"note.mp4","duration":60,"length":640,"reply":42}));
    let req = e.requests.last().unwrap();
    let note = &req["input_message_content"];
    assert_eq!(ty(note), "inputMessageVideoNote");
    assert_eq!(note["video_note"]["video_note"]["path"], "note.mp4");
    assert_eq!(note["video_note"]["duration"], 60);
    assert_eq!(note["video_note"]["length"], 640);
    assert_eq!(req["reply_to"]["message_id"], 42);
    e.requests.clear();
    e.command(&json!({"cmd":"videoNote","chat":77,"file":"bad.mp4","duration":61,"length":640}));
    assert!(e.requests.is_empty());
    assert!(e
        .flush()
        .iter()
        .any(|v| v["event"] == "cleanup" && v["path"] == "bad.mp4"));
    let info =
        crate::model::media(&json!({"@type":"messageVideoNote","video_note":{"video":{"id":123}}}));
    assert_eq!(info["kind"], "videoNote");
    assert_eq!(info["file"], 123);
}
#[test]
fn photo_document_and_legacy_voice_obey_destination_and_cleanup() {
    let mut e = active();
    open(&mut e, 77);
    for (command, expected) in [
        ("photo", "inputMessagePhoto"),
        ("file", "inputMessageDocument"),
        ("voice", "inputMessageVoiceNote"),
    ] {
        e.command(
            &json!({"cmd":command,"chat":77,"file":"local.m4a","height":600,"width":800,
            "reply":42,"caption":"Снимок","duration":5}),
        );
        let req = e.requests.last().unwrap();
        let content = &req["input_message_content"];
        assert_eq!(req["chat_id"], 77);
        assert_eq!(req["reply_to"]["message_id"], 42);
        assert_eq!(ty(content), expected);
        if command == "voice" {
            assert_eq!(content["voice_note"]["voice_note"]["path"], "local.m4a");
        } else {
            assert_eq!(content["caption"]["text"], "Снимок");
            let field = if command == "file" {
                "document"
            } else {
                "photo"
            };
            assert_eq!(content[field][field]["path"], "local.m4a");
        }
        e.update(&json!({"@type":"error","code":400,"message":"CHAT_WRITE_FORBIDDEN","@extra":req["@extra"]}));
        assert!(e
            .flush()
            .iter()
            .any(|v| v["event"] == "cleanup" && v["path"] == "local.m4a"));
    }
    e.requests.clear();
    e.command(&json!({"cmd":"photo","chat":55,"file":"wrong.jpg"}));
    assert!(e.requests.is_empty());
    assert_eq!(e.flush()[0]["path"], "wrong.jpg");
}
#[test]
fn story_requires_eligibility_and_explicit_post_for_current_user() {
    let mut e = active();
    e.update(&json!({"@type":"user","id":9,"@extra":["me"]}));
    e.command(&json!({"cmd":"checkStory","token":33}));
    let req = e.requests.last().unwrap();
    assert_eq!(req["user_id"], 9);
    e.update(&json!({"@type":"chat","id":9,"@extra":req["@extra"]}));
    let check = e.requests.last().unwrap();
    assert_eq!(ty(check), "canPostStory");
    let tag = check["@extra"].clone();
    e.update(&json!({"@type":"canPostStoryResultPremiumNeeded","@extra":tag}));
    assert!(!e.flush().iter().any(|v| v["event"] == "pickStory"));
    e.update(&json!({"@type":"canPostStoryResultOk","@extra":tag}));
    assert_eq!(
        e.flush()[0],
        json!({"event":"pickStory","owner":9,"token":33})
    );
    e.command(&json!({"cmd":"postStory","owner":8,"file":"wrong.jpg"}));
    assert!(!e.requests.iter().any(|v| ty(v) == "postStory"));
    assert_eq!(e.flush()[0]["path"], "wrong.jpg");
    e.command(&json!({"cmd":"postStory","owner":9,"file":"story.jpg","caption":"Кадр"}));
    let post = e.requests.last().unwrap();
    assert_eq!(ty(post), "postStory");
    assert_eq!(post["chat_id"], 9);
    assert_eq!(post["content"]["photo"]["path"], "story.jpg");
    assert_eq!(
        ty(&post["privacy_settings"]),
        "storyPrivacySettingsContacts"
    );
    assert_eq!(post["active_period"], 86400);
    assert_eq!(post["is_posted_to_chat_page"], false);
    assert_eq!(post["protect_content"], true);
    e.update(&json!({"@type":"story","id":41,"poster_chat_id":9,"is_being_posted":true,"@extra":post["@extra"]}));
    assert!(e.flush().is_empty());
    e.update(&json!({"@type":"updateStoryPostSucceeded","story":{"id":17,"poster_chat_id":9},"old_story_id":41}));
    let result = e.flush();
    assert_eq!(result[0]["path"], "story.jpg");
    assert_eq!(result[1]["event"], "storyPosted");
    assert!(e.story_uploads.is_empty());
}
#[test]
fn failed_story_deletes_draft_and_never_reports_success() {
    let mut e = active();
    e.update(&json!({"@type":"user","id":9,"@extra":["me"]}));
    e.command(&json!({"cmd":"postStory","owner":9,"file":"story.jpg"}));
    let post = e.requests.last().unwrap();
    e.update(&json!({"@type":"story","id":42,"is_being_posted":true,"@extra":post["@extra"]}));
    e.flush();
    e.update(&json!({"@type":"updateStoryPostFailed","story":{"id":42,"poster_chat_id":9}}));
    assert_eq!(
        e.flush().iter().map(|v| s(&v["event"])).collect::<Vec<_>>(),
        ["cleanup", "error"]
    );
}
#[test]
fn username_search_only_on_explicit_submit_and_ignores_stale_results() {
    let mut e = active();
    e.command(&json!({"cmd":"find","value":"@name"}));
    assert_eq!(ty(e.requests.last().unwrap()), "searchChats");
    e.command(&json!({"cmd":"public","value":"@name"}));
    let public = e.requests.last().unwrap();
    assert_eq!(ty(public), "searchPublicChat");
    assert_eq!(public["username"], "name");
    e.update(&json!({"@type":"chat","id":92,"title":"Name","@extra":["public","@name"]}));
    e.update(&json!({"@type":"chats","chat_ids":[55],"@extra":["find","@name"]}));
    assert_eq!(e.flush()[0]["items"][0]["id"], 92);
    e.command(&json!({"cmd":"find","value":"@new"}));
    e.update(&json!({"@type":"chat","id":92,"@extra":["public","@name"]}));
    assert!(e.results.is_empty());
}
#[test]
fn animated_emoji_uses_its_text_and_requests_only_its_current_preview() {
    let mut e = active();
    open(&mut e, 77);
    let mut m = msg(77, 42);
    m["content"] = json!({"@type":"messageAnimatedEmoji","emoji":"👍",
        "animated_emoji":{"sticker":{"emoji":"👍","format":{"@type":"stickerFormatTgs"},
        "sticker":{"id":6,"size":65536},"thumbnail":{"format":{"@type":"thumbnailFormatWebp"},
        "file":{"id":7,"size":4000}}}}});
    post(&mut e, m);
    let row = &e.history.rows[&42];
    assert_eq!(row["text"], "👍");
    assert_eq!(row["media"]["preview"]["file"], 7);
    assert_eq!(row["media"]["file"], 6);
    e.requests.clear();
    e.command(&json!({"cmd":"stickerThumb","chat":77,"id":42,"file":6,"token":1}));
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"stickerThumb","chat":77,"id":42,"file":7,"token":2}));
    let request = e.requests.last().unwrap().clone();
    assert_eq!(ty(&request), "downloadFile");
    assert_eq!(n(&request["file_id"]), 7);
    e.update(
        &json!({"@type":"file","id":7,"size":4000,"local":{"is_downloading_completed":true,
        "path":"thumb.webp"},"@extra":request["@extra"]}),
    );
    assert!(e
        .flush()
        .iter()
        .any(|v| v["event"] == "stickerThumb" && v["token"] == 2 && v["path"] == "thumb.webp"));
}

#[test]
fn sticker_download_is_explicit_and_cancel_ignores_late_completion() {
    let mut e = active();
    open(&mut e, 77);
    let mut m = msg(77, 19);
    m["content"] = json!({"@type":"messageSticker","sticker":{"format":{"@type":"stickerFormatTgs"},"sticker":{"id":20,"size":65536}}});
    post(&mut e, m);
    assert!(e.requests.iter().all(|v| ty(v) != "downloadFile"));
    e.command(&json!({"cmd":"media","id":19,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}));
    let tag = e.requests.last().unwrap()["@extra"].clone();
    assert_eq!(tag[2]["kind"], "tgs");
    e.command(&json!({"cmd":"cancel"}));
    e.update(&json!({"@type":"file","@extra":tag,"local":{"is_downloading_completed":true,"path":"s.tgs"}}));
    assert!(e.flush().iter().all(|v| v["event"] != "media"));
}
#[test]
fn secret_creation_and_private_preview() {
    let mut e = active();
    open(&mut e, 55);
    e.command(&json!({"cmd":"secret","id":55}));
    let req = e.requests.last().unwrap();
    assert_eq!(req["user_id"], 55);
    e.update(&json!({"@type":"chat","@extra":req["@extra"],"id":91,"type":{"@type":"chatTypeSecret","secret_chat_id":4,"user_id":55},
        "last_message":msg(91,1)}));
    assert_eq!(e.chat, 91);
    assert_eq!(e.chats[&91]["text"], "Секретный чат");
    e.update(&json!({"@type":"updateSecretChat","secret_chat":{"id":4,
        "state":{"@type":"secretChatStateReady"},"key_hash":"AAECAw=="}}));
    let rows = e.flush();
    assert_eq!(rows[0]["keyHash"], "AAECAw==");
    e.open(55);
    assert_eq!(e.flush()[0]["keyHash"], "");
}

#[test]
fn stale_search_does_not_replace_current_results() {
    let mut e = active();
    for query in ["a", "ab"] {
        e.command(&json!({"cmd":"find","value":query}));
    }
    e.update(&json!({"@type":"chats","@extra":["find","ab"],"chat_ids":[55]}));
    e.update(&json!({"@type":"chats","@extra":["find","a"],"chat_ids":[77]}));
    assert_eq!(e.flush()[0]["items"][0]["id"], 55);
}

#[test]
fn reject_cross_chat_actions_and_oversized_downloads() {
    let mut e = active();
    open(&mut e, 77);
    e.requests.clear();
    e.command(&json!({"cmd":"text","chat":55,"text":"oops","token":3}));
    assert_eq!(
        e.flush()[0],
        json!({"event":"sent","chat":55,"token":3,"ok":false})
    );
    let mut m = msg(77, 10);
    m["content"] =
        json!({"@type":"messageVideo","video":{"video":{"id":7,"expected_size":100_000_000}}});
    post(&mut e, m);
    e.command(&json!({"cmd":"media","id":10,"chat":e.chat,"generation":e.generation,"topic":e.topic_id()}));
    assert!(e.requests.is_empty());
    assert_eq!(e.flush()[0]["event"], "error");
}
#[test]
fn story_tracking_starts_from_viewer_callback_only() {
    let mut e = active();
    e.command(&json!({"cmd":"story","id":77,"story":5}));
    let tag = e.requests.last().unwrap()["@extra"].clone();
    e.update(
        &json!({"@type":"story","poster_chat_id":77,"id":5,"@extra":tag,
        "content":{"@type":"storyContentVideo","video":{"video":{"id":23,"size":150}}}}),
    );
    assert_eq!(ty(e.requests.last().unwrap()), "downloadFile");
    assert!(e.requests.iter().all(|v| ty(v) != "openStory"));
    e.command(&json!({"cmd":"shown","chat":77,"story":5}));
    assert_eq!(ty(e.requests.last().unwrap()), "openStory");
}
#[test]
fn rejected_call_creation_releases_the_exact_pending_android_session() {
    let mut e = active();
    let tag = "rustics-call-3-7";
    e.command(&json!({"cmd":"call","request":{"@type":"createCall","user_id":42,"@extra":tag}}));
    assert!(e.requests.is_empty());
    let events = e.flush();
    assert!(events.iter().any(|e| e["event"] == "call"
        && e["value"]["@type"] == "error"
        && e["value"]["@extra"] == tag));
}

#[test]

fn call_signaling_preserves_original_tag_and_blocks_unrelated_methods() {
    let mut e = active();
    e.command(&json!({"cmd":"call","request":{"@type":"logOut"}}));
    assert!(e.requests.is_empty());
    let tag = "rustics-call-3";
    e.update(&json!({"@type":"updateUser","user":{"id":42,"type":{"@type":"userTypeRegular"}}}));
    e.command(&json!({"cmd":"call","request":{"@type":"createCall","user_id":42,"@extra":tag}}));
    e.update(&json!({"@type":"callId","id":8,"@extra":tag}));
    assert_eq!(e.flush()[0]["value"]["@extra"], tag);
}
#[test]
fn video_flag_survives_call_creation_incoming_update_and_hangup() {
    let mut e = active();
    e.update(&json!({"@type":"updateUser","user":{"id":42,"type":{"@type":"userTypeRegular"}}}));
    for video in [true, false] {
        e.command(
            &json!({"cmd":"call","request":{"@type":"createCall","user_id":42,
            "is_video":video,"@extra":"rustics-call-3-7"}}),
        );
        let request = e.requests.last().unwrap();
        assert_eq!(ty(request), "createCall");
        assert_eq!(request["is_video"], video);
        let call = json!({"id":8,"user_id":42,"is_video":video,
            "is_outgoing":false,"state":{"@type":"callStatePending"}});
        e.update(&json!({"@type":"updateCall","call":call}));
        assert!(e
            .flush()
            .iter()
            .any(|event| event["event"] == "call" && event["value"]["call"] == call));
        e.command(
            &json!({"cmd":"call","request":{"@type":"discardCall","call_id":8,
            "is_video":video,"@extra":"rustics-call-3-8"}}),
        );
        let request = e.requests.last().unwrap();
        assert_eq!(ty(request), "discardCall");
        assert_eq!(request["is_video"], video);
    }
}
#[test]
fn bot_identity_updates_existing_chats_and_disables_calls() {
    let mut e = active();
    e.chats.get_mut(&77).unwrap()["user"] = json!(42);
    open(&mut e, 77);
    e.flush();
    e.requests.clear();
    e.command(&json!({"cmd":"call","request":{"@type":"createCall","user_id":42}}));
    assert!(e.requests.is_empty());
    e.update(&json!({"@type":"updateUser","user":{"id":42,"type":{"@type":"userTypeBot"}}}));
    assert!(e
        .flush()
        .iter()
        .any(|event| event["event"] == "history" && event["chat"]["bot"] == true));
    e.command(&json!({"cmd":"call","request":{"@type":"createCall","user_id":42}}));
    assert!(e.requests.is_empty());
    e.update(&json!({"@type":"updateUser","user":{"id":42,"type":{"@type":"userTypeRegular"}}}));
    e.command(&json!({"cmd":"call","request":{"@type":"createCall","user_id":42}}));
    assert_eq!(ty(e.requests.last().unwrap()), "createCall");
}
#[test]
fn bounded_chat_cache() {
    let mut e = active();
    for id in 1..=700 {
        add(&mut e, id, id);
    }
    assert_eq!(e.chats.len(), CHAT_LIMIT);
    assert!(e.chats.contains_key(&700));
}

fn sponsored(e: &mut Engine, between: usize, c: V) {
    let messages: Vec<_> = (1..=4)
        .map(|id| {
            json!({"message_id":100+id,"title":"Sponsor",
        "content":c,"sponsor":{"url":"https://example.org"}})
        })
        .collect();
    e.update(
        &json!({"@type":"sponsoredMessages","@extra":["ads",e.generation],
        "messages_between":between,"messages":messages}),
    );
}

#[test]
fn sponsored_spacing_and_single_trailing_slot() {
    let mut e = active();
    open(&mut e, 77);
    for id in 1..=7 {
        post(&mut e, msg(77, id));
    }
    let c = json!({"@type":"messageText","text":{"text":"ad"}});
    sponsored(&mut e, 0, c.clone());
    let rows = e.timeline();
    assert_eq!(rows.len(), 8);
    assert_eq!(rows.last().unwrap()["ad"], true);
    sponsored(&mut e, 3, c);
    let ids: Vec<_> = e.timeline().iter().map(|r| n(&r["id"])).collect();
    assert_eq!(ids, vec![1, 103, 2, 3, 4, 102, 5, 6, 7, 101]);
}

#[test]
fn incomplete_sponsored_video_is_not_visible_and_old_results_are_ignored() {
    let mut e = active();
    open(&mut e, 77);
    post(&mut e, msg(77, 1));
    sponsored(
        &mut e,
        0,
        json!({"@type":"messageVideo","video":{"video":{"id":12}}}),
    );
    let req = e.requests.last().unwrap().clone();
    assert_eq!(req["file_id"], 12);
    assert_eq!(req["limit"], 0);
    assert_eq!(e.timeline().len(), 1);
    let mut file =
        json!({"@type":"file","@extra":req["@extra"],"local":{"is_downloading_completed":false}});
    e.update(&file);
    assert_eq!(e.timeline().len(), 1);
    file["local"] = json!({"is_downloading_completed":true,"path":"local.mp4"});
    e.update(&file);
    assert_eq!(e.timeline()[1]["asset"], "local.mp4");
    open(&mut e, 55);
    e.update(&file);
    assert!(e.ads.is_empty());
}

#[test]
fn inline_keyboard_is_bounded_and_replaced_on_edit() {
    let mut e = active();
    open(&mut e, 77);
    let mut m = msg(77, 42);
    m["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"Go","type":{"@type":"inlineKeyboardButtonTypeCallback","data":"YWJj"}},
        {"text":"Site","type":{"@type":"inlineKeyboardButtonTypeUrl","url":"https://example.com"}}
    ]]});
    e.update(&json!({"@type":"updateNewMessage","message":m}));
    assert_eq!(e.history.rows[&42]["inlineKeyboard"][0][0]["value"], "YWJj");
    e.update(
        &json!({"@type":"updateMessageEdited","chat_id":77,"message_id":42,"reply_markup":null}),
    );
    assert_eq!(e.history.rows[&42]["inlineKeyboard"], json!([]));
    let many = json!({"@type":"replyMarkupInlineKeyboard","rows":vec![vec![json!({"text":"x".repeat(200),"type":{"@type":"inlineKeyboardButtonTypeUrl","url":"x".repeat(5000)}}); 12]; 20]});
    let result = inline_keyboard(&many);
    assert_eq!(array(&result).len(), 16);
    assert_eq!(array(&result[0]).len(), 8);
    assert!(result[0][0]["value"].is_null());
}

#[test]
fn bot_copy_button_waits_for_current_message_permissions() {
    let mut e = active();
    open(&mut e, 77);
    let mut message = msg(77, 42);
    message["can_be_saved"] = json!(false);
    message["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"Код","type":{"@type":"inlineKeyboardButtonTypeCopyText","text":"private code"}}
    ]]});
    post(&mut e, message);
    e.flush();
    let click = json!({"cmd":"inlineButton","chat":77,"id":42,"generation":e.generation,
        "row":0,"column":0,"button":e.history.rows[&42]["inlineKeyboard"][0][0]});
    let request = |e: &mut Engine| {
        e.requests.clear();
        e.command(&click);
        assert!(!e.flush().iter().any(|ev| ev["copy"].is_string()));
        let query = e.requests.last().unwrap();
        assert_eq!(ty(query), "getMessageProperties");
        assert_eq!(query["chat_id"], 77);
        assert_eq!(query["message_id"], 42);
        assert!(!query.to_string().contains("private code"));
        query["@extra"].clone()
    };
    for mut reply in [
        json!({"@type":"messageProperties","can_be_saved":false}),
        json!({"@type":"messageProperties","can_be_saved":true,"has_protected_content_by_other_user":true}),
        json!({"@type":"messageProperties"}),
        json!({"@type":"error","code":400}),
    ] {
        reply["@extra"] = request(&mut e);
        e.update(&reply);
        let events = e.flush();
        assert!(events.iter().any(|ev| ev["event"] == "error"));
        assert!(!events.iter().any(|ev| ev["copy"].is_string()));
    }
    let allowed = |tag: V| json!({"@type":"messageProperties","can_be_saved":true,"@extra":tag});
    let old = request(&mut e);
    let latest = request(&mut e);
    e.update(&allowed(old));
    assert!(!e.flush().iter().any(|ev| ev["copy"].is_string()));
    e.update(&json!({"@type":"messageProperties","can_be_saved":false,"@extra":latest}));
    assert!(e.flush().iter().any(|ev| ev["event"] == "error"));
    let paused = request(&mut e);
    e.command(&json!({"cmd":"foreground","active":false}));
    e.command(&json!({"cmd":"foreground","active":true}));
    e.update(&allowed(paused));
    assert!(!e.flush().iter().any(|ev| ev["copy"].is_string()));
    let edited = request(&mut e);
    e.update(&json!({"@type":"updateMessageEdited","chat_id":77,"message_id":42}));
    e.update(&allowed(edited));
    assert!(!e.flush().iter().any(|ev| ev["copy"].is_string()));
}

#[test]
fn bot_copy_button_stops_when_the_chat_becomes_protected() {
    let mut e = active();
    let generation = open(&mut e, 77)[1].clone();
    let mut message = msg(77, 42);
    message["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"Код","type":{"@type":"inlineKeyboardButtonTypeCopyText","text":"button value"}}
    ]]});
    post(&mut e, message);
    e.flush();
    let click = json!({"cmd":"inlineButton","chat":77,"id":42,"generation":generation,
        "row":0,"column":0,"button":{"text":"Код","type":"inlineKeyboardButtonTypeCopyText",
        "value":"button value"}});
    let queue = |e: &mut Engine| {
        e.requests.clear();
        e.command(&click);
        let req = e.requests.last().unwrap();
        assert_eq!(ty(req), "getMessageProperties");
        e.update(&json!({"@type":"messageProperties","can_be_saved":true,"@extra":req["@extra"]}));
    };
    queue(&mut e);
    assert!(e.flush().iter().any(|e| e["copy"] == "button value"));
    queue(&mut e);
    e.update(
        &json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}),
    );
    assert!(!e.flush().iter().any(|e| e.get("copy").is_some()));
    e.requests.clear();
    e.command(&click);
    assert!(e.requests.is_empty());
    assert!(!e.flush().iter().any(|e| e.get("copy").is_some()));
    e.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":false}));
    queue(&mut e);
    e.update(&json!({"@type":"updateMessageEdited","chat_id":77,"message_id":42}));
    assert!(!e.flush().iter().any(|e| e.get("copy").is_some()));
}

#[test]
fn inline_urls_identify_the_button_and_drop_replaced_callbacks() {
    let mut e = active();
    open(&mut e, 77);
    let mut message = msg(77, 42);
    message["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"Кнопка","type":{"@type":"inlineKeyboardButtonTypeCallback","data":"YWJj"}},
        {"text":"Сайт","type":{"@type":"inlineKeyboardButtonTypeUrl","url":"https://example.org"}}
    ]]});
    post(&mut e, message);
    e.flush();
    let buttons = e.history.rows[&42]["inlineKeyboard"][0].clone();
    let click = |col: usize| {
        json!({"cmd":"inlineButton","chat":77,"id":42,"generation":e.generation,
        "row":0,"column":col,"button":buttons[col]})
    };
    let url = click(1);
    let callback = click(0);
    e.command(&url);
    assert!(e
        .flush()
        .iter()
        .any(|event| event["event"] == "inlineAnswer"
            && event["source"] == json!({"id":42,"row":0,"column":1,"button":buttons[1]})));
    e.command(&callback);
    let extra = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"callbackQueryAnswer","url":"https://example.org/1","@extra":extra}));
    assert!(e
        .flush()
        .iter()
        .any(|event| event["source"] == json!({"id":42,"row":0,"column":0,"button":buttons[0]})));
    e.command(&callback);
    let extra = e.requests.last().unwrap()["@extra"].clone();
    e.history.rows.get_mut(&42).unwrap()["inlineKeyboard"] = json!([]);
    e.update(&json!({"@type":"callbackQueryAnswer","url":"https://example.org/2","@extra":extra}));
    assert!(!e
        .flush()
        .iter()
        .any(|event| event["event"] == "inlineAnswer"));
    assert!(e.inline_pending.is_none());
}

#[test]
fn inline_callback_uses_current_button_and_ignores_stale_chat() {
    let mut e = active();
    open(&mut e, 77);
    let mut message = msg(77, 42);
    message["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"ОК","type":{"@type":"inlineKeyboardButtonTypeCallback","data":"YWJj"}}
    ]]});
    post(&mut e, message);
    e.flush();
    e.requests.clear();
    let mut click = json!({"cmd":"inlineButton","chat":77,"id":42,"generation":e.generation,
        "row":0,"column":0,"button":e.history.rows[&42]["inlineKeyboard"][0][0]});
    let mut stale = click.clone();
    stale["button"]["value"] = json!("c3RhbGU=");
    e.command(&stale);
    assert!(e.requests.is_empty());
    e.command(&click);
    let request = e.requests.last().unwrap().clone();
    assert_eq!(ty(&request), "getCallbackQueryAnswer");
    assert_eq!(request["payload"]["data"], "YWJj");
    e.command(&click);
    assert_eq!(e.requests.len(), 1);
    e.update(
        &json!({"@type":"callbackQueryAnswer","show_alert":true,"text":"Готово",
        "@extra":request["@extra"]}),
    );
    assert!(e
        .flush()
        .iter()
        .any(|event| event["event"] == "inlineAnswer" && event["text"] == "Готово"));
    let previous = request;
    e.command(&click);
    let request = e.requests.last().unwrap().clone();
    e.update(
        &json!({"@type":"callbackQueryAnswer","text":"Старый ответ","@extra":previous["@extra"]}),
    );
    assert!(!e
        .flush()
        .iter()
        .any(|event| event["event"] == "inlineAnswer"));
    assert_eq!(
        e.inline_pending.as_ref().map(|pending| pending.serial),
        request["@extra"][5].as_u64()
    );
    e.command(&json!({"cmd":"open","id":55}));
    e.update(&json!({"@type":"callbackQueryAnswer","text":"Чужой чат",
        "@extra":request["@extra"]}));
    assert!(!e
        .flush()
        .iter()
        .any(|event| event["event"] == "inlineAnswer"));
    e.requests.clear();
    click["generation"] = json!(e.generation);
    e.command(&click);
    assert!(e.requests.is_empty());
}

#[test]
fn archiving_and_restoring_waits_for_server_positions() {
    let mut e = active();
    e.command(&json!({"cmd":"archiveChat","id":77,"restore":false}));
    let request = e.requests.last().unwrap();
    assert_eq!(ty(request), "addChatToList");
    assert_eq!(ty(&request["chat_list"]), "chatListArchive");
    assert_eq!(main_order(&e.chats[&77]["positions"]), 9007199254740993);
    e.update(&json!({"@type":"updateChatPosition","chat_id":77,
        "position":{"list":{"@type":"chatListMain"},"order":"0"}}));
    e.update(&json!({"@type":"updateChatPosition","chat_id":77,
        "position":{"list":{"@type":"chatListArchive"},"order":"99"}}));
    e.requests.clear();
    e.command(&json!({"cmd":"archiveChat","id":77,"restore":false}));
    assert!(e.requests.is_empty());
    e.command(&json!({"cmd":"archiveChat","id":77,"restore":true}));
    assert_eq!(ty(&e.requests.last().unwrap()["chat_list"]), "chatListMain");
}

#[test]
fn document_export_rejects_protected_message_properties() {
    let mut e = active();
    let generation = open(&mut e, 77)[1].clone();
    let mut m = msg(77, 8);
    m["content"] = json!({"@type":"messageDocument","document":{"document":{"id":12,"size":150},"file_name":"report.pdf"}});
    post(&mut e, m);
    e.flush();
    e.command(
        &json!({"cmd":"export","id":8,"file":12,"chat":77,"ticket":567,"generation":generation}),
    );
    assert_eq!(ty(e.requests.last().unwrap()), "getMessageProperties");
    let tag = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"messageProperties","can_be_saved":true,
        "has_protected_content_by_other_user":true,"@extra":tag}));
    assert!(!e.flush().iter().any(|event| event["event"] == "export"));
}

#[test]
fn document_export_rechecks_chat_and_message_protection() {
    let mut leaked = Vec::new();
    for protection in ["chat", "secret", "timed", "ephemeral", "pending"] {
        let mut e = active();
        if protection == "secret" {
            e.update(
                &json!({"@type":"updateNewChat","chat":{"id":77,"title":"Secret",
                "type":{"@type":"chatTypeSecret","secret_chat_id":9,"user_id":42}}}),
            );
        }
        let generation = open(&mut e, 77)[1].clone();
        let mut m = msg(77, 8);
        m["content"] = json!({"@type":"messageDocument","document":{"document":{"id":12,"size":150},"file_name":"report.pdf"}});
        match protection {
            "timed" => {
                m["self_destruct_type"] =
                    json!({"@type":"messageSelfDestructTypeTimer","self_destruct_time":10})
            }
            "ephemeral" => m["ephemeral_content"] = json!({"@type":"ephemeralMessageContent"}),
            "pending" => m["sending_state"] = json!({"@type":"messageSendingStatePending"}),
            _ => {}
        }
        post(&mut e, m);
        e.flush();
        let before = e.requests.len();
        e.command(&json!({"cmd":"export","id":8,"file":12,"chat":77,"ticket":567,"generation":generation}));
        if e.requests.len() > before {
            let tag = e.requests.last().unwrap()["@extra"].clone();
            if protection == "chat" {
                e.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}));
            }
            e.update(&json!({"@type":"messageProperties","can_be_saved":true,"@extra":tag}));
        }
        if e.flush().iter().any(|event| event["event"] == "export") {
            leaked.push(protection);
        }
    }
    assert!(leaked.is_empty(), "exported {leaked:?}");
}

#[test]
fn history_from_previous_authorization_is_not_rendered() {
    let mut e = active();
    let history = open(&mut e, 77);
    e.flush();
    state(&mut e, "LoggingOut");
    e.flush();
    e.update(&json!({"@type":"messages","messages":[msg(77, 8)],"@extra":history}));
    assert!(!e.flush().iter().any(|event| event["event"] == "history"));
}

#[test]
fn send_reply_from_an_earlier_visit_does_not_change_the_current_screen() {
    let mut e = active();
    open(&mut e, 77);
    e.command(&json!({"cmd":"text","chat":77,"text":"first","token":1}));
    let sent = e.requests.last().unwrap()["@extra"].clone();
    open(&mut e, 55);
    open(&mut e, 77);
    e.flush();
    let mut result = msg(77, 80);
    result["@extra"] = sent;
    e.update(&result);
    let events = e.flush();
    assert!(events
        .iter()
        .any(|event| event["event"] == "sent" && event["token"] == 1));
    assert!(!events.iter().any(|event| event["event"] == "history"
        && array(&event["items"]).iter().any(|row| row["id"] == 80)));
}

#[test]
fn stale_composition_cannot_send_after_returning_to_the_same_chat() {
    let mut e = active();
    let history = open(&mut e, 77);
    let generation = history[1].clone();
    open(&mut e, 55);
    open(&mut e, 77);
    e.requests.clear();
    e.command(&json!({"cmd":"text","chat":77,"generation":generation,"text":"old","token":1}));
    e.command(&json!({"cmd":"file","chat":77,"generation":generation,"file":"old.pdf"}));
    assert!(!e
        .requests
        .iter()
        .any(|request| ty(request) == "sendMessage"));
    assert!(e
        .flush()
        .iter()
        .any(|event| event["event"] == "cleanup" && event["path"] == "old.pdf"));
}

#[test]
fn returned_document_picker_cannot_reauthorize_an_older_visit() {
    let mut e = active();
    let generation = open(&mut e, 77)[1].clone();
    open(&mut e, 55);
    let current = open(&mut e, 77)[1].clone();
    let mut m = msg(77, 8);
    m["content"] = json!({"@type":"messageDocument","document":{"document":{"id":12,"size":150},"file_name":"report.pdf"}});
    post(&mut e, m);
    e.requests.clear();
    for (generation, topic) in [(generation, 0), (current.clone(), 42)] {
        e.command(
            &json!({"cmd":"export","chat":77,"id":8,"file":12,"ticket":1,
                          "generation":generation,"topic":topic}),
        );
        assert!(e.requests.is_empty());
    }
    e.command(
        &json!({"cmd":"export","chat":77,"id":8,"file":12,"ticket":2,
                      "generation":current,"topic":0}),
    );
    assert_eq!(ty(e.requests.last().unwrap()), "getMessageProperties");
}

#[test]
fn document_download_does_not_open_after_chat_becomes_protected() {
    let mut e = active();
    open(&mut e, 77);
    let mut m = msg(77, 8);
    m["content"] = json!({"@type":"messageDocument","document":{"document":{"id":12,"size":150},"file_name":"report.pdf"}});
    post(&mut e, m);
    e.flush();
    e.command(&json!({"cmd":"media","id":8,"chat":77,"generation":e.generation}));
    assert_eq!(ty(e.requests.last().unwrap()), "getMessageProperties");
    let check = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"messageProperties","can_be_saved":true,"@extra":check}));
    assert_eq!(ty(e.requests.last().unwrap()), "downloadFile");
    let download = e.requests.last().unwrap()["@extra"].clone();
    e.update(
        &json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}),
    );
    e.update(&json!({"@type":"file","id":12,"@extra":download,
        "local":{"is_downloading_completed":true,"path":"/tmp/test"}}));
    let events = e.flush();
    assert!(!events.iter().any(|event| event["event"] == "media"));
    assert!(events
        .iter()
        .any(|event| event["event"] == "mediaCancelled"));
}

#[test]
fn offline_upload_survives_a_late_reply_until_the_terminal_update() {
    let mut e = active();
    open(&mut e, 77);
    e.command(&json!({"cmd":"file","chat":77,"file":"draft.pdf"}));
    let upload = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateWaitingForNetwork"}}));
    open(&mut e, 55);
    open(&mut e, 77);
    e.flush();
    let mut pending = msg(77, 80);
    pending["sending_state"] = json!({"@type":"messageSendingStatePending"});
    pending["@extra"] = upload;
    e.update(&pending);
    let events = e.flush();
    assert!(!events.iter().any(|event| event["event"] == "cleanup"
        || (event["event"] == "history"
            && array(&event["items"]).iter().any(|row| row["id"] == 80))));
    e.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}));
    e.update(
        &json!({"@type":"updateMessageSendFailed","old_message_id":80,"message":msg(77, 81),
        "error":{"@type":"error","code":400,"message":"NETWORK"}}),
    );
    assert_eq!(
        e.flush()
            .iter()
            .filter(|event| event["event"] == "cleanup" && event["path"] == "draft.pdf")
            .count(),
        1
    );
    assert_eq!(
        e.requests
            .iter()
            .filter(|request| ty(request) == "sendMessage")
            .count(),
        1
    );
}

fn open_limited_group(supergroup: bool) -> (Engine, V) {
    let mut e = active();
    let kind = if supergroup {
        json!({"@type":"chatTypeSupergroup","supergroup_id":42,"is_channel":false})
    } else {
        json!({"@type":"chatTypeBasicGroup","basic_group_id":42})
    };
    e.update(&json!({"@type":"updateNewChat","chat":{"id":77,"type":kind,
        "permissions":{"can_send_basic_messages":false,"can_send_photos":false,"can_send_documents":true}}}));
    open(&mut e, 77);
    let request = if supergroup {
        "getSupergroup"
    } else {
        "getBasicGroup"
    };
    let extra = e.requests.iter().find(|r| ty(r) == request).unwrap()["@extra"].clone();
    e.requests.clear();
    (e, extra)
}

fn composer_snapshot(e: &mut Engine) -> V {
    e.flush()
        .into_iter()
        .find(|r| r["event"] == "history")
        .unwrap()["chat"]
        .take()
}

#[test]
fn composer_exempts_group_administrators_without_changing_the_defaults() {
    for supergroup in [true, false] {
        let (mut e, extra) = open_limited_group(supergroup);
        let mut group = json!({"@type":if supergroup {"supergroup"} else {"basicGroup"},
            "id":42,"is_channel":false,"is_active":true,
            "status":{"@type":"chatMemberStatusAdministrator","rights":{}}});
        let mut answer = group.clone();
        answer["@extra"] = extra;
        e.update(&answer);
        let row = composer_snapshot(&mut e);
        assert_eq!(row["write"], true);
        assert!(row["mediaOnly"].is_null() && array(&row["deniedMedia"]).is_empty());
        assert_eq!(e.chats[&77]["write"], false);
        e.requests.clear();
        let photo = json!({"cmd":"photo","chat":77,"generation":e.generation,"file":"local","width":12,"height":10});
        e.command(&photo);
        assert_eq!(ty(e.requests.last().unwrap()), "sendMessage");
        e.requests.clear();
        e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
            "permissions":{"can_send_basic_messages":true,"can_send_photos":false}}));
        assert!(array(&composer_snapshot(&mut e)["deniedMedia"]).is_empty());
        let update = |g: &V| {
            if supergroup {
                json!({"@type":"updateSupergroup","supergroup":g})
            } else {
                json!({"@type":"updateBasicGroup","basic_group":g})
            }
        };
        group["status"] = json!({"@type":"chatMemberStatusMember"});
        e.update(&update(&group));
        assert_eq!(
            composer_snapshot(&mut e)["deniedMedia"],
            json!(["can_send_photos"])
        );
        e.command(&photo);
        assert!(!e.requests.iter().any(|r| ty(r) == "sendMessage"));
        group["status"] = json!({"@type":"chatMemberStatusCreator","is_member":true});
        e.update(&update(&group));
        assert!(array(&composer_snapshot(&mut e)["deniedMedia"]).is_empty());
        group["status"]["is_member"] = json!(false);
        e.update(&update(&group));
        let row = composer_snapshot(&mut e);
        assert!(row["write"] == false && row["mediaOnly"].is_null());
    }
}

#[test]
fn composer_uses_personal_limits_and_ignores_late_group_lookups() {
    let (mut e, extra) = open_limited_group(true);
    let group = json!({"@type":"supergroup","id":42,"is_channel":false,
        "status":{"@type":"chatMemberStatusRestricted","is_member":true,
        "permissions":{"can_send_basic_messages":true,"can_send_photos":true,"can_send_documents":false}}});
    e.update(&json!({"@type":"updateSupergroup","supergroup":group}));
    e.update(
        &json!({"@type":"supergroup","@extra":extra,"id":42,"is_channel":false,
        "status":{"@type":"chatMemberStatusAdministrator"}}),
    );
    let row = composer_snapshot(&mut e);
    assert!(row["write"] == false && row["mediaOnly"].is_null());
    let info = e
        .requests
        .iter()
        .find(|r| ty(r) == "getSupergroupFullInfo")
        .unwrap()["@extra"]
        .clone();
    e.update(
        &json!({"@type":"updateSupergroupFullInfo","supergroup_id":42,
        "supergroup_full_info":{"my_boost_count":2,"unrestrict_boost_count":2}}),
    );
    e.update(&json!({"@type":"supergroupFullInfo","@extra":info,"my_boost_count":0,"unrestrict_boost_count":2}));
    let row = composer_snapshot(&mut e);
    assert_eq!(row["write"], true);
    assert_eq!(row["deniedMedia"], json!(["can_send_documents"]));
    e.update(
        &json!({"@type":"updateSupergroupFullInfo","supergroup_id":42,
        "supergroup_full_info":{"my_boost_count":0,"unrestrict_boost_count":2}}),
    );
    assert_eq!(composer_snapshot(&mut e)["write"], false);
    e.command(&json!({"cmd":"file","chat":77,"generation":e.generation,"file":"local"}));
    assert!(!e.requests.iter().any(|r| ty(r) == "sendMessage"));
}

#[test]
fn failed_boost_check_retries_once_on_reconnection_even_after_a_late_error() {
    for late in [false, true] {
        let (mut e, extra) = open_limited_group(true);
        e.update(&json!({"@type":"supergroup","@extra":extra,"id":42,
            "status":{"@type":"chatMemberStatusMember"}}));
        assert_eq!(composer_snapshot(&mut e)["write"], false);
        let first = e
            .requests
            .iter()
            .find(|r| ty(r) == "getSupergroupFullInfo")
            .unwrap()["@extra"]
            .clone();
        e.requests.clear();
        let connection =
            |state: &str| json!({"@type":"updateConnectionState","state":{"@type":state}});
        let error = json!({"@type":"error","code":500,"message":"Network","@extra":first});
        e.update(&connection("connectionStateWaitingForNetwork"));
        if !late {
            e.update(&error);
        }
        e.flush();
        assert!(e.requests.is_empty());
        e.update(&connection("connectionStateReady"));
        if late {
            e.flush();
            assert!(e.requests.is_empty());
            e.update(&error);
        }
        e.flush();
        e.update(&connection("connectionStateReady"));
        e.flush();
        assert_eq!(e.requests.len(), 1);
        let retry = e.requests.pop().unwrap();
        assert_eq!(ty(&retry), "getSupergroupFullInfo");
        assert_ne!(retry["@extra"], first);
        e.update(&error);
        e.update(
            &json!({"@type":"supergroupFullInfo","@extra":retry["@extra"],
            "unrestrict_boost_count":1,"my_boost_count":1}),
        );
        assert_eq!(composer_snapshot(&mut e)["write"], true);
        assert!(e.requests.is_empty());
    }
}

#[test]
fn failing_boost_check_never_spins_on_history_refreshes_or_repeated_ready_events() {
    let (mut e, extra) = open_limited_group(true);
    e.update(&json!({"@type":"supergroup","@extra":extra,"id":42,
        "status":{"@type":"chatMemberStatusMember"}}));
    e.flush();
    let first = e
        .requests
        .iter()
        .find(|r| ty(r) == "getSupergroupFullInfo")
        .unwrap()["@extra"]
        .clone();
    e.requests.clear();
    e.update(&json!({"@type":"error","code":500,"message":"Network","@extra":first}));
    for _ in 0..3 {
        e.update(
            &json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}),
        );
        e.dirty_history = true;
        e.flush();
    }
    assert!(e.requests.is_empty());
}

#[test]
fn boost_lookup_waits_for_a_visible_composer_and_runs_once() {
    let (mut e, extra) = open_limited_group(true);
    e.update(
        &json!({"@type":"supergroup","@extra":extra,"id":42,"is_forum":true,
        "status":{"@type":"chatMemberStatusMember"}}),
    );
    let page = e
        .requests
        .iter()
        .find(|r| ty(r) == "getForumTopics")
        .unwrap()["@extra"]
        .clone();
    e.update(&json!({"@type":"forumTopics","topics":[
        {"info":{"chat_id":77,"forum_topic_id":12,"name":"Topic"}}],"@extra":page}));
    e.flush();
    assert!(!e.requests.iter().any(|r| ty(r) == "getSupergroupFullInfo"));
    e.open_topic(12);
    e.flush();
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
        "permissions":{"can_send_basic_messages":true,"can_send_photos":false}}));
    e.flush();
    assert_eq!(
        e.requests
            .iter()
            .filter(|r| ty(r) == "getSupergroupFullInfo")
            .count(),
        1
    );
}

#[test]
fn discussion_guests_and_broadcast_members_follow_the_group_type() {
    let (mut e, extra) = open_limited_group(true);
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
        "permissions":{"can_send_basic_messages":true}}));
    let mut group = json!({"@type":"supergroup","id":42,"join_to_send_messages":false,
        "status":{"@type":"chatMemberStatusLeft"}});
    let mut response = group.clone();
    response["@extra"] = extra;
    e.update(&response);
    assert_eq!(composer_snapshot(&mut e)["write"], true);
    group["join_to_send_messages"] = json!(true);
    e.update(&json!({"@type":"updateSupergroup","supergroup":group}));
    assert_eq!(composer_snapshot(&mut e)["write"], false);
    group["is_broadcast_group"] = json!(true);
    group["status"] = json!({"@type":"chatMemberStatusMember"});
    e.update(&json!({"@type":"updateSupergroup","supergroup":group}));
    assert_eq!(composer_snapshot(&mut e)["write"], false);
    group["status"] = json!({"@type":"chatMemberStatusAdministrator"});
    e.update(&json!({"@type":"updateSupergroup","supergroup":group}));
    assert_eq!(composer_snapshot(&mut e)["write"], true);
}

#[test]
fn old_basic_group_rights_cannot_reopen_a_closed_or_replaced_composer() {
    let (mut e, extra) = open_limited_group(false);
    open(&mut e, 55);
    open(&mut e, 77);
    let response = json!({"@type":"basicGroup","id":42,"is_active":true,"@extra":extra,
        "status":{"@type":"chatMemberStatusAdministrator"}});
    e.update(&response);
    assert_eq!(composer_snapshot(&mut e)["write"], false);
    e.update(&json!({"@type":"updateBasicGroup","basic_group":{"@type":"basicGroup","id":42,"is_active":false,
        "status":{"@type":"chatMemberStatusAdministrator"}}}));
    let row = composer_snapshot(&mut e);
    assert!(row["write"] == false && row["mediaOnly"].is_null());
}

fn search_result_for_composition() -> (Engine, V) {
    let mut e = active();
    let first = open(&mut e, 77);
    let generation = first[1].clone();
    e.command(
        &json!({"cmd":"chatSearch","chat":77,"generation":generation,"token":1,"query":"found"}),
    );
    let search = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"foundChatMessages","@extra":search,"messages":[msg(77, 42)]}));
    let jump = e.requests.last().unwrap()["@extra"].clone();
    e.update(&json!({"@type":"messages","@extra":jump,"messages":[msg(77, 42)]}));
    e.requests.clear();
    (e, generation)
}

#[test]
fn revoked_permissions_keep_the_search_result_and_reject_the_original_composition() {
    for (kind, flag) in [
        ("text", "can_send_basic_messages"),
        ("photo", "can_send_photos"),
        ("file", "can_send_documents"),
        ("voice", "can_send_voice_notes"),
        ("videoNote", "can_send_video_notes"),
    ] {
        for delivery in ["ordinary", "silent", "scheduled"] {
            let (mut e, generation) = search_result_for_composition();
            e.chats.get_mut(&77).unwrap()["user"] = json!(0);
            let mut permissions = json!({"can_send_basic_messages":true});
            permissions[flag] = json!(false);
            e.update(
                &json!({"@type":"updateChatPermissions","chat_id":77,"permissions":permissions}),
            );
            let mut command = json!({"cmd":kind,"chat":77,"generation":generation,"latest":true,
                "text":"keep draft","token":7,"file":"local","duration":5,"length":240,
                "width":42,"height":42,"silent":delivery=="silent"});
            if delivery == "scheduled" {
                command["sendAt"] =
                    json!(std::time::UNIX_EPOCH.elapsed().unwrap().as_secs() + 3600);
            }
            e.command(&command);
            assert!(
                e.requests
                    .iter()
                    .all(|r| !matches!(ty(r), "getChatHistory" | "sendMessage")),
                "{kind} {delivery}"
            );
            assert!(e.history.detached && generation == e.generation);
            let events = e.flush();
            assert!(
                events.iter().any(|event| if kind == "text" {
                    event["event"] == "sent" && event["token"] == 7 && event["ok"] == false
                } else {
                    event["event"]
                        == if delivery == "scheduled" {
                            "retryUpload"
                        } else {
                            "cleanup"
                        }
                        && event["path"] == "local"
                }),
                "{kind} {delivery}"
            );
        }
    }
}

#[test]
fn recent_stickers_follow_their_media_permission_independently_of_text() {
    let (mut e, generation) = search_result_for_composition();
    e.chats.get_mut(&77).unwrap()["user"] = json!(0);
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
        "permissions":{"can_send_basic_messages":false,"can_send_other_messages":true}}));
    assert_eq!(composer_snapshot(&mut e)["mediaOnly"]["sticker"], true);
    e.command(&json!({"cmd":"sticker","chat":77,"generation":generation,"latest":true,"file":56,"width":200,"height":200}));
    assert_eq!(ty(e.requests.last().unwrap()), "sendMessage");
}

#[test]
fn photo_only_group_can_still_send_from_search() {
    let (mut e, generation) = search_result_for_composition();
    e.chats.get_mut(&77).unwrap()["user"] = json!(0);
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
        "permissions":{"can_send_basic_messages":false,"can_send_photos":true}}));
    e.command(
        &json!({"cmd":"photo","chat":77,"generation":generation,"latest":true,
        "file":"local","width":42,"height":42}),
    );
    let send = e.requests.last().unwrap();
    assert_eq!(ty(send), "sendMessage");
    assert_eq!(ty(&send["input_message_content"]), "inputMessagePhoto");
    assert_ne!(generation, e.generation);
}

#[test]
fn silent_upload_from_search_uses_the_original_permissions_before_jumping() {
    let (mut e, generation) = search_result_for_composition();
    e.command(&json!({"cmd":"file","chat":77,"generation":generation,"latest":true,"file":"note.txt","silent":true}));
    let send = e.requests.last().unwrap();
    assert_eq!(ty(send), "sendMessage");
    assert_eq!(send["options"]["disable_notification"], true);
    assert_ne!(send["@extra"][3], generation);
    assert!(!e.flush().iter().any(|event| event["event"] == "cleanup"));
}

#[test]
fn late_text_reply_cannot_revive_a_pending_row_after_reconnection() {
    for (outcome, ok) in [
        ("updateMessageSendSucceeded", true),
        ("updateMessageSendFailed", false),
    ] {
        let mut e = active();
        let page = open(&mut e, 77);
        e.update(&json!({"@type":"messages","@extra":page,"messages":[]}));
        e.command(&json!({"cmd":"text","chat":77,"generation":page[1],"text":"once","token":9}));
        let extra = e.requests.last().unwrap()["@extra"].clone();
        e.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateWaitingForNetwork"}}));
        let mut pending = json!({"@type":"message","id":90,"chat_id":77,"is_outgoing":true,
            "content":{"@type":"messageText","text":{"text":"once"}},
            "sending_state":{"@type":"messageSendingStatePending"}});
        post(&mut e, pending.clone());
        let queued = e.flush();
        let row = &queued.iter().find(|v| v["event"] == "history").unwrap()["items"][0];
        assert_eq!(row["id"], 90);
        assert_eq!(row["pending"], true);

        e.update(
            &json!({"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}),
        );
        let mut final_message = pending.clone();
        final_message["id"] = json!(100);
        final_message["sending_state"] = if ok {
            V::Null
        } else {
            json!({"@type":"messageSendingStateFailed"})
        };
        e.update(&json!({"@type":outcome,"old_message_id":90,"message":final_message}));
        let mut events = e.flush();
        pending["@extra"] = extra;
        e.update(&pending);
        events.extend(e.flush());

        let history = events.iter().rfind(|v| v["event"] == "history").unwrap();
        let rows = array(&history["items"]);
        assert_eq!(rows.len(), 1, "{outcome}");
        assert_eq!(rows[0]["id"], 100);
        assert_eq!(rows[0]["failed"], !ok);
        assert!(events.contains(&json!({"event":"roomDelivery","chat":77,"pendingId":90,"ok":ok})));
        assert!(
            events.contains(&json!({"event":"sent","chat":77,"token":9,"pendingId":90,"ok":true}))
        );
        assert_eq!(
            e.requests.iter().filter(|r| ty(r) == "sendMessage").count(),
            1
        );
    }
}

#[test]
fn ordinary_pending_text_and_final_delivery_share_the_same_temporary_id() {
    for (outcome, ok) in [
        ("updateMessageSendFailed", false),
        ("updateMessageSendSucceeded", true),
    ] {
        let (mut e, generation) = search_result_for_composition();
        e.command(&json!({"cmd":"text","chat":77,"generation":generation,"text":"kept","token":9}));
        let mut pending = msg(77, 90);
        pending["@extra"] = e.requests.last().unwrap()["@extra"].clone();
        pending["sending_state"] = json!({"@type":"messageSendingStatePending"});
        e.update(&pending);
        let events = e.flush();
        let ack = events.iter().find(|e| e["event"] == "sent").unwrap();
        assert_eq!(ack["pendingId"], 90);
        e.command(&json!({"cmd":"back"}));
        e.command(&json!({"cmd":"foreground","active":false}));
        e.update(&json!({"@type":outcome,"old_message_id":90,"message":msg(77,100)}));
        assert!(e
            .flush()
            .contains(&json!({"event":"roomDelivery","chat":77,"pendingId":90,"ok":ok})));
    }
}

#[test]
fn rejected_text_cannot_clear_a_draft_even_if_tdlib_returns_a_message() {
    for (chat, id, state, accepted) in [
        (77, 90, "messageSendingStateFailed", false),
        (88, 90, "messageSendingStatePending", false),
        (77, 0, "messageSendingStatePending", false),
        (77, 90, "messageSendingStatePending", true),
    ] {
        let (mut e, generation) = search_result_for_composition();
        e.command(
            &json!({"cmd":"text","chat":77,"generation":generation,"text":"keep me","token":9}),
        );
        let send = e.requests.last().unwrap();
        assert_eq!(ty(send), "sendMessage");
        let mut response = msg(chat, id);
        response["@extra"] = send["@extra"].clone();
        response["sending_state"] = json!({"@type":state});
        e.update(&response);
        let result = e
            .flush()
            .into_iter()
            .find(|event| event["event"] == "sent")
            .unwrap();
        assert_eq!(result["ok"], accepted, "{state} from {chat}/{id}");
        assert_eq!(result["token"], 9);
    }
}

#[test]
fn sending_from_search_returns_to_latest_after_validating_the_old_generation() {
    let (mut e, generation) = search_result_for_composition();
    e.command(&json!({"cmd":"text","chat":77,"generation":generation,"latest":true,"text":"hello","token":2}));
    assert!(e
        .requests
        .iter()
        .any(|request| ty(request) == "getChatHistory" && request["from_message_id"] == 0));
    let send = e.requests.last().unwrap();
    assert_eq!(ty(send), "sendMessage");
    assert_ne!(send["@extra"][3], generation);
    let mut response = msg(77, 90);
    response["@extra"] = send["@extra"].clone();
    e.update(&response);
    assert!(e
        .flush()
        .iter()
        .any(|event| event["event"] == "sent" && event["token"] == 2 && event["ok"] == true));
}

#[test]
fn recent_sticker_checks_the_original_view_permissions_and_connection_before_leaving_search() {
    for case in ["missing", "stale", "blocked", "offline", "other", "ok"] {
        let (mut e, generation) = search_result_for_composition();
        let mut cmd = json!({"cmd":"sticker","chat":77,"generation":generation,"latest":true,"file":56,"width":200,"height":200,"emoji":"🙂"});
        match case {
            "missing" => { cmd.as_object_mut().unwrap().remove("generation"); }
            "stale" => cmd["generation"]=json!(99),
            "blocked" => e.chats.get_mut(&77).unwrap()["deniedMedia"]=json!(["can_send_other_messages"]),
            "offline" => e.update(&json!({"@type":"updateConnectionState","state":{"@type":"connectionStateWaitingForNetwork"}})),
            "other" => cmd["topic"]=json!(4),
            _=>{}
        }
        e.command(&cmd);
        if case == "ok" {
            let req = e.requests.last().unwrap();
            assert_eq!(ty(req), "sendMessage");
            assert_eq!(req["input_message_content"]["sticker"]["sticker"]["id"], 56);
            assert_ne!(req["@extra"][2], generation);
        } else {
            assert!(
                e.requests
                    .iter()
                    .all(|r| !matches!(ty(r), "sendMessage" | "getChatHistory")),
                "{case}"
            );
            assert!(e.history.detached, "{case}");
        }
    }
}

#[test]
fn push_same_registration_waits_for_a_nonzero_receiver_and_only_issues_one_request() {
    for web in [false, true] {
        let mut e = active();
        let push = json!({"cmd":"push","value":"https://host.example/a","web":web,
            "token":"key","revision":"rev"});
        e.command(&push);
        e.command(&push);
        assert_eq!(
            e.requests
                .iter()
                .filter(|r| ty(r) == "registerDevice")
                .count(),
            1
        );
        let tag = e.requests[0]["@extra"].clone();
        e.update(&json!({"@type":"pushReceiverId","id":"0","@extra":tag}));
        let result = e.flush().pop().unwrap();
        assert_eq!(result["ok"], false);
        assert_eq!(result["retryable"], true);
        e.command(&push);
        assert_eq!(e.requests.len(), 2);
        let second = e.requests[1]["@extra"].clone();
        e.update(&json!({"@type":"pushReceiverId","id":"-71547477777771001","@extra":second}));
        assert_eq!(e.flush()[0]["ok"], true);
        e.command(&json!({"cmd":"push","value":"","web":web,"token":"","revision":"ticket"}));
        let revoke = e.requests.last().unwrap()["@extra"].clone();
        e.update(&json!({"@type":"pushReceiverId","id":"0","@extra":revoke}));
        assert_eq!(e.flush()[0]["ok"], true);
    }
}

#[test]
fn push_superseded_registration_never_marks_a_new_subscription_as_ready() {
    let mut e = active();
    for rev in ["a", "b"] {
        e.command(
            &json!({"cmd":"push","value":format!("https://host.example/{rev}"),
            "token":"current","revision":rev}),
        );
    }
    let old = e.requests[0]["@extra"].clone();
    let new = e.requests[1]["@extra"].clone();
    e.update(&json!({"@type":"pushReceiverId","id":0,"@extra":old}));
    assert!(e.flush().iter().all(|v| v["ok"] != true));
    e.command(
        &json!({"cmd":"push","value":"https://host.example/b","token":"current","revision":"b"}),
    );
    assert_eq!(e.requests.len(), 2);
    e.update(&json!({"@type":"error","code":503,"message":"synthetic","@extra":new}));
    let event = e.flush().pop().unwrap();
    assert_eq!(event["revision"], "b");
    assert_eq!(event["ok"], false);
    assert_eq!(event["retryable"], true);
}

#[test]
fn sticker_reply_is_acknowledged_only_on_acceptance_in_the_original_chat() {
    for case in ["error", "late", "accepted"] {
        let (mut e, generation) = search_result_for_composition();
        e.command(
            &json!({"cmd":"sticker","chat":77,"generation":generation,"latest":true,"file":56,
            "width":200,"height":200,"emoji":"🙂","reply":42,"replyToken":11}),
        );
        let sent = e.requests.last().unwrap().clone();
        assert_eq!(sent["reply_to"]["message_id"], 42);
        let mut response = if case == "error" {
            json!({"@type":"error","code":400,"message":"CHAT_WRITE_FORBIDDEN"})
        } else {
            msg(77, 62)
        };
        response["@extra"] = sent["@extra"].clone();
        if case == "late" {
            e.command(&json!({"cmd":"back"}));
        }
        e.update(&response);
        let events = e.flush();
        let receipt = events.iter().find(|row| row["event"] == "stickerSent");
        if case == "accepted" {
            let receipt = receipt.unwrap();
            assert_eq!(receipt["reply"], 42);
            assert_eq!(receipt["replyToken"], 11);
            assert_eq!(receipt["generation"], e.generation);
            assert_eq!(receipt["origin"], generation);
        } else {
            assert!(receipt.is_none(), "{case}");
        }
    }
}

#[test]
fn mixed_alerts_keep_per_notification_sound_flags_outside_chat_content() {
    let mut e = active();
    e.command(&json!({"cmd":"foreground","active":false}));
    e.command(&json!({"cmd":"alerts","enabled":true}));
    let mut update = json!({"@type":"updateNotificationGroup","notification_group_id":7,"chat_id":55,
        "type":{"@type":"notificationGroupTypeMessages"},"total_count":2,"notification_sound_id":"-1",
        "added_notifications":[{"id":101,"is_silent":false,"type":{"@type":"notificationTypeNewMessage","message":msg(55,123)}},
        {"id":102,"is_silent":true,"type":{"@type":"notificationTypeNewMessage","message":msg(55,124)}}]});
    e.update(&update);
    let alert = &e.flush()[0];
    assert_eq!(alert["ids"], json!([101, 102]));
    assert_eq!(alert["audibleIds"], json!([101]));
    update["notification_sound_id"] = json!("0");
    e.update(&update);
    let alert = &e.flush()[0];
    assert_eq!(alert["silent"], true);
    assert_eq!(alert["audibleIds"], json!([]));
}

#[test]
fn stale_media_commands_cannot_fetch_a_matching_message_or_cancel_the_current_file() {
    let mut e = active();
    open(&mut e, 77);
    let previous = e.generation;
    open(&mut e, 55);
    let mut m = msg(55, 19);
    m["content"] = json!({"@type":"messageSticker","sticker":{"format":{"@type":"stickerFormatTgs"},"sticker":{"id":20,"size":65536}}});
    post(&mut e, m);
    e.requests.clear();
    e.download = 88;
    let token = e.media_token;
    for command in [
        json!({"cmd":"media","id":19,"chat":77,"generation":previous}),
        json!({"cmd":"media","id":19,"chat":77,"generation":e.generation}),
        json!({"cmd":"media","id":19,"chat":55,"generation":previous}),
        json!({"cmd":"media","id":19,"chat":55,"generation":e.generation,"topic":33}),
        json!({"cmd":"media","id":19,"chat":55}),
    ] {
        e.command(&command);
        assert!(e.requests.is_empty(), "{command}");
        assert_eq!(e.media_token, token);
        assert_eq!(e.download, 88);
    }
    e.command(&json!({"cmd":"media","id":19,"chat":55,"generation":e.generation}));
    let req = e.requests.last().unwrap();
    assert_eq!(ty(req), "downloadFile");
    assert_eq!(req["file_id"], 20);
}

#[test]
fn stale_secret_creation_does_not_replace_the_conversation_or_its_media() {
    let mut e = active();
    open(&mut e, 55);
    e.command(&json!({"cmd":"secret","id":55}));
    let tag = e.requests.last().unwrap()["@extra"].clone();
    open(&mut e, 77);
    let current = e.generation;
    e.requests.clear();
    e.update(&json!({"@type":"chat","@extra":tag,"id":91,"type":{"@type":"chatTypeSecret","secret_chat_id":4,"user_id":55},
        "last_message":msg(91,1)}));
    assert_eq!(e.chat, 77);
    assert_eq!(e.generation, current);
    assert!(!e.chats.contains_key(&91));
    assert!(e.requests.iter().all(|r| ty(r) != "getChatHistory"));
}

#[test]
fn language_changes_local_labels_without_translating_telegram_content() {
    let mut e = Engine::new(&json!({"uiLanguage":"en","lang":"ru"}));
    let message = |content: V| json!({"@type":"message","id":9,"chat_id":77,"content":content});
    assert_eq!(preview(&message(json!({"@type":"messagePhoto"}))), "Photo");
    assert_eq!(
        preview(&message(
            json!({"@type":"messageText","text":{"text":"Фото"}})
        )),
        "Фото"
    );
    assert_eq!(
        preview(&message(
            json!({"@type":"messageDocument","document":{"file_name":"Фото"}})
        )),
        "File · Фото"
    );
    e.command(&json!({"cmd":"language","value":"ru"}));
    assert_eq!(preview(&message(json!({"@type":"messagePhoto"}))), "Фото");
    e.command(&json!({"cmd":"language","value":"en"}));
    assert_eq!(
        preview(&message(
            json!({"@type":"messageVoiceNote","voice_note":{"duration":8}})
        )),
        "Voice message · 8 s"
    );
    e.command(&json!({"cmd":"language","value":"unknown"}));
    assert_eq!(preview(&message(json!({"@type":"messagePhoto"}))), "Фото");
}

#[test]
fn chat_preview_tracks_the_last_messages_own_protection() {
    let mut e = active();
    let mut last = msg(77, 42);
    last["can_be_saved"] = json!(false);
    e.remember_chat(&json!({"id":77,"has_protected_content":false,"last_message":last}));
    assert_eq!(e.chats[&77]["lastProtected"], true);
    assert_eq!(e.chats[&77]["protected"], false);
    for allowed in [true, false] {
        last["can_be_saved"] = json!(allowed);
        e.update(&json!({"@type":"updateChatLastMessage","chat_id":77,"last_message":last,"positions":[]}));
        assert_eq!(e.chats[&77]["lastProtected"], !allowed);
        assert_eq!(e.chats[&77]["protected"], false);
    }
    e.update(&json!({"@type":"updateChatLastMessage","chat_id":77,"positions":[]}));
    assert_eq!(e.chats[&77]["lastProtected"], false);
}

#[test]
fn language_changes_cached_previews_and_keeps_secret_and_custom_names_private() {
    let mut e = Engine::new(&json!({"uiLanguage":"ru"}));
    let photo = json!({"content":{"@type":"messagePhoto","caption":{"text":"Фото"}}});
    e.remember_chat(&json!({"id":7,"title":"Фото","last_message":photo}));
    e.remember_chat(&json!({"id":8,"title":"Настройки","type":{"@type":"chatTypeSecret","secret_chat_id":1},"last_message":photo}));
    e.remember_chat(
        &json!({"id":9,"last_message":{"content":{"@type":"messageText","text":{"text":"Фото"}}}}),
    );
    e.command(&json!({"cmd":"language","value":"en"}));
    assert_eq!(e.chats[&7]["text"], "Photo Фото");
    assert_eq!(e.chats[&7]["title"], "Фото");
    assert_eq!(e.chats[&8]["text"], "Secret chat");
    assert_eq!(e.chats[&9]["text"], "Фото");
    e.update(&json!({"@type":"updateChatLastMessage","chat_id":7,"last_message":{"content":{"@type":"messageText","text":{"text":"Photo"}}}}));
    e.command(&json!({"cmd":"language","value":"ru"}));
    assert_eq!(e.chats[&7]["text"], "Photo");
    assert_eq!(e.chats[&8]["text"], "Секретный чат");
    assert_eq!(e.chats[&9]["text"], "Фото");
}

#[test]
fn language_follows_the_latest_send_permission_error() {
    let (mut e, generation) = search_result_for_composition();
    e.command(&json!({"cmd":"language","value":"en"}));
    e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
        "permissions":{"can_send_basic_messages":false}}));
    e.command(
        &json!({"cmd":"text","chat":77,"generation":generation,"latest":true,
        "text":"keep draft","token":7}),
    );
    assert!(e.history.detached);
    let events = e.flush();
    let error = events.iter().find(|r| r["event"] == "error").unwrap();
    assert_eq!(error["text"], "No permission to send messages");
}

#[test]
fn language_reports_download_errors_in_the_correct_direction() {
    let mut e = active();
    e.command(&json!({"cmd":"language","value":"en"}));
    e.update(
        &json!({"@type":"error","code":400,"message":"FILE_NOT_FOUND",
        "@extra":["download",e.media_token,{},0]}),
    );
    let events = e.flush();
    let error = events.iter().find(|r| r["event"] == "error").unwrap();
    assert_eq!(error["text"], "Couldn't download file");
}

#[test]
fn sticker_quote_acceptance_survives_backgrounding_before_tdlib_answers() {
    let (mut e, generation) = search_result_for_composition();
    e.command(
        &json!({"cmd":"sticker","chat":77,"generation":generation,"latest":true,"file":56,
        "width":200,"height":200,"emoji":"🙂","reply":42,"replyToken":11}),
    );
    let mut m = msg(77, 62);
    m["@extra"] = e.requests.last().unwrap()["@extra"].clone();
    m["sending_state"] = json!({"@type":"messageSendingStatePending"});
    e.command(&json!({"cmd":"foreground","active":false}));
    e.flush();
    e.update(&m);
    let events = e.flush();
    let receipt = events.iter().find(|r| r["event"] == "stickerSent").unwrap();
    assert_eq!(receipt["replyToken"], 11);
    assert_eq!(receipt["reply"], 42);
    assert_eq!(receipt["chat"], 77);
    assert!(events.iter().all(|r| r["event"] != "history"));
}
