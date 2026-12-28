use super::*;

const OWNER: i64 = 44;
const ROOM: i64 = -1000000042;
const CALL: i32 = 177;
const GENERATION: u64 = 3;
const PRIVATE: &str = "discarded-secret";
const JOIN: &str = r#"{"ssrc":4294967294,"ufrag":"from-media","pwd":"private"}"#;

fn room() -> Engine {
    let mut e = Engine {
        me: OWNER,
        auth: "Ready".into(),
        foreground: true,
        chat: ROOM,
        generation: GENERATION,
        ..Engine::default()
    };
    e.users.insert(OWNER, "Demo".into());
    e.chats.insert(
        ROOM,
        json!({"id":ROOM,"title":"Music","channel":false,"supergroup":42}),
    );
    e
}
fn action(op: &str) -> V {
    json!({"cmd":"groupCall","op":op,"session":1,"chat":ROOM,"generation":GENERATION,"owner":OWNER})
}
fn take(e: &mut Engine, method: &str) -> V {
    let i = e
        .requests
        .iter()
        .position(|v| ty(v) == method)
        .unwrap_or_else(|| panic!("missing {method} in {:?}", e.requests));
    let req = e.requests.remove(i);
    assert_eq!(req["@extra"][0], "groupCall");
    assert_eq!(array(&req["@extra"]).len(), 2);
    req
}
fn reply(e: &mut Engine, req: &V, mut answer: V) {
    answer["@extra"] = req["@extra"].clone();
    e.update(&answer);
}
fn answer(e: &mut Engine, method: &str, u: V) -> V {
    let req = take(e, method);
    reply(e, &req, u);
    req
}
fn event(e: &mut Engine, stage: &str) -> V {
    assert!(!format!("{:?}", e.events).contains(PRIVATE));
    let i = e
        .events
        .iter()
        .position(|v| v["event"] == "groupCall" && v["stage"] == stage)
        .unwrap_or_else(|| panic!("expected {stage} in {:?}", e.events));
    let v = e.events.remove(i);
    assert_eq!(v["owner"], OWNER);
    assert_eq!(v["chat"], ROOM);
    assert_eq!(v["generation"], GENERATION);
    assert_eq!(v["session"], 1);
    v
}
fn chat(id: i32) -> V {
    json!({"@type":"chat","id":ROOM,"type":{"@type":"chatTypeSupergroup","supergroup_id":42,
        "is_channel":false},"title":"Music","video_chat":{"@type":"videoChat","group_call_id":id}})
}
fn member(admin: bool) -> V {
    let status = if admin {
        json!({"@type":"chatMemberStatusAdministrator",
        "rights":{"@type":"chatAdministratorRights","can_manage_video_chats":true}})
    } else {
        json!({"@type":"chatMemberStatusMember"})
    };
    json!({"@type":"supergroup","id":42,"is_channel":false,"is_direct_messages_group":false,"status":status})
}
fn info(stream: bool) -> V {
    json!({"@type":"groupCall","id":CALL,"title":"Rehearsal","is_video_chat":true,
        "unique_id":"9999123499991234","is_joined":false,"is_live_story":false,
        "is_active":true,"is_rtmp_stream":stream,"scheduled_start_date":0,"participant_count":12,
        "loaded_all_participants":false,"can_enable_video":!stream,"invite_link":PRIVATE})
}
fn identities() -> V {
    json!({"@type":"messageSenders","senders":[{"@type":"messageSenderUser","user_id":OWNER}]})
}
fn counted(e: &mut Engine, stream: bool) {
    assert_eq!(
        answer(e, "getGroupCall", info(stream))["group_call_id"],
        CALL
    );
    assert_eq!(
        answer(e, "getVideoChatAvailableParticipants", identities())["chat_id"],
        ROOM
    );
}
fn rights(e: &mut Engine, id: i32, admin: bool) {
    assert_eq!(answer(e, "getChat", chat(id))["chat_id"], ROOM);
    assert_eq!(
        answer(e, "getSupergroup", member(admin))["supergroup_id"],
        42
    );
}
fn offer(e: &mut Engine, stream: bool, create: bool) -> V {
    e.command(&action("prepare"));
    rights(e, if create { 0 } else { CALL }, create);
    if !create {
        counted(e, stream);
    }
    let offer = event(e, "offer");
    assert_eq!(offer["title"], "Music");
    assert_eq!(offer["stream"], stream);
    assert_eq!(offer["create"], create);
    assert_eq!(offer["name"], "Demo");
    assert!(!offer.to_string().contains("pwd"));
    assert!(e.requests.is_empty());
    let mut join = action("join");
    join["token"] = offer["token"].clone();
    join["payload"] = json!(JOIN);
    join
}

fn joining(e: &mut Engine, stream: bool, create: bool) -> V {
    let join = offer(e, stream, create);
    e.command(&join);
    e.command(&join);
    rights(e, if create { 0 } else { CALL }, create);
    if create {
        let start = answer(
            e,
            "createVideoChat",
            json!({"@type":"groupCallId","id":CALL}),
        );
        assert_eq!(start["chat_id"], ROOM);
        assert_eq!(start["is_rtmp_stream"], false);
        assert_eq!(start["start_date"], 0);
        assert_eq!(start["title"], "");
    }
    counted(e, stream);
    let req = take(e, "joinVideoChat");
    assert_eq!(req["group_call_id"], CALL);
    assert_eq!(req["invite_hash"], "");
    assert_eq!(
        req["participant_id"],
        json!({"@type":"messageSenderUser","user_id":OWNER})
    );
    assert_eq!(
        req["join_parameters"],
        json!({"@type":"groupCallJoinParameters",
        "audio_source_id":-2,"payload":JOIN,"is_muted":true,"is_my_video_enabled":false})
    );
    assert!(e.requests.is_empty());
    req
}
fn response() -> V {
    json!({"@type":"text","text":"{\"transport\":{}}"})
}
fn ok() -> V {
    json!({"@type":"ok"})
}
fn joined(e: &mut Engine, stream: bool) {
    let req = joining(e, stream, false);
    reply(e, &req, response());
    let data = event(e, "joined");
    assert_eq!(data["payload"], response()["text"]);
    assert_eq!(data["stream"], stream);
    assert_eq!(data["canVideo"], !stream);
    let page = answer(e, "loadGroupCallParticipants", ok());
    assert_eq!(page["group_call_id"], CALL);
    assert!((1..=100).contains(&n(&page["limit"])));
    event(e, "page");
}
#[test]
fn existing_group_chat_and_channel_stream_start_muted_after_explicit_consent_only() {
    for stream in [false, true] {
        let mut e = room();
        joined(&mut e, stream);
        e.command(&action("leave"));
        e.command(&action("leave"));
        let leave = answer(&mut e, "leaveGroupCall", ok());
        assert_eq!(leave["group_call_id"], CALL);
        assert!(e.requests.is_empty());
    }
}

#[test]
fn only_an_authorized_administrator_can_create_a_chat_bound_call() {
    for admin in [false, true] {
        let mut e = room();
        if admin {
            joining(&mut e, false, true);
        } else {
            e.command(&action("prepare"));
            rights(&mut e, 0, false);
            event(&mut e, "error");
        }
        assert!(e.requests.is_empty());
    }
}

#[test]
fn self_identity_call_and_membership_are_rechecked_before_exposing_a_join_payload() {
    for change in [
        "group",
        "call",
        "membership",
        "title",
        "gone",
        "stream",
        "scheduled",
        "elsewhere",
        "self",
        "forged",
    ] {
        let mut e = room();
        let join = offer(&mut e, false, false);
        e.command(&join);
        let mut chat = chat(CALL);
        let mut status = member(false);
        let mut video = info(false);
        let mut ids = identities();
        match change {
            "group" => chat["type"]["supergroup_id"] = json!(48),
            "call" => chat["video_chat"]["group_call_id"] = json!(CALL + 1),
            "membership" => status["status"] = json!({"@type":"chatMemberStatusBanned"}),
            "title" => chat["title"] = json!("Substituted"),
            "gone" => video["is_active"] = json!(false),
            "stream" => video["is_rtmp_stream"] = json!(true),
            "scheduled" => video["scheduled_start_date"] = json!(2000000000),
            "elsewhere" => video["is_joined"] = json!(true),
            "self" => ids["senders"] = json!([{"@type":"messageSenderChat","chat_id":ROOM}]),
            _ => video["unique_id"] = json!("1234"),
        }
        for (method, u) in [
            ("getChat", chat),
            ("getSupergroup", status),
            ("getGroupCall", video),
            ("getVideoChatAvailableParticipants", ids),
        ] {
            if e.requests.iter().any(|v| ty(v) == method) {
                answer(&mut e, method, u);
            }
        }
        event(&mut e, "error");
        assert!(e.requests.is_empty(), "{change}");
    }
}

#[test]
fn stale_invalid_and_non_media_requests_cannot_start_or_end_a_group_call() {
    for case in [
        "me",
        "owner",
        "chat",
        "generation",
        "token",
        "payload",
        "ssrc",
        "overflow",
        "paused",
        "closed",
        "timeout",
    ] {
        let mut e = room();
        let mut join = offer(&mut e, false, false);
        match case {
            "me" => e.me += 1,
            "owner" => join["owner"] = json!(OWNER + 1),
            "chat" => e.chat -= 1,
            "generation" => e.generation += 1,
            "token" => join["token"] = json!(0),
            "payload" => join["payload"] = json!("malformed"),
            "ssrc" => join["payload"] = json!("{\"ssrc\":0}"),
            "overflow" => join["payload"] = json!("{\"ssrc\":4294967296}"),
            "paused" => e.foreground = false,
            "closed" => e.command(&action("leave")),
            _ => e.group_calls.elapse(91),
        }
        e.command(&join);
        e.command(&json!({"cmd":"call","request":{"@type":"endGroupCall","group_call_id":CALL}}));
        assert!(e.requests.is_empty(), "{case} {:?}", e.requests);
    }
}

#[test]
fn an_abandoned_join_is_left_only_if_telegram_later_accepts_it() {
    for case in ["closed", "timeout", "wrong_owner", "error", "pause"] {
        let mut e = room();
        let req = joining(&mut e, false, false);
        match case {
            "timeout" => {
                e.group_calls.elapse(31);
                e.flush();
            }
            "wrong_owner" => {
                e.me += 1;
                e.flush();
            }
            "pause" => {
                e.foreground = false;
                e.flush();
            }
            _ => e.command(&action("leave")),
        }
        assert!(e.requests.is_empty());
        let res = if case == "error" {
            json!({"@type":"error","message":PRIVATE})
        } else {
            response()
        };
        reply(&mut e, &req, res.clone());
        reply(&mut e, &req, res);
        if !matches!(case, "wrong_owner" | "error") {
            assert_eq!(
                answer(&mut e, "leaveGroupCall", ok())["group_call_id"],
                CALL
            );
        }
        assert!(e.requests.is_empty());
        assert!(!e.events.iter().any(|v| v["stage"] == "joined"));
    }
}

fn person(id: i64) -> V {
    json!({"@type":"updateGroupCallParticipant","group_call_id":CALL,
        "participant":{"@type":"groupCallParticipant","participant_id":{"@type":"messageSenderUser","user_id":id},
        "audio_source_id":-2,"is_current_user":id==OWNER,"order":"10","is_muted_for_all_users":true,
        "can_unmute_self":true,"is_hand_raised":false,"bio":PRIVATE}})
}
fn toggle(op: &str, seq: i64, enable: bool) -> V {
    let mut c = action(op);
    c["seq"] = json!(seq);
    c["enable"] = json!(enable);
    c
}
fn presentation(seq: i64) -> V {
    let mut c = toggle("share", seq, true);
    c["payload"] = json!("{\"ssrc\":129}");
    c
}
#[test]
fn muted_participants_and_camera_rights_gate_server_actions_and_updates_are_minimal() {
    let mut e = room();
    joined(&mut e, false);
    let mut mine = person(OWNER);
    mine["participant"]["can_unmute_self"] = json!(false);
    e.update(&mine);
    assert_eq!(event(&mut e, "participant")["canSpeak"], false);
    e.command(&toggle("mic", 1, true));
    assert!(e.requests.is_empty());
    assert_eq!(event(&mut e, "action")["ok"], false);
    e.update(&person(OWNER));
    let p = event(&mut e, "participant");
    assert_eq!(p["self"], true);
    assert_eq!(p["source"], -2);
    assert_eq!(p["id"], OWNER);
    assert_eq!(p["canSpeak"], true);
    for (i, (op, method, key, value)) in [
        (
            "mic",
            "toggleGroupCallParticipantIsMuted",
            "is_muted",
            false,
        ),
        (
            "hand",
            "toggleGroupCallParticipantIsHandRaised",
            "is_hand_raised",
            true,
        ),
        (
            "camera",
            "toggleGroupCallIsMyVideoEnabled",
            "is_my_video_enabled",
            true,
        ),
    ]
    .iter()
    .enumerate()
    {
        let c = toggle(op, i as i64 + 2, true);
        e.command(&c);
        e.command(&c);
        let req = answer(&mut e, method, ok());
        assert_eq!(req["group_call_id"], CALL);
        assert_eq!(req[*key], *value);
        if *op != "camera" {
            assert_eq!(req["participant_id"]["user_id"], OWNER);
        }
        let result = event(&mut e, "action");
        assert_eq!(result["seq"], c["seq"]);
        assert_eq!(result["op"], *op);
        assert_eq!(result["ok"], true);
        assert!(e.requests.is_empty());
    }
    let mut group = info(false);
    group["is_joined"] = json!(true);
    group["can_enable_video"] = json!(false);
    e.update(&json!({"@type":"updateGroupCall","group_call":group}));
    assert_eq!(event(&mut e, "info")["canVideo"], false);
    e.command(&presentation(5));
    assert_eq!(event(&mut e, "action")["ok"], false);
    assert!(e.requests.is_empty());
}

#[test]
fn participant_updates_are_bound_to_the_room_and_redact_extraneous_fields() {
    let mut e = room();
    joined(&mut e, false);
    let mut remote = person(219);
    e.users.insert(219, "Ana".into());
    remote["participant"]["screen_sharing_video_info"] = json!({"@type":"groupCallParticipantVideoInfo",
        "source_groups":[{"@type":"groupCallVideoSourceGroup","semantics":"SIM","source_ids":[-43,21]}],
        "endpoint_id":"screen42","is_paused":false,"secret":PRIVATE});
    remote["group_call_id"] = json!(CALL + 1);
    e.update(&remote);
    assert!(e.events.is_empty());
    remote["group_call_id"] = json!(CALL);
    e.update(&remote);
    let p = event(&mut e, "participant");
    assert_eq!(p["name"], "Ana");
    assert_eq!(p["screen"]["endpoint_id"], "screen42");
    assert_eq!(p["screen"]["source_groups"][0]["source_ids"][0], -43);
    assert_eq!(p["self"], false);
    remote["participant"]["order"] = json!("");
    e.update(&remote);
    assert_eq!(event(&mut e, "participant")["removed"], true);
}

#[test]
fn screen_sharing_uses_a_separate_payload_and_ending_does_not_end_the_call() {
    for late in [true, false] {
        let mut e = room();
        joined(&mut e, false);
        e.update(&person(OWNER));
        event(&mut e, "participant");
        e.command(&presentation(1));
        let req = take(&mut e, "startGroupCallScreenSharing");
        assert_eq!(req["audio_source_id"], 129);
        assert_eq!(req["group_call_id"], CALL);
        assert_eq!(req["payload"], presentation(1)["payload"]);
        if late {
            e.command(&toggle("endShare", 2, false));
        }
        reply(&mut e, &req, response());
        if !late {
            let result = event(&mut e, "action");
            assert_eq!(result["op"], "share");
            assert_eq!(result["payload"], response()["text"]);
            e.command(&toggle("endShare", 2, false));
        }
        let end = answer(&mut e, "endGroupCallScreenSharing", ok());
        assert_eq!(end["group_call_id"], CALL);
        assert!(!e
            .events
            .iter()
            .any(|v| v["op"] == "share" && v["ok"] == true));
        assert!(e.requests.is_empty());
        e.command(&action("leave"));
        take(&mut e, "leaveGroupCall");
        assert!(e.requests.is_empty());
    }
}

fn segment(i: i64) -> V {
    let mut c = action("segment");
    c["request"] = json!(i);
    c["time"] = json!(1700000000000_i64);
    c["scale"] = json!(0);
    c["channel"] = json!(2);
    c["quality"] = json!("medium");
    c
}
#[test]
fn rtmp_stream_requests_bind_times_quality_and_unsolicited_replies_to_the_active_call() {
    let mut e = room();
    joined(&mut e, true);
    for cmd in [
        toggle("mic", 1, true),
        toggle("camera", 2, true),
        presentation(3),
    ] {
        e.command(&cmd);
        assert!(e.requests.is_empty());
        assert_eq!(event(&mut e, "action")["ok"], false);
    }
    let mut clock = action("clock");
    clock["request"] = json!(1);
    e.command(&clock);
    let req = answer(
        &mut e,
        "getGroupCallStreams",
        json!({"@type":"groupCallStreams","streams":[
        {"@type":"groupCallStream","channel_id":1,"scale":0,"time_offset":1700000000000_i64},
        {"@type":"groupCallStream","channel_id":2,"scale":0,"time_offset":1700000001000_i64}]}),
    );
    assert_eq!(req["group_call_id"], CALL);
    let result = event(&mut e, "clock");
    assert_eq!(result["time"], 1700000001000_i64);
    assert_eq!(result["request"], 1);
    e.command(&segment(2));
    e.command(&segment(2));
    let r = take(&mut e, "getGroupCallStreamSegment");
    assert_eq!(r["time_offset"], 1700000000000_i64);
    assert_eq!(r["group_call_id"], CALL);
    assert_eq!(r["scale"], 0);
    assert_eq!(r["channel_id"], 2);
    assert_eq!(ty(&r["video_quality"]), "groupCallVideoQualityMedium");
    e.command(&segment(3));
    answer(
        &mut e,
        "getGroupCallStreamSegment",
        json!({"@type":"error","code":400,"message":"TIME_TOO_BIG"}),
    );
    let result = event(&mut e, "segment");
    assert_eq!(result["request"], 3);
    assert_eq!(result["status"], "notReady");
    reply(&mut e, &r, json!({"@type":"data","data":"YWJjZA=="}));
    let result = event(&mut e, "segment");
    assert_eq!(result["status"], "success");
    assert_eq!(result["request"], 2);
    assert_eq!(result["data"], "YWJjZA==");
    e.command(&segment(4));
    let late = take(&mut e, "getGroupCallStreamSegment");
    e.command(&action("leave"));
    reply(&mut e, &late, json!({"@type":"data","data":PRIVATE}));
    assert!(!e.events.iter().any(|v| v["stage"] == "segment"));
}

#[test]
fn foreground_service_can_keep_receiving_but_background_cannot_enable_capture() {
    let mut e = room();
    joined(&mut e, false);
    e.update(&person(OWNER));
    event(&mut e, "participant");
    e.command(&json!({"cmd":"foreground","active":false}));
    for c in [
        toggle("mic", 1, true),
        toggle("camera", 2, true),
        presentation(3),
    ] {
        e.command(&c);
    }
    assert!(!e.requests.iter().any(|v| matches!(
        ty(v),
        "leaveGroupCall"
            | "toggleGroupCallParticipantIsMuted"
            | "toggleGroupCallIsMyVideoEnabled"
            | "startGroupCallScreenSharing"
    )));
    let mut gone = info(false);
    gone["is_active"] = json!(false);
    e.update(&json!({"@type":"updateGroupCall","group_call":gone}));
    event(&mut e, "closed");
    e.command(&action("leave"));
    assert!(!e.requests.iter().any(|r| ty(r) == "endGroupCall"));
}

#[test]
fn an_optimistic_camera_toggle_can_still_be_reverted_by_an_update() {
    let mut e = room();
    joined(&mut e, false);
    e.update(&person(OWNER));
    event(&mut e, "participant");
    e.command(&toggle("camera", 8, true));
    let mut state = info(false);
    state["is_joined"] = json!(true);
    for &(enabled, paused, expected) in &[
        (true, false, true),
        (false, false, false),
        (true, true, false),
    ] {
        state["is_my_video_enabled"] = json!(enabled);
        state["is_my_video_paused"] = json!(paused);
        e.update(&json!({"@type":"updateGroupCall","group_call":state}));
        let details = event(&mut e, "info");
        assert_eq!(details["canVideo"], true);
        assert_eq!(details["cameraActive"], expected);
        if expected {
            answer(&mut e, "toggleGroupCallIsMyVideoEnabled", ok());
            assert_eq!(event(&mut e, "action")["ok"], true);
        }
    }
}

#[test]
fn basic_groups_and_channels_recheck_their_own_type_and_permissions() {
    for basic in [true, false] {
        let mut e = room();
        let mut room = chat(0);
        let mut group = member(true);
        if basic {
            e.chats.get_mut(&ROOM).unwrap()["supergroup"] = json!(0);
            e.chats.get_mut(&ROOM).unwrap()["basicGroup"] = json!(42);
            room["type"] = json!({"@type":"chatTypeBasicGroup","basic_group_id":42});
            group = json!({"@type":"basicGroup","id":42,"status":{"@type":"chatMemberStatusCreator","is_member":true},
                "is_active":true,"upgraded_to_supergroup_id":0});
        } else {
            e.chats.get_mut(&ROOM).unwrap()["channel"] = json!(true);
            room["type"]["is_channel"] = json!(true);
            group["is_channel"] = json!(true);
        }
        let method = if basic {
            "getBasicGroup"
        } else {
            "getSupergroup"
        };
        e.command(&action("prepare"));
        answer(&mut e, "getChat", room.clone());
        answer(&mut e, method, group.clone());
        let details = event(&mut e, "offer");
        assert_eq!(details["channel"], !basic);
        assert_eq!(details["create"], true);
        let mut submit = action("join");
        submit["token"] = details["token"].clone();
        submit["payload"] = json!(JOIN);
        e.command(&submit);
        answer(&mut e, "getChat", room);
        if basic {
            group["upgraded_to_supergroup_id"] = json!(97);
        } else {
            group["status"]["rights"]["can_manage_video_chats"] = json!(false);
        }
        answer(&mut e, method, group);
        event(&mut e, "error");
        assert!(e.requests.is_empty());
    }
}

#[test]
fn early_participants_are_not_lost_before_join_and_membership_loss_leaves_only_once() {
    let mut e = room();
    let join = joining(&mut e, false, false);
    e.update(&person(OWNER));
    reply(&mut e, &join, response());
    assert_eq!(event(&mut e, "participant")["id"], OWNER);
    event(&mut e, "joined");
    answer(&mut e, "loadGroupCallParticipants", ok());
    event(&mut e, "page");
    e.command(&toggle("mic", 1, true));
    let enable = take(&mut e, "toggleGroupCallParticipantIsMuted");
    let mut g = member(false);
    g["status"] = json!({"@type":"chatMemberStatusLeft"});
    let removal = json!({"@type":"updateSupergroup","supergroup":g});
    e.update(&removal);
    event(&mut e, "closed");
    e.update(&removal);
    reply(&mut e, &enable, ok());
    answer(&mut e, "leaveGroupCall", ok());
    assert!(e.requests.is_empty());
    assert!(e.events.iter().all(|v| v["event"] != "groupCall"));
}

#[test]
fn presentation_response_is_valid_after_consuming_the_last_video_slot() {
    let mut e = room();
    joined(&mut e, false);
    e.update(&person(OWNER));
    event(&mut e, "participant");
    e.command(&presentation(1));
    let req = take(&mut e, "startGroupCallScreenSharing");
    let mut group = info(false);
    group["is_joined"] = json!(true);
    group["can_enable_video"] = json!(false);
    e.update(&json!({"@type":"updateGroupCall","group_call":group}));
    assert_eq!(event(&mut e, "info")["canVideo"], false);
    reply(&mut e, &req, response());
    assert_eq!(event(&mut e, "action")["ok"], true);
    e.command(&toggle("camera", 2, true));
    assert_eq!(event(&mut e, "action")["ok"], false);
    assert!(e.requests.is_empty());
    e.command(&toggle("endShare", 3, false));
    answer(&mut e, "endGroupCallScreenSharing", ok());
}

#[test]
fn self_presentation_status_tracks_our_source_without_exporting_its_payload() {
    let mut e = room();
    joined(&mut e, false);
    e.update(&person(OWNER));
    event(&mut e, "participant");
    e.command(&presentation(1));
    let req = take(&mut e, "startGroupCallScreenSharing");
    let mut mine = person(OWNER);
    for (audio, paused, active) in [(55, false, false), (129, false, true), (129, true, false)] {
        mine["participant"]["screen_sharing_audio_source_id"] = json!(audio);
        mine["participant"]["screen_sharing_video_info"] = json!({
            "@type":"groupCallParticipantVideoInfo","endpoint_id":PRIVATE,"is_paused":paused
        });
        e.update(&mine);
        let row = event(&mut e, "participant");
        assert_eq!(row["screenActive"], active);
        assert!(row.get("screen").is_none());
        assert!(!row.to_string().contains(PRIVATE));
    }
    reply(&mut e, &req, response());
    e.update(&person(OWNER));
    assert_eq!(event(&mut e, "participant")["screenActive"], false);
}

#[test]
fn pending_or_revoked_publishing_rights_cannot_send_camera_or_screen() {
    let mut e = room();
    joined(&mut e, false);
    for command in [toggle("camera", 1, true), presentation(2)] {
        e.command(&command);
        assert!(e.requests.is_empty());
        assert_eq!(event(&mut e, "action")["ok"], false);
    }
    e.update(&person(OWNER));
    event(&mut e, "participant");
    e.command(&presentation(3));
    let join = take(&mut e, "startGroupCallScreenSharing");
    let mut muted = person(OWNER);
    muted["participant"]["can_unmute_self"] = json!(false);
    e.update(&muted);
    event(&mut e, "participant");
    reply(&mut e, &join, response());
    assert_eq!(event(&mut e, "action")["ok"], false);
    answer(&mut e, "endGroupCallScreenSharing", ok());
    event(&mut e, "action");
    e.command(&toggle("camera", 4, true));
    assert!(e.requests.is_empty());
    assert_eq!(event(&mut e, "action")["ok"], false);
}
