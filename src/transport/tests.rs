use super::*;

fn start(slot: i64, token: i64) -> V {
    json!({"cmd":"secondaryStart","slot":slot,"owner":2200+slot,"token":token,
        "dir":format!("/app/no_backup/account-{slot}"),"key":"fixture","alerts":true})
}

fn auth(client: i32, stage: &str) -> V {
    json!({"@client_id":client,"@type":"updateAuthorizationState","authorization_state":{
        "@type":format!("authorizationState{stage}")}})
}

fn ready() -> Transport {
    let mut t = Transport::new(10, &start(1, 1));
    t.update(&auth(10, "Ready"), || panic!("no secondary requested"));
    t.flush();
    t.send(|_, _| {});
    t
}

fn commands(t: &mut Transport) -> Vec<(i32, V)> {
    let mut out = Vec::new();
    t.send(|id, request| out.push((id, request)));
    out
}

fn closed(events: &[V]) -> bool {
    events
        .iter()
        .any(|e| e["event"] == "auth" && e["stage"] == "Closed")
}

#[test]
fn pending_events_return_without_waiting_and_drain_still_checks_the_primary() {
    let mut t = ready();
    assert!(!t.has_events());
    t.command(start(1, 2), || panic!());
    t.drained();
    assert!(t.has_events());
    let errors = t.flush();
    assert!(errors
        .iter()
        .any(|e| e["event"] == "secondaryState" && e["stage"] == "error"));
    assert!(!t.has_events());
    t.command(start(2, 3), || 20);
    t.update(&auth(10, "Closed"), || 0);
    t.drained();
    assert!(!t.has_events());
    t.update(&auth(20, "Closed"), || 0);
    assert!(t.done());
    assert_eq!(t.wake_id(), 0);
    assert!(closed(&t.flush()));
}

#[test]
fn rejects_aliases_malformed_duplicate_and_unready_clients() {
    let never = || panic!("unexpected allocation");
    let mut t = Transport::new(10, &start(1, 1));
    t.command(start(2, 2), never);
    assert!(t.secondary.is_none());
    let mut t = ready();
    let mut alias = start(2, 4);
    alias["dir"] = json!("/app/no_backup/account-1");
    let mut path = start(2, 5);
    path["dir"] = json!("/tmp/account-2");
    let mut owner = start(2, 6);
    owner["owner"] = json!(0);
    for command in [start(1, 1), start(4, 4), start(2, 0), alias, path, owner] {
        t.command(command, never);
    }
    assert!(t.secondary.is_none());
    t.command(start(2, 12), || 20);
    assert_eq!(t.secondary.as_ref().unwrap().id, 20);
    t.command(start(2, 12), never);
    assert!(commands(&mut t)
        .iter()
        .all(|(client, request)| *client == 20 && request["@type"] != "close"));
}

#[test]
fn responses_and_plaintext_from_other_clients_cannot_enter_the_current_screen() {
    let mut t = ready();
    t.command(start(2, 12), || 20);
    let initial = commands(&mut t);
    assert!(initial
        .iter()
        .any(|(id, r)| *id == 20 && r["@type"] == "getOption"));
    for id in [20, 99] {
        t.update(
            &json!({"@client_id":id,"@type":"updateConnectionState","state":{"@type":"PRIVATE"}}),
            || 0,
        );
        t.update(
            &json!({"@client_id":id,"@type":"error","message":"OTHER_ACCOUNT","@extra":["me"]}),
            || 0,
        );
    }
    t.update(&json!({"@client_id":10,"@type":"updateConnectionState","state":{"@type":"connectionStateReady"}}),||0);
    let events = t.flush();
    assert!(events
        .iter()
        .any(|e| e["event"] == "connection" && e["state"] == "connectionStateReady"));
    assert!(!format!("{events:?}").contains("PRIVATE"));
    assert!(!format!("{events:?}").contains("OTHER_ACCOUNT"));
    assert_eq!(t.wake_id(), 10);
}

#[test]
fn wait_for_both_closed_before_switching_profiles_in_either_order() {
    for first in [10, 20] {
        let mut t = ready();
        t.command(start(2, 18), || 20);
        commands(&mut t);
        t.command(json!({"cmd":"close"}), || 0);
        let requests = commands(&mut t);
        for id in [10, 20] {
            assert!(requests
                .iter()
                .any(|(i, r)| *i == id && r["@type"] == "close"));
        }
        t.update(&auth(first, "Closed"), || panic!());
        assert!(!t.done());
        assert_eq!(t.wake_id(), 30 - first);
        assert!(!closed(&t.flush()));
        t.command(start(2, 19), || panic!("profile closing"));
        t.update(&auth(55, "Closed"), || 0);
        assert!(!t.done());
        t.update(&auth(30 - first, "Closed"), || panic!());
        assert!(t.done());
        assert!(closed(&t.flush()));
    }
}

#[test]
fn replacement_is_serialized_and_stale_stop_or_closed_cannot_kill_the_next_client() {
    let mut t = ready();
    t.command(start(2, 13), || 20);
    commands(&mut t);
    t.command(start(3, 14), || panic!("overlap"));
    t.command(start(2, 15), || panic!("overlap"));
    t.command(json!({"cmd":"secondaryStop","slot":2,"token":13}), || 0);
    let close = commands(&mut t);
    assert_eq!(
        close
            .iter()
            .filter(|(id, r)| *id == 20 && r["@type"] == "close")
            .count(),
        1
    );
    t.update(&auth(20, "Closed"), || 30);
    assert_eq!(t.secondary.as_ref().unwrap().id, 30);
    commands(&mut t);
    t.command(json!({"cmd":"secondaryStop","slot":2,"token":13}), || 0);
    t.update(&auth(20, "Closed"), || 0);
    assert!(commands(&mut t).is_empty());
    assert_eq!(t.secondary.as_ref().unwrap().id, 30);
    t.command(json!({"cmd":"secondaryStop","slot":2,"token":15}), || 0);
    assert_eq!(commands(&mut t)[0].1["@type"], "close");
    t.update(&auth(30, "Closed"), || 0);
    assert!(t.secondary.is_none());
    assert!(!t.done());
}

#[test]
fn fresh_background_policy_precedes_reopening_the_secondary_account() {
    let mut t = ready();
    t.command(json!({"cmd":"resourcePolicy","lightweight":true}), || 0);
    t.command(json!({"cmd":"foreground","active":false}), || 0);
    t.command(start(2, 15), || panic!("stale policy must reject"));
    assert!(t.flush().iter().any(|e| e["stage"] == "error"));
    t.command(json!({"cmd":"resourcePolicy","lightweight":false}), || 0);
    t.command(start(2, 16), || 20);
    t.update(&auth(20, "Ready"), || 0);
    assert!(commands(&mut t)
        .iter()
        .any(|(id, r)| *id == 20 && r["@type"] == "getMe"));
}

#[test]
fn resource_policy_alert_disable_and_logout_cancel_the_pending_replacement() {
    for command in [
        json!({"cmd":"resourcePolicy","lightweight":true}),
        json!({"cmd":"alerts","enabled":false}),
        json!({"cmd":"logout"}),
    ] {
        let mut t = ready();
        t.command(start(2, 15), || 20);
        t.command(start(3, 16), || panic!());
        t.command(command, || 0);
        t.update(&auth(20, "Closed"), || panic!("reopened a disabled client"));
        t.command(start(2, 17), || panic!("ignored restriction"));
        assert!(t.secondary.is_none());
    }
}

#[test]
fn an_unexpected_primary_close_also_releases_the_companion_directory() {
    let mut t = ready();
    t.command(start(2, 5), || 20);
    t.update(&auth(10, "Closed"), || 0);
    assert!(commands(&mut t)
        .iter()
        .any(|(id, r)| *id == 20 && r["@type"] == "close"));
    assert!(!closed(&t.flush()));
    t.update(&auth(20, "Closed"), || 0);
    assert!(closed(&t.flush()));
    assert!(t.done());
}
