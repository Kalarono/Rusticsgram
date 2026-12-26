use super::*;

impl Engine {
    pub(super) fn pin_chat(&mut self, c: &V) {
        let Some(folder) = c["folder"].as_i64() else {
            return;
        };
        let Some(was_pinned) = c["wasPinned"].as_bool() else {
            return;
        };
        if self.auth != "Ready"
            || !self.foreground
            || self.chat != 0
            || !self.query.is_empty()
            || folder != self.folder_id
            || !matches!(folder, 0 | -1)
        {
            return;
        }
        let id = n(&c["id"]);
        let Some(chat) = self.chats.get(&id) else {
            return;
        };
        let Some(position) = array(&chat["positions"])
            .iter()
            .find(|p| chat_list_key(&p["list"]) == Some(folder) && n(&p["order"]) > 0)
        else {
            return;
        };
        if position["is_pinned"].as_bool() != Some(was_pinned) {
            return;
        }
        let list = if folder == 0 {
            "chatListMain"
        } else {
            "chatListArchive"
        };
        self.send(json!({"@type":"toggleChatIsPinned","chat_id":id,
            "chat_list":{"@type":list},"is_pinned":!was_pinned,
            "@extra":["pinChat",self.list_generation,self.generation]}));
    }
}

#[cfg(test)]
mod tests {
    use super::super::*;

    fn engine() -> Engine {
        let mut engine = Engine {
            auth: "Ready".into(),
            foreground: true,
            ..Engine::default()
        };
        engine.chats.insert(
            42,
            json!({"id":42,"positions":[
                {"list":{"@type":"chatListMain"},"order":"100","is_pinned":false},
                {"list":{"@type":"chatListArchive"},"order":"90","is_pinned":true},
                {"list":{"@type":"chatListFolder","chat_folder_id":7},"order":"80","is_pinned":true}
            ]}),
        );
        engine
    }

    #[test]
    fn pins_only_the_selected_main_or_archive_position() {
        let mut e = engine();
        e.command(&json!({"cmd":"pinChat","id":42,"folder":0,"wasPinned":false}));
        assert_eq!(
            e.requests.pop().unwrap(),
            json!({
                "@type":"toggleChatIsPinned","chat_id":42,
                "chat_list":{"@type":"chatListMain"},"is_pinned":true,"@extra":["pinChat",0,0]
            })
        );
        e.folder_id = -1;
        e.command(&json!({"cmd":"pinChat","id":42,"folder":-1,"wasPinned":true}));
        assert_eq!(
            e.requests.pop().unwrap(),
            json!({
                "@type":"toggleChatIsPinned","chat_id":42,
                "chat_list":{"@type":"chatListArchive"},"is_pinned":false,"@extra":["pinChat",0,0]
            })
        );
    }

    #[test]
    fn rejects_stale_missing_folder_and_inactive_commands() {
        let mut e = engine();
        e.command(&json!({"cmd":"pinChat","id":42,"folder":0,"wasPinned":true}));
        e.command(&json!({"cmd":"pinChat","id":42,"folder":-1,"wasPinned":true}));
        e.command(&json!({"cmd":"pinChat","id":43,"folder":0,"wasPinned":false}));
        e.command(&json!({"cmd":"pinChat","id":42,"folder":0}));
        e.folder_id = 7;
        e.command(&json!({"cmd":"pinChat","id":42,"folder":7,"wasPinned":true}));
        e.folder_id = 0;
        e.query = "search".into();
        e.command(&json!({"cmd":"pinChat","id":42,"folder":0,"wasPinned":false}));
        e.query.clear();
        e.foreground = false;
        e.command(&json!({"cmd":"pinChat","id":42,"folder":0,"wasPinned":false}));
        assert!(e.requests.is_empty());
    }

    #[test]
    fn pin_errors_are_scoped_to_the_current_list_and_do_not_change_it() {
        let mut e = engine();
        e.command(&json!({"cmd":"pinChat","id":42,"folder":0,"wasPinned":false}));
        let req = e.requests.pop().unwrap();
        let error =
            json!({"@type":"error","code":400,"message":"Bad Request","@extra":req["@extra"]});
        e.update(&error);
        assert_eq!(e.events.pop().unwrap()["event"], "error");
        assert_eq!(e.chats[&42]["positions"][0]["is_pinned"], false);
        e.command(&json!({"cmd":"folder","id":-1}));
        e.update(&error);
        assert!(e.events.is_empty());
    }

    #[test]
    fn ignores_removed_positions() {
        let mut e = engine();
        e.chats.get_mut(&42).unwrap()["positions"][0]["order"] = json!("0");
        e.command(&json!({"cmd":"pinChat","id":42,"folder":0,"wasPinned":false}));
        assert!(e.requests.is_empty());
    }
}
