use crate::model::*;
use serde_json::{json, Value as V};
use std::collections::HashMap;
pub(crate) mod albums;
mod auto_download;
mod bot_inline;
mod cache;
pub(crate) mod cards;
mod chat_alerts;
mod chat_pane;
#[cfg(test)]
mod chat_pane_tests;
mod chat_pins;
mod chat_search;
mod comments;
mod community;
#[cfg(test)]
mod community_tests;
mod composer;
mod devices;
mod diagnostics;
#[cfg(test)]
mod diagnostics_tests;
mod forum;
mod global_search;
mod group_call;
mod inline;
mod markdown;
mod message_links;
mod message_pins;
mod music;
mod own_profile;
mod paid_reaction;
mod picture;
pub(crate) mod polls;
mod privacy;
mod profile;
mod proxy_list;
mod quick_actions;
mod quick_reaction;
mod recipients;
mod reply_keyboard;
mod saved;
mod schedule;
mod scheduled_list;
mod secret_media;
mod selection;
mod shared_document;
mod shared_media;
mod sign_in;
mod sponsored;
mod sticker_catalog;
#[cfg(test)]
mod sticker_catalog_tests;
#[cfg(test)]
mod story_video_tests;
#[cfg(test)]
mod tests;
mod transfers;
mod unread;
mod updates;
mod wallet;

const EMOJI_LIMIT: i64 = 128 * 1024;
const STICKER_LIMIT: i64 = 256 * 1024;
const VIEWER_PRIORITY: i64 = 24;

// Changing offset/limit ends an earlier synchronous downloadFile for the same
// file. Small sticker originals can also be requested as reaction emoji.
fn sticker_download_limit(info: &V, file: i64, default: i64) -> i64 {
    if info["file"] != file || !matches!(s(&info["kind"]), "tgs" | "webm" | "webp") {
        return default;
    }
    // Unknown sizes must use the same initial window as a bounded preview.
    // Only an explicit viewer can continue if this estimate was too small.
    let size = n(&info["size"]);
    if size <= EMOJI_LIMIT {
        EMOJI_LIMIT
    } else if size <= STICKER_LIMIT {
        STICKER_LIMIT
    } else {
        default
    }
}

fn media_limit(kind: &str) -> i64 {
    (match kind {
        "tgs" => 2,
        "photo" | "webp" | "gif" | "gifVideo" => 16,
        "voice" => 24,
        "webm" => 2,
        "document" => 32,
        _ => 64,
    }) * 1024
        * 1024
}

#[derive(Default)]
pub struct Engine {
    pub requests: Vec<V>,
    pub events: Vec<V>,
    pub closed: bool,
    auth: String,
    sign_in: sign_in::SignIn,
    params: V,
    foreground: bool,
    lightweight: bool,
    stories_off: bool,
    alerts: bool,
    quick: quick_actions::QuickActions,
    // TDLib has separate subscriptions for Simple Push and Web Push.
    pending_push: [Option<V>; 2],
    inbox_started: bool,
    network_paused: bool,
    idle_requested: bool,
    chats: HashMap<i64, V>,
    alternate_previews: HashMap<i64, String>,
    users: HashMap<i64, String>,
    bots: HashMap<i64, bool>,
    secret: HashMap<i64, (String, String)>,
    stories: HashMap<i64, V>,
    me: i64,
    story_uploads: HashMap<(i64, i64), String>,
    story_requests: HashMap<String, i64>,
    early_story_results: HashMap<(i64, i64), bool>,
    // TDLib can assign a different temporary ID after replaying its durable queue.
    // Match only paths staged and marked for this account before the process stopped.
    recovering: HashMap<String, bool>,
    chat: i64,
    composer: composer::ComposerAccess,
    forum: Option<forum::Forum>,
    forum_online: bool,
    global_search: global_search::GlobalSearch,
    saved: saved::Saved,
    message_links: message_links::MessageLinks,
    checking_forum: bool,
    inline_pending: Option<inline::Pending>,
    inline_copy_pending: Option<inline::Pending>,
    bot_login: Option<inline::Login>,
    bot_inline: Option<bot_inline::Session>,
    bot_inline_serial: u64,
    inline_serial: u64,
    reply_keyboard: Option<reply_keyboard::ReplyKeyboard>,
    reply_serial: u64,
    keyboard_send_serial: u64,
    keyboard_sends: HashMap<(i64, i64), reply_keyboard::Delivery>,
    bot_share: Option<reply_keyboard::BotShare>,
    bot_share_serial: u64,
    bot_mini: reply_keyboard::MiniState,
    pending_schedules: HashMap<schedule::ScheduleKey, schedule::PendingSchedule>,
    scheduled_view: scheduled_list::ScheduledView,
    reply_hidden: HashMap<i64, i64>,
    comments: Option<comments::Thread>,
    community: community::Community,
    community_serial: u64,
    history: History,
    chat_alerts: chat_alerts::ChatAlerts,
    chat_search: chat_search::ChatSearch,
    last_attachment: u64,
    attachment_sends: std::collections::HashSet<u64>,
    emoji_motion: Vec<i64>,
    // TDLib cancels downloads by file, even if several previews requested it.
    // Explicit viewer downloads are already tracked separately by self.download.
    file_consumers: Vec<(i64, V)>,
    polls: polls::Polls,
    quick_reactions: quick_reaction::QuickReactions,
    paid_reactions: paid_reaction::PaidReactions,
    wallet: wallet::Wallet,
    group_calls: group_call::GroupCalls,
    pin_serial: u64,
    pending_pins: HashMap<(i64, bool), u64>,
    selection: Option<selection::Selection>,
    sticker_catalog: sticker_catalog::Catalog,
    selection_serial: u64,
    last_selection_token: i64,
    recipients: recipients::Recipients,
    recipient_forward_serial: u64,
    shares: shared_document::Shares,
    shared_media: shared_media::SharedMedia,
    ads: Vec<V>,
    ad_interval: usize,
    dirty_list: bool,
    chat_pane_token: Option<i64>,
    dirty_history: bool,
    dirty_stories: bool,
    list_end: bool,
    loading_list: bool,
    folder_id: i64,
    folders: V,
    folder_main_position: usize,
    folder_counts: HashMap<i64, i64>,
    list_generation: u64,
    query: String,
    public_search: bool,
    results: Vec<i64>,
    generation: u64,
    download: i64,
    download_limit: i64,
    media_token: u64,
    secret_view: Option<secret_media::Viewer>,
    music: music::Music,
    picture: picture::Picture,
    cache: cache::Cache,
    auto: auto_download::AutoDownload,
    uploads: HashMap<(i64, i64), String>,
    transfers: transfers::Transfers,
    albums: albums::Albums,
    diagnostics: diagnostics::Diagnostics,
    own_profile: own_profile::OwnProfile,
    privacy: privacy::Privacy,
    devices: devices::Devices,
    proxies: proxy_list::ProxyList,
}

pub(crate) fn tdlib_parameters(c: &V) -> V {
    let dir = s(&c["dir"]);
    json!({"@type":"setTdlibParameters", "database_directory":format!("{dir}/db"),
            "files_directory":format!("{dir}/files"), "database_encryption_key":c["key"],
            "use_file_database":true,"use_chat_info_database":true,"use_message_database":true,
            "use_secret_chats":true,"api_id":c["api"],"api_hash":c["hash"],
            "system_language_code":c["lang"],"device_model":c["model"],
            "system_version":c["system"],"application_version":env!("CARGO_PKG_VERSION"),"@extra":["init"]})
}

impl Engine {
    pub(crate) fn allows_secondary(&self) -> bool {
        self.auth == "Ready" && self.alerts && !self.lightweight && !self.closed
    }

    pub fn new(c: &V) -> Self {
        crate::language::set(s(&c["uiLanguage"]));
        let params = tdlib_parameters(c);
        let mut engine = Self {
            params,
            foreground: c["background"] != true,
            lightweight: c["lightweight"] == true,
            stories_off: c["storiesOff"] == true,
            alerts: c["alerts"] == true,
            quick: quick_actions::QuickActions::new(c["actions"] == true),
            recovering: array(&c["pending"])
                .iter()
                .filter_map(|row| {
                    let path = s(&row["path"]);
                    (!path.is_empty()).then(|| (path.to_owned(), row["stale"] == true))
                })
                .collect(),
            ..Default::default()
        };
        engine.send(json!({"@type":"getOption","name":"version"}));
        engine
    }

    fn send(&mut self, mut req: V) {
        if ty(&req) == "downloadFile" && req["@extra"][0] != "autoFile" {
            self.auto.take_over(n(&req["file_id"]));
        }
        if ty(&req) == "downloadFile"
            && req["synchronous"] == true
            && !matches!(s(&req["@extra"][0]), "download" | "secretMedia")
        {
            let file = n(&req["file_id"]);
            if self.download == file {
                // A background preview must not lower an open viewer's priority.
                req["priority"] = json!(VIEWER_PRIORITY);
            }
            self.file_consumers.push((file, req["@extra"].clone()));
        }
        self.requests.push(req);
    }

    fn cancel_unused_download(&mut self, file: i64) {
        if self.download != file && !self.file_consumers.iter().any(|(id, _)| *id == file) {
            self.send(json!({"@type":"cancelDownloadFile","file_id":file,
                "only_if_pending":false,"@extra":["quiet"]}));
        }
    }

    fn cancel_emoji_motion(&mut self, token: Option<i64>) {
        self.emoji_motion
            .retain(|&t| token.is_some_and(|id| t != id));
        while let Some(index) = self.file_consumers.iter().position(|(_, extra)| {
            extra[0] == "emojiThumbFile"
                && extra[7] == true
                && token.is_none_or(|id| n(&extra[1]) == id)
        }) {
            let (file, extra) = self.file_consumers.swap_remove(index);
            self.cancel_unused_download(file);
            self.events.push(
                json!({"event":"emojiThumb","token":extra[1],"emoji":extra[2],
                "path":"","cancelled":true}),
            );
        }
    }
    fn folder_editor(&mut self, id: i64, folder: V) {
        self.events
            .push(json!({"event":"folderEditor","id":id,"folder":folder}));
    }
    fn error(&mut self, msg: &str) {
        self.events.push(json!({"event":"error","text":msg}));
    }
    fn online(&mut self) {
        self.send(json!({"@type":"setOption","name":"online","value":{
            "@type":"optionValueBoolean","value":self.foreground},"@extra":["quiet"]}));
    }
    fn configure_alerts(&mut self) {
        let count = if self.alerts { 8 } else { 0 };
        self.send(
            json!({"@type":"setOption","name":"notification_group_count_max",
            "value":{"@type":"optionValueInteger","value":count},"@extra":["quiet"]}),
        );
    }
    fn clear_transient_views(&mut self) {
        self.clear_quick_actions();
        self.forget_forum_account();
        self.selection = None;
        self.clear_panels();
    }
    fn clear_message_actions(&mut self) {
        self.dismiss_secret_media();
        self.clear_auto_visible();
        self.attachment_sends.clear();
        self.polls.clear();
        self.quick_reactions.clear();
        self.clear_paid_reaction();
        self.pending_pins.clear();
    }
    fn clear_panels(&mut self) {
        self.clear_wallet();
        self.clear_chat_alerts();
        self.clear_message_links();
        self.clear_saved();
        self.clear_own_profile();
        self.clear_privacy();
        self.clear_devices();
        self.clear_sticker_catalog();
        self.close_cache();
        self.reset_auto_profile();
        self.community = Default::default();
        self.clear_message_actions();
        self.global_reset();
        self.cancel_share();
        self.clear_chat_search();
        self.clear_shared_media();
        self.scheduled_view = Default::default();
        self.recipients = Default::default();
    }
    fn authorize(&mut self, a: &V) {
        if ty(a).strip_prefix("authorizationState") != Some(self.auth.as_str()) {
            self.clear_wallet();
            self.clear_own_profile();
            self.clear_privacy();
            self.clear_devices();
            self.close_proxies();
            self.diagnostics_invalidate();
        }
        if self.auth == "Ready" && ty(a) != "authorizationStateReady" {
            self.keyboard_sends.clear();
            self.expire_transfers(true);
            self.pending_push = Default::default();
            self.me = 0;
            self.stop_music();
            self.leave();
            self.clear_transient_views();
        }
        self.auth = ty(a)
            .strip_prefix("authorizationState")
            .unwrap_or_default()
            .into();
        match self.auth.as_str() {
            "WaitTdlibParameters" => {
                self.send(json!({"@type":"setOption","name":"use_storage_optimizer",
                    "value":{"@type":"optionValueBoolean","value":true},"@extra":["quiet"]}));
                let params = self.params.take();
                self.send(params);
                return;
            }
            "Ready" => {
                self.online();
                self.configure_alerts();
                if self.recovering.values().any(|stale| *stale) {
                    self.send(json!({"@type":"setAlarm","seconds":60.0,"@extra":["sweep"]}));
                }
                self.start_inbox();
            }
            "Closed" => self.closed = true,
            _ => {}
        }
        self.sign_in_prompt(a);
    }
    fn resume_network(&mut self) {
        self.idle_requested = false;
        if std::mem::take(&mut self.network_paused) {
            self.send(json!({"@type":"setNetworkType","type":{"@type":"networkTypeOther"},"@extra":["quiet"]}));
            if self.connection_available() {
                self.composer_reconnected();
            }
        }
    }
    fn start_inbox(&mut self) {
        if self.foreground && !self.inbox_started {
            self.inbox_started = true;
            self.send(json!({"@type":"getMe","@extra":["me"]}));
            self.load_list();
            if !self.lightweight && !self.stories_off {
                self.send(json!({"@type":"loadActiveStories","story_list":{"@type":"storyListMain"},"@extra":["quiet"]}));
            }
        }
    }

    fn history_window(&self) -> usize {
        if self.lightweight {
            WINDOW / 2
        } else {
            WINDOW
        }
    }

    fn history_page_size(&self) -> i32 {
        let window = self.history.window.unwrap_or_else(|| self.history_window());
        if window < WINDOW {
            20
        } else {
            40
        }
    }
    fn load_list(&mut self) {
        if self.loading_list || self.list_end {
            return;
        }
        self.loading_list = true;
        let list = match self.folder_id {
            -1 => json!({"@type":"chatListArchive"}),
            0 => json!({"@type":"chatListMain"}),
            id => json!({"@type":"chatListFolder","chat_folder_id":id}),
        };
        self.send(json!({"@type":"loadChats","chat_list":list,"limit":64,"@extra":["load",self.list_generation]}));
    }
    fn history_page(&mut self, from: i64) {
        if self.history.loading {
            return;
        }
        if from == 0 && self.history.rows.is_empty() {
            self.history.detached = false;
            self.history.newer = false;
        }
        self.history.loading = true;
        self.history.page += 1;
        self.history.deleted.clear();
        self.request_history(
            from,
            0,
            self.history_page_size(),
            json!(["history", self.generation, self.history.page, from]),
        );
    }

    fn request_history(&mut self, from: i64, offset: i32, limit: i32, extra: V) {
        let mut req = json!({"@type":"getChatHistory","chat_id":self.chat,"from_message_id":from,
            "offset":offset,"limit":limit,"@extra":extra});
        if self.topic_id() != 0 {
            req["@type"] = json!("getForumTopicHistory");
            req["forum_topic_id"] = json!(self.topic_id());
        } else {
            req["only_local"] = json!(false);
        }
        self.send(req);
    }
    fn leave(&mut self) {
        self.chat_pane_token = None;
        self.cancel_share();
        self.stop_picture();
        self.composer = Default::default();
        self.cancel_emoji_motion(None);
        self.close_cache();
        self.community = Default::default();
        self.selection = None;
        self.clear_message_actions();
        self.clear_chat_search();
        self.clear_shared_media();
        self.global_search.pending = None;
        self.scheduled_view = Default::default();
        self.inline_pending = None;
        self.inline_copy_pending = None;
        self.clear_bot_login();
        self.clear_bot_inline();
        self.reply_keyboard = None;
        self.clear_bot_share();
        self.clear_bot_mini();
        self.reply_serial += 1;
        self.comments = None;
        self.forum = None;
        self.checking_forum = false;
        self.clear_sticker_catalog();
        if self.chat != 0 {
            self.send(json!({"@type":"closeChat","chat_id":self.chat,"@extra":["quiet"]}));
        }
        self.cancel_media();
        self.chat = 0;
        self.generation += 1;
        self.history = History::default();
        self.ads.clear();
        self.dirty_history = false;
        self.dirty_list = true;
    }
    fn open(&mut self, id: i64) {
        self.open_with_unread(id, false);
    }

    fn open_with_unread(&mut self, id: i64, open_unread: bool) {
        if !self.chats.contains_key(&id) {
            self.error(tr!("Обновите список чатов", "Refresh the chat list"));
            return;
        }
        self.leave();
        self.chat = id;
        let user = n(&self.chats[&id]["user"]);
        if user > 0 && self.chats[&id]["bot"].is_null() {
            self.send(json!({"@type":"getUser","user_id":user,"@extra":["botUser",user]}));
        }
        self.send(json!({"@type":"openChat","chat_id":id}));
        self.open_composer();
        self.refresh_reply_keyboard();
        let supergroup = n(&self.chats[&id]["supergroup"]);
        if supergroup != 0 && self.chats[&id]["channel"] != true {
            self.checking_forum = true;
            self.send(json!({"@type":"getSupergroup","supergroup_id":supergroup,"@extra":["forumCheck",self.generation,open_unread]}));
        } else {
            self.open_history(open_unread);
        }
    }

    fn open_history(&mut self, open_unread: bool) {
        let id = self.chat;
        self.history.window = Some(self.history_window());
        self.history.read = n(&self.chats[&id]["readInbox"]);
        if !open_unread || !self.seek_unread() {
            self.history_page(0);
        }
        if self.chats[&id]["channel"] == true {
            self.send(json!({"@type":"getChatSponsoredMessages","chat_id":id,"@extra":["ads",self.generation]}));
        }
        self.dirty_history = true;
    }

    fn cancel_media(&mut self) {
        self.transfers.end_view(self.media_token, "stopped");
        self.drop_secret_view("closed");
        self.media_token += 1;
        let file = std::mem::take(&mut self.download);
        if file != 0 {
            self.cancel_unused_download(file);
        }
    }

    fn preview_fits_viewer(&self, file: i64, limit: i64) -> bool {
        self.download != file || self.download_limit == limit
    }

    fn request_media_file(&mut self, info: &V, limit: i64, max: i64) {
        self.download = n(&info["file"]);
        self.download_limit = limit;
        self.send(json!({"@type":"downloadFile","file_id":self.download,"priority":VIEWER_PRIORITY,
            "offset":0,"limit":limit,"synchronous":true,"@extra":["download",self.media_token,info,max]}));
    }

    fn current_document(&self, id: i64, file: &V) -> Option<&V> {
        let row = self.history.rows.get(&id)?;
        (self.foreground
            && self.auth == "Ready"
            && self
                .chats
                .get(&self.chat)
                .is_some_and(|chat| n(&chat["secret"]) == 0)
            && n(file) > 0
            && row["media"]["kind"] == "document"
            && row["media"]["file"] == *file
            && row["timed"] != true
            && row["ephemeral"] != true
            && row["pending"] != true)
            .then_some(row)
    }

    fn can_preview_document(&self, id: i64, file: &V) -> bool {
        self.current_document(id, file)
            .is_some_and(|row| matches!(s(&row["media"]["textFormat"]), "txt" | "md"))
    }

    fn can_export_document(&self, id: i64, file: &V) -> bool {
        self.export_allowed()
            && self
                .current_document(id, file)
                .is_some_and(|row| row["documentRestricted"] != true)
    }

    fn download(&mut self, mut info: V, mut source: V) {
        let file = n(&info["file"]);
        if file == 0 {
            self.error(tr!(
                "Этот формат пока не поддерживается",
                "This format isn't supported yet"
            ));
            return;
        }
        let max = media_limit(s(&info["kind"]));
        if n(&info["size"]) > max {
            self.error(tr!(
                "Размер файла превышает лимит экономного режима",
                "File size exceeds the data saver limit"
            ));
            return;
        }
        let limit = sticker_download_limit(&info, file, max);
        if n(&source["message"]) != 0 {
            source["generation"] = json!(self.generation);
            source["topic"] = json!(self.topic_id());
        }
        info["source"] = source;
        let tracked = info["source"]["canSave"] != false && self.track_viewer(&info);
        self.request_media_file(&info, limit, max);
        self.events
            .push(json!({"event":"loading","transfers":tracked}));
    }

    // Finish the matching pending action even if the request never reaches TDLib.
    fn reject_send(&mut self, c: &V) {
        if matches!(s(&c["cmd"]), "voice" | "videoNote" | "photo" | "file")
            && c.get("sendAt").is_some()
            && self.auth == "Ready"
            && self.foreground
            && self.chat != 0
            && n(&c["chat"]) == self.chat
            && c["generation"] == self.generation
            && n(&c["topic"]) == self.topic_id()
        {
            self.events.push(schedule::upload_draft(c));
        } else if matches!(s(&c["cmd"]), "text" | "edit") {
            self.events
                .push(json!({"event":"sent","chat":c["chat"],"token":c["token"],"ok":false}));
        } else if matches!(
            s(&c["cmd"]),
            "voice" | "video" | "videoNote" | "photo" | "file" | "postStory"
        ) {
            self.events
                .push(json!({"event":"cleanup","path":c["file"]}));
        }
    }

    // Each confirmed poll or card is independent. Track only its token, never the
    // contact details, coordinates or poll contents, while awaiting TDLib's reply.
    fn send_attachment(&mut self, c: &V, input: V) {
        let token = c["token"].as_u64().unwrap_or_default();
        if token <= self.last_attachment {
            return;
        }
        self.last_attachment = token;
        self.attachment_sends.insert(token);
        let mut req = json!({"@type":"sendMessage","chat_id":self.chat,"topic_id":self.topic_key(),
            "input_message_content":input,"@extra":["attachment",token,self.generation,self.chat,self.topic_id(),c["cmd"]]});
        if n(&c["reply"]) > 0 {
            req["reply_to"] = json!({"@type":"inputMessageReplyToMessage","message_id":c["reply"]});
        }
        self.send(req);
    }

    fn sticker_send_allowed(&self, c: &V) -> bool {
        self.foreground
            && self.connection_available()
            && c["generation"] == self.generation
            && n(&c["file"]) > 0
            && self.composer_chat().is_some_and(|chat| {
                let secret = n(&chat["secret"]);
                if secret == 0 {
                    can_send_composition(&chat, "sticker")
                } else {
                    chat["write"] != false
                        && self
                            .secret
                            .get(&secret)
                            .is_some_and(|(state, _)| state == "secretChatStateReady")
                }
            })
    }

    fn compose(&mut self, c: &V) {
        let id = self.chat;
        if c["cmd"] == "sticker" && !self.sticker_send_allowed(c) {
            if self.foreground
                && c["generation"] == self.generation
                && n(&c["chat"]) == id
                && n(&c["topic"]) == self.topic_id()
            {
                self.error(tr!(
                    "Стикер недоступен. Проверьте подключение и права чата",
                    "Sticker unavailable. Check your connection and chat permissions"
                ));
            }
            return;
        }
        if id == 0
            || !self.foreground
            || n(&c["chat"]) != id
            || c.get("generation")
                .is_some_and(|generation| *generation != self.generation)
            || n(&c["topic"]) != self.topic_id()
            || self.checking_forum
            || (self.forum.is_some() && self.topic_id() == 0)
            || self
                .topic_snapshot()
                .is_some_and(|topic| self.topic_read_only(topic))
        {
            self.reject_send(c);
            return;
        }
        let kind = s(&c["cmd"]);
        let current = self.composer_chat();
        let chat = current.as_deref();
        if !matches!(kind, "sticker" | "edit")
            && !chat.is_some_and(|row| can_send_composition(row, kind))
        {
            self.reject_send(c);
            self.error(tr!(
                "Нет прав для отправки сообщений",
                "No permission to send messages"
            ));
            return;
        }
        let quotes = !chat.is_some_and(|row| n(&row["secret"]) != 0);
        let input = match kind {
            "video" => {
                let prepared = chat
                    .filter(|row| n(&row["secret"]) == 0 && c.get("sendAt").is_none())
                    .and_then(|row| albums::input(kind, c, row, c["markdown"] != false));
                let Some(video) = prepared else {
                    self.reject_send(c);
                    self.error(tr!("Не удалось отправить видео", "Could not send video"));
                    return;
                };
                video
            }
            "videoNote" => {
                if !(1..=60).contains(&n(&c["duration"])) || !(1..=640).contains(&n(&c["length"])) {
                    self.reject_send(c);
                    self.error(tr!("Некорректный видеокружок", "Invalid video message"));
                    return;
                }
                json!({"@type":"inputMessageVideoNote","video_note":{"@type":"inputVideoNote",
                    "video_note":{"@type":"inputFileLocal","path":c["file"]},"duration":c["duration"],"length":c["length"]}})
            }
            "voice" => {
                json!({"@type":"inputMessageVoiceNote","voice_note":{"@type":"inputVoiceNote",
                    "voice_note":{"@type":"inputFileLocal","path":c["file"]},"duration":c["duration"],"waveform":""}})
            }
            "photo" | "file" => {
                let file = json!({"@type":"inputFileLocal","path":c["file"]});
                let caption = markdown::formatted(s(&c["caption"]), c["markdown"] != false, quotes);
                if c["cmd"] == "photo" {
                    json!({"@type":"inputMessagePhoto","photo":{"@type":"inputPhoto","photo":file,
                        "width":c["width"],"height":c["height"],"added_sticker_file_ids":[]},"caption":caption})
                } else {
                    json!({"@type":"inputMessageDocument","document":{"@type":"inputDocument","document":file,
                        "disable_content_type_detection":true},"caption":caption})
                }
            }
            "sticker" => json!({"@type":"inputMessageSticker","sticker":{"@type":"inputSticker",
                "sticker":{"@type":"inputFileId","id":c["file"]},"width":c["width"],"height":c["height"]},"emoji":c["emoji"]}),
            _ => {
                let text = s(&c["text"]);
                if text.trim().is_empty() {
                    self.reject_send(c);
                    self.error(tr!("Введите текст сообщения", "Enter message text"));
                    return;
                }
                if text.encode_utf16().count() > 4096 {
                    self.reject_send(c);
                    self.error(tr!("Слишком длинное сообщение", "Message too long"));
                    return;
                }
                let entities = array(&c["customEmoji"]);
                let formatted = if entities.is_empty() {
                    markdown::formatted(text, c["markdown"] != false, quotes)
                } else {
                    let units: Vec<u16> = text.encode_utf16().collect();
                    let len = units.len();
                    let mut valid = Vec::new();
                    for entity in entities {
                        let start = n(&entity["offset"]);
                        let length = n(&entity["length"]);
                        let emoji_id = n(&entity["id"]);
                        if start < 0
                            || start > len as i64
                            || length <= 0
                            || length > len as i64
                            || emoji_id == 0
                            || (start as usize)
                                .checked_add(length as usize)
                                .is_none_or(|end| end > len)
                            || ((start as usize) < len
                                && (0xdc00..=0xdfff).contains(&units[start as usize]))
                            || ((start as usize + length as usize) < len
                                && (0xdc00..=0xdfff)
                                    .contains(&units[start as usize + length as usize]))
                        {
                            self.reject_send(c);
                            self.error(tr!("Некорректный диапазон эмодзи", "Invalid emoji range"));
                            return;
                        }
                        valid.push(json!({"@type":"textEntity","offset":start,"length":length,
                            "type":{"@type":"textEntityTypeCustomEmoji","custom_emoji_id":entity["id"]}}));
                    }
                    valid.sort_by_key(|entity| n(&entity["offset"]));
                    if valid.windows(2).any(|pair| {
                        n(&pair[0]["offset"]) + n(&pair[0]["length"]) > n(&pair[1]["offset"])
                    }) {
                        self.reject_send(c);
                        self.error(tr!("Некорректный диапазон эмодзи", "Invalid emoji range"));
                        return;
                    }
                    markdown::with_custom_emoji(text, c["markdown"] != false, quotes, valid)
                };
                json!({"@type":"inputMessageText","text":formatted,"clear_draft":true})
            }
        };
        let mut req = if c["cmd"] == "edit" {
            json!({"@type":"editMessageText","chat_id":id,"message_id":c["id"],"input_message_content":input})
        } else {
            json!({"@type":"sendMessage","chat_id":id,"topic_id":self.topic_key(),"input_message_content":input})
        };
        if (c["silent"] == true || c.get("sendAt").is_some()) && !self.delivery_options(c, &mut req)
        {
            self.reject_send(c);
            return;
        }
        // Validate delivery options in the originating view. Only then can a
        // jump out of search change the generation that will receive the reply.
        if c.get("sendAt").is_none() {
            if c["latest"] == true && self.history.detached && c["cmd"] != "edit" {
                if self.topic_id() != 0 {
                    self.open_topic(self.topic_id());
                } else {
                    self.open(id);
                }
            }
            req["@extra"] = match s(&c["cmd"]) {
                "text" | "edit" => {
                    json!(["text", id, c["token"], self.generation, self.topic_id()])
                }
                "sticker" => json!([
                    "sent",
                    id,
                    self.generation,
                    self.topic_id(),
                    c["reply"],
                    c["replyToken"],
                    c["generation"]
                ]),
                _ => json!(["upload", id, c["file"], self.generation, self.topic_id()]),
            };
        }
        if n(&c["reply"]) != 0 {
            req["reply_to"] = json!({"@type":"inputMessageReplyToMessage","message_id":c["reply"]});
        }
        self.send(req);
    }

    pub fn command(&mut self, c: &V) {
        let id = n(&c["id"]);
        let value = s(&c["value"]);
        let cmd = s(&c["cmd"]);
        if cmd == "groupCall" {
            self.group_command(c);
            return;
        }
        if matches!(cmd, "close" | "logout") {
            self.stop_group_call();
        }
        if cmd.starts_with("wallet") {
            self.wallet_command(c);
            return;
        }
        if cmd.starts_with("paidReaction") {
            self.paid_command(c);
            return;
        }
        if cmd.starts_with("botMini") {
            self.bot_mini_command(c);
            return;
        }
        if cmd.starts_with("botInline") {
            self.bot_inline_command(c);
            return;
        }
        if cmd == "saved" {
            self.saved_command(c);
            return;
        }
        if cmd == "messageLink" {
            self.message_link_command(c);
            return;
        }
        if cmd.starts_with("ownProfile") {
            self.own_profile_command(c);
            return;
        }
        if cmd.starts_with("privacy") {
            self.privacy_command(c);
            return;
        }
        if cmd.starts_with("devices") {
            self.devices_command(c);
            return;
        }
        if cmd.starts_with("cache") {
            self.cache_command(c);
            return;
        }
        if cmd.starts_with("comment") {
            if self.auth == "Ready" && self.foreground {
                self.comment_command(c);
            }
            return;
        }
        match cmd {
            "resourcePolicy" => {
                if let Some(value) = c["lightweight"].as_bool() {
                    self.lightweight = value;
                    if value {
                        self.chat_pane_token = None;
                    }
                }
                if let Some(value) = c["storiesOff"].as_bool() {
                    self.stories_off = value;
                }
            }
            "language" => {
                if crate::language::set(value) {
                    for (id, alternate) in &mut self.alternate_previews {
                        if let Some(row) = self.chats.get_mut(id) {
                            let text = &mut row["text"];
                            let previous = s(text).to_owned();
                            *text = json!(std::mem::replace(alternate, previous));
                        }
                    }
                    self.dirty_list = true;
                }
            }
            "autoDownload" => self.set_auto_download(c),
            "transfers" => self.transfers_command(c),
            "community" if self.foreground && self.auth == "Ready" => self.community_command(c),
            "recipientsSearch" if self.foreground => self.recipients_search(c),
            "recipientsClose" => self.recipients_close(n(&c["session"])),
            "shareDocument" => self.share_document(c),
            "globalSearch" | "globalMore" | "globalOpen" | "globalClose" => self.global_command(c),
            "chatAlerts" => self.chat_alerts_command(c),
            "chatSearch" | "chatSearchStep" | "chatSearchClose" => self.chat_search_command(c),
            "sharedMedia" | "sharedMediaNext" | "sharedMediaJump" | "sharedMediaClose" => self.shared_media_command(c),
            "scheduledList" | "cancelScheduled" | "reschedule" => self.scheduled_command(c),
            "replyKeyboardPress" => self.reply_keyboard_press(c),
            "botShareConfirm" | "botShareCancel" => self.bot_share_command(c),
            "profile" if self.auth == "Ready" && self.foreground && self.chat==n(&c["chat"]) =>
                self.profile_open(n(&c["token"])),
            "avatar" => {
                let file = n(&c["file"]);
                if self.foreground && self.auth=="Ready" && file > 0 && self.chats.get(&id).is_some_and(|chat| n(&chat["avatarFile"]) == file) {
                    self.send(json!({"@type":"downloadFile","file_id":file,"priority":3,
                        "offset":0,"limit":0,"synchronous":true,"@extra":["avatar",id,file,c["token"]]}));
                } else {
                    self.events.push(json!({"event":"avatar","id":id,"file":file,"token":c["token"],"path":""}));
                }
            }
            "close" => { self.stop_picture(); self.close_proxies(); self.diagnostics_invalidate(); self.stop_music(); self.clear_transient_views(); self.send(json!({"@type":"close"})); },
            "logout" => { self.chat_pane_token=None; self.stop_picture(); self.close_proxies(); self.diagnostics_invalidate(); self.stop_music(); self.clear_transient_views(); self.send(json!({"@type":"logOut"})); },
            "idle" if !self.foreground && self.auth=="Ready" => self.idle_requested=true,
            "foreground" => {
                if c["active"] != true {
                    self.chat_pane_token = None;
                }
                if c["active"] != true {self.dismiss_secret_media(); self.pause_picture_check();}
                if c["active"]==true {
                    if !self.foreground {self.retry_mini_menu();}
                    self.resume_network();
                }
                if self.chat!=0 && self.foreground!=(c["active"]==true) && self.auth=="Ready" {
                    self.send(json!({"@type":if c["active"]==true {"openChat"}else{"closeChat"},"chat_id":self.chat,"@extra":["quiet"]}));
                }
                self.foreground = c["active"]==true;
                if self.foreground {
                    self.clear_quick_actions();
                    self.resume_unread();
                    self.refresh_missing_topic_counts();
                } else { self.pause_unread(); }
                if self.auth=="Ready" { self.online(); self.start_inbox(); }
                if !self.foreground {
                    self.inline_copy_pending = None;
                    self.clear_bot_login();
                    self.clear_bot_inline();
                    self.clear_bot_share();
                    self.clear_bot_mini();
                    self.cancel_emoji_motion(None);
                    self.close_proxies();
                    self.diagnostics_invalidate();
                    self.pause_selection();
                    self.clear_panels();
                    self.cancel_media();
                }
            }
            "auth" | "resend" | "qrLogin" | "register" | "cancelLogin" => self.sign_in_command(c),
            "connectionDiagnostics" => self.diagnostics_start(c),
            "savedProxies" => self.proxies_command(c),
            "connectionDiagnosticsClose" => self.diagnostics_close(n(&c["token"])),
            "proxy" => {
                let Some(proxy)=diagnostics::mtproto(c) else {
                    self.error(tr!("Укажите адрес, порт и секрет прокси", "Enter the proxy address, port, and secret")); return;
                };
                self.close_proxies();
                self.diagnostics_invalidate();
                self.send(json!({"@type":"addProxy","proxy":proxy,
                    "enable":true,"comment":"Rusticsgram","@extra":["proxy"]}));
            }
            "noProxy" => { self.close_proxies(); self.diagnostics_invalidate(); self.send(json!({"@type":"disableProxy","@extra":["noProxy"]})); },
            // Simple Push has no Telegram JSON payload. Reasserting online=false
            // triggers TDLib's connection liveness check (also done at Ready).
            "wake" => {
                self.resume_network();
                if self.auth=="Ready" && !self.foreground {self.online();}
            },
            "album" => self.send_album(c),
            "quickAction" => self.quick_action(c),
            _ if self.auth!="Ready" => self.reject_send(c),
            "alerts" => {
                self.alerts=c["enabled"]==true;
                self.clear_quick_actions();
                self.quick.enabled=c["actions"]==true;
                self.configure_alerts();
            }
            "push" if value.is_empty() || value.starts_with("https://") => {
                let web = c["web"]==true;
                let tag = json!(["push",c["token"],c["revision"],value.is_empty(),web]);
                let pending = &mut self.pending_push[usize::from(web)];
                if pending.as_ref() == Some(&tag) {
                    return;
                }
                *pending = Some(tag.clone());
                let device = if web {
                    json!({"@type":"deviceTokenWebPush","endpoint":value,
                        "p256dh_base64url":s(&c["publicKey"]),"auth_base64url":s(&c["authKey"])})
                } else {
                    json!({"@type":"deviceTokenSimplePush","endpoint":value})
                };
                self.send(json!({"@type":"registerDevice","device_token":device,
                    "other_user_ids":[],"@extra":tag}));
            }
            "call" => {
                let r=&c["request"];
                if ty(r)=="createCall" && self.user_bot(n(&r["user_id"])) != Some(false) {
                    // Release the exact pending microphone service even on a local rejection.
                    if s(&r["@extra"]).starts_with("rustics-call-") {
                        self.events.push(json!({"event":"call","value":{"@type":"error","code":400,"@extra":r["@extra"]}}));
                    } else {
                        self.error(tr!("Звонок пока недоступен", "Call unavailable for now"));
                    }
                } else if matches!(ty(r),"createCall"|"acceptCall"|"discardCall"|"sendCallSignalingData") {
                    self.send(r.clone());
                }
            }
            "folderNew" => self.folder_editor(0,json!({
                "@type":"chatFolder","name":{"@type":"chatFolderName","text":{"@type":"formattedText","text":"","entities":[]},"animate_custom_emoji":false},
                "icon":{"@type":"chatFolderIcon","name":""},"color_id":-1,"is_shareable":false,
                "pinned_chat_ids":[],"included_chat_ids":[],"excluded_chat_ids":[],
                "exclude_muted":false,"exclude_read":false,"exclude_archived":false,
                "include_contacts":false,"include_non_contacts":false,"include_bots":false,
                "include_groups":false,"include_channels":false
            })),
            "folderEdit" => {
                let id=n(&c["id"]);
                if id>0 { self.send(json!({"@type":"getChatFolder","chat_folder_id":id,"@extra":["folderEditor",id]})); }
            }
            "folderSave" => {
                let id=n(&c["id"]);
                let folder=&c["folder"];
                let name=s(&folder["name"]["text"]["text"]);
                if ty(folder)!="chatFolder" || name.trim().is_empty() || name.chars().count()>12 || name.contains(['\n','\r']) {
                    self.error(tr!("Название папки должно содержать до 12 символов в одну строку", "Folder name must be a single line of up to 12 characters"));
                } else if id>0 {
                    self.send(json!({"@type":"editChatFolder","chat_folder_id":id,"folder":folder,"@extra":["folderSave"]}));
                } else {
                    self.send(json!({"@type":"createChatFolder","folder":folder,"@extra":["folderSave"]}));
                }
            }
            "folderDelete" => {
                let id=n(&c["id"]);
                if id>0 { self.send(json!({"@type":"deleteChatFolder","chat_folder_id":id,"leave_chat_ids":[],"@extra":["folderDelete"]})); }
            }
            "folder" => {
                let id=n(&c["id"]);
                if id < -1 || (id > 0 && !array(&self.folders).iter().any(|folder| n(&folder["id"]) == id)) {
                    return;
                }
                self.folder_id=id;
                self.list_generation+=1;
                self.loading_list=false;
                self.list_end=false;
                self.dirty_list=true;
                self.load_list();
            }
            "more" => self.load_list(),
            "refresh" => { self.list_end=false; self.load_list(); }
            "find" => {
                self.query=value.trim().into();
                self.public_search=false;
                self.results.clear();
                self.dirty_list=true;
                if !self.query.is_empty() {
                    self.send(json!({"@type":"searchChats","query":self.query,"limit":50,"@extra":["find",self.query]}));
                }
            }
            "public" if self.chat==0 => {
                let name = value.trim().trim_start_matches('@');
                if !(1..=32).contains(&name.len()) || !name.bytes().all(|b| b.is_ascii_alphanumeric() || b==b'_') {
                    self.error(tr!("Проверьте имя пользователя", "Check the username")); return;
                }
                self.public_search=true;
                self.query=value.trim().into();
                self.results.clear();
                self.dirty_list=true;
                self.send(json!({"@type":"searchPublicChat","username":name,"@extra":["public",self.query]}));
            }
            "pinChat" => self.pin_chat(c),
            "pinMessage" => self.pin_message(c),
            "selection" => self.selection_command(c),
            "archiveChat" if self.foreground && self.auth=="Ready" && id!=0 => {
                if let Some(chat)=self.chats.get(&id) {
                    let archived=array(&chat["positions"]).iter().any(|position|
                        chat_list_key(&position["list"])==Some(-1) && n(&position["order"])>0);
                    if archived==(c["restore"]==true) {
                        let list = if archived { "chatListMain" } else { "chatListArchive" };
                        self.send(json!({"@type":"addChatToList","chat_id":id,"chat_list":{"@type":list},"@extra":["archiveChat"]}));
                    }
                }
            }
            "open" => self.open_with_unread(id,c["openUnread"]==true),
            "chatPane" | "chatPaneOpen" => self.chat_pane_command(c),
            "inlineButton" => self.click_inline(c),
            "botLoginConfirm" | "botLoginCancel" => self.bot_login_command(c),
            "back" => { if !self.back_from_topic() { self.leave(); } }
            "forumPage" if self.chat==n(&c["chat"]) && self.generation==c["generation"].as_u64().unwrap_or_default() =>
                self.forum_page(c["refresh"]==true),
            "forumOpen" if self.foreground && self.chat==n(&c["chat"]) && self.topic_id()==0
                && self.generation==c["generation"].as_u64().unwrap_or_default() => self.open_topic_with_unread(id,c["openUnread"]==true),
            "forumManage" => self.forum_manage(c),
            "latest" if self.topic_id()!=0 => self.open_topic(self.topic_id()),
            "latest" if self.chat!=0 && self.forum.is_none() => self.open(self.chat),
            "older" if self.history.older && !self.history.loading => {
                if let Some((&first,_))=self.history.rows.first_key_value() {self.history_page(first);}
            }
            "resumeReading" if self.unread_scope(c) && id > 0
                && self.chats.get(&self.chat).is_some_and(|chat| n(&chat["secret"]) == 0) => {
                self.clear_chat_search();
                self.jump_to_message(id);
            }
            "unread" if self.unread_scope(c) && !self.history.seeking_unread => {
                self.seek_unread();
            }
            "newer" if self.unread_scope(c) => self.newer_page(),
            "seen" if self.foreground && self.chat!=0 && n(&c["chat"])==self.chat
                && (c["generation"].is_null() || c["generation"]==self.generation)
                && (c["topic"].is_null() || c["topic"]==self.topic_id())
                && (c["page"].is_null() || c["page"]==self.history.page)
                && !self.history.seeking_unread && !self.history.suppress_seen => {
                self.auto_visible(c);
                let ids:Vec<i64>=array(&c["ids"]).iter().map(n).filter(|k|
                    self.history.rows.get(k).is_some_and(|m| m["ephemeral"]!=true && m["out"]!=true)
                    && *k>self.history.read).collect();
                if let Some(latest)=ids.iter().max() {
                    self.history.read = *latest;
                    self.send(json!({"@type":"viewMessages","chat_id":self.chat,"message_ids":ids,
                        "source":{"@type":if self.topic_id()==0 {"messageSourceChatHistory"} else {"messageSourceForumTopicHistory"}},
                        "force_read":true,"@extra":["quiet"]}));
                }
            }
            "typing" if self.chat!=0 && !self.checking_forum && (self.forum.is_none() || self.topic_id()!=0) => {
                let action=if c["active"]==true {"chatActionTyping"} else {"chatActionCancel"};
                self.send(json!({"@type":"sendChatAction","chat_id":self.chat,"topic_id":self.topic_key(),"action":{"@type":action},"@extra":["quiet"]}));
            }
            "sendCard" => self.card_command(c),
            "votePoll"|"sendPoll" => self.poll_command(c),
            "text"|"edit"|"voice"|"video"|"videoNote"|"sticker"|"photo"|"file" => self.compose(c),
            "checkStory" if self.foreground && self.chat==0 => {
                if self.me<=0 { self.error(tr!("Профиль ещё загружается. Попробуйте через несколько секунд", "Profile is still loading. Try again in a few seconds")); return; }
                self.send(json!({"@type":"createPrivateChat","user_id":self.me,"force":false,
                    "@extra":["storySelf",self.generation,c["token"]]}));
            }
            "postStory" => {
                let path=s(&c["file"]);
                if self.story_requests.contains_key(path) || self.story_uploads.values().any(|p| p==path) {
                    return;
                }
                if !self.foreground {
                    self.reject_send(c);
                    return;
                }
                if self.chat!=0 || self.me<=0 || self.me!=n(&c["owner"]) {
                    self.events.push(json!({"event":"cleanup","path":c["file"]}));
                    self.error(tr!("Аккаунт изменился. История не опубликована", "Account changed. Story wasn't published"));
                    return;
                }
                if path.trim().is_empty() {
                    self.error(tr!("Файл истории недоступен", "Story file unavailable"));
                    return;
                }
                let kind = c.get("storyKind").map_or("photo", |v| v.as_str().unwrap_or_default());
                let content = match kind {
                    "photo" => json!({"@type":"inputStoryContentPhoto",
                        "photo":{"@type":"inputFileLocal","path":c["file"]},"added_sticker_file_ids":[]}),
                    "video" if c["duration"].as_f64().is_some_and(|d| d.is_finite() && d>0.0 && d<=60.0)
                        && c["animation"].is_boolean() => json!({"@type":"inputStoryContentVideo",
                            "video":{"@type":"inputFileLocal","path":c["file"]},"added_sticker_file_ids":[],
                            "duration":c["duration"],"cover_frame_timestamp":0.0,"is_animation":c["animation"]}),
                    _ => {
                        self.events.push(json!({"event":"cleanup","path":c["file"]}));
                        self.error(tr!("Некорректное видео истории", "Invalid story video"));
                        return;
                    }
                };
                self.story_requests.insert(path.to_owned(),self.me);
                self.send(json!({"@type":"postStory","chat_id":self.me,
                    "content":content,
                    "areas":null,"music":null,"from_story_full_id":null,
                    "caption":{"@type":"formattedText","text":s(&c["caption"]),"entities":[]},
                    "privacy_settings":{"@type":"storyPrivacySettingsContacts","except_user_ids":[]},
                    "active_period":86400,"is_posted_to_chat_page":false,"protect_content":true,
                    "album_ids":[],"@extra":["posted",self.me,c["file"]]}));
            }
            "stickers" => self.send(json!({"@type":"getRecentStickers","is_attached":false,"@extra":["stickers",self.generation]})),
            "stickerSets" if self.foreground && self.chat==n(&c["chat"]) => self.send(json!({"@type":"getInstalledStickerSets","sticker_type":{"@type":"stickerTypeRegular"},"@extra":["stickerSets",self.generation]})),
            "stickerCatalog" => self.sticker_catalog_command(c),
            "emojiSets" if self.foreground && self.chat==n(&c["chat"]) => self.send(json!({"@type":"getInstalledStickerSets","sticker_type":{"@type":"stickerTypeCustomEmoji"},"@extra":["emojiSets",self.generation]})),
            "stickerSet" if self.foreground && self.chat==n(&c["chat"]) && n(&c["set"])!=0 => self.send(json!({"@type":"getStickerSet","set_id":c["set"],"@extra":["stickerSet",self.generation]})),
            "emojiSet" if self.foreground && self.chat==n(&c["chat"]) && n(&c["set"])!=0 => self.send(json!({"@type":"getStickerSet","set_id":c["set"],"@extra":["emojiSet",self.generation]})),
            "openCustomEmoji" if self.foreground && self.chat==n(&c["chat"]) && n(&c["emoji"])!=0 && self.ordinary_media_allowed(id) => self.send(json!({"@type":"getCustomEmojiStickers","custom_emoji_ids":[c["emoji"]],"@extra":["openCustomEmoji",self.generation,id,c["emoji"]]})),
            "stickerThumb" => {
                let preview = self.history.rows.get(&id).and_then(|row| sticker_preview(row, n(&c["file"])));
                if self.foreground && self.chat == n(&c["chat"]) {
                    if let Some(preview) = preview {
                        let limit = sticker_download_limit(&self.history.rows[&id]["media"], n(&preview["file"]), STICKER_LIMIT);
                        if !self.preview_fits_viewer(n(&preview["file"]),limit) {
                            self.events.push(json!({"event":"stickerThumb","token":c["token"],"path":""}));
                            return;
                        }
                        self.send(json!({"@type":"downloadFile","file_id":preview["file"],"priority":1,"offset":0,"limit":limit,"synchronous":true,
                            "@extra":["stickerThumbFile",c["token"],self.generation,id,preview["format"],preview["file"]]}));
                        return;
                    }
                }
                self.events.push(json!({"event":"stickerThumb","token":c["token"],"path":""}));
            }
            "cancelEmojiMotion" => self.cancel_emoji_motion(Some(n(&c["token"]))),
            "emojiThumb" => {
                if self.foreground && n(&c["emoji"])!=0 {
                    let mode=if c["reaction"]!=true {""} else if c["animate"]==true {"motion"} else {"still"};
                    if mode=="motion" {
                        // Android has two requests in flight. Bound abandoned metadata lookups too.
                        if self.emoji_motion.len()>=8 { self.emoji_motion.remove(0); }
                        self.emoji_motion.push(n(&c["token"]));
                    }
                    self.send(json!({"@type":"getCustomEmojiStickers","custom_emoji_ids":[c["emoji"]],
                        "@extra":["emojiThumbMeta",c["token"],c["emoji"],mode,self.generation]}));
                } else { self.events.push(json!({"event":"emojiThumb","token":c["token"],"emoji":c["emoji"],"path":""})); }
            }
            "secret" if id>0 => self.send(json!({"@type":"createNewSecretChat","user_id":id,"@extra":["secret",self.generation]})),
            "timer" if self.chat!=0 && self.chat==n(&c["chat"]) => {
                let seconds=n(&c["seconds"]);
                if self.chats.get(&self.chat).is_some_and(|chat|n(&chat["secret"])!=0)
                    && matches!(seconds,0|10|30|60|3600|86400|604800) {
                    self.send(json!({"@type":"setChatMessageAutoDeleteTime","chat_id":self.chat,
                        "message_auto_delete_time":seconds}));
                }
            }
            "quickReaction" => self.quick_reaction_command(c),
            "reactionChoices" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.history.rows.contains_key(&id) => {
                self.send(json!({"@type":"getMessageAvailableReactions","chat_id":self.chat,"message_id":id,"row_size":8,"@extra":["reactionChoices",self.generation,id,c["token"]]}));
            }
            "reactionPeople" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"])
                && self.history.rows.get(&id).is_some_and(|row| row["canViewReactors"]==true) => {
                let offset=s(&c["offset"]);
                if offset.len()<=1024 {
                    self.send(json!({"@type":"getMessageAddedReactions","chat_id":self.chat,
                        "message_id":id,"offset":offset,"limit":40,
                        "@extra":["reactionPeople",self.generation,id,c["token"]]}));
                }
            }
            "reaction" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.generation as i64==n(&c["generation"]) && self.history.rows.contains_key(&id) => {
                let reaction=&c["reaction"];
                if self.quick_reactions.handles(id,reaction,c["remove"]==true) {return;}
                if matches!(ty(reaction),"reactionTypeEmoji" | "reactionTypeCustomEmoji") {
                    let mut request=json!({"@type":if c["remove"]==true {"removeMessageReaction"} else {"addMessageReaction"},"chat_id":self.chat,"message_id":id,"reaction_type":reaction,"@extra":["reactionResult",self.generation,id]});
                    if c["remove"]!=true { request["is_big"]=json!(false); request["update_recent_reactions"]=json!(true); }
                    self.send(request);
                }
            }
            "copy" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.history.rows.contains_key(&id) => {
                self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,
                    "@extra":["copyCheck",self.generation,id]}));
            }
            "deleteChoices" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.history.rows.contains_key(&id) => {
                self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,"@extra":["deleteChoices",self.generation,id,self.chat,c["token"]]}));
            }
            "deleteMessage" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && n(&c["generation"])==self.generation as i64 && self.history.rows.contains_key(&id) => {
                self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,"@extra":["deleteConfirm",self.generation,id,self.chat,c["revoke"]]}));
            }
            "forwardList" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.history.rows.contains_key(&id) => {
                if !self.export_allowed() { self.error(tr!("Пересылка из этого чата недоступна", "Forwarding from this chat is unavailable")); return; }
                self.events.push(json!({"event":"forwardChoices","chat":self.chat,"message":id,"generation":self.generation}));
            }
            "forward" if self.foreground && self.chat!=0 && self.chat==n(&c["chat"]) && self.generation as i64==n(&c["generation"]) && self.history.rows.contains_key(&id) => {
                let target=n(&c["target"]);
                let row=&self.history.rows[&id];
                if !self.export_allowed() || row["timed"]==true || row["ephemeral"]==true || row["pending"]==true {
                    self.error(tr!("Пересылка недоступна", "Forwarding unavailable")); return;
                }
                self.recipient_forward(target,id);
            }
            "picture" => self.picture_command(c),
            "secretMedia" => self.secret_media_command(c),
            "media" if self.foreground && self.chat != 0 && c["chat"] == self.chat
                && c["generation"] == self.generation && n(&c["topic"]) == self.topic_id() => {
                if !c["fromAlbum"].is_null() && !self.album_move_allowed(c,id,&c["file"]) {return;}
                self.cancel_media();
                if c["playlist"] == true && self.start_music(id) { return; }
                if let Some(row)=self.history.rows.get(&id) {
                    if row["ephemeral"] == true || row["timed"] == true {return;}
                    if row["media"]["kind"]=="document" {
                        if !self.can_export_document(id, &row["media"]["file"]) && !self.can_preview_document(id, &row["media"]["file"]) {
                            self.error(tr!("Сохранение этого файла недоступно", "Saving this file is unavailable"));
                            return;
                        }
                        self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,
                            "@extra":["saveCheck",self.media_token,id,row["media"]["file"],null,self.generation,self.chat,self.topic_id()]}));
                    } else if matches!(s(&row["media"]["kind"]), "audio" | "gif" | "gifVideo") {
                        let caption = if row["spoiler"] == true {
                            ""
                        } else {
                            s(&row["text"]).split_once('\n').map_or("", |(_, caption)| caption)
                        };
                        self.download(row["media"].clone(),json!({"chat":self.chat,"message":id,
                            "title":row["media"]["title"],"performer":row["media"]["performer"],"caption":caption}));
                    } else {
                        let mut source=json!({"chat":self.chat,"message":id,"caption":row["text"]});
                        if !c["fromAlbum"].is_null() {
                            source["fromAlbum"]=c["fromAlbum"].clone();
                            source["albumId"]=c["albumId"].clone();
                        }
                        self.download(row["media"].clone(),source);
                    }
                }
            }
            "export" if self.chat!=0 && self.chat==n(&c["chat"]) && self.foreground => {
                if c["generation"] != self.generation || n(&c["topic"]) != self.topic_id() {
                    return;
                }
                if !self.can_export_document(id, &c["file"]) {
                    self.error(tr!("Сохранение этого файла недоступно", "Saving this file is unavailable"));
                    return;
                }
                self.send(json!({"@type":"getMessageProperties","chat_id":self.chat,"message_id":id,
                    "@extra":["saveCheck",self.media_token,id,c["file"],c["ticket"],self.generation,self.chat,self.topic_id()]}));
            }
            "stories" if !self.stories_off => {
                self.dirty_stories=true;
                self.send(json!({"@type":"loadActiveStories","story_list":{"@type":"storyListMain"},"@extra":["quiet"]}));
            }
            "story" if !self.stories_off => {
                self.cancel_media();
                self.send(json!({"@type":"getStory","story_poster_chat_id":id,"story_id":c["story"],
                    "only_local":false,"@extra":["story",self.media_token]}));
            }
            "shown"|"hidden" if n(&c["story"])>0 && (cmd == "hidden" || !self.stories_off) => {
                self.send(json!({"@type":if cmd=="shown" {"openStory"}else{"closeStory"},
                    "story_poster_chat_id":c["chat"],"story_id":c["story"],"@extra":["quiet"]}));
            }
            "shown" if n(&c["message"])!=0 && self.chat==n(&c["chat"])
                && self.ordinary_media_allowed(n(&c["message"])) => {
                self.send(json!({"@type":"openMessageContent","chat_id":self.chat,"message_id":c["message"],"@extra":["quiet"]}));
            }
            "cancel" => self.cancel_media(),
            "musicLoad" | "musicStop" | "musicShown" => self.music_command(c),
            "adSeen" if self.valid_ad(c) => self.send(json!({"@type":"viewMessages","chat_id":self.chat,
                "message_ids":[id],"source":{"@type":"messageSourceChatHistory"},"force_read":false,"@extra":["quiet"]})),
            "adClick" if self.valid_ad(c) => self.send(json!({"@type":"clickChatSponsoredMessage",
                "chat_id":self.chat,"message_id":id,"is_media_click":c["media"]==true,"from_fullscreen":false,"@extra":["quiet"]})),
            _ => {}
        }
    }
}
#[cfg(test)]
mod markdown_contract_tests {
    use super::*;

    #[test]
    fn edit_rejection_error_and_success() {
        let mut engine = Engine::default();
        engine.command(&json!({"cmd":"edit","chat":5,"id":7,"text":"x","token":1}));
        assert_eq!(
            engine.events.pop().unwrap(),
            json!({"event":"sent","chat":5,"token":1,"ok":false})
        );
        engine.auth = "Ready".into();
        engine.foreground = true;
        engine.chat = 5;
        engine
            .history
            .rows
            .insert(7, json!({"id":7,"text":"old","ephemeral":false}));
        engine.command(&json!({"cmd":"edit","chat":5,"id":7,"text":"**new**","token":2}));
        let request = engine.requests.pop().unwrap();
        assert_eq!(ty(&request), "editMessageText");
        assert_eq!(request["input_message_content"]["text"]["text"], "new");
        engine.update(
            &json!({"@type":"error","code":400,"message":"bad", "@extra":request["@extra"]}),
        );
        assert!(engine
            .events
            .iter()
            .any(|e| e["event"] == "sent" && e["token"] == 2 && e["ok"] == false));
        engine.command(&json!({"cmd":"edit","chat":5,"id":7,"text":"new","token":3}));
        let extra = engine.requests.pop().unwrap()["@extra"].clone();
        engine.update(&json!({"@type":"message","id":7,"chat_id":5,"content":{"@type":"messageText","text":{"text":"new"}},"@extra":extra}));
        assert_eq!(engine.history.rows[&7]["text"], "new");
        assert!(engine
            .events
            .iter()
            .any(|e| e["event"] == "sent" && e["token"] == 3 && e["ok"] == true));
    }

    #[test]
    fn caption_entities_and_secret_quote() {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            chat: 5,
            ..Engine::default()
        };
        engine.chats.insert(5, json!({"secret":1}));
        engine.command(&json!({"cmd":"photo","chat":5,"file":"x","caption":"**hi**"}));
        let req = engine.requests.pop().unwrap();
        assert_eq!(req["input_message_content"]["caption"]["text"], "hi");
        assert_eq!(
            req["input_message_content"]["caption"]["entities"][0]["type"]["@type"],
            "textEntityTypeBold"
        );
        engine.command(&json!({"cmd":"text","chat":5,"text":"> quote","token":1}));
        let req = engine.requests.pop().unwrap();
        assert_eq!(req["input_message_content"]["text"]["text"], "> quote");
        let row = crate::model::message(
            &json!({"content":{"@type":"messagePhoto","caption":{"text":"😀 caption","entities":[{"offset":3,"length":7,"type":{"@type":"textEntityTypeBold"}}]}}}),
            "",
        );
        assert_eq!(row["entities"][0]["offset"], 8);
    }
}
