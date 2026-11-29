# Xiaomi Smart Band 10 — in-app cloud bind: implementation plan

Owner goal (2026-11-29): a Xiaomi Smart Band 10 (MiWear V2, protocol 3.0.65, MAC
`74:FB:17:05:30:DC`, real band answers `ha0.verifyMode = 1`) must pair and sync with Unified
Health **without Mi Fitness, without root, and without any Bluetooth/HCI capture or log
extraction**. End users must be able to do it themselves: open Unified Health, pick or QR-scan the
band, sign in to their own Xiaomi account when asked, and the app binds the band. After the bind
everything stays local BLE (re-auth with the 16-byte token, no cloud).

Out of scope: importing a token from Mi Fitness, HCI capture, root, impersonating Mi Fitness,
embedding any vendor secret.

Audience: `wearable-driver-engineer` (driver/xiaomi), `android-coder` (core/*, feature/*, app/).
**The engineers cannot read `docs/`** — every protocol byte/field/URL they need is carried in this
file. Citations are for the coordinator/DeepSeek to re-verify; tags: **[V]** verified from the
Mi Fitness 3.46.1 decompile or the already-verified protocol doc, **[I]** inferred, **[Ext]**
external third-party evidence, **[Gate]** must be settled on the real band/cloud.

> **Re-scope 2026-11-29 (D-1227 draft):** T-D2, T-D3 and T-D1's bind message codecs
> (`Jb0`/`Eb0`/`Ya0`/`Bb0`/`Hb0`) now live in the sealed `:secret-protocol` module. T-A1..T-A4,
> the `Ha0` field-6 / `XiaomiBindProbe.deviceRandom` public fix, and all sync/local-bind work stay
> as written. See `docs/plans/SECRET_PROTOCOL_MODULE_PLAN.md`.

---

## 0. Non-negotiables

1. **No vendor secret is extracted or embedded.** No Mi Fitness signing key, no `com.mi.health`
   package spoofing, no `auth_key=rwelJuWBFJxmbMKD`, no `U0WrPzABDoIaIaxn`, no white-box keys, no
   attestation bypass. If a step turns out to need any of these, stop that branch and report it
   (see §4).
2. **After the bind, no cloud.** Re-auth uses only the 16-byte token and the local BLE handshake.
   The app must work in airplane mode (BLE on) once the band is bound.
3. **No health data leaves the phone.** The only network calls are the Xiaomi account sign-in and
   the three bind calls. Nothing else may be added.
4. **Secrets never logged and never persisted unnecessarily.** Password/passToken/ssecurity/
   serviceToken/cUserId stay in memory for the sign-in+bind window; the device token is stored only
   in the existing Android-Keystore-backed credential store.
5. **Do not guess protocol numbers.** Every number in this plan cites its source. If something is
   marked [I]/[Gate], implement it behind a clear log/error and let the real-band test settle it.

Gradle/JDK: `export JAVA_HOME=/opt/homebrew/opt/openjdk@21` for every command.

---

## 1. Verdict and gates

**Verdict: technically feasible without any vendor secret, with one real server-side gate.**
The MiWear PSK/cloud bind is a standard cloud-assisted ECDH + OOB bind; the only Xiaomi-cloud
credential needed is a Xiaomi Passport **service token for SID `miothealth`** plus its `security`
(`ssecurity`) signing key. Both are obtained by logging in with the user's own Xiaomi account —
the same login Mi Fitness performs through the bundled Passport SDK. The old D-1193 sentence
"a third-party app cannot obtain it" was an inference, not a demonstrated secret requirement; see
§2. The open question is **server policy**, not cryptography: will Xiaomi issue a `miothealth`
service token to a package that is not `com.mi.health`, and will it accept a non-Mi-Fitness client
for the bind APIs?

Run these gates in order; each has a distinct failure branch:

| Gate | What it proves | How to test | If it fails |
|---|---|---|---|
| **C0 — account token** | Xiaomi issues `serviceToken` + `ssecurity` for `miothealth` to our package | Debug-only "Xiaomi account self-test" (§7 T-A6): native password login + STS, no band | Try the in-app WebView sign-in fallback (§3.3.5). If that also gets 401/no token: **hard stop** — report "Xiaomi does not authorize this app to bind"; do not spoof Mi Fitness |
| **C1 — cloud hello** | `bind/hello` accepts our device JSON and returns `bind_index`/`bind_did`/`pub_s`/`random_s`/`sign_s` | Real band + signed-in account + connect | Check `region_tag`/host, `phone_id`, `random_d`, `model`/`sn`/`did`; capture the decrypted `code`/`msg` |
| **C2 — watch accepts server signature** | The band accepts the cloud `pub_s/sign_s/random_s` (`f=18`) | Real band; `f=18` reply `eb0` vs error 7 | If error 7: try exact Mi Fitness hello fields; if still 7, the firmware may pin Xiaomi's server identity — cloud bind not viable as-is; local emulation experiment (§5) becomes the only no-account route |
| **C3 — OOB + cloud bind** | `f=19` HMAC accepted, `bind/bind` success, `f=25` accepted | Real band | Debug `device_key`/`oob` formatting/HMAC inputs; `bind/bind` failure may be policy |
| **C4 — re-auth offline** | Token persisted; airplane-mode reconnect authenticates and syncs | Real band, after C3 | Token persistence/`unbound` marker bug; check `authenticateV2` |

**Hard blocker to state plainly:** if C0 fails even after the WebView fallback, the remaining path
requires Mi Fitness's identity/authorization, i.e. something we are not allowed to extract or
impersonate. That branch must stop, not be worked around.

---

## 2. What D-1193 meant, and what is actually true

D-1193 (2026-11-12) said: *"Cloud self-bind = blocker: the bind API uses a Xiaomi Passport service
token for SID `miothealth` + `security` + signature/RC4. This token is tied to the
authenticator/package/signature of Mi Fitness; a third-party app cannot obtain it without Xiaomi
authorization or Mi Fitness's signing key."*

Break it down:

- **True [V]:** the health/bind APIs are authenticated by a Passport service token for
  `miothealth` plus `ssecurity`, and every request is signed/RC4-encrypted (`CloudInterceptor`,
  `x24`). The bind endpoint set is exactly the one in §3.4.
- **True [V]:** Mi Fitness obtains that token through its own Android account authenticator
  (`OwnAppXiaomiAccountAuthenticatorService`) and the bundled Passport SDK
  (`LoginComponent.initAccount` calls `AccountManager.init("miothealth")`;
  `MiAccountInternalManager.getServiceToken` calls
  `XiaomiAccountManager.getServiceToken(account, "miothealth", null)`).
- **Not demonstrated [I]:** that the server cryptographically binds the token to Mi Fitness's
  **APK signing key**. The login and STS requests we read send no APK signature. The only
  package-related parameter is `appName`, sent in the **passToken** branch of the SDK's
  `getAuthToken` (`OwnAppXiaomiAccountAuthenticator.getAuthTokenBundle`, value =
  `KEY_ANDROID_PACKAGE_NAME`, default = the calling package); the server can answer code
  **22009** (`RESULT_CODE_APP_NAME_FORBIDDEN`, `PackageNameDeniedException`). That is a
  server-side package allowlist check, not a secret we could extract. The initial password login
  (`loginByPassword`) does **not** send `appName`, and the STS exchange
  (`getServiceTokenByStsUrl`) sends only `clientSign` + `_userIdNeedEncrypt`.
- **External counter-evidence [Ext]:** a third-party Python project logs in to `sid=miothealth`
  (QR and passToken flows), follows `location` to the STS endpoint and obtains a `serviceToken`;
  its notes say the token is normally valid ~30 days. This is not proof for our package, but it
  disproves "only Mi Fitness's signing key can obtain it".
- **Real risk [Ext]:** a 2025-era report for a different Xiaomi SID shows `serviceLoginAuth2`
  returning `code=0` with `ssecurity`/`nonce`/`location` but no `passToken`/`userId`, and STS
  returning 401 ("half-login", browser-session trust). The SID there was not `miothealth`, so it
  is not conclusive, but it is why this plan has a WebView fallback.

**Conclusion:** the blocker as originally written is not a cryptographic/vendor-secret blocker.
It is a **server authorization + risk-control gate** (C0). The plan tests it first, with the
user's own account, and stops honestly if denied.

---

## 3. End-to-end flow (what Mi Fitness does, and what we will do)

### 3.1 Band identification / QR

The band's QR is
`https://region.hlth.io.mi.com/abroad_download?redir=23039&name=Xiaomi%20Smart%20Band%2010&mac=74FB170530DC`.
Mi Fitness handles `LINK_ABROAD = https://region.hlth.io.mi.com/abroad_download`
(`BindDeviceLinkHandler`), reads `redir` (product id), `name`, `mac`; it carries **no key/token**
[V]. Our app currently classifies this URL as Zepp because `QrPairingParser.ZeppParser` accepts any
`mac=` key. Fix in T-A1/T-A2 (§9).

### 3.2 Bind probe (`getBindInfo`, `s7r e=1 f=17`) — and a corrected `ha0` layout

Current driver already implements this. Keep it, fix the response decode:

Request (plaintext L2 type 100, channel 1/opCode 1):
```
s7r { 1: 1, 2: 17, 3: p90 { 11: sb0 {
  1: bool false            // dynamicCode; Mi Fitness passes false
  2: bytes MD5(userId)     // 16-byte MD5 of the identity hint
} } }
```
[V] `WearBinderV2.h()` (`:49` sets `f=17`, `sb0Var.c = this.e`, `sb0Var.d =
MD5Util.MD5ForBytes(this.mUserId)`; `BluetoothDeviceBinder.java:227` constructs
`new WearBinderV2("", false, ...)` so `dynamicCode = false`).

Response `p90` field 12 = `ha0`:
| ha0 field | wire type | meaning |
|---:|---|---|
| 1 | varint | `verifyMode`: 1 = PSK/cloud, 2 = local ECDH |
| 2 | string | SN |
| 3 | string | MAC |
| 4 | string | model |
| 5 | varint | `oobMode`: 0/1/2/3 |
| **6** | **bytes** | **`deviceRandom`** (usually 16 bytes) — **not** a reserved varint |
| 7 | string | DID |

**Correction [V]:** `defpackage/ha0.java` parses tag 50 (`field 6`, length-delimited) as
`this.h = o34Var.l()` and writes it back with `CodedOutputByteBufferNano.O(6, this.h)`; only tags
8/18/26/34/40/50/58 are handled, so field 6 is bytes. The old protocol doc's "field 6 = reserved
enum" is wrong. `ha0.h` is exactly what `WearBinderV2` passes to `BindHelloInfo.random_d`
(`:104-113` → `x(..., ha0VarP.h, ...)`).

Error handling: `p90.field3 == 1` means "device already bound" (message: unbind in Mi Fitness or
factory-reset the band; there is no bypass). `s7r.field100` is a transport error. Existing
`probeBindMode` already maps code 1 to an actionable `AuthenticationException`; keep that.

`XiaomiBindProbe` must gain `deviceRandom: ByteArray?` (and keep `serialNumber`, `mac`, `model`,
`did`, `oobMode`). `Ha0` must decode field 6 as bytes and encode it as bytes; rename/deprecate
`reserved`.

### 3.3 Account sign-in — how Mi Fitness gets its session, and how we will

#### 3.3.1 What Mi Fitness does [V]

- `LoginComponent.initAccount` → `AccountManager.init("miothealth")`
  (`LoginComponent.java:193`, `MIOT_SID = "miothealth"` at `:52`).
- The bundle is the Xiaomi Passport SDK. Own-app (non-MIUI) login is the SDK's account UI
  (`com.xiaomi.passport.ui.*`), backed by `XMPassport.loginByPassword`.
- Service token: `MiAccountInternalManager.getServiceToken(sid, refresh)` →
  `XiaomiAccountManager.getServiceToken(account, sid, null)` (`:153-157`). The own-app
  authenticator translates that into `loginByPassToken(userId, passToken, packageName,
  serviceId=sid)` (`OwnAppXiaomiAccountAuthenticator.getAuthTokenBundle`), which calls the
  Passport STS exchange.
- Health API requests then sign with `security = ssecurity` (`CloudInterceptor` →
  `TokenManager.getServiceToken` → `MiAccessToken.security`) and send cookies
  `cUserId=<...>; serviceToken=<...>; locale=<...>` (`VerifyToken.cookieHeader`,
  `CookieSingleModule.provideRegionCookie` uses keys `cUserId` and `serviceToken`;
  `ParameterInterceptor` appends `locale`).
- Region: health requests go to `<region>.hlth.io.mi.com` for non-`cn` regions, otherwise
  `hlth.io.mi.com`, with header `region_tag: <region>` (`RegionUrlSwitcherImpl.processRequest`,
  `:32-100`; `RegionSelectPreference.getCurrentRegion()` lowercases the country code). Passport
  login itself stays on `account.xiaomi.com` (the SDK's own HTTP stack is not region-rewritten).

#### 3.3.2 Recommended product choice: native first, WebView fallback

- **Primary: native username/password in a Compose dialog.** It gives a clean UX, handles
  captcha and notification-based 2FA, and is the same HTTP flow the Passport SDK performs. It
  sends no vendor secret.
- **Fallback: in-app WebView sign-in** (not Chrome Custom Tabs), because only the WebView's
  `CookieManager` lets us read the login cookies. The WebView is used only if the native flow
  returns package-denied (22009), a half-login (`code=0` without `passToken`/`userId`), or STS
  401/no `serviceToken`.
- **Where `ssecurity` comes from in WebView mode:** not from JavaScript (the SDK's web page asks
  the native app for cookies; `PassportJsbMethodRequestAndSetLoginCookies` fetches service-token
  cookies through the account manager, it does not expose `ssecurity`). After the WebView login we
  read `passToken`/`userId`/`deviceId`/`cUserId` from `CookieManager` and run the **native
  passToken → `serviceLogin` → STS** exchange to obtain `ssecurity` + `location` + `serviceToken`.
  If `passToken` is not readable, the fallback cannot work; report that honestly.

#### 3.3.3 Passport HTTP — exact native flow

All endpoints are `https://account.xiaomi.com`; responses are JSON optionally prefixed with
`&&&START&&&` (strip it). HTTP client: OkHttp, 20 s timeouts, HTTPS only, no body logging.

**Step A — meta login data** (server-issued `_sign`/`qs`/`callback`; no client secret):
```
GET https://account.xiaomi.com/pass/serviceLogin
    ?sid=miothealth&_json=true&_locale=<lang>_<COUNTRY>       // e.g. vi_VN
Cookie: deviceId=<stable device id>
```
- `deviceId` is a stable local id; use a persisted `an_<32 hex>` [I, Ext]. The SDK hashes its
  own device id; the server only needs it to be stable across login and STS.
- **Do not send `fidNonce`.** The SDK's optional anti-fraud cookie is generated by
  `FidSigningUtil.FidSignerHolder`, whose default `FidSignerImplDefault.canSign()` returns
  `false`; Mi Fitness never calls `setFidSigner` (grep across the app), so Mi Fitness's own login
  sends no `fidNonce`/`fidNonceSign` either [V]. If Xiaomi ever requires it, that is an
  attestation-class gate — stop, do not bypass.
- Fresh session expected response: code **70016** with `_sign`, `qs`, `callback`, optional
  `captchaUrl` ("null" string means none) — this is the SDK's `getMetaLoginData` path
  (`XMPassport.loginByPassToken` with empty user/passToken, caught as `InvalidCredentialException`
  with meta).
- If it returns code 0 (an existing session cookie), proceed to the passToken flow below.

**Step B — password login:**
```
POST https://account.xiaomi.com/pass/serviceLoginAuth2
Content-Type: application/x-www-form-urlencoded
Cookie: deviceId=<same>; [ick=<captcha ick>]
Form: user=<account>&hash=<UPPERCASE_HEX_MD5(password)>&sid=miothealth&_json=true
      &_sign=<meta._sign>&qs=<meta.qs>&callback=<meta.callback>&_locale=<lang>_<COUNTRY>
      [&captCode=<captcha text>][&cc=<phone country code>]
```
- Password hash is exactly `MD5(password UTF-8)` uppercase, no salt [V]
  (`XMPassport.loginByPassword` → `CloudCoder.getMd5DigestUpperCase`; Mi Fitness installs no
  `PasswordEncryptor` — grep shows no `setPassWordEncryptor` call).
- `User-Agent`: Passport's own-app format is
  `Android-<release>; APP/<package> APPV/<versionCode> MK/<b64(model)> SDKV/<sdk>` [V]
  `XMPassportUserAgent.UserAgentBuilder`; send our own package/version (do **not** claim
  `com.mi.health`). This is the only place the server can see our package in the password flow.
- Response parse, in this order:
  - `code == 0`: body/headers give `userId`, `passToken`, `cUserId`, `ssecurity`, `psecurity`,
    `nonce`, `location`, `securityStatus`, `pwd`, `child`; headers `userId`, `passToken`,
    `cUserId`, `re-pass-token`, `Extension-Pragma` (JSON fallback for `ssecurity`/`nonce`).
  - `securityStatus != 0` + `notificationUrl`: **2FA required** — open the URL in the external
    browser (one-time approval link; typically approved on a trusted device/browser), wait for the
    user, then retry Step B once with the same credentials. If it still asks, offer WebView.
  - `87001` / `20031`: captcha. `captchaUrl` (+ `ick` cookie from the response) → fetch the image
    with `Cookie: ick=<ick>`, show it, retry Step B with `captCode` + `ick`.
  - `70002`: wrong password. `20003`: unknown account. `22009`: package/app denied → WebView
    fallback. `81003`: SMS/email verification code → WebView fallback (native SMS step2 is out of
    scope). `70016` with new meta: re-sign and retry once (wrong credential / no-password
    account); if it repeats, show the message and offer WebView.
  - `code == 0` but no `passToken`/`userId`: half-login → WebView fallback (do not loop).
- Do not log the password, hash, passToken, ssecurity, cUserId, serviceToken or the form body.

**Step C — STS exchange** (`XMPassport.getServiceTokenByStsUrl`, `:735-761`):
```
GET <location>                         // resolve relative against https://account.xiaomi.com
    ?[&]clientSign=<Base64(SHA1("nonce=<nonce>&<ssecurity>"))>&_userIdNeedEncrypt=true
Cookie: deviceId=<same>; passToken=<...>; userId=<...>; cUserId=<...>
```
- `nonce` and `ssecurity` are the values from Step B; `clientSign` is the SDK's
  `Coder.generateSignature(null, null, {nonce}, ssecurity)` =
  `Base64(SHA1("nonce=" + nonce + "&" + ssecurity))` [V] `Coder.java:36-63`.
- Response: 200 with `Set-Cookie: miothealth_serviceToken=<...>` (or `serviceToken=<...>`),
  `cUserId=<...>`; optional `miothealth_slh`, `miothealth_ph`. Body may be empty. If the token
  cookie is missing or the status is 401, this is the C0 failure → WebView fallback.
- The API cookie header is `cUserId=<cUserId>; serviceToken=<serviceToken>; locale=<locale>`
  [V] (`CookieSingleModule`, `VerifyToken`).

**Step D — passToken login (used by the WebView completion):**
```
GET https://account.xiaomi.com/pass/serviceLogin?_json=true&sid=miothealth&_locale=<...>
Cookie: passToken=<...>; userId=<...>; deviceId=<...>; cUserId=<...>
```
Response code 0 with `ssecurity`, `nonce`, `location`, `cUserId`; then Step C. A `70016` here
means the passToken is invalid/expired.

**Session object (in memory only):**
`userId`, `cUserId`, `serviceToken`, `security` (= `ssecurity`), `region`, `phoneId`
(stable non-secret), `obtainedAt`.

#### 3.3.4 Region

- The bind host is `hlth.io.mi.com` for `region == "cn"`, else
  `<region>.hlth.io.mi.com` (e.g. `vn.hlth.io.mi.com`), with header `region_tag: <region>`
  (lowercase) [V] `RegionUrlSwitcherImpl`.
- Ask the user for their Xiaomi region in the sign-in dialog, defaulting to
  `Locale.getDefault().country.lowercase()` (e.g. `vn`), with a hint "cn = mainland China,
  otherwise your country code". Do **not** call Mi Fitness's `user_region_by_ip` endpoint: it
  requires the embedded `auth_key=rwelJuWBFJxmbMKD` constant, which we must not copy (§4).
- If `bind/hello` fails with a DNS/HTTP/region-looking error, retry once against
  `hlth.io.mi.com`; if both fail, surface the decrypted `code`/`msg`.

#### 3.3.5 WebView fallback (when native C0 fails)

- Load
  `https://account.xiaomi.com/pass/serviceLogin?sid=miothealth&_json=true&callback=https%3A%2F%2Fsts-hlth.io.mi.com%2Fhealthapp%2Fsts&_locale=<locale>`
  in an in-app `WebView` (JavaScript + DOM storage on; no `addJavascriptInterface`, no file/content
  access).
- Intercept top-level navigation to `https://sts-hlth.io.mi.com/healthapp/sts` (or any
  `*.hlth.io.mi.com` callback): stop, read cookies via
  `CookieManager.getCookie("https://account.xiaomi.com")` and
  `CookieManager.getCookie("https://sts-hlth.io.mi.com")`.
- Pass the cookie map to the repository's `completeWebSignIn`. It runs Step D + Step C. If
  `passToken` is absent, fail with a clear message (WebView cookie access or Xiaomi flow changed).
- Never log the URL query or cookie values.

### 3.4 Cloud bind API — exact calls and crypto

Base: `https://<healthHost>/healthapp/`. All three APIs are `@Secret(pathPrefix="healthapp/",
encryptResponse=true, filterSignatureKeys={"data"}, loginPolicy=required)` [V]
`DeviceBindService.java:24-25,53-95`. They are called **plaintext L2 type 100** on the BLE side
between the cloud calls; the cloud calls themselves are HTTPS.

**Request signing (`CloudInterceptor` + `x24` + `c24` + `g6j`) [V]:**
```
nonce      = Base64( 8 random bytes || int32_big_endian((now + timeDiff)/60000) )
keyString  = Base64( SHA-256( Base64Decode(security) || Base64Decode(nonce) ) )
keyBytes   = Base64Decode(keyString)            // == SHA-256(...), 32 bytes
# POST canonical:
canonical  = "POST" & path & "k=v" sorted & keyString
rc4HashRaw = Base64( SHA1( canonical ) )
tree       = params + {"rc4_hash__": rc4HashRaw}, keys sorted
rc4        = RC4(keyBytes), fresh state, discard first 1024 keystream bytes
enc[k]     = Base64( rc4.crypt( UTF8(tree[k]) ) )      // one sequential RC4 state
signature  = Base64( SHA1( "POST" & path & "k=v" of enc sorted & keyString ) )
form       = locale=<locale>? & data=<enc.data> & rc4_hash__=<enc.rc4_hash__>
             & signature=<signature> & _nonce=<nonce>
# HTTP:
Cookie: cUserId=<...>; serviceToken=<...>; locale=<locale>
region_tag: <region>                            // lowercase; e.g. vn
User-Agent: Android-<release>-<our versionName>-<brand>-<model>-<md5(deviceId)>-<md5(userId)>
# Response (successful, logged-in): body = Base64(RC4(JSON)); decrypt with a fresh RC4 state
# using the SAME nonce+security. Envelope: {"code":0,"msg":"","result":{...}} (0 or 200 = success).
```
- `path` always starts with `/`, e.g. `/bind/hello`; `locale` is not signed (it is not in
  `filterSignatureKeys`) and is only sent as a form field on `bind/bind`.
- GET signing (`getBindKey`) is not needed for this feature; the vector is in §8 for regression.
- `timeDiff`: start with 0. If the server rejects the nonce, compute `Date` header skew and adjust.
- Do not log bodies, `data`, `rc4_hash__`, `signature`, `device_key`, `bind_key`, or the token.

**Call 1 — `POST /healthapp/bind/hello`** with form `data=<json>`:
```json
{"mode":1,"model":"<ha0.model>","mac":"<AA:BB:CC:DD:EE:FF>","randomMac":"<same mac>",
 "phone_id":"<session.phoneId>","node_id":"","sn":"<ha0.sn>","did":"<ha0.did>",
 "random_d":"<Base64(ha0.deviceRandom) NO_WRAP>"}
```
- Field mapping [V] `WearBinderV2.h()` → `PSKWearBinderV2.x()` → `BindHelloInfo`:
  `mode = verifyMode`, `model = ha0.model`, `mac = BLE address`, `randomMac = BLE address`,
  `phone_id = DeviceManager.getUniqueIdentify()` (Mi Fitness uses OAID; we use a persisted
  random id [I]), `node_id = ""`, `sn = ha0.sn`, `did = ha0.did`,
  `random_d = Base64(ha0.deviceRandom)`.
- **JSON key correction [V]:** `BindHelloInfo.randomMac` has **no** `@SerializedName`, and the
  Gson used for these models sets no field-naming policy (`HttpClientModule.providerGson`), so
  the wire key is `randomMac`, not `random_mac`. `node_id`/`phone_id` are literal Kotlin names
  and keep underscores; `random_d` is explicitly annotated.
- Response `result`: `{bind_did, bind_index, pub_s (Base64), random_s (Base64), sign_s (Base64)}`
  [V] `ApplyBindInfo`.
- [Gate] `random_d` non-empty: real Band 10 must return field 6; if it is empty, the cloud may
  reject the hello — capture and report.

**BLE step `f=18`:** send
```
s7r {1:1, 2:18, 3: p90 { 13: jb0 (bytes: 1=pub_s, 2=sign_s, 3=random_s) } }
```
[V] `PSKWearBinderV2.S(...)` `:367-379` forwards the three Base64-decoded fields verbatim. The
watch verifies `sign_s` against `pub_s`; a failure is `p90.field3 == 7` ("verify server signature
failed", mapped by Mi Fitness to 1011) [V] `:400-403`.
Response: `p90 { 14: eb0 { 1: devicePub, 2: deviceSign } }` [V] `:395-397`.

**Call 2 — `POST /healthapp/bind/ecdh`** with form `data=<json>`:
```json
{"bind_index":"<hello.bind_index>","bind_did":"<hello.bind_did>",
 "pub_d":"<Base64(eb0.devicePub) NO_WRAP>","sign_d":"<Base64(eb0.deviceSign) NO_WRAP>"}
```
[V] `PSKWearBinderV2.R()` `:350-365` + `BindECDHInfo`.
Response `result` = `VerifyBindInfo`:
`{bind_key (String), device_key (Base64), oob_code (int), enc_share_data?, sign_share_data?,
sha_token_key?}` [V].
- `device_key`: Base64-decode (NO_WRAP, tolerant of missing padding) → HMAC key bytes.
- `bind_key`: send the **raw UTF-8 bytes of the string** to the watch; do not Base64-decode
  [V] `PSKWearBinderV2.E()` `:210-216` (`O(verifyBindInfo.getBindKey().getBytes())`).
- `oob_code`: format `%06d`, `Locale.ENGLISH` (`String.format(Locale.ENGLISH, "%06d", ...)`)
  [V] `:213`; the 6 ASCII digits are the OOB string used in the HMAC inputs.

**BLE step `f=19`:** send
```
random16 = 16 random bytes
oob      = "%06d".format(oob_code)                // ASCII, e.g. "000123"
hmac     = HMAC-SHA256(device_key, random16 || UTF8(oob))
s7r {1:1, 2:19, 3: p90 { 15: ya0 { 1=random16, 2=hmac, 3=bind_key bytes } } }
```
[V] `PSKWearBinderV2.O()` `:263-280`. Timeout: 30 s (the watch may wait for a user).
Response `p90 { 16: bb0 { 1: c, 2: d, 3: e } }`:
- verify `HMAC-SHA256(device_key, bb0.c || UTF8(oob)) == bb0.d` [V] `:310-319`;
- `bb0.e` is the **16-byte token** [V] `:320` (`this.h = bb0VarV.e`, no decryption).
- `p90.field3 == 6` = device cancelled; `== 7` = "verify app sign failed" (bad HMAC/key/OOB).
- oobMode handling: Mi Fitness sends `f=19` first and then, for `oobMode == 1`, shows the 6-digit
  code and waits for the user (`showOOB`/`onConfirm`, `:334-347`), while `oobMode == 3`/`0` proceeds
  automatically (`l = true`). For `oobMode == 1` our driver must show the code and await the user
  before the cloud confirm; for `3` rely on the watch's own prompt; `0`/`2` proceed.
  On cancel, send `s7r {1:1,2:25,3:p90{3:6}}` (best effort) and fail [V] `G()/I(6,...)`.

**Call 3 — `POST /healthapp/bind/bind`** with form `locale=<locale>&data=<json>`:
```json
{"bind_index":"<hello.bind_index>","bind_did":"<hello.bind_did>",
 "bind_sign":"<Base64(token) NO_WRAP>"}
```
[V] `PSKWearBinderV2.K()` `:245-261` + `ConfirmBindInfo`; `bind_sign = Base64(token)`.
Response `result` = `{ret, success}` [V] `BindResult`. If `success != true` (or `ret` says
failure), send `f=25` error code 5 to the watch (best effort) and fail.

**BLE step `f=25`:** send
```
hb0 = { 1: string userId (Xiaomi account userId),
        2: cc0 { 1: int32 0, 2: float SDK_INT, 3: string Build.MODEL,
                 4: uint32 0 (appCapability), 5: string region (empty), 6: string "" } }
ccm = AES-CCM(key = device_key, nonce = 10 11 12 13 14 15 16 17 18 19 1A 1B,
              plaintext = hb0, aad = UTF8("bind-data"), tag = 4 bytes)
s7r {1:1, 2:25, 3: p90 { 29: pb0 { 1: ccm } } }
```
[V] `PSKWearBinderV2.N()` `:138-176`: it uses `hb0` (not the local-bind `wa0`), `this.e` =
decoded `device_key`, `WearBinderV2.f` = `10..1B`, AAD `"bind-data"`, and `mUserId` from
`DeviceInfo.userId` = Xiaomi account userId (`com.xiaomi.fit.device.extensions.DeviceModelExtKt:102`
sets `deviceInfo.setUserId(UserInfoManager.getUserId())`). `cc0` sets only fields 1 (=0), 2
(SDK_INT), 3 (Build.MODEL); do not set capability/region (Mi Fitness leaves them 0/empty).
Response: success if `s7r` has a `p90` with no error (or error 0); otherwise `p90.field3` is the
failure code [V] `:167-172`.
After success: persist the token, then run the normal V2 session auth (`t7r` 26/27) on the same
link using the new token. If the watch answers error 4 (not bound yet), retry the auth once after
~1 s; if it still fails, persist and report "bind succeeded; reconnect to finish".

### 3.5 Cloud error/abort map

| Situation | Behavior |
|---|---|
| `bind/hello` HTTP non-2xx / code != 0/200 | decrypt if possible; surface `code`/`msg`; abort bind, best-effort `f=25` code 5 |
| watch `f=18` error 7 | no `bind/ecdh` call; abort; message "band rejected Xiaomi's bind signature" |
| `bind/ecdh` code != 0 | abort; message with `code`/`msg` |
| watch `f=19` error 6/7 | abort (6 = cancelled; 7 = HMAC/key/OOB mismatch) |
| user cancels OOB dialog | send `f=25` error 6; abort |
| `bind/bind` success=false | send `f=25` error 5; abort |
| `f=25` error code | abort; report the code |
| any network error | abort; keep the in-memory session for one retry; message "connect to the internet once to bind" |

### 3.6 Persistence, re-auth and lifecycle

- On success, write through `CredentialWriter` (existing `DeviceCredentialStore`, AES-256-GCM with
  a non-exportable AndroidKeystore key, prefs `device_credentials`, key
  `"<MAC>|<credential key>"`):
  - `xiaomi.auth_token` = the 16-byte token;
  - `xiaomi.user_id` = the Xiaomi account userId (UTF-8);
  - remove `xiaomi.auth_token.unbound`;
  - clear the in-memory cloud session.
- Re-auth (`authenticateV2`) reads only `xiaomi.auth_token`; no cloud. This is already implemented
  and audited; do not change its message/crypto.
- The account label/region and the stable `phoneId`/`deviceId` are non-secret; keep them in
  DataStore (`user_preferences` or a small `xiaomi_account` prefs). Never persist
  password/passToken/ssecurity/serviceToken/cUserId.
- Re-pair same band with stored token → re-auth.
- Unpair in our app → `credentials.clear(MAC)`; next pair needs sign-in and the band must be
  unbound/reset first.
- Band factory reset / bound elsewhere → `authenticateV2` error 4 or `getBindInfo` error 1:
  - error 4: offer "Re-bind with Xiaomi account" (clear `xiaomi.auth_token`, reconnect → probe →
    PSK bind);
  - error 1: tell the user to unbind in Mi Fitness or factory-reset the band; no bypass.
- We do **not** call `home/unbind` in the cloud; unbinding is done on the band/Mi Fitness. The
  band is the authority; re-binding the same account is allowed.

---

## 4. Hard-constraint check — every secret in the flow

### (a) Allowed: derived from the user's own login/session or from the band
- Xiaomi account name and password (password is transient; never stored/logged).
- `passToken`, `userId`, `cUserId`, `ssecurity`, `serviceToken` — user session, memory only.
- The band's 16-byte token (`bb0.e`) — created by the bind for this user's band; persisted only
  in the Keystore-backed credential store.
- Band identifiers (`model`, `sn`, `did`, MAC, `ha0.deviceRandom`) — device identity, needed for
  the bind.
- A locally generated stable `phone_id`/`deviceId` — not a vendor secret.

### (b) Allowed: public constants/protocol values
- Hosts/paths: `account.xiaomi.com/pass/*`, `sts-hlth.io.mi.com/healthapp/sts`,
  `hlth.io.mi.com/healthapp/bind/{hello,ecdh,bind}`, `<region>.hlth.io.mi.com`.
- SID `miothealth`; JSON field names; message/field numbers; `10..1B` nonce; `"bind-data"` AAD;
  `"miwear-auth"`/`"miwear-bind"` HKDF labels; MD5/SHA1/SHA256/RC4/HMAC/AES-CCM algorithms;
  `clientSign = Base64(SHA1("nonce=...&<ssecurity>"))`.
- Public Passport parameter names (`user`, `hash`, `sid`, `_json`, `_sign`, `qs`, `callback`,
  `captCode`, `ick`, `cc`, `clientSign`, `_userIdNeedEncrypt`).

### (c) NOT allowed — never extract, embed, or impersonate
- Mi Fitness's APK signing key / package identity (`com.mi.health`) or any attempt to make Xiaomi
  believe our app is Mi Fitness. Do not set the package name, sign with its key, or send its
  `appName`.
- Mi Fitness's embedded constants:
  - `U0WrPzABDoIaIaxn` (`PSKWearBinderV2.java:87`, field `j`, never read by the vendor code) —
    do not use;
  - `auth_key=rwelJuWBFJxmbMKD` (public-region endpoint cookie, e.g. `RegionByIpService`) — do not
    use; avoid the `user_region_by_ip` endpoint entirely.
- Any HMAC/AES/white-box key, device attestation, Play Integrity bypass, or server key from the
  vendor APK. The flow above needs none. In particular, the Passport `fidNonce` anti-fraud cookie
  is disabled by default in Mi Fitness (`FidSignerImplDefault.canSign() == false`, no
  `setFidSigner` call), so it is not needed; if a server response starts demanding it, that is an
  attestation-class gate — stop, do not bypass.
- Scraping Mi Fitness storage/logs, HCI captures, root — explicitly out of scope.

**Stop rules:** if C0 fails with 22009/401 and the WebView fallback also fails; or if the watch
requires a pinned Xiaomi server identity in a way we cannot reproduce without a vendor key, then
stop that branch and report it. Do not "make it work" by spoofing Mi Fitness.

---

## 5. Local cloud emulation (no cloud at all) — assessment and experiment

Question: can our app play the cloud's role — generate its own P-256 `pub_s`/`random_s`/`sign_s`,
then choose `device_key`/`bind_key`/`oob_code` — so the band binds with no account?

**Evidence for:** the vendor app forwards `pub_s`/`sign_s`/`random_s` verbatim; it never verifies
them; the watch is the verifier [V] `PSKWearBinderV2.S()` `:367-379`. The watch has no account
context; it only checks the signature and the OOB HMAC. If it verifies `sign_s` against the
supplied `pub_s`, a self-signed server keypair would pass, and then we can choose `device_key =
bind_key = arbitrary 16 bytes`, compute the `f=19` HMAC ourselves, and accept our own
`bb0`-equivalent token. In that case local emulation is straightforward and eliminates the
account/cloud entirely.

**Evidence against / unknown:** the watch may pin Xiaomi's server key, or treat `sign_s` as a
signature by a pinned key over `pub_s`/`random_s` (certificate-chain style). The decompiled app
contains no firmware; error 7 can mean either. "PSK" suggests factory-provisioned trust.
No evidence in the APK settles it. Estimate: **30–50%** chance a self-signed server key is
accepted; must be measured.

**Debug-only experiment (cheap, harmless):** behind `BuildConfig.DEBUG` and an explicit hidden
switch, on an **unbound** band with `verifyMode == 1`:
1. Generate a P-256 keypair; `pub_s = X||Y` (64 bytes) (try also 65-byte `04||X||Y` if the first
   fails; the cloud returns Base64 of a 64-byte key, so start with 64).
2. For each candidate signed message, in order:
   `random_s`; `random_s || ha0.deviceRandom`; `ha0.deviceRandom || random_s`; `SHA-256(random_s)`;
   `did || random_s`; `pub_s || random_s`; `random_s || pub_s`.
   `sign_s = ECDSA-P256-SHA256(serverPriv, candidate)`.
3. Send `f=18` with `jb0{pub_s, sign_s, random_s}`. If `eb0` → success; if `p90.error == 7` →
   next candidate; any other error → stop.
4. At most ~8 attempts; no bind state is changed on error 7 (the watch rejects before the bind
   state), and do not run it on a bound band. Log only "candidate N accepted/rejected".
If a candidate is accepted, the rest of the local emulation is deterministic; implement it as a
debug feature first and only productize after a firmware-update risk review. If none is accepted,
**park it**: the cloud bind is the only route.

---

## 6. Architecture within repo rules

### 6.1 Network

- The manifest already has `android.permission.INTERNET` and `ACCESS_NETWORK_STATE` (added by the
  races feed, D-1105). No new permission is needed. Keep HTTPS-only (API 28+ default); no
  cleartext.
- **Ownership:** `core:data` owns the Xiaomi **account/session** HTTP (Passport + STS) because
  that is where network already lives (races/gear) and the account is app-level state.
  `driver/xiaomi` owns the **three bind POSTs** because they are interleaved with the BLE bind
  state machine and are Xiaomi-device-protocol, not app-level. Both use OkHttp (already in the
  catalog; `core:data` already depends on it; add `implementation(libs.okhttp)` and
  `implementation(libs.kotlinx.serialization.json)` to `driver/xiaomi`).
- **Host allowlist (in code, shared constants in `core:model`):**
  `account.xiaomi.com`, `api.account.xiaomi.com`, `sts-hlth.io.mi.com`, `hlth.io.mi.com`,
  `region.hlth.io.mi.com`, and `<two/three-letter>.hlth.io.mi.com`. Reject any other host and any
  non-HTTPS URL in an OkHttp interceptor. The WebView restricts top-level navigation to
  `*.xiaomi.com`, `*.mi.com`, `*.hlth.io.mi.com` (subresources may load; no JS bridge).
- **No body/secret logging.** No logging interceptor. Log only method, host/path (no query),
  HTTP status, decrypted `code`/`msg`, error class.
- **No health data** is ever sent; the only payloads are account login/bind metadata.

### 6.2 Account session handoff to the driver

The driver contract only exposes `SessionContext(address, credentials, credentialWriter)`, so:
- Add `core:model/CloudBindSession.kt` (data class; redacted `toString`) and
  `core:ble/driver/CloudBindSessionStore.kt` (`@Singleton`, in-memory, keyed by
  `WearableVendor`; `put/get/clear`). `core:data` writes it after a successful sign-in;
  `driver/xiaomi` reads it at bind time; it is cleared after a successful bind, on sign-out, and
  on app process death.
- Add `core:model` `CloudBindRequiredException(vendor, message)` (or a vendor-neutral name); the
  driver throws it when `verifyMode == 1` and no session is present. `feature/devices` catches it
  and opens the sign-in dialog. `core:ble`/`driver`/`feature` all depend on `core:model`, so the
  type is visible without new module edges.
- Add `core:ble/pairing/BindConfirmRequester.kt` (driver-facing, mirrors
  `PairingCodeRequester`), `core:domain/repository/BindConfirmBroker.kt` (UI-facing:
  `StateFlow<BindConfirmRequest?>`, `submit()`, `cancel()`), and `core:model/BindConfirmRequest`.
  `core:data` provides `DefaultBindConfirmBroker` implementing both (same pattern as
  `DefaultPairingCodeBroker`); `feature/devices` injects the **domain** broker and shows the OOB
  code dialog; the driver suspends until confirm/cancel. Default in tests: auto-confirm.
- Add `core:domain` `XiaomiAccountRepository` + `core:data` implementation. `feature/devices`
  injects it. No feature module ever sees `driver/xiaomi` or a secret.

### 6.3 Credential/UI model changes

- `CredentialRequirement` gains `required: Boolean = true` (default preserves every other
  driver). Xiaomi sets `required = false` for `auth_token`, `user_id`, `app_device_id`.
  `WearableDevice.missingCredentials` filters `required` only, so connecting is not blocked
  before the sign-in/bind flow can run. The UI still lists optional credentials in the device
  detail for manual recovery.
- `DefaultWearableDeviceRepository.connect` currently refuses when any requirement is missing;
  change to required-only. `pair()` then auto-connects a Xiaomi device, the driver probes, and
  either local-binds, cloud-binds (if a session is already present), or throws
  `CloudBindRequiredException`.
- Add `WearableDeviceRepository.clearCredential(deviceId, key)` for the "Re-bind" recovery
  action (alternatively `unpair` + re-add; a targeted clear is better UX).

### 6.4 Driver branch (new)

```
authenticate(link, context, generation):
  V1 -> authenticateV1
  needsBind = credentials[AUTH_TOKEN.unbound] != null || credentials[AUTH_TOKEN] == null
  if (!needsBind) -> authenticateV2
  session = cloudSessions.get(XIAOMI)
  probeUserId = session?.userId ?: credentials[USER_ID] ?: "unified-health"
  probe = probeBindMode(link, probeUserId)          // ha0 + deviceRandom + oobMode
  if (probe.verifyMode == 2) -> localBind(...); remove marker; return
  if (probe.verifyMode == 1):
     if (session == null) throw CloudBindRequiredException(XIAOMI, "...sign in...")
     result = pskBind(link, context.address, probe, session, writer)
     // pskBind persists token/userId, removes marker, clears session
     auth = authenticateV2(link, result.token)      // immediate; one retry on error 4
     return auth
  else -> unsupported
```

- `probeBindMode` already exists; extend `XiaomiBindProbe` with `deviceRandom`.
- Do not require `USER_ID` for the PSK path; the account userId is used for `sb0`/`hb0`.
- For local bind, if `USER_ID` is absent, generate a random 16-byte id inside the driver and write
  it before the probe/local bind (removes UI friction). Keep the manual override.

### 6.5 Token persistence / unbind / re-pair

As in §3.6. Key rules:
- `.unbound` marker is removed only after the watch confirms the bind (`f=25` success).
- `AUTH_TOKEN` is written **after** `f=25`; never before (a failed bind must not leave a bogus
  token).
- Pasting a token manually (`setCredential`) still clears the marker → re-auth path, unchanged.
- After a successful bind, the cloud session is cleared; the app must reconnect in airplane mode
  in the real-band test to prove no cloud is needed.

---

## 7. Tasks

Each task lists owner, files, exact logic, tests, acceptance, commands. Tasks on the same files
must run sequentially; independent tasks may run in parallel. Do not commit unless the coordinator
asks.

### T-A1 (android-coder) — `core:model`: QR hint, credential flag, bridge types

Files:
- `core/model/src/main/kotlin/com/unified/health/core/model/QrPairingHint.kt`
- `core/model/src/main/kotlin/com/unified/health/core/model/QrPairingParser.kt`
- `core/model/src/main/kotlin/com/unified/health/core/model/Device.kt`
- `core/model/src/main/kotlin/com/unified/health/core/model/CloudBindSession.kt` (new)
- `core/model/src/main/kotlin/com/unified/health/core/model/BindConfirmRequest.kt` (new)
- `core/model/src/main/kotlin/com/unified/health/core/model/XiaomiCloudEndpoints.kt` (new)
- tests under `core/model/src/test/...`

Logic:
- Add `QrPairingHint.Xiaomi(mac: String, name: String?, productId: String?)`.
- Add `VendorQrBrand.XIAOMI("Xiaomi")`.
- Add `XiaomiParser` as the **first** sub-parser:
  - match if URI host is `hlth.io.mi.com`, `region.hlth.io.mi.com`, any `*.hlth.io.mi.com`,
    `watch.iot.mi.com`, or any `*.xiaomiwear.com`; path contains `/abroad_download` or
    `/download` (or `/applinks/peripheral/connect`);
  - read `mac` (12 hex, normalize via `MacAddressFormat`), `name`, `redir` (keep string; do not
    validate against a catalog);
  - return null if no valid MAC.
  - `looksLikeThisVendor` = Xiaomi host OR (`mac=` present AND host is Xiaomi), not a bare
    `mac=` anywhere.
- Make `ZeppParser` skip raw strings whose host is a Xiaomi host (otherwise `mac=` matches Zepp).
  Keep Zepp's bare-query behavior for non-Xiaomi inputs.
- `CredentialRequirement`: `val required: Boolean = true`. `WearableDevice.missingCredentials`
  filters `it.required && key !in storedCredentialKeys`.
- `CloudBindSession`: `userId`, `cUserId`, `serviceToken`, `security`, `region`, `phoneId`,
  `obtainedAt`; `toString` redacts `serviceToken`/`security`/`cUserId`.
- `CloudBindRequiredException(vendor: WearableVendor, message: String) : Exception`.
- `BindConfirmRequest(deviceAddress: String, code: String)`.
- `XiaomiCloudEndpoints`: account host, STS host, health host, `healthHost(region)`,
  `isAllowedHost(host)` (exact + `<label>.hlth.io.mi.com`), `RC4_HASH_FIELD` etc. constants.

Tests: exact owner QR → Xiaomi hint; generic `hlth.io.mi.com/download?redir=mifitness&mac=...`;
`api.amazfit.com/app.json?macAddress=...` still Zepp; Xiaomi URL must not parse as Zepp;
`region.hlth.io.mi.com` host allowed; `evil-hlth.io.mi.com` rejected; required/optional
`missingCredentials` behavior.

Acceptance: `:core:model:testDebugUnitTest` green; existing parser tests unchanged except where
the Xiaomi precedence is asserted.

Command: `JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :core:model:testDebugUnitTest`

### T-A2 (android-coder) — `feature/devices`: QR mapping + sign-in/OOB UI

Files:
- `feature/devices/src/main/kotlin/com/unified/health/feature/devices/DevicesViewModel.kt`
- `feature/devices/src/main/kotlin/com/unified/health/feature/devices/DevicesScreen.kt`
- `feature/devices/src/main/kotlin/.../detail/DeviceDetailScreen.kt` (optional-credential display,
  "Re-bind" action)
- `feature/devices/src/main/res/values/strings.xml`, `values-vi/strings.xml`
- tests `DevicesViewModelTest.kt`, `DeviceDetailViewModelTest.kt`

Logic:
- `vendorFor`/`selectMatch`/`labelFor` exhaustively handle `QrPairingHint.Xiaomi` (match by MAC;
  label = name or "your Xiaomi band (MAC)").
- `DevicesViewModel` injects `XiaomiAccountRepository` and `BindConfirmBroker` (domain).
- Catch `CloudBindRequiredException` from `repository.pair/connect` and set
  `uiState.xiaomiSignIn = XiaomiSignInUiState(...)`; do not just show the exception text.
- Sign-in dialog states: account/password/region → progress → captcha (image bytes) → 2FA
  (notification URL + "I approved, continue") → package-denied/WebView offer → error.
  On `SignedIn`, dismiss and call `repository.connect(deviceId)` again.
- OOB dialog: observe `BindConfirmBroker.request`; show the code and "Code matches" / "Cancel";
  submit/cancel through the broker.
- Add a "Sign in to Xiaomi" action for Xiaomi devices (device card menu) so users can sign in
  before connecting.
- Add "Re-bind with Xiaomi account" on auth error 4 (clears the token via
  `repository.clearCredential`, reconnects).
- Optional credentials: show them in the detail screen under a "Credentials (optional)" section;
  the connect button must only require `required` credentials.
- WebView fallback: full-screen dialog with `AndroidView(WebView)`; JS + DOM storage; no JS
  bridge; block top-level navigation outside Xiaomi/Mi hosts; on the STS callback read
  `CookieManager.getCookie` for account + STS hosts and call `completeWebSignIn`; close on
  success. Do not log URLs/queries.
- Add a debug-only "Xiaomi account self-test" action (visible only in `BuildConfig.DEBUG`) that
  runs signIn only and shows "service token obtained / not obtained" + HTTP/code; this is C0 and
  must not require a band.

Tests: CloudBindRequired → dialog; SignedIn → reconnect; OOB request → dialog → submit; QR
Xiaomi precedence; optional credential does not block connect. Use fakes for the account
repository/broker.

Acceptance: `:feature:devices:testDebugUnitTest` green; `:app:compileDebugKotlin` green.

Commands: `JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :feature:devices:testDebugUnitTest
:app:compileDebugKotlin`

### T-A3 (android-coder) — `core:ble`/`core:domain`: session store + OOB broker contract

Files:
- `core/ble/src/main/kotlin/com/unified/health/core/ble/driver/CloudBindSessionStore.kt` (new)
- `core/ble/src/main/kotlin/com/unified/health/core/ble/pairing/BindConfirmRequester.kt` (new)
- `core/domain/src/main/kotlin/com/unified/health/core/domain/repository/BindConfirmBroker.kt` (new)
- tests `core/ble/src/test/...`, `core/domain` has no test module (compile only)

Logic: `@Singleton class CloudBindSessionStore @Inject constructor()` with a
`ConcurrentHashMap<WearableVendor, CloudBindSession>`; `put/get/clear/clearAll`; no logging.
`interface BindConfirmRequester { suspend fun confirm(request: BindConfirmRequest): Boolean }`
with KDoc: false/exception = cancel; caller must send the watch cancel code.
`interface BindConfirmBroker { val request: StateFlow<BindConfirmRequest?>; fun submit(); fun
cancel() }` (UI-facing; mirrors `PairingCodeBroker`). `DefaultBindConfirmBroker` in core:data
implements both.

Acceptance: `:core:ble:testDebugUnitTest` green; no leaks in `toString`.

Command: `JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :core:ble:testDebugUnitTest`

### T-A4 (android-coder) — `core:domain` + `core:data`: Xiaomi account login/session

Files:
- `core/domain/src/main/kotlin/com/unified/health/core/domain/repository/XiaomiAccountRepository.kt` (new)
- `core/domain/.../WearableDeviceRepository.kt`: add `clearCredential`
- `core/data/src/main/kotlin/com/unified/health/core/data/repository/DefaultWearableDeviceRepository.kt`:
  `pair()`/`connect()` must check only `required` credentials; implement `clearCredential`
- `core/data/src/main/kotlin/com/unified/health/core/data/xiaomi/XiaomiPassportClient.kt` (new)
- `.../xiaomi/XiaomiPassportCrypto.kt` (new: MD5 upper, SHA1 Base64, clientSign, prefix strip)
- `.../xiaomi/XiaomiHttpTransport.kt` + `OkHttpXiaomiHttpTransport.kt` (new)
- `.../xiaomi/DefaultXiaomiAccountRepository.kt` (new)
- `.../pairing/DefaultBindConfirmBroker.kt` (new; implements both `BindConfirmBroker` and
  `BindConfirmRequester`; mirrors `DefaultPairingCodeBroker`)
- `.../di/DataModule.kt` (bind `XiaomiAccountRepository`, `BindConfirmBroker`,
  `BindConfirmRequester`; no new OkHttp provider needed — the transport builds its own)
- tests `core/data/src/test/.../xiaomi/...`

Logic: implement §3.3 exactly. State machine:
```
signIn(account, password, region) -> Success | Captcha(image, ick) | TwoFactor(url)
                                    | WebSignInRequired(reason) | Failure(message)
retryWithCaptcha(text)
retryAfterTwoFactor()
completeWebSignIn(cookies)
cancel(); signOut()
```
- On `Success`: build `CloudBindSession(userId, cUserId, serviceToken, security, region,
  phoneId)` and put it in `CloudBindSessionStore`; clear pending password/passToken.
- Persist only `region`, `phoneId` (`32 hex`), `deviceId` (`an_` + 32 hex) — non-secret.
- Tolerant Base64 (add padding if missing) for `device_key`/`ssecurity`/nonce; `%06d` is in the
  driver, not here.
- HTTP transport interface: `suspend fun execute(request: XiaomiHttpRequest): XiaomiHttpResponse`
  with method, URL, headers, cookies, form map; the OkHttp impl builds `FormBody`/`Request`,
  follows redirects, returns status + headers + body. Tests use a fake transport and assert the
  captured request (params, cookies, hashes) and script responses, including `&&&START&&&`.
- Host allowlist interceptor uses `XiaomiCloudEndpoints.isAllowedHost`; reject non-HTTPS.
- No secret in exceptions or logs; `toString` redacted.

Tests (vectors in §8): meta parse; password form (`hash` uppercase MD5, `sid`, `_sign/qs/callback`,
deviceId cookie); captcha path; 2FA path; 22009 → `WebSignInRequired`; STS `clientSign` vector and
service-token cookie extraction; passToken flow; half-login detection; allowlist rejection;
`completeWebSignIn` without passToken fails cleanly.

Acceptance: `:core:data:testDebugUnitTest` green; `:core:domain` compiles; no new Android
permission.

Command: `JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew :core:data:testDebugUnitTest`

### T-D1 (wearable-driver-engineer) — proto messages + `ha0` fix

Files:
- `driver/xiaomi/src/main/kotlin/com/unified/health/driver/xiaomi/proto/BindMessages.kt`
- `.../proto/P90.kt`
- `.../proto/Ha0` (currently in `P90.kt`/`BindMessages.kt` per repo layout)
- `.../auth/XiaomiAuthenticator.kt` (`XiaomiBindProbe.deviceRandom`)
- tests `.../proto/*Test.kt`

Logic:
- `Ha0`: add `deviceRandom: ByteArray?`; decode field 6 as length-delimited bytes; encode as bytes;
  remove/rename `reserved` (keep unknown-field tolerance).
- `Jb0(serverPub, serverSign, serverRandom)` fields 1/2/3 bytes.
- `Eb0(devicePub, deviceSign)` fields 1/2 bytes.
- `Ya0(random, hmac, bindKey)` fields 1/2/3 bytes.
- `Bb0(c, d, token)` fields 1/2/3 bytes.
- `Hb0(userId, deviceInfo)` fields 1 string, 2 message (`AppDeviceInfo`).
- `P90`: add `jb0` (13), `eb0` (14), `ya0` (15), `bb0` (16) alongside existing `pb0` (29);
  decode/encode; keep error field 3 and unknown-field tolerance.

Tests: exact vectors from §8 (`ha0`, `p90_*`, `s7r_*`); unknown fields preserved/skipped; field 6
bytes round-trip; `Hb0` CCM vector.

Acceptance: `:driver:xiaomi:testDebugUnitTest` green.

### T-D2 (wearable-driver-engineer) — cloud signer + bind API

Files:
- `driver/xiaomi/build.gradle.kts` (add `libs.okhttp`, `libs.kotlinx.serialization.json`)
- `.../cloud/XiaomiCloudSigner.kt` (reuse `73f44ec6d` verbatim; update KDoc: cloud bind is now in
  scope)
- `.../crypto/Rc4Cipher.kt` (reuse `73f44ec6d` verbatim)
- `.../cloud/XiaomiCloudBindApi.kt` + `.../cloud/OkHttpXiaomiCloudBindApi.kt`
- `.../cloud/XiaomiHttpTransport.kt` (driver-local interface + OkHttp impl)
- tests `.../cloud/*Test.kt`

Logic: implement §3.4 exactly. API interface:
```
suspend fun hello(session, mode, model, mac, sn, did, randomD): ApplyBind
suspend fun ecdh(session, bindIndex, bindDid, devicePub, deviceSign): VerifyBind
suspend fun bind(session, bindIndex, bindDid, token): BindResult
```
- Build the exact JSON in the plan (fixed field order); parse with kotlinx.serialization.
- Use `XiaomiCloudSigner.deriveKey/signPost/decryptResponse`; add `_nonce`; add `locale` form
  field only for `bind/bind`; add cookies and `region_tag`.
- Host `<region>.hlth.io.mi.com` (or `hlth.io.mi.com` for `cn`/blank); allowlist
  `XiaomiCloudEndpoints.isAllowedHost`; HTTPS only; 15 s timeouts; no logging of bodies/secrets.
- Decode `device_key` and `bind_key` as §3.4 (device_key Base64; bind_key raw string bytes).
- Errors: typed `XiaomiCloudException(code, message, httpStatus)`.

Tests: signer vectors (existing + new §8); transport fake captures request (method, path, form,
cookies, headers); response decrypt; hello/ecdh/bind happy path; `code != 0` error; missing
fields; non-allowlisted host rejected; nonce/key deterministic test via injected nonce/random.

Acceptance: `:driver:xiaomi:testDebugUnitTest` green; `:driver:xiaomi:lintDebug` green.

### T-D3 (wearable-driver-engineer) — PSK binder + driver branch + fake watch

Files:
- `.../auth/XiaomiPskBinder.kt` (new)
- `.../auth/XiaomiAuthenticator.kt` (add `pskBind`)
- `.../auth/XiaomiAuthenticatorImpl.kt` (delegate; constructor gets cloud API + confirmer)
- `.../XiaomiDriver.kt` (branch as §6.4; inject `CloudBindSessionStore`)
- `driver/xiaomi/src/test/.../FakeMiWearWatch.kt` (extend)
- tests `XiaomiPskBinderTest.kt`, `XiaomiDriverTest.kt`, `FakeMiWearWatch` scenarios

Logic:
- Interface addition:
  `suspend fun pskBind(link: XiaomiLink, address: String, probe: XiaomiBindProbe,
  session: CloudBindSession, credentialWriter: CredentialWriter): XiaomiAuthResult`.
- Implement the sequence in §3.4/§3.5. Use `bindRequest` (`s7r`/`p90` type 100) already in
  `XiaomiAuthenticatorImpl`; timeouts: 15 s f=18/f=25, 30 s f=19.
- Verify HMACs in constant time; require token size 16; require `p90` response e/f match.
- OOB: `oobMode == 1` → `BindConfirmRequester.confirm(BindConfirmRequest(address, oob))`; cancel →
  send `f=25` error 6 and fail. `3` → rely on the watch; `0`/`2` → proceed.
- Persist only after `f=25` success; clear `.unbound`; clear `CloudBindSessionStore`.
- Immediate `authenticateV2(link, token)`; one 1 s retry on error 4, then a clear
  "bind succeeded; reconnect" failure.
- Driver branch: `CloudBindRequiredException` when no session; local bind when verifyMode 2;
  generate a local `USER_ID` if absent; never require USER_ID for PSK.
- Update `AUTH_TOKEN` text (no Mi Fitness extraction instructions); `required = false`.
- Fake watch: `f=17` returns `ha0{verifyMode=1, oobMode=..., sn/mac/model/did, deviceRandom}`;
  `f=18` validates `jb0` and replies `eb0`; `f=19` validates HMAC and replies `bb0`; `f=25`
  decrypts `hb0` and asserts userId + device info; then serve auth 26/27 with the new token.

Tests:
1. happy path (all cloud + BLE calls in order; token persisted; marker removed; session cleared;
   auth succeeded);
2. no session → `CloudBindRequiredException`, zero cloud calls;
3. `f=18` error 7 → no `ecdh` call;
4. `f=19` error 6 → cancel; error 7 → HMAC failure;
5. OOB cancel → `f=25` error 6;
6. `bind/bind` success=false → `f=25` error 5; no token persisted;
7. second connect with stored token → only auth, no cloud;
8. `ha0.deviceRandom` empty → hello still sent; error surfaced.
9. `f=25` CCM bytes match the vector.

Acceptance: `:driver:xiaomi:testDebugUnitTest`, `:driver:xiaomi:lintDebug` green.

### T-D4 (coordinator, after owner test) — docs

Do not let Sonnet agents edit `docs/`. Draft the protocol/doc updates here and have DeepSeek apply
them:
- §7.1: `ha0` field 6 = bytes `deviceRandom` (fix the table).
- §7.3: `randomMac` JSON key; exact hello/ecdh/bind ordering; `device_key` Base64 / `bind_key` raw;
  token from `bb0.e`; cloud `bind/bind` before `f=25`; OOB mode handling.
- §8.1-§8.3: Passport login endpoints (`serviceLogin`, `serviceLoginAuth2`, STS), `clientSign`,
  cookie names, region host/`region_tag`, STS host.
- §8.5: replace the "blocker" paragraph with the C0/C1/C2 gate framing; keep the
  no-credential-scraping rule.
- `XIAOMI_IMPLEMENTATION_BRIEF.md` §2.1/2.2, M2 note.
- `docs/DECISIONS.md`: D-1225 (draft §12); annotate D-1193/D-1222 as superseded for the bind path.
Review `git diff` after DeepSeek edits.

---

## 8. Test vectors

Existing `docs/protocols/XIAOMI_TEST_VECTORS.json` vectors stay valid; reuse
`cloudPost`/`cloudGet` and the auth/crypto vectors. New vectors for this plan (all values were
computed with standard crypto; use them verbatim):

### 8.1 Cloud signing — exact BindHello JSON

`security = ERERERERERERERERERERERERERERERERERERERERERE=` (32×0x11),
`nonce = IiIiIiIiIiLgPMgB`,
`key_b64 = pyhqmhPxqPsdJjWFzTckacRjeGREXDrdnoW3ytc/ntw=`,
path `/bind/hello`, data string exactly:
```json
{"mode":1,"model":"M2457B1","mac":"74:FB:17:05:30:DC","randomMac":"74:FB:17:05:30:DC","phone_id":"0123456789abcdef0123456789abcdef","node_id":"","sn":"SN123456","did":"DID123456","random_d":"MzMzMzMzMzMzMzMzMzMzMw=="}
```
Expected:
```
rc4_hash_raw = eRGX4hNeKxR3eUK5bhWhHrr0lMU=
data_rc4     = hyCfNjkyGmUc6plJ1Xlg7di7CSfMVH30Hq7737cnYFO8y3BRWoDjnY91FdgtowLSriF33R4ZA+22KpMzgypCWPTBVhgPr6Jge+trsFd/AJ+9uC/kNaFWobMHy2XD1J+b0uWempXanfu/xeBIi2Zv67LxTtdFtKxhcHfYW/2WDqx3Neq8VhZsAHafKfNv1863u+h0BAKlaxCtUZo8ZqvtFA12ypbbvqI1MTTt39JTjZ7GIHC7btJ80EALX/AJgjRg2nDUg2BZRQInHrBS960Hds5pPQCa0WDUiQ==
rc4_hash__   = mnFTGXUzZfcFF3SOtzwQiAw9oBUoZ9ZOZ3dGpw==
signature    = e06P5RDPyjeIhtodkPKscWIyV58=
```
(Use for a signer unit test. The transport test should assert that `data` decrypts back to the
same JSON, not just the signature.)

Additional POST vectors with the same key:
```
/bind/ecdh data: {"bind_did":"BIND_DID","bind_index":"BIND_INDEX","pub_d":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","sign_d":"BBBB"}
  data_rc4   = hyCQMDMzZztEopkemF9Mz77ebyO6QmThPva3l8ojb1T7iXBcTPjskfEba6xZ02DDsjlD615qRb3tZrYdryZiepe6NW561KVjAJsdyyYLe+3MwyrmVsw1kJop5EHd/Lr4qYbv6ubUi+KrgbEWhFtore21PKQ1xbop
  rc4_hash__ = dBSZVvuZRodBH5LpIhRiMny3I/EA3p2spq1CVw==
  signature  = Pa0D2wHP8skFLjiO8yIVdbaqSBw=
/bind/bind data: {"bind_did":"BIND_DID","bind_index":"BIND_INDEX","bind_sign":"Q0NDQw=="}
  data_rc4   = hyCQMDMzZztEopkemF9Mz77ebyO6QmThPva3l8ojb1T7iXBcTPjskfEba6xZ02DDsjlR91JRfuy+I5l+1EVyC5i/JVgGqMZf
  rc4_hash__ = Io4r+wwAcMXL9TzMf8FborUn6Vrl6IrWp4Lnlg==
  signature  = YGSgBYpsxEKTJmiSySnA/iCpK7o=
```

### 8.2 STS clientSign

`nonce = 1717000000000000` (decimal string), `ssecurity = ERERERERERERERERERERERERERERERERERERERERERE=`
→ `clientSign = yfi2lslyPe5NFs1osUvtEBTVrEw=` = `Base64(SHA1("nonce=1717000000000000&<ssecurity>"))`.

### 8.3 PSK OOB HMAC and bind-result CCM

```
device_key = 00112233445566778899aabbccddeeff
random16   = 000102030405060708090a0b0c0d0e0f
oob        = "000123"
HMAC-SHA256(device_key, random16 || "000123")
           = ce12a4557a052f9cbffc1c2bb2e0f3277b444a6d5323a593184c827ba2a22b94

hb0 plaintext (userId "1234567890", cc0{1:0, 2:34.0f, 3:"Pixel 9"})
  = 0a0a313233343536373839301210080015000008421a08506978656c2039
nonce = 101112131415161718191a1b, aad = "bind-data", tag = 4
AES-CCM ciphertext+tag
  = 5a8d3bc9f8372728a1b7fb01b5b8913ba27a9130a2e59bd9ef3f4eb99ec498416382
```
(If the Kotlin/BC CCM implementation returns ciphertext and tag separately, compare
`ciphertext||tag`.)

### 8.4 Protobuf wrappers (field numbers/wire types)

```
ha0 = 08011208534e3132333435361a1137343a46423a31373a30353a33303a444322074d32343537423128033210000102030405060708090a0b0c0d0e0f3a09444944313233343536
p90_ha0 = 624708011208534e3132333435361a1137343a46423a31373a30353a33303a444322074d32343537423128033210000102030405060708090a0b0c0d0e0f3a09444944313233343536
s7r_ha0 = 080110111a49624708011208534e3132333435361a1137343a46423a31373a30353a33303a444322074d32343537423128033210000102030405060708090a0b0c0d0e0f3a09444944313233343536
```

`jb0`/`eb0`/`ya0`/`bb0`/`pb0` samples (use these bytes exactly): `pub_s = 00..3f`,
`sign_s = aa×64`, `random_s = 00..0f`; `devicePub = 11×64`, `deviceSign = 22×64`;
`random16 = 00..0f`, HMAC sample `44×32`, `bind_key = "bind-key-0123456"`, `token = 00..0f`,
`bb0.c = 33×32`, `pb0 ciphertext = 55×32`. Full wrapped messages:
```
s7r_jb0 = 080110121a99016a96010a40000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f202122232425262728292a2b2c2d2e2f303132333435363738393a3b3c3d3e3f1240aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa1a10000102030405060708090a0b0c0d0e0f
s7r_eb0 = 080110121a87017284010a4011111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111111124022222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222222
s7r_ya0 = 080110131a487a460a10000102030405060708090a0b0c0d0e0f122044444444444444444444444444444444444444444444444444444444444444441a1062696e642d6b65792d30313233343536
s7r_bb0 = 080110131a598201560a203333333333333333333333333333333333333333333333333333333333333333122044444444444444444444444444444444444444444444444444444444444444441a10000102030405060708090a0b0c0d0e0f
s7r_pb0 = 080110191a25ea01220a205555555555555555555555555555555555555555555555555555555555555555
```
Tag notes: `0x6a` = p90 field 13, `0x72` = 14, `0x7a` = 15, `0x82 0x01` = 16, `0xea 0x01` =
29; `s7r` field 1 = 1, field 2 = 18/18/19/19/25, field 3 = p90.

### 8.5 Auth (unchanged)

Use `authCrypto`, `authCcm`, `l2Ctr` from `docs/protocols/XIAOMI_TEST_VECTORS.json` (already in the
driver tests). Do not re-derive.

---

## 9. QR task (detail)

- New parser precedence: **Xiaomi → Zepp → Huawei → Garmin**.
- Xiaomi host set: `hlth.io.mi.com`, `region.hlth.io.mi.com`, `*.hlth.io.mi.com`,
  `watch.iot.mi.com`, `*.xiaomiwear.com`. Accept `http`/`https`; the parser is offline and never
  fetches the URL.
- Params: `mac` (required, 12 hex), `name` (optional, URL-decoded), `redir` (optional product id).
  Ignore `switch`/other params. No key/token is present.
- Exact owner QR must produce `QrPairingHint.Xiaomi("74:FB:17:05:30:DC", "Xiaomi Smart Band 10",
  "23039")`.
- `isLikelyVendorQr` returns `VendorQrBrand.XIAOMI` for a Xiaomi-host URL with a malformed MAC.
- `DevicesViewModel.selectMatch` matches the discovered device by MAC (exact, case-insensitive);
  if the device is not advertising yet, the existing 30 s targeted scan applies.
- The manual "Enter MAC address" flow remains vendor-agnostic; the driver's `recognize()` decides
  Xiaomi. QR only adds the vendor hint/prefill.
- Do not validate `redir=23039` against a catalog: the product list is server-driven; treat it as
  a display hint [I].

---

## 10. Updated user-facing texts

Driver credential descriptions (English; mirror in the UI where shown):

- `xiaomi.auth_token` — label "Xiaomi auth token (optional)"; description:
  "Created automatically when you sign in to your Xiaomi account and bind this band. You do not
  need Mi Fitness. A 32-hex token can still be pasted for recovery. After binding, the band works
  offline; this app never sends health data anywhere."
- `xiaomi.user_id` — label "Xiaomi account / local user id (optional)"; description:
  "Normally filled automatically. For a legacy MiWear V1 band only: the user id it was already
  bound with."
- `xiaomi.app_device_id` — label "Xiaomi app device id (optional)"; description unchanged
  ("only required by some firmwares during bind").

Driver errors:
- PSK with no session: "Sign in to your Xiaomi account once to bind this band. The account is
  used only for the bind; after that the band works offline."
- `f=18` error 7: "The band rejected Xiaomi's bind signature (error 7). The cloud response does
  not match this firmware; please capture the app log and report it."
- `f=19` error 7: "The band rejected the app's bind confirmation (error 7). The cloud key or OOB
  code did not match; try again or report it."
- `f=19` error 6: "The bind was cancelled on the band."
- `f=25` error code: "The band rejected the final bind result (code X)."
- `getBindInfo` error 1: existing text (unbind in Mi Fitness or factory reset) — keep.
- re-auth error 4: "This band no longer recognises the saved token (it was reset or bound
  elsewhere). Use 'Re-bind with Xiaomi account'."
- no network: "Connect to the internet once to sign in and bind; after that the band syncs
  offline."

UI strings (add to `values/strings.xml` + `values-vi/strings.xml`):
- `xiaomi_sign_in_title` = "Sign in to Xiaomi" / "Đăng nhập Xiaomi"
- `xiaomi_sign_in_explanation` = "Used once to bind this band. Unified Health never uploads your
  health data." / "Chỉ dùng một lần để bind band. Unified Health không tải dữ liệu sức khỏe lên."
- `xiaomi_sign_in_account`, `xiaomi_sign_in_password`, `xiaomi_sign_in_region` ("cn = mainland
  China; otherwise your country code, e.g. vn" / "cn = Trung Quốc đại lục; còn lại là mã quốc
  gia, ví dụ vn"), `xiaomi_sign_in_captcha`, `xiaomi_sign_in_2fa` ("Approve the login on your
  trusted device, then continue" / "Xác nhận đăng nhập trên thiết bị tin cậy rồi tiếp tục"),
  `xiaomi_sign_in_web_fallback`, `xiaomi_sign_in_package_denied` ("Xiaomi did not authorize this
  app for your account; try the web sign-in" / "Xiaomi chưa cấp quyền cho app này với tài khoản
  của bạn; thử đăng nhập bằng web"), `xiaomi_oob_title` ("Check your band" / "Kiểm tra band"),
  `xiaomi_oob_body` ("Your band should show %1$s. Tap continue only if the codes match." /
  "Band phải hiển thị %1$s. Chỉ bấm tiếp tục nếu mã khớp."), `xiaomi_rebind`, `xiaomi_sign_in_required`.

---

## 11. Real-band test checklist (owner: Galaxy S24 + Band 10)

Preconditions:
1. Band firmware unchanged; **unbind it in Mi Fitness or factory-reset it** (a band bound to Mi
   Fitness answers `getBindInfo` error 1). Force-stop Mi Fitness; keep it installed or uninstall
   it — the flow must work either way.
2. Install the debug build (`com.unified.health.debug`); phone has internet; Bluetooth on.
3. In Unified Health, unpair/forget the band if it is listed (clears stored credentials).
4. Start logcat (never paste secrets):
   `adb logcat -v time -s XiaomiDriver XiaomiLink XiaomiAuth XiaomiPskBind XiaomiCloud
   XiaomiPassport MultiVendorConnection | tee band10_bind.log`

Steps:
1. **C0 without the band:** open the debug "Xiaomi account self-test", sign in with the real
   account (region `vn`). Expected: "service token obtained". If captcha → solve; if 2FA →
   approve on the trusted device and continue; if 22009/401 → try the WebView sign-in.
   Record which step succeeded. **Do not proceed to product work if C0 fails both ways.**
2. Scan/pick the band (QR or list). Connect. Expected: sign-in prompt (or it proceeds if the
   self-test session is still alive).
3. Sign in; expect the app to probe `getBindInfo` (`verifyMode=1`, `oobMode=?`, model/SN/DID/
   deviceRandom logged as lengths/values, not secrets), call `bind/hello`, send `f=18`, call
   `bind/ecdh`, send `f=19`; if the band shows a 6-digit code, the app shows the same code and
   waits for "code matches".
4. Expect `bind/bind` success and `f=25` success; the app connects (auth 26/27), reads battery and
   time, and the device card shows Connected.
5. **Offline proof:** enable airplane mode (BLE may stay on; if not, turn off Wi-Fi/data only),
   force-stop the app, reopen, connect/sync. Expected: re-auth with the stored token, no network,
   sync works.
6. Sync a day; compare steps/sleep/HR with what the band shows/Mi Fitness previously showed.
7. Failure drills (each in a fresh attempt, unbind/reset as needed):
   - wrong password → clear error, retry;
   - captcha → image shown, wrong code rejected, right code accepted;
   - 2FA → notification URL opens, approve, continue;
   - region wrong (e.g. `us`) → observe the cloud error, change to `vn`, retry;
   - band bound to Mi Fitness → `getBindInfo` error 1 message; unbind/reset;
   - `f=18` error 7 → capture which hello fields were sent (model/mac/sn/did/random_d length) and
     report; do not retry more than twice;
   - band reset after a successful bind → reconnect error 4 → "Re-bind" → sign in → bind again.

What to report back to the coordinator: the C0 result, the full logcat file, `verifyMode`/
`oobMode`, which cloud call failed and its decrypted `code`/`msg`, the watch error code, and
screenshots of the sign-in/OOB/connected states. **Never** include the password, passToken,
ssecurity, serviceToken, cUserId, the 16-byte token, or full HTTP bodies.

Success criterion: steps 1–6 pass with no Mi Fitness interaction and airplane-mode re-auth/sync.

---

## 12. D-1225 draft (Vietnamese; Opus reviews before it goes into `docs/DECISIONS.md`)

```markdown
## Xiaomi Smart Band 10: tự bind bằng tài khoản Xiaomi trong app (D-1225)

- **D-1225** · 2026-11-29 · Xiaomi/MiWear — đổi phạm vi bind: app tự đăng nhập tài khoản Xiaomi
  của user rồi bind band (`verifyMode=1`), bỏ yêu cầu import token/HCI/root — **Tạm** (chờ kết
  quả trên band thật)

  **Bối cảnh**: D-1193/D-1217/D-1222 kết luận Band 10 thật trả `verifyMode=1` nên app phải import
  token từ Mi Fitness; owner chốt 2026-11-29: end user phải tự làm được — mở Unified Health,
  chọn/quét QR band, đăng nhập tài khoản Xiaomi khi được hỏi, app bind band; không cần Mi
  Fitness, không HCI, không root. Sau bind chỉ BLE local (re-auth bằng token 16 byte, không
  cloud). Import token từ Mi Fitness/HCI/root nằm ngoài phạm vi.

  **RE bổ sung (Mi Fitness 3.46.1)**: luồng PSK bind là `bind/hello` → `s7r f=18` (server
  pub/sign/random) → `bind/ecdh` → `s7r f=19` (HMAC device_key + OOB) → `bind/bind` →
  `s7r f=25` (AES-CCM bind result). Token 16 byte nằm trong `bb0.e` (plaintext BLE, không cần
  giải mã). `ha0` field 6 là `deviceRandom` (bytes), không phải reserved. `BindHelloInfo` dùng
  key `randomMac` (camelCase). Cloud API ký bằng `ssecurity` + RC4/SHA1 (`x24`), cookie
  `cUserId`/`serviceToken`, host `<region>.hlth.io.mi.com` + header `region_tag`. Passport login
  dùng `serviceLogin` → `serviceLoginAuth2` (MD5(password) uppercase + `_sign/qs/callback`) →
  STS `clientSign = Base64(SHA1("nonce=...&ssecurity"))` → `miothealth_serviceToken`.

  **Đánh giá lại D-1193**: đúng phần "cần serviceToken cho SID miothealth + ssecurity"; **sai/
  chưa chứng minh** phần "chỉ lấy được bằng khóa ký của Mi Fitness" — SDK Passport login không
  gửi chữ ký APK; chỉ có thể bị server chặn theo package (`22009`) hoặc risk control (STS 401).
  Đây là gate server-side (C0), không phải secret của vendor.

  **Quyết định**:
  1. Login native (username/password + captcha + 2FA notification) là chính; WebView fallback
     khi 22009/401/half-login. Trong WebView, `ssecurity` lấy bằng passToken → `serviceLogin` →
     STS native (không lấy từ JS).
  2. Không lưu password/passToken/ssecurity/serviceToken/cUserId; session chỉ trong RAM
     (`CloudBindSessionStore`); token band lưu vào `DeviceCredentialStore` (AES-GCM + Android
     Keystore). Sau bind xóa session.
  3. Network chỉ cho login + 3 API bind; host allowlist trong code; không gửi dữ liệu sức khỏe;
     sau bind không cloud.
  4. Không dùng vendor secret: không giả package/chữ ký Mi Fitness, không dùng
     `auth_key=rwelJuWBFJxmbMKD`/`U0WrPzABDoIaIaxn`; nếu server đòi danh tính Mi Fitness thì
     dừng nhánh đó và báo blocked.
  5. Local cloud emulation (tự sinh pub_s/sign_s) chỉ là thí nghiệm debug, parked trừ khi band
     chấp nhận self-signed server key.
  6. Sửa phạm vi D-803 cho đúng case này: không backend, không account feature, chỉ một bước
     bind một lần; D-1223 (khuyến nghị không làm password login unofficial) bị owner override
     cho case này; rủi ro ToS được ghi nhận và owner chấp nhận.

  **Verify**: unit test vector (cloud signer, PSK HMAC/CCM, protobuf, QR); bind thật trên Band
  10; re-auth + sync ở airplane mode; báo cáo logcat (không chứa secret).
```

---

## 13. Risks and open questions

1. **C0 is the only true blocker.** Will Xiaomi issue `miothealth` `serviceToken`/`ssecurity` to
   `com.unified.health`? Native login may be package-denied (22009) or half-login/STS 401. The
   WebView fallback may not help if the server insists on a browser session and the passToken
   cookie is not readable.
2. **C2:** Does the Band 10 accept the cloud's `sign_s` for a non-Mi-Fitness client? Error 7 would
   mean pinned/chain trust; then local emulation or nothing.
3. **`ha0.deviceRandom`**: must be present for `bind/hello`; real-band gate.
4. **`phone_id`**: Mi Fitness uses OAID; we use a persisted random id. Server may or may not care.
5. **Region/host**: `<region>.hlth.io.mi.com` and `region_tag` must match the account; the user
   picks the region; wrong region is a retryable error.
6. **OOB mode**: the real band's `oobMode` (0/1/2/3) is unknown; the UI must handle 1 (code
   dialog) and 3 (watch button); 0/2 auto.
7. **Immediate re-auth after bind**: may need a reconnect on some firmware; fallback message is
   designed to be recoverable.
8. **ToS/legal**: using Xiaomi's private Mi Fitness API with the user's own account/device is a
   gray area; owner explicitly requested it; D-1225 records it. Do not ship credential scraping or
   impersonation.
9. **Mi Fitness installed**: not required, but if installed it may hold the BLE link; force-stop
   it. A band bound in Mi Fitness must be unbound/reset first.
10. **Firmware updates** could change any of C2/C3; the token/re-auth path is stable but the bind
    is not guaranteed forever.

---

## 14. Corrections to existing material, and old-commit reuse

### 14.1 Old commit `73f44ec6d` (never merged; on local `main` only)

- **Reuse as-is:** `driver/xiaomi/.../cloud/XiaomiCloudSigner.kt` and
  `driver/xiaomi/.../crypto/Rc4Cipher.kt` (plus their tests). Verified against the existing
  `cloudPost`/`cloudGet` vectors; `java.util.Base64` is fine (minSdk 26). Update the signer KDoc
  ("cloud self-bind stays blocked") because it is now in scope.
- **Reuse with small changes:** `auth/XiaomiToken.kt` (hex parse/format) is correct but redundant
  with `core:ble.protocol.hexToBytes`; do not duplicate it unless the UI needs a formatter.
- **Do not reuse:** the old `XiaomiAuthMessages.kt`/`XiaomiAuthenticatorImpl.kt` PSK-less shape;
  current `proto/AuthMessages.kt` + `XiaomiAuthenticatorImpl` supersede them. The old
  `XiaomiCrypto.kt` is superseded by the current `crypto/XiaomiCrypto.kt`.
- **Wrong in the old docs:** token extraction from `Transfer.device.log` / `com.xiaomi.wearable`;
  `ha0` field 6 reserved; `random_mac` JSON key; "cloud self-bind blocked by signing key" as a
  proven fact (it was an inference). Fix via DeepSeek (§7 T-D4).

### 14.2 Protocol-doc corrections to apply (via DeepSeek, not Sonnet)

- §7.1 `ha0` table: field 6 = bytes `deviceRandom`.
- §7.3 step 2: `randomMac` (camelCase) in `BindHelloInfo`; `mode` = verifyMode; `phone_id` =
  OAID/unique id; `node_id` empty; `random_d` = Base64(deviceRandom).
- §7.3 step 4/5: `device_key` is Base64; `bind_key` is a raw string (send its UTF-8 bytes);
  `oob_code` is formatted `%06d`.
- §7.3 order: cloud `bind/bind` happens **before** the watch `f=25` bind result.
- §7.3 step 6: token is `bb0.e`, no decryption.
- §8.1/8.2: Passport flow (serviceLogin → serviceLoginAuth2 → STS `clientSign`), cookie names
  (`cUserId`, `serviceToken`, `locale`, `region_tag`), region host rule.
- §8.5: replace the blocker text with the C0/C1/C2 gate framing and the no-secret conclusion.
- D-1193/D-1222: annotate that the in-app cloud bind supersedes the "token import only" scope
  (D-1225).

---

## 15. Definition of done

- C0 passes (native or WebView) with the owner's account.
- Real Band 10 binds end-to-end from the app, no Mi Fitness, no HCI/root.
- Airplane-mode reconnect + sync works with the stored token; no cloud after bind.
- Unit tests green: `:core:model`, `:core:ble`, `:core:data`, `:feature:devices`,
  `:driver:xiaomi`; lint green; app compiles.
- No secret in any log or crash message; host allowlist in both HTTP clients.
- D-1225 + protocol/brief/doc corrections applied and reviewed.
- If C0/C2 fails: a clear, honest report to the owner with the exact failure branch; no
  workaround that extracts/impersonates vendor credentials.
