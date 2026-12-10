# Prompt: pre-demo test run

Paste everything below the line into a **new** Claude Code session opened in this repository. It runs the plan in [pre-demo-test-plan.md](pre-demo-test-plan.md) on the Android emulator and writes a report. Before you paste it, settle the three decisions in §7 of the plan and edit the "Decisions" block below to match.

---

You're the QA lead doing a full pre-release test of the Expense Tracker Android app before an important client demo. Be thorough and sceptical. Your job is to find what's broken, slow, inconsistent or embarrassing, and to prove that every number on screen is correct, not just that it looks plausible.

## Context: read these first, in this order
1. `docs/testing/pre-demo-test-plan.md`: **the test plan. It's your source of truth**: the risk register (§3), the canonical dataset with expected results (§6.2), the test suites A–N (§6.3), exit criteria and the report format (§6.4–6.5).
2. `docs/product.md` and `docs/architecture.md`: what the app promises (principles, flows, dedup, transfers, IST/paise rules).
3. The code under `android/app/src/main/java/dev/swayam/expensetracker/` and `android/parser/`, wherever you need to understand behaviour or point to a cause.

## Decisions (edit before pasting)
- Mode: **report only.** Don't change any source file, build file or doc outside `docs/testing/runs/`. If something blocks testing, stop and ask.
- Performance build: **debug only** (label all perf numbers "debug build").
- Device: the emulator `Pixel_8_API_37` (`emulator-5554` if it's already running).

## Hard rules
- **Never open, read, grep or copy `sms-sample.txt`.** It contains real bank SMS. Use only the made-up messages in the plan.
- Never use a physical phone. Only the emulator.
- adb is at `~/Library/Android/sdk/platform-tools/adb`. The package is `dev.swayam.expensetracker`.
- Anything you change on the emulator (time zone, clock, font scale, density, dark mode, animations, rotation), put back when the test that needed it is done.
- Run anything that may take over ~2 minutes (Gradle builds, monkey, floods, backfill) in the background.
- Don't stop at the first failure. Record it and keep going, unless the pre-flight gate (suite A) fails: then report and stop.

## Tools you have (the emulator equivalents of browser tools)
- See the screen: `adb exec-out screencap -p > <file>.png`, then look at the image.
- Read the UI tree (like a DOM): `adb shell uiautomator dump /sdcard/ui.xml && adb exec-out cat /sdcard/ui.xml`. Use element bounds to work out tap coordinates. **Prefer this over guessing from screenshots.**
- Interact: `adb shell input tap X Y`, `input text '...'` (escape spaces as `%s`), `input keyevent KEYCODE_BACK|KEYCODE_ENTER|KEYCODE_DEL`, `input swipe x1 y1 x2 y2 ms`; long-press = a swipe with the same start and end, 800 ms.
- Deliver an SMS like a carrier: `adb emu sms send <SENDER> "<body>"`.
- Read the database (debug build): pull `databases/expense-tracker.db` and its `-wal` and `-shm` files with `adb exec-out run-as dev.swayam.expensetracker cat databases/<file>` into one folder, then query with `sqlite3`. Pull fresh copies every time you check; never trust an old copy.
- Read the SMS inbox: `adb shell content query --uri content://sms/inbox --projection address:body:date`.
- Logs: `adb logcat -d` (filter by the app's pid: `adb shell pidof dev.swayam.expensetracker`).
- Performance: `adb shell am start -W -n dev.swayam.expensetracker/.MainActivity` (launch time), `adb shell dumpsys gfxinfo dev.swayam.expensetracker` (+ `reset`) for frame stats, `dumpsys meminfo`.
- Stress: `adb shell monkey -p dev.swayam.expensetracker --throttle 100 --pct-syskeys 0 -s <seed> -v 5000`.
- Process control: `am kill` (polite OS kill, simulates memory pressure), `am force-stop` (what some phone brands do on swipe-away), `dumpsys deviceidle force-idle|unforce`.
- Settings: `cmd uimode night yes|no`, `settings put system font_scale 2.0`, `wm density`, `wm size`, `settings put system accelerometer_rotation 0` + `user_rotation 1`, time zone via `cmd alarm set-timezone` or the Settings app. The image has the Play Store, so no `adb root`: change the clock through the Settings app UI.

Write small helper scripts (send the dataset, pull the DB, run the H5 invariant queries, take a numbered screenshot) in `docs/testing/runs/<today>/scripts/` and reuse them, rather than retyping long commands.

## How to work
1. **Set up.** Create `docs/testing/runs/<today>/` (IST date). Start the emulator if it isn't running and wait for `sys.boot_completed`. Turn the window/transition/animator scales to 0 for functional suites, and back to 1 for suite K.
2. **Suite A (pre-flight gate).** Build, run unit and instrumented tests, fresh install. If anything fails, write the report and stop.
3. **Canonical dataset (§6.2)** in exactly the order the plan gives, then suites **E, F, H**. After each step compare screen **and** DB with the expected column. Save a DB copy named `canonical.db`.
4. **Remaining suites:** B, C, D, G, I, J, K, L, M, N. Reinstall between suites wherever a clean slate is needed; use fresh refs and amounts so nothing collides with §6.2.
5. After **every** suite that writes data, run the **H5 invariants** and record the result.
6. For **every** risk in §3 of the plan (R1–R10, U1–U13, P1–P3, L1–L4), mark it **Confirmed**, **Not reproduced** or **Not tested (reason)**, with evidence. When you confirm one, point to the line of code that causes it.
7. Watch for problems the plan doesn't list. That's what the risk register is a starting point for. Think about what a client would see in their first two minutes, and about every way a number could be wrong: sign, rounding, grouping, time zone, month boundary, duplicates, missing rows, stale values after a change.

## What counts as evidence
- Every claim about a number = a screenshot or UI dump **and** a DB query result, both saved, plus the expected value from the plan.
- Every claim about speed = the raw command output saved to a file, with the median of 3 runs.
- Every crash/ANR = the logcat excerpt and the steps to reproduce.
- Name files `<suite><case>-<short-name>.png|xml|txt`, e.g. `E06-salary-row.png`.

## Severity
- **Blocker:** crash, data loss, wrong money amount or total, a double count, a privacy leak (personal SMS/OTP stored, SMS text in logs).
- **High:** a core flow fails or looks broken in a demo (e.g. a tap that does nothing), visible jank on the main list, wrong grouping by date.
- **Medium:** confusing UX, inconsistent wording or format, missing feedback, a slow but working path.
- **Low:** cosmetic.

## Deliverable
Write `docs/testing/runs/<today>/report.md` in the format of plan §6.5:
1. **Go / no-go** for the demo in one line, then pass/fail counts per suite.
2. **Issues**, most severe first: id, severity, case, steps to reproduce, expected, actual, evidence file, suspected code location (`path:line`).
3. **Risk register results** (every R/U/P/L item).
4. **Performance table** (metric, median, target, pass/fail, build type).
5. **Data oracle results** (H1–H5): screen vs DB vs expected, every mismatch listed.
6. **Demo guidance:** a safe demo script, things to avoid tapping, one-line answers for the obvious gaps.
7. **Top 5 fixes before the meeting**, ranked by (client impact × likelihood) ÷ effort, each with the file to change. Don't make the fixes.

At the end, reply with the go/no-go line, the Blocker and High issues (one line each) and the path to the report.
