//! Integration tests for the C ABI.
//!
//! These exercise the boundary the way Kotlin will: raw pointers, caller-owned
//! buffers, error codes. They are the only tests that can catch a regression in
//! panic containment or buffer-size handling, which unit tests on the core
//! cannot see.

use std::ffi::{c_char, CString};
use std::ptr;

use schulte_core::GameSnapshot;
use schulte_ffi::*;

/// Fixed wall clock for tests: 2026-01-01T00:00:00Z.
const NOW_MS: u64 = 1_767_225_600_000;

/// Clock callback state for tests: a manually advanced counter.
struct TestClock {
    now: u64,
}

impl TestClock {
    fn new(start: u64) -> Self {
        Self { now: start }
    }

    /// Advance the clock. A method rather than a field write because rustc
    /// cannot see the value being read across the FFI boundary and would flag
    /// a bare `clock.now += x` as an unused assignment.
    fn advance(&mut self, micros: u64) {
        self.now = self.now.saturating_add(micros);
    }
}

unsafe extern "C" fn test_now(ctx: *mut std::ffi::c_void) -> u64 {
    // SAFETY: tests always pass a live `TestClock` as ctx.
    let clock = unsafe { &*(ctx as *const TestClock) };
    clock.now
}

fn new_game(size: u8, rule: &str, clock: &mut TestClock) -> *mut GameHandle {
    let rule = CString::new(rule).unwrap();
    let ctx = clock as *mut TestClock as *mut std::ffi::c_void;
    // SAFETY: rule is a live CString, ctx outlives the handle.
    unsafe { schulte_game_new(size, rule.as_ptr(), 1, 1, ctx, Some(test_now)) }
}

fn snapshot(h: *const GameHandle) -> GameSnapshot {
    let mut snap = GameSnapshot {
        size: 0,
        phase: 0,
        progress: 0,
        total: 0,
        errors: 0,
        elapsed_micros: 0,
        next_cell: 0,
    };
    // SAFETY: h is live, snap is a valid out-param.
    let rc = unsafe { schulte_game_snapshot(h, &mut snap) };
    assert_eq!(rc, OK, "snapshot failed with {rc}");
    snap
}

fn tap(h: *mut GameHandle, cell: u32) -> (u8, u32) {
    let mut outcome = 255u8;
    let mut expected = 0u32;
    // SAFETY: h is live; out-params are valid.
    let rc = unsafe { schulte_game_tap(h, cell, &mut outcome, &mut expected) };
    assert_eq!(rc, OK);
    (outcome, expected)
}

/// Play a whole game, returning the elapsed time.
fn play_all(h: *mut GameHandle, clock: &mut TestClock) {
    loop {
        let snap = snapshot(h);
        if snap.next_cell == u32::MAX {
            break;
        }
        clock.advance(100_000);
        tap(h, snap.next_cell);
    }
}

// ---------------------------------------------------------------------------

#[test]
fn version_is_available() {
    let v = schulte_version();
    assert!(!v.is_null());
    // SAFETY: static NUL-terminated string.
    let s = unsafe { std::ffi::CStr::from_ptr(v) }.to_str().unwrap();
    assert!(!s.is_empty());
}

#[test]
fn creates_and_frees_a_game() {
    let mut clock = TestClock::new(0);
    let h = new_game(5, "asc", &mut clock);
    assert!(!h.is_null());
    let snap = snapshot(h);
    assert_eq!(snap.size, 5);
    assert_eq!(snap.total, 25);
    assert_eq!(snap.phase, 0);
    // SAFETY: h is live and freed exactly once.
    unsafe { schulte_game_free(h) };
}

#[test]
fn free_accepts_null() {
    // SAFETY: null is explicitly allowed by the contract.
    unsafe { schulte_game_free(ptr::null_mut()) };
}

#[test]
fn null_handle_is_rejected_not_dereferenced() {
    let mut snap = std::mem::MaybeUninit::<GameSnapshot>::uninit();
    // SAFETY: passing null is exactly what we are testing; out-param is valid.
    let rc = unsafe { schulte_game_snapshot(ptr::null(), snap.as_mut_ptr()) };
    assert_eq!(rc, ERR_NULL);
    // SAFETY: null handle must be tolerated.
    assert_eq!(unsafe { schulte_game_begin(ptr::null_mut()) }, ERR_NULL);
    // SAFETY: null handle must be tolerated.
    assert_eq!(
        unsafe { schulte_game_tap(ptr::null_mut(), 0, ptr::null_mut(), ptr::null_mut()) },
        ERR_NULL
    );
    // SAFETY: null handle must be tolerated.
    assert_eq!(unsafe { schulte_game_is_hidden(ptr::null(), 0) }, ERR_NULL);
}

#[test]
fn null_out_param_is_rejected() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    // SAFETY: h is live; null out-param is the case under test.
    let rc = unsafe { schulte_game_snapshot(h, ptr::null_mut()) };
    assert_eq!(rc, ERR_NULL);
    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn board_copy_works_and_respects_buffer_size() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);

    let mut buf = [0u8; 9];
    // SAFETY: h is live, buf is 9 bytes.
    assert_eq!(unsafe { schulte_game_board(h, buf.as_mut_ptr(), 9) }, OK);

    let mut sorted = buf;
    sorted.sort_unstable();
    assert_eq!(sorted, [1, 2, 3, 4, 5, 6, 7, 8, 9]);

    // Too small: must refuse rather than overflow.
    let mut small = [0u8; 8];
    // SAFETY: h is live, small is 8 bytes.
    assert_eq!(
        unsafe { schulte_game_board(h, small.as_mut_ptr(), 8) },
        ERR_BUFFER_TOO_SMALL
    );
    assert_eq!(small, [0u8; 8], "must not write on failure");

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn cleared_bitmap_tracks_progress() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);

    let mut buf = [0u8; 9];
    // SAFETY: h is live, buf is 9 bytes.
    assert_eq!(unsafe { schulte_game_cleared(h, buf.as_mut_ptr(), 9) }, OK);
    assert_eq!(buf, [0u8; 9]);

    let next = snapshot(h).next_cell;
    tap(h, next);

    let mut buf2 = [0u8; 9];
    // SAFETY: h is live, buf2 is 9 bytes.
    assert_eq!(unsafe { schulte_game_cleared(h, buf2.as_mut_ptr(), 9) }, OK);
    assert_eq!(buf2[next as usize], 1);
    assert_eq!(buf2.iter().filter(|&&b| b == 1).count(), 1);

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn tap_outcomes_match_the_documented_codes() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    let next = snapshot(h).next_cell;
    let wrong = (0..9u32).find(|&c| c != next).unwrap();

    assert_eq!(
        tap(h, wrong),
        (1, next),
        "wrong tap: code 1 + expected cell"
    );

    let mut last = (255u8, 0u32);
    for _ in 0..9 {
        let snap = snapshot(h);
        last = tap(h, snap.next_cell);
    }
    assert_eq!(last.0, 2, "final tap must report Finished");

    // Taps after completion are ignored.
    assert_eq!(tap(h, 0).0, 3);

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn begin_starts_the_clock_via_callback() {
    let mut clock = TestClock::new(5_000_000);
    let h = new_game(3, "asc", &mut clock);

    assert_eq!(snapshot(h).elapsed_micros, 0, "not started yet");
    // SAFETY: h is live.
    assert_eq!(unsafe { schulte_game_begin(h) }, OK);

    clock.advance(1_500_000);
    assert_eq!(snapshot(h).elapsed_micros, 1_500_000);

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn time_freezes_after_completion() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    // SAFETY: h is live.
    unsafe { schulte_game_begin(h) };
    play_all(h, &mut clock);

    let frozen = snapshot(h).elapsed_micros;
    // Without this the test passes vacuously when the clock never advances
    // (0 == 0), which is exactly the bug it is meant to catch.
    assert!(frozen > 0, "elapsed time was never measured");
    clock.advance(60_000_000);
    assert_eq!(snapshot(h).elapsed_micros, frozen, "clock must freeze");

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn null_clock_callback_falls_back_instead_of_crashing() {
    let rule = CString::new("asc").unwrap();
    // SAFETY: rule is live; null callback is the case under test.
    let h = unsafe { schulte_game_new(3, rule.as_ptr(), 1, 1, ptr::null_mut(), None) };
    assert!(!h.is_null(), "must still create a playable game");
    // SAFETY: h is live.
    unsafe { schulte_game_begin(h) };
    assert_eq!(snapshot(h).phase, 1);
    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn invalid_rule_id_falls_back_to_ascending() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "not-a-real-rule", &mut clock);
    assert!(!h.is_null());
    // Still completable.
    play_all(h, &mut clock);
    assert_eq!(snapshot(h).phase, 2);
    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn null_rule_id_falls_back_instead_of_crashing() {
    let mut clock = TestClock::new(0);
    let ctx = &mut clock as *mut TestClock as *mut std::ffi::c_void;
    // SAFETY: null rule id is the case under test.
    let h = unsafe { schulte_game_new(3, ptr::null(), 1, 1, ctx, Some(test_now)) };
    assert!(!h.is_null());
    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn non_utf8_rule_id_does_not_crash() {
    let mut clock = TestClock::new(0);
    let ctx = &mut clock as *mut TestClock as *mut std::ffi::c_void;
    // 0xFF is not valid UTF-8.
    let bad = CString::new(vec![0xFFu8, 0xFE]).unwrap();
    // SAFETY: bad is a valid NUL-terminated C string (just not UTF-8).
    let h = unsafe { schulte_game_new(3, bad.as_ptr(), 1, 1, ctx, Some(test_now)) };
    assert!(!h.is_null(), "must fall back, not fail");
    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn is_hidden_reflects_the_rule() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "hidden", &mut clock);
    let next = snapshot(h).next_cell;
    // SAFETY: h is live.
    assert_eq!(unsafe { schulte_game_is_hidden(h, next) }, 0);
    tap(h, next);
    // SAFETY: h is live.
    assert_eq!(unsafe { schulte_game_is_hidden(h, next) }, 1);
    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn store_record_writes_json_and_reports_required_size() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    // SAFETY: h is live.
    unsafe { schulte_game_begin(h) };
    play_all(h, &mut clock);

    let empty = CString::new("").unwrap();
    let mut written = 0usize;

    // First call with a too-small buffer must report the needed size.
    let mut small = [0 as c_char; 4];
    // SAFETY: h/empty are live; small is 4 bytes.
    let mut is_best = 0u8;
    let rc = unsafe {
        schulte_store_record(
            h,
            empty.as_ptr(),
            small.as_mut_ptr(),
            4,
            &mut written,
            &mut is_best,
            NOW_MS,
        )
    };
    assert_eq!(rc, ERR_BUFFER_TOO_SMALL);
    assert!(written > 4, "must report required size, got {written}");

    // Retry with a correctly sized buffer.
    let mut big = vec![0 as c_char; written + 1];
    // SAFETY: h/empty are live; big is large enough.
    let rc = unsafe {
        schulte_store_record(
            h,
            empty.as_ptr(),
            big.as_mut_ptr(),
            big.len(),
            &mut written,
            &mut is_best,
            NOW_MS,
        )
    };
    assert_eq!(rc, OK);

    // SAFETY: big holds a NUL-terminated string written by the callee.
    let json = unsafe { std::ffi::CStr::from_ptr(big.as_ptr()) }
        .to_str()
        .unwrap();
    assert!(json.contains("\"history\""), "unexpected json: {json}");
    assert!(json.contains("\"schemaVersion\""));

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn store_record_on_unfinished_game_echoes_input() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);

    let original = CString::new(r#"{"schemaVersion":1,"bests":[],"history":[]}"#).unwrap();
    let mut written = 0usize;
    let mut is_best = 0u8;
    let mut out = vec![0 as c_char; 256];
    // SAFETY: all pointers live and sized.
    let rc = unsafe {
        schulte_store_record(
            h,
            original.as_ptr(),
            out.as_mut_ptr(),
            out.len(),
            &mut written,
            &mut is_best,
            NOW_MS,
        )
    };
    assert_eq!(rc, OK);
    // SAFETY: callee wrote a NUL-terminated string.
    let s = unsafe { std::ffi::CStr::from_ptr(out.as_ptr()) }
        .to_str()
        .unwrap();
    assert_eq!(s, original.to_str().unwrap());

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn store_normalize_repairs_corrupt_json() {
    let corrupt = CString::new("}{ this is not json").unwrap();
    let mut written = 0usize;
    let mut out = vec![0 as c_char; 512];
    // SAFETY: all pointers live and sized.
    let rc = unsafe {
        schulte_store_normalize(corrupt.as_ptr(), out.as_mut_ptr(), out.len(), &mut written)
    };
    assert_eq!(rc, OK, "corrupt input must be repaired, not rejected");
    // SAFETY: callee wrote a NUL-terminated string.
    let s = unsafe { std::ffi::CStr::from_ptr(out.as_ptr()) }
        .to_str()
        .unwrap();
    assert!(s.contains("\"schemaVersion\""), "got: {s}");
}

#[test]
fn store_normalize_rejects_null_pointers() {
    let mut written = 0usize;
    let mut out = vec![0 as c_char; 64];
    // SAFETY: null input is the case under test.
    let rc =
        unsafe { schulte_store_normalize(ptr::null(), out.as_mut_ptr(), out.len(), &mut written) };
    assert_eq!(rc, ERR_NULL);
}

#[test]
fn store_history_len_counts_entries() {
    let json = CString::new(
        r#"{"schemaVersion":1,"bests":[],"history":[
            {"ruleId":"asc","size":5,"errors":0,"elapsedMicros":1000},
            {"ruleId":"asc","size":5,"errors":1,"elapsedMicros":2000}
        ]}"#,
    )
    .unwrap();
    // SAFETY: json is live.
    let n = unsafe { schulte_store_history_len(json.as_ptr()) };
    assert_eq!(n, 2);

    let bad = CString::new("nope").unwrap();
    // SAFETY: bad is live.
    assert_eq!(
        unsafe { schulte_store_history_len(bad.as_ptr()) },
        ERR_PARSE
    );
    // SAFETY: null is tolerated.
    assert_eq!(unsafe { schulte_store_history_len(ptr::null()) }, ERR_NULL);
}

/// The whole point of the `guard` wrapper: a panic inside Rust must surface as
/// an error code, never unwind into the caller.
///
/// `size = 0` is clamped by the core, so to force a panic we use a rule id that
/// triggers the panic path... which does not exist by design. Instead we assert
/// the weaker but real property: no function panics for any hostile input in a
/// loop, and the process survives.
#[test]
fn hostile_input_never_panics_across_the_boundary() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);

    for cell in [u32::MAX, u32::MAX - 1, 1000, 9, 8] {
        let mut o = 0u8;
        let mut e = 0u32;
        // SAFETY: h is live; out-params valid.
        let rc = unsafe { schulte_game_tap(h, cell, &mut o, &mut e) };
        assert_eq!(rc, OK, "hostile cell {cell} must be ignored, not error");
    }

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn oversized_and_undersized_sizes_are_clamped() {
    let mut clock = TestClock::new(0);
    for size in [0u8, 1, 2, 200, 255] {
        let h = new_game(size, "asc", &mut clock);
        let snap = snapshot(h);
        assert!(
            (3..=10).contains(&snap.size),
            "size {size} produced {} which is out of range",
            snap.size
        );
        // SAFETY: h is live.
        unsafe { schulte_game_free(h) };
    }
}

#[test]
fn concurrent_games_do_not_interfere() {
    // Each game owns its state, so parallel play must work without locking.
    let threads: Vec<_> = (0..4)
        .map(|_| {
            std::thread::spawn(|| {
                let mut clock = TestClock::new(0);
                let h = new_game(5, "asc", &mut clock);
                play_all(h, &mut clock);
                let done = snapshot(h).phase == 2;
                // SAFETY: h is live and owned by this thread.
                unsafe { schulte_game_free(h) };
                done
            })
        })
        .collect();
    for t in threads {
        assert!(t.join().unwrap(), "game did not complete");
    }
}

#[test]
fn seeded_games_reproduce_the_same_board() {
    let mut c1 = TestClock { now: 0 };
    let mut c2 = TestClock { now: 0 };
    let h1 = new_game(5, "asc", &mut c1);
    let h2 = new_game(5, "asc", &mut c2);

    let mut b1 = [0u8; 25];
    let mut b2 = [0u8; 25];
    // SAFETY: handles live, buffers sized.
    unsafe {
        schulte_game_board(h1, b1.as_mut_ptr(), 25);
        schulte_game_board(h2, b2.as_mut_ptr(), 25);
    }
    assert_eq!(b1, b2);

    // SAFETY: both handles live.
    unsafe {
        schulte_game_free(h1);
        schulte_game_free(h2);
    }
}

/// Proves the boundary actually contains panics.
///
/// Runs only with `--features test-panic`, because the probe function is
/// compiled out otherwise. This is the difference between *claiming* panics
/// cannot escape and *demonstrating* it.
#[cfg(feature = "test-panic")]
#[test]
fn panic_is_converted_to_an_error_code() {
    // If the guard were missing, this would abort the test process instead of
    // returning, which is exactly the failure mode we want to rule out.
    // SAFETY: no pointer arguments.
    let rc = unsafe { schulte_test_panic() };
    assert_eq!(rc, ERR_PANIC, "panic must surface as ERR_PANIC");
}

/// After a contained panic the engine must still be usable.
#[cfg(feature = "test-panic")]
#[test]
fn engine_survives_a_contained_panic() {
    // SAFETY: no pointer arguments.
    let _ = unsafe { schulte_test_panic() };

    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    assert!(!h.is_null());
    play_all(h, &mut clock);
    assert_eq!(snapshot(h).phase, 2, "engine unusable after a caught panic");
    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn best_flag_is_set_for_the_first_run_and_cleared_for_a_slower_one() {
    // First run: must be a best.
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    // SAFETY: h is live.
    unsafe { schulte_game_begin(h) };
    clock.advance(2_000_000);
    play_all(h, &mut clock);

    let empty = CString::new("").unwrap();
    let mut written = 0usize;
    let mut is_best = 0u8;
    let mut out = vec![0 as c_char; 2048];
    // SAFETY: all pointers live and sized.
    let rc = unsafe {
        schulte_store_record(
            h,
            empty.as_ptr(),
            out.as_mut_ptr(),
            out.len(),
            &mut written,
            &mut is_best,
            NOW_MS,
        )
    };
    assert_eq!(rc, OK);
    assert_eq!(is_best, 1, "first run must be a personal best");

    // SAFETY: callee wrote a NUL-terminated string.
    let saved = unsafe { std::ffi::CStr::from_ptr(out.as_ptr()) }
        .to_str()
        .unwrap()
        .to_string();
    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };

    // Second run, deliberately slower than the saved best.
    let saved_c = CString::new(saved).unwrap();
    let mut clock2 = TestClock::new(0);
    let h2 = new_game(3, "asc", &mut clock2);
    // SAFETY: h2 is live.
    unsafe { schulte_game_begin(h2) };
    clock2.advance(60_000_000);
    play_all(h2, &mut clock2);

    let mut written2 = 0usize;
    let mut is_best2 = 0u8;
    let mut out2 = vec![0 as c_char; 2048];
    // SAFETY: all pointers live and sized.
    let rc = unsafe {
        schulte_store_record(
            h2,
            saved_c.as_ptr(),
            out2.as_mut_ptr(),
            out2.len(),
            &mut written2,
            &mut is_best2,
            NOW_MS,
        )
    };
    assert_eq!(rc, OK);
    assert_eq!(is_best2, 0, "slower run must not claim a best");
    // SAFETY: h2 is live.
    unsafe { schulte_game_free(h2) };
}

#[test]
fn best_micros_reads_the_stored_best() {
    let json = CString::new(
        r#"{"schemaVersion":1,"bests":[{"ruleId":"asc","size":5,"elapsedMicros":12345000,"errors":2}],"history":[]}"#,
    )
    .unwrap();
    let asc = CString::new("asc").unwrap();
    let desc = CString::new("desc").unwrap();

    // SAFETY: all strings live.
    let got = unsafe { schulte_store_best_micros(json.as_ptr(), asc.as_ptr(), 5) };
    assert_eq!(got, 12_345_000);

    // No entry for this rule/size pair.
    // SAFETY: all strings live.
    let missing = unsafe { schulte_store_best_micros(json.as_ptr(), desc.as_ptr(), 5) };
    assert_eq!(missing, -1);

    // SAFETY: all strings live.
    let wrong_size = unsafe { schulte_store_best_micros(json.as_ptr(), asc.as_ptr(), 7) };
    assert_eq!(wrong_size, -1);
}

#[test]
fn best_micros_handles_hostile_input() {
    let bad = CString::new("not json").unwrap();
    let asc = CString::new("asc").unwrap();
    // SAFETY: null is tolerated by contract.
    assert_eq!(
        unsafe { schulte_store_best_micros(ptr::null(), asc.as_ptr(), 5) },
        -1
    );
    // SAFETY: null rule id tolerated.
    assert_eq!(
        unsafe { schulte_store_best_micros(bad.as_ptr(), ptr::null(), 5) },
        -1
    );
    // SAFETY: unparseable document tolerated.
    assert_eq!(
        unsafe { schulte_store_best_micros(bad.as_ptr(), asc.as_ptr(), 5) },
        -1
    );
}

#[test]
fn average_micros_matches_the_core_formula() {
    // 5x5 = 25 cells, 25s total -> 1s per cell.
    assert_eq!(schulte_average_micros(5, 25_000_000), 1_000_000);
    // Integer division truncates, it does not round.
    assert_eq!(schulte_average_micros(3, 1_000_000), 111_111);
    // Impossible sizes report -1 rather than dividing by zero.
    assert_eq!(schulte_average_micros(0, 1_000_000), -1);
}

#[test]
fn average_micros_survives_extreme_input() {
    // Must not overflow or go negative on absurd durations.
    assert!(schulte_average_micros(7, u64::MAX) > 0);
    assert_eq!(
        schulte_average_micros(255, u64::MAX),
        i64::MAX / (255 * 255)
    );
}

#[test]
fn store_record_size_probe_with_a_null_buffer_reports_the_size() {
    // Regression: the JNI two-pass protocol probes with a null `out`. The C
    // layer used to reject that as ERR_NULL, so every save silently failed and
    // no run was ever persisted.
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    // SAFETY: h is live.
    unsafe { schulte_game_begin(h) };
    play_all(h, &mut clock);

    let empty = CString::new("").unwrap();
    let mut written = 0usize;
    let mut is_best = 0u8;
    // SAFETY: a null buffer with len 0 is the documented probe form.
    let rc = unsafe {
        schulte_store_record(
            h,
            empty.as_ptr(),
            std::ptr::null_mut(),
            0,
            &mut written,
            &mut is_best,
            NOW_MS,
        )
    };
    assert_eq!(
        rc, ERR_BUFFER_TOO_SMALL,
        "a null out buffer must be treated as a size probe, not an error"
    );
    assert!(written > 0, "probe must report the required size");

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn record_persists_a_timestamp_and_per_step_timing() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    // SAFETY: h is live.
    unsafe { schulte_game_begin(h) };
    play_all(h, &mut clock);

    let empty = CString::new("").unwrap();
    let mut written = 0usize;
    let mut is_best = 0u8;
    let mut out = vec![0 as c_char; 4096];
    // SAFETY: all pointers live and sized.
    let rc = unsafe {
        schulte_store_record(
            h,
            empty.as_ptr(),
            out.as_mut_ptr(),
            out.len(),
            &mut written,
            &mut is_best,
            NOW_MS,
        )
    };
    assert_eq!(rc, OK);
    // SAFETY: callee wrote a NUL-terminated string.
    let json = unsafe { std::ffi::CStr::from_ptr(out.as_ptr()) }
        .to_str()
        .unwrap();
    assert!(
        json.contains("\"recordedAtMs\""),
        "missing timestamp: {json}"
    );
    assert!(
        json.contains("\"stepMicros\""),
        "missing step timing: {json}"
    );
    assert!(
        json.contains("\"tapOrder\""),
        "missing replay order: {json}"
    );

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}

#[test]
fn stats_json_reports_todays_numbers() {
    let mut clock = TestClock::new(0);
    let h = new_game(3, "asc", &mut clock);
    // SAFETY: h is live.
    unsafe { schulte_game_begin(h) };
    play_all(h, &mut clock);

    let empty = CString::new("").unwrap();
    let mut written = 0usize;
    let mut is_best = 0u8;
    let mut out = vec![0 as c_char; 4096];
    // SAFETY: all pointers live and sized.
    let rc = unsafe {
        schulte_store_record(
            h,
            empty.as_ptr(),
            out.as_mut_ptr(),
            out.len(),
            &mut written,
            &mut is_best,
            NOW_MS,
        )
    };
    assert_eq!(rc, OK);

    let rule = CString::new("asc").unwrap();
    let shuffle = CString::new("").unwrap();
    let mut need = 0usize;
    // SAFETY: null out is the size probe.
    let rc = unsafe {
        schulte_store_stats_json(
            out.as_ptr(),
            rule.as_ptr(),
            shuffle.as_ptr(),
            3,
            NOW_MS - 1000,
            NOW_MS + 1000,
            std::ptr::null_mut(),
            0,
            &mut need,
        )
    };
    assert_eq!(rc, ERR_BUFFER_TOO_SMALL);
    let mut sbuf = vec![0 as c_char; need + 1];
    // SAFETY: sbuf is `need + 1` bytes.
    let rc = unsafe {
        schulte_store_stats_json(
            out.as_ptr(),
            rule.as_ptr(),
            shuffle.as_ptr(),
            3,
            NOW_MS - 1000,
            NOW_MS + 1000,
            sbuf.as_mut_ptr(),
            sbuf.len(),
            &mut need,
        )
    };
    assert_eq!(rc, OK);
    // SAFETY: callee wrote a NUL-terminated string.
    let stats = unsafe { std::ffi::CStr::from_ptr(sbuf.as_ptr()) }
        .to_str()
        .unwrap();
    assert!(stats.contains("\"todayCount\":1"), "got {stats}");
    assert!(stats.contains("\"totalRuns\":1"), "got {stats}");

    // SAFETY: h is live.
    unsafe { schulte_game_free(h) };
}
