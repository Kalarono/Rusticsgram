use super::*;

fn prepare(name: &str, protected: bool, savable: bool) -> Engine {
    let mut e = active();
    open(&mut e, 77);
    let mut m = msg(77, 8);
    m["can_be_saved"] = json!(savable);
    m["content"] = json!({"@type":"messageDocument","document":{"document":{"id":12,"size":150},
        "file_name":name,"mime_type":"application/octet-stream"}});
    post(&mut e, m);
    if protected {
        e.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true}));
    }
    e.flush();
    e.requests.clear();
    e
}

fn start(e: &mut Engine, properties: V) {
    e.command(&json!({"cmd":"media","id":8,"chat":77,"generation":e.generation,"topic":0}));
    answer(e, "getMessageProperties", properties);
}

fn answer(e: &mut Engine, kind: &str, mut response: V) {
    let req = e.requests.pop().expect("expected TDLib request");
    assert_eq!(ty(&req), kind);
    response["@extra"] = req["@extra"].clone();
    e.update(&response);
}

fn finish(e: &mut Engine) -> V {
    let request = e.requests.last().expect("download request");
    assert_eq!(request["limit"], 33554432);
    answer(
        e,
        "downloadFile",
        json!({"@type":"file","id":12,"size":150,
        "local":{"is_downloading_completed":true,"path":"/private/account-1/files/documents/report"}}),
    );
    e.flush()
        .into_iter()
        .find(|r| r["event"] == "media")
        .unwrap_or_default()
}

fn allow() -> V {
    json!({"@type":"messageProperties","can_be_saved":true})
}

#[test]
fn preview_routes_only_the_real_text_file_suffix_and_exports_only_freshly_authorized_originals() {
    for (name, kind) in [
        ("report.MD", "md"),
        ("a.TxT", "txt"),
        ("новости.2026.md", "md"),
    ] {
        let mut e = prepare(name, false, true);
        start(&mut e, allow());
        let shown = finish(&mut e);
        let source = &shown["source"];
        assert_eq!(source["textFormat"], kind);
        assert_eq!(source["canSave"], true);
        assert_eq!(source["name"], name);
        assert_eq!(source["file"], 12);
        e.command(
            &json!({"cmd":"export","id":8,"file":12,"chat":77,"ticket":567,
                "generation":source["generation"],"topic":source["topic"]}),
        );
        answer(
            &mut e,
            "getMessageProperties",
            json!({"@type":"messageProperties","can_be_saved":false}),
        );
        assert!(!e.flush().iter().any(|v| v["event"] == "export"));
    }
    for name in [
        "file.md.txt.exe",
        "x.txt.pdf",
        "reportmd",
        "x.md ",
        "folder/.md",
    ] {
        let mut e = prepare(name, false, true);
        start(&mut e, allow());
        let result = finish(&mut e);
        assert_eq!(result["kind"], "document");
        assert!(result["source"]["textFormat"].is_null());
    }
}

#[test]
fn protected_text_stays_in_the_secure_viewer_without_export_or_transfer_history() {
    for (protected, savable, permission) in [
        (true, true, allow()),
        (false, false, allow()),
        (
            false,
            true,
            json!({"@type":"messageProperties","can_be_saved":false}),
        ),
        (
            false,
            true,
            json!({"@type":"messageProperties","can_be_saved":true,"has_protected_content_by_other_user":true}),
        ),
    ] {
        let mut e = prepare("readme.md", protected, savable);
        e.me = 10;
        e.history.rows.get_mut(&8).unwrap()["autoDownload"] = json!(true);
        start(&mut e, permission);
        let result = finish(&mut e);
        assert_eq!(result["source"]["textFormat"], "md");
        assert_eq!(result["source"]["canSave"], false);
        e.command(&json!({"cmd":"transfers","ticket":52,"action":"list"}));
        assert!(array(&e.events.last().unwrap()["items"]).is_empty());
    }
}

#[test]
fn no_text_preview_after_revocation_replacement_or_chat_change() {
    for change in 0..5 {
        let mut e = prepare("test.txt", false, true);
        start(&mut e, allow());
        match change {
            0=>e.update(&json!({"@type":"updateChatHasProtectedContent","chat_id":77,"has_protected_content":true})),
            1=>e.history.rows.get_mut(&8).unwrap()["media"]["file"]=json!(66),
            2=>e.history.rows.get_mut(&8).unwrap()["media"]["name"]=json!("script.html"),
            3=>e.history.rows.get_mut(&8).unwrap()["ephemeral"]=json!(true),
            _=>e.generation+=1,
        }
        assert!(finish(&mut e).is_null(), "{change}");
    }
}

#[test]
fn no_document_access_for_secret_chats_or_when_tdlib_refuses_properties() {
    let mut e = prepare("readme.md", false, true);
    e.chats.get_mut(&77).unwrap()["secret"] = json!(4);
    e.command(&json!({"cmd":"media","id":8,"chat":77,"generation":e.generation,"topic":0}));
    assert!(e.requests.is_empty());
    let mut e = prepare("readme.md", false, true);
    start(
        &mut e,
        json!({"@type":"error","code":403,"message":"DENIED"}),
    );
    assert!(!e.requests.iter().any(|v| ty(v) == "downloadFile"));
    assert!(!e.flush().iter().any(|v| v["event"] == "media"));
}
