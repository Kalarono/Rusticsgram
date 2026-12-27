use super::send::forbidden;
use super::*;

const TOPIC_PAGE_LIMIT: usize = 20;

fn topic_info(u: &V, chat: i64) -> Option<(i64, String)> {
    let info = &u["info"];
    let id = n(&info["forum_topic_id"]);
    let name = info["name"].as_str()?;
    (ty(u) == "forumTopic"
        && n(&info["chat_id"]) == chat
        && id > 0
        && id <= i32::MAX as i64
        && info["is_closed"] == false
        && info["is_hidden"] == false
        && name.len() <= 512
        && !name.chars().any(char::is_control))
    .then(|| (id, name.to_owned()))
}

impl Session {
    pub(super) fn target_group(&mut self, e: &mut Engine, u: &V) -> Checked {
        if ty(u) != "supergroup"
            || n(&u["id"]) != self.group
            || u["is_channel"] != false
            || !u["is_forum"].is_boolean()
            || u["is_direct_messages_group"] == true
            || n(&u["paid_message_star_count"]) != 0
            || !matches!(
                ty(&u["status"]),
                "chatMemberStatusMember"
                    | "chatMemberStatusAdministrator"
                    | "chatMemberStatusCreator"
                    | "chatMemberStatusRestricted"
            )
            || (ty(&u["status"]) == "chatMemberStatusRestricted"
                && u["status"]["is_member"] != true)
            || (ty(&u["status"]) == "chatMemberStatusCreator" && u["status"]["is_member"] != true)
        {
            return Err(forbidden());
        }
        if u["is_forum"] == true {
            self.topic_list(e);
            Ok(())
        } else {
            self.review(e, "group")
        }
    }

    fn topic_list(&mut self, e: &mut Engine) {
        let (date, message, topic) = self.topic_offset;
        self.request(e, Step::TopicList, json!({"@type":"getForumTopics","chat_id":self.target,
            "query":"","icon_custom_emoji_id":"0","exclude_open":false,"exclude_closed":true,
            "offset_date":date,"offset_message_id":message,"offset_forum_topic_id":topic,"limit":100}));
    }

    pub(super) fn choose_topic(&mut self, e: &mut Engine, c: &V) -> Checked {
        if c["page"] != self.topic_pages {
            return Ok(());
        }
        if c["cmd"] == "botInlineMoreTopics" {
            if self.topic_offset != (0, 0, 0) && self.topic_pages < TOPIC_PAGE_LIMIT {
                self.topic_list(e);
            }
            return Ok(());
        }
        let id = n(&c["topic"]);
        let name = self.topic_choices.get(&id).ok_or_else(unavailable)?.clone();
        self.destination_topic_id = id;
        self.destination_name = name;
        self.request(
            e,
            Step::ChosenTopic,
            json!({"@type":"getForumTopic","chat_id":self.target,"forum_topic_id":id}),
        );
        Ok(())
    }

    pub(super) fn topic_response(&mut self, e: &mut Engine, u: &V) -> Checked {
        if self.step == Step::ChosenTopic {
            let (id, name) = topic_info(u, self.target).ok_or_else(forbidden)?;
            if id != self.destination_topic_id
                || name != self.destination_name
                || !u["draft_message"].is_null()
            {
                return Err(forbidden());
            }
            return self.review(e, "group");
        }
        if ty(u) != "forumTopics" || !u["topics"].is_array() {
            return Err(unavailable());
        }
        self.topic_pages += 1;
        self.topic_choices.clear();
        let mut items = Vec::new();
        for topic in array(&u["topics"]).iter().take(100) {
            if let Some((id, name)) = topic_info(topic, self.target) {
                if topic["draft_message"].is_null() && !self.topic_choices.contains_key(&id) {
                    self.topic_choices.insert(id, name.clone());
                    items.push(json!({"id":id,"name":name}));
                }
            }
        }
        let offset = (
            n(&u["next_offset_date"]),
            n(&u["next_offset_message_id"]),
            n(&u["next_offset_forum_topic_id"]),
        );
        self.topic_offset = if offset == self.topic_offset {
            (0, 0, 0)
        } else {
            offset
        };
        let mut event = self.event("topics");
        event["topics"] = json!(items);
        event["page"] = json!(self.topic_pages);
        event["more"] =
            json!(self.topic_offset != (0, 0, 0) && self.topic_pages < TOPIC_PAGE_LIMIT);
        e.events.push(event);
        self.step = Step::ChooseTopic;
        Ok(())
    }
}
