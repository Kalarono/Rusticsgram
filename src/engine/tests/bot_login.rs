use super::*;

const SITE: &str = "https://shop.example.org/login";
const SIGNED: &str = "https://shop.example.org/finish?auth=private-value";

fn dialog(url: &str) -> (Engine, V) {
    let mut e = active();
    e.me = 18;
    open(&mut e, 77);
    let mut m = msg(77, 42);
    m["reply_markup"] = json!({"@type":"replyMarkupInlineKeyboard","rows":[[
        {"text":"Sign in","type":{"@type":"inlineKeyboardButtonTypeLoginUrl","id":0,"url":url}}
    ]]});
    post(&mut e, m);
    e.flush();
    e.requests.clear();
    let press = json!({"cmd":"inlineButton","chat":77,"id":42,"generation":e.generation,"loginAttempt":1,
        "row":0,"column":0,"button":e.history.rows[&42]["inlineKeyboard"][0][0]});
    (e, press)
}

fn answer(e: &mut Engine, method: &str, mut value: V) {
    let req = e.requests.pop().expect("expected TDLib request");
    assert_eq!(ty(&req), method);
    assert_eq!(req["chat_id"], 77);
    assert_eq!(req["message_id"], 42);
    assert_eq!(req["button_id"], 0);
    assert!(!req.to_string().contains("auth="));
    value["@extra"] = req["@extra"].clone();
    e.update(&value);
}

fn info() -> V {
    json!({"@type":"loginUrlInfoRequestConfirmation","domain":"shop.example.org","url":SITE,"bot_user_id":55,"request_write_access":true})
}

fn prompt(e: &mut Engine, press: &V, response: V) -> V {
    e.command(press);
    answer(e, "getLoginUrlInfo", response);
    assert!(e.requests.is_empty());
    let events = e.flush();
    let review = events
        .iter()
        .find(|ev| ev["login"]["action"] == "review")
        .expect("consent dialog");
    assert!(!events.iter().any(|ev| ev.to_string().contains("auth=")));
    assert_eq!(review["event"], "inlineAnswer");
    assert_eq!(review["source"]["button"], press["button"]);
    assert_eq!(review["login"]["domain"], "shop.example.org");
    assert_eq!(review["login"]["owner"], 18);
    assert!(n(&review["login"]["serial"]) > 0);
    review["login"].clone()
}

#[test]
fn login_button_asks_first_and_opens_only_the_approved_site() {
    for grant in [false, true] {
        let (mut e, press) = dialog(SITE);
        assert_eq!(press["button"]["value"], SITE);
        assert_eq!(press["button"]["buttonId"], 0);
        let login = prompt(&mut e, &press, info());
        assert_eq!(login["mode"], "login");
        assert_eq!(login["bot"], 55);
        assert_eq!(login["requestWrite"], true);
        let mut consent =
            json!({"cmd":"botLoginConfirm","serial":login["serial"],"attempt":login["attempt"]});
        if grant {
            consent["allowWrite"] = json!(true);
        }
        e.command(&consent);
        e.command(&consent);
        assert_eq!(e.requests.len(), 1);
        assert_eq!(e.requests[0]["allow_write_access"], grant);
        answer(
            &mut e,
            "getLoginUrl",
            json!({"@type":"httpUrl","url":SIGNED}),
        );
        let result = e.flush();
        let launch = result
            .iter()
            .find(|ev| ev["login"]["action"] == "open")
            .unwrap();
        assert_eq!(launch["login"]["serial"], login["serial"]);
        assert_eq!(launch["login"]["url"], SIGNED);
        e.command(&consent);
        assert!(e.requests.is_empty());
        assert!(e.flush().iter().all(|ev| ev["login"].is_null()));
    }
}

fn confirm(login: &V) -> V {
    json!({"cmd":"botLoginConfirm","serial":login["serial"],"attempt":login["attempt"],"allowWrite":true})
}

#[test]
fn the_bot_cannot_acquire_unrequested_write_access() {
    let (mut e, press) = dialog(SITE);
    let mut readonly = info();
    readonly["request_write_access"] = json!(false);
    let login = prompt(&mut e, &press, readonly);
    e.command(&confirm(&login));
    assert_eq!(e.requests[0]["allow_write_access"], false);
}

#[test]
fn ready_and_fallback_urls_still_require_a_new_user_action() {
    for skip in [true, false] {
        let (mut e, press) = dialog(SITE);
        let login = prompt(
            &mut e,
            &press,
            json!({"@type":"loginUrlInfoOpen","url":SIGNED,"skip_confirmation":skip}),
        );
        assert_eq!(login["mode"], "direct");
        assert_eq!(login["requestWrite"], false);
        e.command(&confirm(&login));
        assert!(e.requests.is_empty());
        assert_eq!(e.flush()[0]["login"]["url"], SIGNED);
    }
    for failure in ["getLoginUrl", "getLoginUrlInfo"] {
        let (mut e, press) = dialog(SITE);
        let error = json!({"@type":"error","code":503,"message":"private-value"});
        let link = if failure == "getLoginUrl" {
            let login = prompt(&mut e, &press, info());
            let old = confirm(&login);
            e.command(&old);
            answer(&mut e, failure, error);
            let mut events = e.flush();
            assert_eq!(events.len(), 1);
            let review = events.pop().unwrap();
            assert_eq!(review["login"]["action"], "review");
            assert!(review["login"]["url"].is_null());
            assert_ne!(review["login"]["serial"], login["serial"]);
            e.command(&old);
            assert!(e.flush().is_empty());
            review["login"].clone()
        } else {
            prompt(&mut e, &press, error)
        };
        assert_eq!(link["mode"], "link");
        assert_eq!(link["requestWrite"], false);
        e.command(&confirm(&link));
        assert!(e.requests.is_empty());
        assert_eq!(e.flush()[0]["login"]["url"], SITE);
    }
}

#[test]
fn login_timeouts_cancel_the_right_attempt_at_either_stage() {
    for confirmed in [false, true] {
        let (mut e, press) = dialog(SITE);
        if confirmed {
            let login = prompt(&mut e, &press, info());
            e.command(&confirm(&login));
        } else {
            e.command(&press);
        }
        e.command(&json!({"cmd":"botLoginCancel","attempt":press["loginAttempt"]}));
        if confirmed {
            answer(
                &mut e,
                "getLoginUrl",
                json!({"@type":"httpUrl","url":SIGNED}),
            );
        } else {
            answer(&mut e, "getLoginUrlInfo", info());
        }
        assert!(e.flush().iter().all(|v| v["login"].is_null()));
        assert!(e.bot_login.is_none());
        let mut next = press.clone();
        next["loginAttempt"] = json!(2);
        e.command(&next);
        e.command(&json!({"cmd":"botLoginCancel","attempt":press["loginAttempt"]}));
        answer(&mut e, "getLoginUrlInfo", info());
        assert!(e
            .flush()
            .iter()
            .any(|v| v["login"]["attempt"] == 2 && v["login"]["action"] == "review"));
    }
}

fn assert_login_failure(events: Vec<V>) {
    assert!(events
        .iter()
        .any(|v| v["login"]["action"] == "failed" && v["login"]["attempt"] == 1));
    assert!(events.iter().all(|v| v["login"].is_null()
        || (v["login"]["action"] == "failed" && v["login"]["url"].is_null())));
}

#[test]
fn reject_ambiguous_origins_and_replaced_signed_urls() {
    for site in [
        "http://shop.example.org",
        "tg://login?token=secret",
        "https://user@site.org/",
        "https://shop.example.org:2443/",
        "https://127.0.0.1/",
        "https://shop.example.org\\@evil.org/",
        "https://shop..example.org/",
        "https://shop.example.org./",
        "https://xn--bad-.example.org/",
        "https://%73hop.example.org/",
        "https://.org",
        "https://example.org/\u{202e}rlo",
    ] {
        let (mut e, button) = dialog(site);
        e.command(&button);
        assert!(e.requests.is_empty(), "{site}");
    }
    for domain in ["example.org", "another.org", "example.org@shop.example.org"] {
        let (mut e, press) = dialog(SITE);
        e.command(&press);
        let mut mismatch = info();
        mismatch["domain"] = json!(domain);
        answer(&mut e, "getLoginUrlInfo", mismatch);
        assert_login_failure(e.flush());
    }
    for url in [
        "https://other.example.org/?auth=abc",
        "https://shop.example.org@evil.org/",
        "https://shop.example.org.evil.org/",
        "http://shop.example.org/",
        "file:///tmp",
    ] {
        let (mut e, press) = dialog(SITE);
        let login = prompt(&mut e, &press, info());
        e.command(&confirm(&login));
        answer(&mut e, "getLoginUrl", json!({"@type":"httpUrl","url":url}));
        assert_login_failure(e.flush());
    }
}

#[test]
fn button_identity_and_session_are_required_until_the_signed_url_is_dispatched() {
    for change in 0..9 {
        let (mut e, press) = dialog(SITE);
        let login = prompt(&mut e, &press, info());
        if change == 0 {
            e.command(&json!({"cmd":"botLoginCancel","serial":login["serial"],"attempt":login["attempt"]}));
            e.command(&confirm(&login));
            assert!(e.requests.is_empty());
            continue;
        }
        e.command(&confirm(&login));
        let req = e.requests.pop().unwrap();
        let reply = json!({"@type":"httpUrl","url":SIGNED,"@extra":req["@extra"]});
        if change == 8 {
            e.update(&reply);
        }
        match change{
            1=>{e.me+=1;},
            2=>{open(&mut e,55);},
            3=>{e.command(&json!({"cmd":"foreground","active":false}));e.foreground=true;},
            4=>e.history.rows.get_mut(&42).unwrap()["inlineKeyboard"][0][0]["buttonId"]=json!(2),
            5=>e.history.rows.get_mut(&42).unwrap()["ephemeral"]=json!(true),
            6=>{e.command(&press);},
            7=>{e.chats.get_mut(&77).unwrap()["secret"]=json!(52);},
            _=>e.update(&json!({"@type":"updateMessageEdited","chat_id":77,"message_id":42,"reply_markup":null})),
        }
        e.update(&reply);
        assert!(
            !e.flush().iter().any(|ev| ev.to_string().contains("auth=")),
            "late URL after {change}"
        );
    }
}

#[test]
fn login_button_id_is_never_taken_from_an_untrusted_click() {
    let (mut e, mut press) = dialog(SITE);
    press["button"]["buttonId"] = json!(1);
    e.command(&press);
    assert!(e.requests.is_empty());
    let (mut e, press) = dialog(SITE);
    e.history.rows.get_mut(&42).unwrap()["spoiler"] = json!(true);
    e.command(&press);
    assert!(e.requests.is_empty());
}

#[test]
fn login_accepts_the_standard_https_port_and_excludes_local_or_ambiguous_suffixes() {
    assert_eq!(
        bot_https_host("HTTPS://SHOP.example.org:443/path").as_deref(),
        Some("shop.example.org")
    );
    assert_eq!(
        bot_https_host("https://example.xn--p1ai/path").as_deref(),
        Some("example.xn--p1ai")
    );
    for v in [
        "https://service.local",
        "https://site.test/path",
        "https://dev.localhost",
        "https://a.internal",
        "https://abc.0xf1/",
        "https://example.invalid/",
        "https://s.a",
        "https://site.org:99999999999/",
        "https://site.org:0443/path",
        "https://site.org/%xx",
    ] {
        assert!(bot_https_host(v).is_none(), "unexpected origin {v}");
    }
}
