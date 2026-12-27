use super::*;

fn engine() -> Engine {
    let mut e = Engine {
        auth: "Ready".into(),
        foreground: true,
        chat: 77,
        me: 8,
        generation: 3,
        ..Engine::default()
    };
    e.chats
        .insert(77, json!({"id":77,"write":true,"title":"Test"}));
    e
}

fn list(e: &mut Engine) -> V {
    e.command(&json!({"cmd":"transfers","ticket":11,"action":"list"}));
    let event = e.events.pop().expect("transfer list");
    assert_eq!(event["event"], "transfers");
    assert_eq!(event["ticket"], 11);
    assert_eq!(event["owner"], 8);
    event["items"].clone()
}

fn action(e: &mut Engine, row: &V, name: &str) {
    e.command(&json!({"cmd":"transfers","key":row["key"],"ticket":11,"action":name}));
}

fn view(e: &mut Engine) -> V {
    e.history.rows.insert(
        40,
        json!({"id":40,"autoDownload":true,"media":{"file":72,"size":1500,"kind":"photo"}}),
    );
    e.command(&json!({"cmd":"media","chat":77,"generation":3,"id":40}));
    let req = e.requests.pop().expect("view download");
    assert_eq!(ty(&req), "downloadFile");
    req
}

#[test]
fn stops_only_the_selected_viewer_and_ignores_late_completion() {
    let mut e = engine();
    let req = view(&mut e);
    e.update(&json!({"@type":"updateFile","file":{"id":72,"size":1500,
        "local":{"downloaded_size":500,"path":"PRIVATE"},"remote":{"uploaded_size":19}}}));
    let rows = list(&mut e);
    let row = &rows[0];
    assert_eq!(row["upload"], false);
    assert_eq!(row["done"], 500);
    assert_eq!(row["total"], 1500);
    assert_eq!(row["title"], "Test");
    assert_eq!(row["kind"], "photo");
    assert_eq!(row["canCancel"], true);
    assert!(!rows.to_string().contains("PRIVATE"));
    action(&mut e, row, "stop");
    let stop = e.requests.pop().expect("explicit stop");
    assert_eq!(ty(&stop), "cancelDownloadFile");
    assert_eq!(stop["file_id"], 72);
    assert!(e.events.iter().any(|e| e["event"] == "mediaCancelled"));
    e.update(&json!({"@type":"file","id":72,"@extra":req["@extra"],"local":{"is_downloading_completed":true}}));
    assert_eq!(list(&mut e)[0]["state"], "stopped");
    assert!(!e.events.iter().any(|e| e["event"] == "media"));
}

fn original() -> V {
    json!({"@type":"message","id":40,"chat_id":77,"can_be_saved":true,
        "content":{"@type":"messagePhoto","photo":{"sizes":[{"width":960,"height":540,"photo":{"id":72,"size":1500}}]}}})
}

fn reply(e: &mut Engine, req: &V, mut result: V) {
    result["@extra"] = req["@extra"].clone();
    e.update(&result);
}

#[test]
fn retry_revalidates_current_message_and_only_fills_the_cache() {
    let mut e = engine();
    let req = view(&mut e);
    reply(
        &mut e,
        &req,
        json!({"@type":"error","code":400,"message":"PRIVATE"}),
    );
    let row = list(&mut e)[0].clone();
    assert_eq!(row["state"], "failed");
    assert_eq!(row["canRetry"], true);
    assert!(!row.to_string().contains("PRIVATE"));
    action(&mut e, &row, "retry");
    action(&mut e, &row, "retry");
    let check = e.requests.pop().expect("check source");
    assert_eq!(ty(&check), "getMessage");
    assert_eq!(check["message_id"], 40);
    assert!(e.requests.is_empty());
    reply(&mut e, &check, original());
    let dl = e.requests.pop().expect("download");
    assert_eq!(ty(&dl), "downloadFile");
    assert_eq!(dl["file_id"], 72);
    assert_eq!(dl["limit"], 16 * 1024 * 1024);
    reply(
        &mut e,
        &dl,
        json!({"@type":"file","id":72,"size":1500,"local":{"is_downloading_completed":true,"path":"/PRIVATE"}}),
    );
    assert_eq!(list(&mut e)[0]["state"], "done");
    assert!(!e.events.iter().any(|e| e["event"] == "media"));
}

#[test]
fn retry_never_downloads_changed_protected_or_deleted_content() {
    for case in [
        "deleted", "secret", "expired", "changed", "other", "hidden", "account", "tooLarge",
        "spoiler",
    ] {
        let mut e = engine();
        let _req = view(&mut e);
        let row = list(&mut e)[0].clone();
        action(&mut e, &row, "stop");
        e.requests.clear();
        action(&mut e, &row, "retry");
        let check = e.requests.pop().expect("check source");
        let mut m = original();
        match case {
            "deleted" => m = json!({"@type":"error"}),
            "secret" => m["content"]["is_secret"] = json!(true),
            "expired" => m["self_destruct_type"] = json!({"@type":"messageSelfDestructTypeTimer"}),
            "changed" => m["content"]["photo"]["sizes"][0]["photo"]["id"] = json!(73),
            "other" => m["chat_id"] = json!(99),
            "hidden" => m["can_be_saved"] = json!(false),
            "account" => e.me = 11,
            "tooLarge" => {
                m["content"]["photo"]["sizes"][0]["photo"]["size"] = json!(17 * 1024 * 1024)
            }
            _ => m["content"]["has_spoiler"] = json!(true),
        }
        reply(&mut e, &check, m);
        assert!(e.requests.is_empty(), "{case}");
    }
}

#[test]
fn another_consumer_and_stale_screens_cannot_be_cancelled() {
    let mut e = engine();
    let _ = view(&mut e);
    let row = list(&mut e)[0].clone();
    e.send(
        json!({"@type":"downloadFile","file_id":72,"synchronous":true,"@extra":["musicFile",1,2]}),
    );
    e.requests.clear();
    e.command(&json!({"cmd":"transfers","ticket":9,"action":"stop","key":row["key"]}));
    assert_eq!(list(&mut e)[0]["state"], "active");
    action(&mut e, &row, "stop");
    assert_eq!(list(&mut e)[0]["state"], "stopped");
    assert!(e.requests.is_empty());
    assert_eq!(e.file_consumers.len(), 1);
}

fn outgoing(id: i64, file: i64) -> V {
    json!({"@type":"message","id":id,"chat_id":77,"is_outgoing":true,
        "sender_id":{"@type":"messageSenderUser","user_id":8},
        "sending_state":{"@type":"messageSendingStatePending"},"content":{"@type":"messageDocument",
        "document":{"file_name":"private.txt","document":{"id":file,"size":1500,
        "local":{"path":"SECRET"},"remote":{"uploaded_size":200}}}}})
}

fn upload(e: &mut Engine, id: i64, file: i64) {
    e.command(&json!({"cmd":"file","chat":77,"generation":3,"file":format!("/private/{id}.txt")}));
    let req = e.requests.pop().expect("send input");
    assert_eq!(ty(&req), "sendMessage");
    reply(e, &req, outgoing(id, file));
}

fn sent(e: &mut Engine, id: i64, file: i64) {
    let mut m = outgoing(id + 100, file);
    m["sending_state"] = V::Null;
    e.update(&json!({"@type":"updateMessageSendSucceeded","old_message_id":id,"message":m}));
}

#[test]
fn cancel_pending_upload_checks_current_rights_and_deletes_only_its_temporary_id() {
    let mut e = engine();
    upload(&mut e, 21, 76);
    upload(&mut e, 22, 76);
    e.update(&json!({"@type":"updateFile","file":{"id":76,"size":1500,
        "local":{"downloaded_size":1500},"remote":{"uploaded_size":500}}}));
    let rows = list(&mut e);
    assert_eq!(array(&rows).len(), 2);
    assert_eq!(rows[0]["upload"], true);
    assert_eq!(rows[0]["done"], 500);
    assert!(!rows.to_string().contains("private"));
    action(&mut e, &rows[0], "stop");
    let check = e.requests.pop().expect("message check");
    assert_eq!(ty(&check), "getMessage");
    assert_eq!(check["message_id"], 22);
    reply(&mut e, &check, outgoing(22, 76));
    let rights = e.requests.pop().expect("delete check");
    assert_eq!(ty(&rights), "getMessageProperties");
    reply(
        &mut e,
        &rights,
        json!({"@type":"messageProperties","can_be_deleted_only_for_self":true}),
    );
    let stop = e.requests.pop().expect("cancel one outgoing message");
    assert_eq!(ty(&stop), "deleteMessages");
    assert_eq!(stop["message_ids"], json!([22]));
    assert_eq!(stop["revoke"], false);
    assert!(e.uploads.contains_key(&(77, 22)));
    reply(&mut e, &stop, json!({"@type":"ok"}));
    assert_eq!(list(&mut e)[0]["state"], "stopped");
    assert!(e.uploads.contains_key(&(77, 21)));
    assert_eq!(
        e.events.iter().filter(|v| v["event"] == "cleanup").count(),
        1
    );
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "cleanup" && v["path"] == "/private/22.txt"));
}

#[test]
fn delivery_or_lost_rights_during_cancel_never_delete_a_sent_or_foreign_message() {
    for mode in [
        "delivered",
        "revoked",
        "foreign",
        "file",
        "paused",
        "different",
        "done",
        "stale",
    ] {
        let mut e = engine();
        upload(&mut e, 21, 76);
        let row = list(&mut e)[0].clone();
        action(&mut e, &row, "stop");
        let check = e.requests.pop().expect("message check");
        let mut m = outgoing(21, 76);
        match mode {
            "different" => m["id"] = json!(99),
            "foreign" => m["is_outgoing"] = json!(false),
            "file" => m["content"]["document"]["document"]["id"] = json!(77),
            "done" => m["sending_state"] = V::Null,
            "stale" => e.me = 11,
            _ => {}
        }
        reply(&mut e, &check, m);
        if matches!(mode, "revoked" | "delivered" | "paused") {
            let req = e.requests.pop().expect("rights");
            if mode == "delivered" {
                sent(&mut e, 21, 76);
            }
            if mode == "paused" {
                e.foreground = false;
            }
            reply(
                &mut e,
                &req,
                json!({"@type":"messageProperties","can_be_deleted_only_for_self":mode!="revoked"}),
            );
        }
        assert!(
            !e.requests.iter().any(|r| ty(r) == "deleteMessages"),
            "{mode}"
        );
        if mode == "delivered" {
            assert_eq!(list(&mut e)[0]["state"], "done");
        }
    }
}

fn failed(id: i64, file: i64) -> V {
    let mut m = outgoing(id, file);
    m["sending_state"] = json!({"@type":"messageSendingStateFailed","can_retry":true,"retry_after":0.0,
        "error":{"@type":"error","code":400,"message":"DO_NOT_EXPOSE"}});
    m
}

fn fail(e: &mut Engine, m: &V) {
    e.update(&json!({"@type":"updateMessageSendFailed","old_message_id":21,"message":m}));
}

#[test]
fn retry_uses_telegram_failed_id_and_keeps_only_the_private_copy_until_completion() {
    let mut e = engine();
    upload(&mut e, 21, 76);
    fail(&mut e, &failed(23, 76));
    let row = list(&mut e)[0].clone();
    assert_eq!(row["state"], "failed");
    assert_eq!(row["canRetry"], true);
    assert!(!row.to_string().contains("DO_NOT_EXPOSE"));
    assert!(e.uploads.is_empty());
    assert!(!e.events.iter().any(|v| v["event"] == "cleanup"));
    action(&mut e, &row, "retry");
    action(&mut e, &row, "retry");
    let check = e.requests.pop().expect("check again");
    assert_eq!(ty(&check), "getMessage");
    assert_eq!(check["message_id"], 23);
    reply(&mut e, &check, failed(23, 76));
    let retry = e.requests.pop().expect("resend");
    assert!(e.requests.is_empty());
    assert_eq!(ty(&retry), "resendMessages");
    assert_eq!(retry["message_ids"], json!([23]));
    assert_eq!(retry["paid_message_star_count"], 0);
    e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"is_permanent":true,"message_ids":[23]}));
    reply(
        &mut e,
        &retry,
        json!({"@type":"messages","messages":[outgoing(24,76)]}),
    );
    assert_eq!(list(&mut e)[0]["state"], "active");
    assert!(e.uploads.contains_key(&(77, 24)));
    assert!(!e.events.iter().any(|v| v["event"] == "cleanup"));
    sent(&mut e, 24, 76);
    assert_eq!(list(&mut e)[0]["state"], "done");
    assert!(e.uploads.is_empty());
    assert_eq!(
        e.events.iter().filter(|v| v["event"] == "cleanup").count(),
        1
    );
    assert!(e
        .events
        .iter()
        .any(|v| v["event"] == "cleanup" && v["path"] == "/private/21.txt"));
}

#[test]
fn forbidden_changed_delayed_and_paid_retries_never_reach_resend() {
    for mode in [
        "sender",
        "quote",
        "drop",
        "paid",
        "delayed",
        "no",
        "different",
        "revoked",
        "foreign",
        "offline",
    ] {
        let mut e = engine();
        upload(&mut e, 21, 76);
        fail(&mut e, &failed(23, 76));
        let row = list(&mut e)[0].clone();
        action(&mut e, &row, "retry");
        let req = e.requests.pop().expect("preflight");
        let mut m = failed(23, 76);
        let state = &mut m["sending_state"];
        match mode {
            "sender" => state["need_another_sender"] = json!(true),
            "quote" => state["need_another_reply_quote"] = json!(true),
            "drop" => state["need_drop_reply"] = json!(true),
            "paid" => state["required_paid_message_star_count"] = json!(1),
            "delayed" => state["retry_after"] = json!(1.5),
            "no" => state["can_retry"] = json!(false),
            "different" => m["id"] = json!(99),
            "foreign" => m["sender_id"]["user_id"] = json!(99),
            "revoked" => {
                e.chats.get_mut(&77).unwrap()["deniedMedia"] = json!(["can_send_documents"])
            }
            _ => m = json!({"@type":"error","code":500}),
        }
        reply(&mut e, &req, m);
        assert!(e.requests.is_empty(), "{mode}");
        assert_eq!(list(&mut e)[0]["state"], "failed");
        if mode == "delayed" {
            assert_eq!(list(&mut e)[0]["canRetry"], false);
        }
    }
}

#[test]
fn non_retryable_failure_and_explicit_deletion_release_copies_exactly_once() {
    for retryable in [true, false] {
        let mut e = engine();
        upload(&mut e, 21, 76);
        let mut m = failed(23, 76);
        m["sending_state"]["can_retry"] = json!(retryable);
        fail(&mut e, &m);
        assert_eq!(list(&mut e)[0]["canRetry"], retryable);
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"is_permanent":true,"message_ids":[23]}));
        assert_eq!(list(&mut e)[0]["canRetry"], false);
        assert_eq!(
            e.events.iter().filter(|v| v["event"] == "cleanup").count(),
            1
        );
    }
}

#[test]
fn terminal_updates_before_send_or_resend_responses_cannot_revive_pending_items() {
    for first in [true, false] {
        let mut e = engine();
        let ack = if first {
            e.command(&json!({"cmd":"file","chat":77,"generation":3,"file":"/private/test.txt"}));
            e.requests.pop().unwrap()
        } else {
            upload(&mut e, 21, 76);
            fail(&mut e, &failed(23, 76));
            let row = list(&mut e)[0].clone();
            action(&mut e, &row, "retry");
            let check = e.requests.pop().unwrap();
            reply(&mut e, &check, failed(23, 76));
            e.requests.pop().unwrap()
        };
        sent(&mut e, 24, 76);
        let m = outgoing(24, 76);
        reply(
            &mut e,
            &ack,
            if first {
                m
            } else {
                json!({"@type":"messages","messages":[m]})
            },
        );
        assert!(e.uploads.is_empty(), "first={first}");
        assert_eq!(list(&mut e)[0]["state"], "done");
        assert!(!e.history.rows.contains_key(&24));
        assert_eq!(
            e.events.iter().filter(|v| v["event"] == "cleanup").count(),
            1
        );
    }
}

#[test]
fn failed_upload_before_local_ack_keeps_the_final_failed_id_for_retry() {
    let mut e = engine();
    e.command(&json!({"cmd":"file","chat":77,"generation":3,"file":"/private/test.txt"}));
    let ack = e.requests.pop().unwrap();
    fail(&mut e, &failed(23, 76));
    reply(&mut e, &ack, outgoing(21, 76));
    let row = list(&mut e)[0].clone();
    assert_eq!(row["canRetry"], true);
    action(&mut e, &row, "retry");
    assert_eq!(e.requests.pop().unwrap()["message_id"], 23);
    assert!(!e.history.rows.contains_key(&21));
}

#[test]
fn a_retry_never_cancels_the_viewer_that_joined_after_it_started() {
    let mut e = engine();
    let _ = view(&mut e);
    let row = list(&mut e)[0].clone();
    action(&mut e, &row, "stop");
    e.requests.clear();
    action(&mut e, &row, "retry");
    let check = e.requests.pop().unwrap();
    reply(&mut e, &check, original());
    let cache = e.requests.pop().unwrap();
    let viewer = view(&mut e);
    action(&mut e, &row, "stop");
    assert!(e.requests.is_empty());
    reply(&mut e, &cache, json!({"@type":"error","code":400}));
    assert_eq!(list(&mut e)[1]["state"], "stopped");
    reply(
        &mut e,
        &viewer,
        json!({"@type":"file","id":72,"size":1500,
        "local":{"is_downloading_completed":true,"path":"/valid"}}),
    );
    assert_eq!(list(&mut e)[0]["state"], "done");
    assert!(e.events.iter().any(|e| e["event"] == "media"));
}

#[test]
fn logout_during_resend_cleans_rejections_and_rebinds_accepted_uploads_without_display() {
    for status in ["rejected", "accepted", "delivered", "early"] {
        let mut e = engine();
        upload(&mut e, 21, 76);
        fail(&mut e, &failed(23, 76));
        let row = list(&mut e)[0].clone();
        action(&mut e, &row, "retry");
        let req = e.requests.pop().unwrap();
        reply(&mut e, &req, failed(23, 76));
        let resend = e.requests.pop().unwrap();
        assert_eq!(ty(&resend), "resendMessages");
        e.update(&json!({"@type":"updateAuthorizationState","authorization_state":{"@type":"authorizationStateLoggingOut"}}));
        assert!(!e.events.iter().any(|e| e["event"] == "cleanup"));
        e.events.clear();
        let mut m = outgoing(26, 76);
        if status == "delivered" {
            m["sending_state"] = V::Null;
        }
        if status == "early" {
            sent(&mut e, 26, 76);
        }
        let ack = if status == "rejected" {
            json!({"@type":"error","code":400})
        } else {
            json!({"@type":"messages","messages":[m]})
        };
        reply(&mut e, &resend, ack.clone());
        reply(&mut e, &resend, ack);
        if status == "accepted" {
            assert!(!e.events.iter().any(|e| e["event"] == "cleanup"));
            assert!(e.uploads.contains_key(&(77, 26)));
            sent(&mut e, 26, 76);
        }
        assert!(e.uploads.is_empty(), "{status}");
        assert_eq!(
            e.events
                .iter()
                .filter(|v| v["event"] == "cleanup" && v["path"] == "/private/21.txt")
                .count(),
            1,
            "{status}"
        );
        assert!(!e
            .events
            .iter()
            .any(|e| matches!(s(&e["event"]), "transfers" | "media" | "roomDelivery")));
    }
}
