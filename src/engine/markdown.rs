use serde_json::{json, Value};

// Offsets are measured in UTF-16 code units, as required by TDLib.
pub fn formatted(input: &str, enabled: bool, quotes: bool) -> Value {
    if !enabled {
        return json!({"@type":"formattedText","text":input,"entities":[]});
    }
    let mut p = Parser {
        text: String::new(),
        entities: Vec::new(),
        offset: 0,
        quotes,
    };
    p.parse(input, 0);
    // Only style entities may enclose or be enclosed by other entity kinds.
    // Reject invalid child entities while retaining the visible text.
    p.entities.sort_by_key(|e| {
        (
            e["offset"].as_u64().unwrap_or(0),
            std::cmp::Reverse(e["length"].as_u64().unwrap_or(0)),
        )
    });
    let mut valid: Vec<Value> = Vec::new();
    let mut ancestors: Vec<usize> = Vec::new();
    for entity in p.entities {
        let kind = entity["type"]["@type"].as_str().unwrap_or("");
        let style = |k: &str| {
            matches!(
                k,
                "textEntityTypeBold"
                    | "textEntityTypeItalic"
                    | "textEntityTypeUnderline"
                    | "textEntityTypeStrikethrough"
                    | "textEntityTypeSpoiler"
            )
        };
        let start = entity["offset"].as_u64().unwrap_or(0);
        let end = start + entity["length"].as_u64().unwrap_or(0);
        let last = |outer: &Value| {
            outer["offset"].as_u64().unwrap_or(0) + outer["length"].as_u64().unwrap_or(0)
        };
        while ancestors.last().is_some_and(|&i| last(&valid[i]) <= start) {
            ancestors.pop();
        }
        let allowed = ancestors.iter().all(|&i| {
            let outer = &valid[i];
            let b = last(outer);
            let k = outer["type"]["@type"].as_str().unwrap_or("");
            end <= b
                && !matches!(
                    kind,
                    "textEntityTypeCode" | "textEntityTypePre" | "textEntityTypePreCode"
                )
                && !matches!(
                    k,
                    "textEntityTypeCode" | "textEntityTypePre" | "textEntityTypePreCode"
                )
                && (style(k) || style(kind))
        });
        if allowed {
            ancestors.push(valid.len());
            valid.push(entity);
        }
    }
    json!({"@type":"formattedText","text":p.text,"entities":valid})
}
struct Parser {
    text: String,
    entities: Vec<Value>,
    offset: usize,
    quotes: bool,
}
impl Parser {
    fn push(&mut self, s: &str) {
        self.offset += s.encode_utf16().count();
        self.text.push_str(s);
    }
    fn entity(&mut self, start: usize, kind: Value) {
        if self.offset > start {
            self.entities.push(
                json!({"@type":"textEntity","offset":start,"length":self.offset-start,"type":kind}),
            );
        }
    }
    fn parse(&mut self, s: &str, depth: usize) {
        if depth > 32 {
            self.push(s);
            return;
        }
        let mut i = 0;
        while i < s.len() {
            let tail = &s[i..];
            if let Some(stripped) = tail.strip_prefix('\\') {
                if let Some(ch) = stripped.chars().next() {
                    if ch.is_ascii_punctuation() {
                        self.push(&tail[1..1 + ch.len_utf8()]);
                        i += 1 + ch.len_utf8();
                        continue;
                    }
                }
            }
            if self.quotes && (i == 0 || s.as_bytes()[i - 1] == b'\n') && tail.starts_with("> ") {
                let end = tail.find('\n').unwrap_or(tail.len());
                let start = self.offset;
                self.parse(&tail[2..end], depth + 1);
                self.entity(start, json!({"@type":"textEntityTypeBlockQuote"}));
                i += end;
                continue;
            }
            if let Some(stripped) = tail.strip_prefix("```") {
                if let Some(end) = stripped.find("```") {
                    let body = &tail[3..3 + end];
                    let (lang, code) = body.split_once('\n').unwrap_or(("", body));
                    let start = self.offset;
                    self.push(code);
                    self.entity(
                        start,
                        json!({"@type":"textEntityTypePreCode","language":lang}),
                    );
                    i += 6 + end;
                    continue;
                }
            }
            if tail.starts_with('[') {
                if let Some(mid) = tail.find("](") {
                    if let Some(end) = tail[mid + 2..].find(')') {
                        let url = &tail[mid + 2..mid + 2 + end];
                        if url.starts_with("https://") || url.starts_with("http://") {
                            let start = self.offset;
                            self.parse(&tail[1..mid], depth + 1);
                            self.entity(start, json!({"@type":"textEntityTypeTextUrl","url":url}));
                            i += mid + 3 + end;
                            continue;
                        }
                    }
                }
            }
            let mut matched = false;
            for (mark, kind) in [
                ("**", "textEntityTypeBold"),
                ("__", "textEntityTypeItalic"),
                ("~~", "textEntityTypeStrikethrough"),
                ("++", "textEntityTypeUnderline"),
                ("||", "textEntityTypeSpoiler"),
                ("`", "textEntityTypeCode"),
                ("*", "textEntityTypeItalic"),
            ] {
                if !tail.starts_with(mark) {
                    continue;
                }
                if mark == "*"
                    && (tail.starts_with("**")
                        || tail[1..].chars().next().is_none_or(char::is_whitespace)
                        || s[..i]
                            .chars()
                            .next_back()
                            .is_some_and(char::is_alphanumeric))
                {
                    continue;
                }
                let rest = &tail[mark.len()..];
                let mut search = 0;
                while let Some(pos) = rest[search..].find(mark) {
                    let end = search + pos;
                    if end > 0
                        && (mark != "*"
                            || (!rest[..end]
                                .chars()
                                .next_back()
                                .is_some_and(char::is_whitespace)
                                && !rest[end + 1..]
                                    .chars()
                                    .next()
                                    .is_some_and(char::is_alphanumeric)))
                        && rest[..end]
                            .bytes()
                            .rev()
                            .take_while(|b| *b == b'\\')
                            .count()
                            % 2
                            == 0
                    {
                        let start = self.offset;
                        if mark == "`" {
                            self.push(&rest[..end]);
                        } else {
                            self.parse(&rest[..end], depth + 1);
                        }
                        self.entity(start, json!({"@type":kind}));
                        i += 2 * mark.len() + end;
                        matched = true;
                        break;
                    }
                    search = end + mark.len();
                    if search >= rest.len() {
                        break;
                    }
                }
                if matched {
                    break;
                }
            }
            if !matched {
                let ch = tail.chars().next().unwrap();
                self.push(&tail[..ch.len_utf8()]);
                i += ch.len_utf8();
            }
        }
    }
}
#[cfg(test)]
mod tests {
    use super::formatted;
    use serde_json::json;
    #[test]
    fn utf16_and_nested_entities() {
        let v = formatted("😀 **bold __italic__**", true, true);
        assert_eq!(v["text"], "😀 bold italic");
        assert_eq!(v["entities"][0]["offset"], 3);
        assert_eq!(v["entities"][0]["length"], 11);
        assert_eq!(v["entities"][1]["offset"], 8);
    }
    #[test]
    fn disabled_and_unmatched_are_literal() {
        assert_eq!(formatted("**x**", false, true)["text"], "**x**");
        assert_eq!(
            formatted("unclosed **text", true, true)["text"],
            "unclosed **text"
        );
        assert_eq!(formatted("\\*x\\*", true, true)["entities"], json!([]));
    }
}
#[test]
fn markup_and_plain_text() {
    for (input, plain, kind) in [
        ("**bold**", "bold", "textEntityTypeBold"),
        ("__ital__", "ital", "textEntityTypeItalic"),
        ("*ital*", "ital", "textEntityTypeItalic"),
        ("~~cut~~", "cut", "textEntityTypeStrikethrough"),
        ("++under++", "under", "textEntityTypeUnderline"),
        ("||hidden||", "hidden", "textEntityTypeSpoiler"),
        ("`code`", "code", "textEntityTypeCode"),
        ("```rs\ncode```", "code", "textEntityTypePreCode"),
        (
            "[name](https://example.com)",
            "name",
            "textEntityTypeTextUrl",
        ),
        ("> quote", "quote", "textEntityTypeBlockQuote"),
    ] {
        let v = formatted(input, true, true);
        assert_eq!(v["text"], plain);
        assert_eq!(v["entities"][0]["type"]["@type"], kind);
    }
    for text in ["2 * 3 * 4", "file_name", "hello ** incomplete"] {
        assert_eq!(formatted(text, true, true)["text"], text);
    }
}
