use serde_json::{json, Value};
use std::ops::Range;

// Offsets are measured in UTF-16 code units, as required by TDLib.
pub fn formatted(input: &str, enabled: bool, quotes: bool) -> Value {
    with_custom_emoji(input, enabled, quotes, Vec::new())
}

pub fn with_custom_emoji(input: &str, enabled: bool, quotes: bool, emoji: Vec<Value>) -> Value {
    if !enabled {
        return json!({"@type":"formattedText","text":input,"entities":emoji});
    }
    let mut p = Parser {
        text: String::new(),
        entities: Vec::new(),
        offset: 0,
        quotes,
        copied: (!emoji.is_empty()).then(Vec::new),
    };
    p.parse(input, 0, 0);
    if let Some(copied) = p.copied.take() {
        let mut bytes = Vec::new();
        for (byte, ch) in input.char_indices() {
            bytes.extend(std::iter::repeat_n(byte, ch.len_utf16()));
        }
        bytes.push(input.len());
        for mut entity in emoji {
            let offset = entity["offset"].as_u64().unwrap() as usize;
            let length = entity["length"].as_u64().unwrap() as usize;
            let (start, end) = (bytes[offset], bytes[offset + length]);
            if let Some((source, output)) = copied
                .iter()
                .find(|(source, _)| source.start <= start && end <= source.end)
            {
                entity["offset"] =
                    json!(output + input[source.start..start].encode_utf16().count());
                p.entities.push(entity);
            }
        }
    }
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

fn link_url(s: &str) -> Option<&str> {
    if !s.starts_with("https://") && !s.starts_with("http://") {
        return None;
    }
    let mut depth = 0;
    for (i, ch) in s.char_indices() {
        match ch {
            '(' => depth += 1,
            ')' if depth == 0 => return Some(&s[..i]),
            ')' => depth -= 1,
            c if c.is_whitespace() => return None,
            _ => {}
        }
    }
    None
}

struct Parser {
    text: String,
    entities: Vec<Value>,
    offset: usize,
    quotes: bool,
    copied: Option<Vec<(Range<usize>, usize)>>,
}
impl Parser {
    fn push(&mut self, s: &str, source: usize) {
        if let Some(copied) = &mut self.copied {
            if let Some((range, _)) = copied.last_mut().filter(|(range, _)| range.end == source) {
                range.end += s.len();
            } else {
                copied.push((source..source + s.len(), self.offset));
            }
        }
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
    fn parse(&mut self, s: &str, source: usize, depth: usize) {
        if depth > 32 {
            self.push(s, source);
            return;
        }
        let mut i = 0;
        while i < s.len() {
            let tail = &s[i..];
            if let Some(stripped) = tail.strip_prefix('\\') {
                if let Some(ch) = stripped.chars().next() {
                    if ch.is_ascii_punctuation() {
                        self.push(&tail[1..1 + ch.len_utf8()], source + i + 1);
                        i += 1 + ch.len_utf8();
                        continue;
                    }
                }
            }
            if self.quotes && (i == 0 || s.as_bytes()[i - 1] == b'\n') && tail.starts_with("> ") {
                let end = tail.find('\n').unwrap_or(tail.len());
                let start = self.offset;
                self.parse(&tail[2..end], source + i + 2, depth + 1);
                self.entity(start, json!({"@type":"textEntityTypeBlockQuote"}));
                i += end;
                continue;
            }
            if let Some(stripped) = tail.strip_prefix("```") {
                if let Some(end) = stripped.find("```") {
                    let body = &tail[3..3 + end];
                    let (lang, code) = body.split_once('\n').unwrap_or(("", body));
                    let start = self.offset;
                    self.push(code, source + i + 3 + body.len() - code.len());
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
                    if let Some(url) = link_url(&tail[mid + 2..]) {
                        let start = self.offset;
                        self.parse(&tail[1..mid], source + i + 1, depth + 1);
                        self.entity(start, json!({"@type":"textEntityTypeTextUrl","url":url}));
                        i += mid + 3 + url.len();
                        continue;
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
                            self.push(&rest[..end], source + i + mark.len());
                        } else {
                            self.parse(&rest[..end], source + i + mark.len(), depth + 1);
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
                self.push(&tail[..ch.len_utf8()], source + i);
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
    fn link_keeps_parentheses_in_url() {
        let v = formatted(
            "🦀 [Rust](https://en.wikipedia.org/wiki/Rust_(programming_language)), **read more**",
            true,
            true,
        );
        assert_eq!(v["text"], "🦀 Rust, read more");
        let link = &v["entities"][0];
        assert_eq!(link["type"]["@type"], "textEntityTypeTextUrl");
        assert_eq!(
            link["type"]["url"],
            "https://en.wikipedia.org/wiki/Rust_(programming_language)"
        );
        assert_eq!(link["offset"], 3);
        assert_eq!(link["length"], 4);
        assert_eq!(v["entities"][1]["offset"], 9);
    }

    #[test]
    fn unclosed_link_does_not_consume_following_text() {
        let v = formatted(
            "([bad](https://example.org/a(b) and [ok](http://example.org/путь%20c(d(e))))",
            true,
            true,
        );
        assert_eq!(v["text"], "([bad](https://example.org/a(b) and ok)");
        assert_eq!(v["entities"].as_array().unwrap().len(), 1);
        assert_eq!(
            v["entities"][0]["type"]["url"],
            "http://example.org/путь%20c(d(e))"
        );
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
