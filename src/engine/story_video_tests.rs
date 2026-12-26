use super::*;

fn signed_in() -> Engine {
    Engine {
        auth: "Ready".into(),
        foreground: true,
        me: 9,
        generation: 4,
        ..Engine::default()
    }
}

#[test]
fn story_video_posts_the_exact_duration_and_audio_flag() {
    let mut engine = signed_in();
    engine.command(&json!({"cmd":"postStory","owner":9,"file":"story.mp4",
        "storyKind":"video","duration":12.375,"animation":true,"caption":"Кадр"}));
    let request = engine.requests.last().unwrap();
    assert_eq!(ty(request), "postStory");
    assert_eq!(
        request["content"],
        json!({"@type":"inputStoryContentVideo",
        "video":{"@type":"inputFileLocal","path":"story.mp4"},
        "added_sticker_file_ids":[],"duration":12.375,"cover_frame_timestamp":0.0,"is_animation":true})
    );
    assert_eq!(request["caption"]["text"], "Кадр");
    assert_eq!(
        request["privacy_settings"]["@type"],
        "storyPrivacySettingsContacts"
    );
}

#[test]
fn story_video_rejects_invalid_metadata_and_releases_the_draft() {
    for (duration, animation) in [
        (json!(0), json!(false)),
        (json!(-1), json!(true)),
        (json!(60.001), json!(false)),
        (json!("12"), json!(true)),
        (json!(12), json!(null)),
    ] {
        let mut engine = signed_in();
        engine.command(&json!({"cmd":"postStory","owner":9,"file":"story.mp4",
            "storyKind":"video","duration":duration,"animation":animation}));
        assert!(engine.requests.iter().all(|r| ty(r) != "postStory"));
        assert!(engine
            .flush()
            .iter()
            .any(|e| e["event"] == "cleanup" && e["path"] == "story.mp4"));
    }
    let mut engine = signed_in();
    engine.command(&json!({"cmd":"postStory","owner":8,"file":"story.mp4",
        "storyKind":"video","duration":1,"animation":false}));
    assert!(engine.requests.iter().all(|r| ty(r) != "postStory"));
    assert!(engine.flush().iter().any(|e| e["event"] == "cleanup"));
}

#[test]
fn story_video_rejects_unknown_kinds_and_empty_paths_without_falling_back_to_photo() {
    for (kind, path) in [
        (json!(null), "story.mp4"),
        (json!(false), "story.mp4"),
        (json!("audio"), "story.mp4"),
        (json!("video"), ""),
    ] {
        let mut engine = signed_in();
        engine.command(&json!({"cmd":"postStory","owner":9,"file":path,
            "storyKind":kind,"duration":1,"animation":false}));
        assert!(engine.requests.iter().all(|r| ty(r) != "postStory"));
    }
}

#[test]
fn story_video_resumes_owned_upload_after_restart_and_cleans_up_on_failure() {
    let mut engine = signed_in();
    engine.recovering.insert("owned.mp4".into(), false);
    engine.update(
        &json!({"@type":"updateStory","story":{"id":42,"poster_chat_id":9,
        "is_being_posted":true,"content":{"@type":"storyContentVideo",
        "video":{"video":{"local":{"path":"owned.mp4"}}}}}}),
    );
    assert!(engine.recovering.is_empty());
    assert_eq!(
        engine.story_uploads.get(&(9, 42)).map(String::as_str),
        Some("owned.mp4")
    );
    engine.update(&json!({"@type":"updateStoryPostFailed","story":{"id":42,"poster_chat_id":9}}));
    let events = engine.flush();
    assert!(events
        .iter()
        .any(|e| e["event"] == "cleanup" && e["path"] == "owned.mp4"));
    assert!(events.iter().all(|e| e["event"] != "storyPosted"));
}

#[test]
fn story_video_responses_from_a_previous_account_do_not_update_the_current_account() {
    let mut engine = signed_in();
    engine.command(&json!({"cmd":"postStory","owner":9,"file":"owned.mp4",
        "storyKind":"video","duration":1.0,"animation":false}));
    let extra = engine.requests.last().unwrap()["@extra"].clone();
    engine.me = 11;
    engine.generation += 1;
    engine.update(&json!({"@type":"story","id":42,"poster_chat_id":9,
        "is_being_posted":true,"@extra":extra}));
    assert_eq!(
        engine.story_uploads.get(&(9, 42)).map(String::as_str),
        Some("owned.mp4")
    );
    engine.update(
        &json!({"@type":"updateStoryPostSucceeded","old_story_id":42,
        "story":{"id":43,"poster_chat_id":9}}),
    );
    let events = engine.flush();
    assert!(events
        .iter()
        .any(|e| e["event"] == "cleanup" && e["path"] == "owned.mp4"));
    assert!(events
        .iter()
        .all(|e| e["event"] != "storyPosted" && e["event"] != "error"));
}

#[test]
fn story_video_eligibility_reply_after_background_cannot_open_a_picker() {
    let mut engine = signed_in();
    engine.command(&json!({"cmd":"checkStory","token":33}));
    let create = engine.requests.last().unwrap()["@extra"].clone();
    engine.update(&json!({"@type":"chat","id":9,"@extra":create}));
    let check = engine.requests.last().unwrap()["@extra"].clone();
    engine.foreground = false;
    engine.update(&json!({"@type":"canPostStoryResultOk","@extra":check}));
    assert!(engine.flush().iter().all(|e| e["event"] != "pickStory"));
}

#[test]
fn story_video_completion_before_post_response_releases_the_draft() {
    let mut engine = signed_in();
    engine.command(&json!({"cmd":"postStory","owner":9,"file":"owned.mp4",
        "storyKind":"video","duration":1.0,"animation":false}));
    let extra = engine.requests.last().unwrap()["@extra"].clone();
    engine.update(
        &json!({"@type":"updateStoryPostSucceeded","old_story_id":42,
        "story":{"id":43,"poster_chat_id":9}}),
    );
    engine.update(&json!({"@type":"story","id":42,"poster_chat_id":9,
        "is_being_posted":true,"@extra":extra}));
    let events = engine.flush();
    assert!(events
        .iter()
        .any(|e| e["event"] == "cleanup" && e["path"] == "owned.mp4"));
    assert!(events.iter().any(|e| e["event"] == "storyPosted"));
    assert!(engine.story_uploads.is_empty());
}

#[test]
fn story_video_out_of_order_results_keep_concurrent_drafts_separate() {
    let mut engine = signed_in();
    for path in ["first.mp4", "second.mp4"] {
        engine.command(&json!({"cmd":"postStory","owner":9,"file":path,
            "storyKind":"video","duration":1.0,"animation":false}));
    }
    let first = engine.requests[0]["@extra"].clone();
    let second = engine.requests[1]["@extra"].clone();
    engine.update(&json!({"@type":"updateStoryPostFailed","story":{"id":42,"poster_chat_id":9}}));
    engine.update(&json!({"@type":"updateStoryPostSucceeded","old_story_id":43,"story":{"id":44,"poster_chat_id":9}}));
    engine.update(&json!({"@type":"story","id":43,"is_being_posted":true,"@extra":second}));
    engine.update(&json!({"@type":"story","id":42,"is_being_posted":true,"@extra":first}));
    let events = engine.flush();
    assert!(events
        .iter()
        .any(|e| e["event"] == "cleanup" && e["path"] == "first.mp4"));
    assert!(events
        .iter()
        .any(|e| e["event"] == "cleanup" && e["path"] == "second.mp4"));
    assert_eq!(
        events
            .iter()
            .filter(|e| e["event"] == "storyPosted")
            .count(),
        1
    );
    assert_eq!(events.iter().filter(|e| e["event"] == "error").count(), 1);
    assert!(
        engine.story_requests.is_empty()
            && engine.story_uploads.is_empty()
            && engine.early_story_results.is_empty()
    );
}

#[test]
fn story_video_cancel_before_or_after_the_pending_reply_cleans_up_only_once() {
    for early in [false, true] {
        let mut engine = signed_in();
        engine.command(&json!({"cmd":"postStory","owner":9,"file":"owned.mp4",
            "storyKind":"video","duration":1.0,"animation":false}));
        let extra = engine.requests.last().unwrap()["@extra"].clone();
        let reply = json!({"@type":"story","id":42,"poster_chat_id":9,
            "is_being_posted":true,"@extra":extra});
        let cancel = json!({"@type":"updateStoryDeleted","story_poster_chat_id":9,"story_id":42});
        engine
            .update(&json!({"@type":"updateStoryDeleted","story_poster_chat_id":11,"story_id":42}));
        if early {
            engine.update(&cancel);
        }
        engine.update(&reply);
        if !early {
            assert!(engine.flush().is_empty());
            engine.update(&cancel);
        }
        engine.update(&cancel);
        let events = engine.flush();
        assert_eq!(
            events
                .iter()
                .filter(|e| e["event"] == "cleanup" && e["path"] == "owned.mp4")
                .count(),
            1
        );
        assert!(events.iter().all(|e| e["event"] != "storyPosted"));
        assert!(
            engine.story_requests.is_empty()
                && engine.story_uploads.is_empty()
                && engine.early_story_results.is_empty()
        );
    }
}

#[test]
fn story_video_wrong_or_duplicate_reply_cannot_release_an_active_upload() {
    let mut engine = signed_in();
    engine.command(&json!({"cmd":"postStory","owner":9,"file":"owned.mp4",
        "storyKind":"video","duration":1.0,"animation":false}));
    let extra = engine.requests.last().unwrap()["@extra"].clone();
    engine.update(&json!({"@type":"error","code":400,"@extra":["posted",11,"owned.mp4"]}));
    engine.update(&json!({"@type":"error","code":400,"@extra":["posted",9,"foreign.mp4"]}));
    assert!(engine.flush().is_empty());
    assert_eq!(engine.story_requests.get("owned.mp4"), Some(&9));
    engine.update(&json!({"@type":"story","id":42,"poster_chat_id":9,
        "is_being_posted":true,"@extra":extra}));
    engine.update(&json!({"@type":"error","code":400,"@extra":extra}));
    assert!(engine.flush().is_empty());
    assert_eq!(
        engine.story_uploads.get(&(9, 42)).map(String::as_str),
        Some("owned.mp4")
    );
}

#[test]
fn story_video_cannot_start_after_backgrounding() {
    let mut engine = signed_in();
    engine.foreground = false;
    engine.command(&json!({"cmd":"postStory","owner":9,"file":"owned.mp4",
        "storyKind":"video","duration":1.0,"animation":false}));
    assert!(engine.requests.iter().all(|r| ty(r) != "postStory"));
    assert!(engine
        .flush()
        .iter()
        .any(|e| e["event"] == "cleanup" && e["path"] == "owned.mp4"));
}
