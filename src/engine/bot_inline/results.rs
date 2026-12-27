use super::*;

pub(super) struct Item {
    pub(super) id: String,
    pub(super) view: V,
    pub(super) permission: Option<&'static str>,
}

fn label(v: &V, limit: usize) -> String {
    cards::label(v, limit)
}

fn fallback(primary: &V, secondary: &V, limit: usize) -> String {
    let text = label(primary, limit);
    if text.is_empty() {
        label(secondary, limit)
    } else {
        text
    }
}

// TDLib exposes minithumbnail bytes as base64 in JSON. Never follow file references.
fn mini(v: &V) -> &str {
    mini_data(&v["minithumbnail"])
}

fn mini_data(v: &V) -> &str {
    let data = s(&v["data"]);
    if data.is_empty() || data.len() > 2048 || !data.len().is_multiple_of(4) {
        return "";
    }
    let body = data.trim_end_matches('=');
    let padding = data.len() - body.len();
    if padding > 2
        || body.is_empty()
        || !body
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'+' || b == b'/')
    {
        return "";
    }
    data
}

pub(super) fn parse(value: &V) -> Option<Item> {
    let id = value["id"].as_str()?;
    if id.is_empty() || id.len() > 64 {
        return None;
    }
    let title;
    let mut detail = String::new();
    let mut thumb = "";
    let mut permission = None;
    let kind = match ty(value) {
        "inlineQueryResultArticle" => {
            permission = Some("can_send_basic_messages");
            title = label(&value["title"], 120);
            detail = label(&value["description"], 200);
            tr!("Статья", "Article")
        }
        "inlineQueryResultContact" => {
            permission = Some("can_send_basic_messages");
            let contact = &value["contact"];
            let first = label(&contact["first_name"], 120);
            let last = label(&contact["last_name"], 120);
            let name = match (first.is_empty(), last.is_empty()) {
                (true, _) => last,
                (_, true) => first,
                _ => format!("{first} {last}"),
            };
            title = name.chars().take(120).collect();
            tr!("Контакт", "Contact")
        }
        "inlineQueryResultLocation" => {
            permission = Some("can_send_basic_messages");
            title = label(&value["title"], 120);
            tr!("Местоположение", "Location")
        }
        "inlineQueryResultVenue" => {
            permission = Some("can_send_basic_messages");
            title = label(&value["venue"]["title"], 120);
            detail = label(&value["venue"]["address"], 200);
            tr!("Место", "Venue")
        }
        "inlineQueryResultGame" => {
            let game = &value["game"];
            title = label(&game["title"], 120);
            detail = label(&game["description"], 200);
            thumb = mini(&game["photo"]);
            if thumb.is_empty() {
                thumb = mini(&game["animation"]);
            }
            tr!("Игра", "Game")
        }
        "inlineQueryResultAnimation" => {
            let media = &value["animation"];
            title = fallback(&value["title"], &media["file_name"], 120);
            thumb = mini(media);
            tr!("Анимация", "Animation")
        }
        "inlineQueryResultAudio" => {
            let media = &value["audio"];
            title = fallback(&media["title"], &media["file_name"], 120);
            detail = label(&media["performer"], 200);
            thumb = mini_data(&media["album_cover_minithumbnail"]);
            permission = Some("can_send_audios");
            tr!("Аудио", "Audio")
        }
        "inlineQueryResultDocument" => {
            let media = &value["document"];
            title = fallback(&value["title"], &media["file_name"], 120);
            detail = label(&value["description"], 200);
            thumb = mini(media);
            permission = Some("can_send_documents");
            tr!("Документ", "Document")
        }
        "inlineQueryResultPhoto" => {
            title = label(&value["title"], 120);
            detail = label(&value["description"], 200);
            thumb = mini(&value["photo"]);
            permission = Some("can_send_photos");
            tr!("Фото", "Photo")
        }
        "inlineQueryResultSticker" => {
            title = label(&value["sticker"]["emoji"], 120);
            tr!("Стикер", "Sticker")
        }
        "inlineQueryResultVideo" => {
            let media = &value["video"];
            title = fallback(&value["title"], &media["file_name"], 120);
            detail = label(&value["description"], 200);
            thumb = mini(media);
            permission = Some("can_send_videos");
            tr!("Видео", "Video")
        }
        "inlineQueryResultVoiceNote" => {
            title = label(&value["title"], 120);
            permission = Some("can_send_voice_notes");
            tr!("Голосовое сообщение", "Voice note")
        }
        _ => return None,
    };
    Some(Item {
        id: id.to_owned(),
        view: json!({"title": title, "detail": detail, "kind": kind, "thumb": thumb}),
        permission,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognizes_all_result_types_and_permissions() {
        let cases = [
            ("Article", Some("can_send_basic_messages")),
            ("Contact", Some("can_send_basic_messages")),
            ("Location", Some("can_send_basic_messages")),
            ("Venue", Some("can_send_basic_messages")),
            ("Game", None),
            ("Animation", None),
            ("Audio", Some("can_send_audios")),
            ("Document", Some("can_send_documents")),
            ("Photo", Some("can_send_photos")),
            ("Sticker", None),
            ("Video", Some("can_send_videos")),
            ("VoiceNote", Some("can_send_voice_notes")),
        ];
        for (kind, permission) in cases {
            let source = json!({"@type": format!("inlineQueryResult{kind}"), "id": "opaque"});
            let item = parse(&source).expect(kind);
            assert_eq!(item.id, "opaque");
            assert_eq!(item.permission, permission, "{kind}");
            assert!(item.view["kind"].as_str().is_some_and(|s| !s.is_empty()));
            assert_eq!(item.view.as_object().unwrap().len(), 4);
            assert!(!item.view.to_string().contains("opaque"));
        }
    }

    #[test]
    fn extracts_only_display_fields_from_nested_results() {
        let contact = parse(&json!({"@type":"inlineQueryResultContact","id":"secret-id",
            "contact":{"first_name":"Ada","last_name":"Lovelace","phone_number":"123456789","vcard":"private"}})).unwrap();
        assert_eq!(contact.view["title"], "Ada Lovelace");
        assert!(!contact.view.to_string().contains("123456789"));
        assert!(!contact.view.to_string().contains("private"));
        let venue = parse(&json!({"@type":"inlineQueryResultVenue","id":"secret-id",
            "venue":{"title":"Cafe","address":"Main Street","id":"private","provider":"private"}}))
        .unwrap();
        assert_eq!(venue.view["title"], "Cafe");
        assert_eq!(venue.view["detail"], "Main Street");
        let audio = parse(&json!({"@type":"inlineQueryResultAudio","id":"secret-id",
            "audio":{"title":"Song","performer":"Artist","audio":{"local":{"path":"private"}}}}))
        .unwrap();
        assert_eq!(audio.view["title"], "Song");
        assert_eq!(audio.view["detail"], "Artist");
        assert!(!audio.view.to_string().contains("private"));
        let article = parse(&json!({"@type":"inlineQueryResultArticle","id":"secret-id",
            "title":"Title","description":"Summary","url":"https://private.example"}))
        .unwrap();
        assert_eq!(article.view["title"], "Title");
        assert_eq!(article.view["detail"], "Summary");
        assert!(!article.view.to_string().contains("private.example"));
    }

    #[test]
    fn reads_media_metadata_and_only_embedded_thumbnails() {
        let cases = [
            (
                json!({"@type":"inlineQueryResultAnimation","id":"a","animation":{"file_name":"clip","minithumbnail":{"data":"YWJj"}}}),
                "clip",
                "",
                "YWJj",
            ),
            (
                json!({"@type":"inlineQueryResultAudio","id":"a","audio":{"title":"Song","performer":"Artist","album_cover_minithumbnail":{"data":"YWJj"}}}),
                "Song",
                "Artist",
                "YWJj",
            ),
            (
                json!({"@type":"inlineQueryResultDocument","id":"a","document":{"file_name":"file","minithumbnail":{"data":"YWJj"}},"description":"Doc"}),
                "file",
                "Doc",
                "YWJj",
            ),
            (
                json!({"@type":"inlineQueryResultVideo","id":"a","video":{"file_name":"movie","minithumbnail":{"data":"YWJj"}},"description":"Film"}),
                "movie",
                "Film",
                "YWJj",
            ),
            (
                json!({"@type":"inlineQueryResultGame","id":"a","game":{"title":"Game","description":"Play","photo":{"minithumbnail":{"data":"YWJj"}}}}),
                "Game",
                "Play",
                "YWJj",
            ),
            (
                json!({"@type":"inlineQueryResultSticker","id":"a","sticker":{"emoji":"🙂","thumbnail":{"file":{"remote":{"id":"private"}}}}}),
                "🙂",
                "",
                "",
            ),
            (
                json!({"@type":"inlineQueryResultLocation","id":"a","title":"Park","location":{"latitude":1,"longitude":2}}),
                "Park",
                "",
                "",
            ),
            (
                json!({"@type":"inlineQueryResultVoiceNote","id":"a","title":"Voice","voice_note":{"waveform":"private"}}),
                "Voice",
                "",
                "",
            ),
        ];
        for (source, title, detail, thumb) in cases {
            let item = parse(&source).unwrap();
            assert_eq!(item.view["title"], title);
            assert_eq!(item.view["detail"], detail);
            assert_eq!(item.view["thumb"], thumb);
            assert!(!item.view.to_string().contains("private"));
        }
    }

    #[test]
    fn bounds_labels_ids_and_embedded_thumbnails() {
        let source = json!({"@type":"inlineQueryResultPhoto","id":"я".repeat(32),
            "title":"я".repeat(150), "description":"x".repeat(250),
            "photo":{"minithumbnail":{"data":"YWJj"},"sizes":[{"photo":{"remote":{"id":"private"}}}]}});
        let item = parse(&source).unwrap();
        assert_eq!(item.id.len(), 64);
        assert_eq!(item.view["title"].as_str().unwrap().chars().count(), 120);
        assert_eq!(item.view["detail"].as_str().unwrap().chars().count(), 200);
        assert_eq!(item.view["thumb"], "YWJj");
        assert!(!item.view.to_string().contains("private"));
        for bad in ["".to_owned(), "я".repeat(33)] {
            assert!(parse(&json!({"@type":"inlineQueryResultPhoto","id":bad})).is_none());
        }
        for bad in [
            "x".repeat(2052),
            "not base64!".to_owned(),
            "====".to_owned(),
        ] {
            let item = parse(&json!({"@type":"inlineQueryResultPhoto","id":"id",
                "photo":{"minithumbnail":{"data":bad}}}))
            .unwrap();
            assert_eq!(item.view["thumb"], "");
        }
    }

    #[test]
    fn rejects_unknown_or_malformed_envelopes_and_tolerates_bad_fields() {
        for source in [
            V::Null,
            json!([]),
            json!({}),
            json!({"@type":"unknown","id":"id"}),
            json!({"@type":"inlineQueryResultArticle","id":1}),
        ] {
            assert!(parse(&source).is_none());
        }
        let item =
            parse(&json!({"@type":"inlineQueryResultAudio","id":"id","audio":false})).unwrap();
        assert_eq!(item.view["title"], "");
        assert_eq!(item.view["detail"], "");
        assert_eq!(item.view["thumb"], "");
    }
}
