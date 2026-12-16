use super::*;

impl Engine {
    pub(super) fn sponsored_messages(&mut self, response: &V) {
        self.ads.clear();
        self.ad_interval = n(&response["messages_between"]).max(0) as usize;
        let limit = 1 + WINDOW.checked_div(self.ad_interval).unwrap_or_default();
        for ad in array(&response["messages"]).iter().take(limit) {
            let c = &ad["content"];
            let (kind, file) = match ty(c) {
                "messageText" => ("", &V::Null),
                "messagePhoto" => ("photo", photo(&c["photo"])),
                "messageVideo" => ("video", &c["video"]["video"]),
                "messageAnimation" if s(&c["animation"]["mime_type"]) == "image/gif" => {
                    ("photo", &c["animation"]["animation"])
                }
                "messageAnimation" => ("video", &c["animation"]["animation"]),
                _ => continue,
            };
            let id = n(&ad["message_id"]);
            let sponsor = &ad["sponsor"];
            let logo = photo(&sponsor["photo"]);
            let mut fields = Vec::new();
            if !kind.is_empty() {
                fields.push(("asset", file));
            }
            if !sponsor["photo"].is_null() {
                fields.push(("logo", logo));
            }
            if fields.iter().any(|(_, f)| n(&f["id"]) <= 0) {
                continue;
            }
            let mut card = json!({"id":id,"chat":self.chat,"ad":true,"title":s(&ad["title"]),"url":s(&sponsor["url"]),
                "recommended":ad["is_recommended"]==true,"button":s(&ad["button_text"]),
                "info":s(&sponsor["info"]),"extra":s(&ad["additional_info"]),"kind":kind,
                "text":if kind.is_empty(){s(&c["text"]["text"])}else{s(&c["caption"]["text"])},
                "waiting":fields.len()
            });
            for (field, f) in fields {
                let key = n(&f["id"]);
                if f["local"]["is_downloading_completed"] == true
                    && !s(&f["local"]["path"]).is_empty()
                {
                    card[field] = f["local"]["path"].clone();
                    card["waiting"] = json!(n(&card["waiting"]) - 1);
                } else {
                    self.send(json!({"@type":"downloadFile","file_id":key,"priority":3,
                        "offset":0,"limit":0,"synchronous":true,
                        "@extra":["adFile",self.generation,id,field]}));
                }
            }
            self.ads.push(card);
        }
        self.dirty_history = true;
    }

    pub(super) fn sponsored_file(&mut self, response: &V) {
        let id = n(&response["@extra"][2]);
        let field = s(&response["@extra"][3]);
        if ty(response) != "file"
            || response["local"]["is_downloading_completed"] != true
            || s(&response["local"]["path"]).is_empty()
            || !matches!(field, "asset" | "logo")
        {
            return;
        }
        if let Some(card) = self
            .ads
            .iter_mut()
            .find(|ad| n(&ad["id"]) == id && ad[field].is_null())
        {
            card[field] = response["local"]["path"].clone();
            card["waiting"] = json!(n(&card["waiting"]) - 1);
            self.dirty_history = true;
        }
    }

    pub(super) fn valid_ad(&self, c: &V) -> bool {
        self.foreground
            && self.chat != 0
            && n(&c["chat"]) == self.chat
            && self
                .ads
                .iter()
                .any(|ad| n(&ad["waiting"]) == 0 && n(&ad["id"]) == n(&c["id"]))
    }

    // Work back from the newest message. A zero interval means exactly one slot at the end.
    pub(super) fn timeline(&self) -> Vec<&V> {
        let mut rows: Vec<_> = self.history.rows.values().collect();
        if self.history.detached || self.history.loading && rows.is_empty() {
            return rows;
        }
        let mut position = rows.len();
        for card in self.ads.iter().filter(|ad| n(&ad["waiting"]) == 0) {
            rows.insert(position, card);
            if self.ad_interval == 0 || position <= self.ad_interval {
                break;
            }
            position -= self.ad_interval;
        }
        rows
    }
}
