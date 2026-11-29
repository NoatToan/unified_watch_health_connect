# Huawei / Honor direct BLE — clean-path plan and implementation brief

Date: 2026-11-29. Author: DeepSeek planner (this session; the same session reviews the
implementation later). Audience: `wearable-driver-engineer` (driver/huawei), `android-coder`
(core/*, feature/*, app/*), `device-protocol-re` (HiChain3 spec), `e2e-flows`. The owner runs the
real-watch matrix.

> **Re-scope 2026-11-29 (D-1227 draft):** the HiChain3 / HiChain auth implementations (HW-08,
> HW-09) now live in the sealed `:secret-protocol` module, not in `driver/huawei`. HW-01..HW-07,
> HW-10..HW-13 stay as written; HW-07 is the spec the sealed implementation consumes. See
> `docs/plans/SECRET_PROTOCOL_MODULE_PLAN.md` and §7.1 for what is scaffolded and what code is
> still missing.

Tag legend: **[V]** read directly in the decompiled Huawei Health source or in our Kotlin code;
**[I]** inferred from names/structure/logs; **[Ext]** public standard / open-source specification
(not Huawei's APK); **[?]** unknown, needs a real watch or a spec extraction. Every claim below has
a citation. Do not silently promote a **[?]** to a fact.

Evidence roots (all paths relative to the repo root unless absolute):
- Huawei Health 17.0.7.310 decompile: `docs/re-evidence/huawei/jadx-out/sources/` (class paths below
  are relative to that directory).
- Huawei Health APK: `docs/apks/huawei-health-17.0.7.310.apk`; native lib
  `lib/arm64-v8a/libhichain_sdk_jni.so` (319,496 bytes).
- Our driver: `driver/huawei/src/main/kotlin/com/unified/health/driver/huawei/`.
- Our BLE contract: `core/ble/src/main/kotlin/com/unified/health/core/ble/`.
- Analysis docs: `docs/analysis/HUAWEI_AUTH_CRYPTO_ANALYSIS.md`,
  `docs/analysis/HUAWEI_CONNECTION_ANALYSIS.md`, `docs/protocols/HUAWEI_DEVICE_PROTOCOL.md`,
  `docs/protocols/HUAWEI_IMPLEMENTATION_BRIEF.md`, `docs/DECISIONS.md` (D-301..D-326, D-902).

---

## 0. Executive answer (read this first)

1. **There is no Huawei cloud call in the bind/auth path.** Unlike Xiaomi's `verifyMode==1`
   (Passport service token for `miothealth`, app-signature-locked, D-1193), Huawei Health's
   device-auth path is local: the watch and the phone exchange HiChain messages over BLE command
   `0x0128`; the HiChain3 group is created locally and stored in `<app files>/hcgroup.dat`. The only
   network use near the handshake is **optional network time** for the 0x0105 time-sync fallback
   (`cku.java:180-193` → `GRSManager`), which our app does not need. **[V]**
2. **The `authenticVersion == 0` "no app auth" branch that D-322/D-323 rely on is debug-build only.**
   `cke.d` calls the no-auth method `cke.c` only when `CommonUtil.ao()` is true
   (`cke.java:45-48`). `CommonUtil.ao()` = `BuildTypeConfig.c()` = build type `2`
   (`health/compact/a/CommonUtil.java:1963-1965`, `com/huawei/hwlogsmodel/common/LogConfig.java:179-181`,
   `health/compact/a/BuildTypeConfig.java:60-62`), and the release APK is `BUILD_TYPE = "release"`
   (`com/huawei/health/BuildConfig.java:12`; `LogUtil.java:60` feeds that into `BuildTypeConfig`).
   In the release app, **every** watch goes through the legacy path `cke.e` (`cke.java:67-83`), even
   when `authenticVersion == 0`. For version 0 the CAK lookup returns `""`
   (`cku.a(0)` at `cku.java:259-283`), so the token key becomes the public `0x01 0x00`
   (`cku.java:231-257`), but the **bind work key** still comes from embedded constants
   (`cjy.java:280-286`, arrays at `cjy.java:32-37`). **[V]**
3. Consequently, **no Huawei/Honor model is proven clean today**. The honest clean-path matrix is:
   - `authenticVersion == 0`: **potentially clean, unverified**. Two candidate flows must be measured
     on a real watch: (A) skip auth (the debug-branch behaviour our driver ships today,
     `HuaweiSession.kt:261-263`), and (B) the release-parity legacy 0x0113 with an empty CAK (the key
     is the public `0x0100`, no Huawei secret). If the watch then requires 0x010E, the vendor binds a
     work key derived from embedded `cjy` constants → **(c)** unless the watch accepts a key we choose
     (a debug probe can answer this).
   - `authType 4` (HiChain3): the **only** broad clean candidate. Huawei's implementation is the
     bundled `libhichain_sdk_jni.so` (OpenHarmony hichain: ISO/IEC 11770-3-style PAKE, HKDF, HMAC,
     AES-GCM, local group DB). Bundling/calling that `.so` is forbidden **(c)**. A clean-room Kotlin
     implementation from the public OpenHarmony/ISO specification + the **user-typed watch PIN** uses
     only (a)+(b); it is a real protocol-implementation project, gated on a real watch.
   - `authType 1/3` (HiChain): Huawei Health uses the EMUI system service `HwDeviceAuthManager`
     (class not in the APK; the analogous HiChain3 system path requires signature/privileged
     permissions `com.huawei.permission.ACCESS_DEVICE_GROUP_MANAGER` /
     `ACCESS_HW_GROUP_AUTH_SERVICE`, `ohos/security/deviceauth/sdk/utils/DeviceUtil.java:40-44,120-150`).
     On non-EMUI/Honor phones Huawei Health falls back to HiChainLite (`ckx.java:37-45`). Clean-room
     HiChain (profile B, after HiChain3) is the only clean candidate; otherwise **(c)**.
   - `authType 2/8` (HiChainLite): first pairing needs the PIN **and** the white-box CAK
     (`cni.java:128-143`). The PIN alone is never enough. Reconnect only needs the 16-byte stored
     secret (`cni.java:111-126`), but that secret only exists after a CAK-based first pairing and is
     not obtainable from the watch → **(c) unsupported**.
   - `authType 0/5/6/7/other` with `authenticVersion != 0` (legacy HMAC): CAK white-box
     (`cku.java:231-283`) → **(c) unsupported**.
4. **The owner's suspicion of a Xiaomi-style cloud/app-level auth blocker is not what Huawei has.**
   Huawei's bind/auth is local; the blocker is (i) the white-box CAK for legacy/HiChainLite,
   (ii) Huawei's signature-gated EMUI system service for HiChain, and (iii) the bundled native
   hichain library for HiChain3. There is no cloud bind endpoint, no account service token, and no
   token-import workaround (Huawei Health's secrets live in SharedPreferences encrypted with a
   non-exportable AndroidKeyStore key, `cpv/cqo`, `HUAWEI_AUTH_CRYPTO_ANALYSIS.md` §6). The only user-account-adjacent
   gate is Huawei Health's own "account switch" login check for devices that advertise the
   capability (`cju.java:91`, `cqf.java:75-93`, `fml.java:110-114`), which is a user login (a), not
   a signature-locked token, and is an app-level check, not a BLE message [I/?].
5. **No model→authType table exists in Huawei Health.** The watch self-reports `authVersion` (0x0101
   TLV 5) and `authType` (TLV 7); the app only branches on those values (`cke.java:37-49`,
   `ckx.java:37-45`, `cnc.java:16-18`, `cni.java:18-20`, `cmz.java:9-11`). Any "Band 9 = mode X"
   table is a hypothesis until measured; the real-watch diagnostic is the source of truth.

---

## 1. Model / auth map

### 1.1 What the watch reports, and how the app branches

After 0x0101 Link Negotiation (`ckv.java:148-269`):

| Field | TLV | Meaning | Code |
|---|---|---|---|
| `authenticVersion` | 5 (first 2 bytes, u16 BE) | legacy CAK version (`0` = vendor "no auth" branch in debug builds) | `ckv.java:258-267`, `cml.b()` |
| `RandA` | 5 (last 16 bytes) | watch challenge | `cml.g()` |
| `authType` | 7 | device support type, the auth selector | `ckv.java:214`, `cml.m(int)` / `cml.j()` |
| `bondStatus` | 9 | 2 = key-miss (phone bonded, watch lost keys) | `ckv.java:101-121`, `cml.e(int)` |
| `encryption` | 12 | 1 = AES-GCM for payloads | `cml.d(int)`, `cjy.java:193` |
| `authKeyInfoFlag` | 17 | adds TLV 14 to 0x0133 when 1 | `ckx.java:70-72` |

**The auth selector is TLV 7, not TLV 17.** `cke.d` reads the getter `cml.j()` (the TLV-7 field) at
`cke.java:37`; TLV 7 fills that field via the setter `cml.m(int)` at `ckv.java:214`. TLV 17 fills a
**different** field via `cml.j(int)`, read back by `cml.f()` at `ckx.java:70`. This corrects the
older §1.1 wording; the driver already implements the correction (`LinkParameters.kt:16-19`).

Selection in `cke.d` (`cke.java:37-49`):

| `authType` (TLV 7) | Predicate | Vendor path |
|---|---|---|
| 1, 3 | `cnc.b` (`cnc.java:16-18`) | 0x0133 SecurityNegotiation → HiChain or HiChainLite |
| 2, 8 | `cni.b` (`cni.java:18-20`) | 0x0133 → HiChainLite |
| 3 (also) | `cni.b` | on non-EMUI, 0x0133 chooses mode 2 |
| 4 | `cmz.c` (`cmz.java:9-11`) | 0x0133 → HiChain3 |
| 0, 5, 6, 7, ≥9 | none of the above | legacy HMAC (0x0113) |
| any, `authenticVersion == 0` | `cke.e` in release; `cke.c` only in debug | legacy in release; skip auth in debug |

Inside 0x0133, the **phone selects a security mode** (`ckx.d`, `ckx.java:37-45`):

| Condition | Mode byte in TLV 1 | Flow |
|---|---|---|
| `android.os.Build`/EMUI ≥ 25 && not HarmonyOS (`cnc.d`, `cnc.java:46-48`) && authType 1/3 | **1** | native HiChain (`HwDeviceAuthManager`) |
| authType 4 | **4** | HiChain3 (`cnd`) |
| otherwise (authType 2/8, and 1/3 on non-EMUI) | **2** | HiChainLite (`cni`) |
| no 0x0133 (legacy) | — | 0x0113 |

The watch answers 0x0133 with a code parsed by `cnc.c` (`cnc.java:50-91`):

| Response TLV | Meaning | Result code | Vendor next step |
|---|---|---|---|
| TLV 1 value 1 | HiChain accepted | 100000 | `HiChainAuthManager.c` → HiChainClient (`ckx.java:214-232`) |
| TLV 1 value 4 + TLV 2 value 1/2 | HiChain3 marker XOR 4 | 5 / 6 | `cnd.a().c(...)` (`ckx.java:27-29,249-259`) |
| TLV 2 value 1/2 | HiChainLite first/reconnect | 1 / 2 | `ckx.e` (`ckx.java:266-302`) |
| TLV 5 | watch UDID (`peerConnDeviceId`) | — | `cnc.b(mac, udid)` (`cnc.java:71-74`) |
| TLV 14 | [I] PIN-required indicator; value != 1 aborts | — | `cnc.java:74-76` |
| TLV 127 | error code | error | `ckx.java:243-246` |

So the values the owner asked about split into two layers:
- **Advertised `authType` (TLV 7)** = 0, 1, 2, 3, 4, 8, other. This is the watch's capability.
- **Negotiated security mode (0x0133 TLV 1)** = 1 (native HiChain), 2 (HiChainLite), 4 (HiChain3).
  Legacy has no 0x0133.
Both must be logged; neither alone tells the whole story.

### 1.2 Which concrete models fall in each bucket

**There is no model table in the APK.** Huawei Health never maps product name/product id to auth
mode; the watch firmware returns TLV 7 and the app branches on it (**[V]** by absence across
`cke/ckx/cnc/cni/cmz/ckp` and the whole `com/huawei/devicesdk`). Therefore the following is a
**hypothesis table for the real-watch matrix**, not a fact. Each row is **[I]/[?]** and must be
replaced by the measured value from the diagnostic (section 12).

| Expected bucket | Models to test first | Why this hypothesis | Clean path |
|---|---|---|---|
| `authVersion == 0`, `authType 0` | old bands/watches (Band 3/4, Watch GT 1/2, Honor Band 4/5) | oldest firmware; vendor kept a debug no-auth branch (`cke.java:52-61`) | Potential (a)+(b): skip-auth or empty-CAK 0x0113. **Unverified**; bind may need (c) |
| legacy HMAC, `authVersion 1/2/3` | Watch GT 2/2 Pro, Band 4/5/6, Honor Band 5/6, Watch Fit 1 | pre-HiChain generation | **No (c)**: CAK white-box |
| `authType 2/8` HiChainLite | Band 6/7, Watch Fit 2, Watch GT 3, Watch D, Honor Band 7, Honor Watch GS 3 | mid-generation; PIN first-pair code exists (`ckp`) | **No (c)**: PIN + CAK |
| `authType 1/3` HiChain | Watch 3/4, GT 3 Pro/GT 4, Watch Ultimate, Honor Watch 4/5 | EMUI/Harmony generation; `HiChainClient` path | **No (c)** via EMUI service; clean-room profile B gated |
| `authType 4` HiChain3 | Band 8/9/10, Watch GT 4/5/6, Watch Fit 3/4/5, Watch 4/5/6, Watch D2, Watch Ultimate 2, Honor Band 9/10, Honor Watch 4/5 | newest generation; `cnd` + bundled `.so` path | **Clean-room gated**: (a)+(b) if the ISO/PAKE port passes |
| `supportAccountSwitch == 1` | some eSIM/HarmonyOS watches | Huawei Health requires its own account login before connect (`cju.java:91`, `cqf.java:75-93`) | Unknown; app-level gate, not a BLE message [I/?] |

Do not ship this table as support claims. The owner fills it from section 12's logcat line.

### 1.3 Secret classification for every input the flows need

| Input | Class | Where it comes from | Allowed? |
|---|---|---|---|
| Watch PIN (4/6 digits) | (a) user-read | watch screen; triggered by 0x012C or the watch's own UI | Yes |
| `RandA`/`RandB`, nonces, session keys | (a) handshake | watch + phone random | Yes |
| Group id, watch UDID, phone UDID, group name/type, service names | (b) public/identifiers | 0x0133 response TLV 5; local JSON constants (`cnd/cmv/cna`) | Yes |
| HiChain ISO message formats, HKDF, HMAC, AES-GCM, DH group | (b) published | ISO/IEC 11770-3 + public OpenHarmony hichain source | Yes (clean-room) |
| CAK / white-box chunks (`HealthWhiteBoxManager`, `cqh`, `cku.a`) | **(c) forbidden** | Huawei Health white-box native | **Never** |
| HiChain group/root keys generated by Huawei Health / `libhichain_sdk_jni.so` | **(c) forbidden** | Huawei app / native lib | **Never** |
| Huawei app signing key, device-attestation secret | **(c) forbidden** | Huawei | **Never** |
| `libhichain_sdk_jni.so` itself | **(c) forbidden to bundle/relay** | Huawei Health APK | **Never** |

The clean-room is allowed only with the first three rows. Anything that reads, decrypts, copies or
calls a row marked (c) is out of scope, even if technically possible.

---

## 2. HiChain / HiChain3: what the PAKE actually is

### 2.1 The 0x0128 relay (fully verified [V])

`cks` (`defpackage/cks.java`) is the only transport for HiChain data:

- Request: `01 28` + **TLV 1** = hichain data (length + bytes) + optional **TLV 2** = mode byte +
  optional **TLV 3** = 8-byte request id (`cks.java:40-60`). Mode 0/absent = native HiChain
  (`HiChainClient.c`, `HiChainClient.java:171-175`); mode 1 = HiChain3 `addMemberToGroup`
  (`cmv.d`, `cmv.java:84-93`); mode 2 = HiChain3 `authDevice` (`cna.e`, `cna.java:144-158`).
- Response: the outer hichain TLV container, parsed by `cnc.d`
  (`cnc.java:125-156`) as **TLV 1** = data (hex), **TLV 2** = code int, **TLV 3** = string,
  **TLV 4** = auth-finish flag int. `cks.processReceivedData` routes the data to
  `HiChainAuthManager.b` (native) or `cnd.a().c` (HiChain3) (`cks.java:78-110`).
- The inner hichain message is opaque to Java; only the native library or the public hichain source
  knows its layout. **Gap G1.**

### 2.2 HiChain3 (authType 4) — the clean-room candidate

Phone-side sequence (`cnd`, `cmv`, `cna`; all [V] for the JSON/API level):

1. `ckx` sends 0x0133 mode 4 (+ TLV 2 reconnect flag, 3, 5 phone identity, 4 EMUI, 6 phone MAC,
   7 phone BT name, 10 phone model id, 13 GCM flag) (`ckx.java:48-202`).
2. Watch answers 0x0133; `cnc.c` returns 5 (first) or 6 (reconnect) and stores the watch UDID from
   TLV 5 (`cnc.java:50-91`).
3. `cnd.a().c(deviceName, mac, cml, firstPair)` (`ckx.java:249-259`, `cnd.java:267-280`):
   - `k(deviceName)` looks up the local group `health_group_name` or creates it. `createGroup`
     JSON: `{"groupName":"health_group_name","groupType":256,"deviceId":<phone UDID>,"userType":0,
     "groupVisibility":-1,"expireTime":-1}` (`cnd.java:458-472`).
   - `isDeviceInGroup(appId, groupId, watchUdid)` (`zty.a` → native/system service). If **not**
     in the group (first pair) → send **0x012C GetDevicePinCode** (`ckp.java:28-55`), watch shows a
     PIN, user types it, then `addMemberToGroup` with JSON
     `{"groupId":...,"groupType":256,"groupName":"health_group_name","pinCode":<PIN>,"isAdmin":true,
     "isClient":true}` (`cmv.java:61-82`).
   - Then `authDevice` with JSON `{"peerConnDeviceId":<watch UDID>,"isClient":true,"groupId":...,
     "servicePkgName":<our package>}` (`cna.java:160-177`).
   - Inner hichain messages are relayed over 0x0128 mode 1 (add member) and mode 2 (auth)
     (`cmv.java:84-93`, `cna.java:144-158`).
4. On finish, the callback JSON carries `sessionKey` (hex, 32 bytes), `groupId`, `peerAuthId`
   (`cna.java:79-102`, `cnd.java:99-108`). That 32-byte session key is the payload work key
   (AES-GCM always for HiChain3, `cjy.java:193`, `HuaweiSession.kt:267-270`).

What is local vs cloud:
- **Local.** The group is created on the phone (`createGroup` JSON above), stored in the app's
  native group DB: `NativeDas.initService(context.getFilesDir().getPath(), appId)` →
  `%s/hcgroup.dat` (`ztx.java:22-40`, strings in `libhichain_sdk_jni.so`). The system-service
  variant uses `/data/data/deviceauth/hcgroup.dat` (`DeviceUtil`/strings). No URL, no account token,
  no Huawei cloud call in `cnd/cmv/cna/cks/HiChainClient`. **There is no bind endpoint to call.**
- **PIN.** The PIN is displayed on the watch and read by the user; in Huawei Health it is fetched
  via 0x012C and may be encrypted with the CAK (`cnc.c`, `cnc.java:158-188`, TLV 2 AES-CBC/GCM with
  `cku.a(authVersion)`). A clean-room flow does **not** need to decrypt the 0x012C reply: send the
  request to make the watch display the PIN, ignore the reply, and ask the user to type the PIN
  shown on the screen. That keeps the first-pair input in class (a). **This is the key clean-path
  insight.**
- **What persists after first pair.** The group state (group id, group key pair, trusted device
  record with the watch UDID and peer auth id) is persisted locally; the session key is per-link.
  Reconnect runs `isDeviceInGroup` → `authDevice` with no PIN and no cloud. [V for the API/JSON,
  I for the exact stored format]. The exact on-disk format is **Gap G6**; for our clean-room we can
  define our own opaque blob (store it via `CredentialWriter`, AndroidKeyStore-encrypted).

What the native implementation is:
- `libhichain_sdk_jni.so` (`NativeDas.java:42-51`) is OpenHarmony's hichain port. Strings show
  `hichain_iso_exchange`, `hichain_iso_result`, `hichain_iso_session_key`,
  `IsoClientGenSessionKey`, `IsoClientStartPackData`, `IsoServerGenRandomAndToken`,
  `IsoServerGenSessionKeyAndCalToken`, `isoSalt`, `nonce`, `randSelf`, `randPeer`, `authToken`,
  `encAuthToken`, `mbedtls_hkdf`, `mbedtls_md_hmac`, `mbedtls_gcm_*`, `mbedtls_mpi_exp_mod`,
  `ctr_drbg`, and the group DB strings (`%s/hcgroup.dat`, `/data/data/deviceauth/hcgroup.dat`,
  "Account groups are not supported!", "Non-account auth type").
- The crypto profile from those symbols: **finite-field Diffie-Hellman (big-integer modexp), not
  ECDH** (no `mbedtls_ecp_*`/`ecdh` symbols) [I]; **HKDF + HMAC-SHA256** [V symbols]; **AES-GCM**
  [V symbols]; **32-byte session key** [V `HiChainClient.java:165` `setKeyLength(32)`,
  `cna` sessionKey hex].
- The exact group/prime, `isoSalt`/token derivation, HKDF salt/info, GCM nonce/tag and the inner
  message TLV layout are **Gaps G1-G5**; they are not in the Java layer. The clean-room spec task
  (section 7, HW-HC3-SPEC) extracts them from the published OpenHarmony hichain source and the
  ISO/IEC 11770-3 specification. Do **not** guess them from the `.so` strings.

Is it a published standard? **Yes, in the sense the owner allows:** the key agreement is the
ISO/IEC 11770-3 family (the implementation calls it ISO: `hichain_iso_exchange`), and the
OpenHarmony hichain implementation is public (Apache-2.0). A clean-room Kotlin implementation from
that specification + the user PIN is allowed. Bundling or JNI-calling Huawei's `.so` is not.

### 2.3 HiChain native (authType 1/3) — system service, not the `.so` in the app

`HiChainClient` (`com/huawei/devicesdk/hichain/HiChainClient.java`) uses
`com.huawei.security.deviceauth.HwDeviceAuthManager` (`HiChainClient.java:5-10`):

- `OperationParameter`/`UserInfo` with `serviceType = "HwSmartWatch"`, group
  `"HwSmartWatchGroup"`, `userType = 0`, `selfId/authId = cpb.d()` (phone UDID)
  (`HiChainClient.java:48-66`, `350`).
- `authenticatePeer(params, null, 32)` first; if the first auth fails, it falls back to
  `bindPeer(params, cku.c(mac), 32)` with the PIN (`HiChainClient.java:214-230,332-345`).
- PIN via `ConfirmParams.setPin(cku.c(mac))` (`HiChainClient.java:158-167`); data relayed over
  0x0128 mode 0 (`HiChainClient.java:171-175`); session key via `onSessionKeyReturned`
  (`HiChainClient.java:144-150`); group registration via reflection `registerGroup`/
  `addTrustedDevice` (`HiChainClient.java:348-394`).
- `HwDeviceAuthManager` is **not in the APK** (no `com/huawei/security/deviceauth` classes in the
  jadx tree; class-list grep count 0). It is an EMUI/HarmonyOS system class. The analogous
  OpenHarmony SDK path checks for the system service and the permissions
  `com.huawei.permission.ACCESS_DEVICE_GROUP_MANAGER` and
  `com.huawei.permission.ACCESS_HW_GROUP_AUTH_SERVICE`
  (`ohos/security/deviceauth/sdk/utils/DeviceUtil.java:40-44,120-150`). Those are
  signature/privileged permissions a third-party app cannot hold; on non-Huawei/Honor phones the
  vendor code falls back to the bundled `.so` (`zty.a`: `DeviceUtil.isSystemServiceSupported` →
  `PlatformGroupManager`, else `ztx` native, `zty.java:107-118`). **[V]**
- Therefore: no clean path through the Huawei system service. A clean-room HiChain profile B
  (serviceType "HwSmartWatch", group "HwSmartWatchGroup", relay mode 0, PIN bind, no system
  service) is the only later candidate; gate it after HiChain3.

---

## 3. Cloud dependency: exactly none in bind/auth

| Candidate cloud use | Evidence | Verdict |
|---|---|---|
| Xiaomi-style bind API | No URL/HTTP/OkHttp use in `cke/ckx/cks/cnd/cna/cmv/HiChainClient`; no cloud strings in `libhichain_sdk_jni.so`; group DB is a local file (`%s/hcgroup.dat`) | **No** [V] |
| Account service token | None in the auth path; `cqf.b()` bind id is a local 6-char Base64 of a local id (`cqf.java:48-63`), `cos` reads local SharedPreferences (`cos.java:10-39`) | **No** [V] |
| Network time | `cku.b()` → `GRSManager.c(...).getNoCheckUrl("domainConsumerHuawei", ...)` (`cku.java:180-193`), used only by the 0x0105 time echo as a fallback (`ckz.java:103-117`); our driver uses phone time (`DeviceConfigurator.configure`) | Not auth; **not needed** [V] |
| Huawei account login ("account switch") | `cju.java:91` refuses `connectDevice` when `cqf.b(deviceInfo)` is false; `cqf.java:75-93` returns `xgx.d().isLogin(context)` for devices with `supportAccountSwitch == 1`; Huawei's `fml.java:110-114` implements `isLogin` via `LoginInit.getIsLogined()` | An **app-level** Huawei-account gate, user login (a), not a signature-locked service token; whether the watch enforces it over BLE is **[?]**. Our app has no Huawei account and the BLE auth messages contain no account data. Record it in the real-watch matrix. |
| Health Kit / WearEngine | Separate cloud/SDK integrations, not the 0x5A bind path; require Huawei developer credentials | Not part of this plan |

**Bottom line:** Huawei is *less* cloud-dependent than Xiaomi and *more* local-crypto-blocked. There
is no clean "self-bind via cloud" path to implement, and no token-import fallback like Xiaomi's
Mi Fitness log token (and the owner's constraints forbid log extraction anyway).

---

## 4. HiChainLite: exactly which bytes need the CAK

HiChainLite is selected for `authType 2/8` (and 1/3 on non-EMUI, `ckx.java:37-45`). First pairing:

1. 0x0133 mode 2; watch answers code 1 (first) or 2 (reconnect) (`ckx.java:266-302`).
2. If no PIN cached → 0x012C GetDevicePinCode (`ckp.java:28-55`), request bytes `01 2C 01 00`.
   The response may be TLV 1 plaintext PIN or TLV 2 AES-encrypted with the **CAK**
   (`cnc.c`, `cnc.java:158-188`). If encrypted, reading the PIN already needs (c); a user-typed PIN
   from the watch screen avoids that for the *input*, but not the next step.
3. First-pair `Kn` (`cni.e`, `cni.java:128-143`), exact:
   ```
   sha   = SHA-256(PIN_ascii_bytes)                       // 32 bytes
   cak   = cku.a(authVersion)                             // white-box string, (c)
   mix   = cak_bytes[0..len) XOR sha[0..len)              // len = cak_bytes.length
   pass  = hex(mix) + "0100"                              // UTF-8 password string
   salt  = (RandA_hex + RandB_hex).getBytes(UTF-8)        // ASCII hex string, 64 chars
   pbkdf = PBKDF2-HMAC-SHA256(pass, salt, 1000, 256)      // 32 bytes
   Kn    = HMAC-SHA256(key = pbkdf, data = RandA||RandB)  // 32 bytes
   store = pbkdf[0..15]                                   // first half of the hex, 16 bytes
   ```
   `cku.a(i)` (`cku.java:259-283`) builds the CAK from `cqh.c(...)` white-box chunks (v1/v2
   concatenated; v3 base64-decoded + `cqh.e`). **The XOR mask and the PBKDF2 password both use the
   CAK.** PIN alone + public params is **never** sufficient. **[V]**
4. 0x0113 AccessValidityAuth (`ckd.java:29-43`): TLV 1 = Kn token hex, TLV 2 = authVersion u16 +
   RandB, TLV 3 = KDF type (1 = PBKDF2, 2 = HMAC fallback). The watch compares the token.
5. 0x010F QueryBtBindStatus (`cla.java`), then 0x012D UpdateDeviceKey (reconnect with a stored
   secret) or 0x010E BindRequest (first bind). 0x010E generates a **random 16-byte work key**, sends
   it encrypted under the HiChainLite secret (`ckc.java:40-55,176-196`), and stores it; success →
   0x0107. **[V]**
6. Reconnect: `cnh` has the stored 16-byte secret; token =
   `HMAC-SHA256(key = secret || 0x01 0x00, data = RandA||RandB)` (`cni.java:111-126`,
   `ckx.java:286`). **No CAK on reconnect** [V]. But the secret exists only after a CAK-based first
   pairing, and it is not sent by the watch; so first pairing remains the blocker.

**Verdict:** HiChainLite is **(c) unsupported** on the clean path. A watch already paired with
Huawei Health has a secret that our app cannot read (AndroidKeyStore, app-scoped,
`cpv/cqo`; `HUAWEI_AUTH_CRYPTO_ANALYSIS.md` §6). Do not implement.

---

## 5. Verdict: clean-path support matrix and Xiaomi comparison

### 5.1 Matrix

| Watch reports | Vendor release flow | Clean path today | Clean path potential | Status |
|---|---|---|---|---|
| `authVersion == 0`, `authType 0` | legacy 0x0113 (empty CAK token = key `0x0100`), 0x010F, then 0x010E/0x012D with `cjy` embedded constants | **Unverified** (our driver skips auth; that is debug-branch parity) | (a) skip-auth if the watch accepts commands; (b) empty-CAK 0x0113 if the watch accepts it; 0x010E with a phone-chosen key if the watch accepts it (probe) | **Test first**; 0x010E constants are (c) |
| `authVersion != 0`, `authType 0/5/6/7/other` | legacy 0x0113 + CAK | None | None | **(c) unsupported** |
| `authType 2/8` | HiChainLite | None (first pair CAK) | Reconnect is HMAC-only, but the secret is unobtainable | **(c) unsupported** |
| `authType 1/3` | native HiChain (EMUI service) or HiChainLite fallback | None | clean-room HiChain profile B (after HiChain3) | **(c) unsupported now**; gated later |
| `authType 4` | HiChain3 via bundled `.so` | None (bundling/calling `.so` forbidden) | clean-room ISO/PAKE + user PIN + local group | **Clean-room gated** (the only broad hope) |

### 5.2 Comparison to Xiaomi (D-1193/D-1217/D-1222)

| Aspect | Xiaomi MiWear | Huawei 0x5A |
|---|---|---|
| Cloud in first bind | Yes for `verifyMode==1`: `hlth.io.mi.com/healthapp/*`, Passport service token for SID `miothealth`, app-signature-locked | **No cloud at all**; local hichain group + PIN |
| Clean local bind | **Yes** for `verifyMode==2`: watch-side ECDH, 16-byte token from the watch | No equivalent for HiChainLite (PIN+CAK); HiChain3 PAKE is the clean candidate but needs a from-scratch protocol port |
| Token import fallback | Yes: 16-byte token from Mi Fitness log, user-entered (not self-bind) | No; Huawei Health secrets are AndroidKeyStore-scoped, and log extraction is forbidden by the owner |
| Hard blocker | Signature-locked cloud token (c) | White-box CAK (c) for legacy/HiChainLite; EMUI system service (c) for HiChain; bundled `.so` (c) for HiChain3 |
| User-account path | Cloud bind if Xiaomi authorizes the app | None; the Huawei account login gate (`supportAccountSwitch`) is app-level, not a bind API |

So: **Huawei is not a Xiaomi cloud case.** The strategy is a local clean-room PAKE + a real-watch
measurement, not a cloud auth flow.

---

## 6. Architecture within the project rules

- `feature/*` depends only on `core:domain`, `core:designsystem`, `core:model` (CLAUDE.md). The PIN
  dialog stays in `feature/devices`; it must not import `driver/huawei`.
- `driver/huawei` implements `core:ble` only: `HuaweiDriver : WearableDriver`,
  `HuaweiSession : WearableSession`, `HuaweiAuthenticator` implementations contributed with
  Hilt `@Binds @IntoSet`. No feature dependency.
- Secrets:
  - The **PIN is ephemeral** and goes through `PairingCodeRequester`
    (`core/ble/.../pairing/PairingCodeRequester.kt`) exactly like Garmin's passkey; it is never
    written to `DeviceCredentialStore`, Room or logcat (D-902).
  - Long-lived opaque state (HiChain3 group blob, if implemented) goes through
    `SessionContext.credentialWriter` / `CredentialReader` (per-device, AndroidKeyStore-encrypted by
    `KeystoreDeviceCredentialStore`), key e.g. `huawei.hichain3.group`. It is **not** a
    `CredentialRequirement` (the user never types it, so it must not appear in the UI).
  - No CAK / white-box / `.so` / Huawei Health data is ever read.
- **Network:** the app already has `android.permission.INTERNET`
  (`app/src/main/AndroidManifest.xml:42`, for the races feed D-1105/D-1107). The brief's "NO
  INTERNET today" is outdated. The Huawei driver adds **zero** network calls. If a clean
  user-account cloud path were ever proven, it would need a separate decision, a minimal scoped
  client, and an explicit guarantee that no health data leaves the phone; the RE shows no such path
  is needed.
- **No root, no HCI capture, no Huawei Health log extraction.** Diagnostics use our own logcat and
  the watch screen only.
- **Test authenticators are debug/test only.** Production `HuaweiDriverModule` keeps
  `@Multibinds` with no implementations (D-301). Debug/test authenticators live in
  `driver/huawei/src/debug` (or test source sets), require a simulator-only marker TLV, and fail
  fast on real watches (the D-304 safety pattern; D-325 removed the old bypass, so the marker is
  mandatory).

---

## 7. Implementation tasks

Owners: **WDE** = `wearable-driver-engineer` (driver/huawei); **AC** = `android-coder`
(core/*, feature/*, app/*); **RE** = `device-protocol-re`; **E2E** = `e2e-flows`; **OWNER** =
human real-watch runs. Run tasks touching the same files sequentially.

### Phase 0 — ship the diagnostic and the honest boundary (no secrets)

#### HW-01 (WDE) — Auth diagnostic + per-mode selection
Files:
- `driver/huawei/src/main/kotlin/.../HuaweiSession.kt` (the post-0x0101 block, ~lines 250-302)
- `driver/huawei/src/main/kotlin/.../auth/HuaweiAuthenticator.kt`
- `driver/huawei/src/main/kotlin/.../codec/LinkParameters.kt` (already parses; add a derived mode)
- `driver/huawei/src/test/kotlin/.../HuaweiDriverTest.kt`

Logic:
1. Add `HuaweiAuthReport(authVersion, authType, bondStatus, encryption, mode, releasePath)` as a
   value object stored in `DeviceConfiguration` and exposed for diagnostics.
2. Derive:
   - `mode = NONE` if `authVersion == 0` (current skip path);
   - `mode = HICHAIN3` if `authType == 4`;
   - `mode = HICHAIN` if `authType in {1,3}`;
   - `mode = HICHAIN_LITE` if `authType in {2,8}`;
   - `mode = LEGACY_HMAC` otherwise (0,5,6,7,>=9).
   Note in the KDoc: for `authType in {1,3}` the vendor app chooses native HiChain only on EMUI >= 25
   (`cnc.d`), else HiChainLite (`ckx.java:37-45`); our app can never use the system service.
3. Log exactly one greppable line at INFO:
   `HuaweiAuthDiag authVersion=0x%04x authType=%d bondStatus=%s encryption=%d mode=%s path=%s`
   where `path` is `skip-auth` (authVersion 0) or `vendor-auth` (non-zero). Never log keys, PINs,
   randoms or tokens.
4. Keep the current authVersion-0 skip behaviour, but re-label it in KDoc as **debug-branch
   parity, unverified on hardware**; cite `cke.java:45-48` + `CommonUtil.ao()` +
   `BuildConfig.BUILD_TYPE = "release"`.
5. Do not add any CAK/HiChain code.

Tests:
- A parameterized test mapping `authType` 0..255 to the expected mode.
- A link-parameter test with TLV 7 = 8 and TLV 5 = `0000` + 16 bytes.
- The existing no-auth and auth-required tests keep passing; update the auth-required expected
  message only if HW-02 changes it.

Acceptance: `:driver:huawei:testDebugUnitTest` green; one diag line per connect; production module
still binds no authenticator.

#### HW-02 (WDE) — Per-mode messages and credential texts
Files: `HuaweiSession.kt` (`unsupportedAuth`, ~lines 293-302), `HuaweiAuthenticator.kt` KDoc,
`HuaweiDriver.kt` KDoc, tests.

Replace the generic message with exact, honest texts (English in code; the app shows the exception
message to the user):
- LEGACY_HMAC: `"This watch uses Huawei's legacy HMAC app authentication. It needs the CAK secret
  embedded in Huawei Health's white-box crypto, which Unified Health will not extract or embed.
  Use Huawei Health + Health Connect for this watch."`
- HICHAIN_LITE: `"This watch uses HiChainLite (PIN). First pairing derives its key from the watch
  PIN plus Huawei's white-box CAK; the PIN alone is not enough and the CAK will not be used. Use
  Huawei Health + Health Connect."`
- HICHAIN: `"This watch uses Huawei HiChain, which runs in Huawei's EMUI deviceauth system service
  (signature/permission-gated). Unified Health cannot call it. Use Huawei Health + Health Connect.
  A clean-room HiChain implementation may be added later."`
- HICHAIN3: `"This watch uses Huawei HiChain3. Unified Health will not bundle or call Huawei's
  hichain library. A clean-room PIN-based implementation is required and is not enabled in this
  build. Use Huawei Health + Health Connect for now."`
- Keep the key-miss hint (`bondStatus == 2`): `" The watch also reports lost bond keys: unpair it in
  Android Bluetooth settings."`

Also update the `HuaweiDriver` KDoc status paragraph: remove the claim that authVersion 0 is a
production-proven branch; state it is the vendor's debug branch, unverified on hardware, and that
the release app authenticates every watch.

Tests: assert one distinctive substring per mode plus the key-miss hint.

Acceptance: the four messages are distinguishable in the UI/log; no CAK/HiChain claims.

#### HW-03 (AC) — PIN entry UI: accept 4–6 digits
Files:
- `core/model/src/main/kotlin/.../PairingCodeRequest.kt`
- `feature/devices/src/main/kotlin/.../DevicesScreen.kt` (`PairingCodeDialog`, ~line 602)
- `feature/devices/src/main/res/values/strings.xml`, `values-vi/strings.xml`
- `feature/devices/src/test/kotlin/.../DevicesViewModelTest.kt` (or a Compose UI test)

Logic:
- Add `minLength: Int = maxLength` to `PairingCodeRequest` (backward compatible; Garmin passes
  `maxLength = 6`, so `minLength` defaults to 6).
- Dialog: enable the confirm button when `code.length in request.minLength..request.maxLength`;
  keep `Char::isDigit` filtering and `take(maxLength)`.
- Strings:
  - When `minLength == maxLength`, keep `pairing_code_message` ("Enter the %1$d-digit code shown on
    %2$s.").
  - When `minLength < maxLength`, use a new `pairing_pin_message`: EN `"Enter the %1$d–%2$d digit
    PIN shown on %3$s."`; VI `"Nhập mã PIN %1$d–%2$d chữ số hiện trên %3$s."`. Title: `"Pairing
    PIN"` / `"Mã PIN ghép nối"`. Label: `"PIN"`.
- The Huawei driver calls
  `requestCode(PairingCodeRequest(deviceName = context.deviceName ?: "your Huawei watch",
  address = context.address, maxLength = 6, minLength = 4))`.
- Add `deviceName: String? = null` to `SessionContext` (default keeps all call sites compiling) and
  pass the paired device's display name from the connection manager; if that is too invasive, use
  the address as the name and note it.

Tests: 4-digit submit enabled; 3-digit disabled; 6-digit Garmin unchanged; no PIN stored.

Acceptance: a fake authenticator can request and receive a 4- or 6-digit PIN through the broker;
Garmin E2E unchanged.

#### HW-04 (WDE) — AuthVersion-0 release-parity probe (debug only)
Files: new `auth/LegacyEmptyCak.kt` (or `auth/HuaweiLegacyProbe.kt`), `HuaweiSession.kt`,
`HuaweiDriverTest.kt`.

Logic:
- Build the legacy 0x0113 request exactly as `ckd.getDeviceCommand` does (`ckd.java:29-43`):
  - TLV 1 = token = `hex(HMAC(HMAC(key = hex("0100"), data = RandA||RandB), data = RandA||RandB))`
    (CAK = empty string → key bytes `0x01 0x00`; no Huawei secret).
  - TLV 2 = authVersion u16 BE (`00 00`) + RandB.
  - No TLV 3 (that is HiChainLite only).
- Send it only when `authVersion == 0` and a debug/config flag `probeEmptyCak` is on. Parse the
  response: TLV 1 = watch token, TLV 0x7F = error code (`ckd.java:46-150`).
- If the watch accepts, log `HuaweiAuthDiag emptyCak=accepted` and continue to 0x010F **only in the
  probe**; do not attempt 0x010E/0x012D with `cjy` constants (that is (c)). If 0x010E is required,
  log `emptyCak=bind-required` and stop with the unsupported message.
- This is a diagnostic, not a production claim. Keep it off by default; expose it only in debug
  builds (a `HuaweiAuthConfig` injected via Hilt with `probeEmptyCak = BuildConfig.DEBUG`).

Tests:
- Token vector: CAK empty, RandA `a0a1a2a3a4a5a6a7a8a9aaabacadaeaf`,
  RandB `b0b1b2b3b4b5b6b7b8b9babbbcbdbebf`, `key = 0x01 0x00`:
  token = `29134678db288ab575cb3139cd678d3e45f377aff62797c320f08196b155a7e6`
  (recompute in the test from the formula; this value is a cross-check, not a protocol constant).
- Request hex for authVersion 0:
  `01 13 01 20 29134678db288ab575cb3139cd678d3e45f377aff62797c320f08196b155a7e6
  02 12 00 00 b0b1b2b3b4b5b6b7b8b9babbbcbdbebf` (spaces for readability only; no TLV 3).
- Fake watch rejecting/accepting the token.

Acceptance: probe off in release; no CAK; the diagnostic records whether a real watch accepts the
empty-CAK token (the owner runs it).

#### HW-05 (AC) — FakeHuaweiWatch per auth mode (core/demo)
Files:
- `core/demo/src/main/kotlin/.../virtual/huawei/HuaweiVirtualGattClient.kt`
- `.../HuaweiVirtualWatch.kt`
- `.../di/HuaweiVirtualModule.kt`
- test-vector constants in `.../huawei/HuaweiSimVectors.kt` (new)

Logic: add `enum class HuaweiSimAuthMode { NONE, LEGACY_EMPTY_CAK, LEGACY_TEST_CAK,
HICHAIN_LITE_TEST, HICHAIN3_TEST }` and implement the watch side:
- 0x0101: TLV 5 = `authVersion u16 + RandA` (fixed per mode), TLV 7 = authType, TLV 9 = bond
  status, TLV 12 = encryption; add a **simulator-only marker TLV 0x11 = ASCII "UHSIM"** so debug
  test authenticators can refuse real watches.
- 0x0133: accept TLV 1 mode 2/4; answer TLV 1=1 (HiChain, only if mode 1 is ever simulated) or
  TLV 1=4 + TLV 2=1/2 (HiChain3) or TLV 2=1/2 (HiChainLite); return the watch UDID in TLV 5.
- 0x012C: answer TLV 1 = `"123456"` (ASCII/hex consistent with what the test authenticator uses);
  no CAK encryption in the simulator.
- 0x0113: verify the token with the test vectors (legacy empty CAK; legacy TEST_CAK
  `00112233445566778899aabbccddeeff`; HiChainLite PIN `123456` + TEST_CAK) and answer with its own
  token; accept only if equal.
- 0x010F: return bond status and TLV 9 IV counter seed (e.g. 1).
- 0x010E: decrypt/accept the test work key; store it; afterwards expect `7C/7D/7E` AES-CBC
  (or GCM when the mode says so) payloads and decrypt them with the work key.
- 0x0128: for `HICHAIN3_TEST`, a **simplified test exchange** shared with the debug test
  authenticator (e.g. mode 2 → accept a fixed request and return a fixed 32-byte session key).
  This tests the driver state machine/transport, not the real PAKE.
- Add virtual devices: `02:DE:30:00:00:07` legacy-empty-CAK, `...:08` HiChainLite,
  `...:09` HiChain3, names "HUAWEI WATCH GT 5 (Simulator, ...)".
- The auth-required device remains `...:06` for the unsupported message.

Acceptance: the simulator speaks each mode; the existing no-auth E2E still passes; the new fake
watches are discoverable in debug/demo mode.

#### HW-06 (WDE) — Debug-only test authenticators
Files: `driver/huawei/src/debug/kotlin/.../auth/` (new files) + a debug Hilt module; test source
can hold the pure logic. Do not touch `src/main` DI.

Logic:
- Implement `LegacyEmptyCakAuthenticator`, `LegacyTestCakAuthenticator`,
  `HiChainLiteTestAuthenticator`, `HiChain3TestAuthenticator` against `HuaweiAuthenticator`.
- Each first reads the simulator marker TLV 0x11 = "UHSIM"; without it, throw
  `AuthenticationException("This authenticator is a simulator test double")` before touching any
  key. This guarantees a real watch can never authenticate against a test CAK.
- Use the fixed test vectors from HW-05; no Huawei secret, no `.so`.
- The debug module binds them `@Binds @IntoSet`; the main `HuaweiDriverModule` stays empty.

Acceptance: release `assembleRelease`/`assembleDebug` production path has no test authenticator
(verify with `grep -R "TestAuthenticator" driver/huawei/src/main || true` and a release build);
debug E2E pairs the fake watches.

### Phase 1 — HiChain3 clean-room (gated; do not start implementation before HW-07)

#### HW-07 (RE) — HiChain3 clean-room specification
Deliverable: `docs/re-evidence/huawei/hichain3-iso-cleanroom.md` (created via the docs/DeepSeek
process; the coding brief carries the distilled result). No secret extraction; public sources only.

Must specify, with citations to the public OpenHarmony hichain source and ISO/IEC 11770-3:
- Inner ISO message types, TLV tags and field layout for client/server exchange
  (`hichain_iso_exchange`, `hichain_iso_result`, `hichain_iso_session_key` strings are the entry
  points).
- Group manager JSON and local storage semantics (group id, group key pair, trusted device record,
  peer auth id, group owner public key).
- DH group/prime/generator/size (the `.so` uses `mbedtls_mpi_exp_mod`, not ECP) and the exact
  token/salt (`isoSalt`) derivation from the PIN.
- HKDF salt/info, HMAC usage, session-key length (32 bytes), AES-GCM nonce/tag/key parameters.
- Version negotiation, retransmission/timeouts, error codes.
- The 0x0128 relay envelope (mode 1 add member, mode 2 auth, TLV 1/2/3; section 2.1).
- A test vector for a fixed PIN/group/randoms; no Huawei CAK or group key.
- Every remaining unknown as an explicit gap (G1-G10 in section 14).

Acceptance: an engineer can implement the phone side from the document without the `.so`; the
document states what is [V]/[Ext]/[?]; no bytes from Huawei's white-box.

#### HW-08 (WDE) — HiChain3 clean-room authenticator (only if HW-07 is accepted)
Files: new `driver/huawei/src/main/kotlin/.../auth/hichain/`:
`HiChainIso.kt`, `HiChainGroup.kt`, `HiChain3Authenticator.kt`, `GroupStore.kt`,
`HuaweiCrypto.kt`; plus `HuaweiSession.kt`, `di/HuaweiDriverModule.kt` (flag).

Logic (matches section 2.2):
1. On `authType == 4`: send 0x0133 mode 4; parse the response (5/6) and watch UDID (TLV 5).
2. First pair: send 0x012C to trigger the watch PIN display; **ignore the 0x012C reply**; prompt the
   user via `PairingCodeRequester` (4–6 digits); create the local group and add the watch with the
   typed PIN; relay via 0x0128 mode 1.
3. Reconnect: load the group blob from `CredentialReader("huawei.hichain3.group")`; skip the PIN;
   `authDevice` via 0x0128 mode 2.
4. On finish, read `sessionKey` (32 bytes hex); set `PayloadCipher(sessionKey, AES_GCM)`; then run
   `DeviceConfigurator`.
5. Persist the group blob via `CredentialWriter`; zero/redact it in logs; never log the PIN,
   session key, group key or randoms.
6. Feature flag `HuaweiAuthConfig.hichain3Cleanroom` (release false, debug true for testing).
7. Any protocol mismatch → `AuthenticationException` with a precise message; **no fallback to CAK**.

Tests:
- JVM vectors for every primitive from HW-07 (DH, token, HKDF, HMAC, GCM, message codec).
- A fake watch implementing the same ISO protocol in `core/demo` or `driver/huawei/src/test` (this
  is separate from the simplified HW-05 `HICHAIN3_TEST`; it must use the same spec).
- State-machine tests: first pair, wrong PIN, reconnect, group reset, timeout.
- No real watch in unit tests.

Acceptance: builds; unit tests green; flag off by default; `grep` shows no `.so`/CAK use; the
real-watch gate (HW-10) is the only remaining step.

#### HW-09 (WDE, conditional after HW-10 A passes) — HiChain profile B (authType 1/3)
Reuse the HW-08 ISO core; profile: serviceType `"HwSmartWatch"`, group `"HwSmartWatchGroup"`,
`userType 0`, relay 0x0128 mode 0, `bindPeer` with the user PIN on first pair. Gate on a real
authType 1/3 watch. Do not call the EMUI system service.

#### HW-10 (OWNER) — Real-watch gates
- **Gate A (HiChain3):** a real watch reporting authType 4, factory-reset, no Huawei Health. Enable
  the flag, pair, type the PIN shown on the watch, complete 0x0107 + a service 7 probe. If it
  works, record the model/firmware and mark HiChain3 **supported (clean)**. If it fails, record the
  failing step/error; mark HiChain3 **unsupported** and stop (do not try to work around with
  Huawei code).
- **Gate B (HiChain, type 1/3):** only after A; same procedure with profile B.
- **Gate 0 (authVersion 0):** test both skip-auth (current) and the HW-04 empty-CAK probe; record
  which works and whether 0x010E is required. This decides whether the current production path is
  real or a simulator-only hypothesis.

### Phase 2 — UI / E2E / docs

#### HW-11 (AC) — Device-detail diagnostic surface (optional but useful for the owner)
Files: `feature/devices/src/main/kotlin/.../detail/DeviceDetailScreen.kt`,
`DevicesViewModel.kt`, `core/model/.../Device.kt` (add an optional `authReport` field), strings.

Logic: after a failed/successful Huawei connect, show a "Connection details" card with
`authVersion`/`authType`/`bondStatus`/`encryption`/`mode` and the outcome. No secrets. This lets the
owner fill the matrix without logcat. If it is too invasive, skip it and rely on logcat.

Acceptance: Compose/UI test shows the values; no key material.

#### HW-12 (E2E) — E2E flows for the new modes
Files: `app/src/androidTest/kotlin/.../HuaweiWatchE2ETest.kt`, `scripts/e2e.sh` report.

Flows:
- Existing 10 (no-auth) stays.
- Existing 11 (auth-required) asserts the new per-mode message.
- New 12: HiChainLite fake watch + debug test authenticator → PIN dialog (`minLength 4`) → typed
  PIN → connected → sync → unpair (debug only).
- New 13: HiChain3 fake watch + debug test authenticator → PIN dialog → connected (debug only).
Acceptance: `scripts/e2e.sh` produces the report; screenshots; no production test authenticator.

#### HW-13 (WDE + RE) — Docs / decision
- Update `HUAWEI_DEVICE_PROTOCOL.md` §5.4/§6 with the debug-gating correction, the mode table, the
  0x0128/0x0133 layouts, and the clean-room status.
- Update `HUAWEI_AUTH_CRYPTO_ANALYSIS.md` §1.1/§6 (the "authVersion 0 = no auth" claim is
  debug-only).
- Insert D-1226 (section 13) after Opus review.
- Do **not** put any secret in docs; cite class/method lines only.

---

## 7.1 Status 2026-11-29 — scaffolded boundary and remaining implementation

### Landed by the secret-protocol scaffold

- `:secret-protocol:api` publishes the only contract the outside may use:
  `SecretAuth.huaweiAuth(channel, request)`, `HuaweiChannel.exchange(serviceId, commandId,
  payload)`, `HuaweiAuthRequest`, `HuaweiAuthResult` (work key, cipher mode, IV seed) and
  `SecretAuthCapability.{HUAWEI_HICHAIN3,HUAWEI_HICHAIN,HUAWEI_HICHAIN_LITE,
  HUAWEI_LEGACY_EMPTY_CAK}`. The sealed implementation is selected with
  `Set<SecretAuth>.select(WearableVendor.HUAWEI, capability)`.
- `:secret-protocol:impl` currently contains only the plaintext `StubSecretAuth` (priority 0,
  no capabilities); the real HiChain code is the encrypted bundle and is not written yet.
- The read gate (`PreToolUse` hook) blocks other agents from reading the unsealed sources; the
  public driver only sees the API.
- Shared core contracts for the Xiaomi/cloud-session half (`CloudBindSession`,
  `CloudBindSessionStore`, `BindConfirmRequester/Broker`, `DefaultBindConfirmBroker`) are in
  place; they are not used by the Huawei path.
- Verified 2026-11-29: the API + stub compile, 27 scaffold tests pass, and SP-04 (the Huawei
  adapter) landed with 76 Huawei tests / lint clean / the Hilt release graph; `:app:assembleRelease`
  is green. The sealed API is now called, but the plaintext stub advertises no capability, so
  the driver still falls through to the honest unsupported path.

### Missing implementation — public side (any agent; API-only, must not see the inside)

1. **SP-04 Huawei driver adapter — LANDED 2026-11-29** (76 tests, lint clean, Hilt graph):
   - new `driver/huawei/.../auth/SecretAuthBridge.kt`: adapt `HuaweiCommandChannel` to
     `HuaweiChannel` (decode/encode the TLV payload), map `authType` 4→HiChain3, 1/3→HiChain,
     2/8→HiChainLite, build `HuaweiAuthRequest` from `LinkParameters` + `SessionContext` +
     `PairingCodeRequester`, map `HuaweiAuthResult.cipherMode` to `CipherMode` and install
     `PayloadCipher(workKey, mode, IvGenerator(ivCounterSeed))`;
   - inject `Set<SecretAuth>` + `PairingCodeRequester` into `HuaweiDriver`/`HuaweiSession`; try
     the sealed auth before the internal `HuaweiAuthenticator` set; log only
     `impl=<implementationId>` and the mode; add tests with a fake `SecretAuth`.
   - Done: the sealed implementation is tried before the internal authenticators; the stub
     advertises no capability, so behaviour is unchanged. Open notes: `HUAWEI_LEGACY_EMPTY_CAK`
     is not mapped (HW-04's debug probe decides), `SessionContext` has no display name yet
     (HW-03), and the sealed core should pass a timeout covering its full exchange.
2. **HW-01** auth diagnostic + mode map + the one-line `HuaweiAuthDiag` log.
3. **HW-02** per-mode unsupported messages.
4. **HW-03** PIN UI 4–6 digits: `PairingCodeRequest.minLength`, the dialog and strings; the
   sealed HiChain3 core prompts through `PairingCodeRequester`, so this is a hard dependency.
5. **HW-04** empty-CAK debug probe (debug only; no CAK).
6. **HW-05** fake `FakeHuaweiWatch` modes and **HW-06** debug-only test authenticators.
7. **HW-11** device-detail diagnostic UI; **HW-12** E2E flows; **HW-13** docs/task updates.
8. Insert D-1226 (draft in §13) and D-1227 (SECRET_PROTOCOL plan §12) after review.

### Missing implementation — sealed side (owner/unlocked session only)

1. **HW-07 HiChain3 clean-room spec** in `docs/re-evidence/huawei/` (docs/DeepSeek; the sealed
   core consumes it). No vendor secret.
2. **HW-08 HiChain3 authenticator** in the sealed bundle:
   - `authType == 4`: 0x0133 mode 4, 0x012C GetDevicePinCode, user PIN through
     `PairingCodeRequester`, local group create/addMember/authDevice, 0x0128 relay modes 1/2 via
     `HuaweiChannel`;
   - ISO/IEC 11770-3 PAKE + HKDF/HMAC/AES-GCM, 32-byte session work key, GCM;
   - group blob persisted through `CredentialReader/Writer` (`huawei.hichain3.group`, opaque);
   - fake-channel unit vectors; no `.so`, no CAK, no Huawei Health data.
3. **HW-09 HiChain profile B (authType 1/3)** only after Gate A.
4. The encrypted bundle itself (`secret-protocol/impl/sealed/*.gpg`) and the owner key; never
   plaintext in git.

Other agents do not see or need to know any of the sealed steps above. They code only against
`SecretAuth.huaweiAuth`, `HuaweiChannel` and the request/result types.

### Owner real-watch gates (unchanged)

- **Gate 0**: `authVersion == 0` — skip-auth vs the empty-CAK 0x0113 probe, and whether 0x010E
  is required.
- **Gate A**: a real `authType == 4` watch — PIN prompt, group add/auth, 0x0128 exchange, 0x0107
  + service 7 probe.
- **Gate B**: `authType 1/3` profile B after A.
- Gate 0/A/B need the sealed bundle built with the owner key; the public adapter alone keeps
  the honest "unsupported" path.
- **Gate A result (Huawei Watch GT 5, 2026-11-29):** `0x0133` mode 4 and first pair succeeded
  (watch id length 64), but `0x012C` has **no plaintext PIN** and the watch shows **no PIN**;
  the encrypted reply is dropped and the PIN is only in the CAK-encrypted reply. The HiChain3
  clean-room is **blocked for the GT 5**; do not use the CAK. Use Huawei Health + Health
  Connect. See `HICHAIN3_CLEANROOM_PLAN.md` §7. A user-read PIN from Huawei Health's own
  pairing screen is an unverified experiment, not a clean path.

### Why the driver is still unsupported today

`StubSecretAuth` advertises zero capabilities, so `select(...)` returns null and
`HuaweiSession.open` continues with the existing internal-authenticator/unsupported path. This
is intentional: the public side compiles, the sealed core remains hidden, and no support claim
changes until the sealed core and the real-watch gates pass.

---

## 8. Test vectors (from the evidence; use in the fake watch and unit tests)

All vectors below are protocol-level and public. The "test CAK" is a **test constant**, not
Huawei's CAK; it exists only in test/simulator code.

### 8.1 Link negotiation
- Request payload: `01 01 01 00 02 00 03 00 04 00 10 00` (`ckv.java:25-61`); the existing test
  asserts the framed bytes `5a000d00010101000200030004001000afdc`
  (`HuaweiDriverTest.kt:127`).
- Response TLV 5 = `authVersion u16 BE || RandA[16]`; TLV 7 = authType; TLV 9 = bond status;
  TLV 12 = encryption (`ckv.java:148-269`).

### 8.2 Security negotiation (0x0133)
- Request header `01 33`.
- TLV 1 = mode (1/2/4), one byte (`ckx.java:110-118`, `cph.f`).
- TLV 2 = reconnect flag 1/2, only modes 2/4 (`ckx.java:120-127`).
- TLV 3 = `01 01` (`ckx.java:139-141`).
- TLV 5 = phone identity UTF-8 (`cpb.d()`), TLV 4 = EMUI build, TLV 6 = phone MAC (mode 4),
  TLV 7 = phone BT name (mode 4), TLV 10 = phone model id (mode 4), TLV 13 = 1 when GCM,
  TLV 14 = key info when TLV 17 == 1 (`ckx.java:48-202`).
- Response: TLV 1/2 codes as in §1.1; TLV 5 watch UDID (`cnc.java:50-91`).

### 8.3 GetDevicePinCode (0x012C)
- Request: `01 2C 01 00` (`ckp.java:48-54`).
- Response TLV 1 = PIN (plain), TLV 2 = encrypted PIN + IV; the encryption key is the CAK
  (`cnc.java:158-188`) — **do not decrypt**; user-typed PIN is the clean input.

### 8.4 AccessValidityAuth (0x0113)
- HiChainLite first pair (authVersion 3, test CAK `00112233445566778899aabbccddeeff`,
  PIN `123456`, RandA `a0a1a2a3a4a5a6a7a8a9aaabacadaeaf`,
  RandB `b0b1b2b3b4b5b6b7b8b9babbbcbdbebf`):
  - SHA-256(PIN) = `8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92`
  - XOR(CAK, SHA-256(PIN)) first 16 = `8d87bcdc2a9fb5b512a3c8294c3b6830`
  - PBKDF2-HMAC-SHA256(password = `8d87bcdc2a9fb5b512a3c8294c3b68300100`, salt = nonceHex ASCII,
    1000, 32) = `d3f7b71baf4aa7e537d83372740e422a65f619c7580b097fb2e163777556af17`
  - token = HMAC-SHA256(pbkdf2, nonce bytes) =
    `7100ee16ee05155d520f331cb518b6b80a8c408650735bb55ec8149097b7dd15`
  - stored secret = `d3f7b71baf4aa7e537d83372740e422a`
  - reconnect token = HMAC-SHA256(secret || `01 00`, nonce) =
    `b246f99348ccf9e9e0c7c08ec8b9393b4f53d09bffcd74a0f0b1ea4d654a747b`
  - request: `01 13 01 20 <token> 02 12 00 03 <RandB> 03 01 01`
    (TLV 3 = 1, PBKDF2; `ckd.java:29-43`, `cni.java:70-88`).
- Legacy with test CAK (same nonce):
  - inner = HMAC-SHA256(key = hexToBytes(CAK + "0100"), data = nonce)
  - token = HMAC-SHA256(inner, nonce) =
    `9ed0d616d968f86230d7499caa00fe156001ef935a8d757b514f42eae9f57db1`
  - request: `01 13 01 20 <token> 02 12 00 03 <RandB>` (no TLV 3).
- Legacy with empty CAK (authVersion 0 probe, HW-04): key = `01 00`; compute in the test from the
  formula; do not treat the value as a fixed secret.
- Response TLV 1 = watch token; TLV 0x7F = error (100012 key lost, 100011 key update,
  `ckd.java:85-125`).

### 8.5 Bind status / bind / update key
- 0x010F request: `01 0F 01 00 03 06 <6-byte bind id> 04 01 02 05 00 07 <len> <MAC ASCII> 09 00`
  (`cla.java:25-45`); response TLV 9 seeds the IV counter (`cla.java:155-160`).
- 0x010E request: `01 0E` + TLV1 empty + TLV3 = `03 01 00` + TLV5 `06 <bind id>` + TLV6 (key) +
  TLV7 (IV) + TLV9 (phone name) + TLV10/11 on Harmony (`ckc.java:27-69`); response TLV 2 = 1
  allow / 0 reject (`ckc.java:215-234`).
- 0x012D request: `01 2D 01 <len> <key> 02 <len> <iv>` (`clb.java`); response TLV 0x7F = 100000
  success.
- Bind id: `cqf.b()` = first 6 chars of Base64 of a local id (`cqf.java:48-63`); store a stable
  6-byte value per device; the watch treats it opaquely [I].

### 8.6 HiChain relay (0x0128)
- Request: `01 28 01 <len> <data> [02 01 <mode>] [03 08 <8-byte request id>]`
  (`cks.java:40-60`); mode 0 native, 1 addMember, 2 auth.
- Response: outer TLV with child 1 data, 2 code, 3 string, 4 finish flag (`cnc.java:125-156`).
- HiChain3 JSON: createGroup/addMember/authDevice as in §2.2; sessionKey 32 bytes hex.

### 8.7 Payload envelope
- `7C 01 01 | 7D 10 <16-byte IV> | 7E <len> <ciphertext>`; AES-CBC/PKCS5 by default, AES-GCM when
  HiChain3 or link TLV 12 == 1 (`cjy.java:183-199,256-278`, `PayloadCipher.kt`).
- IV counter seeded from 0x010F TLV 9 (`IvGenerator.kt`).

---

## 9. PIN-entry pairing UI

Reuse the existing Garmin passkey plumbing; do not invent a second dialog:
- `PairingCodeRequester` (core:ble) + `DefaultPairingCodeBroker` (core:data) +
  `PairingCodeDialog` (feature/devices) are already wired (`DevicesScreen.kt:602-628`,
  `DevicesViewModel.kt:77,255-257`).
- Add `minLength` (HW-03) so a 4-digit PIN works; Huawei requests `maxLength = 6, minLength = 4`.
- Text: "Enter the 4–6 digit PIN shown on <watch>." / "Nhập mã PIN 4–6 chữ số hiện trên <watch>."
- The driver sends 0x012C first (to make the watch display the PIN), then calls the requester; the
  user reads the watch screen and types the PIN. The 0x012C reply is not decrypted or logged.
- Cancel → `AuthenticationException("No PIN was entered; first pairing needs the PIN shown on the
  watch.")`; do not store the PIN; never log it (D-902).
- Wrong PIN / PAKE failure → `AuthenticationException("The watch rejected the PIN or the pairing
  group. Check the PIN and retry; repeated failures may reset the watch pairing.")`.
- The PIN is not a `CredentialRequirement`; it is ephemeral. Do not add it to Room/DataStore.

---

## 10. Updated driver texts / credentials

- `HuaweiAuthMode.label` stays: `"legacy HMAC"`, `"HiChainLite (PIN)"`, `"HiChain"`, `"HiChain3"`.
- `unsupportedAuth` per-mode texts: see HW-02.
- `HuaweiDriver` KDoc: state the clean-path matrix and the (c) boundary; state that authVersion 0 is
  the vendor debug branch and is unverified on hardware.
- `HuaweiAuthenticator` KDoc: add the (a)/(b)/(c) classification table; state that a clean-room
  implementation must use only user PIN + public params and must not link/call the `.so`.
- `HuaweiDriverModule` comment: "No production authenticator; the HiChain3 clean-room, when
  implemented, is a separate clean-room authenticator behind a flag. Debug/test authenticators live
  in `src/debug` and require the simulator marker."
- Credential keys (if HiChain3 is implemented): `huawei.hichain3.group` (opaque blob, generated,
  not user-entered; not advertised in `credentialRequirements`). For HiChainLite: none (do not
  implement).
- No new `CredentialRequirement` for Huawei in this phase (the PIN is ephemeral).

---

## 11. FakeHuaweiWatch extension per auth mode

See HW-05/HW-06. Summary:

| Fake watch | authVersion | authType | Simulated flow | Production authenticator? |
|---|---|---|---|---|
| `HuaweiVirtualDevice` (existing) | 0 | 0 | skip-auth, clear text | No; production skip path (unverified) |
| `HuaweiAuthRequiredVirtualDevice` (existing) | 3 | 2 | fails at 0x0101 | No; unsupported message |
| new `...:07` | 0 | 0 | 0x0113 empty-CAK token, 0x010F, clear/encrypted probe | Debug `LegacyEmptyCakAuthenticator` only |
| new `...:08` | 3 | 2 | HiChainLite: 0x0133/0x012C/0x0113/0x010F/0x010E with TEST_CAK + PIN | Debug `HiChainLiteTestAuthenticator` only |
| new `...:09` | 3 | 4 | HiChain3: 0x0133 mode 4, 0x012C PIN, 0x0128 modes 1/2 (simplified test exchange), GCM payloads | Debug `HiChain3TestAuthenticator` only |
| (optional) `...:0A` | 3 | 1/3 | HiChainLite fallback (same as `...:08`) | Debug only; native HiChain not simulated |

Rules:
- The simulator sends a marker TLV 0x11 = "UHSIM" in 0x0101; every debug test authenticator
  requires it and refuses without it.
- The simulation is a state-machine/transport test double, not a claim about Huawei's real crypto.
  The real HiChain3 protocol is tested by the HW-07 spec + HW-08 implementation + Gate A.
- Production/release builds must not include these authenticators; verify with a release assemble
  and a grep of `src/main`.

---

## 12. Real-watch test checklist (owner; no root, no HCI, no Huawei Health logs)

### 12.1 Build and install
```
export JAVA_HOME=/opt/homebrew/opt/openjdk@21
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
Use a debug build with the diagnostic (HW-01) and, for Gate A, the HiChain3 flag on.

### 12.2 Logcat
```
adb logcat -c
adb logcat -s HuaweiSession HuaweiTransport HuaweiHandshake HuaweiAuth HuaweiHiChain
# or
adb logcat | grep -E "HuaweiAuthDiag|HuaweiSession|HuaweiHandshake|HuaweiAuth"
```
Record the one-line `HuaweiAuthDiag` for each attempt; it contains authVersion, authType,
bondStatus, encryption, mode, path. Do not record keys/PINs.

### 12.3 Matrix template (fill per watch)

| Model | Firmware (0x0107 if reached) | MAC | authVersion | authType | bondStatus | encryption | mode | Outcome | Notes |
|---|---|---|---|---|---|---|---|---|---|
| e.g. Band 9 | | | | | | | | | |
| e.g. GT 5 | | | | | | | | | |
| e.g. GT 2 | | | | | | | | | |
| e.g. Watch Fit 3 | | | | | | | | | |
| e.g. Watch D2 | | | | | | | | | |
| e.g. Honor Watch 4 | | | | | | | | | |
| e.g. Honor Band 9 | | | | | | | | | |

Models to cover (owner's list + catalog): Band 7/8/9/10, Watch GT 2/3/4/5, Watch Fit 1/2/3,
Watch D/D2, Watch 4/5, Ultimate, Honor Band 9/10, Honor Watch 4/5, plus any older band.

### 12.4 Failure branches and how to classify them

1. **No FE86 service / FE01/FE02** → not the 0x5A protocol (wrong watch or clone).
2. **authVersion 0**:
   - Try the current skip-auth: if 0x0107/0x0105/0x0102/0x0103 succeed → **clean skip works**.
   - If the watch rejects/disconnects at the first post-0x0101 command → try the HW-04 debug probe
     (empty-CAK 0x0113). If it succeeds → **empty-CAK auth works**; if it then requires 0x010E →
     record `bind-required` (likely (c) unless the watch accepts a phone-chosen key; the probe can
     test that separately, but do not send vendor `cjy` constants).
   - If both fail → **unsupported; needs Huawei CAK/legacy bind (c)**.
3. **authType 2/8** → `needs CAK → unsupported`; confirm the message names HiChainLite and the CAK.
4. **authType 1/3** → record whether the phone is EMUI/HarmonyOS; Huawei Health would use the
   system service or HiChainLite; our app shows `HiChain/HiChainLite unsupported`. If the clean-room
   profile B is enabled (Gate B), run the PIN flow and record.
5. **authType 4** → `HiChain3`; without the flag: unsupported message. With the flag (Gate A):
   send 0x012C, read the PIN on the watch, type it; record whether addMember/auth/session key/0x0107
   succeed. If it fails, record the exact step/error; do not retry a wrong PIN more than 3 times.
6. **authType 0/5/6/7/other with authVersion != 0** → `legacy HMAC → needs CAK → unsupported`.
7. **bondStatus == 2** → key-miss; unpair the watch in Android Bluetooth settings, retry; if it
   persists, record.
8. **encryption == 1** → GCM; 0 → CBC; record for post-auth.
9. **`supportAccountSwitch` models** → note whether the watch connects without a Huawei account. Our
   app has no Huawei login; if it refuses, record it as an additional gate [I/?].
10. **Watch already paired with Huawei Health** → record whether our app can add it; if the watch
    refuses because it is bound, factory-reset and retry (Gate A only).

### 12.5 Safety
- Use a watch you can factory-reset for Gate A; repeated wrong PINs may reset/lock the pairing.
- Do not capture HCI logs, do not pull Huawei Health data, do not root.
- If a flow would need any (c) material, stop and report; do not improvise.

---

## 13. Draft decision D-1226 (for Opus review; Vietnamese, to match docs/DECISIONS.md)

```
- **D-1226** · 2026-11-29 · Huawei/Honor direct BLE — ranh giới clean-path và hiện trạng auth — **Tạm**
  (ranh giới (c) là **Chốt**; đính chính D-322/D-323)
  Kết quả RE lại Huawei Health 17.0.7.310 (jadx `docs/re-evidence/huawei/jadx-out/sources`,
  `libhichain_sdk_jni.so` chỉ đọc strings):
  - **Đính chính quan trọng:** nhánh "authenticVersion == 0 → không cần app auth" (`cke.c`,
    `cke.java:52-61`) **chỉ chạy ở build debug**: `cke.d` chỉ gọi `c(...)` khi `CommonUtil.ao()`
    (`cke.java:45-48`), mà `CommonUtil.ao()` = `BuildTypeConfig.c()` = BUILD_TYPE `debug`/`speedup`
    (`health/compact/a/CommonUtil.java:1963-1965`, `health/compact/a/BuildTypeConfig.java:60-62`);
    APK release có `BUILD_TYPE = "release"` (`com/huawei/health/BuildConfig.java:12`) nên luôn đi
    nhánh legacy `cke.e`. Vì vậy D-323 ("authVersion 0 = no-auth, production") **hạ xuống Tạm**;
    driver hiện skip auth cho authVersion 0 chỉ là parity với nhánh debug, **chưa xác minh trên
    đồng hồ thật**. Với authVersion 0, bản release vẫn gửi 0x0113 với token tính từ CAK rỗng
    (khóa `0x0100`, không phải secret) (`cku.a(0)`, `cku.java:231-283`), rồi 0x010F/0x010E; work
    key của 0x010E lấy từ hằng số nhúng `cjy.e` (`cjy.java:280-286,32-37`) → (c).
  - **Không có cloud trong bind/auth.** Không URL/HTTP trong `cke/ckx/cks/cnd/cna/cmv/
    HiChainClient`; group HiChain3 tạo local, lưu `<files>/hcgroup.dat` (`NativeDas/ztx`,
    strings `.so`). Call mạng duy nhất gần handshake là network-time của 0x0105 (`cku.b` →
    GRSManager), không bắt buộc. Khác Xiaomi `verifyMode==1` (Passport token, D-1193).
  - **Map auth (watch tự khai):** 0x0101 TLV 5 = authVersion + RandA, TLV 7 = authType
    (`ckv.java:214,258-267`); `cke.d` chọn 1/3 → HiChain (EMUI≥25) hoặc HiChainLite, 2/8 →
    HiChainLite, 4 → HiChain3, còn lại → legacy (`cke.java:37-49`, `ckx.java:37-45`,
    `cnc.java:16-18`, `cni.java:18-20`, `cmz.java:9-11`). **Không có bảng model→authType** trong
    APK; mọi phân loại model phải đo bằng diagnostic.
  - **HiChainLite:** lần ghép đầu Kn = PBKDF2-HMAC-SHA256(password = hex(CAK XOR SHA256(PIN)) +
    "0100", salt = nonceHex, 1000, 256), token = HMAC(Kn, nonce) (`cni.java:128-143`); PIN một
    mình **không đủ**, cần CAK white-box (`cku.a`) → **(c) unsupported**. Reconnect chỉ HMAC với
    secret 16 byte (`cni.java:111-126`) nhưng secret chỉ có sau lần ghép đầu; không đọc được từ
    Huawei Health (AndroidKeyStore app-scoped, `cpv/cqo`).
  - **Legacy HMAC:** token = HMAC(HMAC(hex(CAK+"0100"), RandA||RandB), RandA||RandB)
    (`cku.java:231-257`), CAK white-box → **(c) unsupported**.
  - **HiChain native (1/3):** Huawei Health dùng system service `HwDeviceAuthManager` (không có
    trong APK; quyền `ACCESS_DEVICE_GROUP_MANAGER`/`ACCESS_HW_GROUP_AUTH_SERVICE` là
    signature/privileged, `DeviceUtil.java:40-44,120-150`), fallback HiChainLite trên non-EMUI
    (`ckx.java:37-45`) → **(c) unsupported** nếu dùng service; clean-room HiChain ISO (profile B)
    chỉ thử sau HiChain3.
  - **HiChain3 (4):** Huawei bundle `libhichain_sdk_jni.so` (OpenHarmony hichain: ISO/IEC 11770-3
    PAKE, HKDF/HMAC/AES-GCM, DH modexp [I từ strings `mbedtls_mpi_exp_mod`], group local;
    strings `hichain_iso_*`, `mbedtls_*`); group
    tạo local, PIN đọc trên watch (0x012C hoặc màn hình), không cloud. **Không bundle/gọi .so**
    (c). Clean-room Kotlin từ spec công khai + PIN người dùng là **đường clean duy nhất** cho
    watch đời mới; đặt sau gate đồng hồ thật, không hứa trước.
  - **Watch `supportAccountSwitch=1`:** Huawei Health từ chối connect nếu chưa login
    (`cju.java:91`, `cqf.java:75-93`, `fml.java:110-114`); đây là login user (a), không phải token
    ký app; chưa rõ watch có enforce qua BLE không [I/?]. Ghi vào matrix.
  - **Cấm tuyệt đối:** CAK/white-box `HealthWhiteBoxManager`/`cqh`, HiChain root/group key nhúng,
    app signing key, device-attestation secret, bundle/gọi `libhichain_sdk_jni.so` hoặc system
    deviceauth, đọc secret Huawei Health (AndroidKeyStore), root/HCI/log extraction.
  - **Việc làm:** diagnostic authVersion/authType + message per-mode; PIN UI 4–6 số dùng
    `PairingCodeRequester`; probe empty-CAK 0x0113 (debug); fake watch/test authenticator per mode;
    spec + clean-room HiChain3 sau gate; giữ Health Connect fallback; owner chạy matrix real-watch.
```

---

## 14. Open questions (need a real watch or the clean-room spec)

- **Q1.** Which real models report which `authVersion`/`authType`? (No APK table; measure.)
- **Q2.** Does an `authVersion == 0` watch accept the **skip-auth** path (our current code), or does
  it require the release-parity 0x0113 with the empty CAK? Does it then require 0x010E?
- **Q3.** If 0x010E is required, does the watch accept a **phone-chosen random work key** instead of
  the vendor `cjy` constant-derived blob? (If yes, authVersion 0 could be clean; if no, (c).)
- **Q4.** HiChain3 first pair: does the watch display the PIN after 0x012C for a non-Huawei-Health
  client, and does `addMemberToGroup` accept our locally created group? (Gate A.)
- **Q5.** Does a HiChain3 watch already paired with Huawei Health accept a second group from our
  app, or must it be factory-reset?
- **Q6.** Inner ISO message layout / DH group / `isoSalt` / HKDF / GCM nonce (G1-G5) — from the
  public OpenHarmony hichain source, not from the `.so`.
- **Q7.** HiChain native profile B (authType 1/3): same protocol with serviceType "HwSmartWatch",
  group "HwSmartWatchGroup", relay mode 0? (Gate B.)
- **Q8.** `supportAccountSwitch` models: does the watch enforce the Huawei account over BLE, or is it
  only Huawei Health's app-level gate?
- **Q9.** Does the watch accept a full handshake + service 7 command over a clean-room session
  without a Huawei cloud/account? (Gate A end-to-end.)
- **Q10.** Bond/TLV 9 behavior without an OS bond (D-326 / TODO(huawei-bond)) — does the clean-room
  path need `createBond()` mid-session? The current `GattClient` has no bond API.

---

## 15. Summary (under 300 words)

**Clean-path support matrix.** No Huawei/Honor model is proven clean today. The `authVersion == 0`
"no auth" branch in D-322/D-323 is debug-build only (`CommonUtil.ao()` = `BuildTypeConfig.c()`;
release APK `BUILD_TYPE = "release"`), so release Huawei Health authenticates every watch; our
current skip-auth path is an unverified hypothesis. Potential clean paths: (1) authVersion 0 with
skip-auth or the empty-CAK legacy 0x0113 (no Huawei secret; test on a watch; 0x010E may still need
(c)); (2) HiChain3 (authType 4) with a clean-room ISO/IEC 11770-3 PAKE and the user-typed watch PIN
(the only broad hope, gated); (3) HiChain (authType 1/3) with a clean-room profile B, later.
HiChainLite (2/8) and legacy HMAC are (c)-blocked by the white-box CAK; HiChain native is (c) via
the EMUI signature-gated system service; bundling/calling `libhichain_sdk_jni.so` is forbidden.

**Hard blockers.** Huawei's white-box CAK (legacy/HiChainLite), the EMUI deviceauth system
service (HiChain), the bundled hichain library (HiChain3 unless clean-room), and Huawei Health's
AndroidKeyStore-scoped secrets. There is **no cloud bind**: unlike Xiaomi's `verifyMode==1`, no
endpoint, no signature-locked token, no token-import fallback.

**Tasks.** HW-01 diagnostic + mode map; HW-02 per-mode messages; HW-03 PIN UI 4–6 digits; HW-04
empty-CAK probe; HW-05 fake watches per mode; HW-06 debug-only test authenticators; HW-07 HiChain3
clean-room spec; HW-08 HiChain3 authenticator behind a flag; HW-09 HiChain profile B;
HW-10 real-watch gates; HW-11 diagnostic UI; HW-12 E2E; HW-13 docs/D-1226.

**Open questions for a real watch.** Which models report which authVersion/authType; whether
authVersion 0 accepts skip-auth or the empty-CAK 0x0113; whether 0x010E accepts a phone-chosen key;
whether a clean-room HiChain3 group/PIN pair is accepted; behavior when already paired with Huawei
Health; account-switch models; inner ISO/PAKE vectors from the public spec.
