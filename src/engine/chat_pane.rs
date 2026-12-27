use super::*;

const PANE_LIMIT: usize = 48;

impl Engine {
    pub(super) fn folder_chats(&self) -> Vec<&V> {
        let order = |chat: &V| {
            array(&chat["positions"])
                .iter()
                .find(|position| match self.folder_id {
                    -1 => ty(&position["list"]) == "chatListArchive",
                    0 => ty(&position["list"]) == "chatListMain",
                    id => {
                        ty(&position["list"]) == "chatListFolder"
                            && n(&position["list"]["chat_folder_id"]) == id
                    }
                })
                .map_or(0, |position| n(&position["order"]))
        };
        let mut list: Vec<_> = self.chats.values().filter(|chat| order(chat) > 0).collect();
        list.sort_unstable_by_key(|chat| std::cmp::Reverse((order(chat), n(&chat["id"]))));
        list
    }

    fn pane_active(&self) -> bool {
        self.auth == "Ready"
            && self.foreground
            && !self.lightweight
            && self.chat != 0
            && self.topic_id() == 0
            && self.forum.is_none()
            && !self.checking_forum
            && self
                .chats
                .get(&self.chat)
                .is_some_and(|chat| n(&chat["secret"]) == 0)
    }

    fn pane_chats(&self) -> impl Iterator<Item = &V> {
        self.folder_chats()
            .into_iter()
            .filter(|chat| n(&chat["secret"]) == 0)
            .take(PANE_LIMIT)
    }

    pub(super) fn chat_pane_command(&mut self, command: &V) {
        let Some(token) = command["token"].as_i64().filter(|token| *token > 0) else {
            return;
        };
        if !self.pane_active()
            || n(&command["chat"]) != self.chat
            || command["generation"].as_u64() != Some(self.generation)
        {
            return;
        }
        match s(&command["cmd"]) {
            "chatPane" if command["enabled"] == true => {
                if self.chat_pane_token != Some(token) {
                    self.chat_pane_token = Some(token);
                    self.dirty_list = true;
                }
            }
            "chatPane" if command["enabled"] == false && self.chat_pane_token == Some(token) => {
                self.chat_pane_token = None;
            }
            "chatPaneOpen" if self.chat_pane_token == Some(token) => {
                let id = n(&command["id"]);
                if id != self.chat && self.pane_chats().any(|chat| n(&chat["id"]) == id) {
                    self.open_with_unread(id, command["openUnread"] == true);
                }
            }
            _ => {}
        }
    }

    pub(super) fn flush_chat_pane(&mut self) {
        let Some(token) = self.chat_pane_token else {
            return;
        };
        if !self.pane_active() {
            self.chat_pane_token = None;
            return;
        }
        if !self.dirty_list {
            return;
        }
        let items: Vec<_> = self
            .pane_chats()
            .map(|chat| json!({"id":chat["id"],"title":chat["title"],"unread":chat["unread"]}))
            .collect();
        self.events.push(
            json!({"event":"chatPane","chat":self.chat,"generation":self.generation,
            "token":token,"items":items}),
        );
        self.dirty_list = false;
    }
}
