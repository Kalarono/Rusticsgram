use super::*;

// A photo card (or any other result) may instruct Telegram to send text instead.
// Ask the pinned TDLib for its local fake message. No draft is consumed, no message
// is queued, and a real send still requires separate consent and fresh rights.
pub(super) struct Preview {
    page: u64,
    index: u64,
    token: u64,
    item: Selection,
}

impl Session {
    pub(super) fn preview(&mut self, e: &mut Engine, c: &V) -> Checked {
        let page = c["page"].as_u64().ok_or_else(unavailable)?;
        let index = c["index"].as_u64().ok_or_else(unavailable)?;
        let item = page
            .checked_sub(1)
            .and_then(|i| usize::try_from(i).ok())
            .and_then(|i| self.pages.get(i))
            .and_then(|p| usize::try_from(index).ok().and_then(|i| p.get(i)))
            .cloned()
            .ok_or_else(unavailable)?;
        let request = self.inline_message(&item, true)?;
        self.request(e, Step::Preview, request);
        self.preview = Some(Preview {
            page,
            index,
            token: self.ticket,
            item,
        });
        Ok(())
    }

    pub(super) fn preview_response(&mut self, e: &mut Engine, u: &V) -> Checked {
        if ty(u) != "message"
            || n(&u["chat_id"]) != self.target
            || n(&u["via_bot_user_id"]) != self.bot
            || !matches!(
                ty(&u["content"]),
                "messageText"
                    | "messageAnimation"
                    | "messageAudio"
                    | "messageDocument"
                    | "messagePhoto"
                    | "messageSticker"
                    | "messageVideo"
                    | "messageVoiceNote"
                    | "messageContact"
                    | "messageLocation"
                    | "messageVenue"
                    | "messageGame"
                    | "messageAnimatedEmoji"
            )
        {
            return Err(unavailable());
        }
        let mut row = json!({});
        content(&mut row, &u["content"]);
        if row["ephemeral"] == true
            || !u["self_destruct_type"].is_null()
            || !u["ephemeral_content"].is_null()
        {
            return Err(unavailable());
        }
        let mut event = self.event("preview");
        describe(&u["content"], &row, &mut event)?;
        let preview = self.preview.as_mut().ok_or_else(unavailable)?;
        preview.item.permission = s(&row["sendPermission"]).to_owned();
        event["page"] = json!(preview.page);
        event["index"] = json!(preview.index);
        event["token"] = json!(preview.token);
        self.step = Step::Confirm;
        e.events.push(event);
        Ok(())
    }

    pub(super) fn select(&mut self, e: &mut Engine, c: &V) -> Checked {
        let preview = self.preview.take().ok_or_else(unavailable)?;
        if c["page"] != preview.page
            || c["index"] != preview.index
            || c["token"] != preview.token
            || preview.item.permission.is_empty()
        {
            return Err(unavailable());
        }
        self.selection = Some(preview.item);
        self.pages.clear();
        self.offsets.clear();
        self.fetch_source(e);
        Ok(())
    }

    pub(super) fn inline_message(
        &self,
        item: &Selection,
        preview: bool,
    ) -> Result<V, &'static str> {
        if item.target != self.target
            || item.topic != self.destination_topic()
            || item.topic_name != self.destination_name
        {
            return Err(unavailable());
        }
        let topic = if item.topic != 0 {
            json!({"@type":"messageTopicForum","forum_topic_id":item.topic})
        } else {
            V::Null
        };
        Ok(
            json!({"@type":"sendInlineQueryResultMessage","chat_id":self.target,
            "topic_id":topic,"reply_to":null,"options":{"@type":"messageSendOptions",
                "paid_message_star_count":0,"only_preview":preview},
            "query_id":item.query.to_string(),"result_id":item.result,"hide_via_bot":false}),
        )
    }
}

// Only return fields the person can review. File references, callback data
// and TDLib query identifiers never leave the engine.
fn describe(c: &V, row: &V, event: &mut V) -> Checked {
    let kind = ty(c);
    let mut media = false;
    let mut thumb = "";
    let formatted = if kind == "messageText" {
        &c["text"]
    } else {
        &c["caption"]
    };
    let mut summary = match kind {
        "messageText" => s(&formatted["text"]).to_owned(),
        "messageAnimatedEmoji" => s(&c["emoji"]).to_owned(),
        "messageLocation" | "messageVenue" => {
            let venue = &c["venue"];
            let (place, location) = if kind == "messageVenue" {
                (
                    format!("{}\n{}", s(&venue["title"]), s(&venue["address"])),
                    &venue["location"],
                )
            } else {
                (tr!("Геопозиция", "Location").to_owned(), &c["location"])
            };
            if let Some((lat, lon)) = cards::coordinates(location) {
                format!("{place}\n{lat}, {lon}")
            } else {
                place
            }
        }
        "messageContact" => {
            let contact = &c["contact"];
            let mut display = format!(
                "{}\n{} {}\n{}",
                s(&row["text"]),
                s(&contact["first_name"]),
                s(&contact["last_name"]),
                s(&contact["phone_number"])
            );
            if !s(&contact["vcard"]).is_empty() {
                display.push('\n');
                display.push_str(s(&contact["vcard"]));
            }
            display
        }
        "messageGame" => {
            media = true;
            let game = &c["game"];
            thumb = results::mini(&game["photo"]);
            format!(
                "{} · {}\n{}",
                tr!("Игра", "Game"),
                s(&game["title"]),
                s(&game["description"])
            )
        }
        _ => {
            media = true;
            thumb = match kind {
                "messagePhoto" => results::mini(&c["photo"]),
                "messageAnimation" => results::mini(&c["animation"]),
                "messageAudio" => results::mini_data(&c["audio"]["album_cover_minithumbnail"]),
                "messageDocument" => results::mini(&c["document"]),
                "messageVideo" => results::mini(&c["video"]),
                _ => "",
            };
            let display = s(&row["text"]);
            if let Some(start) = row["textStart"]
                .as_u64()
                .and_then(|n| usize::try_from(n).ok())
            {
                format!(
                    "{}{}",
                    display.get(..start).ok_or_else(unavailable)?,
                    s(&formatted["text"])
                )
            } else {
                display.to_owned()
            }
        }
    };
    for entity in array(&formatted["entities"]) {
        let t = &entity["type"];
        if ty(t) == "textEntityTypeTextUrl" {
            summary.push_str(tr!("\nСсылка · ", "\nLink · "));
            summary.push_str(s(&t["url"]));
        }
        if summary.len() > 65536 {
            return Err(unavailable());
        }
    }
    for url in [&c["link_preview_options"]["url"], &c["link_preview"]["url"]] {
        let url = s(url);
        if !url.is_empty() && !summary.contains(url) {
            summary.push_str(tr!("\nСсылка · ", "\nLink · "));
            summary.push_str(url);
        }
    }
    if summary.trim().is_empty() || summary.len() > 65536 {
        return Err(unavailable());
    }
    event["summary"] = json!(summary);
    event["spoiler"] = json!(row["spoiler"] == true);
    event["media"] = json!(media);
    event["thumb"] = json!(thumb);
    Ok(())
}
