use std::cell::Cell;

thread_local! {
    // The JNI session and its messages live on the same transport thread.
    static ENGLISH: Cell<bool> = const { Cell::new(false) };
}

pub(crate) fn set(code: &str) -> bool {
    let next = code == "en";
    ENGLISH.replace(next) != next
}

pub(crate) fn english() -> bool {
    ENGLISH.get()
}

pub(crate) fn alternate(f: impl FnOnce() -> String) -> String {
    let previous = english();
    ENGLISH.set(!previous);
    let result = f();
    ENGLISH.set(previous);
    result
}

// Translate code-owned labels before combining them with names, captions or other
// Telegram content. Both format strings are checked by the Rust compiler.
macro_rules! tr {
    ($ru:literal, $en:literal) => {
        if $crate::language::english() {
            $en
        } else {
            $ru
        }
    };
}

macro_rules! tr_format {
    ($ru:literal, $en:literal $(, $arg:expr)* $(,)?) => {
        if $crate::language::english() {
            format!($en $(, $arg)*)
        } else {
            format!($ru $(, $arg)*)
        }
    };
}
