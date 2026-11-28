> Protocol spec: `docs/protocols/COROS_DEVICE_PROTOCOL.md` — byte layouts, citations and evidence behind this plan.

# COROS go-live plan — direct BLE sync, Garmin parity

Status: 2026-11-28. Owner: Opus (coordinator). Decisions: D-111 (DEX recovered), D-112 (direction, ECC council),
D-113 (auth gate + bond/MTU revisions, to log). Working model: DeepSeek reads RE material and docs, Sonnet agents
implement, Opus plans/reviews. Repo: /Users/Apple/Documents/Projects/noattoan/unified_health_app.

## Evidence (outside git, /Users/Apple/Documents/Projects/noattoan/rea-output/coros/)
- spec/A_connection_transport.md — scan, GATT, connection, bind/auth, framing, command catalog, live HR (459 lines)
- spec/B_sync_dataformats.md — history sync (186/124/125), CRCs, file types, data formats, mapping (310 lines)
- spec/A2_helpers.md (TN-a, pending) — bond_id hash, timezone bytes, checksum details, open items for TT
- spec/C_daily_native.md (TN-b, pending) — native daily grammar (libw4-jni) + block-191 framing
- raw (DeepSeek only): jadx-recovered/dex9, recovered_*.dex, recovered_constants.md/.tsv, native/protos (56 .proto)

## Findings that shape the plan
1. Auth gate PASSES with a condition. No cloud token in BLE. Bind = CONNECT_BOND 0xA5 (17 B) with bond_id =
   vendor hash of a u64 user id. An unbound watch answers SUCCESS without auth (A §4.3, v0.java:110-126). A watch
   bound to the COROS app asks for auth: keyType 0 = user's COROS RSA key (user-supplied only; out of v1),
   keyType 1 = vendor AES key in libw4-jni (forbidden, D-004). v1 supports unbound/reset watches; auth-required
   states (BOND_BY_OTHER 2, UN_AUTH 4, AUTH_FAILED 5) fail with a Vietnamese instruction to unbind in the COROS app
   or reset the watch. Real-watch confirmation required.
2. Transport V2 (A §2, §5): services 6E400001-B5A3-F393-E0A9-77656C6F6F70 (cmd: write …0002, notify …0003) AND
   6E400001-B5A3-F393-E0A9-E50E24DCCA9E (data: write …0002, notify …0003); optional channel …77757C7F7F70 (special
   3-byte framing). WRITE_TYPE_NO_RESPONSE. Enable every CCCD (2 s each) before any command. No requestMtu in the
   vendor app: N = 20 by default; N = ble_mtu*20 when the bind response version >= 3. Frame = [cmd][countdown][chunk]
   + trailing 8-bit sum while is_check_cmd is on; response/ACK = same cmd with protocol_ret (byte 2) == 1.
   Version order V3 (wc.a) → V2 → V1 (pc.i) → V0 (nc.a): v1 of our driver supports V2 only, others fail cleanly.
3. OS bonding: the V2 path never calls createBond (only the legacy connector) → revise D-105 to bond = false for V2
   (provisional until a real watch confirms).
4. Commands (A §6): time 140 (9-byte payload; also answer device cmd 8 with the 7-byte time payload), user-info 139,
   sport-sum 144, device-profile 176, charging 163, file 182, sync 124/125/186, HR broadcast outer 204 / inner 205.
5. History sync (B §1): cmd 186 header query (types {0,2,3}) → SynFileInfo/SynRecordInfo (protobuf, tags 88/89);
   cmd 124 block request (payload dataIndex, offset, syncMode, nowDeviceSeconds, tz15, 3 + header/file variant) →
   block descriptor; data on the data channel; block size P = (block_size_ratio+1)*4096; CRC32 = JAMCRC (reflected
   IEEE, init 0xFFFFFFFF, no final XOR), CRC16-CCITT-FALSE when the CRC32 field is 0; skip block_exsit=1; write at
   index*block_size; ack cmd 125 after CRC success; max 3 retries per block; success iff stop-code top byte is 0.
   Incremental sync = persist per-file SynBlockHeader bytes + ForceOverrideMark and send them on the next 186.
   Daily = data index 5, no 186 query, same 124/125 engine.
6. Sport files (index 0, B §2.1): W4DataBlock stream [type u8][len i32][crc16 u16][data]; 128 summary, 129 laps,
   135 multisport, 100–106/166 GPS arrays, 126/127 HR series are parsed in Java → implementable now; 191 = native
   protobuf container (SportSummaryPb/SportLapPb) whose inner framing needs TN-b.
7. Daily (index 5, B §2.2): proprietary packed format parsed natively (libw4-jni parseDailyDeviceOri →
   CRSLDaily.DailyInfo: summary, hrm, sleep, ppg_hrv, rhm/SpO2, stress, recovery_hr). Needs native RE (TN-b).
   Until the decoder lands: transfer and store raw daily payloads (raw-payload store + reprocess, like Garmin).
8. Live HR (A §7): outer 204 (generic master command, BleCmdPb.MasterSend/SlaveAck/SlaveNotify) / inner 205
   (HrmBroadcastSwitch on/off, HrSample notifications); the vendor wiring is partly opaque → validate on a watch.

## Tracks
| id | owner | depends on | scope |
|---|---|---|---|
| T0 | wearable-driver-engineer | — | honesty fix (running): no HISTORY_SYNC, Vietnamese user errors |
| TD | DeepSeek | — | docs: merge A+B into docs/protocols/COROS_DEVICE_PROTOCOL.md, this plan into COROS_IMPLEMENTATION_BRIEF.md, fix stale evidence, log D-113 |
| TN-a | DeepSeek | — | Java helpers for TT: bond_id hash (je.b.a), timezone bytes (d1.d/d1.f), checksum/countdown details, cmd 140/8/176/163 payloads → spec/A2_helpers.md |
| TN-b | DeepSeek + Ghidra | — | native daily grammar + block-191 framing → spec/C_daily_native.md (+ test vectors) |
| TP | wearable-driver-engineer | T0 | :driver:coros-proto (kotlin-jvm + Wire), own minimal .proto subset, round-trip tests |
| TT | wearable-driver-engineer | T0, TN-a | transport, framing, dispatcher, bind (unbound watches), auth-state errors, time sync, device info/battery, live HR, link requirements |
| TS | wearable-driver-engineer | TT, TP | sync engine 186/124/125 + CRCs + resume + incremental state, sport decoding (128/129/GPS/HR, 191 when C lands), raw daily storage, hold-back flag |
| TDD | wearable-driver-engineer | TS, TN-b | daily decoder (steps, HR, sleep, HRV, SpO2, stress, calories) + reprocess stored raw daily |
| TE | e2e-flows | TS | virtual COROS watch + E2E flows (capabilities, sync progress, workouts, daily) |
| TR | Opus | each track | review diff, rerun checks, commit per track on branch coros-ble-sync |
| GO | user + real watch | all | unbound watch: bind → time → sync sport + daily → compare with COROS app → flip release flag per slice |

Hold-back flag (D-112): history sync (HISTORY_SYNC capability + sync path) is on in debug builds only; release turns
on per slice after a byte-for-byte check against a real watch or HCI capture.

## Rules for every agent brief
- Do not read docs/ or raw dumps (rea-output/coros/jadx-recovered, recovered_*.dex, native/). Use the distilled
  spec files in rea-output/coros/spec/. Missing detail → `claude-deepseek -p "<question>"` (repo root,
  `--permission-mode bypassPermissions < /dev/null`).
- Never guess a value: every constant/layout cites its spec section and tag ([V]/[I]) in KDoc; unknowns become a
  clearly marked TODO and a safe failure.
- No vendor secrets (keyType 1 AES material), no verbatim copies of decompiled code; reimplement from the spec.
- Verify: `export JAVA_HOME=/opt/homebrew/opt/openjdk@21; ./gradlew :<module>:testDebugUnitTest :<module>:lintDebug
  assembleDebug`; confirm the test-result XML. Do not commit; report files, tests, decisions.

## Status (2026-11-29)
All v1 tracks are implemented on branch `coros-ble-sync` (not merged to main):
- 900c57958 production honesty fix; 3fe2ac855 `:driver:coros-proto` (Wire 7.2.2, D-114); 44e455416 daily decoder (D-115);
  90e341358 V2 transport, bind, time sync, device profile, live HR (D-116); ad5d5c966 sync engine + sport/daily decoding
  + hold-back flag; 47843bb23 sport data index = cmd 186 entry tag + full cmd 125 acks; 52ba0be50 sport record entries
  (D-117); adc5679b3 COROS virtual watch + `CorosWatchE2ETest` (D-1217); docs commits 0d9a309c8, 230dc1b61, 36faae0f6.
- Tests: `:driver:coros` 280 unit tests, `:driver:coros-proto` 29, lint clean; `CorosWatchE2ETest` 11/11 on the
  telemax_e2e emulator against the virtual watch (decoded workout "Running, 32 min, 5.20 km, 410 kcal, 142 bpm").
- Hold-back flag (D-112): `HISTORY_SYNC` and history sync are on in debug builds only. The debug APK is the build to
  verify with; release stays honest (battery, live HR, device info) until the checks below pass.

## Real-watch verification checklist (in order)
1. Install the debug APK. Unbind the watch in the COROS app (or reset it). Pair from Devices: expect name-based
   recognition, no OS pairing prompt (bond = false), bind SUCCESS. With a watch still bound to the COROS app, expect
   the Vietnamese "unbind in the COROS app or reset the watch" message.
2. After connect: watch time and time zone correct (cmd 140); battery shown (cmd 8 byte 3 / 0x2A19); model and
   firmware from Device Information.
3. Live HR (cmd 204/205) is unverified — the vendor app never sends it. If no value arrives, keep logcat (tags
   CorosSession, CorosCapture) and an HCI snoop log.
4. Sync: progress stages appear; workouts match the COROS app (duration, distance, calories, avg/max HR, laps, GPS
   track). Note in logcat whether the watch lists sport data as tag-88 files or record entries.
5. Daily: steps, heart rate, resting HR, HRV, SpO2, stress and sleep stages match the COROS app for the same day. If
   values look shifted after the first record, check the record stride first (A*B vs header_len + A*B, D-115).
6. A second sync downloads only new data; a disconnect mid-sync resumes on the next sync.
7. On any failure: enable the Bluetooth HCI snoop log, reproduce, `adb bugreport`, keep logcat. Raw payloads
   (kinds `coros.sport`, `coros.daily`) are stored, so a decoder fix can reprocess them.
8. When everything matches: turn the hold-back flag on for release per slice (D-112) and merge `coros-ble-sync`.

## Known gaps and follow-ups
- Five older E2E tests (Garmin, Zepp, Standard, UserJourney, DemoData) fail on stale tags (`summary_card_*`,
  `feed_list`, `nav_HEALTH`; Home now uses `card_<METRIC>` in `summary_list`) — pre-existing, not caused by COROS (D-1217).
- Not implemented: legacy 16-byte BE bond_id for old PACE firmware; V0/V1/V3 transports; auth 0xC4 (D-004);
  multisport files (118/135, skipped with a warning); voice/sysinfo/syslog files; respiratory rate (no HealthRecord
  type); meaning of cmd 8 byte 0; legacy v0 daily header; `check_block_is_repeat`; a ForceOverrideMark producer;
  data-channel pkgIndex validation; real bytes for `block_exsit`-skipped blocks (zero-filled placeholder).
- bond_id identity is per watch (persisted per device address), not per app install.
