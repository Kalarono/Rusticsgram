use super::*;
use std::borrow::Cow;

// chat.permissions describes ordinary members, not the current user's role.
// Keep overrides scoped to the open chat; forwarding still needs the defaults.
#[derive(Default)]
pub(super) struct ComposerAccess {
    opened: u64,
    role: Option<Role>,
    connection: u64,
    boost: Boost,
}

#[derive(Default, PartialEq)]
enum Boost {
    #[default]
    Unknown,
    Pending(u64),
    Failed(u64),
    Known(bool),
}

enum Role {
    Member,
    Manager,
    ChannelPublisher,
    Restricted(V),
    ReadOnly,
}

impl Engine {
    pub(super) fn open_composer(&mut self) {
        self.composer.opened = self.generation;
        let chat = &self.chats[&self.chat];
        let group = n(&chat["supergroup"]);
        let basic = n(&chat["basicGroup"]);
        if group > 0 && chat["channel"] == true {
            self.send(json!({"@type":"getSupergroup","supergroup_id":group,
                "@extra":["composerGroup",self.generation]}));
            return;
        }
        if basic > 0 {
            self.send(json!({"@type":"getBasicGroup","basic_group_id":basic,
                "@extra":["composerGroup",self.generation]}));
        }
    }

    pub(super) fn composer_response(&mut self, u: &V) -> bool {
        let extra = &u["@extra"];
        let tag = s(&extra[0]);
        if !matches!(tag, "forumCheck" | "composerGroup" | "composerBoost") {
            return false;
        }
        // A live update takes precedence over an earlier lookup. Topic changes
        // change the history generation, but keep the same group membership.
        if self.chat != 0 && extra[1] == self.composer.opened {
            if tag == "composerBoost" {
                let Some(attempt) = extra[3].as_u64() else {
                    return true;
                };
                if self.composer.boost != Boost::Pending(attempt) {
                    return true;
                }
                if ty(u) == "supergroupFullInfo" {
                    self.composer_boost(n(&extra[2]), u);
                } else {
                    self.composer.boost = Boost::Failed(attempt);
                    // The connection may already have recovered before this error arrived.
                    self.dirty_history |= self.composer.connection != attempt;
                }
            } else if self.composer.role.is_none() {
                self.composer_group(u);
            }
        }
        tag != "forumCheck"
    }

    pub(super) fn composer_group(&mut self, group: &V) {
        let Some(chat) = self.chats.get(&self.chat) else {
            return;
        };
        let kind = ty(group);
        let id = n(&group["id"]);
        if !matches!(kind, "basicGroup" | "supergroup") || id <= 0 || id != n(&chat[kind]) {
            return;
        }
        let status = &group["status"];
        if chat["channel"] == true {
            // Posting inline results never unlocks the ordinary text composer.
            let publish = kind == "supergroup"
                && group["is_channel"] == true
                && group["is_direct_messages_group"] != true
                && n(&group["paid_message_star_count"]) == 0
                && match ty(status) {
                    "chatMemberStatusCreator" => status["is_member"] == true,
                    "chatMemberStatusAdministrator" => {
                        status["rights"]["can_post_messages"] == true
                    }
                    _ => false,
                };
            self.composer.role = Some(if publish {
                Role::ChannelPublisher
            } else {
                Role::ReadOnly
            });
            self.dirty_history = true;
            return;
        }
        if group["is_channel"] == true {
            return;
        }
        let guests = kind == "supergroup" && group["join_to_send_messages"] == false;
        let role = if kind == "basicGroup"
            && (group["is_active"] != true || n(&group["upgraded_to_supergroup_id"]) != 0)
        {
            Role::ReadOnly
        } else {
            match ty(status) {
                "chatMemberStatusCreator" if status["is_member"] != true => Role::ReadOnly,
                "chatMemberStatusCreator" | "chatMemberStatusAdministrator"
                    if group["is_direct_messages_group"] != true =>
                {
                    Role::Manager
                }
                _ if group["is_broadcast_group"] == true => Role::ReadOnly,
                "chatMemberStatusLeft" if guests => Role::Member,
                "chatMemberStatusRestricted" if status["is_member"] == true || guests => {
                    Role::Restricted(status["permissions"].clone())
                }
                "chatMemberStatusMember"
                | "chatMemberStatusAdministrator"
                | "chatMemberStatusCreator" => Role::Member,
                "chatMemberStatusRestricted"
                | "chatMemberStatusBanned"
                | "chatMemberStatusLeft" => Role::ReadOnly,
                _ => return,
            }
        };
        self.composer.role = Some(role);
        self.dirty_history = true;
    }

    pub(super) fn composer_reconnected(&mut self) {
        self.composer.connection += 1;
        if self.composer.role.is_some()
            && matches!(self.composer.boost, Boost::Unknown | Boost::Failed(_))
        {
            self.dirty_history = true;
        }
    }

    pub(super) fn check_composer_boost(&mut self) {
        let attempt = self.composer.connection;
        match self.composer.boost {
            Boost::Unknown => {}
            Boost::Failed(previous) if previous != attempt => {}
            _ => return,
        }
        let Some(chat) = self.chats.get(&self.chat) else {
            return;
        };
        let id = n(&chat["supergroup"]);
        if id > 0
            && self.connection_available()
            && matches!(self.composer.role, Some(Role::Member | Role::Restricted(_)))
            && (chat["write"] == false || !array(&chat["deniedMedia"]).is_empty())
        {
            self.composer.boost = Boost::Pending(attempt);
            self.send(json!({"@type":"getSupergroupFullInfo","supergroup_id":id,
                "@extra":["composerBoost",self.composer.opened,id,attempt]}));
        }
    }

    pub(super) fn composer_boost(&mut self, id: i64, info: &V) {
        if id > 0
            && self
                .chats
                .get(&self.chat)
                .is_some_and(|c| n(&c["supergroup"]) == id)
        {
            let count = n(&info["unrestrict_boost_count"]);
            self.composer.boost = Boost::Known(count > 0 && n(&info["my_boost_count"]) >= count);
            self.dirty_history = true;
        }
    }

    pub(super) fn composer_chat(&self) -> Option<Cow<'_, V>> {
        let mut row = Cow::Borrowed(self.chats.get(&self.chat)?);
        let boosted = self.composer.boost == Boost::Known(true);
        match (&self.composer.role, boosted) {
            (Some(Role::Manager), _) | (Some(Role::Member), true) => {
                let chat = row.to_mut();
                chat["write"] = json!(true);
                chat["mediaOnly"] = V::Null;
                chat["deniedMedia"] = json!([]);
            }
            (Some(Role::ChannelPublisher), _) => {
                let chat = row.to_mut();
                chat["inlinePost"] = json!(true);
                chat["write"] = json!(false);
                chat["mediaOnly"] = V::Null;
            }
            (Some(Role::ReadOnly), _) => {
                let chat = row.to_mut();
                chat["write"] = json!(false);
                chat["mediaOnly"] = V::Null;
            }
            (Some(Role::Restricted(personal)), _) => {
                // Boosts lift group defaults, never personal restrictions.
                let mut permissions = personal.clone();
                if !boosted {
                    if row["write"] == false {
                        permissions["can_send_basic_messages"] = json!(false);
                    }
                    for key in array(&row["deniedMedia"]) {
                        permissions[s(key)] = json!(false);
                    }
                }
                let chat = row.to_mut();
                chat["write"] = json!(permissions["can_send_basic_messages"] == true);
                chat["mediaOnly"] = media_only_permissions(chat, &permissions);
                chat["deniedMedia"] = denied_media(&permissions);
            }
            _ => {}
        }
        Some(row)
    }
}
