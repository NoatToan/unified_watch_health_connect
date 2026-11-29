# Unified Health — Claude Code guide

One Android app that connects directly over BLE to watches of every supported brand (Garmin,
Huawei/Honor, Zepp/Amazfit/Xiaomi, Coros, plus Bluetooth SIG standard devices) and syncs health
data locally. Kotlin, Jetpack Compose (Material 3), Hilt, Room, Health Connect. Replies to the user
are in Vietnamese; code, comments and commit messages are in English.

## Working model
- **Coding is delegated to Sonnet subagents.** The main session researches, plans, splits the work,
  reviews the diff and records decisions; it does not write feature code itself.
  - `android-coder` — features, UI, refactors, bug fixes in `core/*`, `feature/*`, `app/`, `scripts/`
  - `wearable-driver-engineer` — one `:driver:<brand>` module against the `core:ble` contract
  - `device-protocol-re` — reverse-engineer a vendor APK, then implement its driver
  - `e2e-flows` — E2E UI flows, mock devices, seeded data, screenshot report
  Give each agent a self-contained brief (goal, files, constraints, how to verify). Independent
  tasks run in parallel; tasks touching the same files run one after another.
- **Everything under `docs/` goes through DeepSeek via `claude-deepseek -p "<prompt>"`** (D-003):
  reading, grepping, summarizing or editing protocol specs, analysis, research, `docs/re-evidence/`,
  `docs/DECISIONS.md` and the rest of `docs/`, plus raw RE dumps in `../rea-output/<brand>/`. Neither this
  session nor the Sonnet agents read `docs/` directly; they work from DeepSeek's distilled result, which
  the coding brief carries. Run it inside the repo with `--permission-mode bypassPermissions < /dev/null`,
  log to `tmp/`, and review `git diff` whenever it edits a doc. `claude-deepseek` is a script on
  PATH (`~/bin`), so it also works from non-interactive shells. Do not use `claude-personal` for DeepSeek.
  A session started through `claude-deepseek` (config dir `~/.claude-deepseek`) *is* the DeepSeek worker:
  it reads `docs/` and the dumps directly, never calls `claude-deepseek` itself, and keeps its scratch
  files in `tmp/`.
- **Temp files live in `tmp/` at the repo root** (gitignored), not `/tmp` or a session scratchpad:
  macOS wipes `/tmp` at boot, so anything kept only there is gone after the next restart. Logs,
  captures, decoded payloads and drafts waiting on DeepSeek go here. Never put the secret-protocol
  key or sealed plaintext in `tmp/`; it is not hook-guarded (see below).
- After an agent finishes, review its diff and re-run the checks below before reporting done.
- Decide autonomously and log each decision in `docs/DECISIONS.md` (`D-<area><nn>`, date,
  **Chốt** = settled / **Tạm** = provisional, then the reasoning); draft the entry here and have
  DeepSeek insert it, like any other docs edit.
- **Never guess a vendor protocol/message/field number and tag it `[Ext]` without checking
  `docs/re-evidence/<brand>/` first.** Every vendor's own companion app (Garmin Connect, Huawei
  Health, Zepp, …) bundles its full FIT/protocol profile inside the APK, so the real answer is
  almost always already sitting in `docs/re-evidence/<brand>/jadx-base/` — read it (via
  `claude-deepseek -p`, D-003) before inventing a field number from memory or general docs. D-1082
  is the cautionary example: three FIT message/field numbers were guessed `[Ext]` and two of three
  turned out wrong, discoverable by grepping evidence already on disk.

## Secret protocol module (sealed auth/bind core)
- `secret-protocol/api` is **public and readable**: `SecretAuth`, `HuaweiChannel`,
  `XiaomiChannel`, request/result types. Public drivers import only this module.
- `secret-protocol/impl` is **sealed**: the Huawei HiChain3 and Xiaomi PSK/cloud bind core. Its
  real source is a GPG-encrypted bundle (`impl/sealed/*.gpg`) decrypted only into
  `impl/build/unlocked/` during an unlocked build. Do **not** read, grep, edit or copy
  `impl/build/unlocked/`, `impl/sealed/`, or `~/.unified-health-secret-protocol/` unless the
  machine env has `UHA_SECRET_PROTOCOL_READ=1`; the `PreToolUse` hook enforces this. The
  plaintext stub and `impl/build.gradle.kts` are public scaffolding (no secrets) and may be read
  and edited normally; never add real protocol source to `impl/src` in plaintext.
- Builds with the sealed core need `UHA_SECRET_PROTOCOL_KEY` in the env (never commit it). Keep
  the key in a persistent store outside the repo (the OS keychain), never only in `/tmp`: losing it
  makes the bundle undecryptable. With no key/bundle the impl module compiles the stub only and
  drivers keep their current unsupported-auth behaviour.
- Owner workflow: `scripts/secret-protocol-work.sh` (decrypt to
  `~/.unified-health-secret-protocol`), edit, `scripts/secret-protocol-seal.sh` (re-encrypt).
  Only `:app` depends on `:secret-protocol:impl`; drivers depend on `:secret-protocol:api`.
- The sealed core is clean-path only: never put a vendor CAK/white-box key, signing key,
  `libhichain_sdk_jni.so`, or token extracted from a vendor log in it (D-1226). Encryption does
  not change the (c) boundary.

## Build & test
```
export JAVA_HOME=/opt/homebrew/opt/openjdk@21   # JDK 27 is not supported by AGP; the system x86 JDK cannot run here
./gradlew testDebugUnitTest          # all unit tests (JVM modules: :core:model:test, :core:domain:test)
./gradlew assembleDebug
scripts/e2e.sh                       # E2E flows + build/e2e-report/index.html (needs emulator/device)
```
Check the result: a quiet Gradle run that produced no test-result XML did not run.

## Layout
- `core/model` (pure JVM types) · `core/domain` (repositories, use cases) · `core/data` (Room,
  DataStore, Health Connect, repository impls) · `core/ble` (scanner, GATT, `WearableDriver` contract)
  · `core/designsystem` (theme, components) · `core/demo` (virtual watches for debug/E2E) · `core/testing`
- `driver/<brand>` — one module per vendor protocol; specs in `docs/protocols/`, evidence in `docs/re-evidence/`
- `feature/{onboarding,home,activity,devices,profile,races}` — screens + ViewModels; depend on domain/designsystem only
- Watch model recognition: `core/model/.../WatchModel.kt` (regex matcher) + generated `WatchCatalog.kt`;
  product images `core/designsystem/src/main/res/drawable-nodpi/watch_<id>.webp` via `scripts/gen_watch_catalog.py`
