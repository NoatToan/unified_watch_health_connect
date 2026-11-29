# Secret protocol module — sealed auth/bind core with an exposed API

Date: 2026-11-29. Owner decision: when the Huawei/Xiaomi protocol work is stuck on
replicating the vendor apps 1-1, put the **auth/bind core** behind a sealed module, expose a
small API to the outside, and keep the module's source **encrypted at rest** so ordinary
sessions/agents use it without reading it. The owner unlocks it with an environment variable
when they need to work on it.

Status (2026-11-29): SP-01..SP-05 landed — contracts, modules/API/stub, GPG tooling and both
driver adapters are implemented and verified; `:app:assembleRelease` produces a release APK. The
sealed implementation (SP-06) is **not** written; §8.1 lists exactly what code is still missing.
Other AI/agents implement only the outside against `:secret-protocol:api`; the sealed core is a
black box and they neither see nor need to know how the connection works inside.

Audience: `android-coder` (core contracts, Gradle, scripts), `wearable-driver-engineer`
(driver adapters), the owner/main session for the sealed implementation, DeepSeek for docs.
The Sonnet agents cannot read `docs/`; the coding briefs in §8 carry every fact they need.

Tag legend as in the other plans: **[V]** verified in source, **[I]** inferred, **[Ext]**
external/public, **[?]** needs a real device or a decision.

---

## 0. Executive answer

1. **What is sealed.** One new Gradle area, `secret-protocol/`, with two modules:
   - `:secret-protocol:api` — **plaintext and readable**: the stable `SecretAuth` interface,
     channel adapters, request/result types, capability enum, Hilt binding. This is the only
     part the rest of the app imports.
   - `:secret-protocol:impl` — the **sealed** implementation of the Huawei HiChain3 auth flow
     and the Xiaomi PSK/cloud bind flow. Its real source is a GPG-encrypted bundle; only a
     plaintext stub is in git. The sealed core drives the protocol through the narrow
     `HuaweiChannel`/`XiaomiChannel` adapters, so it never touches GATT, Android UI or the
     vendor driver internals.
2. **What stays public.** The existing drivers (`driver/huawei`, `driver/xiaomi`): transport,
   framing, codecs, sync, local Xiaomi ECDH bind, V2 session auth, diagnostics, credential
   storage and UI. Public code owns everything around the auth/bind core; it calls one sealed
   API at the auth/bind point and receives the resulting key/token.
3. **Why this unblocks the stuck work.** The public driver state machines no longer need to
   reproduce the vendor app's auth/bind internals. They only need the outcome contract
   (`HuaweiAuthResult` = work key + cipher mode; `XiaomiBindResult` = token/user id). The
   sealed core can be developed, replaced or debugged independently, and the rest of the app
   keeps compiling against the API with a stub that advertises no capability.
4. **How "outside cannot read inside" works.** The sealed source is stored as
   `secret-protocol/impl/sealed/secret-protocol.tar.gz.gpg` (GPG symmetric AES-256). Building
   the sealed core requires `UHA_SECRET_PROTOCOL_KEY` in the machine environment; the Gradle
   task decrypts to `secret-protocol/impl/build/unlocked/` (gitignored). A project
   `PreToolUse` hook blocks agent reads under `secret-protocol/impl/` (and the outside work
   directory) unless `UHA_SECRET_PROTOCOL_READ=1` is set. The API module stays readable.
5. **Hard limit — this is not a place for vendor secrets.** The sealed core contains only
   clean-path key setup: runtime-derived session/bind keys and the user's own account session.
   Huawei CAK/white-box material, Huawei/Xiaomi APK signing keys, `libhichain_sdk_jni.so`,
   `auth_key=rwelJuWBFJxmbMKD`, `U0WrPzABDoIaIaxn` and any token extracted from a vendor log
   remain forbidden (D-1226, XIAOMI plan §0/§4). Encryption of the module does not change that
   rule.
6. **Default behaviour is unchanged.** With no encrypted bundle (or no key), `:secret-protocol:impl`
   compiles only the stub, advertises zero capabilities, and the drivers take their existing
   "unsupported auth" paths. Nothing about the current Huawei/Xiaomi support claims changes.

---

## 1. Decisions recorded by this plan

- **SP-D1 — boundary.** The sealed core is the **auth/bind core only**, not the whole driver:
  Huawei HiChain3 (and future HiChain profiles), Xiaomi PSK/cloud bind. Transport, sync, codecs,
  the Xiaomi local ECDH bind, V2 session auth, Passport account login/UI and credential storage
  stay public.
- **SP-D2 — API level.** The sealed core runs the full vendor auth/bind exchange through narrow
  byte-channel adapters; the public driver calls one method and gets the key/token result
  ("full auth core"). It does not expose `device_key`/session-key derivation to public code.
- **SP-D3 — secrecy mechanism.** Source encrypted at rest with GPG symmetric AES-256; privacy
  gate for agents by `PreToolUse` hook; env vars `UHA_SECRET_PROTOCOL_KEY` (decrypt/build) and
  `UHA_SECRET_PROTOCOL_READ=1` (allow reads). Plaintext exists only in `build/` (gitignored)
  during an unlocked build, and in an owner work directory outside the repo.
- **SP-D4 — implementation ownership.** The sealed bundle is filled in an **unlocked session**
  (env vars set) by the owner/main session, from the distilled protocol specs; ordinary Sonnet
  agents do not implement it and never see its source. Public adapters/tests are normal Sonnet
  work.
- **SP-D5 — fallback.** `SecretAuth` is a Hilt `@Multibinds` set. The stub has priority 0 and
  no capabilities; the real implementation has the capability bit for each mode. Drivers pick
  the highest-priority implementation that advertises the needed capability, and fall back to
  today's behaviour when the set is empty.

A decision-log entry (D-1227) is drafted in §12; it is not inserted into `docs/DECISIONS.md`
yet because D-1225/D-1226 (the Xiaomi/Huawei plans) are still drafts in their own files and
should be inserted first to keep numbering order.

---

## 2. Non-negotiables (carry into every brief)

1. **No vendor secret.** No Huawei CAK/white-box, no `libhichain_sdk_jni.so` bundle/JNI, no
   EMUI `HwDeviceAuthManager`, no Huawei/Xiaomi signing key, no Mi Fitness package/signature
   spoofing, no `auth_key=rwelJuWBFJxmbMKD`, no `U0WrPzABDoIaIaxn`, no token/log extraction,
   no HCI capture, no root.
2. **The sealed module is a clean-path key-setup component**, not a hiding place for (c)
   material. If a protocol step needs (c), stop that branch and report it; do not put it in
   the bundle.
3. **No secrets in logs, exceptions, test names, file names or git history.** Log step names,
   lengths, HTTP status and decrypted `code`/`msg` only. `toString()` of key-bearing types is
   redacted.
4. **The API module is public and readable.** No secret constants, endpoints with credentials,
   derivation tables or vendor key material in `:secret-protocol:api` or in the driver
   adapters.
5. **Public code must not import `:secret-protocol:impl`.** Only `:app` depends on it, to pull
   the Hilt bindings. Drivers depend on `:secret-protocol:api` only.
6. **The sealed core must be testable off-device.** Its unit tests use the fake channels; no
   GATT, no Android device. Protocol vectors live in the sealed bundle, not in public tests.

---

## 3. Module layout and dependency graph

```
:secret-protocol:api            (plaintext, readable)
  com.unified.health.secret.api
    SecretAuth, SecretAuthCapability, SecretAuthException
    HuaweiChannel, HuaweiAuthRequest, HuaweiAuthResult, SecretCipherMode
    XiaomiChannel, XiaomiProbeData, XiaomiBindRequest, XiaomiBindResult
    SecretProtocolApiModule (@Multibinds Set<SecretAuth>)
  depends on: :core:ble (CredentialReader/Writer, PairingCodeRequester,
              BindConfirmRequester), :core:model (WearableVendor, CloudBindSession)

:secret-protocol:impl           (sealed implementation; stub in git, real source encrypted)
  com.unified.health.secret.impl
    StubSecretAuth (plaintext, priority 0, no capabilities)
    real Huawei HiChain3 / Xiaomi PSK implementation (encrypted bundle)
  depends on: :secret-protocol:api, :core:ble, :core:model,
              kotlinx-coroutines, okhttp, kotlinx-serialization-json, bouncycastle

:driver:huawei                  (public)
  uses :secret-protocol:api for the sealed auth path
  keeps its transport, codecs, config, sync and debug authenticators

:driver:xiaomi                  (public)
  uses :secret-protocol:api for the PSK/cloud bind path
  keeps local ECDH bind, V2/V1 session auth, codecs, sync

:app
  implementation(:secret-protocol:impl)   // Hilt bindings; no imports
```

Dependency direction is one-way: `impl -> api -> core`, `driver -> api`, `app -> impl`.
No cycle. The sealed core does **not** depend on `driver/*`; it speaks the vendor protocol
through the API channels, which is what makes it a black box and keeps the public drivers'
internals out of the bundle.

The parent project `:secret-protocol` has no build file of its own; `settings.gradle.kts`
includes `:secret-protocol:api` and `:secret-protocol:impl`.

---

## 4. Public API

Exact shapes (names may be adjusted only if a Kotlin/Android constraint requires it; the
semantics are fixed). All key-bearing types redact `toString()`.

```kotlin
package com.unified.health.secret.api

interface SecretAuth {
    /** Vendors this implementation can serve. */
    val vendors: Set<WearableVendor>

    /** Non-secret id for logs, e.g. "hichain3-cleanroom-1". */
    val implementationId: String

    /** Higher wins when several implementations advertise the same capability. */
    val priority: Int get() = 100

    val capabilities: Set<SecretAuthCapability> get() = emptySet()

    suspend fun huaweiAuth(channel: HuaweiChannel, request: HuaweiAuthRequest): HuaweiAuthResult =
        throw UnsupportedSecretAuthException(implementationId, "Huawei auth")

    suspend fun xiaomiBind(channel: XiaomiChannel, request: XiaomiBindRequest): XiaomiBindResult =
        throw UnsupportedSecretAuthException(implementationId, "Xiaomi bind")
}

enum class SecretAuthCapability {
    HUAWEI_HICHAIN3,
    HUAWEI_HICHAIN,
    HUAWEI_HICHAIN_LITE,
    HUAWEI_LEGACY_EMPTY_CAK,
    XIAOMI_PSK_BIND,
}

fun Set<SecretAuth>.select(vendor: WearableVendor, capability: SecretAuthCapability): SecretAuth? =
    asSequence()
        .filter { vendor in it.vendors && capability in it.capabilities }
        .maxByOrNull { it.priority }

class UnsupportedSecretAuthException(implementationId: String, operation: String) :
    Exception("$implementationId does not implement $operation")

/** One clear-text 0x5A command; returns the response TLV payload (without service/command). */
interface HuaweiChannel {
    suspend fun exchange(
        serviceId: Int,
        commandId: Int,
        payload: ByteArray,
        timeoutMs: Long = 10_000,
    ): ByteArray
}

enum class SecretCipherMode { AES_CBC_PKCS5, AES_GCM }

class HuaweiAuthRequest(
    val address: String,
    val deviceName: String?,
    val authVersion: Int,
    val authType: Int,
    val bondStatus: Int?,
    val randA: ByteArray,
    val encryptionMethod: Int,
    val authKeyInfoFlag: Int?,
    val credentials: CredentialReader,
    val credentialWriter: CredentialWriter,
    val pairingCodes: PairingCodeRequester,
)

class HuaweiAuthResult(
    workKey: ByteArray,
    val cipherMode: SecretCipherMode? = null,
    val ivCounterSeed: Long? = null,
) {
    val workKey: ByteArray = workKey.copyOf()
    override fun toString(): String = "HuaweiAuthResult(<redacted>)" 
}

/** One raw s7r/p90 request; the sealed core owns its protobuf encoding. */
interface XiaomiChannel {
    suspend fun exchange(request: ByteArray, timeoutMs: Long = 15_000): ByteArray
}

class XiaomiProbeData(
    val verifyMode: Int,
    val oobMode: Int?,
    val serialNumber: String?,
    val mac: String?,
    val model: String?,
    val did: String?,
    deviceRandom: ByteArray?,
) {
    val deviceRandom: ByteArray? = deviceRandom?.copyOf()
}

class XiaomiBindRequest(
    val address: String,
    val deviceName: String?,
    val userId: String,
    val appDeviceId: String,
    val probe: XiaomiProbeData,
    val account: CloudBindSession?,
    val credentials: CredentialReader,
    val credentialWriter: CredentialWriter,
    val oobConfirmation: BindConfirmRequester,
)

class XiaomiBindResult(
    token: ByteArray?,
    val userId: String? = null,
    val bound: Boolean = true,
) {
    val token: ByteArray? = token?.copyOf()
    override fun toString(): String = "XiaomiBindResult(bound=$bound, <redacted>)" 
}
```

Notes:
- `HuaweiAuthRequest.credentials`/`credentialWriter` let the sealed core persist the HiChain3
  group blob (`huawei.hichain3.group`, opaque, generated) and read it on reconnect.
- `PairingCodeRequester` is the existing Garmin/Huawei PIN plumbing; the sealed core prompts
  for the 4–6 digit watch PIN through it (HW-03 adds `minLength`; until then the dialog uses 6
  digits and the sealed core must accept what it gets).
- `XiaomiBindRequest.account` is the in-memory user session from the public Passport login
  (`CloudBindSession`, T-A1/T-A3 of the Xiaomi plan). If it is null, the sealed core must throw
  `CloudBindRequiredException`; it must not invent an account.
- `XiaomiBindRequest.oobConfirmation` is the existing `BindConfirmRequester` (T-A3); the sealed
  core calls it for `oobMode == 1` and sends the watch cancel code when the user cancels.
- The sealed core returns `token` after the watch accepted the final bind step (`f=25`); the
  driver persists it. Persistence stays in public code for auditability.

---

## 5. Driver integration

### 5.1 Huawei (`driver/huawei`)

After 0x0101 link negotiation, in `HuaweiSession.open`:

1. If `authVersion == 0`, keep today's skip-auth branch exactly.
2. Else map `authType` to a capability: `4 -> HUAWEI_HICHAIN3`, `1/3 -> HUAWEI_HICHAIN`,
   `2/8 -> HUAWEI_HICHAIN_LITE`, otherwise null.
3. `secretAuths.select(HUAWEI, capability)`:
   - non-null: build `HuaweiAuthRequest` from `LinkParameters`, `SessionContext`,
     `PairingCodeRequester`; build a `HuaweiChannel` adapter that encodes the payload TLVs into
     `HuaweiCommand(serviceId, commandId, tlvs)` and returns `TlvCodec.encode(response.tlvs)`;
     call `huaweiAuth`; install `PayloadCipher(result.workKey, mappedMode, IvGenerator(seed))`;
     log `implementationId` and mode only.
   - null: fall back to the existing internal `HuaweiAuthenticator` set (debug/test
     authenticators, HW-06), then the existing unsupported message.
4. `HuaweiDriver`'s Hilt constructor gains `Set<SecretAuth>` and `PairingCodeRequester`. Update
   the test constructor calls with an empty set and a fake requester.

No change to `linkRequirements`, recognition, config/sync. The 0x0104/0x0105/0x0107 flow after
auth is unchanged; it is already encrypted when a key was installed.

### 5.2 Xiaomi (`driver/xiaomi`)

In `XiaomiDriver.authenticate`, in the `verifyMode == PSK_CLOUD` branch:

1. `secretAuths.select(XIAOMI, XIAOMI_PSK_BIND)`; null → current unsupported path with the
   existing honest message (update it to say "not available in this build", not "extract a
   token from Mi Fitness").
2. `CloudBindSessionStore.get(XIAOMI)`; null → throw `CloudBindRequiredException(XIAOMI, ...)`
   so `feature/devices` can open the sign-in flow later (T-A2).
3. Build `XiaomiBindRequest` (userId from credentials or the session, appDeviceId from
   credentials, probe mapped from `XiaomiBindProbe`, account = session, OOB confirmer).
4. Build a `XiaomiChannel` adapter: `link.requestRaw(L2Frame.TYPE_PB_PLAINTEXT, request, timeoutMs)`.
5. Call `xiaomiBind`. On success persist `result.token` as `xiaomi.auth_token`, `result.userId`
   as `xiaomi.user_id`, remove `xiaomi.auth_token.unbound`, clear the cloud session, then
   immediately re-authenticate with the token (`authenticateV2` token overload; add it to
   `XiaomiAuthenticator`/`Impl`). One retry after ~1 s on watch error 4, per the Xiaomi plan.
6. `XiaomiDriver`'s Hilt constructor gains `Set<SecretAuth>`, `CloudBindSessionStore`,
   `BindConfirmRequester`.

Public additions needed for this path:
- `XiaomiBindProbe.deviceRandom` and the `Ha0` field-6 bytes fix (Xiaomi plan T-D1 public part).
- `CloudBindSession` (core:model), `CloudBindRequiredException` (core:model),
  `CloudBindSessionStore` (core:ble), `BindConfirmRequester` (core:ble),
  `XiaomiCloudEndpoints` (core:model); `DefaultBindConfirmBroker` in core:data so Hilt can
  construct the driver before the OOB UI exists.
- `authenticateV2(link, token: ByteArray)` overload.

The local ECDH bind, V1 auth and all sync code are untouched.

---

## 6. Encryption at rest and the read gate

### 6.1 Files and env vars

| Path / var | Purpose |
|---|---|
| `secret-protocol/impl/sealed/secret-protocol.tar.gz.gpg` | GPG symmetric bundle (`src/`, `test/`) |
| `secret-protocol/impl/sealed/README.md` | plaintext workflow notes; no secrets |
| `UHA_SECRET_PROTOCOL_KEY` | passphrase for GPG (machine env / password manager; never committed) |
| `UHA_SECRET_PROTOCOL_READ=1` | allow a session/agent to read the unlocked plaintext |
| `secret-protocol/impl/build/unlocked/` | Gradle build output; gitignored; removed when locked |
| `${UHA_SECRET_PROTOCOL_WORKDIR:-$HOME/.unified-health-secret-protocol}` | owner work dir outside the repo |

### 6.2 Scripts

- `scripts/secret-protocol-unlock.sh` — used by Gradle before compiling:
  - no bundle → warn, delete `build/unlocked`, exit 0 (stub-only build);
  - bundle but no key → warn, delete `build/unlocked`, exit 0 (locked build);
  - bundle + key → decrypt to a temp dir, validate tar paths (no `..`, no absolute paths),
    atomically replace `build/unlocked`; non-zero exit on wrong key/corrupt bundle.
- `scripts/secret-protocol-seal.sh` — tar `src/`+`test/` from the work dir, GPG-encrypt to the
  bundle; print only file count/size; refuse if the work dir is inside the repo.
- `scripts/secret-protocol-work.sh` — decrypt the bundle to the work dir (outside the repo),
  create empty `src/`/`test/` if no bundle, print the path; never auto-commit.
- Shared GPG invocation: `--batch --yes --pinentry-mode loopback --passphrase-fd 3
  --cipher-algo AES256`, key passed via a process-substitution fd; never on the command line,
  never echoed.

### 6.3 Gradle

`secret-protocol/impl/build.gradle.kts`:
- registers `unlockSecretProtocol` (Exec) running the unlock script; `outputs.upToDateWhen {
  false }` (small task, and lock/unlock changes must apply);
- adds `build/unlocked/src` to the main Kotlin source set and `build/unlocked/test` to the test
  source set (absent dirs are ignored);
- makes `preBuild`, KSP tasks and Kotlin compile tasks depend on it. A wrong key fails the
  build with the script's message; a missing key is a locked stub-only build.

### 6.4 Read gate

`.claude/settings.json` (tracked) registers a `PreToolUse` hook for
`Read|Edit|Write|Grep|Glob|Bash`, running `.claude/hooks/secret-protocol-guard.sh`:
- exit 0 immediately when `UHA_SECRET_PROTOCOL_READ=1`;
- deny any file/pattern/path access whose target is under
  `secret-protocol/impl/build/unlocked/`, `secret-protocol/impl/sealed/` or
  `$HOME/.unified-health-secret-protocol`; the plaintext stub and
  `secret-protocol/impl/build.gradle.kts` stay readable/editable scaffold (they contain no
  secrets);
- for Bash, deny commands that read those paths with `cat/head/tail/sed/awk/grep/rg/find/ls/
  tree/xxd/strings/open/code/git show|diff|log|blame`, while allowing build commands such as
  `./gradlew :secret-protocol:impl:testDebugUnitTest`;
- denial message names the env var to set.

Limits, stated honestly: this is a guardrail for Claude sessions, not DRM. A human with the
repo, or any process outside the hook, can read whatever is plaintext on disk. The GPG bundle
is the at-rest protection; the hook protects the unlocked build dir from accidental agent
reads. Do not commit the key or plaintext.

### 6.5 Workflow

Normal session (locked):
```
./gradlew testDebugUnitTest assembleDebug     # stub-only; no key needed
# agents see :secret-protocol:api only
```
Owner sealed session:
```
export UHA_SECRET_PROTOCOL_KEY='…'            # from the password manager
export UHA_SECRET_PROTOCOL_READ=1
scripts/secret-protocol-work.sh               # decrypt to ~/.unified-health-secret-protocol
$EDITOR ~/.unified-health-secret-protocol/src
scripts/secret-protocol-seal.sh               # re-encrypt into git
./gradlew :secret-protocol:impl:testDebugUnitTest :app:assembleDebug
```
The first time there is no bundle: `work.sh` creates an empty work tree; adding files there and
running `seal.sh` creates the bundle. `seal.sh` must not run with `src/` inside the repo.

---

## 7. Hilt and fallback

- `:secret-protocol:api` declares the set:
  ```kotlin
  @Module @InstallIn(SingletonComponent::class)
  abstract class SecretProtocolApiModule {
      @Multibinds abstract fun secretAuths(): Set<SecretAuth>
  }
  ```
  The app and both drivers depend on the api module so the declaration is in the graph.
- `:secret-protocol:impl`'s plaintext stub binds `@Binds @IntoSet StubSecretAuth` (priority 0,
  no capabilities). The encrypted bundle contributes the real implementation(s) with
  `@Binds @IntoSet` and the capability bits.
- Drivers inject `Set<@JvmSuppressWildcards SecretAuth>` and use `select(...)`. Empty or
  stub-only = no behaviour change.
- Log once per connect: `SecretAuthDiag vendor=... impl=<implementationId> mode=...` (or
  `impl=none`), no keys.

---

## 8. Tasks

Owners: **AC** = `android-coder`, **WDE** = `wearable-driver-engineer`, **OWNER** = sealed
session (env unlocked), **DS** = DeepSeek/docs. Tasks touching the same files run sequentially.

### SP-01 (AC) — core contract types
Files:
- `core/model/.../CloudBindSession.kt` (new): `userId`, `cUserId`, `serviceToken`, `security`,
  `region`, `phoneId`, `obtainedAt`; redacted `toString`.
- `core/model/.../CloudBindException.kt` (new): `CloudBindRequiredException(vendor, message)`.
- `core/model/.../XiaomiCloudEndpoints.kt` (new): hosts/paths + `healthHost(region)` +
  `isAllowedHost(host)`; no secrets.
- `core/ble/.../driver/CloudBindSessionStore.kt` (new): `@Singleton`, `ConcurrentHashMap`,
  `put/get/clear/clearAll`, no logging.
- `core/ble/.../pairing/BindConfirmRequester.kt` (new): `suspend fun confirm(BindConfirmRequest):
  Boolean`, with `BindConfirmRequest(deviceAddress, code)` in core:model.
- `core/domain/.../repository/BindConfirmBroker.kt` (new) + `core/data/.../pairing/
  DefaultBindConfirmBroker.kt` (new) + Hilt binding: StateFlow request, `submit()`, `cancel()`;
  implements both the domain broker and the driver-facing requester. The UI comes later (T-A2).
- Tests for `CloudBindSession.toString`, host allowlist, store put/get/clear, broker
  submit/cancel (no Android UI).
Commands: `JAVA_HOME=… ./gradlew :core:model:testDebugUnitTest :core:ble:testDebugUnitTest
:core:data:testDebugUnitTest`.
Acceptance: green; no secret in `toString`; no new network permission.

### SP-02 (AC) — Gradle modules + public API + stub
Files:
- `settings.gradle.kts`: include `:secret-protocol:api`, `:secret-protocol:impl`.
- `app/build.gradle.kts`: `implementation(projects.secret.protocol.impl)` and
  `implementation(projects.secret.protocol.api)`.
- `driver/huawei/build.gradle.kts`, `driver/xiaomi/build.gradle.kts`:
  `implementation(projects.secret.protocol.api)`.
- `secret-protocol/api/build.gradle.kts` (android library + hilt; `api(projects.core.ble)`,
  `api(projects.core.model)`, coroutines).
- `secret-protocol/api/src/main/kotlin/com/unified/health/secret/api/SecretAuth.kt` — the
  contract in §4.
- `secret-protocol/api/src/main/kotlin/.../SecretProtocolApiModule.kt` — `@Multibinds`.
- `secret-protocol/api/src/test/.../SecretAuthSelectionTest.kt` — priority/capability/vendor
  selection; redacted `toString`.
- `secret-protocol/impl/build.gradle.kts` (android library + hilt; api, core, coroutines,
  okhttp, serialization, bouncycastle, test deps).
- `secret-protocol/impl/src/main/kotlin/com/unified/health/secret/impl/StubSecretAuth.kt` —
  `vendors = entries`, `implementationId = "stub"`, `priority = 0`, no capabilities; Hilt
  `@Binds @IntoSet`.
- `secret-protocol/README.md` — the rule and env vars, no protocol details.
Commands: `:secret-protocol:api:testDebugUnitTest`, `:secret-protocol:impl:testDebugUnitTest`,
`:app:compileDebugKotlin`.
Acceptance: app compiles with the stub; no driver imports impl; Hilt graph resolves with the
empty/stub set.

### SP-03 (AC) — encrypt-at-rest tooling
Files: `scripts/secret-protocol-unlock.sh`, `seal.sh`, `work.sh`, `secret-protocol/impl/
sealed/README.md`; edit `secret-protocol/impl/build.gradle.kts` to add the unlock task and
source dirs.
Tests: with a temp passphrase, seal a temp work dir (outside the repo), unlock it, compare
checksums; locked build (no key) compiles the stub; wrong key fails the build with a clear
message; plaintext never appears in git-tracked paths.
Commands: `bash -n` on each script; `./gradlew :secret-protocol:impl:assembleDebug` with and
without the key; a temporary bundle test cleaned up afterwards.
Acceptance: scripts are idempotent; no key in logs; tar extraction validated.

### SP-04 (WDE) — Huawei adapter
Files:
- `driver/huawei/.../auth/SecretAuthBridge.kt` (new): `HuaweiChannel` adapter, capability
  mapping, request builder, result → `PayloadCipher`.
- `HuaweiSession.kt`: sealed path before internal authenticators; log line.
- `HuaweiDriver.kt`: inject `Set<SecretAuth>`, `PairingCodeRequester`; pass through.
- `HuaweiDriverTest.kt` (+ any constructor call sites): update; add a fake `SecretAuth` test
  that returns a key and asserts the cipher is installed / the sealed impl is preferred over a
  debug authenticator; add a no-sealed-auth fallback test.
Commands: `:driver:huawei:testDebugUnitTest :driver:huawei:lintDebug`.
Acceptance: green; no keys in logs; existing authVersion-0 tests unchanged.

### SP-05 (WDE) — Xiaomi adapter
Files:
- `driver/xiaomi/.../auth/XiaomiSecretBridge.kt` (new): `XiaomiChannel` adapter, probe mapping.
- `XiaomiDriver.kt`: inject `Set<SecretAuth>`, `CloudBindSessionStore`, `BindConfirmRequester`;
  PSK branch per §5.2; clear cloud session after bind; update the unsupported message.
- `XiaomiAuthenticator.kt`/`Impl`: `authenticateV2(link, token)` overload (existing method
  delegates).
- `proto/P90.kt`/`BindMessages.kt`: `Ha0.deviceRandom` field 6 bytes (decode/encode);
  `XiaomiBindProbe.deviceRandom`.
- Tests: `Ha0` vector; probe mapping; fake sealed auth returns a token → persisted, marker
  removed, immediate auth called, session cleared; no session → `CloudBindRequiredException`;
  no sealed impl → unsupported message; existing local-bind tests unchanged.
Commands: `:driver:xiaomi:testDebugUnitTest :driver:xiaomi:lintDebug`.
Acceptance: green; no Mi Fitness/log-extraction text remains in the PSK branch.

### SP-06 (OWNER, unlocked) — sealed implementation
Inputs (distilled by DS in the unlocked session): Huawei plan §2.2/§7 HW-07/HW-08 and Xiaomi
plan §3.3-§3.5/T-D2/T-D3. Implement:
- Huawei HiChain3: 0x0133 mode 4, 0x012C PIN via `PairingCodeRequester`, 0x0128 modes 1/2 via
  `HuaweiChannel`, local group persistence (`CredentialReader/Writer`), 32-byte session key,
  GCM. Clean-room only; no `.so`, no CAK.
- Xiaomi PSK: cloud `bind/hello`/`ecdh`/`bind` signed with the user's `ssecurity`/service token,
  `f=18`/`f=19`/`f=25` via `XiaomiChannel`, OOB via `BindConfirmRequester`, token returned.
- Unit tests with fake channels + protocol vectors; no real watch.
- Fill `secret-protocol-seal.sh` bundle; never commit plaintext or keys.
Acceptance: sealed tests green; `:app:assembleRelease` with the bundle; the stub-only build
still behaves as before.

### SP-07 (DS) — docs/decision
- This plan; D-1227 draft; update HUAWEI plan HW-08/HW-09 and XIAOMI plan T-D2/T-D3 to point
  at SP-06; add the secret-protocol rule to `CLAUDE.md` and the two agent files; register the
  hook.
- No secrets in docs; cite class/method lines only.

---

## 8.1 Status 2026-11-29 — scaffold landed, what still needs code

### Landed (public boundary)

- `:secret-protocol:api`: `SecretAuth`, `SecretAuthCapability`, `select`, `HuaweiChannel`,
  `HuaweiAuthRequest`/`HuaweiAuthResult`, `XiaomiChannel`, `XiaomiProbeData`,
  `XiaomiBindRequest`/`XiaomiBindResult`, `UnsupportedSecretAuthException`, and the
  `SecretProtocolApiModule` `@Multibinds Set<SecretAuth>`.
- `:secret-protocol:impl`: plaintext `StubSecretAuth` (priority 0, zero capabilities) plus its
  Hilt `@Binds @IntoSet`; the module is included in `settings.gradle.kts` and `:app`.
- Core contracts: `CloudBindSession`, `CloudBindSessionStore`, `BindConfirmRequest`,
  `BindConfirmRequester`, `BindConfirmBroker`, `DefaultBindConfirmBroker`,
  `CloudBindRequiredException`, `XiaomiCloudEndpoints`.
- Read gate: `.claude/settings.json` + `.claude/hooks/secret-protocol-guard.sh`, the CLAUDE.md
  rule and the three agent-file rules. The guard is directory-boundary aware: it protects
  `impl/build/` and `impl/sealed/`, not `impl/build.gradle.kts` or the plaintext stub.
- **SP-03 landed:** `scripts/secret-protocol-{lib,unlock,seal,work}.sh` (GPG AES-256, fd-3
  passphrase, tar-entry validation, atomic replace, locked/unlocked/no-key states) and the
  configuration-cache-compatible `unlockSecretProtocol` Gradle task; round-trip, wrong-key,
  locked/unlocked and config-cache reuse verified.
- **SP-04 landed:** Huawei `SecretAuthBridge` (capability map, `TransportHuaweiChannel`,
  `HuaweiAuthRequest` builder, `HuaweiAuthResult`→`PayloadCipher`) wired into `HuaweiSession`;
  76 tests, lint clean, Hilt release graph compiles.
- **SP-05 landed:** Xiaomi `XiaomiSecretBridge`, `Ha0` field 6 `deviceRandom`, `authenticateV2`
  token overload and the PSK branch (session store, `CloudBindRequiredException`, persist,
  immediate re-auth); 279 tests, lint clean, PSK happy path covered, Hilt release graph compiles.
- **Verified 2026-11-29:** 27 scaffold tests pass — `core:model` 8, `core:ble` 4, `core:data` 4,
  `:secret-protocol:api` 7, `:secret-protocol:impl` 4 — plus the SP-04/SP-05 suites;
  `:app:compileDebugKotlin`, `assembleDebug` and `assembleRelease` are green. Release artifact:
  `app/build/outputs/apk/release/app-release-unsigned.apk` (6.6 MB). Type-safe accessors are
  `projects.secretProtocol.api` / `projects.secretProtocol.impl` (Gradle camel-cases
  `:secret-protocol`).

### Missing implementation — public side (other AI; only `secret-protocol/api` is visible)

> SP-03/SP-04/SP-05 landed 2026-11-29; see "Landed" above. What remains outside the sealed core:

1. **Xiaomi public flow** (from the Xiaomi plan, needed before a user can reach the PSK branch) —
   `CredentialRequirement.required = false` + repository required-only connect, the
   `feature/devices` sign-in/OOB UI, the Passport account repository/client, QR parsing and E2E.
2. **Huawei public flow** (from the Huawei plan) — HW-01 auth diagnostic, HW-02 per-mode
   messages, HW-03 PIN 4–6 digits (`PairingCodeRequest.minLength` + dialog + strings), HW-04
   empty-CAK debug probe, HW-05 fake watch per mode, HW-06 debug test authenticators, HW-11
   diagnostic UI, HW-12 E2E, HW-13 docs. HW-03 is a dependency of the sealed PIN prompt.
3. **Docs** — HW-07 HiChain3 clean-room spec (the sealed core consumes it), the Xiaomi protocol
   doc corrections (T-D4), and insertion of D-1225/D-1226/D-1227 once reviewed.

### Missing implementation — sealed side (owner/unlocked session only)

1. **SP-06a Huawei HiChain3** — 0x0133 mode 4, 0x012C PIN via `PairingCodeRequester`, 0x0128
   modes 1/2 via `HuaweiChannel`, ISO/IEC 11770-3 PAKE + HKDF/HMAC/AES-GCM, local group blob via
   `CredentialReader/Writer`, 32-byte work key and GCM, fake-channel unit vectors.
2. **SP-06b Huawei HiChain profile B (authType 1/3)** — only after HiChain3 and Gate A.
3. **SP-06c Xiaomi PSK/cloud bind** — `bind/hello` → `f=18` → `bind/ecdh` → `f=19` (HMAC/OOB) →
   `bind/bind` → `f=25` through `XiaomiChannel`, using `CloudBindSession` (serviceToken,
   security, region, phoneId); return the 16-byte token; fake-channel tests. No Mi Fitness
   signing key, package spoofing or token extraction.
4. **SP-06d the encrypted bundle and the owner key** — created by `seal.sh`; never committed as
   plaintext.

### Missing verification / gates

- Locked and unlocked builds, seal/unlock round-trip, driver-adapter tests (public AI).
- Huawei Gate 0/A/B and Xiaomi C0–C4 on real watches (owner).
- E2E fake-channel flows.

### What other AI is allowed to know

Other agents see `:secret-protocol:api`, the driver adapters, the public plans and the tests.
They do not see or need to know how the sealed core connects: the API exposes only the outcome
contract (an opaque channel exchange plus the resulting work key/token). They must not read
`impl/build/unlocked/`, `impl/sealed/` or the work dir; the hook enforces it.

---

## 9. How this changes the two existing plans

### Huawei (`HUAWEI_HONOR_CLEAN_PATH_PLAN.md`)
- HW-01..HW-06 (diagnostic, per-mode messages, PIN UI, debug probe, fake watch, debug
  authenticators) stay public and unchanged.
- HW-07 (clean-room spec) stays a `docs/` deliverable.
- HW-08 (HiChain3 authenticator) and HW-09 (HiChain profile B) move into the sealed core
  (SP-06); the sealed core is not a `driver/huawei` file.
- HW-10 real-watch gates unchanged; when the sealed core is enabled, the diagnostic line adds
  `impl=<implementationId>`.
- The clean-path matrix is unchanged; sealing does not make CAK/HiChainLite clean.

### Xiaomi (`XIAOMI_SMART_BAND_10_INAPP_BIND_PLAN.md`)
- T-A1..T-A4 (public contracts, QR/UI, session store/OOB broker, Passport login) stay public.
- T-D1's public part (`Ha0` field 6, `XiaomiBindProbe.deviceRandom`) stays in `driver/xiaomi`.
- T-D1's bind message codecs (`Jb0`/`Eb0`/`Ya0`/`Bb0`/`Hb0`), T-D2 (cloud signer/API) and
  T-D3 (PSK binder) move into the sealed core (SP-06). The public driver keeps the probe,
  local ECDH bind, V2/V1 auth and sync.
- The `f=18`/`f=19`/`f=25` BLE exchanges are driven by the sealed core through the
  `XiaomiChannel`; the driver only provides the raw L2 type-100 exchange.
- C0/C1/C2 gates are still owner-run; they now exercise the sealed core.

---

## 10. Verification

1. Locked build (no key): `JAVA_HOME=… ./gradlew :secret-protocol:api:testDebugUnitTest
   :secret-protocol:impl:testDebugUnitTest :driver:huawei:testDebugUnitTest
   :driver:xiaomi:testDebugUnitTest :app:compileDebugKotlin` green; stub-only.
2. Scripts: seal/unlock round-trip in a temp work dir; wrong key fails; no plaintext in git.
3. Unlocked build (owner): the same commands plus `:app:assembleRelease`; sealed tests green.
4. E2E (when SP-06 exists): fake-channel tests and the existing fake-watch flows; no real
   watch in unit tests.
5. Real-watch gates: Huawei Gate A/0 and Xiaomi C0-C4 per their plans; owner runs them with
   the sealed build and reports only non-secret diagnostics.

---

## 11. Risks and open questions

- **Sealed core correctness.** Moving auth/bind into a black box makes public review harder.
  Mitigation: the API contract is public, the sealed core has its own unit vectors, and logs
  expose stage/outcome (not keys). The owner reviews sealed diffs in the unlocked session.
- **Key management.** Losing `UHA_SECRET_PROTOCOL_KEY` loses the source; storing it in
  `.zshrc` leaks it to every process. Prefer a password manager/`op run`/`direnv` in the
  owner's dedicated terminal. CI needs a secret store, not the repo.
- **Hook is not a sandbox.** A determined process can read `build/unlocked`. The GPG bundle is
  the real at-rest protection; the hook is for accidental agent access.
- **Hilt/KSP ordering.** The unlock task must run before KSP/compile; SP-03 verifies with both
  locked and unlocked builds.
- **API stability.** The API is public; changing it requires updating drivers and the sealed
  bundle together. Keep it minimal; add capabilities rather than methods.
- **Vendor-secret temptation.** The sealed bundle must not become a place for CAK/keys. The
  plan's §2 is a hard rule; a sealed diff containing (c) material must be rejected.
- **Huawei PIN UI dependency.** The sealed core prompts via `PairingCodeRequester`; HW-03's
  4–6 digit `minLength` must land before the real-watch gate. Until then, use 6 digits.
- **Xiaomi OOB UI dependency.** `BindConfirmRequester` is wired now; the dialog is T-A2. Until
  it exists, the sealed core's OOB path waits/times out; do not run the real-band gate before
  the UI is in place.

---

## 12. D-1227 draft (Vietnamese; insert after D-1225/D-1226)

```
- **D-1227** · 2026-11-29 · `secret-protocol/`, `driver/huawei`, `driver/xiaomi` — tách auth/bind
  Huawei/Xiaomi vào module kín, API mở, source mã hoá at-rest — **Tạm** (chờ sealed core + gate
  đồng hồ thật)

  **Bối cảnh**: hai plan HUAWEI_HONOR_CLEAN_PATH_PLAN và XIAOMI_SMART_BAND_10_INAPP_BIND_PLAN bị
  kẹt ở việc replicate 1-1 auth/bind của app hãng. Owner chốt 2026-11-29: protocol/message flow
  public cho Claude làm; chỉ phần key setup/auth-bind core đóng gói riêng, bên ngoài chỉ dùng API,
  không đọc source; source mã hoá at-rest, mở bằng env.

  **Quyết định**:
  1. Tạo `:secret-protocol:api` (public: `SecretAuth`, `HuaweiChannel`/`XiaomiChannel`,
     request/result) và `:secret-protocol:impl` (sealed: HiChain3 + Xiaomi PSK/cloud bind).
     Driver public giữ transport/codec/sync/local bind/V2 auth/Passport login/UI.
  2. Sealed core chạy trọn auth/bind core qua channel hẹp; driver chỉ gọi 1 hàm, nhận
     work key/token. Không expose device_key/session-key derivation ra public.
  3. Source sealed lưu dạng `secret-protocol.tar.gz.gpg` (GPG AES-256); build cần
     `UHA_SECRET_PROTOCOL_KEY`; đọc cần `UHA_SECRET_PROTOCOL_READ=1`; hook PreToolUse chặn đọc
     `secret-protocol/impl/`. API và stub plaintext; không có bundle/key thì stub-only, hành vi
     hiện tại không đổi.
  4. Không đưa (c) vào bundle: không CAK/white-box, không signing key, không `.so`, không token
     extract/HCI/root. Nếu một bước cần (c) thì dừng, báo blocked.
  5. Sealed core do owner/main session (env mở) implement, không giao Sonnet agent thường; test
     bằng fake channel + vector, không cần đồng hồ thật; gate thật vẫn theo hai plan cũ.

  **Verify**: build locked (stub) và unlocked (bundle) xanh; script seal/unlock round-trip;
  driver adapter tests; C0+C2 Xiaomi và Gate A Huawei chạy trên thiết bị thật sau khi sealed core
  xong. Không commit key/plaintext.
```
