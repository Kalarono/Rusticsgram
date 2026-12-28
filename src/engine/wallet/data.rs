use super::*;
use std::time::{SystemTime, UNIX_EPOCH};

const MAX_I53: i64 = 9_007_199_254_740_991;

pub(super) fn plain(value: &str, limit: usize) -> String {
    let clean: String = value
        .chars()
        .take(limit + 1)
        .map(|c| match c {
            '\u{061c}'
            | '\u{200e}'
            | '\u{200f}'
            | '\u{2028}'..='\u{202e}'
            | '\u{2066}'..='\u{2069}' => ' ',
            _ if c.is_control() => ' ',
            _ => c,
        })
        .collect();
    clip(clean.trim(), limit)
}

fn positive(v: &V) -> Option<i64> {
    v.as_i64().filter(|n| (1..=MAX_I53).contains(n))
}

fn timestamp(v: &V) -> Option<i64> {
    positive(v).filter(|n| i32::try_from(*n).is_ok())
}

pub(super) fn amount(v: &V) -> Option<(i64, i64)> {
    let stars = v["star_count"].as_i64()?;
    let nanos = v["nanostar_count"].as_i64()?;
    (ty(v) == "starAmount"
        && (-MAX_I53..=MAX_I53).contains(&stars)
        && (-999_999_999..=999_999_999).contains(&nanos)
        && (stars == 0 || nanos == 0 || stars.signum() == nanos.signum()))
    .then_some((stars, nanos))
}

fn price(v: &V) -> Option<(&str, i64)> {
    let currency = v["currency"].as_str()?;
    if currency.len() != 3 || !currency.bytes().all(|c| c.is_ascii_uppercase()) {
        return None;
    }
    Some((currency, positive(&v["amount"])?))
}

fn premium(index: usize, v: &V) -> Option<V> {
    let option = &v["payment_option"];
    if ty(v) != "premiumStatePaymentOption" || ty(option) != "premiumPaymentOption" {
        return None;
    }
    let (currency, amount) = price(option)?;
    let months = positive(&option["month_count"]).filter(|n| *n <= 120)?;
    let discount = option["discount_percentage"]
        .as_i64()
        .filter(|n| (0..=100).contains(n))?;
    let current = v["is_current"].as_bool()?;
    let upgrade = v["is_upgrade"].as_bool()?;
    Some(
        json!({"index":index,"currency":currency,"amount":amount,"months":months,
        "discount":discount,"current":current,"upgrade":upgrade}),
    )
}

fn pack(index: usize, v: &V) -> Option<V> {
    if ty(v) != "starPaymentOption" {
        return None;
    }
    let (currency, amount) = price(v)?;
    let stars = positive(&v["star_count"])?;
    let additional = v["is_additional"].as_bool()?;
    Some(
        json!({"index":index,"stars":stars,"currency":currency,"amount":amount,
        "additional":additional}),
    )
}

fn name(e: &Engine, id: i64) -> String {
    let chat = e.chats.get(&id).map(|v| s(&v["title"])).unwrap_or_default();
    let value = if chat.is_empty() && id > 0 {
        e.users.get(&id).map(String::as_str).unwrap_or_default()
    } else {
        chat
    };
    plain(value, 160)
}

fn transaction(e: &Engine, v: &V) -> Option<V> {
    if ty(v) != "starTransaction" {
        return None;
    }
    let date = timestamp(&v["date"])?;
    let (stars, nanos) = amount(&v["star_amount"])?;
    let refund = v["is_refund"].as_bool()?;
    let kind = &v["type"];
    let title = labels::transaction(kind);
    let peer = kind["chat_id"]
        .as_i64()
        .or_else(|| positive(&kind["user_id"]))
        .or_else(|| {
            ["sender_id", "owner_id"].iter().find_map(|field| {
                let sender = &kind[*field];
                match ty(sender) {
                    "messageSenderUser" => positive(&sender["user_id"]),
                    "messageSenderChat" => sender["chat_id"].as_i64(),
                    _ => None,
                }
            })
        })
        .filter(|id| (-MAX_I53..=MAX_I53).contains(id))
        .unwrap_or_default();
    let message = positive(&kind["message_id"])
        .or_else(|| positive(&kind["giveaway_message_id"]))
        .unwrap_or_default();
    Some(
        json!({"date":date,"stars":stars,"nanos":nanos,"refund":refund,
        "title":title,"peer":peer,"name":name(e,peer),"message":message}),
    )
}

fn subscription(e: &Engine, index: usize, v: &V) -> Option<Entry> {
    let price = &v["pricing"];
    if ty(v) != "starSubscription" || ty(price) != "starSubscriptionPricing" {
        return None;
    }
    let id = v["id"]
        .as_str()
        .filter(|s| !s.is_empty() && s.len() <= 4096)?;
    let chat = v["chat_id"]
        .as_i64()
        .filter(|id| *id != 0 && (-MAX_I53..=MAX_I53).contains(id))?;
    let expires = timestamp(&v["expiration_date"])?;
    let period = timestamp(&price["period"])?;
    let stars = positive(&price["star_count"])?;
    let canceled = v["is_canceled"].as_bool()?;
    let expiring = v["is_expiring"].as_bool()?;
    let mut title = name(e, chat);
    let kind = &v["type"];
    let enabled = match ty(kind) {
        "starSubscriptionTypeChannel" => chat < 0,
        "starSubscriptionTypeBot" => {
            let product = plain(s(&kind["title"]), 160);
            if !product.is_empty() {
                if title.is_empty() {
                    title = product;
                } else {
                    title = format!("{title} · {product}");
                }
            }
            chat > 0 && kind["is_canceled_by_bot"] == false
        }
        _ => false,
    };
    let now = SystemTime::now().duration_since(UNIX_EPOCH).ok()?.as_secs();
    let key = (e.me, id.to_owned());
    let editable = enabled
        && (expires as u64) > now
        && !e.wallet.editing.values().any(|entry| entry == &key)
        && !e.wallet.uncertain.contains(&key);
    let mut view = json!({"index":index,"chat":chat,"title":title,
        "expires":expires,"stars":stars,"period":period,"canceled":canceled,
        "expiring":expiring,"editable":editable});
    if (expires as u64) <= now {
        view["expired"] = json!(true);
    }
    if ty(kind) == "starSubscriptionTypeBot" && kind["is_canceled_by_bot"] == true {
        view["stoppedByBot"] = json!(true);
    }
    Some(Entry { id: key.1, view })
}

pub(super) fn entries(e: &Engine, section: &str, u: &V) -> Option<Vec<Entry>> {
    let rows = match (section, ty(u)) {
        ("history", "starTransactions") => &u["transactions"],
        ("subscriptions", "starSubscriptions") => &u["subscriptions"],
        ("premium", "premiumState") => &u["payment_options"],
        ("packs", "starPaymentOptions") => &u["options"],
        _ => return None,
    }
    .as_array()?;
    if rows.len() > 256 {
        return None;
    }
    let mut result = Vec::with_capacity(rows.len());
    let mut ids = HashSet::new();
    for (i, v) in rows.iter().enumerate() {
        let view = match section {
            "history" => transaction(e, v)?,
            "packs" => pack(i, v)?,
            "premium" => premium(i, v)?,
            "subscriptions" => {
                let entry = subscription(e, i, v)?;
                if !ids.insert(entry.id.clone()) {
                    return None;
                }
                result.push(entry);
                continue;
            }
            _ => return None,
        };
        result.push(Entry {
            id: String::new(),
            view,
        });
    }
    Some(result)
}
