//! C ABI surface for the Schulte engine.
//!
//! Design rules for this layer (every one of them is load-bearing):
//!
//! 1. **No panic crosses the boundary.** Every `extern "C"` fn body is wrapped
//!    in [`guard`], which catches unwinding and converts it into an error code.
//!    This is why the release profile keeps `panic = "unwind"`; with
//!    `panic = "abort"` the guard would be dead weight and a panic would kill
//!    the process.
//! 2. **Opaque handles, host-owned memory.** Rust returns `Box::into_raw`
//!    pointers; the host must return them via the matching `*_free`. No Rust
//!    allocation ever escapes as a raw pointer the host is expected to `free()`
//!    itself.
//! 3. **Strings in, caller-owned out.** We never hand back a `CString` the host
//!    must free blindly; JSON is written into a caller-provided buffer.
//! 4. **Null and out-of-range input is rejected, never dereferenced.**
//!
//! All functions are `unsafe extern "C"` because raw pointers are involved;
//! each has a `# Safety` section stating what the caller must guarantee.

#![allow(clippy::missing_safety_doc)]

#[cfg(feature = "jni")]
mod jni_bridge;

use std::ffi::{c_char, c_int, CStr};
use std::panic::{catch_unwind, AssertUnwindSafe};

use schulte_core::clock::{Clock, Micros};
use schulte_core::game::{Game, GameConfig, GameSnapshot};
use schulte_core::grid::Shuffle;
use schulte_core::store::Store;

// ---------------------------------------------------------------------------
// Error codes
// ---------------------------------------------------------------------------

/// Success.
pub const OK: c_int = 0;
/// A null pointer was passed where one was required.
pub const ERR_NULL: c_int = -1;
/// Input string was not valid UTF-8 / not NUL-terminated.
pub const ERR_UTF8: c_int = -2;
/// The provided output buffer was too small. Required size is written to the
/// `out_len` out-parameter.
pub const ERR_BUFFER_TOO_SMALL: c_int = -3;
/// The operation panicked inside Rust; it was caught, state is intact.
pub const ERR_PANIC: c_int = -4;
/// Stored data could not be parsed.
pub const ERR_PARSE: c_int = -5;

/// Run `f`, converting a panic into [`ERR_PANIC`] instead of unwinding into C.
///
/// `AssertUnwindSafe` is justified because every handle is either left
/// untouched on the panic path or was already consistent before the call; the
/// guard never resumes a half-mutated `Game` — the host discards the run.
fn guard<F: FnOnce() -> c_int>(f: F) -> c_int {
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(code) => code,
        Err(_) => ERR_PANIC,
    }
}

// ---------------------------------------------------------------------------
// Host clock bridge
// ---------------------------------------------------------------------------

/// A `Clock` backed by a host callback.
///
/// The host supplies `now_micros`, which lets Android freeze time while the app
/// is backgrounded (anti-cheat) without the engine knowing about Android.
pub struct CallbackClock {
    ctx: *mut core::ffi::c_void,
    now_micros: Option<unsafe extern "C" fn(ctx: *mut core::ffi::c_void) -> u64>,
}

// SAFETY: the raw `ctx` pointer is only ever handed back to the host callback
// that produced it, and the host guarantees the context outlives the clock
// (documented on `schulte_game_new`). We never dereference `ctx` ourselves.
unsafe impl Send for CallbackClock {}

impl Clock for CallbackClock {
    fn now_micros(&self) -> Micros {
        match self.now_micros {
            // SAFETY: `ctx` is a host-owned pointer valid for the lifetime
            // documented by `schulte_game_new`; the callback contract requires
            // it to tolerate repeated calls.
            Some(cb) => unsafe { cb(self.ctx) },
            // No callback supplied: fall back to a monotonic host clock so the
            // game is still playable rather than frozen at t=0.
            None => fallback_now(),
        }
    }
}

/// Used only when the host passed a null callback.
fn fallback_now() -> Micros {
    use std::sync::OnceLock;
    use std::time::Instant;
    static ORIGIN: OnceLock<Instant> = OnceLock::new();
    let origin = ORIGIN.get_or_init(Instant::now);
    origin.elapsed().as_micros().min(Micros::MAX as u128) as Micros
}

/// Handle to a running game.
///
/// The host only ever sees `*mut GameHandle`; the layout is private.
pub struct GameHandle {
    game: Game,
    clock: Box<CallbackClock>,
}

/// Read a C string as `&str`.
///
/// # Safety
/// `ptr` must be null or a valid NUL-terminated C string.
unsafe fn cstr<'a>(ptr: *const c_char) -> Result<&'a str, c_int> {
    if ptr.is_null() {
        return Err(ERR_NULL);
    }
    // SAFETY: caller guarantees a valid NUL-terminated string.
    let s = unsafe { CStr::from_ptr(ptr) };
    s.to_str().map_err(|_| ERR_UTF8)
}

// ---------------------------------------------------------------------------
// Game lifecycle
// ---------------------------------------------------------------------------

/// Create a game.
///
/// # Safety
/// * `rule_id` must be a valid NUL-terminated UTF-8 string.
/// * `ctx` and `now_micros` must remain valid for the lifetime of the returned
///   handle; `now_micros` must be safe to call repeatedly from any thread that
///   later uses the handle. Passing a null `now_micros` is allowed and falls
///   back to the host monotonic clock.
/// * The returned pointer must be released with [`schulte_game_free`].
#[no_mangle]
pub unsafe extern "C" fn schulte_game_new(
    size: u8,
    rule_id: *const c_char,
    seed: u64,
    use_seed: c_int,
    ctx: *mut core::ffi::c_void,
    now_micros: Option<unsafe extern "C" fn(*mut core::ffi::c_void) -> u64>,
) -> *mut GameHandle {
    // This function allocates, so a panic here would be fatal; guard it too.
    let result = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: documented in the function's contract.
        let rule = match unsafe { cstr(rule_id) } {
            Ok(s) => s.to_string(),
            Err(_) => "asc".to_string(),
        };
        let clock = Box::new(CallbackClock { ctx, now_micros });
        let cfg = GameConfig {
            size,
            rule_id: rule,
            seed: if use_seed != 0 { Some(seed) } else { None },
            shuffle: Shuffle::Normal,
        };
        let game = Game::new(&cfg, clock.as_ref());
        Box::into_raw(Box::new(GameHandle { game, clock }))
    }));
    result.unwrap_or(std::ptr::null_mut())
}

/// Create a game with an explicit shuffle strength.
///
/// Kept as a separate symbol instead of adding a parameter to
/// [`schulte_game_new`] so existing callers of the old C ABI keep linking.
/// `shuffle_id` is `"easy"` or `"normal"`; anything else means `normal`.
///
/// # Safety
/// Same contract as [`schulte_game_new`], plus `shuffle_id` must be null or a
/// valid NUL-terminated UTF-8 string.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_new_with_shuffle(
    size: u8,
    rule_id: *const c_char,
    shuffle_id: *const c_char,
    seed: u64,
    use_seed: c_int,
    ctx: *mut core::ffi::c_void,
    now_micros: Option<unsafe extern "C" fn(*mut core::ffi::c_void) -> u64>,
) -> *mut GameHandle {
    let result = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: documented in the function's contract.
        let rule = match unsafe { cstr(rule_id) } {
            Ok(s) => s.to_string(),
            Err(_) => "asc".to_string(),
        };
        let shuffle = match unsafe { cstr(shuffle_id) } {
            Ok(s) => Shuffle::from_id(s),
            Err(_) => Shuffle::Normal,
        };
        let clock = Box::new(CallbackClock { ctx, now_micros });
        let cfg = GameConfig {
            size,
            rule_id: rule,
            seed: if use_seed != 0 { Some(seed) } else { None },
            shuffle,
        };
        let game = Game::new(&cfg, clock.as_ref());
        Box::into_raw(Box::new(GameHandle { game, clock }))
    }));
    result.unwrap_or(std::ptr::null_mut())
}

/// Start the run timer explicitly (call when the board becomes visible).
///
/// # Safety
/// `handle` must be a live pointer from [`schulte_game_new`].
#[no_mangle]
pub unsafe extern "C" fn schulte_game_begin(handle: *mut GameHandle) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_mut() }) else {
            return ERR_NULL;
        };
        h.game.begin(h.clock.as_ref());
        OK
    })
}

/// Apply a tap.
///
/// Writes the outcome code to `out_outcome` and, for wrong taps, the expected
/// cell to `out_expected`. Both out-params may be null.
///
/// Outcome codes: 0 correct, 1 wrong, 2 finished, 3 ignored.
///
/// # Safety
/// `handle` must be live; out-params, when non-null, must be valid for writes.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_tap(
    handle: *mut GameHandle,
    cell: u32,
    out_outcome: *mut u8,
    out_expected: *mut u32,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_mut() }) else {
            return ERR_NULL;
        };
        let outcome = h.game.tap(cell, h.clock.as_ref());
        if !out_outcome.is_null() {
            // SAFETY: non-null and caller-valid per contract.
            unsafe { *out_outcome = outcome.code() };
        }
        if let schulte_core::TapOutcome::Wrong { expected } = outcome {
            if !out_expected.is_null() {
                // SAFETY: non-null and caller-valid per contract.
                unsafe { *out_expected = expected };
            }
        }
        OK
    })
}

/// Fill a snapshot. Returns [`ERR_NULL`] on a null pointer.
///
/// # Safety
/// `handle` must be live and `out` valid for writes.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_snapshot(
    handle: *const GameHandle,
    out: *mut GameSnapshot,
) -> c_int {
    guard(|| {
        if out.is_null() {
            return ERR_NULL;
        }
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_ref() }) else {
            return ERR_NULL;
        };
        let snap = h.game.snapshot(h.clock.as_ref());
        // SAFETY: `out` is non-null and caller-valid per contract.
        unsafe { *out = snap };
        OK
    })
}

/// Copy the board values into `out` (`size * size` bytes).
///
/// # Safety
/// `handle` must be live; `out` must point to at least `out_len` writable bytes.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_board(
    handle: *const GameHandle,
    out: *mut u8,
    out_len: usize,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_ref() }) else {
            return ERR_NULL;
        };
        let values = h.game.grid().values();
        if out.is_null() {
            return ERR_NULL;
        }
        if out_len < values.len() {
            return ERR_BUFFER_TOO_SMALL;
        }
        // SAFETY: `out` has at least `values.len()` writable bytes per contract.
        unsafe { std::ptr::copy_nonoverlapping(values.as_ptr(), out, values.len()) };
        OK
    })
}

/// Fill a per-cell "cleared" bitmap: one byte per cell, 1 = cleared.
///
/// # Safety
/// `handle` must be live; `out` must point to at least `out_len` writable bytes.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_cleared(
    handle: *const GameHandle,
    out: *mut u8,
    out_len: usize,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_ref() }) else {
            return ERR_NULL;
        };
        let total = h.game.grid().len();
        if out.is_null() {
            return ERR_NULL;
        }
        if out_len < total {
            return ERR_BUFFER_TOO_SMALL;
        }
        for i in 0..total {
            // SAFETY: `out` has at least `total` writable bytes per contract.
            unsafe { *out.add(i) = u8::from(h.game.is_cleared(i as u32)) };
        }
        OK
    })
}

/// Whether the UI should blank cell `cell` (hidden rule + already cleared).
///
/// Returns 1/0, or [`ERR_NULL`] for a dead handle.
///
/// # Safety
/// `handle` must be live.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_is_hidden(handle: *const GameHandle, cell: u32) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_ref() }) else {
            return ERR_NULL;
        };
        c_int::from(h.game.is_hidden(cell))
    })
}

/// Append the finished run to the store JSON, returning the new JSON.
///
/// On success `out_len` receives the number of bytes actually written
/// (excluding the NUL). If `out` is too small, returns
/// [`ERR_BUFFER_TOO_SMALL`] and writes the required size to `out_len`.
///
/// If the game is not finished, the input is echoed back unchanged and
/// `*out_is_best` is set to 0.
///
/// `out_is_best` receives 1 when this run set a new personal best for its
/// `(rule, size)` pair. The verdict comes from the engine, not the UI: the UI
/// only knows what it was told.
///
/// # Safety
/// `handle` must be live; `json` must be a valid NUL-terminated string; `out`
/// must be writable for `out_len` bytes; `out_written`/`out_is_best` valid for
/// writes.
#[no_mangle]
pub unsafe extern "C" fn schulte_store_record(
    handle: *const GameHandle,
    json: *const c_char,
    out: *mut c_char,
    out_len: usize,
    out_written: *mut usize,
    out_is_best: *mut u8,
    now_ms: u64,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_ref() }) else {
            return ERR_NULL;
        };
        // SAFETY: documented in the function's contract.
        let raw = match unsafe { cstr(json) } {
            Ok(s) => s,
            Err(code) => return code,
        };
        // `out` may be null: that is the size-probe call. `out_written` may
        // not, because the whole point of the call is to report the size.
        if out_written.is_null() {
            return ERR_NULL;
        }

        let Some(rec) = h.game.to_record(now_ms) else {
            // Not finished: echo the input back so the host can keep its file,
            // and never claim a best for a run that was not completed.
            if !out_is_best.is_null() {
                // SAFETY: non-null and caller-valid per contract.
                unsafe { *out_is_best = 0 };
            }
            return write_cstr(raw, out, out_len, out_written);
        };

        let mut store = Store::from_json_or_default(raw);
        let best = store.record(rec);
        let json = store.to_json();
        let rc = write_cstr(&json, out, out_len, out_written);
        if !out_is_best.is_null() {
            // Only report a best if the host actually received the document;
            // otherwise it would congratulate a run it failed to save.
            // SAFETY: non-null and caller-valid per contract.
            unsafe { *out_is_best = u8::from(best && rc == OK) };
        }
        rc
    })
}

/// Best recorded time for `(rule_id, size)` in microseconds, or -1 when there
/// is no entry / the document cannot be read.
///
/// # Safety
/// `json` and `rule_id` must be valid NUL-terminated strings.
#[no_mangle]
pub unsafe extern "C" fn schulte_store_best_micros(
    json: *const c_char,
    rule_id: *const c_char,
    size: u8,
) -> i64 {
    let result = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: documented in the function's contract.
        let Ok(raw) = (unsafe { cstr(json) }) else {
            return -1i64;
        };
        // SAFETY: documented in the function's contract.
        let Ok(rule) = (unsafe { cstr(rule_id) }) else {
            return -1i64;
        };
        match Store::from_json(raw) {
            Ok(s) => s
                .best_for(rule, size)
                // Saturate rather than wrap: a corrupted file must not turn a
                // huge duration into a negative "best".
                .map(|b| b.elapsed_micros.min(i64::MAX as u64) as i64)
                .unwrap_or(-1),
            Err(_) => -1,
        }
    }));
    result.unwrap_or(-1)
}

/// Average microseconds per cell for a `size × size` grid, or -1 when the size
/// is impossible.
///
/// Exists so the host does not re-derive `elapsed / (size * size)` in its own
/// language: a second copy of that formula is a second thing to get wrong.
#[no_mangle]
pub extern "C" fn schulte_average_micros(size: u8, elapsed_micros: u64) -> i64 {
    // No guard here: this is pure arithmetic with no allocation, no indexing
    // and no division by a value that can be zero, so there is nothing to
    // contain. `checked_mul` + the `c > 0` guard cover the only failure modes.
    match (size as u64).checked_mul(size as u64) {
        Some(cells) if cells > 0 => {
            // Clamp before the cast so a corrupt duration cannot go negative.
            let clamped = elapsed_micros.min(i64::MAX as u64) as i64;
            clamped / cells as i64
        }
        _ => -1,
    }
}

/// Parse/validate store JSON and re-emit it in canonical form.
///
/// Useful as a "repair" step on app start: corrupt input yields a fresh
/// document instead of an error, so the app always has usable state.
///
/// # Safety
/// `json` must be a valid NUL-terminated string; `out` writable for `out_len`
/// bytes; `out_written` valid for writes.
#[no_mangle]
pub unsafe extern "C" fn schulte_store_normalize(
    json: *const c_char,
    out: *mut c_char,
    out_len: usize,
    out_written: *mut usize,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let raw = match unsafe { cstr(json) } {
            Ok(s) => s,
            Err(code) => return code,
        };
        if out.is_null() || out_written.is_null() {
            return ERR_NULL;
        }
        let store = Store::from_json_or_default(raw);
        write_cstr(&store.to_json(), out, out_len, out_written)
    })
}

/// Number of history entries in a store JSON blob. Returns `-1` on parse error.
///
/// # Safety
/// `json` must be a valid NUL-terminated string.
#[no_mangle]
pub unsafe extern "C" fn schulte_store_history_len(json: *const c_char) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let raw = match unsafe { cstr(json) } {
            Ok(s) => s,
            Err(code) => return code,
        };
        match Store::from_json(raw) {
            Ok(s) => s.history.len().min(c_int::MAX as usize) as c_int,
            Err(_) => ERR_PARSE,
        }
    })
}

/// Write `s` as a NUL-terminated string into `out`.
///
/// Writes the required byte count (excluding NUL) to `out_written` in both the
/// success and the too-small case, so the host can retry with the right size.
fn write_cstr(s: &str, out: *mut c_char, out_len: usize, out_written: *mut usize) -> c_int {
    let bytes = s.as_bytes();
    let needed = bytes.len();
    // SAFETY: `out_written` is non-null and caller-valid (checked by callers).
    unsafe { *out_written = needed };

    // Need room for the payload plus the NUL terminator.
    //
    // A null `out` is the documented size-probe form (`out_len == 0`), not a
    // programming error: the two-pass protocol in the JNI layer calls once
    // with a null buffer to learn `needed`, then allocates exactly once.
    // Returning ERR_NULL here made every save silently fail — the caller saw
    // "error" and dropped the record.
    if out.is_null() || out_len <= needed {
        return ERR_BUFFER_TOO_SMALL;
    }
    // SAFETY: `out` has `out_len` writable bytes and `out_len > needed`.
    unsafe {
        std::ptr::copy_nonoverlapping(bytes.as_ptr(), out.cast::<u8>(), needed);
        *out.add(needed) = 0;
    }
    OK
}

/// Release a game handle. Null is a no-op.
///
/// # Safety
/// `handle` must come from [`schulte_game_new`] and must not be used afterwards.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_free(handle: *mut GameHandle) {
    if handle.is_null() {
        return;
    }
    // A panic here would be a double-free or corruption; nothing to recover.
    let _ = catch_unwind(AssertUnwindSafe(|| {
        // SAFETY: `handle` came from `Box::into_raw` and is freed exactly once
        // per contract.
        drop(unsafe { Box::from_raw(handle) });
    }));
}

/// Test-only hook that panics on purpose, to prove [`guard`] actually contains
/// unwinding at the boundary.
///
/// Compiled only with `--features test-panic`, so it cannot be reached in a
/// shipping build. Without this, "no panic crosses the boundary" would be an
/// unverified claim: every other entry point is designed not to panic, so the
/// guard's failure mode would never show up in a test.
///
/// # Safety
/// No pointer arguments; safe to call, it just panics (inside the guard).
#[cfg(feature = "test-panic")]
#[no_mangle]
pub unsafe extern "C" fn schulte_test_panic() -> c_int {
    guard(|| panic!("intentional panic for boundary test"))
}

/// Engine version string, for diagnostics. Never null, never needs freeing.
#[no_mangle]
pub extern "C" fn schulte_version() -> *const c_char {
    // Static NUL-terminated bytes: no allocation, no lifetime concerns.
    static VERSION: &[u8] = b"0.1.0\0";
    VERSION.as_ptr() as *const c_char
}

// ---------------------------------------------------------------------------
// Per-step timing (result screen chart + replay)
// ---------------------------------------------------------------------------

/// Copy the cumulative elapsed micros at each correct tap, in tap order.
///
/// Two-pass protocol, same as [`schulte_store_record`]: call with `out` null
/// to learn the count, then again with a buffer of that length.
///
/// # Safety
/// `handle` must be a live game handle. When `out` is non-null it must have
/// room for `out_cap` `u64`s.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_steps(
    handle: *const GameHandle,
    out: *mut u64,
    out_cap: usize,
    out_written: *mut usize,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_ref() }) else {
            return ERR_NULL;
        };
        if out_written.is_null() {
            return ERR_NULL;
        }
        let steps = h.game.step_micros();
        // SAFETY: non-null and caller-valid per contract.
        unsafe { *out_written = steps.len() };

        if out.is_null() || out_cap < steps.len() {
            return ERR_BUFFER_TOO_SMALL;
        }
        // SAFETY: `out` has room for `steps.len()` elements, checked above.
        unsafe { std::ptr::copy_nonoverlapping(steps.as_ptr(), out, steps.len()) };
        OK
    })
}

/// Copy the cell index of each correct tap, in tap order.
///
/// # Safety
/// `handle` must be a live game handle. When `out` is non-null it must have
/// room for `out_cap` `u16`s.
#[no_mangle]
pub unsafe extern "C" fn schulte_game_tap_order(
    handle: *const GameHandle,
    out: *mut u16,
    out_cap: usize,
    out_written: *mut usize,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Some(h) = (unsafe { handle.as_ref() }) else {
            return ERR_NULL;
        };
        if out_written.is_null() {
            return ERR_NULL;
        }
        let order = h.game.tap_order();
        // SAFETY: non-null and caller-valid per contract.
        unsafe { *out_written = order.len() };

        if out.is_null() || out_cap < order.len() {
            return ERR_BUFFER_TOO_SMALL;
        }
        let narrowed: Vec<u16> = order
            .iter()
            .map(|&c| c.min(u16::MAX as u32) as u16)
            .collect();
        // SAFETY: `out` has room for `narrowed.len()` elements, checked above.
        unsafe { std::ptr::copy_nonoverlapping(narrowed.as_ptr(), out, narrowed.len()) };
        OK
    })
}

// ---------------------------------------------------------------------------
// Statistics
// ---------------------------------------------------------------------------

/// Aggregated statistics for the result screen, serialised as JSON.
#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct StatsDoc {
    today_count: u32,
    today_best: Option<u64>,
    today_avg: Option<u64>,
    all_best: Option<u64>,
    total_runs: u32,
}

/// Compute today's statistics for a `(rule, size)` pair.
///
/// The day window is supplied by the host because "today" is a timezone and
/// DST question; the core only knows monotonic time. Aggregation lives here so
/// the UI never re-implements the schema.
///
/// # Safety
/// `json`, `rule_id` and `shuffle_id` must be valid NUL-terminated strings.
/// `shuffle_id` may be empty to ignore scramble strength. `out_written` must be
/// valid; `out` may be null for a size probe.
#[no_mangle]
pub unsafe extern "C" fn schulte_store_stats_json(
    json: *const c_char,
    rule_id: *const c_char,
    shuffle_id: *const c_char,
    size: u8,
    day_start_ms: u64,
    day_end_ms: u64,
    out: *mut c_char,
    out_len: usize,
    out_written: *mut usize,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Ok(raw) = (unsafe { cstr(json) }) else {
            return ERR_UTF8;
        };
        // SAFETY: documented in the function's contract.
        let Ok(rule) = (unsafe { cstr(rule_id) }) else {
            return ERR_UTF8;
        };
        // SAFETY: documented in the function's contract.
        let Ok(shuffle) = (unsafe { cstr(shuffle_id) }) else {
            return ERR_UTF8;
        };
        if out_written.is_null() {
            return ERR_NULL;
        }

        let store = Store::from_json_or_default(raw);
        let st = store.stats_for(rule, size, shuffle, day_start_ms, day_end_ms);
        let doc = StatsDoc {
            today_count: st.today_count,
            today_best: st.today_best,
            today_avg: st.today_avg,
            all_best: st.all_best,
            total_runs: st.total_runs,
        };
        let text = serde_json::to_string(&doc).unwrap_or_else(|_| "{}".to_string());
        write_cstr(&text, out, out_len, out_written)
    })
}

/// 导出全部成绩为 CSV。
///
/// # Safety
/// `json` must be a valid NUL-terminated string. `out_written` must be valid;
/// `out` may be null for a size probe.
#[no_mangle]
pub unsafe extern "C" fn schulte_store_export_csv(
    json: *const c_char,
    out: *mut c_char,
    out_len: usize,
    out_written: *mut usize,
) -> c_int {
    guard(|| {
        // SAFETY: documented in the function's contract.
        let Ok(raw) = (unsafe { cstr(json) }) else {
            return ERR_UTF8;
        };
        if out_written.is_null() {
            return ERR_NULL;
        }
        let store = Store::from_json_or_default(raw);
        write_cstr(&store.to_csv(), out, out_len, out_written)
    })
}
