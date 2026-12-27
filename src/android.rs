use crate::{model::s, transport::Transport};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use serde_json::{json, Value as V};
use std::sync::atomic::{AtomicI32, Ordering};
use std::{
    cell::RefCell,
    ffi::{c_char, CStr, CString},
    ptr,
};

#[link(name = "tdjson")]
extern "C" {
    fn td_create_client_id() -> i32;
    fn td_send(id: i32, request: *const c_char);
    fn td_receive(timeout: f64) -> *const c_char;
    fn td_execute(request: *const c_char) -> *const c_char;
}

// Native.step is confined to the single application-wide transport thread.
// td_receive's borrowed buffer is parsed before the next receive/execute.
thread_local! {
    static SESSION: RefCell<Option<Transport>> = const { RefCell::new(None) };
}
static ACTIVE: AtomicI32 = AtomicI32::new(0);

// td_send is thread-safe. Wake the blocking receiver only when UI work arrives.
#[no_mangle]
pub extern "system" fn Java_io_rustics_gram_Native_wake(_env: JNIEnv, _class: JClass) {
    let id = ACTIVE.load(Ordering::Acquire);
    if id != 0 {
        unsafe {
            td_send(
                id,
                c"{\"@type\":\"getOption\",\"name\":\"version\",\"@extra\":[\"quiet\"]}".as_ptr(),
            );
        }
    }
}

fn create_client() -> i32 {
    unsafe { td_create_client_id() }
}

fn send(client: i32, request: V) {
    if let Ok(request) = CString::new(request.to_string()) {
        unsafe { td_send(client, request.as_ptr()) }
    }
}

fn step(command: Option<V>, timeout: i32) -> Vec<V> {
    SESSION.with(|slot| {
        let mut state = slot.borrow_mut();
        if let Some(c) = command {
            if s(&c["cmd"]) == "start" && state.is_none() {
                unsafe {
                    td_execute(
                        c"{\"@type\":\"setLogVerbosityLevel\",\"new_verbosity_level\":0}".as_ptr(),
                    );
                }
                let id = create_client();
                ACTIVE.store(id, Ordering::Release);
                *state = Some(Transport::new(id, &c));
            } else if let Some(session) = state.as_mut() {
                session.command(c, create_client);
            }
        }
        let Some(session) = state.as_mut() else {
            return vec![];
        };
        session.send(send);
        for i in 0..96 {
            let time = if i == 0 && !session.has_events() {
                f64::from(timeout) / 1000.0
            } else {
                0.0
            };
            let ptr = unsafe { td_receive(time) };
            if ptr.is_null() {
                session.drained();
                break;
            }
            let bytes = unsafe { CStr::from_ptr(ptr) }.to_bytes();
            if let Ok(update) = serde_json::from_slice::<V>(bytes) {
                session.update(&update, create_client);
                if session.done() {
                    break;
                }
                session.send(send);
            }
        }
        let events = session.flush();
        ACTIVE.store(session.wake_id(), Ordering::Release);
        if session.done() {
            *state = None;
        } else {
            session.send(send);
        }
        events
    })
}

#[no_mangle]
pub extern "system" fn Java_io_rustics_gram_Native_step(
    mut env: JNIEnv,
    _class: JClass,
    command: JString,
    timeout: i32,
) -> jstring {
    let c = if command.is_null() {
        None
    } else {
        env.get_string(&command)
            .ok()
            .map(String::from)
            .and_then(|v| serde_json::from_str(&v).ok())
    };
    let events = step(c, timeout);
    if events.is_empty() {
        return ptr::null_mut();
    }
    env.new_string(json!(events).to_string())
        .map(|v| v.into_raw())
        .unwrap_or(ptr::null_mut())
}
