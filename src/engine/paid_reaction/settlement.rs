use super::*;

// TDLib aggregates pending Stars per post. Keep ownership of that reservation
// until its result is known so an old cancellation can't erase a later one.
impl Flow {
    pub(super) fn reserve(&mut self, e: &mut Engine) -> Option<()> {
        let a = self.approved.as_ref()?;
        if a.quote != self.quote
            || a.quote.previous.count.checked_add(a.count)? > i64::from(i32::MAX)
        {
            return None;
        }
        let kind = if a.sender == 0 {
            json!({"@type":"paidReactionTypeAnonymous"})
        } else if a.sender == self.owner {
            json!({"@type":"paidReactionTypeRegular"})
        } else {
            json!({"@type":"paidReactionTypeChat","chat_id":a.sender})
        };
        self.request(
            e,
            Step::Adding,
            json!({"@type":"addPendingPaidMessageReaction","chat_id":self.chat,
            "message_id":self.id,"star_count":a.count,"type":kind}),
        );
        Some(())
    }

    fn remove(&mut self, e: &mut Engine) {
        self.request(
            e,
            Step::Removing,
            json!({"@type":"removePendingPaidMessageReactions",
            "chat_id":self.chat,"message_id":self.id}),
        );
    }

    fn read_receipt(&mut self, e: &mut Engine, step: Step) {
        self.request(
            e,
            step,
            json!({"@type":"getMessage","chat_id":self.chat,"message_id":self.id}),
        );
    }

    fn matches_receipt(&self, e: &Engine, u: &V) -> bool {
        let Some(a) = self.approved.as_ref() else {
            return false;
        };
        let mut current = Quote::default();
        current.message(self, e, u).is_some()
            && current.edit == a.quote.edit
            && current.post == a.quote.post
            && current.previous.count == a.quote.previous.count + a.count
            && current.previous.sender == a.sender
    }

    pub(super) fn settling(&self) -> bool {
        matches!(
            self.step,
            Step::Adding | Step::Pending | Step::Committing | Step::Verify | Step::Removing
        )
    }

    pub(super) fn interrupted(&mut self, e: &mut Engine, closed: bool) {
        if self.owner != e.me {
            // A profile replacement is not permission to clear pending Stars
            // on the next account, even if the same channel is visible there.
            if self.settling() {
                e.paid_reactions
                    .blocked
                    .insert((self.owner, self.chat, self.id));
            }
            return;
        }
        e.events
            .retain(|v| v["event"] != REQUEST || v["session"] != self.session);
        if matches!(self.step, Step::Committing | Step::Verify) {
            e.paid_reactions
                .blocked
                .insert((self.owner, self.chat, self.id));
            e.events.push(self.event("unknown"));
        } else if closed {
            e.events.push(self.event("closed"));
        } else {
            self.failure(e);
        }
        // A dropped reply must not stall unrelated posts. Keep just the
        // reservation key until a late add and its cleanup have both settled.
        if self.step == Step::Pending {
            self.remove(e);
        }
        if matches!(self.step, Step::Adding | Step::Removing) {
            let post = (self.owner, self.chat, self.id);
            e.paid_reactions.blocked.insert(post);
            e.paid_reactions.cleanup.insert(
                self.ticket,
                Cleanup {
                    post,
                    adding: self.step == Step::Adding,
                },
            );
        }
    }

    // Only the confirmed add can enter this state machine. An OK from commit
    // alone isn't proof of delivery: TDLib may discard a disallowed reaction.
    pub(super) fn settle(&mut self, e: &mut Engine, u: &V) -> bool {
        let ok = ty(u) == "ok";
        if self.owner != e.me {
            // Never mutate another account in response to a late acknowledgement.
            e.paid_reactions
                .blocked
                .insert((self.owner, self.chat, self.id));
            return false;
        }
        let current = !self.expired() && self.current(e);
        match self.step {
            Step::Adding if !ok => {
                self.failure(e);
                return false;
            }
            Step::Adding if current => self.read_receipt(e, Step::Pending),
            Step::Adding => self.remove(e),
            Step::Pending if current && self.matches_receipt(e, u) => {
                self.request(
                    e,
                    Step::Committing,
                    json!({"@type":"commitPendingPaidMessageReactions",
                    "chat_id":self.chat,"message_id":self.id}),
                );
            }
            Step::Pending => self.remove(e),
            Step::Committing if current && ok => self.read_receipt(e, Step::Verify),
            Step::Committing | Step::Verify => {
                let sent = self.step == Step::Verify && current && self.matches_receipt(e, u);
                if !sent {
                    // A retry could commit an earlier locally reserved amount as well.
                    e.paid_reactions
                        .blocked
                        .insert((self.owner, self.chat, self.id));
                }
                e.events
                    .push(self.event(if sent { "sent" } else { "unknown" }));
                return false;
            }
            Step::Removing => {
                if !ok {
                    e.paid_reactions
                        .blocked
                        .insert((self.owner, self.chat, self.id));
                }
                if ok {
                    self.failure(e);
                } else {
                    e.events.push(self.event("unknown"));
                }
                return false;
            }
            _ => return false,
        }
        true
    }
}
