use super::*;

fn emoji_asset<'a>(sticker: &'a V, mode: &str) -> Option<(i64, &'a str)> {
    let original = &sticker["sticker"];
    let thumb = &sticker["thumbnail"];
    let size = |file: &V| n(&file["size"]).max(n(&file["expected_size"]));
    let usable = |file: &V| n(&file["id"]) > 0 && size(file) <= EMOJI_LIMIT;
    let format = ty(&sticker["format"]);
    let animated = matches!(format, "stickerFormatTgs" | "stickerFormatWebm");
    if mode == "motion" && usable(original) && size(original) > 0 && animated {
        return Some((n(&original["id"]), format));
    }
    if matches!(
        ty(&thumb["format"]),
        "thumbnailFormatWebp" | "thumbnailFormatJpeg" | "thumbnailFormatPng"
    ) && usable(&thumb["file"])
    {
        return Some((n(&thumb["file"]["id"]), "image"));
    }
    // Ordinary inline text keeps its original static fallback. In a reaction
    // neither battery saver nor an unknown size may trigger an animation fetch.
    if usable(original) && ((mode.is_empty() && animated) || format == "stickerFormatWebp") {
        return Some((n(&original["id"]), format));
    }
    None
}

fn user_name(u: &V) -> String {
    clip(
        format!("{} {}", s(&u["first_name"]), s(&u["last_name"])).trim(),
        80,
    )
}

impl Engine {
    pub(super) fn user_bot(&self, user: i64) -> Option<bool> {
        self.bots.get(&user).copied().or_else(|| {
            let chat = self.chats.get(&self.chat)?;
            (n(&chat["user"]) == user)
                .then(|| chat["bot"].as_bool())
                .flatten()
        })
    }

    fn remember_user_kind(&mut self, user: &V) {
        let uid = n(&user["id"]);
        let bot = match ty(&user["type"]) {
            "userTypeBot" => true,
            "userTypeRegular" => false,
            _ => return,
        };
        if self.bots.get(&uid) == Some(&bot) {
            return;
        }
        if self.bots.len() >= 1024 && !self.bots.contains_key(&uid) {
            self.bots.clear();
        }
        self.bots.insert(uid, bot);
        for (&chat_id, chat) in self
            .chats
            .iter_mut()
            .filter(|(_, chat)| n(&chat["user"]) == uid)
        {
            chat["bot"] = json!(bot);
            self.dirty_list = true;
            self.dirty_history |= self.chat == chat_id;
        }
    }

    // Keep at most one alternate, already redacted preview per cached chat.
    // Never keep a second copy of the message, or translate the current text by value.
    fn remember_preview(alternates: &mut HashMap<i64, String>, id: i64, row: &V, last: &V) {
        alternates.remove(&id);
        let secret = n(&row["secret"]) != 0;
        if !secret
            && ty(&last["content"]) == "messageText"
            && !has_spoiler(&last["content"]["text"])
            && last["self_destruct_type"].is_null()
            && last["ephemeral_content"].is_null()
            && last["content"]["is_secret"] != true
            && last["content"]["has_spoiler"] != true
        {
            return;
        }
        let text = crate::language::alternate(|| {
            if secret {
                tr!("Секретный чат", "Secret chat").to_owned()
            } else {
                preview(last)
            }
        });
        if text != s(&row["text"]) {
            alternates.insert(id, text);
        }
    }

    pub(super) fn remember_chat(&mut self, c: &V) {
        let id = n(&c["id"]);
        let mut summary = chat(c);
        Self::remember_preview(
            &mut self.alternate_previews,
            id,
            &summary,
            &c["last_message"],
        );
        if let Some(bot) = self
            .bots
            .get(&n(&summary["user"]))
            .copied()
            .or_else(|| self.chats.get(&id).and_then(|chat| chat["bot"].as_bool()))
        {
            summary["bot"] = json!(bot);
        }
        self.chats.insert(id, summary);
        if self.chats.len() > CHAT_LIMIT {
            let victim = self
                .chats
                .iter()
                .filter(|(&key, v)| {
                    key != self.chat
                        && key != id
                        && !self.results.contains(&key)
                        && !self.transfers.needs_chat(key)
                        && !array(&v["positions"]).iter().any(|p| n(&p["order"]) > 0)
                })
                .min_by_key(|(_, v)| n(&v["order"]))
                .map(|(k, _)| *k);
            if let Some(key) = victim {
                self.chats.remove(&key);
                self.alternate_previews.remove(&key);
            } else {
                self.prune_chat_lists();
            }
        }
        self.dirty_list = true;
        self.dirty_history |= self.chat == id;
    }

    fn prune_chat_lists(&mut self) {
        use std::{cmp::Reverse, collections::HashSet};
        let mut positions = HashMap::<i64, Vec<(i64, i64)>>::new();
        for (&id, chat) in &self.chats {
            for position in array(&chat["positions"]) {
                let order = n(&position["order"]);
                if let (Some(key), true) = (chat_list_key(&position["list"]), order > 0) {
                    positions.entry(key).or_default().push((order, id));
                }
            }
        }
        let mut keep = HashSet::new();
        for list in positions.values_mut() {
            if list.len() > CHAT_LIMIT {
                list.select_nth_unstable_by_key(CHAT_LIMIT, |row| Reverse(*row));
                list.truncate(CHAT_LIMIT);
            }
            keep.extend(list.iter().map(|(_, id)| *id));
        }
        let current = self.chat;
        let search = &self.results;
        self.chats.retain(|id, _| {
            *id == current
                || keep.contains(id)
                || search.contains(id)
                || self.transfers.needs_chat(*id)
        });
        self.alternate_previews
            .retain(|id, _| self.chats.contains_key(id));
    }
    pub(super) fn put_message(&mut self, m: &V, history: bool) {
        let id = n(&m["id"]);
        if id == 0
            || self.auth != "Ready"
            || !m["scheduling_state"].is_null()
            || self.chat == 0
            || self.checking_forum
            || n(&m["chat_id"]) != self.chat
            || !self.matches_topic(&m["topic_id"])
            || self.history.deleted.contains(&id)
        {
            return;
        }
        if !history && (self.history.seeking_unread || self.history.suppress_seen) {
            if self.topic_id() == 0 && m["sending_state"].is_null() {
                if let Some(chat) = self.chats.get_mut(&self.chat) {
                    if id > n(&chat["last"]) {
                        chat["last"] = json!(id);
                    }
                }
            }
            if let Some((&last, _)) = self.history.rows.last_key_value() {
                if id > last {
                    self.history.newer = true;
                    self.history.detached = true;
                }
            } else {
                self.history.detached = true;
            }
            self.dirty_history = true;
            return;
        }
        if history && self.history.rows.contains_key(&id) {
            return;
        }
        if !history && self.history.detached && !self.history.rows.contains_key(&id) {
            return;
        }
        let sender = &m["sender_id"];
        let name = if m["is_outgoing"] == true
            || self
                .chats
                .get(&self.chat)
                .is_some_and(|c| n(&c["user"]) != 0)
        {
            ""
        } else if ty(sender) == "messageSenderChat" {
            self.chats
                .get(&n(&sender["chat_id"]))
                .map_or("", |c| s(&c["title"]))
        } else {
            self.users
                .get(&n(&sender["user_id"]))
                .map_or(tr!("Участник", "Member"), String::as_str)
        };
        let origin = &m["forward_info"]["origin"];
        let forward = match ty(origin) {
            "messageOriginHiddenUser" => s(&origin["sender_name"]),
            "messageOriginUser" => self
                .users
                .get(&n(&origin["sender_user_id"]))
                .map_or(tr!("Пользователь", "User"), String::as_str),
            "messageOriginChat" => self
                .chats
                .get(&n(&origin["sender_chat_id"]))
                .map_or(tr!("Чат", "Chat"), |c| s(&c["title"])),
            "messageOriginChannel" => self
                .chats
                .get(&n(&origin["chat_id"]))
                .map_or(tr!("Канал", "Channel"), |c| s(&c["title"])),
            _ => "",
        };
        let mut row = message(m, name);
        // The display label is deliberately blank in private chats and is never an ID.
        if self
            .chats
            .get(&self.chat)
            .is_some_and(|c| n(&c["secret"]) == 0)
        {
            match ty(sender) {
                "messageSenderUser" => row["senderUser"] = json!(n(&sender["user_id"])),
                "messageSenderChat" => row["senderChat"] = json!(n(&sender["chat_id"])),
                _ => {}
            }
        }
        self.mark_secret_media(&mut row, m);
        if !row["media"].is_null()
            && m["can_be_saved"] == true
            && m["auto_delete_in"].as_f64().unwrap_or_default() == 0.0
        {
            row["autoDownload"] = json!(true);
        }
        if !m["forward_info"].is_null() {
            row["forward"] = json!(clip(
                if forward.is_empty() {
                    tr!("Неизвестный автор", "Unknown author")
                } else {
                    forward
                },
                80
            ));
        }
        if n(&m["via_bot_user_id"]) > 0 {
            row["viaInlineBot"] = json!(true);
        }
        if n(&m["sender_business_bot_user_id"]) != 0 {
            row["businessBot"] = json!(true);
        }
        bot_inline::restrict_switch(&mut row);
        self.history.rows.insert(id, row);
        if !history {
            self.history.trim(false);
        }
        self.dirty_history = true;
    }
    fn restore_upload(&mut self, item: &V, story: bool) {
        if self.recovering.is_empty() {
            return;
        }
        let c = &item["content"];
        let path = match ty(c) {
            "messagePhoto" | "storyContentPhoto" => array(&c["photo"]["sizes"])
                .iter()
                .map(|size| s(&size["photo"]["local"]["path"]))
                .find(|path| self.recovering.contains_key(*path))
                .unwrap_or_default(),
            "messageDocument" => s(&c["document"]["document"]["local"]["path"]),
            "messageVideo" => s(&c["video"]["video"]["local"]["path"]),
            "storyContentVideo" => s(&c["video"]["video"]["local"]["path"]),
            "messageVoiceNote" => s(&c["voice_note"]["voice"]["local"]["path"]),
            "messageVideoNote" => s(&c["video_note"]["video"]["local"]["path"]),
            _ => return,
        };
        if let Some((owned, _)) = self.recovering.remove_entry(path) {
            if story {
                self.story_uploads
                    .insert((n(&item["poster_chat_id"]), n(&item["id"])), owned);
            } else {
                self.own_upload(n(&item["chat_id"]), item, owned);
            }
        }
    }
    pub(super) fn done_upload(&mut self, chat: i64, id: i64) {
        self.albums.finished(chat, id);
        if let Some(path) = self.uploads.remove(&(chat, id)) {
            self.events.push(json!({"event":"cleanup","path":path}));
        }
    }
    fn finish_story_post(&mut self, owner: i64, path: String, ok: bool) {
        self.events.push(json!({"event":"cleanup","path":path}));
        if self.auth == "Ready" && self.me == owner {
            if ok {
                self.events.push(json!({"event":"storyPosted"}));
            } else {
                self.error(tr!(
                    "Telegram не смог опубликовать историю",
                    "Telegram couldn't publish the Story"
                ));
            }
        }
    }
    fn clear_early_story_results(&mut self, owner: i64) {
        if !self
            .story_requests
            .values()
            .any(|&pending| pending == owner)
        {
            self.early_story_results
                .retain(|&(poster, _), _| poster != owner);
        }
    }
    pub(super) fn td_error(&mut self, u: &V, tag: &str) {
        if tag == "quiet" {
            return;
        }
        if tag == "load" && n(&u["code"]) == 404 {
            self.list_end = true;
            return;
        }
        if tag == "init" {
            self.events.push(json!({"event":"initFailed"}));
        }
        if matches!(tag, "upload" | "posted") {
            self.events
                .push(json!({"event":"cleanup","path":u["@extra"][2]}));
        }
        let msg = match s(&u["message"]) {
            "PHONE_NUMBER_INVALID" => tr!(
                "Проверьте номер вместе с кодом страны",
                "Check the number, including the country code"
            ),
            "PHONE_CODE_INVALID" => tr!("Неверный код", "Incorrect code"),
            "PHONE_CODE_EXPIRED" => tr!("Срок действия кода истёк", "Code expired"),
            "PASSWORD_HASH_INVALID" => tr!("Неверный облачный пароль", "Incorrect cloud password"),
            "API_ID_INVALID" => tr!(
                "Telegram отклонил параметры этой сборки. Сообщите разработчику.",
                "Telegram rejected this build's parameters. Report this to the developer."
            ),
            "API_ID_PUBLISHED_FLOOD" => {
                tr!(
                    "Telegram ограничил вход в тестовой сборке. Сообщите разработчику.",
                    "Telegram restricted login in the test build. Report this to the developer."
                )
            }
            "CHAT_WRITE_FORBIDDEN" => tr!(
                "Нет прав для отправки сообщений",
                "No permission to send messages"
            ),
            "USERNAME_INVALID" | "USERNAME_NOT_OCCUPIED" => {
                tr!("Такое имя не найдено", "No such username found")
            }
            _ if n(&u["code"]) == 429 => tr!(
                "Слишком много попыток. Попробуйте позже",
                "Too many attempts. Try again later"
            ),
            _ if tag == "download" => tr!("Не удалось загрузить файл", "Couldn't download file"),
            _ if tag == "login" => tr!(
                "Не удалось войти. Проверьте данные и подключение",
                "Couldn't log in. Check your details and connection"
            ),
            _ => s(&u["message"]),
        };
        let text = clip(msg, 180);
        if tag == "login" {
            self.sign_in_error(&text);
        } else {
            self.error(&text);
        }
    }
    fn handle_response(&mut self, u: &V) {
        if self.group_response(u) {
            return;
        }
        if self.wallet_response(u) {
            return;
        }
        if self.paid_response(u) || self.quick_reaction_response(u) {
            return;
        }
        if self.picture_response(u) {
            return;
        }
        if self.quick_response(u) {
            return;
        }
        if self.saved_response(u) || self.message_link_response(u) || self.chat_alerts_response(u) {
            return;
        }
        if self.own_profile_response(u) {
            return;
        }
        if self.privacy_response(u) {
            return;
        }
        if self.devices_response(u) {
            return;
        }
        if self.composer_response(u) {
            return;
        }
        if self.diagnostics_response(u) {
            return;
        }
        if self.share_response(u) {
            return;
        }
        let extra = &u["@extra"];
        let tag = s(&extra[0]);
        if tag == "posted" {
            if self.story_requests.get(s(&extra[2])) != Some(&n(&extra[1])) {
                return;
            }
            self.story_requests.remove(s(&extra[2]));
            if ty(u) == "error" {
                self.clear_early_story_results(n(&extra[1]));
            }
        }
        if matches!(tag, "storySelf" | "canPost")
            && (!self.foreground
                || self.auth != "Ready"
                || self.chat != 0
                || self.me <= 0
                || extra[1] != self.generation)
        {
            return;
        }
        // A failed post no longer belongs to the account currently shown. Its
        // local draft can be released without surfacing an error in the new account.
        if tag == "posted" && ty(u) == "error" && (self.auth != "Ready" || self.me != n(&extra[1]))
        {
            self.events.push(json!({"event":"cleanup","path":extra[2]}));
            return;
        }
        if tag == "secretMedia" {
            self.secret_media_result(u);
            return;
        }
        if tag == "savedProxies" {
            self.proxies_response(u);
            return;
        }
        if tag == "signIn" {
            self.sign_in_result(u);
            return;
        }
        if matches!(tag, "proxy" | "noProxy") && ty(u) == "error" {
            self.diagnostics_proxy_error(u);
            return;
        }
        let key = n(&extra[1]);
        if matches!(ty(u), "file" | "error") {
            if let Some(index) = self
                .file_consumers
                .iter()
                .position(|(_, pending)| pending == extra)
            {
                self.file_consumers.swap_remove(index);
            } else if tag == "emojiThumbFile" && extra[7] == true {
                // Cancellation already completed this request on the UI.
                return;
            }
        }
        if tag == "stickerCatalog" {
            self.sticker_catalog_response(u);
            return;
        }
        if tag == "me" && self.auth != "Ready" {
            return;
        }
        if tag == "transfer" {
            self.transfer_response(u);
            return;
        }
        if tag == "autoFile" {
            self.auto_response(extra);
            return;
        }
        if matches!(tag, "cacheRead" | "cacheWrite") {
            self.cache_response(u);
            return;
        }
        if tag == "community" {
            self.community_response(u);
            return;
        }
        if tag == "album" {
            self.album_response(u);
            return;
        }
        if tag == "poll" {
            self.poll_response(u);
            return;
        }
        if tag == "attachment" {
            if self
                .attachment_sends
                .remove(&extra[1].as_u64().unwrap_or_default())
                && self.foreground
                && self.auth == "Ready"
                && extra[2] == self.generation
                && extra[3] == self.chat
                && extra[4] == self.topic_id()
            {
                if ty(u) == "message" {
                    self.put_message(u, false);
                } else {
                    self.error(if extra[5] == "sendPoll" {
                        tr!("Не удалось отправить опрос", "Couldn't send poll")
                    } else {
                        tr!("Не удалось отправить карточку", "Couldn't send the card")
                    });
                }
            }
            return;
        }
        if matches!(tag, "musicCheck" | "musicFile") {
            self.music_response(u);
            return;
        }
        if matches!(tag, "selectionCheck" | "selectionMember" | "selectionSent") {
            self.selection_response(u);
            return;
        }
        if tag == "pinChat" {
            if self.auth == "Ready"
                && self.foreground
                && self.chat == 0
                && self.query.is_empty()
                && extra[1] == self.list_generation
                && extra[2] == self.generation
                && ty(u) == "error"
            {
                self.error(tr!(
                    "Не удалось изменить закрепление чата",
                    "Couldn't change chat pin"
                ));
            }
            return;
        }
        if matches!(tag, "pinCheck" | "pinResult") {
            self.pin_response(u);
            return;
        }
        if tag.starts_with("globalSearch") || tag.starts_with("globalOpen") {
            self.global_response(u);
            return;
        }
        if tag == "recipientForward" {
            self.recipient_forward_response(u);
            return;
        }
        if tag == "forwardCheck"
            && !self.recipient_forward_matches(n(&extra[3]), n(&extra[2]), &extra[5])
        {
            return;
        }
        if matches!(tag, "recipientSearch" | "recipientChat") {
            self.recipient_response(u);
            return;
        }
        if tag == "chatSearch" {
            self.chat_search_response(u);
            return;
        }
        if matches!(
            tag,
            "unreadSeek"
                | "unreadFocus"
                | "unreadTopic"
                | "unreadRetry"
                | "historyNewer"
                | "newerCheck"
        ) {
            self.unread_response(u);
            return;
        }
        if tag == "sharedMedia" {
            self.shared_media_response(u);
            return;
        }
        if tag.starts_with("scheduled") {
            self.scheduled_response(u);
            return;
        }
        if matches!(tag, "schedule" | "scheduleUpload") {
            self.schedule_response(u);
            return;
        }
        if tag == "keyboardOwner" {
            if extra[1] == self.reply_serial
                && extra[2] == self.chat
                && self.chat > 0
                && self
                    .chats
                    .get(&self.chat)
                    .is_some_and(|c| c["replyMarkupMessage"] == extra[3])
                && ty(u) == "user"
                && n(&u["id"]) == self.chat
                && matches!(ty(&u["type"]), "userTypeBot" | "userTypeRegular")
            {
                self.remember_user_kind(u);
                self.refresh_reply_keyboard();
            }
            return;
        }
        if tag == "botShare" {
            self.bot_share_response(u);
            return;
        }
        if tag == "miniMenu" {
            self.mini_menu_response(u);
            return;
        }
        if tag == "botMini" {
            self.bot_mini_response(u);
            return;
        }
        if tag == "replyKeyboardSend" {
            self.reply_keyboard_sent(u);
            return;
        }
        if tag == "replyKeyboard" {
            self.reply_keyboard_response(u);
            return;
        }
        if tag == "load" && key != self.list_generation as i64 {
            return;
        }
        if tag.starts_with("comment") {
            self.comment_response(u);
            return;
        }
        if tag.starts_with("profile") {
            self.profile_response(u);
            return;
        }
        if matches!(
            tag,
            "forumCheck"
                | "forumPage"
                | "forumCount"
                | "forumAccess"
                | "forumManage"
                | "forumGeneral"
                | "forumRole"
                | "forumIcons"
        ) {
            self.forum_response(u);
            return;
        }
        if tag == "botInline" {
            self.bot_inline_response(u);
            return;
        }
        if tag == "botLogin" {
            self.bot_login_response(u);
            return;
        }
        if matches!(tag, "inlineAnswer" | "inlineCopy") {
            self.inline_answer(u);
            return;
        }
        if tag == "botUser" {
            if ty(u) == "user" && n(&u["id"]) == key {
                self.remember_user_kind(u);
            }
            return;
        }
        if tag == "avatar" {
            let file = n(&extra[2]);
            let current = self
                .chats
                .get(&key)
                .is_some_and(|chat| n(&chat["avatarFile"]) == file);
            let path = if current && u["local"]["is_downloading_completed"] == true {
                s(&u["local"]["path"])
            } else {
                ""
            };
            self.events
                .push(json!({"event":"avatar","id":key,"file":file,"token":extra[3],"path":path}));
            return;
        }
        if tag == "push" {
            let pending = &mut self.pending_push[usize::from(extra[4] == true)];
            if pending.as_ref() != Some(extra) {
                return;
            }
            *pending = None;
            // DeviceTokenManager can resolve a superseded request with an
            // empty pushReceiverId. Only deregistration expects a zero ID.
            let unconfirmed = ty(u) == "pushReceiverId" && extra[3] != true && n(&u["id"]) == 0;
            let code = n(&u["code"]);
            let retryable = unconfirmed || ty(u) == "error" && matches!(code, 429 | 500..=599);
            let mut event = json!({"event":"push","ok":ty(u)=="pushReceiverId" && !unconfirmed,
                "retryable":retryable,"token":extra[1],"revision":extra[2]});
            if retryable && code == 429 {
                // TDLib returns "Too Many Requests: retry after N". Never
                // expose the rest of the server message to Android.
                let message = s(&u["message"]).to_ascii_lowercase();
                if let Some(seconds) = message
                    .split_once("retry after ")
                    .and_then(|(_, tail)| tail.split_whitespace().next())
                    .and_then(|number| number.parse::<u32>().ok())
                {
                    event["retryAfter"] = json!(seconds);
                }
            }
            self.events.push(event);
            return;
        }
        if matches!(
            tag,
            "history"
                | "ads"
                | "adFile"
                | "secret"
                | "stickers"
                | "stickerSets"
                | "stickerSet"
                | "emojiSets"
                | "emojiSet"
                | "openCustomEmoji"
                | "storySelf"
                | "canPost"
                | "reactionChoices"
                | "reactionResult"
                | "reactionPeople"
        ) && key != self.generation as i64
        {
            return;
        }
        if matches!(tag, "story" | "download" | "saveCheck") && key != self.media_token as i64 {
            return;
        }
        if tag == "saveCheck"
            && (!self.foreground
                || self.auth != "Ready"
                || extra[5] != self.generation
                || n(&extra[6]) != self.chat
                || n(&extra[7]) != self.topic_id())
        {
            return;
        }
        match tag {
            "load" => {
                self.loading_list = false;
                self.dirty_list = true;
            }
            "find" | "public"
                if s(&extra[1]) != self.query || (tag == "public") != self.public_search =>
            {
                return
            }
            "history" => {
                if n(&extra[2]) != self.history.page as i64 {
                    return;
                }
                self.history.loading = false;
                if extra[4] == true {
                    self.chat_search.pending_jump = false;
                }
                self.dirty_history = true;
            }
            "download" => {
                self.download = 0;
                let complete = ty(u) == "file"
                    && u["id"] == extra[2]["file"]
                    && u["local"]["is_downloading_completed"] == true
                    && !s(&u["local"]["path"]).is_empty();
                self.transfers
                    .end_view(self.media_token, if complete { "done" } else { "failed" });
            }
            "text" => {
                let topic = n(&extra[4]);
                let pending = ty(&u["sending_state"]) == "messageSendingStatePending";
                let accepted = ty(u) == "message"
                    && n(&u["chat_id"]) == key
                    && n(&u["id"]) != 0
                    && (topic == 0
                        || (ty(&u["topic_id"]) == "messageTopicForum"
                            && n(&u["topic_id"]["forum_topic_id"]) == topic))
                    && (u["sending_state"].is_null() || pending);
                let mut ack = json!({"event":"sent","chat":key,"token":extra[2],"ok":accepted});
                if accepted && pending {
                    // This unlocks the composer, but the server has not acknowledged delivery.
                    ack["pendingId"] = u["id"].clone();
                }
                self.events.push(ack);
                // TDLib also emits updateNewMessage for outgoing texts. Let that
                // update own the pending row: a late reply could resurrect it
                // after the final delivery update replaced its temporary ID.
                if pending {
                    return;
                }
            }
            _ => {}
        }
        if matches!(tag, "text" | "upload" | "sent") {
            let generation_index = if tag == "sent" { 2 } else { 3 };
            let current = self.auth == "Ready"
                && key == self.chat
                && extra[generation_index] == self.generation
                && n(&extra[generation_index + 1]) == self.topic_id();
            // The composer can outlive a pause. Acknowledge queue acceptance even
            // when timeline updates are suspended until the next visible frame.
            if current
                && tag == "sent"
                && ty(u) == "message"
                && n(&u["id"]) != 0
                && n(&u["chat_id"]) == key
                && ty(&u["sending_state"]) != "messageSendingStateFailed"
                && n(&extra[4]) != 0
                && n(&extra[5]) != 0
            {
                self.events.push(
                    json!({"event":"stickerSent","chat":key,"generation":extra[2],
                        "topic":extra[3],"reply":extra[4],"replyToken":extra[5],"origin":extra[6]}),
                );
            }
            if !self.foreground || !current {
                // An upload still belongs to TDLib after leaving the screen.
                // Keep its file until the terminal update, even when its reply is stale.
                if tag == "upload" {
                    if ty(u) == "message" && n(&u["id"]) != 0 {
                        self.own_upload(key, u, s(&extra[2]).into());
                    } else if ty(u) == "error" {
                        self.events.push(json!({"event":"cleanup","path":extra[2]}));
                    }
                }
                return;
            }
        }
        if tag == "adFile" {
            self.sponsored_file(u);
            return;
        }
        if tag == "stickerThumbFile" {
            let path = if self.foreground
                && extra[2].as_u64() == Some(self.generation)
                && self
                    .history
                    .rows
                    .get(&n(&extra[3]))
                    .and_then(|row| sticker_preview(row, n(&extra[5])))
                    .is_some_and(|preview| preview["format"] == extra[4])
                && ty(u) == "file"
                && n(&u["id"]) == n(&extra[5])
                && u["local"]["is_downloading_completed"] == true
                && n(&u["size"]) <= STICKER_LIMIT
            {
                s(&u["local"]["path"])
            } else {
                ""
            };
            self.events.push(
                json!({"event":"stickerThumb","token":extra[1],"path":path,"format":extra[4]}),
            );
            return;
        }
        if matches!(tag, "emojiThumbMeta" | "emojiThumbFile") {
            let mut cancelled =
                !self.foreground || self.auth != "Ready" || extra[4] != self.generation;
            if tag == "emojiThumbMeta" && extra[3] == "motion" {
                if let Some(position) = self.emoji_motion.iter().position(|&token| token == key) {
                    self.emoji_motion.swap_remove(position);
                } else {
                    cancelled = true;
                }
            }
            if cancelled || ty(u) == "error" {
                self.events.push(
                    json!({"event":"emojiThumb","token":extra[1],"emoji":extra[2],
                    "path":"","cancelled":cancelled}),
                );
                return;
            }
        }
        if ty(u) == "error" {
            if tag == "forwardCheck" {
                self.recipient_forward_allowed(n(&extra[3]), n(&extra[2]), &extra[5]);
            }
            if tag == "history" && extra[4] == true && self.history.rows.is_empty() {
                self.history_page(0);
            }
            if matches!(tag, "deleteChoices" | "deleteConfirm" | "deleteResult")
                && (!self.foreground
                    || key != self.generation as i64
                    || self.chat != n(&extra[if tag == "deleteResult" { 2 } else { 3 }]))
            {
                return;
            }
            if matches!(tag, "forwardCheck" | "forwardResult")
                && (!self.foreground
                    || key != self.generation as i64
                    || self.chat != n(&extra[if tag == "forwardCheck" { 4 } else { 2 }]))
            {
                return;
            }
            self.td_error(u, tag);
            return;
        }
        if tag == "folderEditor" && ty(u) == "chatFolder" {
            self.folder_editor(key, u.clone());
            return;
        }
        match tag {
            "emojiThumbMeta" => {
                let sticker = array(&u["stickers"])
                    .iter()
                    .find(|st| n(&st["full_type"]["custom_emoji_id"]) == n(&extra[2]));
                if let Some((file, format)) = sticker
                    .and_then(|st| emoji_asset(st, s(&extra[3])))
                    .filter(|(file, _)| self.preview_fits_viewer(*file, EMOJI_LIMIT))
                {
                    let repaint =
                        sticker.is_some_and(|st| st["full_type"]["needs_repainting"] == true);
                    let motion = extra[3] == "motion"
                        && matches!(format, "stickerFormatTgs" | "stickerFormatWebm");
                    self.send(json!({"@type":"downloadFile","file_id":file,"priority":1,"offset":0,"limit":EMOJI_LIMIT,"synchronous":true,
                        "@extra":["emojiThumbFile",extra[1],extra[2],format,extra[4],file,repaint,motion]}));
                } else {
                    self.events.push(
                        json!({"event":"emojiThumb","token":extra[1],"emoji":extra[2],"path":""}),
                    );
                }
            }
            "emojiThumbFile" => {
                let path = if ty(u) == "file"
                    && u["id"] == extra[5]
                    && u["local"]["is_downloading_completed"] == true
                    && n(&u["size"]).max(n(&u["expected_size"])) <= EMOJI_LIMIT
                {
                    s(&u["local"]["path"])
                } else {
                    ""
                };
                self.events.push(
                    json!({"event":"emojiThumb","token":extra[1],"emoji":extra[2],"path":path,"format":extra[3],"repaint":extra[6]==true}),
                );
            }
            "reactionPeople"
                if self.foreground
                    && ty(u) == "addedReactions"
                    && self
                        .history
                        .rows
                        .get(&n(&extra[2]))
                        .is_some_and(|row| row["canViewReactors"] == true) =>
            {
                let reactions: Vec<_> = array(&u["reactions"])
                    .iter()
                    .map(|r| {
                        let sender = &r["sender_id"];
                        let name = match ty(sender) {
                            "messageSenderChat" => self
                                .chats
                                .get(&n(&sender["chat_id"]))
                                .map(|c| s(&c["title"]))
                                .unwrap_or(tr!("Канал", "Channel")),
                            _ => self
                                .users
                                .get(&n(&sender["user_id"]))
                                .map(String::as_str)
                                .unwrap_or(tr!("Пользователь", "User")),
                        };
                        json!({"name":name,"type":r["type"]})
                    })
                    .collect();
                self.events.push(json!({"event":"reactionPeople","chat":self.chat,"message":extra[2],
                    "token":extra[3],"generation":self.generation,"items":reactions,"next":s(&u["next_offset"])}));
            }
            "reactionChoices"
                if self.foreground && self.history.rows.contains_key(&n(&extra[2])) =>
            {
                self.events.push(json!({"event":"reactionChoices","chat":self.chat,"message":extra[2],"token":extra[3],"generation":self.generation,"available":u}));
            }
            "sweep" if self.auth == "Ready" => {
                // Only old, unclaimed copies. Live sends are already rebound to their new IDs.
                self.recovering.retain(|path, stale| {
                    if *stale {
                        self.events.push(json!({"event":"cleanup","path":path}));
                    }
                    !*stale
                });
            }
            "me" => {
                self.me = n(&u["id"]);
                self.dirty_history |= self.me != 0 && self.chat == self.me;
                self.events
                    .push(json!({"event":"me","id":self.me,"name":user_name(u)}));
            }
            "storySelf" if n(&u["id"]) == self.me && self.me > 0 => {
                self.send(json!({"@type":"canPostStory","chat_id":self.me,"@extra":["canPost",self.generation,extra[2]]}));
            }
            "canPost" => match ty(u) {
                "canPostStoryResultOk" => self
                    .events
                    .push(json!({"event":"pickStory","owner":self.me,"token":extra[2]})),
                "canPostStoryResultPremiumNeeded" => self.error(tr!(
                    "Для публикации Telegram запрашивает Premium",
                    "Telegram requires Premium to publish"
                )),
                "canPostStoryResultLiveStoryIsActive" => self.error(tr!(
                    "Сначала завершите прямой эфир",
                    "End the live stream first"
                )),
                _ => self.error(tr!(
                    "Сейчас Telegram не разрешает публиковать новые истории",
                    "Telegram doesn't currently allow new Stories to be posted"
                )),
            },
            "posted" => {
                let id = n(&u["id"]);
                let path = s(&extra[2]).to_owned();
                if let Some(ok) = self.early_story_results.remove(&(key, id)) {
                    self.finish_story_post(key, path, ok);
                } else if u["is_being_posted"] == true && id > 0 {
                    self.story_uploads.insert((key, id), path);
                } else {
                    self.finish_story_post(key, path, id > 0);
                }
                self.clear_early_story_results(key);
            }
            "public" => {
                self.results = vec![n(&u["id"])];
                self.remember_chat(u);
            }
            "proxy" | "noProxy" => self
                .events
                .push(json!({"event":"proxy","active":tag=="proxy"})),
            "find" => {
                self.results = array(&u["chat_ids"]).iter().map(n).collect();
                for id in self.results.clone() {
                    if !self.chats.contains_key(&id) {
                        self.send(json!({"@type":"getChat","chat_id":id,"@extra":["lookup"]}));
                    }
                }
                self.dirty_list = true;
            }
            "lookup" => self.remember_chat(u),
            "secret" => {
                self.remember_chat(u);
                self.open(n(&u["id"]));
            }
            "history" => {
                let from = n(&extra[3]);
                let page = array(&u["messages"]);
                if extra[4] == true {
                    if !page.iter().any(|m| {
                        n(&m["id"]) == from
                            && n(&m["chat_id"]) == self.chat
                            && self.matches_topic(&m["topic_id"])
                            && !self.history.deleted.contains(&from)
                    }) {
                        self.error(tr!(
                            "Сообщение не найдено в истории",
                            "Message not found in history"
                        ));
                        if self.history.rows.is_empty() {
                            self.history_page(0);
                        }
                        return;
                    }
                    self.history.rows.clear();
                    self.chat_search.focus = from;
                }
                for m in page {
                    self.put_message(m, true);
                }
                self.history.trim(from != 0);
                if extra[4] == true {
                    let (_, _, last) = self.unread_snapshot();
                    let newest = self.history.rows.last_key_value().map_or(0, |(&id, _)| id);
                    self.history.newer = last == 0 || newest < last;
                    self.history.detached = self.history.newer;
                }
                self.history.older = page.iter().any(|m| from == 0 || n(&m["id"]) < from);
                self.history.deleted.clear();
                // TDLib often serves just the last cached message on first open.
                if from == 0 && !page.is_empty() && page.len() < 12 {
                    if let Some((&first, _)) = self.history.rows.first_key_value() {
                        self.history_page(first);
                    }
                }
            }
            "sent" | "text" | "upload" => {
                if tag == "upload" && !self.own_upload(key, u, s(&extra[2]).into()) {
                    return;
                }
                self.put_message(u, false);
            }
            "deleteChoices" | "deleteConfirm"
                if self.foreground
                    && key == self.generation as i64
                    && self.chat == n(&extra[3])
                    && self.history.rows.contains_key(&n(&extra[2])) =>
            {
                let local = u["can_be_deleted_only_for_self"] == true;
                let all = u["can_be_deleted_for_all_users"] == true;
                if tag == "deleteChoices" {
                    self.events.push(json!({"event":"deleteChoices","chat":self.chat,"generation":self.generation,"message":extra[2],"token":extra[4],"local":local,"all":all}));
                } else if (extra[4] == true && all) || (extra[4] == false && local) {
                    self.send(json!({"@type":"deleteMessages","chat_id":self.chat,"message_ids":[extra[2]],"revoke":extra[4],"@extra":["deleteResult",self.generation,self.chat]}));
                } else {
                    self.error(tr!(
                        "Удаление больше недоступно",
                        "Deletion is no longer available"
                    ));
                }
            }
            "copyCheck" if self.foreground && key == self.generation as i64 => {
                if let Some(row) = self.history.rows.get(&n(&extra[2])) {
                    if u["can_be_copied"] == true
                        && self.export_allowed()
                        && local_save_allowed(u)
                        && row["timed"] != true
                        && row["ephemeral"] != true
                        && row["spoiler"] != true
                    {
                        self.events.push(
                            json!({"event":"copied","chat":self.chat,"generation":self.generation,
                                "copyIds":[extra[2]],"text":row["text"]}),
                        );
                    } else {
                        self.error(tr!("Копирование запрещено", "Copying is prohibited"));
                    }
                }
            }
            "forwardCheck"
                if self.foreground
                    && key == self.generation as i64
                    && self.chat == n(&extra[4]) =>
            {
                let mid = n(&extra[2]);
                let target = n(&extra[3]);
                let allowed = self.history.rows.get(&mid).is_some_and(|row| {
                    row["timed"] != true && row["ephemeral"] != true && row["pending"] != true
                }) && self.export_allowed()
                    && !protected_message(u);
                if self.recipient_forward_allowed(target, mid, &extra[5])
                    && u["can_be_forwarded"] == true
                    && allowed
                {
                    self.send(
                        json!({"@type":"forwardMessages","chat_id":target,"from_chat_id":self.chat,
                        "message_ids":[mid],"send_copy":false,"remove_caption":false,
                        "@extra":["forwardResult",self.generation,self.chat]}),
                    );
                } else {
                    self.error(tr!(
                        "Пересылка этого сообщения недоступна",
                        "This message can't be forwarded"
                    ));
                }
            }
            "forwardResult"
                if self.foreground
                    && key == self.generation as i64
                    && self.chat == n(&extra[2]) =>
            {
                let ok = array(&u["messages"]).first().is_some_and(|m| !m.is_null());
                self.events
                    .push(json!({"event":"forwardResult","chat":self.chat,"ok":ok}));
            }
            "saveCheck" => {
                let mid = n(&extra[2]);
                let preview = extra[4].is_null() && self.can_preview_document(mid, &extra[3]);
                let save = local_save_allowed(u) && self.can_export_document(mid, &extra[3]);
                if ty(u) != "messageProperties" || (!preview && !save) {
                    self.error(tr!(
                        "Сохранение этого файла недоступно",
                        "Saving this file is unavailable"
                    ));
                } else if extra[4].is_null() {
                    let file = &self.history.rows[&mid]["media"];
                    let mut source = json!({"chat":self.chat,"message":mid,"file":file["file"],
                        "name":file["name"],"generation":self.generation,"topic":self.topic_id()});
                    if preview {
                        source["textFormat"] = file["textFormat"].clone();
                        source["canSave"] = json!(save);
                    }
                    self.download(file.clone(), source);
                } else {
                    self.events
                        .push(json!({"event":"export","ticket":extra[4]}));
                }
            }
            "story" => {
                let source = json!({"chat":u["poster_chat_id"],"story":u["id"],"caption":s(&u["caption"]["text"])});
                self.download(media(&u["content"]), source);
            }
            "download" => {
                let info = &extra[2];
                let src = &info["source"];
                if !self.foreground {
                    return;
                }
                let mid = n(&src["message"]);
                let row = self.history.rows.get(&mid);
                if info["kind"] == "document"
                    && (src["generation"] != self.generation
                        || n(&src["chat"]) != self.chat
                        || n(&src["topic"]) != self.topic_id()
                        || (src["canSave"] != false
                            && !self.can_export_document(mid, &info["file"]))
                        || (src["canSave"] == false
                            && !self.can_preview_document(mid, &info["file"]))
                        || !row.is_some_and(|r| {
                            r["media"]["name"] == src["name"]
                                && r["media"]["textFormat"] == src["textFormat"]
                        })
                        || ty(u) != "file"
                        || u["id"] != info["file"])
                {
                    self.events.push(json!({"event":"mediaCancelled"}));
                    return;
                }
                if !self.ordinary_source_allowed(src) {
                    self.events.push(json!({"event":"mediaCancelled"}));
                    return;
                }
                let max = n(&extra[3]);
                if ty(u) == "file"
                    && u["id"] == info["file"]
                    && u["local"]["is_downloading_completed"] == false
                    && self.download_limit < max
                    && n(&u["local"]["download_offset"]) == 0
                    && n(&u["local"]["downloaded_prefix_size"]) >= self.download_limit
                    && n(&u["size"]) <= max
                {
                    // The prefix is complete, but TDLib only learned the file's
                    // actual size during the download. Continue once, on tap only.
                    self.request_media_file(info, max, max);
                    return;
                }
                let mut source = src.clone();
                if mid != 0 && matches!(s(&info["kind"]), "photo" | "video") {
                    if ty(u) != "file"
                        || u["id"] != info["file"]
                        || !row.is_some_and(|r| {
                            r["media"]["file"] == info["file"] && r["media"]["kind"] == info["kind"]
                        })
                        || (!src["fromAlbum"].is_null()
                            && !self.album_move_allowed(src, mid, &info["file"]))
                    {
                        self.events.push(json!({"event":"mediaCancelled"}));
                        return;
                    }
                    source["file"] = info["file"].clone();
                    source["caption"] = row.map_or(V::Null, |r| {
                        if r["spoiler"] == true {
                            json!("")
                        } else {
                            r["text"].clone()
                        }
                    });
                }
                if matches!(s(&info["kind"]), "gif" | "gifVideo") {
                    let Some(row) = row.filter(|r| {
                        r["media"]["file"] == info["file"] && r["media"]["kind"] == info["kind"]
                    }) else {
                        self.events.push(json!({"event":"mediaCancelled"}));
                        return;
                    };
                    if ty(u) != "file"
                        || u["id"] != info["file"]
                        || n(&u["size"]) > 16 * 1024 * 1024
                    {
                        self.error(tr!("Не удалось загрузить GIF", "Couldn't load the GIF"));
                        return;
                    }
                    source["caption"] = json!(if row["spoiler"] == true {
                        ""
                    } else {
                        s(&row["text"])
                            .split_once('\n')
                            .map_or("", |(_, caption)| caption)
                    });
                }
                if u["local"]["is_downloading_completed"] == true
                    && !s(&u["local"]["path"]).is_empty()
                {
                    self.events.push(json!({"event":"media","kind":info["kind"],"path":u["local"]["path"],"source":source}));
                } else {
                    self.error(tr!(
                        "Загрузка не завершена или файл слишком большой",
                        "Download incomplete or file too large"
                    ));
                }
            }
            "stickerSets" | "emojiSets" => {
                let list: Vec<_> = array(&u["sets"])
                    .iter()
                    .map(|set| json!({"id":set["id"],"title":s(&set["title"])}))
                    .collect();
                self.events.push(
                    json!({"event":tag,"items":list,"chat":self.chat,"generation":self.generation}),
                );
            }
            "stickers" | "stickerSet" | "emojiSet" => {
                let list:Vec<_>=array(&u["stickers"]).iter().map(|st|
                    json!({"file":n(&st["sticker"]["id"]),"width":st["width"],"height":st["height"],
                        "emoji":s(&st["emoji"]),"customId":st["full_type"]["custom_emoji_id"],"animated":ty(&st["format"])=="stickerFormatTgs"})).collect();
                self.events
                    .push(json!({"event":if tag=="emojiSet" {"emojiSet"} else {"stickers"},"items":list,"chat":self.chat,"generation":self.generation}));
            }
            "openCustomEmoji" => {
                if !self.foreground || !self.ordinary_media_allowed(n(&extra[2])) {
                    return;
                }
                let sticker = array(&u["stickers"])
                    .iter()
                    .find(|st| n(&st["full_type"]["custom_emoji_id"]) == n(&extra[3]));
                if let Some(st) = sticker {
                    let kind = match ty(&st["format"]) {
                        "stickerFormatWebp" => "webp",
                        "stickerFormatTgs" => "tgs",
                        "stickerFormatWebm" => "webm",
                        _ => "",
                    };
                    self.cancel_media();
                    self.download(
                        file_info(kind, &st["sticker"]),
                        json!({"chat":self.chat,"message":extra[2]}),
                    );
                } else {
                    self.error(tr!("Эмодзи недоступен", "Emoji unavailable"));
                }
            }
            "ads" => self.sponsored_messages(u),
            _ => {}
        }
    }
    pub fn update(&mut self, u: &V) {
        let kind = ty(u);
        self.paid_update(u);
        self.wallet_update(u);
        self.group_update(u);
        self.bot_mini_update(u);
        self.picture_update(u);
        self.reply_keyboard_update(u);
        self.bot_inline_update(u);
        self.update_quick_actions(u);
        self.comment_update(u);
        self.saved_update(u);
        self.own_profile_update(u);
        self.privacy_update(u);
        if matches!(
            kind,
            "updateMessageSendSucceeded" | "updateMessageSendFailed"
        ) {
            self.schedule_result(u);
            let chat = n(&u["message"]["chat_id"]);
            let old = n(&u["old_message_id"]);
            if self.auth == "Ready" && chat != 0 && old != 0 && ty(&u["message"]) == "message" {
                self.events
                    .push(json!({"event":"roomDelivery","chat":chat,"pendingId":old,
                    "ok":kind == "updateMessageSendSucceeded"}));
            }
        }
        if matches!(
            kind,
            "updateNewMessage" | "updateMessageSendSucceeded" | "updateMessageSendFailed"
        ) && !u["message"]["scheduling_state"].is_null()
        {
            // After a restart a pending upload can already belong to TDLib's scheduled queue.
            let m = &u["message"];
            if kind == "updateNewMessage" {
                if ty(&m["sending_state"]) == "messageSendingStatePending" {
                    self.restore_upload(m, false);
                }
            } else {
                self.done_upload(n(&m["chat_id"]), n(&u["old_message_id"]));
            }
            return;
        }
        let id = n(&u["chat_id"]);
        self.secret_media_update(u);
        if matches!(
            kind,
            "updateDeleteMessages"
                | "updateMessageContent"
                | "updateMessageEphemeralContent"
                | "updateChatHasProtectedContent"
        ) {
            self.music_update(u);
        }
        if s(&u["@extra"]).starts_with("rustics-call-")
            || matches!(kind, "updateCall" | "updateNewCallSignalingData")
        {
            let mut value = u.clone();
            if kind == "updateCall" {
                let uid = n(&u["call"]["user_id"]);
                if let Some(name) = self.users.get(&uid) {
                    value["caller"] = json!(name);
                }
            }
            self.events.push(json!({"event":"call","value":value}));
            return;
        }
        if !u["@extra"].is_null() {
            self.handle_response(u);
            return;
        }
        if kind == "updateMessageEdited"
            && id == self.chat
            && self
                .chats
                .get(&id)
                .is_some_and(|c| n(&c["replyMarkupMessage"]) == n(&u["message_id"]))
        {
            self.refresh_reply_keyboard();
        }
        match kind {
            "error" => self.td_error(u, ""),
            "updateUnreadChatCount" => {
                if let Some(id) = chat_list_key(&u["chat_list"]) {
                    let count = n(&u["unread_count"]).max(0);
                    if self.folder_counts.insert(id, count) != Some(count) {
                        self.dirty_list = true;
                    }
                }
            }
            "updateChatFolders" => {
                self.folders = u["chat_folders"].clone();
                self.folder_main_position = n(&u["main_chat_list_position"]).max(0) as usize;
                if self.folder_id > 0
                    && !array(&self.folders)
                        .iter()
                        .any(|f| n(&f["id"]) == self.folder_id)
                {
                    self.folder_id = 0;
                    self.list_generation += 1;
                    self.loading_list = false;
                    self.list_end = false;
                    self.load_list();
                }
                self.dirty_list = true;
            }
            "updateAuthorizationState" => self.authorize(&u["authorization_state"]),
            "updateNotificationGroup"
                if self.alerts
                    && !self.foreground
                    && matches!(
                        ty(&u["type"]),
                        "notificationGroupTypeMessages"
                            | "notificationGroupTypeMentions"
                            | "notificationGroupTypeSecretChat"
                    ) =>
            {
                let mut added = false;
                let mut audible_ids = Vec::new();
                let sound = n(&u["notification_sound_id"]) != 0;
                let mut ids = Vec::new();
                for item in array(&u["added_notifications"]) {
                    if matches!(
                        ty(&item["type"]),
                        "notificationTypeNewMessage" | "notificationTypeNewSecretChat"
                    ) {
                        added = true;
                        if let Some(id) = item["id"].as_i64().and_then(|id| i32::try_from(id).ok())
                        {
                            ids.push(id);
                            if sound && item["is_silent"] != true {
                                audible_ids.push(id);
                            }
                        }
                    }
                }
                let mut alert = json!({"event":"alert","group":n(&u["notification_group_id"]),
                    "count":n(&u["total_count"]),"added":added,"ids":ids,
                    "silent":audible_ids.is_empty(),"audibleIds":audible_ids});
                self.quick_target(u, &mut alert);
                self.events.push(alert);
            }
            "updateConnectionState" => {
                self.forum_connection(ty(&u["state"]));
                let was_online = self.connection_available();
                self.diagnostics_connection(ty(&u["state"]));
                if !was_online && self.connection_available() {
                    self.composer_reconnected();
                    self.retry_mini_menu();
                }
                self.sticker_catalog_connection(ty(&u["state"]));
                self.events
                    .push(json!({"event":"connection","state":ty(&u["state"])}));
            }
            "updateUser" => {
                let user = &u["user"];
                if self.users.len() >= 1024 {
                    self.users.clear();
                }
                self.users.insert(n(&user["id"]), user_name(user));
                self.remember_user_kind(user);
            }
            "updateSecretChat" => {
                let chat = &u["secret_chat"];
                self.secret.insert(
                    n(&chat["id"]),
                    (
                        ty(&chat["state"]).to_owned(),
                        s(&chat["key_hash"]).to_owned(),
                    ),
                );
                self.dirty_history |= self.chat != 0;
            }
            "updateNewChat" => self.remember_chat(&u["chat"]),
            "updateChatReplyMarkup" => {
                if self
                    .reply_hidden
                    .get(&id)
                    .is_some_and(|hidden| *hidden != n(&u["reply_markup_message"]["id"]))
                {
                    self.reply_hidden.remove(&id);
                }
                if let Some(chat) = self.chats.get_mut(&id) {
                    chat["replyMarkupMessage"] = json!(n(&u["reply_markup_message"]["id"]));
                }
                if self.chat == id {
                    self.refresh_reply_keyboard();
                }
            }
            "updateChatPosition"
            | "updateChatLastMessage"
            | "updateChatReadInbox"
            | "updateChatReadOutbox"
            | "updateChatTitle"
            | "updateChatPhoto"
            | "updateChatDraftMessage"
            | "updateChatMessageAutoDeleteTime"
            | "updateChatHasProtectedContent"
            | "updateChatPermissions" => {
                if kind == "updateChatPermissions" {
                    self.recipients.update_permissions(id, &u["permissions"]);
                    self.update_forum_permissions(id, &u["permissions"]);
                }
                if let Some(c) = self.chats.get_mut(&id) {
                    match kind {
                        "updateChatPosition" => {
                            let position = &u["position"];
                            let mut positions = array(&c["positions"]).to_vec();
                            positions.retain(|p| p["list"] != position["list"]);
                            if n(&position["order"]) != 0 {
                                positions.push(position.clone());
                            }
                            c["positions"] = json!(positions);
                            c["order"] = json!(main_order(&c["positions"]));
                        }
                        "updateChatLastMessage" => {
                            c["positions"] = u["positions"].clone();
                            c["order"] = json!(main_order(&u["positions"]));
                            c["date"] = json!(n(&u["last_message"]["date"]));
                            c["last"] = json!(n(&u["last_message"]["id"]));
                            c["lastProtected"] = json!(u["last_message"]["can_be_saved"] == false);
                            if n(&c["secret"]) == 0 {
                                c["text"] = json!(preview(&u["last_message"]));
                                Self::remember_preview(
                                    &mut self.alternate_previews,
                                    id,
                                    c,
                                    &u["last_message"],
                                );
                            }
                        }
                        "updateChatReadInbox" => {
                            c["unread"] = u["unread_count"].clone();
                            c["readInbox"] = u["last_read_inbox_message_id"].clone();
                        }
                        "updateChatReadOutbox" => {
                            c["outbox"] = u["last_read_outbox_message_id"].clone()
                        }
                        "updateChatPhoto" => {
                            c["avatar"] = json!(s(&u["photo"]["minithumbnail"]["data"]));
                            c["avatarFile"] = json!(n(&u["photo"]["small"]["id"]));
                        }
                        "updateChatTitle" => c["title"] = json!(clip(s(&u["title"]), 128)),
                        "updateChatMessageAutoDeleteTime" => {
                            c["timer"] = json!(n(&u["message_auto_delete_time"]))
                        }
                        "updateChatDraftMessage" => {
                            c["positions"] = u["positions"].clone();
                            c["order"] = json!(main_order(&u["positions"]));
                        }
                        "updateChatHasProtectedContent" => {
                            c["protected"] = json!(u["has_protected_content"] == true);
                        }
                        "updateChatPermissions" => {
                            c["deniedMedia"] = denied_media(&u["permissions"]);
                            c["mediaOnly"] = media_only_permissions(c, &u["permissions"]);
                            c["write"] = json!(
                                u["permissions"]["can_send_basic_messages"] == true
                                    && c["channel"] != true
                            )
                        }
                        _ => return,
                    }
                    self.dirty_list = true;
                    self.dirty_history |= self.chat == id
                        && matches!(
                            kind,
                            "updateChatTitle"
                                | "updateChatReadOutbox"
                                | "updateChatPhoto"
                                | "updateChatHasProtectedContent"
                                | "updateChatPermissions"
                                | "updateChatMessageAutoDeleteTime"
                        );
                } else if kind == "updateChatPosition" && n(&u["position"]["order"]) > 0 {
                    self.send(json!({"@type":"getChat","chat_id":id,"@extra":["lookup"]}));
                }
                if kind == "updateChatReadInbox" && id == self.chat && self.topic_id() == 0 {
                    self.history.read = self.history.read.max(n(&u["last_read_inbox_message_id"]));
                    self.dirty_history = true;
                }
            }
            "updateForumTopic" | "updateForumTopicInfo" => self.update_forum(u),
            "updateSupergroup" => {
                self.composer_group(&u["supergroup"]);
                self.community_role_update(&u["supergroup"]);
                self.update_forum_member(&u["supergroup"]);
            }
            "updateBasicGroup" => {
                self.composer_group(&u["basic_group"]);
                self.community_role_update(&u["basic_group"]);
            }
            "updateSupergroupFullInfo" => {
                self.composer_boost(n(&u["supergroup_id"]), &u["supergroup_full_info"]);
            }
            "updateChatAction"
                if self.chat == id
                    && !self.checking_forum
                    && self.matches_topic(&u["topic_id"]) =>
            {
                self.events.push(json!({"event":"typing","chat":id,"active":ty(&u["action"])=="chatActionTyping"}));
            }
            "updateFile" => {
                self.transfers.progress(&u["file"]);
                self.album_progress(&u["file"]);
                if !self.recovering.is_empty() && u["file"]["remote"]["is_uploading_active"] == true
                {
                    if let Some(stale) = self.recovering.get_mut(s(&u["file"]["local"]["path"])) {
                        *stale = false;
                    }
                }
            }
            "updateStory" if u["story"]["is_being_posted"] == true => {
                self.restore_upload(&u["story"], true)
            }
            "updateStoryPostSucceeded" | "updateStoryPostFailed" | "updateStoryDeleted" => {
                let ok = kind == "updateStoryPostSucceeded";
                // TDLib reports a cancelled post as a deletion of its temporary ID.
                let (owner, old) = if kind == "updateStoryDeleted" {
                    (n(&u["story_poster_chat_id"]), n(&u["story_id"]))
                } else {
                    let id = if ok {
                        n(&u["old_story_id"])
                    } else {
                        n(&u["story"]["id"])
                    };
                    (n(&u["story"]["poster_chat_id"]), id)
                };
                if let Some(path) = self.story_uploads.remove(&(owner, old)) {
                    self.finish_story_post(owner, path, ok);
                } else if old > 0
                    && self.early_story_results.len() < 128
                    && self
                        .story_requests
                        .values()
                        .any(|&pending| pending == owner)
                {
                    // Updates may arrive before the response identifies the temporary story.
                    self.early_story_results.entry((owner, old)).or_insert(ok);
                }
            }
            "updateChatActiveStories" => {
                let st = &u["active_stories"];
                let who = n(&st["chat_id"]);
                if ty(&st["list"]) == "storyListMain" && !array(&st["stories"]).is_empty() {
                    if self.stories.len() < 128 || self.stories.contains_key(&who) {
                        self.stories.insert(who, st.clone());
                    }
                } else {
                    self.stories.remove(&who);
                }
                self.dirty_stories = true;
            }
            "updateNewMessage" => {
                let m = &u["message"];
                self.forum_message(m);
                if ty(&m["sending_state"]) == "messageSendingStatePending" {
                    self.restore_upload(m, false);
                }
                self.put_message(m, false);
            }
            "updateMessageSendSucceeded" | "updateMessageSendFailed" => {
                let m = &u["message"];
                if kind == "updateMessageSendSucceeded" {
                    self.forum_message(m);
                }
                let old = n(&u["old_message_id"]);
                self.transfer_finished(m, old, kind == "updateMessageSendSucceeded");
                self.done_upload(n(&m["chat_id"]), old);
                if n(&m["chat_id"]) == self.chat {
                    self.history.remove(old);
                    self.put_message(m, false);
                }
                if kind == "updateMessageSendFailed"
                    && self.foreground
                    && n(&m["chat_id"]) == self.chat
                    && self.matches_topic(&m["topic_id"])
                {
                    self.error(tr!(
                        "Не удалось отправить сообщение",
                        "Couldn't send message"
                    ));
                }
            }
            "updateMessageIsPinned" if id == self.chat => {
                if u["is_pinned"] == false {
                    self.remove_pins(std::slice::from_ref(&u["message_id"]));
                } else if u["is_pinned"] == true {
                    self.note_new_pin(n(&u["message_id"]));
                }
                if let Some(row) = self.history.rows.get_mut(&n(&u["message_id"])) {
                    row["pinned"] = json!(u["is_pinned"] == true);
                    self.dirty_history = true;
                }
            }
            "updateMessageInteractionInfo" if id == self.chat => {
                if let Some(row) = self.history.rows.get_mut(&n(&u["message_id"])) {
                    row["reactions"] = u["interaction_info"]["reactions"]["reactions"].clone();
                    self.quick_reactions.observe(n(&u["message_id"]), row);
                    row["canViewReactors"] = json!(
                        u["interaction_info"]["reactions"]["can_get_added_reactions"] == true
                    );
                    self.dirty_history = true;
                }
            }
            "updateMessageEphemeralContent"
                if id == self.chat && !u["ephemeral_content"].is_null() =>
            {
                if let Some(row) = self.history.rows.get_mut(&n(&u["message_id"])) {
                    row["ephemeral"] = json!(true);
                    content(row, &V::Null);
                    self.dirty_history = true;
                }
            }
            "updateMessageContent" | "updateMessageEdited" if id == self.chat => {
                if let Some(row) = self.history.rows.get_mut(&n(&u["message_id"])) {
                    if kind == "updateMessageContent" {
                        content(row, &u["new_content"]);
                    } else {
                        row["edited"] = json!(true);
                        row["inlineKeyboard"] = inline_keyboard(&u["reply_markup"]);
                    }
                    bot_inline::restrict_switch(row);
                    self.dirty_history = true;
                }
            }
            "updateDeleteMessages" if u["from_cache"] != true => {
                let ids = array(&u["message_ids"]);
                if u["is_permanent"] == true {
                    for msg in ids {
                        self.transfer_deleted(id, n(msg));
                        self.done_upload(id, n(msg));
                    }
                }
                if id == self.chat {
                    if let Some(chat) = self.chats.get_mut(&id) {
                        let keyboard = n(&chat["replyMarkupMessage"]);
                        if keyboard != 0 && ids.iter().any(|v| n(v) == keyboard) {
                            chat["replyMarkupMessage"] = json!(0);
                            self.refresh_reply_keyboard();
                        }
                    }
                    self.remove_pins(ids);
                    for msg in ids {
                        self.history.remove(n(msg));
                    }
                    self.dirty_history = true;
                }
            }
            _ => {}
        }
        if id == self.chat
            && self.chat != 0
            && matches!(
                kind,
                "updateDeleteMessages"
                    | "updateMessageContent"
                    | "updateMessageEphemeralContent"
                    | "updateChatHasProtectedContent"
                    | "updateChatMessageAutoDeleteTime"
            )
        {
            self.prefetch();
        }
    }

    pub fn flush(&mut self) -> Vec<V> {
        self.expire_transfers(false);
        self.guard_secret_media();
        self.expire_share();
        self.expire_quick_reactions();
        self.expire_paid_reaction();
        self.guard_wallet();
        self.guard_group_call();
        self.guard_clipboard();
        self.guard_bot_login();
        self.guard_bot_inline();
        self.guard_bot_mini();
        self.guard_quick_actions();
        if self.idle_requested
            && !self.foreground
            && !self.network_paused
            && !self.picture_active()
            && !self.music.busy()
            && !self.quick.busy()
            && !self.transfer_downloading(None)
            && !self.transfers.has_pending_retry()
            && self.uploads.is_empty()
            && !self.albums.waiting()
            && !self.scheduling_upload()
            && self.story_requests.is_empty()
            && self.story_uploads.is_empty()
            && !self.closed
        {
            self.network_paused = true;
            self.send(json!({"@type":"setNetworkType","type":{"@type":"networkTypeNone"},"@extra":["quiet"]}));
        }
        // Keep dirty flags for the next visible frame. Service events still go straight to JNI.
        if !self.foreground {
            return std::mem::take(&mut self.events);
        }
        self.flush_comments();
        self.flush_forum();
        self.flush_pins();
        self.flush_chat_pane();
        if self.dirty_list && self.chat == 0 && self.auth == "Ready" {
            let mut list: Vec<&V>;
            if self.query.is_empty() {
                list = self.folder_chats();
                list.truncate(CHAT_LIMIT);
            } else {
                list = self
                    .results
                    .iter()
                    .filter_map(|id| self.chats.get(id))
                    .collect();
            }
            self.events.push(json!({"event":"chats","items":list,"query":self.query,
                "folders":self.folders,"folder":self.folder_id,"mainPosition":self.folder_main_position,"folderCounts":self.folder_counts,
                "more":!self.list_end && !self.loading_list && self.query.is_empty() && list.len()<CHAT_LIMIT,
                "loading":self.loading_list}));
            self.dirty_list = false;
        }
        if self.dirty_stories {
            let mut list: Vec<_> = self.stories.values().collect();
            list.sort_unstable_by_key(|v| std::cmp::Reverse(n(&v["order"])));
            let mut items = Vec::new();
            for st in list {
                let id = n(&st["chat_id"]);
                let name = self.chats.get(&id).map_or_else(
                    || {
                        self.users
                            .get(&id)
                            .map_or(tr!("История", "Story"), String::as_str)
                    },
                    |c| s(&c["title"]),
                );
                for info in array(&st["stories"]) {
                    let sid = n(&info["story_id"]);
                    items.push(json!({"id":id,"title":name,"story":sid,"date":info["date"],"unread":sid>n(&st["max_read_story_id"])}));
                }
            }
            self.events.push(json!({"event":"stories","items":items}));
            self.dirty_stories = false;
        }
        if self.dirty_history
            && self.chat != 0
            && !self.checking_forum
            && (self.forum.is_none() || self.topic_id() != 0)
        {
            // Opening a forum or updating its topic list doesn't need full group info.
            self.check_composer_boost();
            if let Some(chat) = self.composer_chat() {
                let mut chat = chat.into_owned();
                if self.has_mini_menu() {
                    chat["botMiniMenu"] = json!(true);
                }
                if self.me != 0 && n(&chat["user"]) == self.me {
                    chat["saved"] = json!(true);
                }
                if let Some(topic) = self.topic_snapshot() {
                    chat["inlineChatTitle"] = chat["title"].clone();
                    chat["title"] = topic["title"].clone();
                    chat["outbox"] = topic["outbox"].clone();
                    chat["readInbox"] = topic["read"].clone();
                    chat["unread"] = topic["unread"].clone();
                    chat["last"] = topic["last"].clone();
                    if self.topic_read_only(topic) {
                        chat["write"] = json!(false);
                        chat["mediaOnly"] = V::Null;
                    }
                }
                let rows = self.timeline();
                let unread = self.history.unread_focus;
                let focus = if unread > 0 {
                    unread
                } else {
                    self.chat_search.focus
                };
                let (state, fingerprint) = self
                    .secret
                    .get(&n(&chat["secret"]))
                    .map(|(state, hash)| (state.as_str(), hash.as_str()))
                    .unwrap_or_default();
                self.events.push(
                    json!({"event":"history","chat":chat,"secretState":state,"keyHash":fingerprint,
                    "items":rows,"older":self.history.older,"newer":self.history.newer,"loading":self.history.loading,
                    "detached":self.history.detached,"generation":self.generation,"topic":self.topic_id(),
                    "page":self.history.page,"focus":focus,"unreadFocus":unread>0,
                    "replyKeyboard":self.reply_keyboard_snapshot()}),
                );
            }
            self.chat_search.focus = 0;
            self.history.unread_focus = 0;
            self.dirty_history = false;
        }
        std::mem::take(&mut self.events)
    }
}
