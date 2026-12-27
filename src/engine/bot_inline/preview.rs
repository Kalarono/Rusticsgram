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
        let summary = if row["spoiler"] == true {
            tr!("Сообщение со спойлером", "Message with a spoiler").to_owned()
        } else {
            let text = s(&row["text"]).replace(['\r', '\n', '\t'], " ");
            clip(&cards::label(&json!(text), 1025), 1024)
        };
        if summary.is_empty() || row["ephemeral"] == true {
            return Err(unavailable());
        }
        let mut event = self.event("preview");
        let preview = self.preview.as_mut().ok_or_else(unavailable)?;
        preview.item.permission = s(&row["sendPermission"]).to_owned();
        event["summary"] = json!(summary);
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
