use super::*;
use serde_json::json;

fn start() -> V {
    json!({"cmd":"secondaryStart","slot":2,"token":123,"owner":12345,
        "dir":"private","key":"secret","api":123,"hash":"hash","lang":"en",
        "model":"device","system":"android"})
}

fn auth(s: &mut Secondary, state: &str) {
    s.update(&json!({"@type":"updateAuthorizationState","authorization_state":{"@type":state}}));
}

fn group(id: i64, ids: &[i64], removed: &[i64]) -> V {
    let added: Vec<V> = ids
        .iter()
        .map(|id| {
            json!({"id":id,"is_silent":false,
        "type":{"@type":"notificationTypeNewMessage","message_id":999}})
        })
        .collect();
    json!({"@type":"updateNotificationGroup","notification_group_id":id,
        "type":{"@type":"notificationGroupTypeMessages"},"chat_id":777,
        "notification_sound_id":1,"total_count":ids.len(),"added_notifications":added,
        "removed_notification_ids":removed})
}

fn verify(s: &mut Secondary, id: i64) {
    let req = s
        .requests
        .iter()
        .find(|r| r["@type"] == "getMe")
        .unwrap()
        .clone();
    s.update(&json!({"@type":"user","id":id,"@extra":req["@extra"],"first_name":"private"}));
}

#[test]
fn startup_sends_version_and_consumes_key_when_initializing() {
    let mut s = Secondary::new(&start());
    assert_eq!(s.requests[0]["@type"], "getOption");
    assert_eq!(s.requests[0]["name"], "version");
    auth(&mut s, "authorizationStateWaitTdlibParameters");
    let p = s
        .requests
        .iter()
        .find(|r| r["@type"] == "setTdlibParameters")
        .unwrap();
    assert_eq!(p["database_directory"], "private/db");
    assert_eq!(p["files_directory"], "private/files");
    assert_eq!(p["database_encryption_key"], "secret");
    let before = s.requests.len();
    auth(&mut s, "authorizationStateWaitTdlibParameters");
    assert_eq!(s.requests.len(), before);
}

#[test]
fn identity_gates_alerts_and_never_uses_foreground_requests() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateWaitTdlibParameters");
    auth(&mut s, "authorizationStateReady");
    s.update(&group(5, &[10], &[]));
    assert!(s.events.is_empty());
    verify(&mut s, 12345);
    assert_eq!(
        s.events[0],
        json!({"event":"secondaryState","slot":2,"token":123,"stage":"ready"})
    );
    assert_eq!(
        s.events[1],
        json!({"event":"secondaryAlert","slot":2,"token":123,
        "group":5,"count":1,"added":true,"ids":[10],"silent":false,"audibleIds":[10]})
    );
    assert!(s.requests.iter().all(|r| r["@type"] != "getChats"));
    assert!(s.requests.iter().any(|r| r["@type"] == "setOption"
        && r["name"] == "online"
        && r["value"]["value"] == false));
    assert!(s.requests.iter().any(|r| r["@type"] == "setOption"
        && r["name"] == "notification_group_count_max"
        && r["value"]["value"] == 4));
}

#[test]
fn wrong_identity_and_credentials_close_without_alerts() {
    for state in [
        "authorizationStateWaitPhoneNumber",
        "authorizationStateWaitCode",
        "authorizationStateWaitPassword",
        "authorizationStateLoggingOut",
    ] {
        let mut s = Secondary::new(&start());
        auth(&mut s, state);
        assert_eq!(s.events[0]["stage"], "invalid");
        assert_eq!(s.requests.last().unwrap()["@type"], "close");
        assert!(!s.closed);
    }
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    s.update(&group(5, &[10], &[]));
    verify(&mut s, 999);
    assert_eq!(s.events[0]["stage"], "invalid");
    assert!(s.events.iter().all(|e| e["event"] != "secondaryAlert"));
}

#[test]
fn verified_group_forwards_partial_removals_without_message_data() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    verify(&mut s, 12345);
    s.update(&group(5, &[10, 11], &[]));
    let mut update = group(5, &[], &[10]);
    update["total_count"] = json!(1);
    s.update(&update);
    let read = s.events.last().unwrap();
    assert_eq!(read["count"], 1);
    assert_eq!(read["removedIds"], json!([10]));
    assert_eq!(read["added"], false);
    assert_eq!(read["silent"], true);
    assert!(read.get("chat").is_none());
    assert!(read.get("text").is_none());
    let removed: Vec<_> = (1..=MAX_IDS as i64 + 1).collect();
    s.update(&group(5, &[99], &removed));
    let replacing = s.events.last().unwrap();
    assert_eq!(replacing["reset"], true);
    assert_eq!(replacing["ids"], json!([99]));
    assert!(replacing.get("removedIds").is_none());
}

#[test]
fn pending_notifications_respect_removal_and_group_bound() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    for id in 1..=6 {
        s.update(&group(id, &[id * 10], &[]));
    }
    s.update(&group(6, &[], &[60]));
    verify(&mut s, 12345);
    let alerts: Vec<&V> = s
        .events
        .iter()
        .filter(|e| e["event"] == "secondaryAlert")
        .collect();
    assert!(alerts.len() <= 4);
    assert!(alerts.iter().all(|e| e["group"] != 6));
    assert!(alerts.iter().any(|e| e["group"] == 5));
}

#[test]
fn errors_and_closing_ignore_late_responses() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    let req = s
        .requests
        .iter()
        .find(|r| r["@type"] == "getMe")
        .unwrap()
        .clone();
    s.update(&json!({"@type":"error","code":500,"message":"private","@extra":req["@extra"]}));
    assert_eq!(s.events[0]["stage"], "error");
    let count = s.requests.len();
    s.close();
    s.update(&json!({"@type":"user","id":12345,"@extra":req["@extra"]}));
    assert_eq!(s.requests.len(), count);
    assert_eq!(s.events.len(), 1);
    auth(&mut s, "authorizationStateClosed");
    assert!(s.closed);
    assert_eq!(s.events.last().unwrap()["stage"], "closed");
}

#[test]
fn active_snapshot_and_nonmessage_content_are_filtered() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    verify(&mut s, 12345);
    s.events.clear();
    let mut g = group(5, &[10], &[]);
    g["type"] = json!({"@type":"notificationGroupTypeCalls"});
    s.update(&g);
    let mut g = group(6, &[11], &[]);
    g["added_notifications"][0]["type"] = json!({"@type":"notificationTypeNewPushMessage"});
    s.update(&g);
    assert!(s.events.is_empty());
}

#[test]
fn tdlib_int64_sound_is_a_string_on_the_wire() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    verify(&mut s, 12345);
    let mut g = group(5, &[10], &[]);
    g["notification_sound_id"] = json!("123456789012345");
    s.update(&g);
    assert_eq!(s.events.last().unwrap()["audibleIds"], json!([10]));
}

#[test]
fn active_snapshot_replaces_older_pending_notifications() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    s.update(&group(5, &[10], &[]));
    s.update(&json!({"@type":"updateActiveNotifications","groups":[]}));
    verify(&mut s, 12345);
    assert!(s.events.iter().all(|e| e["event"] != "secondaryAlert"));
}

#[test]
fn initialization_error_drops_key_and_closes_once() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateWaitTdlibParameters");
    let extra = s.requests.last().unwrap()["@extra"].clone();
    assert!(s.params.is_none());
    s.update(&json!({"@type":"error","@extra":extra,"message":"secret"}));
    assert_eq!(
        s.events,
        vec![json!({"event":"secondaryState","slot":2,"token":123,"stage":"error"})]
    );
    s.close();
    assert_eq!(s.requests.len(), 1);
    assert_eq!(s.requests[0]["@type"], "close");
    assert!(!s.closed);
}

#[test]
fn loss_of_authorization_stops_alerts_even_if_state_is_unexpected() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    verify(&mut s, 12345);
    s.events.clear();
    auth(&mut s, "authorizationStateWaitTdlibParameters");
    s.update(&group(5, &[10], &[]));
    assert_eq!(
        s.events,
        vec![json!({"event":"secondaryState","slot":2,"token":123,"stage":"invalid"})]
    );
    assert_eq!(s.requests.last().unwrap()["@type"], "close");
}

#[test]
fn active_snapshot_after_identity_is_generic_and_silent() {
    let mut s = Secondary::new(&start());
    auth(&mut s, "authorizationStateReady");
    verify(&mut s, 12345);
    s.events.clear();
    s.update(&json!({"@type":"updateActiveNotifications","groups":[{
        "id":5,"type":{"@type":"notificationGroupTypeMessages"},"chat_id":777,"total_count":1,
        "notifications":[{"id":10,"is_silent":false,"type":{"@type":"notificationTypeNewMessage","message":{"text":"private"}}}]
    }]}));
    assert_eq!(
        s.events,
        vec![json!({"event":"secondaryAlert","slot":2,"token":123,
        "group":5,"count":1,"added":true,"ids":[10],"silent":true,"audibleIds":[]})]
    );
}
