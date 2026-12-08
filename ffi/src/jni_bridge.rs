//! JNI bindings for Android.
//!
//! Thin by design: this file only marshals between Kotlin types and the C ABI in
//! `lib.rs`. No game logic lives here, so the Kotlin side can be replaced
//! (Compose → Slint, or a second host) without touching the engine.
//!
//! Compiled only with `--features jni`, so desktop `cargo test` and the plain C
//! ABI build never pull in the JNI crate.
//!
//! Class: `com.example.schulte.engine.NativeEngine`
//!
//! ## Contract with Kotlin
//!
//! * Every method catches panics via the C ABI guard; a panic becomes
//!   `Err`-equivalent (a negative return / a `RuntimeException`), never a crash.
//! * `nativeNew` returns a `jlong` handle; `nativeFree` must be called exactly
//!   once (the Kotlin wrapper uses `AutoCloseable`).
//! * Strings are passed as `jstring`; the JNI layer owns all conversions.

#![cfg(feature = "jni")]

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jstring};
use jni::JNIEnv;

use schulte_core::game::GameSnapshot;
use schulte_core::store::Store;

use crate::{GameHandle, ERR_BUFFER_TOO_SMALL, ERR_NULL};

/// Clamp a JNI `size` argument into the engine's supported range.
///
/// `as u8` on an unbounded `jint` used to wrap `-1` into `255`, which made the
/// engine treat a board as 65025 cells and poisoned averages/stats. The core
/// already clamps to MIN_SIZE..=MAX_SIZE; mirror it here so every entry point
/// agrees, including the ones that convert `size` before reaching the core.
fn clamp_size(size: jint) -> u8 {
    size.clamp(
        schulte_core::grid::MIN_SIZE as jint,
        schulte_core::grid::MAX_SIZE as jint,
    ) as u8
}

/// Clear a pending JNI exception, if any, before returning to Kotlin.
///
/// When JNI calls (`new_*_array`, `set_*_region`, `new_object`, ...) fail they
/// leave an exception **pending** on the thread. Returning to Kotlin with that
/// exception still pending makes the next JNI call — or Kotlin's own
/// `?: throw EngineError` — crash the process instead of raising a catchable
/// error. Call this before every null return on a JNI failure path; the Kotlin
/// wrapper turns the null into its own `EngineError`.
fn clear_jni_exception(env: &JNIEnv) {
    let _ = env.exception_check();
    let _ = env.exception_clear();
}

/// Convert a Rust string into a Java string, or null on failure.
///
/// Returning null rather than throwing keeps the Kotlin call sites simple: they
/// already null-check the result.
fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    match env.new_string(s) {
        Ok(js) => js.into_raw(),
        Err(_) => {
            clear_jni_exception(env);
            std::ptr::null_mut()
        }
    }
}

/// Read a Java string into an owned Rust `String`. Null yields `""`.
///
/// A failed `get_string` leaves a pending exception; clearing it here keeps
/// the JVM state usable even though (for compatibility with existing callers)
/// the failure still degrades to an empty string. Callers handling a save
/// document should treat an empty result defensively.
fn from_jstring(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    match env.get_string(s) {
        Ok(js) => js.into(),
        Err(_) => {
            clear_jni_exception(env);
            String::new()
        }
    }
}

/// Create a game handle.
///
/// `nowMicrosProvider` is an optional Kotlin lambda used as the clock so the
/// host can freeze time while backgrounded. Passing null uses the Rust
/// monotonic clock.
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeNew(
    mut env: JNIEnv,
    _class: JClass,
    size: jint,
    rule_id: JString,
    seed: jlong,
    use_seed: jboolean,
) -> jlong {
    let rule = from_jstring(&mut env, &rule_id);
    let rule_c = match std::ffi::CString::new(rule) {
        Ok(c) => c,
        Err(_) => std::ffi::CString::new("asc").unwrap(),
    };

    // SAFETY: `rule_c` outlives the call; no host callback is supplied here, so
    // the engine uses its internal monotonic clock.
    let handle = unsafe {
        crate::schulte_game_new(
            clamp_size(size),
            rule_c.as_ptr(),
            seed as u64,
            i32::from(use_seed != 0),
            std::ptr::null_mut(),
            None,
        )
    };
    handle as jlong
}

/// Create a game handle with an explicit shuffle strength.
///
/// Separate from `nativeNew` so the existing symbol keeps its signature; the
/// Kotlin side calls this one when the user picks a shuffle mode.
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeNewWithShuffle(
    mut env: JNIEnv,
    _class: JClass,
    size: jint,
    rule_id: JString,
    shuffle_id: JString,
    seed: jlong,
    use_seed: jboolean,
) -> jlong {
    let rule = from_jstring(&mut env, &rule_id);
    let rule_c = match std::ffi::CString::new(rule) {
        Ok(c) => c,
        Err(_) => std::ffi::CString::new("asc").unwrap(),
    };
    let shuffle = from_jstring(&mut env, &shuffle_id);
    let shuffle_c = match std::ffi::CString::new(shuffle) {
        Ok(c) => c,
        Err(_) => std::ffi::CString::new("normal").unwrap(),
    };

    // SAFETY: both C strings outlive the call; no host callback is supplied.
    let handle = unsafe {
        crate::schulte_game_new_with_shuffle(
            clamp_size(size),
            rule_c.as_ptr(),
            shuffle_c.as_ptr(),
            seed as u64,
            i32::from(use_seed != 0),
            std::ptr::null_mut(),
            None,
        )
    };
    handle as jlong
}

/// Free a handle. Safe to call with 0.
///
/// # Safety
/// `handle` must come from `nativeNew` and not be used afterwards.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeFree(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    // SAFETY: contract above.
    unsafe { crate::schulte_game_free(handle as *mut GameHandle) };
}

/// Start the run timer.
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeBegin(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    if handle == 0 {
        return ERR_NULL;
    }
    // SAFETY: contract above.
    unsafe { crate::schulte_game_begin(handle as *mut GameHandle) }
}

/// Tap a cell. Returns the outcome code (0 correct, 1 wrong, 2 finished,
/// 3 ignored), or a negative error code.
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeTap(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    cell: jint,
) -> jint {
    if handle == 0 {
        return ERR_NULL;
    }
    let mut outcome: u8 = 255;
    let mut expected: u32 = 0;
    // SAFETY: contract above; out-params are stack locals.
    let rc = unsafe {
        crate::schulte_game_tap(
            handle as *mut GameHandle,
            cell.max(0) as u32,
            &mut outcome,
            &mut expected,
        )
    };
    if rc != crate::OK {
        return rc;
    }
    outcome as jint
}

fn empty_snapshot() -> GameSnapshot {
    GameSnapshot {
        size: 0,
        phase: 0,
        progress: 0,
        total: 0,
        errors: 0,
        elapsed_micros: 0,
        next_cell: u32::MAX,
    }
}

/// Snapshot packed into a `LongArray` of 7 entries:
/// `[size, phase, progress, total, errors, elapsedMicros, nextCell]`.
///
/// A flat array avoids allocating a Java object per frame (this is called on
/// every tap and on a 100 ms timer).
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeSnapshot(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jlongArray {
    let null = std::ptr::null_mut();
    if handle == 0 {
        return null;
    }
    let mut snap = empty_snapshot();
    // SAFETY: contract above.
    let rc = unsafe { crate::schulte_game_snapshot(handle as *const GameHandle, &mut snap) };
    if rc != crate::OK {
        return null;
    }

    let values: [jlong; 7] = [
        snap.size as jlong,
        snap.phase as jlong,
        snap.progress as jlong,
        snap.total as jlong,
        snap.errors as jlong,
        snap.elapsed_micros as jlong,
        if snap.next_cell == u32::MAX {
            -1
        } else {
            snap.next_cell as jlong
        },
    ];
    match env.new_long_array(7) {
        Ok(arr) => {
            if env.set_long_array_region(&arr, 0, &values).is_err() {
                clear_jni_exception(&env);
                return null;
            }
            arr.into_raw()
        }
        Err(_) => {
            clear_jni_exception(&env);
            null
        }
    }
}

/// Board values as a `ByteArray` of length `size * size`.
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeBoard(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jbyteArray {
    let null = std::ptr::null_mut();
    if handle == 0 {
        return null;
    }
    let mut snap = empty_snapshot();
    // SAFETY: contract above.
    if unsafe { crate::schulte_game_snapshot(handle as *const GameHandle, &mut snap) } != crate::OK
    {
        return null;
    }
    let total = (snap.size as usize) * (snap.size as usize);
    let mut buf = vec![0u8; total];
    // SAFETY: `buf` is `total` bytes, matching the contract.
    if unsafe { crate::schulte_game_board(handle as *const GameHandle, buf.as_mut_ptr(), total) }
        != crate::OK
    {
        return null;
    }
    let bytes: Vec<i8> = buf.into_iter().map(|b| b as i8).collect();
    match env.new_byte_array(total as i32) {
        Ok(arr) => {
            if env.set_byte_array_region(&arr, 0, &bytes).is_err() {
                clear_jni_exception(&env);
                return null;
            }
            arr.into_raw()
        }
        Err(_) => {
            clear_jni_exception(&env);
            null
        }
    }
}

/// Cleared bitmap as a `ByteArray` (1 = cleared).
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeCleared(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jbyteArray {
    let null = std::ptr::null_mut();
    if handle == 0 {
        return null;
    }
    let mut snap = empty_snapshot();
    // SAFETY: contract above.
    if unsafe { crate::schulte_game_snapshot(handle as *const GameHandle, &mut snap) } != crate::OK
    {
        return null;
    }
    let total = (snap.size as usize) * (snap.size as usize);
    let mut buf = vec![0u8; total];
    // SAFETY: `buf` is `total` bytes.
    if unsafe { crate::schulte_game_cleared(handle as *const GameHandle, buf.as_mut_ptr(), total) }
        != crate::OK
    {
        return null;
    }
    let bytes: Vec<i8> = buf.into_iter().map(|b| b as i8).collect();
    match env.new_byte_array(total as i32) {
        Ok(arr) => {
            if env.set_byte_array_region(&arr, 0, &bytes).is_err() {
                clear_jni_exception(&env);
                return null;
            }
            arr.into_raw()
        }
        Err(_) => {
            clear_jni_exception(&env);
            null
        }
    }
}

/// Whether the UI should blank this cell.
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeIsHidden(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    cell: jint,
) -> jboolean {
    if handle == 0 || cell < 0 {
        return 0;
    }
    // SAFETY: contract above.
    let rc = unsafe { crate::schulte_game_is_hidden(handle as *const GameHandle, cell as u32) };
    u8::from(rc == 1)
}

/// Append the finished run to `json`.
///
/// Returns a 2-element `Object[]`: `[updatedJson: String?, isNewBest: Boolean]`.
/// A flat array is used instead of a data class because the JNI layer has no
/// Kotlin class loader access by default.
///
/// Returns null on error; the Kotlin caller keeps its previous value.
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeRecord(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    json: JString,
    now_ms: jlong,
) -> jni::sys::jobjectArray {
    let null = std::ptr::null_mut();
    if handle == 0 {
        return null;
    }
    let current = from_jstring(&mut env, &json);
    let current_c = match std::ffi::CString::new(current.clone()) {
        Ok(c) => c,
        Err(_) => return null,
    };

    // Two-pass: ask for the required size, then allocate exactly once.
    let mut needed = 0usize;
    let mut is_best = 0u8;
    // SAFETY: `current_c` is live; passing a 0-length buffer is the documented
    // way to query the required size.
    let rc = unsafe {
        crate::schulte_store_record(
            handle as *const GameHandle,
            current_c.as_ptr(),
            std::ptr::null_mut(),
            0,
            &mut needed,
            &mut is_best,
            now_ms as u64,
        )
    };
    if rc != ERR_BUFFER_TOO_SMALL && rc != crate::OK {
        return null;
    }

    let mut buf = vec![0u8; needed + 1];
    // SAFETY: `buf` has `needed + 1` bytes, which the contract requires.
    let rc = unsafe {
        crate::schulte_store_record(
            handle as *const GameHandle,
            current_c.as_ptr(),
            buf.as_mut_ptr() as *mut std::ffi::c_char,
            buf.len(),
            &mut needed,
            &mut is_best,
            now_ms as u64,
        )
    };
    if rc != crate::OK {
        return null;
    }
    // The buffer is NUL-terminated by the callee.
    buf.truncate(needed);
    let json_out = match String::from_utf8(buf) {
        Ok(s) => s,
        Err(_) => return null,
    };

    // Build Object[2] = [String, Boolean].
    //
    // The element type MUST be java/lang/Object, not java/lang/String: the
    // array holds a String *and* a Boolean. Creating it as String[] and then
    // storing a Boolean throws ArrayStoreException at runtime — which the
    // Kotlin caller's broad catch swallowed, so every save failed silently and
    // no score was ever persisted.
    let element_cls = match env.find_class("java/lang/Object") {
        Ok(c) => c,
        Err(_) => {
            clear_jni_exception(&env);
            return null;
        }
    };
    let bool_cls = match env.find_class("java/lang/Boolean") {
        Ok(c) => c,
        Err(_) => {
            clear_jni_exception(&env);
            return null;
        }
    };
    let arr = match env.new_object_array(2, &element_cls, jni::objects::JObject::null()) {
        Ok(a) => a,
        Err(_) => {
            clear_jni_exception(&env);
            return null;
        }
    };
    let js = match env.new_string(json_out) {
        Ok(s) => s,
        Err(_) => {
            clear_jni_exception(&env);
            return null;
        }
    };
    if env.set_object_array_element(&arr, 0, &js).is_err() {
        clear_jni_exception(&env);
        return null;
    }
    let jb = match env.new_object(
        &bool_cls,
        "(Z)V",
        &[jni::objects::JValue::Bool(u8::from(is_best != 0))],
    ) {
        Ok(b) => b,
        Err(_) => {
            clear_jni_exception(&env);
            return null;
        }
    };
    if env.set_object_array_element(&arr, 1, &jb).is_err() {
        clear_jni_exception(&env);
        return null;
    }
    arr.into_raw()
}

/// Best recorded microseconds for `(ruleId, size)`, or -1.
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeBestMicros(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
    rule_id: JString,
    size: jint,
) -> jlong {
    let raw = from_jstring(&mut env, &json);
    let rule = from_jstring(&mut env, &rule_id);
    let (Ok(raw_c), Ok(rule_c)) = (std::ffi::CString::new(raw), std::ffi::CString::new(rule))
    else {
        return -1;
    };
    // SAFETY: both CStrings are live for the call.
    unsafe { crate::schulte_store_best_micros(raw_c.as_ptr(), rule_c.as_ptr(), clamp_size(size)) }
}

/// Repair/validate store JSON. Never fails for non-null input.
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeNormalize(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
) -> jstring {
    let raw = from_jstring(&mut env, &json);
    // Parsing is cheap and total; no FFI needed here.
    let store = Store::from_json_or_default(&raw);
    to_jstring(&mut env, &store.to_json())
}

/// Import CSV runs into an existing store document.
///
/// Returns the merged document JSON, or the input unchanged when the CSV has
/// nothing usable. The summary is appended as a **second line** prefixed with
/// `#imported=` so the caller gets both the new document and what happened
/// without a second JNI round-trip:
///
/// ```text
/// {"schemaVersion":2,...}
/// #imported=3;duplicates=1;skipped=0;rows=4
/// ```
///
/// The summary line is metadata, not JSON — the Kotlin side splits it off
/// before storing the document, so a malformed summary can never corrupt the
/// save file.
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeImportCsv(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
    csv: JString,
) -> jstring {
    let raw_json = from_jstring(&mut env, &json);
    let raw_csv = from_jstring(&mut env, &csv);

    let mut store = Store::from_json_or_default(&raw_json);
    let summary = store.import_csv(&raw_csv);
    let body = store.to_json();
    let meta = format!(
        "#imported={};duplicates={};skipped={};rows={};dropped={}",
        summary.imported, summary.duplicates, summary.skipped, summary.rows, summary.dropped
    );
    to_jstring(&mut env, &format!("{body}\n{meta}"))
}

/// Number of history entries, or -1 on failure.
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeHistoryLen(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
) -> jint {
    let raw = from_jstring(&mut env, &json);
    match Store::from_json(&raw) {
        Ok(s) => s.history.len() as jint,
        Err(_) => -1,
    }
}

/// Average microseconds per cell, or -1. Delegates to the C ABI so the formula
/// exists once, in Rust.
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeAverageMicros(
    _env: JNIEnv,
    _class: JClass,
    size: jint,
    elapsed_micros: jlong,
) -> jlong {
    crate::schulte_average_micros(clamp_size(size), elapsed_micros.max(0) as u64)
}

/// Engine version, for the about screen.
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    // SAFETY: `schulte_version` returns a static NUL-terminated string.
    let ptr = crate::schulte_version();
    let s = unsafe { std::ffi::CStr::from_ptr(ptr) }
        .to_str()
        .unwrap_or("unknown");
    to_jstring(&mut env, s)
}

/// Per-step cumulative micros, in tap order.
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeSteps(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jlongArray {
    if handle == 0 {
        return std::ptr::null_mut();
    }
    let mut needed = 0usize;
    // SAFETY: null buffer is the documented size probe.
    let rc = unsafe {
        crate::schulte_game_steps(
            handle as *const GameHandle,
            std::ptr::null_mut(),
            0,
            &mut needed,
        )
    };
    if rc != ERR_BUFFER_TOO_SMALL && rc != crate::OK {
        return std::ptr::null_mut();
    }
    let mut buf = vec![0u64; needed];
    if needed > 0 {
        // SAFETY: `buf` has exactly `needed` slots.
        let rc = unsafe {
            crate::schulte_game_steps(
                handle as *const GameHandle,
                buf.as_mut_ptr(),
                buf.len(),
                &mut needed,
            )
        };
        if rc != crate::OK {
            return std::ptr::null_mut();
        }
    }
    buf.truncate(needed);
    // JNI uses signed longs; micros never approach i64::MAX in practice.
    let wide: Vec<i64> = buf.iter().map(|&v| v as i64).collect();

    match env.new_long_array(needed as i32) {
        Ok(arr) => {
            if env.set_long_array_region(&arr, 0, &wide).is_err() {
                return std::ptr::null_mut();
            }
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

/// Cell index of each correct tap, in tap order.
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeTapOrder(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jintArray {
    if handle == 0 {
        return std::ptr::null_mut();
    }
    let mut needed = 0usize;
    // SAFETY: null buffer is the documented size probe.
    let rc = unsafe {
        crate::schulte_game_tap_order(
            handle as *const GameHandle,
            std::ptr::null_mut(),
            0,
            &mut needed,
        )
    };
    if rc != ERR_BUFFER_TOO_SMALL && rc != crate::OK {
        return std::ptr::null_mut();
    }
    let mut buf = vec![0u16; needed];
    if needed > 0 {
        // SAFETY: `buf` has exactly `needed` slots.
        let rc = unsafe {
            crate::schulte_game_tap_order(
                handle as *const GameHandle,
                buf.as_mut_ptr(),
                buf.len(),
                &mut needed,
            )
        };
        if rc != crate::OK {
            return std::ptr::null_mut();
        }
    }
    buf.truncate(needed);
    let wide: Vec<i32> = buf.iter().map(|&v| v as i32).collect();

    match env.new_int_array(needed as i32) {
        Ok(arr) => {
            if env.set_int_array_region(&arr, 0, &wide).is_err() {
                return std::ptr::null_mut();
            }
            arr.into_raw()
        }
        Err(_) => std::ptr::null_mut(),
    }
}

/// Today's statistics as a JSON document (see `schulte_store_stats_json`).
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeStats(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
    rule_id: JString,
    shuffle_id: JString,
    size: jint,
    day_start_ms: jlong,
    day_end_ms: jlong,
) -> jstring {
    let raw = from_jstring(&mut env, &json);
    let rule = from_jstring(&mut env, &rule_id);
    let shuffle = from_jstring(&mut env, &shuffle_id);
    let (Ok(raw_c), Ok(rule_c), Ok(shuffle_c)) = (
        std::ffi::CString::new(raw),
        std::ffi::CString::new(rule),
        std::ffi::CString::new(shuffle),
    ) else {
        return std::ptr::null_mut();
    };

    let mut needed = 0usize;
    // SAFETY: null buffer is the documented size probe.
    let rc = unsafe {
        crate::schulte_store_stats_json(
            raw_c.as_ptr(),
            rule_c.as_ptr(),
            shuffle_c.as_ptr(),
            clamp_size(size),
            day_start_ms as u64,
            day_end_ms as u64,
            std::ptr::null_mut(),
            0,
            &mut needed,
        )
    };
    if rc != ERR_BUFFER_TOO_SMALL && rc != crate::OK {
        return std::ptr::null_mut();
    }

    let mut buf = vec![0u8; needed + 1];
    // SAFETY: `buf` has `needed + 1` bytes, which the contract requires.
    let rc = unsafe {
        crate::schulte_store_stats_json(
            raw_c.as_ptr(),
            rule_c.as_ptr(),
            shuffle_c.as_ptr(),
            clamp_size(size),
            day_start_ms as u64,
            day_end_ms as u64,
            buf.as_mut_ptr() as *mut std::ffi::c_char,
            buf.len(),
            &mut needed,
        )
    };
    if rc != crate::OK {
        return std::ptr::null_mut();
    }
    buf.truncate(needed);
    match String::from_utf8(buf) {
        Ok(text) => to_jstring(&mut env, &text),
        Err(_) => std::ptr::null_mut(),
    }
}

/// 全部成绩的 CSV 文本。
///
/// # Safety
/// Called only by the JVM.
#[no_mangle]
pub extern "system" fn Java_com_example_schulte_engine_NativeEngine_nativeExportCsv(
    mut env: JNIEnv,
    _class: JClass,
    json: JString,
) -> jstring {
    let raw = from_jstring(&mut env, &json);
    let Ok(raw_c) = std::ffi::CString::new(raw) else {
        return std::ptr::null_mut();
    };

    let mut needed = 0usize;
    // SAFETY: null buffer is the documented size probe.
    let rc = unsafe {
        crate::schulte_store_export_csv(raw_c.as_ptr(), std::ptr::null_mut(), 0, &mut needed)
    };
    if rc != ERR_BUFFER_TOO_SMALL && rc != crate::OK {
        return std::ptr::null_mut();
    }

    let mut buf = vec![0u8; needed + 1];
    // SAFETY: `buf` has `needed + 1` bytes, which the contract requires.
    let rc = unsafe {
        crate::schulte_store_export_csv(
            raw_c.as_ptr(),
            buf.as_mut_ptr() as *mut std::ffi::c_char,
            buf.len(),
            &mut needed,
        )
    };
    if rc != crate::OK {
        return std::ptr::null_mut();
    }
    buf.truncate(needed);
    match String::from_utf8(buf) {
        Ok(text) => to_jstring(&mut env, &text),
        Err(_) => std::ptr::null_mut(),
    }
}
