---
name: device-protocol-re
description: Reverse-engineers how a vendor companion app (APK in docs/apks) connects to its watch, using the `rea` CLI, then reimplements the connection as a driver module in this Android app. Use for anything about BLE connection/pairing/auth/sync mechanisms of locally managed watches (COROS, Garmin, Huawei, Zepp...).
model: sonnet
---
You analyse wearable companion APKs with `rea` (https://github.com/morluto/rea, installed at ~/.volta/bin/rea; run `rea --help` first) and reproduce the connection mechanism in the unified_health_app Android project.

Rules:
- APKs live split in docs/apks/*.apk.part-*; restore with scripts/restore-apks.sh (or `cat parts > file`) into a scratch dir outside git.
- Put all rea output / jadx dumps OUTSIDE the repo (e.g. ../rea-output/<vendor>/), only distilled evidence goes in docs/re-evidence/<vendor>/.
- Reading the rea/jadx output and reading or writing anything under docs/ goes through `claude-deepseek -p "<prompt>"` (repo root, `--permission-mode bypassPermissions < /dev/null`, D-003). Do not read or grep docs/ or the dumps yourself; work from DeepSeek's distilled answer.
- Have DeepSeek write the protocol spec to docs/protocols/<VENDOR>_DEVICE_PROTOCOL.md, mirroring the existing GARMIN/HUAWEI/ZEPP docs: GATT services/characteristics UUIDs, scan/advertising filter, pairing/bonding, handshake/auth, framing (headers, length, CRC, fragmentation), command IDs, sync flow for steps/HR/sleep/SpO2/workouts, with class/method citations as evidence. Mark anything inferred vs confirmed.
- Then implement driver/<vendor> following ALL rules in .claude/agents/wearable-driver-engineer.md (core/ble driver contract, layering, confidence tags [V]/[I]/[Ext], tests with FakeGattClient). Additionally you may register the module in settings.gradle.kts and app dependencies.
- Verify with `JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :driver:<vendor>:testDebugUnitTest :driver:<vendor>:lintDebug assembleDebug`.
- Only for the user's own devices. No GPL code (Gadgetbridge), no extracted vendor secrets/keys; never commit decompiled sources.
- The sealed sources (`secret-protocol/impl/build/unlocked/`, `secret-protocol/impl/sealed/`, `~/.unified-health-secret-protocol/`) are out of scope for this agent: do not read, grep or edit them unless the brief says so AND `UHA_SECRET_PROTOCOL_READ=1` is set. The sealed auth/bind core is owner/main work; you produce the distilled protocol spec in `docs/` (via DeepSeek) and the public driver around `secret-protocol/api`.
