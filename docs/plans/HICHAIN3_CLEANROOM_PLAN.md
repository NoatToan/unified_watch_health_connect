# Huawei HiChain3 clean-room — implementation plan (SP-06a)

Date: 2026-11-29. Status: plan for the sealed core; public adapter (SP-04) and the sealed
boundary (SP-01..SP-05) already landed. Audience: the owner/main session working in the
unlocked `secret-protocol` session. Other agents only see `secret-protocol/api`; they must not
read this plan's implementation details or the sealed sources.

Sources:
- Public OpenHarmony `security_device_auth` (Apache-2.0), files cited below. We use it as the
  protocol specification, not as vendored code.
- `docs/plans/HUAWEI_HONOR_CLEAN_PATH_PLAN.md` §2.2, §8.2, §8.6 (APK-verified 0x0133/0x012C/
  0x0128 wrappers; `[V]` for the Huawei Health side).
- `docs/plans/SECRET_PROTOCOL_MODULE_PLAN.md` (API and sealed boundary).

Clean-path rule: no Huawei CAK/white-box, no `libhichain_sdk_jni.so`, no Huawei package/signature
impersonation, no vendor log/HCI extraction. Only public protocol values, the user-typed watch
PIN, and locally generated keys.

---

## 0. What the sealed core must do

`HuaweiHiChain3Auth : SecretAuth` with capability `HUAWEI_HICHAIN3`, selected by the Huawei
driver when 0x0101 reports `authType == 4`. It implements `huaweiAuth(channel, request)`:

1. Run 0x0133 SecurityNegotiation mode 4; read the watch UDID and the first/reconnect flag.
2. First pair: run 0x012C so the watch displays its PIN; ask the user for the 6-digit PIN via
   `PairingCodeRequester`; run the ISO bind (mode 1), persist an opaque group blob, return the
   32-byte session key.
3. Reconnect: load the group blob; run the ISO authentication (mode 2), no PIN; return the
   session key.
4. Return `HuaweiAuthResult(sessionKey, AES_GCM, ivCounterSeed = null)`; the driver installs the
   `PayloadCipher` and continues with `DeviceConfigurator` as today.

The sealed core owns: the 0x0133/0x012C/0x0128 payloads, the hichain JSON messages, the ISO
crypto/state machine, and the group blob. It does not touch GATT, Android UI, or the public
driver internals; `HuaweiChannel` is the only transport.

---

## 1. Wire stack

### 1.1 0x0133 SecurityNegotiation (mode 4)

Request payload is a TLV list (the driver's `HuaweiChannel` decodes/re-encodes the TLVs):
- TLV 1 = `04` (mode HiChain3).
- TLV 2 = `01` first pair / `02` reconnect (both modes 2/4; plan §8.2).
- TLV 3 = `01 01`.
- TLV 5 = phone identity (UTF-8; our stable phone auth id, see §4).
- TLV 4 = EMUI/Android build string (best effort; `Build.VERSION.RELEASE`).
- TLV 6 = phone Bluetooth MAC (best effort; `02:00:00:00:00:00` acceptable if unavailable).
- TLV 7 = phone Bluetooth name (best effort; `Build.MODEL`).
- TLV 10 = phone model id (`Build.MODEL`).
- TLV 13 = `01` (GCM).
- TLV 14 = key-info TLV when the link's `authKeyInfoFlag == 1` (plan §8.2); otherwise omit.

Response (parse the returned TLV list):
- TLV 1 = `04` accepted; otherwise error/unsupported.
- TLV 2 = `01` first pair / `02` reconnect.
- TLV 5 = watch UDID (`peerConnDeviceId`), UTF-8 string; use its bytes as `authIdPeer`.
- TLV 14 = PIN-required indicator; if present and != 1, abort.
- TLV 0x7F = error code; abort with the code.

### 1.2 0x012C GetDevicePinCode

Request `01 2C 01 00` (TLV 1 empty). Ignore the reply (it may be CAK-encrypted; the clean input
is the watch screen). Then:
- `pairingCodes.requestCode(PairingCodeRequest(deviceName = request.deviceName ?: address,
  address = request.address, maxLength = 6))`.
- Cancel/blank → `AuthenticationException("No PIN was entered...")`; never store/log the PIN.
- Accept 6 ASCII digits (OpenHarmony `MIN_PIN_LEN = 6`; the Huawei watch PIN is 6 digits). If
  HW-03 later adds `minLength`, pass 4..6 but the HiChain3 watch PIN is 6.

### 1.3 0x0128 HiChain relay

Request: TLV 1 = inner hichain JSON bytes; TLV 2 = `01` addMember (bind) / `02` auth
(reconnect); TLV 3 = 8-byte request id (random).
Response outer TLVs (plan §2.1):
- TLV 1 = inner data, hex-encoded JSON (the Huawei app's `cnc.d` treats it as hex). Tolerate a
  raw-JSON response (starts with `{`) as well.
- TLV 2 = code (0/100000 success; otherwise abort with the code).
- TLV 3 = optional string (diagnostic).
- TLV 4 = auth-finish flag (1 = finished; used for the last step).
Send each ISO message as one 0x0128 request; the response carries the peer's next JSON message.

The inner hichain JSON is the `sendToPeer` object produced by the OpenHarmony task:
`{"authForm":0,"message":<code>,"payload":{...}}`. Byte fields are **lowercase hex strings**
(OpenHarmony `AddByteToJson` → `ByteToHexString`). Auth ids are also hex strings of their ASCII
bytes. The top-level `sendToPeer`/`sendToSelf` wrappers are not sent; only the inner message.

---

## 2. ISO protocol (client side)

OpenHarmony files (spec citations):
- `services/protocol/src/iso_protocol/iso_protocol_common.c` — tokens, session key.
- `services/legacy/authenticators/src/account_unrelated/iso_task/iso_task_common.c` — PSK,
  seed, result encryption.
- `.../iso_task/iso_protocol_task/iso_client_protocol_task.c` — client steps/messages.
- `.../iso_task/iso_server_protocol_task.c` — server steps (for understanding the replies).
- `.../iso_task/lite_exchange_task/iso_client_bind_exchange_task.c`,
  `iso_server_bind_exchange_task.c` — bind auth-code exchange.
- `services/legacy/authenticators/inc/account_unrelated/das_module_defines.h` — message codes.

### 2.1 Constants

- `RAND_BYTE_LEN = 16`, `TOKEN_LEN = 32`, `AUTH_CODE_LEN = 32`, `SEED_LEN = 32`,
  `SESSION_KEY_LEN = 32`, `NONCE_LEN = 12`, `TAG_LEN = 16`, `CHALLENGE_LEN = 16`.
- `EXCHANGE_AAD = "hichain_iso_exchange"`, `RESULT_AAD = "hichain_iso_result"`.
- `GENERATE_SESSION_KEY_STR = "hichain_iso_session_key"`.
- `OP_BIND = 1`, `AUTHENTICATE = 2`.
- `AUTH_FORM_ACCOUNT_UNRELATED = 0`.
- Message codes: bind client start `0x0001`, server `0x8001`, client token `0x0002`, server
  `0x8002`, client bind-exchange `0x0003`, server ret `0x8003`, client confirm `0x0004`;
  authenticate client start `0x0011`, server `0x8011`, client token `0x0012`, server `0x8012`,
  result confirm `0x0013`.

### 2.2 Bind (first pair, `opCode = 1`)

Inputs: `pin` (ASCII), `authIdSelf` (phone id bytes), `pkgName = "com.unified.health"`,
`serviceType = "HwSmartWatch"`, `selfUserType = 0`.

1. `randSelf` = 16 random; `seed` = 32-byte `SHA-256(random32 || clock64)` (or 32 random bytes;
   the peer only sees the 32-byte seed).
2. Send message `0x0001` payload:
   `isoSalt = hex(randSelf)`, `peerAuthId = hex(authIdSelf)`, `operationCode = 1`,
   `seed = hex(seed)`, `peerUserType = 0`.
3. Receive `0x8001`: `isoSalt = hex(randPeer)`, `token = hex(serverToken)`,
   `peerAuthId = hex(authIdPeer)` (watch UDID), `peerUserType`, `operationCode`.
   - `PSK = HMAC-SHA256(key = SHA-256(pin ASCII), data = seed)`.
   - Verify `serverToken == HMAC-SHA256(PSK, randPeer || randSelf || authIdSelf || authIdPeer)`
     (OpenHarmony `IsoCalSelfToken` on the client). Mismatch → `AuthenticationException`.
4. Send `0x0002`: `peerAuthId = hex(authIdSelf)`,
   `token = hex(HMAC-SHA256(PSK, randSelf || randPeer || authIdPeer || authIdSelf))`
   (OpenHarmony `IsoCalPeerToken`).
5. Receive `0x8002`: `peerAuthId = hex(authIdPeer)`, `returnCodeMac = hex(HMAC-SHA256(PSK,
   00 00 00 00))`, `operationCode = 1`.
   - Verify the MAC; derive
     `sessionKey = HKDF-SHA256(ikm = PSK, salt = randSelf || randPeer,
     info = "hichain_iso_session_key", length = 32)`.
6. Bind exchange:
   - `challenge` = 16 random; `nonce` = 12 random;
     `encData = AES-256-GCM(sessionKey, nonce, challenge, AAD = EXCHANGE_AAD)` → 32 bytes.
   - Send `0x0003`: `nonce = hex(nonce)`, `encData = hex(encData)`.
   - Receive `0x8003`: `encAuthToken` (48 bytes = 32 auth code + 16 tag), `nonce`.
     Decrypt with `sessionKey`, `nonce`, `AAD = challenge` (the 16 plaintext bytes) → 32-byte
     `authCode`.
   - Send `0x0004`: `nonce` = fresh 12 random,
     `encResult = AES-256-GCM(sessionKey, nonce, 00 00 00 00, AAD = RESULT_AAD)` → 20 bytes.
7. Store the group blob (see §4) with `authCode`, `authIdSelf`, `authIdPeer`, pkgName,
   serviceType, userType. Return `sessionKey`.

### 2.3 Authenticate (reconnect, `opCode = 2`)

Inputs: group blob (`authCode`, `authIdSelf`, `authIdPeer`, pkgName, serviceType, userType).

1. `randSelf` = 16 random; `seed` = 32 bytes.
2. Send `0x0011`: `isoSalt = hex(randSelf)`, `peerAuthId = hex(authIdSelf)`,
   `operationCode = 2`, `seed = hex(seed)`, `peerUserType = 0`, `pkgName`, `serviceType`,
   `keyLength = 32`.
3. Receive `0x8011`: `isoSalt = hex(randPeer)`, `token`, `peerAuthId = hex(authIdPeer)`,
   `peerUserType`, `operationCode`.
   - `PSK = HMAC-SHA256(key = authCode, data = seed)`.
   - Verify the server token as in §2.2 step 3.
4. Send `0x0012`: `peerAuthId = hex(authIdSelf)`, `token = hex(clientToken)`.
5. Receive `0x8012`: `peerAuthId`, `returnCodeMac`, `operationCode`; verify the MAC; derive
   `sessionKey` with `salt = randSelf || randPeer`, info as above.
6. Send `0x0013`: `nonce` = 12 random,
   `encResult = AES-256-GCM(sessionKey, nonce, 00 00 00 00, AAD = RESULT_AAD)`.
   The server verifies and finishes; return `sessionKey`. No cloud, no PIN.

### 2.4 Crypto primitives

- SHA-256, HMAC-SHA256, HKDF-SHA256 (RFC 5869), AES-256-GCM (12-byte nonce, 128-bit tag,
  ciphertext || tag), `SecureRandom`.
- JCE/BouncyCastle available in the sealed module (`bcprov-jdk18on` is already a dependency).
- Zero intermediate PSK/token/session buffers after use; never log them.

---

## 3. 0x0128 message state machine

The client sends one message per 0x0128 request and consumes the reply:
- Bind: `0x0001 → 0x8001 → 0x0002 → 0x8002 → 0x0003 → 0x8003 → 0x0004`; the last response may
  carry `finish = 1`.
- Auth: `0x0011 → 0x8011 → 0x0012 → 0x8012 → 0x0013`; the last response may carry
  `finish = 1`.
- A response with a non-zero TLV 2 code → abort with `AuthenticationException` (include the
  code; no keys).
- A repeated/missing message → abort; never guess.
- Timeouts: the driver's `HuaweiChannel` has a 10 s default; pass a larger timeout (e.g. 30 s)
  for the relay calls; the transport itself retries 3×10 s. The sealed core should pass 30 s
  to cover a slow watch, as the SP-04 bridge warns.

---

## 4. Group blob and identity

Credential key `huawei.hichain3.group` (opaque bytes via `CredentialReader/Writer`, per-device,
AndroidKeyStore-backed by the existing store). Format (private to the sealed core; versioned):
```
magic "HC3G" | version u8 | phoneAuthId len + bytes | peerAuthId len + bytes |
authCode 32 | pkgName len + bytes | serviceType len + bytes | userType i32
```
- `phoneAuthId`: a stable ASCII id generated once (e.g. 32 lowercase hex chars from a random
  UUID); also sent as 0x0133 TLV 5 and as `authIdSelf`.
- `peerAuthId`: the watch UDID string bytes from 0x0133 TLV 5 (bind) or the stored value
  (reconnect). Never equal to `phoneAuthId`.
- `authCode`: the 32-byte value learned in the bind exchange; the reconnect PSK key.
- `pkgName = "com.unified.health"`, `serviceType = "HwSmartWatch"` (public identifiers; no
  vendor package/signature). These are the values the watch stored at bind and must match on
  reconnect. If the watch rejects them at Gate A, record it; do not switch to
  `com.huawei.health` (impersonation) without an explicit owner decision.
- Clear the blob on unpair (the driver's credential clear) and when the watch reports a
  key-miss/reset; do not fall back to PIN/CAK on a failed reconnect.

---

## 5. Sealed module structure

Files in the encrypted bundle (`secret-protocol/impl/sealed/…`, work dir outside the repo):
```
src/com/unified/health/secret/impl/hichain3/
  HuaweiHiChain3Auth.kt      // SecretAuth impl + Hilt @Binds @IntoSet
  HiChain3Protocol.kt        // 0x0133/0x012C/0x0128 orchestration, state machine
  IsoClient.kt               // bind/authenticate JSON steps
  IsoMessages.kt             // payload builders/parsers (hex byte fields)
  IsoCrypto.kt               // SHA-256/HMAC/HKDF/GCM/HKDF helpers
  HichainTlv.kt              // 0x0133/0x0128 TLV codec
  GroupStore.kt              // opaque blob codec over CredentialReader/Writer
test/com/unified/health/secret/impl/hichain3/
  IsoCryptoTest.kt           // NIST/RFC vectors
  IsoMessagesTest.kt         // exact JSON field names/hex encoding
  HiChain3FakeServerTest.kt  // full bind + auth against a fake HuaweiChannel server
  GroupStoreTest.kt          // round-trip/redaction
```
The existing `StubSecretAuth` stays; the sealed `HuaweiHiChain3Auth` has priority 100 and the
`HUAWEI_HICHAIN3` capability, so `select()` picks it when the bundle is built.

---

## 6. Test plan

- Crypto vectors: SHA-256/HMAC/HKDF/AES-GCM standard vectors; token/session-key derivations
  with fixed randoms, PIN, seed, auth code (no Huawei secrets).
- JSON codec: exactly `authForm`, `message`, `payload`, `isoSalt`, `seed`, `token`,
  `peerAuthId`, `returnCodeMac`, `nonce`, `encData`, `encAuthToken`, `encResult`,
  `pkgName`, `serviceType`, `keyLength`, `operationCode`, `peerUserType`; lowercase hex bytes.
- A fake `HuaweiChannel` implementing the server side of the ISO protocol (using the same
  primitives) to exercise: bind happy path, wrong PIN, reconnect happy path, missing group,
  bad token/MAC, 0x0128 error code, finish flag, group persistence.
- The sealed tests run only in an unlocked build (`UHA_SECRET_PROTOCOL_KEY`); the locked build
  runs the stub tests only.
- Real-watch Gate A remains the only proof of interop.

---

## 7. Known gaps / Gate A questions

1. **Inner hichain envelope**: we assume the 0x0128 TLV 1 payload is the `sendToPeer` JSON
   object (`{authForm,message,payload}`) with hex byte fields. If the watch expects a wrapper
   (version/hichain header), the first Gate A attempt will fail; the public OpenHarmony
   `das_task_main`/service layer and the `.so` strings are the evidence to refine.
2. **pkgName/serviceType at bind vs auth**: the bind payload carries no pkgName/serviceType;
   the watch's server uses its own at bind, and our auth payload sends ours. They must match.
   Use `com.unified.health` + `HwSmartWatch`; if the watch rejects, record it (do not spoof
   `com.huawei.health`).
3. **Auth id format**: phone auth id is our stable ASCII id; watch UDID is the 0x0133 TLV 5
   string. Verify the watch accepts the length/format (`MAX_AUTH_ID_LEN = 256`).
4. **PIN length**: OpenHarmony `MIN_PIN_LEN = 6`; the Huawei watch PIN is expected 6 digits.
   HW-03's 4–6 digit UI is for other modes; do not accept <6 for HiChain3 unless measured.
5. **0x0133 TLV 4/6/7/10**: best-effort Android values; the watch may ignore or validate them.
6. **IV counter**: return `ivCounterSeed = null` (random GCM IVs). If the watch requires the
   0x010F seed, the driver's post-auth `DeviceConfigurator` handles it; record on Gate A.
7. **Group reset/key-miss**: a watch reset must clear the blob and re-pair; no CAK fallback.
8. **No vendor secret**: any step that needs the CAK/`.so`/vendor signature is out of scope;
   stop and report.

### Gate A result — Huawei Watch GT 5 (2026-11-29)

Real GT 5, MAC `24:5F:9F:64:2E:A1`:

- `0x0101`: `authVersion=0x0001`, `authType=4`, `bondStatus=0`, `encryption=0`.
- `0x0133` mode 4: accepted, first pair, watch id length 64; the sealed driver logged
  `HuaweiAuthDiag ... mode=HICHAIN3 path=sealed impl=hichain3-cleanroom-1` and
  `HiChain3 negotiated: firstPair=true`.
- `0x012C`: the reply has **no plaintext PIN TLV 1** (`No plaintext PIN in the GetDevicePinCode
  reply`); the watch shows **no PIN**; the later encrypted payload is dropped by the pre-auth
  transport. The PIN is only in the CAK-encrypted `0x012C` reply.
- **Verdict: HiChain3 clean-room is blocked for the GT 5.** The CAK will not be used; stop this
  model and use Huawei Health + Health Connect. A user-read PIN from Huawei Health's own
  pairing screen is an unverified experiment (the watch would be in Huawei Health's group; the
  user's app uses a different group), not a clean-path claim.

This is a Gate A result, not a code failure: the driver/0x0133/0x012C framing is correct; the
watch simply does not expose the PIN to a non-vendor client.

---

## 8. Non-mechanism work to delegate to Sonnet

These do not reveal the sealed mechanism and can be implemented/tested in normal sessions:
- **HW-03** `PairingCodeRequest.minLength` + 4–6 digit dialog/strings (the sealed core uses 6
  today; minLength lets other modes use 4). Files: `core/model`, `feature/devices`,
  `values*/strings.xml`, tests.
- **HW-01/HW-02** Huawei auth diagnostic (`authVersion/authType/bondStatus/encryption/mode/
  path=skip-auth|sealed|unsupported`) and per-mode messages. Files: `driver/huawei`, tests.
- **HW-05/HW-06** fake Huawei watch modes and debug-only test authenticators (simulator marker
  required); they exercise the driver state machine, not the real PAKE.
- **HW-11/HW-12** device-detail diagnostic and E2E flows.
- Do not delegate: the sealed `src/`/`test/` above, the GPG key/bundle, or any ISO/PSK/GCM
  details.

---

## 9. Implementation order

1. Delegate HW-03 to `android-coder` (parallel with the sealed work; it only touches public
   files). Delegate HW-01/HW-02 to `wearable-driver-engineer` after the sealed core's first
   compile (same driver files as no one else).
2. Implement the sealed bundle in a work dir outside the repo:
   `IsoCrypto` → `HichainTlv` → `IsoMessages` → `IsoClient` → `GroupStore` →
   `HuaweiHiChain3Auth` → tests → seal.
3. Unlocked build: `UHA_SECRET_PROTOCOL_KEY=… ./gradlew :secret-protocol:impl:testDebugUnitTest
   :app:assembleRelease`; verify the sealed class is in the APK (R8) and the stub-only build
   still works without the key.
4. Install the signed release and run Gate A on the real watch; record the exact step/error.
5. Commit/push the public changes only; the sealed bundle/key stay local (gitignored).

---

## 10. Verification / definition of done

- Locked build (no key/bundle): stub-only, public tests green.
- Unlocked build: sealed tests green; release APK built; the Huawei driver selects the sealed
  implementation (log `HuaweiAuthDiag impl=hichain3-cleanroom-1`).
- Real watch: 0x0133 mode 4 accepted, PIN displayed, bind/auth completes, 0x0107/service 7
  works encrypted; reconnect without PIN after a factory reset; a wrong PIN fails cleanly.
- No CAK/`.so`/vendor package/signature/log extraction; no keys in logs.
- Public repo contains no sealed plaintext/bundle/key.
