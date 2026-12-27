use super::*;

fn photo() -> V {
    json!({"@type":"message","id":23,"chat_id":90,"can_be_saved":false,
        "self_destruct_type":{"@type":"messageSelfDestructTypeTimer","self_destruct_time":10},
        "self_destruct_in":0.0,"content":{"@type":"messagePhoto","is_secret":true,
            "caption":{"text":"hidden caption"},"photo":{"minithumbnail":{"data":"cover"},
            "sizes":[{"width":600,"height":480,"photo":{"id":80,"size":128,
            "local":{"path":"private-photo"}}}]}}})
}

fn secret(m: V) -> Engine {
    let mut e = active();
    e.update(&json!({"@type":"updateNewChat","chat":{"id":90,"type":{"@type":"chatTypeSecret","secret_chat_id":4}}}));
    e.update(&json!({"@type":"updateSecretChat","secret_chat":{"id":4,"state":{"@type":"secretChatStateReady"}}}));
    open(&mut e, 90);
    post(&mut e, m);
    e.flush();
    e.requests.clear();
    e
}

fn command(e: &mut Engine, action: &str) {
    e.command(&json!({"cmd":"secretMedia","action":action,"id":23,"chat":90,"generation":e.generation,"token":31}));
}

fn respond(e: &mut Engine, kind: &str, mut value: V) {
    let req = e.requests.pop().expect("expected TDLib request");
    assert_eq!(ty(&req), kind);
    value["@extra"] = req["@extra"].clone();
    e.update(&value);
}

#[test]
fn secret_media_preview_is_opaque_and_only_the_protected_viewer_can_open_it() {
    let mut e = secret(photo());
    let row = &e.history.rows[&23];
    assert_eq!(row["secretMedia"], "photo");
    assert_eq!(row["ephemeral"], true);
    assert!(row["media"].is_null());
    for hidden in ["private-photo", "hidden caption", "cover"] {
        assert!(!row.to_string().contains(hidden));
    }
    for cmd in ["media", "shown", "seen"] {
        e.command(
            &json!({"cmd":cmd,"chat":90,"id":23,"message":23,"ids":[23],"generation":e.generation}),
        );
    }
    assert!(e.requests.is_empty());
    command(&mut e, "prepare");
    assert_eq!(ty(&e.requests[0]), "getMessage");
    respond(&mut e, "getMessage", photo());
    let download = &e.requests[0];
    assert_eq!(ty(download), "downloadFile");
    assert_eq!(download["file_id"], 80);
    assert!(n(&download["limit"]) > 0 && n(&download["limit"]) <= 16 * 1024 * 1024);
    assert!(!download.to_string().contains("hidden caption"));
    respond(
        &mut e,
        "downloadFile",
        json!({"@type":"file","id":80,"size":128,
        "local":{"is_downloading_completed":true,"path":"private-photo"}}),
    );
    assert!(e.requests.is_empty());
    let ready = e.flush();
    assert_eq!(ready[0]["state"], "ready");
    assert!(!json!(ready).to_string().contains("private-photo"));
    command(&mut e, "hold");
    respond(&mut e, "getMessage", photo());
    respond(&mut e, "viewMessages", json!({"@type":"ok"}));
    respond(&mut e, "openMessageContent", json!({"@type":"ok"}));
    assert!(e.flush().is_empty());
    let mut fresh = photo();
    fresh["self_destruct_in"] = json!(3.125);
    respond(&mut e, "getMessage", fresh);
    let shown = e.flush();
    assert_eq!(shown.len(), 1);
    assert_eq!(shown[0]["state"], "show");
    assert_eq!(shown[0]["event"], "secretMedia");
    assert_eq!(shown[0]["path"], "private-photo");
    assert_eq!(shown[0]["remainingMs"], 3125);
    assert_eq!(shown[0]["token"], 31);
    assert_eq!(shown[0]["kind"], "photo");
}

fn fetched(e: &mut Engine, m: V) {
    command(e, "prepare");
    respond(e, "getMessage", m);
    respond(
        e,
        "downloadFile",
        json!({"@type":"file","id":80,"size":128,
        "local":{"is_downloading_completed":true,"path":"private-photo"}}),
    );
    assert_eq!(e.flush()[0]["state"], "ready");
}

fn incoming(e: &mut Engine, m: V) {
    fetched(e, m.clone());
    command(e, "hold");
    respond(e, "getMessage", m);
    respond(e, "viewMessages", json!({"@type":"ok"}));
    respond(e, "openMessageContent", json!({"@type":"ok"}));
}

fn assert_not_disclosed(e: &mut Engine) {
    let v = e.flush();
    assert!(!v
        .iter()
        .any(|e| e["state"] == "show" || e["event"] == "media"));
    assert!(!json!(v).to_string().contains("private-photo"));
}

#[test]
fn secret_media_timer_only_in_an_open_secret_chat_with_a_matching_prompt() {
    for reason in [
        "normal",
        "closed",
        "missingId",
        "immediate",
        "substitute",
        "pending",
        "invalid",
        "oversize",
        "generation",
        "token",
    ] {
        let mut m = photo();
        match reason {
            "normal" => m["chat_id"] = json!(77),
            "immediate" => {
                m["self_destruct_type"] = json!({"@type":"messageSelfDestructTypeImmediately"})
            }
            "substitute" => m["ephemeral_content"] = json!({"can_be_saved":false}),
            "pending" => m["sending_state"] = json!({"@type":"messageSendingStatePending"}),
            "invalid" => m["self_destruct_type"]["self_destruct_time"] = json!(0),
            "missingId" => m["content"]["photo"]["sizes"][0]["photo"]["id"] = json!(0),
            "oversize" => {
                m["content"]["photo"]["sizes"][0]["photo"]["size"] = json!(16 * 1024 * 1024 + 1)
            }
            _ => {}
        }
        let mut e = if reason == "normal" {
            let mut e = active();
            open(&mut e, 77);
            post(&mut e, m);
            e
        } else {
            secret(m)
        };
        if reason == "closed" {
            e.update(&json!({"@type":"updateSecretChat","secret_chat":{"id":4,"state":{"@type":"secretChatStateClosed"}}}));
        }
        e.requests.clear();
        e.command(&json!({"cmd":"secretMedia","action":"prepare","id":23,"chat":e.chat,
            "generation":e.generation+u64::from(reason=="generation"),"token":if reason=="token" {0} else {31}}));
        assert!(e.requests.is_empty(), "{reason}");
        assert_not_disclosed(&mut e);
    }
}

#[test]
fn secret_media_never_renews_a_timer_or_shows_a_changed_file_or_failed_open() {
    for scenario in [
        "zero",
        "expired",
        "file",
        "chat",
        "different",
        "type",
        "missing",
        "openError",
        "viewError",
    ] {
        let mut m = photo();
        let mut e = secret(m.clone());
        fetched(&mut e, m.clone());
        command(&mut e, "hold");
        respond(&mut e, "getMessage", m.clone());
        let reply = |fail| {
            if fail {
                json!({"@type":"error","code":400,"message":"secret"})
            } else {
                json!({"@type":"ok"})
            }
        };
        respond(&mut e, "viewMessages", reply(scenario == "viewError"));
        if scenario != "viewError" {
            respond(&mut e, "openMessageContent", reply(scenario == "openError"));
        }
        if !matches!(scenario, "openError" | "viewError") {
            m["self_destruct_in"] = json!(1.0);
            match scenario {
                "zero" => m["self_destruct_in"] = json!(0.0),
                "expired" => m["self_destruct_in"] = json!(0.0001),
                "file" => m["content"]["photo"]["sizes"][0]["photo"]["id"] = json!(81),
                "chat" => m["chat_id"] = json!(77),
                "different" => m["id"] = json!(24),
                "type" => m["self_destruct_type"] = V::Null,
                "missing" => m = json!({"@type":"error","code":404}),
                _ => unreachable!(),
            }
            respond(&mut e, "getMessage", m);
        }
        assert_not_disclosed(&mut e);
    }
}

#[test]
fn secret_media_revocation_invalidates_queued_display_and_late_results() {
    for queued in [true, false] {
        for reason in [
            "released",
            "background",
            "chat",
            "auth",
            "content",
            "deleted",
            "closed",
            "evicted",
            "ephemeral",
        ] {
            let mut e = secret(photo());
            incoming(&mut e, photo());
            let mut m = photo();
            m["self_destruct_in"] = json!(1.5);
            m["@extra"] = e.requests.pop().unwrap()["@extra"].clone();
            if queued {
                e.update(&m);
            }
            match reason {
                "released"=>command(&mut e,"close"),
                "background"=>e.command(&json!({"cmd":"foreground","active":false})),
                "auth"=>state(&mut e,"LoggingOut"),
                "chat"=>{open(&mut e,77);},
                "content"=>e.update(&json!({"@type":"updateMessageContent","chat_id":90,"message_id":23,"new_content":{"@type":"messageExpiredPhoto"}})),
                "deleted"=>e.update(&json!({"@type":"updateDeleteMessages","chat_id":90,"message_ids":[23],"is_permanent":true})),
                "closed"=>e.update(&json!({"@type":"updateSecretChat","secret_chat":{"id":4,"state":{"@type":"secretChatStateClosed"}}})),
                "evicted"=>{e.history.rows.remove(&23);},
                "ephemeral"=>e.update(&json!({"@type":"updateMessageEphemeralContent","chat_id":90,"message_id":23,"ephemeral_content":{"can_be_saved":false}})),
                _=>unreachable!()
            }
            if !queued {
                e.update(&m);
            }
            assert_not_disclosed(&mut e);
        }
    }
}

#[test]
fn secret_media_uses_a_bounded_private_viewer_for_supported_media_and_documents() {
    for (kind, content) in [
        (
            "video",
            json!({"@type":"messageVideo","video":{"video":{"id":80}}}),
        ),
        (
            "videoNote",
            json!({"@type":"messageVideoNote","video_note":{"video":{"id":80}}}),
        ),
        (
            "gif",
            json!({"@type":"messageAnimation","animation":{"mime_type":"image/gif","animation":{"id":80}}}),
        ),
        (
            "gifVideo",
            json!({"@type":"messageAnimation","animation":{"mime_type":"video/mp4","animation":{"id":80}}}),
        ),
        (
            "voice",
            json!({"@type":"messageVoiceNote","voice_note":{"voice":{"id":80}}}),
        ),
        (
            "audio",
            json!({"@type":"messageAudio","audio":{"title":"hidden caption","audio":{"id":80}}}),
        ),
        (
            "photo",
            json!({"@type":"messageDocument","document":{"mime_type":"image/jpeg","file_name":"private-photo","document":{"id":80}}}),
        ),
        (
            "video",
            json!({"@type":"messageDocument","document":{"mime_type":"video/mp4","document":{"id":80}}}),
        ),
        (
            "unsupported",
            json!({"@type":"messageDocument","document":{"mime_type":"application/octet-stream","document":{"id":80}}}),
        ),
    ] {
        let mut m = photo();
        m["content"] = content;
        let mut e = secret(m.clone());
        let row = &e.history.rows[&23];
        assert!(!row.to_string().contains("hidden caption"));
        assert!(!row.to_string().contains("private-photo"));
        if kind == "unsupported" {
            assert!(row["secretMedia"].is_null());
            command(&mut e, "prepare");
            assert!(e.requests.is_empty());
            continue;
        }
        assert_eq!(row["secretMedia"], kind);
        incoming(&mut e, m.clone());
        m["self_destruct_in"] = json!(9.0);
        m["auto_delete_in"] = json!(1.25);
        respond(&mut e, "getMessage", m);
        let shown = e.flush();
        assert_eq!(shown[0]["remainingMs"], 1250);
        assert_eq!(shown[0]["kind"], kind);
    }
}

#[test]
fn secret_media_invalidates_ordinary_files_in_flight_or_waiting_for_a_frame() {
    for queued in [false, true] {
        for reason in ["ephemeral", "secret"] {
            let mut plain = photo();
            plain["self_destruct_type"] = V::Null;
            plain["content"]["is_secret"] = json!(false);
            let mut e = secret(plain);
            e.command(&json!({"cmd":"media","id":23,"chat":90,"generation":e.generation}));
            let req = e.requests.pop().unwrap();
            assert_eq!(ty(&req), "downloadFile");
            let file = json!({"@type":"file","@extra":req["@extra"],"id":80,"size":128,
                "local":{"is_downloading_completed":true,"path":"private-photo"}});
            if queued {
                e.update(&file);
            }
            let change = if reason == "ephemeral" {
                json!({"@type":"updateMessageEphemeralContent","chat_id":90,"message_id":23,
                    "ephemeral_content":{"can_be_saved":false,"content":photo()["content"]}})
            } else {
                json!({"@type":"updateMessageContent","chat_id":90,"message_id":23,
                    "new_content":photo()["content"]})
            };
            e.update(&change);
            if !queued {
                e.update(&file);
            }
            assert_eq!(e.history.rows[&23]["ephemeral"], true);
            let events = e.flush();
            assert!(
                !events.iter().any(|e| e["event"] == "media"),
                "{reason}, queued={queued}"
            );
            assert!(events.iter().any(|e| e["event"] == "mediaCancelled"));
            assert!(!json!(events).to_string().contains("private-photo"));
        }
    }
}

#[test]
fn secret_media_cancellation_during_download_ignores_replay_after_a_new_hold() {
    let mut e = secret(photo());
    command(&mut e, "prepare");
    respond(&mut e, "getMessage", photo());
    let download = e.requests.pop().unwrap();
    command(&mut e, "close");
    assert_eq!(ty(&e.requests.pop().unwrap()), "cancelDownloadFile");
    let late = json!({"@type":"file","id":80,"size":128,"@extra":download["@extra"],
        "local":{"is_downloading_completed":true,"path":"private-photo"}});
    assert_eq!(e.flush()[0]["state"], "closed");
    command(&mut e, "prepare");
    respond(&mut e, "getMessage", photo());
    e.update(&late);
    assert!(e.flush().is_empty());
    assert_eq!(e.download, 80);
    respond(&mut e, "downloadFile", json!({"@type":"error","code":400}));
    assert_eq!(e.flush()[0]["state"], "failed");
    e.update(&late);
    assert!(e.flush().is_empty());
}

#[test]
fn secret_media_outgoing_never_sends_read_or_open_and_respects_the_shorter_deadline() {
    for (remaining, auto, ms) in [(0.0, 0.0, 10000), (1.25, 8.0, 1250), (9.0, 0.5, 500)] {
        let mut m = photo();
        m["is_outgoing"] = json!(true);
        let mut e = secret(m.clone());
        fetched(&mut e, m.clone());
        command(&mut e, "hold");
        m["self_destruct_in"] = json!(remaining);
        m["auto_delete_in"] = json!(auto);
        respond(&mut e, "getMessage", m);
        assert!(e.requests.is_empty());
        assert_eq!(e.flush()[0]["remainingMs"], ms);
        e.update(&json!({"@type":"updateMessageContentOpened","chat_id":90,"message_id":23}));
        assert_eq!(e.flush()[0]["state"], "closed");
    }
}

#[test]
fn secret_media_cannot_be_exported_as_an_ordinary_document() {
    let mut m = photo();
    m["content"] = json!({"@type":"messageDocument","document":{"mime_type":"image/jpeg","file_name":"private-photo","document":{"id":80}}});
    let mut e = secret(m);
    e.command(
        &json!({"cmd":"export","id":23,"chat":90,"file":80,"ticket":7,
            "generation":e.generation,"topic":0}),
    );
    assert!(e.requests.is_empty());
    assert!(e
        .flush()
        .iter()
        .all(|v| v["event"] != "export" && v["event"] != "media"));
}
