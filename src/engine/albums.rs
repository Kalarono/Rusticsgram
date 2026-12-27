use super::*;
use std::collections::HashSet;

#[derive(Default)]
pub(super) struct Albums {
    last_token: i64,
    pending: HashMap<i64, Batch>,
}

struct Batch {
    chat: i64,
    generation: u64,
    paths: Vec<String>,
    finished: HashSet<i64>,
}

impl Albums {
    pub(super) fn waiting(&self) -> bool {
        !self.pending.is_empty()
    }

    pub(super) fn finished(&mut self, chat: i64, old: i64) {
        // A terminal update may precede the album's list of temporary message IDs.
        for batch in self.pending.values_mut().filter(|batch| batch.chat == chat) {
            if batch.finished.len() < WINDOW {
                batch.finished.insert(old);
            }
        }
    }
}

fn progress(file: &V) -> i64 {
    let remote = &file["remote"];
    if remote["is_uploading_completed"] == true {
        return 100;
    }
    let size = n(&file["size"]).max(n(&file["expected_size"]));
    if size <= 0 {
        return -1;
    }
    (n(&remote["uploaded_size"]).saturating_mul(100) / size).clamp(0, 100)
}

pub(crate) fn annotate(row: &mut V, message: &V) {
    if n(&message["media_album_id"]) == 0 || row["ephemeral"] == true {
        return;
    }
    row["album"] = json!(true);
    if matches!(s(&row["media"]["kind"]), "photo" | "video") {
        // TDLib serializes int64 as decimal strings. Don't round through a double on Android.
        row["albumId"] = json!(n(&message["media_album_id"]).to_string());
    }
    if ty(&message["sending_state"]) != "messageSendingStatePending" {
        return;
    }
    let content = &message["content"];
    let file = match ty(content) {
        "messageVideo" => &content["video"]["video"],
        "messagePhoto" => {
            let Some(largest) = array(&content["photo"]["sizes"])
                .iter()
                .max_by_key(|size| n(&size["width"]).saturating_mul(n(&size["height"])))
            else {
                return;
            };
            &largest["photo"]
        }
        _ => return,
    };
    if n(&file["id"]) > 0 {
        row["uploadFile"] = file["id"].clone();
        row["uploadProgress"] = json!(progress(file));
    }
}

pub(super) fn input(kind: &str, item: &V, chat: &V, markdown: bool) -> Option<V> {
    let permission = match kind {
        "photo" => "can_send_photos",
        "video" => "can_send_videos",
        _ => return None,
    };
    let w = n(&item["width"]);
    let h = n(&item["height"]);
    let text = s(&item["caption"]);
    if (chat["write"] != true && chat["mediaOnly"][kind] != true)
        || array(&chat["deniedMedia"])
            .iter()
            .any(|key| key == permission)
        || !(1..=10000).contains(&w)
        || !(1..=10000).contains(&h)
        || text.encode_utf16().count() > 1024
    {
        return None;
    }
    let file = json!({"@type":"inputFileLocal","path":item["file"]});
    let caption = markdown::formatted(text, markdown, n(&chat["secret"]) == 0);
    if kind == "video" {
        let duration = n(&item["duration"]);
        if !(1..=i64::from(i32::MAX)).contains(&duration) {
            return None;
        }
        Some(
            json!({"@type":"inputMessageVideo","video":{"@type":"inputVideo","video":file,
            "width":w,"height":h,"duration":duration,"added_sticker_file_ids":[]},
            "caption":caption}),
        )
    } else {
        if w + h > 10000 || w.max(h) > 20 * w.min(h) {
            return None;
        }
        Some(
            json!({"@type":"inputMessagePhoto","photo":{"@type":"inputPhoto","photo":file,
            "width":w,"height":h,"added_sticker_file_ids":[]},"caption":caption}),
        )
    }
}

impl Engine {
    pub(super) fn album_move_allowed(&self, source: &V, target: i64, file: &V) -> bool {
        let from = n(&source["fromAlbum"]);
        let album = s(&source["albumId"]);
        let member = |id| {
            self.history.rows.get(&id).is_some_and(|r| {
                r["albumId"] == album
                    && r["pending"] != true
                    && r["ephemeral"] != true
                    && r["timed"] != true
                    && r["spoiler"] != true
                    && matches!(s(&r["media"]["kind"]), "photo" | "video")
                    && n(&r["media"]["file"]) > 0
                    && (id != target || r["media"]["file"] == *file)
            })
        };
        from != target
            && from > 0
            && target > 0
            && !album.is_empty()
            && self.export_allowed()
            && member(from)
            && member(target)
    }

    pub(super) fn album_progress(&mut self, file: &V) {
        let id = n(&file["id"]);
        if id <= 0 || (self.uploads.is_empty() && !self.albums.waiting()) {
            return;
        }
        for row in self
            .history
            .rows
            .values_mut()
            .filter(|row| row["uploadFile"] == id)
        {
            let percent = progress(file);
            if percent > n(&row["uploadProgress"]) {
                row["uploadProgress"] = json!(percent);
                self.dirty_history = true;
            }
        }
    }

    fn album_contents(&self, c: &V) -> Option<Vec<V>> {
        let chat = self.composer_chat()?;
        let secret = n(&chat["secret"]);
        if !self.foreground
            || self.auth != "Ready"
            || self.chat == 0
            || n(&c["chat"]) != self.chat
            || c["generation"] != self.generation
            || self.checking_forum
            || n(&c["topic"]) != self.topic_id()
            || (self.forum.is_some() && self.topic_id() == 0)
            || self
                .topic_snapshot()
                .is_some_and(|t| self.topic_read_only(t))
            || (secret != 0
                && (c["silent"] == true
                    || !self
                        .secret
                        .get(&secret)
                        .is_some_and(|(state, _)| state == "secretChatStateReady")))
            || !(2..=10).contains(&array(&c["items"]).len())
        {
            return None;
        }
        array(&c["items"])
            .iter()
            .map(|item| input(s(&item["kind"]), item, &chat, c["markdown"] != false))
            .collect()
    }

    pub(super) fn send_album(&mut self, c: &V) {
        let token = n(&c["token"]);
        if token > 0 && token <= self.albums.last_token {
            return;
        }
        let mut paths = Vec::new();
        for item in array(&c["items"]) {
            let path = s(&item["file"]);
            if !path.is_empty() && !paths.iter().any(|p| p == path) {
                paths.push(path.to_owned());
            }
        }
        let Some(contents) = self
            .album_contents(c)
            .filter(|items| token > 0 && items.len() == paths.len())
        else {
            for path in paths {
                self.events.push(json!({"event":"cleanup","path":path}));
            }
            if self.foreground && self.chat == n(&c["chat"]) && c["generation"] == self.generation {
                self.error(tr!(
                    "Альбом не отправлен. Проверьте вложения и права в чате",
                    "Album wasn't sent. Check attachments and chat permissions"
                ));
            }
            return;
        };
        let mut req = json!({"@type":"sendMessageAlbum","chat_id":self.chat,
            "topic_id":self.topic_key(),"input_message_contents":contents,"@extra":["album",token]});
        if n(&c["reply"]) > 0 {
            req["reply_to"] = json!({"@type":"inputMessageReplyToMessage","message_id":c["reply"]});
        }
        if c["silent"] == true {
            req["options"] = json!({"@type":"messageSendOptions","disable_notification":true});
        }
        self.albums.last_token = token;
        self.albums.pending.insert(
            token,
            Batch {
                chat: self.chat,
                generation: self.generation,
                paths,
                finished: HashSet::new(),
            },
        );
        self.send(req);
    }

    pub(super) fn album_response(&mut self, u: &V) {
        let Some(batch) = self.albums.pending.remove(&n(&u["@extra"][1])) else {
            return;
        };
        let current = self.foreground
            && self.auth == "Ready"
            && batch.chat == self.chat
            && batch.generation == self.generation;
        let mut failed = false;
        // TDLib returns the local messages in the same order as the input contents.
        for (i, path) in batch.paths.into_iter().enumerate() {
            let message = &u["messages"][i];
            let id = n(&message["id"]);
            if ty(u) == "messages"
                && id != 0
                && n(&message["chat_id"]) == batch.chat
                && !self.uploads.contains_key(&(batch.chat, id))
            {
                if !batch.finished.contains(&id) {
                    if current && !self.history.rows.contains_key(&id) {
                        self.put_message(message, false);
                    }
                    let state = ty(&message["sending_state"]);
                    if state == "messageSendingStatePending" {
                        self.own_upload(batch.chat, message, path);
                        continue;
                    }
                    failed |= state == "messageSendingStateFailed";
                }
            } else {
                failed = true;
            }
            self.events.push(json!({"event":"cleanup","path":path}));
        }
        if current && failed {
            self.error(if ty(u) == "error" {
                tr!("Telegram отклонил альбом", "Telegram rejected the album")
            } else {
                tr!(
                    "Не все файлы альбома приняты к отправке",
                    "Not all album files were accepted for sending"
                )
            });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const ALBUM: &str = "-9223372036854775789";

    fn clip_message(id: i64) -> V {
        json!({"@type":"message","id":id,"chat_id":77,"can_be_saved":true,"media_album_id":ALBUM,
        "content":{"@type":"messageVideo","video":{"video":{"id":100+id,"size":4096}}}})
    }

    #[test]
    fn viewer_preserves_64_bit_album_identity_and_restricts_picture_mode() {
        let v = clip_message(1);
        let row = message(&v, "");
        assert_eq!(row["albumId"], ALBUM);
        assert_eq!(row["picture"], true);
        for (field, invalid) in [
            ("can_be_saved", json!(false)),
            ("auto_delete_in", json!(0.125)),
            (
                "self_destruct_type",
                json!({"@type":"messageSelfDestructTypeTimer"}),
            ),
            ("paid_message_star_count", json!(2)),
            (
                "sending_state",
                json!({"@type":"messageSendingStatePending"}),
            ),
        ] {
            let mut denied = v.clone();
            denied[field] = invalid;
            assert_ne!(message(&denied, "")["picture"], true, "{field}");
        }
        let mut secret = v;
        secret["content"]["is_secret"] = json!(true);
        assert!(message(&secret, "")["albumId"].is_null());
        secret["content"]["is_secret"] = json!(false);
        secret["content"]["has_spoiler"] = json!(true);
        assert_ne!(message(&secret, "")["picture"], true);
    }

    fn move_to_next() -> V {
        json!({"cmd":"media","chat":77,"id":2,"generation":3,"fromAlbum":1,"albumId":ALBUM,"file":102})
    }

    #[test]
    fn viewer_rechecks_album_members_and_does_not_open_a_replaced_or_hidden_file() {
        for field in ["albumId", "spoiler", "pending", "ephemeral", "file"] {
            let mut e = engine();
            e.put_message(&clip_message(1), true);
            e.put_message(&clip_message(2), true);
            let mut row = e.history.rows[&2].clone();
            match field {
                "file" => row["media"]["file"] = json!(666),
                "albumId" => row[field] = json!("17"),
                _ => row[field] = json!(true),
            }
            e.history.rows.insert(2, row.clone());
            e.command(&move_to_next());
            assert!(
                !e.requests.iter().any(|r| ty(r) == "downloadFile"),
                "{field}"
            );
            e.history.rows.insert(2, message(&clip_message(2), ""));
            e.command(&move_to_next());
            let request = e.requests.pop().unwrap();
            assert_eq!(ty(&request), "downloadFile");
            e.history.rows.insert(2, row);
            e.update(
                &json!({"@type":"file","id":102,"local":{"is_downloading_completed":true,
                "path":"/private/movie.mp4"},"@extra":request["@extra"]}),
            );
            assert!(!e.events.iter().any(|r| r["event"] == "media"), "{field}");
        }
    }

    #[test]
    fn viewer_does_not_expose_a_hidden_caption_through_the_dialog() {
        let mut e = engine();
        let mut movie = clip_message(2);
        movie["content"]["caption"] = json!({"@type":"formattedText","text":"hidden text",
            "entities":[{"@type":"textEntity","offset":0,"length":6,"type":{"@type":"textEntityTypeSpoiler"}}]});
        e.put_message(&movie, true);
        e.command(&json!({"cmd":"media","chat":77,"generation":3,"id":2}));
        let request = e.requests.pop().unwrap();
        e.update(
            &json!({"@type":"file","id":102,"local":{"is_downloading_completed":true,
            "path":"/private/movie.mp4"},"@extra":request["@extra"]}),
        );
        let ready = e.events.iter().find(|r| r["event"] == "media").unwrap();
        assert_eq!(ready["source"]["caption"], "");
    }

    #[test]
    fn viewer_identifies_the_exact_downloaded_video_in_its_chat() {
        let mut e = engine();
        e.put_message(&clip_message(1), true);
        e.put_message(&clip_message(2), true);
        e.command(&move_to_next());
        let request = e.requests.pop().unwrap();
        assert_eq!(ty(&request), "downloadFile");
        e.update(
            &json!({"@type":"file","id":102,"local":{"is_downloading_completed":true,
            "path":"/private/movie.mp4"},"@extra":request["@extra"]}),
        );
        let source = &e.events.iter().find(|r| r["event"] == "media").unwrap()["source"];
        assert_eq!(source["file"], 102);
        assert_eq!(source["message"], 2);
    }

    fn engine() -> Engine {
        let mut e = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 77,
            generation: 3,
            ..Engine::default()
        };
        e.chats.insert(77, json!({"id":77,"write":true}));
        e
    }

    #[test]
    fn single_prepared_video_uses_the_video_permission_and_keeps_reply_and_caption() {
        let mut e = engine();
        let c = json!({"cmd":"video","generation":3,"chat":77,"reply":42,"file":"video.mp4",
            "duration":65,"width":960,"height":540,"caption":"Привет"});
        e.command(&c);
        let req = e.requests.last().expect("single video upload");
        assert_eq!(ty(req), "sendMessage");
        assert_eq!(req["reply_to"]["message_id"], 42);
        let content = &req["input_message_content"];
        assert_eq!(ty(content), "inputMessageVideo");
        assert_eq!(content["video"]["video"]["path"], "video.mp4");
        assert_eq!(content["video"]["duration"], 65);
        assert_eq!(content["caption"]["text"], "Привет");
        assert_eq!(req["@extra"][0], "upload");

        for invalid in ["generation", "duration", "width", "permission", "secret"] {
            let mut denied = engine();
            let mut rejected = c.clone();
            match invalid {
                "permission" => {
                    denied.chats.get_mut(&77).unwrap()["deniedMedia"] = json!(["can_send_videos"])
                }
                "secret" => denied.chats.get_mut(&77).unwrap()["secret"] = json!(5),
                _ => rejected[invalid] = json!(0),
            }
            denied.command(&rejected);
            assert!(denied.requests.is_empty(), "{invalid}");
            assert_eq!(cleanup(&denied), ["video.mp4"], "{invalid}");
        }
    }

    fn command() -> V {
        json!({"cmd":"album","chat":77,"generation":3,"token":1,"silent":true,
        "reply":42,"markdown":false,"items":[
            {"kind":"video","file":"a.mp4","width":720,"height":1280,"duration":13,"caption":"Сначала видео"},
            {"kind":"photo","file":"b.jpg","width":400,"height":300,"caption":"**Фото**"}
        ]})
    }

    fn cleanup(e: &Engine) -> Vec<&str> {
        let mut paths: Vec<_> = e
            .events
            .iter()
            .filter(|v| v["event"] == "cleanup")
            .map(|v| s(&v["path"]))
            .collect();
        paths.sort_unstable();
        paths
    }

    #[test]
    fn one_album_preserves_order_captions_reply_and_silent_mode() {
        let mut e = engine();
        let c = command();
        e.command(&c);
        assert_eq!(e.requests.len(), 1);
        let req = e.requests.pop().unwrap();
        assert_eq!(ty(&req), "sendMessageAlbum");
        assert_eq!(req["chat_id"], 77);
        assert!(req["topic_id"].is_null());
        assert_eq!(req["reply_to"]["message_id"], 42);
        assert_eq!(req["options"]["disable_notification"], true);
        let contents = array(&req["input_message_contents"]);
        assert_eq!(contents.len(), 2);
        assert_eq!(ty(&contents[0]), "inputMessageVideo");
        assert_eq!(ty(&contents[0]["video"]), "inputVideo");
        assert_eq!(contents[0]["video"]["video"]["path"], "a.mp4");
        assert_eq!(contents[0]["video"]["duration"], 13);
        assert_eq!(contents[0]["caption"]["text"], "Сначала видео");
        assert_eq!(ty(&contents[1]), "inputMessagePhoto");
        assert_eq!(ty(&contents[1]["photo"]), "inputPhoto");
        assert_eq!(contents[1]["photo"]["photo"]["path"], "b.jpg");
        assert_eq!(contents[1]["caption"]["text"], "**Фото**");
        e.command(&c);
        assert!(e.requests.is_empty());
        assert!(
            cleanup(&e).is_empty(),
            "a replay must not free a live upload"
        );
        e.update(&json!({"@type":"error","code":400,"@extra":req["@extra"]}));
        assert_eq!(cleanup(&e), ["a.mp4", "b.jpg"]);
        assert!(e.events.iter().any(|v| v["event"] == "error"));
    }

    #[test]
    fn individual_uploads_follow_tdlib_files_and_release_only_finished_items() {
        let mut e = engine();
        e.command(&command());
        let req = e.requests.pop().unwrap();
        let mut video = json!({"chat_id":77,"id":113,"media_album_id":"88",
            "sending_state":{"@type":"messageSendingStatePending"},"is_outgoing":true,
            "content":{"@type":"messageVideo","video":{"video":{"id":17,"size":800}}}});
        let photo = json!({"chat_id":77,"id":114,"media_album_id":"88",
        "sending_state":{"@type":"messageSendingStatePending"},"is_outgoing":true,
        "content":{"@type":"messagePhoto","photo":{"sizes":[
            {"width":80,"height":80,"photo":{"id":18,"size":10}},
            {"width":1600,"height":1200,"photo":{"id":19,"size":500}}
        ]}}});
        e.update(&json!({"@type":"messages","@extra":req["@extra"],"messages":[video,photo]}));
        assert_eq!(e.uploads.len(), 2);
        assert_eq!(e.history.rows[&113]["album"], true);
        e.flush();
        let progress = |id: i64, size: i64, done: i64| {
            json!({"@type":"updateFile","file":{"id":id,
            "size":size,"remote":{"uploaded_size":done,"is_uploading_active":true}}})
        };
        e.update(&progress(18, 10, 8));
        assert!(!e.dirty_history, "skip thumbnails");
        e.update(&progress(19, 500, 125));
        e.update(&progress(17, 800, 400));
        assert!(e.dirty_history);
        assert_eq!(e.history.rows[&113]["uploadProgress"], 50);
        assert_eq!(e.history.rows[&114]["uploadProgress"], 25);
        e.flush();
        e.update(&progress(17, 800, 401));
        assert!(
            !e.dirty_history,
            "duplicate percentages must not redraw the chat"
        );
        assert!(cleanup(&e).is_empty());
        video["id"] = json!(120);
        video["sending_state"] = V::Null;
        e.update(
            &json!({"@type":"updateMessageSendSucceeded","old_message_id":113,"message":video}),
        );
        assert_eq!(cleanup(&e), ["a.mp4"]);
        assert!(!e.history.rows[&120]["pending"].as_bool().unwrap());
        assert!(e.history.rows[&120]["uploadProgress"].is_null());
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[114],"from_cache":true}));
        assert_eq!(e.uploads.len(), 1);
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[114],"is_permanent":false}));
        assert_eq!(
            e.uploads.len(),
            1,
            "an inaccessible message can still be uploading"
        );
        e.chat = 88;
        e.update(&json!({"@type":"updateDeleteMessages","chat_id":77,"message_ids":[114],"is_permanent":true}));
        assert!(e.uploads.is_empty());
        assert_eq!(cleanup(&e), ["a.mp4", "b.jpg"]);
    }

    #[test]
    fn late_album_failure_cleans_the_file_without_alerting_another_chat() {
        let mut e = engine();
        e.command(&command());
        let req = e.requests.pop().unwrap();
        e.update(
            &json!({"@type":"messages","@extra":req["@extra"],"messages":[
            {"id":91,"chat_id":77,"sending_state":{"@type":"messageSendingStatePending"}},
            {"id":92,"chat_id":77,"sending_state":{"@type":"messageSendingStatePending"}}]}),
        );
        e.chat = 88;
        e.update(&json!({"@type":"updateMessageSendFailed","old_message_id":92,
            "message":{"id":102,"chat_id":77,"media_album_id":"11","sending_state":{"@type":"messageSendingStateFailed"},
            "content":{"@type":"messagePhoto"}}}));
        assert_eq!(cleanup(&e), ["b.jpg"]);
        assert!(!e.events.iter().any(|v| v["event"] == "error"));
    }

    #[test]
    fn early_terminal_updates_do_not_resurrect_pending_album_rows() {
        let mut e = engine();
        e.command(&command());
        let req = e.requests.pop().unwrap();
        e.update(&json!({"@type":"updateMessageSendSucceeded","old_message_id":91,
            "message":{"id":101,"chat_id":77,"media_album_id":"11","content":{"@type":"messageVideo"}}}));
        e.update(&json!({"@type":"updateMessageSendFailed","old_message_id":92,
            "message":{"id":102,"chat_id":77,"media_album_id":"11","sending_state":{"@type":"messageSendingStateFailed"},
            "content":{"@type":"messagePhoto"}}}));
        let response = json!({"@type":"messages","@extra":req["@extra"],"messages":[
            {"id":91,"chat_id":77,"sending_state":{"@type":"messageSendingStatePending"}},
            {"id":92,"chat_id":77,"sending_state":{"@type":"messageSendingStatePending"}}]});
        e.update(&response);
        e.update(&response);
        assert!(e.uploads.is_empty());
        assert_eq!(cleanup(&e), ["a.mp4", "b.jpg"]);
        assert_eq!(
            e.history.rows.keys().copied().collect::<Vec<_>>(),
            [101, 102]
        );
    }

    #[test]
    fn restored_video_and_partial_album_responses_keep_ownership_per_chat() {
        let mut e = engine();
        e.recovering.insert("prior.mp4".into(), false);
        e.update(
            &json!({"@type":"updateNewMessage","message":{"chat_id":88,"id":15,
            "sending_state":{"@type":"messageSendingStatePending"},"media_album_id":"9",
            "content":{"@type":"messageVideo","video":{"video":{"local":{"path":"prior.mp4"}}}}}}),
        );
        assert_eq!(
            e.uploads.get(&(88, 15)).map(String::as_str),
            Some("prior.mp4")
        );
        e.command(&command());
        let req = e.requests.pop().unwrap();
        e.leave();
        e.chat = 99;
        e.events.clear();
        e.update(
            &json!({"@type":"messages","@extra":req["@extra"],"messages":[null,
            {"id":15,"chat_id":77,"sending_state":{"@type":"messageSendingStatePending"}}]}),
        );
        assert_eq!(cleanup(&e), ["a.mp4"]);
        assert!(e.events.iter().all(|v| v["event"] == "cleanup"));
        assert!(e.history.rows.is_empty());
        assert_eq!(e.uploads.len(), 2);
        e.update(
            &json!({"@type":"updateMessageSendSucceeded","old_message_id":15,
            "message":{"id":16,"chat_id":77}}),
        );
        assert_eq!(cleanup(&e), ["a.mp4", "b.jpg"]);
        assert_eq!(e.uploads.len(), 1);
    }

    #[test]
    fn ten_photos_in_a_media_only_group_keep_their_order_and_captions() {
        let mut e = engine();
        e.chats.insert(
            77,
            json!({"id":77,"write":false,"mediaOnly":{"photo":true}}),
        );
        let mut c = command();
        c["items"] = json!((0..10)
            .map(
                |i| json!({"file":format!("{i}.jpg"),"kind":"photo","width":200,"height":120,
                "caption":format!("Фото {i}")})
            )
            .collect::<Vec<_>>());
        e.command(&c);
        assert_eq!(e.requests.len(), 1);
        let contents = array(&e.requests[0]["input_message_contents"]);
        assert_eq!(contents.len(), 10);
        for (i, item) in contents.iter().enumerate() {
            assert_eq!(item["photo"]["photo"]["path"], format!("{i}.jpg"));
            assert_eq!(item["caption"]["text"], format!("Фото {i}"));
        }
    }

    #[test]
    fn never_split_an_invalid_or_stale_album_and_release_every_staged_file() {
        for case in [
            "one",
            "many",
            "badType",
            "caption",
            "duration",
            "aspect",
            "photoDenied",
            "videoDenied",
            "chat",
            "generation",
            "topic",
            "background",
            "secretSilent",
            "closed",
            "readOnly",
        ] {
            let mut e = engine();
            let mut c = command();
            match case {
                "one" => {
                    c["items"].as_array_mut().unwrap().pop();
                }
                "many" => {
                    for i in 2..11 {
                        c["items"].as_array_mut().unwrap().push(
                            json!({"kind":"photo","file":format!("{i}.jpg"),"width":1,"height":1}),
                        );
                    }
                }
                "badType" => c["items"][0]["kind"] = json!("file"),
                "caption" => c["items"][1]["caption"] = json!("😺".repeat(513)),
                "duration" => c["items"][0]["duration"] = json!(0),
                "aspect" => c["items"][1]["height"] = json!(1),
                "photoDenied" => {
                    e.chats.get_mut(&77).unwrap()["deniedMedia"] = json!(["can_send_photos"])
                }
                "videoDenied" => e.update(&json!({"@type":"updateChatPermissions","chat_id":77,
                    "permissions":{"can_send_basic_messages":true,"can_send_videos":false}})),
                "chat" => e.chat = 78,
                "generation" => e.generation += 1,
                "topic" => c["topic"] = json!(2),
                "background" => e.foreground = false,
                "secretSilent" => {
                    e.chats.get_mut(&77).unwrap()["secret"] = json!(4);
                    e.secret
                        .insert(4, ("secretChatStateReady".into(), String::new()));
                }
                "closed" => e.auth = "Closing".into(),
                _ => e.chats.get_mut(&77).unwrap()["write"] = json!(false),
            }
            e.command(&c);
            assert!(e.requests.is_empty(), "{case}");
            assert_eq!(cleanup(&e).len(), array(&c["items"]).len(), "{case}");
        }
    }
}
