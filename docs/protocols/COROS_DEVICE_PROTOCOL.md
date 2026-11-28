# COROS Android 4.11.8 — BLE device protocol (direct watch connection)

**History.** 2026-11-29: sync data index/ack, record entries, FieldValue, block-129 trailer, daily corrections.
2026-11-28 (later): folded A2 helper resolutions and the native daily grammar (spec C).
Versions of this document before 2026-11-28 were reconstructed from `strings`/class inventory
only (the APK is shell-wrapped) and concluded that command IDs, frame layouts and method bodies were
unrecoverable. That conclusion is superseded by **D-111**: 15 hidden DEX images were rebuilt and 56
protobuf descriptors extracted (method and artifacts: `docs/re-evidence/coros/recovery-2026-11-28.md`).
Everything below is read from decompiled code and schemas. The strings-only analyses
(`docs/analysis/COROS_CONNECTION_ANALYSIS.md`, `docs/analysis/COROS_AUTH_CRYPTO_ANALYSIS.md`) are kept
only as history and are not authoritative; stale claims such as "no command ids recoverable", the guessed
MTU 247 and "OS bond required" are dropped.

> **Scope.** How the COROS 4.11.8 Android app (`com.yf.smart.coros.dist`, versionCode 411080300) finds,
> connects to, binds and syncs with a watch over BLE — the V2 watch protocol (`YfBtProtocolV2`). V0/V1/V3
> are described only as far as needed to recognise and avoid them. Purpose: interoperability for
> `unified_health_app`.
>
> **Citation notation.** `[V]` = read from recovered bytes/decompiled source; `[I]` = inference, not
> literal. Evidence paths are under `rea-output/coros/` (outside this git repo):
> `jadx-recovered/dex9/sources/` (dex9), `jadx-recovered/dex11/sources/` (dex11), `native/protos/`
> (regenerated schemas), `recovered_7.dex` / `recovered_8.dex` (single-class jadx dumps),
> `recovered_constants.md` (constant tables), the distilled specs `spec/A2_helpers.md` (transport
> helpers) and `spec/C_daily_native.md` (native daily grammar), and the settled sync Q&A in `spec/qa/`
> (`sport_index_ack.log`, `record_entry_identity.log`, `ts_block124_variant.log`,
> `ts_block129_trailer.log`, `fieldvalue_check.log`). Line numbers refer to the recovered
> sources. Native citations in spec C are ELF file virtual addresses (Ghidra address = VA + `0x100000`).

---

## 1. Scan and device recognition

- The app does **not** use `ScanFilter`, service-UUID filtering or manufacturer data for watches. The BLE
  scanner calls `BluetoothLeScanner.startScan(filters, settings, callback)` with the filter list created
  empty and never populated, `scanMode = 2` (`SCAN_MODE_LOW_LATENCY`) and `callbackType = 1`
  (`CALLBACK_TYPE_ALL_MATCHES`) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/scanner/a.java:117,257-279`.
- Every `ScanResult` becomes `ScannedDevice{device, rssi, timestamp, advertised}`; the raw advertisement
  is parsed by `BleAdvertisedData` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/scanner/a.java:205-217`.
- `BleAdvertisedData` walks AD structures and keeps 16-bit service UUIDs (AD types 0x02/0x03), 128-bit
  service UUIDs (0x06/0x07) and the complete local name (0x09); the parsed name is stored in
  `BleAdvertisedData.b` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/scanner/BleAdvertisedData.java:30-73`.
- Display/recognition name resolution order: cached name → advertised name (AD 0x09) →
  `BluetoothDevice.getName()` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/scanner/ScannedDevice.java:54-90`.
- Device identity is decided **by name**, not by UUID: `YfBtDeviceType.Companion.b(name)` normalises the
  name, matches it against per-type prefix lists first and model lists second (first type wins; order only
  matters for duplicate strings such as `Coros`); unmatched names become `NULL`. Matching is
  **`equalsIgnoreCase`, not `startsWith`** — a bare `PACE` does not match `PACE 2`. Normalisation: trim;
  remove `" - Find My"`; truncate at the last `"COROS"` when its index > 0; then drop the last
  space-delimited token only if it parses as hex (`PACE 2 A1B2C3` → `PACE 2`)
  [V] `rea-output/coros/spec/A2_helpers.md` §7,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceType.java:73-143,799-819`.
- Static type table (type id → name prefixes / models), key rows
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceType.java:147-220`:
  `COROS_PACE`=9 (`PACE`, `COROS PACE`), OMNI=11, LINX=13, B13/APEXs=14, B15/APEX=15, B16/VERTIX=16,
  B17/VERTIX R·APEX PRO=17, HA05/06/07 SafeSound=18-20, FD01/POD=21, B18/PACE 2=22, B19/VERTIX 2=23,
  M1D/KIPRUN 500·GPS 500=24, B20/APEX 2 Pro=25, B21/APEX 2=26, FD05/POD 2=27, BY01/LYNX·DURA=28,
  HR31=29, FD02=30, FD03=31, B15D/GPS 900=32, S501/HYDROP=39, OTHER=100. Full exact prefix/model
  strings are in `rea-output/coros/spec/A2_helpers.md` §7.
- `kind` distinguishes device classes: 0 = watch, 1 = helmet/SafeSound, 2 = pod/sensor
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceType.java:432-451`.
  Only an already-connected device is auto-created from a system connection broadcast, and only for
  `kind == 1` [V] `rea-output/coros/jadx-recovered/dex11/sources/com/yf/smart/weloopx/core/model/bluetooth/j.java:22-56`.
- Driver consequence: recognise watches by name prefix; service UUIDs are only a post-connect check
  [V/I]. Our driver (`driver/coros`, v1) accepts only names starting with `COROS`
  (`CorosDriver.NAME_PREFIXES = ["COROS"]`) — the vendor app's table also has bare prefixes/models
  (`PACE`, `VERTIX`, …) but those are ambiguous with other vendors, so the driver stays conservative.

## 2. GATT layout and protocol versions

`YfBtDeviceContext.i0` lists the protocol classes in trial order `{wc.a, YfBtProtocolV2, pc.i, nc.a}`
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceContext.java:46`.
Their `getProtocolVersion()` values are 3, 2, 1, 0 respectively — note `pc.i` is **V1**, not V3; the V3
class is `wc.a`, so the trial order is V3 → V2 → V1 → V0
[V] `rea-output/coros/jadx-recovered/dex9/sources/wc/a.java:203-205`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:859-862`,
`rea-output/coros/jadx-recovered/dex9/sources/pc/i.java:301-304`,
`rea-output/coros/jadx-recovered/dex9/sources/nc/a.java:121-123`.
The transport version is chosen purely by which class accepts the discovered GATT layout (§3). The
watch's firmware protocol version is a separate value fetched later from the device profile exchange
(cmd 176, type 4) and only gates features [V] §3 step 9.

| ver | class | service UUID | write char | notify char | notes |
|---|---|---|---|---|---|
| 0 | `nc.a` | `00001530-1212-efde-1523-785feabcd123` | `00001532-…` | `00001531-…` | Nordic DFU [V] `rea-output/coros/jadx-recovered/dex9/sources/nc/a.java:20-22,105-113` |
| 1 | `pc.i` | `6E400001-B5A3-F393-E0A9-77656C6F6F70` | `6E400002-…-6F6F70` | `6E400003-…-6F6F70` | same UUIDs as V2 command channel, different stack [V] `rea-output/coros/jadx-recovered/dex9/sources/pc/i.java:32-34,260-267` |
| 2 | `YfBtProtocolV2` | see V2 map below | | | watch protocol [V] |
| 3 | `wc.a` | `c7be0001-f019-749e-1c4f-0a8d000054f5` | `c7be0002-…` (declared, unused) | `c7be0003-…` | helmet/accessory only [V] `rea-output/coros/jadx-recovered/dex9/sources/wc/a.java:96-104,137-200` |

V2 service map (field names from `GattCallbackV2` statics)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1195-1251`:

| set | service | write (central→watch) | notify (watch→central) | role |
|---|---|---|---|---|
| `s/t/u` | `6E400001-B5A3-F393-E0A9-77656C6F6F70` | `6E400002-…-6F6F70` (`t`) | `6E400003-…-6F6F70` (`u`) | **required** command channel; default cmd send/receive [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1196-1204`, `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:78-79` |
| `y/z/A` | `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` | `6E400002-…-DCCA9E` (`z`) | `6E400003-…-DCCA9E` (`A`) | **required** data channel (sync/file transfer) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1214-1222`, `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:80-81` |
| `v/w/x` | `6E400001-B5A3-F393-E0A9-77757C7F7F70` | `6E400002-…-7F7F70` (`w`) | `6E400003-…-7F7F70` (`x`) | optional alternate command channel; special 3-byte framing (§5) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1205-1213` |
| `B/C/D` | `ADF70001-6B99-45E9-98E6-DF67A4C3D291` | `ADF70003-…` (`D`) | `ADF70002-…` (`C`) | **POD channel** (log label "POD"; constant dump calls it DFU — evidence favours POD) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1223-1231,1498-1499`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j2.java:12-50`, `rea-output/coros/jadx-recovered/dex9/sources/uc/t1.java:500-551` |
| `E/F/G/H/I` | `DC522617-9A51-4BBF-B0E0-D3C538B30C60` | `3DEB5DDB-…` (`G`), `92A5F7A4-…` (`I`) | `B5114592-…` (`F`), `0997735B-…` (`H`) | voice assistant [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1232-1246`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:313-356` |
| battery | `0000180F-…` | — | `00002A19-…` | standard battery notifications [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/x0.java:22-27`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1565-1568` |

Required-layout rule: `YfBtProtocolV2.f()` returns true only when it found service `s` with both `t`
and `u`, **and** service `y` with both `z` and `A`. The alternate command service `v/w/x` and all other
channels are optional additions to the write/notify lists
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:245-358`.

Write type / CCCD behaviour:

- Every characteristic in the write list is set to `WRITE_TYPE_NO_RESPONSE` (`setWriteType(1)`); on
  API 33+ writes use `writeCharacteristic(ch, value, 1)`, i.e. frames are written without response
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1522-1525`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/util/h.java:211-227`.
- Notifications are enabled with CCCD `00002902-…` and `ENABLE_NOTIFICATION_VALUE`, synchronously,
  waiting up to 2000 ms per descriptor write
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/j.java:104-149`.
- Service-changed is enabled separately on `00001801-…`/`00002A05-…` with `ENABLE_INDICATION_VALUE`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceContext.java:508-533`.
- Enable order = the order characteristics were added in `f()`, which follows the discovered service
  list (no sorting); battery 2A19 is enabled after the loop
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:245-357`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1530-1568`.
  Each enable is awaited before the next
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/j.java:119-130`.

Payload size `N`:

- `YfBtDeviceContext.N` starts at 20 and is copied into every transaction as the packet size
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceContext.java:342`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:641-643`.
- On `onMtuChanged`, if status == 0 and `mtu - 3 >= 20`, `N = mtu - 3`; otherwise N is unchanged
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/h0.java:340-359`.
- **No `requestMtu` call exists anywhere in the recovered stack** [V] (absence in dex9/dex11); N stays
  20 unless the OS/watch negotiates an MTU on its own [I]. The bond response also carries `ble_mtu`; when
  `version >= 3` and `ble_mtu > 0` the app sets `N = ble_mtu * 20`, else leaves N
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:153-175`.
  The `*20` unit is unexplained (see Open questions).
- Bulk-transfer block size `P = 4096` default, or `(block_size_ratio + 1) * 4096` from settings
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceContext.java:343`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/x0.java:183`.

## 3. Connection sequence, end to end

1. **connectGatt**: `remoteDevice.connectGatt(context, autoConnect, callback, 2)` — transport 2 =
   `TRANSPORT_LE`; `autoConnect` is true only when a platform helper is true and the retry index is > 0,
   i.e. reconnects use autoConnect, first attempts do not
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/m1.java:1207-1237`.
2. **Service discovery** is the OS's automatic discovery after connect. On success the outer protocol
   callback (`h0`) posts service processing; on failure the GATT is dropped/reconnected
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/h0.java:459-479`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/y1.java:172-188`.
3. **Protocol selection** (`protocol/d0.java`): for each class in trial order it instantiates the class,
   logs `加载协议 v <n>`, then calls `f(ctx)` (GATT layout check) and, if true, `d(ctx)` (protocol
   on-load). The first class whose `f()` **and** `d()` both return true becomes active; if all fail it
   refreshes the GATT and disconnects. This is the whole *transport* version detection — there is no
   transport-version request and no `protocolSelected` command; firmware version is fetched separately in
   step 9 [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/d0.java:117-138,165-204,374-382`.
4. **V2 on-load / `InitializeProtocol`** (`YfBtProtocolV2.d()`): calls `GattCallbackV2.o(ctx)`; if that
   fails the protocol is unloaded; otherwise it creates the transaction context (`uc.t1`), registers
   passive protocols (`g()`), marks itself loaded and posts `onTransactionsReady`
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:150-228`.
   In the connector state machine this is `InitializeProtocol`, whose success produces `ProtocolInited`
   and `ble_ready` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/m1.java:830-886`.
5. **GattCallbackV2.o()** does, in order: set every write characteristic to no-response and two tuning
   fields (`i = 10`, 240 on `Le X620`; `j = i3.b()`); enable notifications on every notify
   characteristic (awaiting each CCCD write); enable battery 2A19 notifications if the service exists;
   optionally read the data notify characteristic A and wait 1 s when the peer is already bonded; create
   the `DeviceWriteScheduler`
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1513-1623`.
   N is reset to 20 just before the protocol trial
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/d0.java:107`.
6. **Passive handlers registered** in `g()`: command 8 background/time reply, battery 2A19 →
   `ON_BATTERY_LEVEL`, POD data on characteristic C → `ON_POD_DATA`, HR/data parser `l2`, plus app-level
   event handlers (find phone, music, weather, EPO, …)
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:361-857,673-726`.
7. **No characteristic write during init.** The first write is one of: a passive reply to a watch-initiated
   command 8 (`BACKGROUND`) with a 7-byte time payload `utc u32 LE | f u8 | d u8 | 12h-flag u8`, where
   `utc` is **device-epoch seconds** (`unix − 1388534400`, +500 ms rounded), `f = UTC-offset minutes / 30` and
   `d = UTC-offset minutes / 15` (signed 8-bit, current offset incl. DST; `f` is sent first). Example,
   2025-11-28T08:00Z at UTC+7: frame `08 00 00 FC 65 16 0E 1C 00 A1`
   (10-byte frame incl. checksum) [V] `rea-output/coros/spec/A2_helpers.md` §§2, 4,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/t.java:19-35`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/m0.java:41-64`; or the first queued app command, which
   in the bind flow is **CONNECT_BOND, cmd 0xA5** (§4)
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:222-230`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j1.java:1920-1928`.
   The code does not fix which happens first [I].
8. **Session ready**: connector READY/`ble_ready` is emitted when `d(ctx)` succeeded (protocol loaded)
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/m1.java:864-886`.
   Normal commands stay blocked until the bind flow sets `uc.t1.p = true` on a successful CONNECT_BOND
   response [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:177-186`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/t1.java:151-160`. This second flag is the practical
   "command-ready" point.
9. **Device (firmware) protocol version**: after a successful bind the app sends cmd 176 (0xB0) with type
   list `{0,1,2,4}`; the reply is a sequence of `[type u8][len u8][value]`, where type 4 is a u16 LE
   protocol version (type 0 sport types, 1 feature chars, 2 feature bits). `profile.protocolVersion` sets
   `YfBtDeviceContext.a0` and only gates features, never transport selection
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:133-155`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/w0.java:45-47`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/c1.java:16-67`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:1205-1209`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/YfBtDeviceProfile.java:12`.
10. **Bonding (OS pairing)**: the V2 watch path **never calls `createBond`** [V] (absence in
    dex9/dex11 watch flow). The only call is the legacy connector's pre-connect check for bond state 10
    (`BOND_NONE`), followed by a bond-broadcast wait
    [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/a.java:394-411`.
    A pairing queue helper exists
    [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/util/BluetoothPairingRequest.java:25-110`
    but its caller is not recovered [I]. See D-113 (revising D-105): `bond = false` for V2, provisional
    until a real watch confirms.

## 4. App-level bind / auth

### 4.1 CONNECT_BOND (cmd 165 = 0xA5)

The bind request is a `YfBtSystemBond` javolution struct, filled by the app and sent as a normal V2
command [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:160-230`.
Field order is the struct-registration order (declaration initializers, then constructor body); widths
are the constructor arguments. Every `YfBt*` struct extends a javolution base with
`LITTLE_ENDIAN`, `isPacked() = true` (no alignment padding; a u32 may start at any offset) and bit fields
packed **LSB-first** within the word [V] `rea-output/coros/spec/A2_helpers.md` §5,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBond.java:10-41`.

| off | size | field | source / meaning |
|---|---|---|---|
| 0 | 1 | `phone_type` | 1 = Android, 0 = iOS [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:182-184` |
| 1 | 4 | `bond_id[4]` | **CRC-32/MPEG-2** of the numeric userId as **u64 LE**: width 32, poly `0x04C11DB7`, init `0xFFFFFFFF`, no reflect-in/out, no final XOR (`CRC("123456789") = 0x0376E6E7`). Default layout is the CRC as **u32 LE**; the legacy PACE branch (PACE with firmware < `V 1.35`) writes it **u32 BE** into a 16-byte zero buffer and keeps the first 4 bytes. Worked vector: userId `1` → `93 67 A5 32` [V] `rea-output/coros/spec/A2_helpers.md` §1, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/param/YfBtParamConfig.java:83-126`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:190` |
| 5 | 4 | `utc_count` | **device-epoch seconds** = Unix − 1388534400 (2014-01-01T00:00Z) [V] `rea-output/coros/spec/A2_helpers.md` §5, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:191` |
| 9 | 1 | `time_zone` | `d1.d()` = signed **quarter-hours** (UTC-offset minutes / 15), current offset incl. DST [V] `rea-output/coros/spec/A2_helpers.md` §2, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:193` |
| 10 | 1 | `language` | `0` Chinese, `1` English, `2` Italian, `3` French, `4` Spanish, `5` German, `6` Indonesian; **no Vietnamese value exists**; vendor default `1` [V] `rea-output/coros/spec/A2_helpers.md` §6, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/DeviceLanguageType.java:15-21,37-47` |
| 11 | 1 | packed flags | bit0 `time_format`, bit1 `metric_inch`, bit2 `activate`, bit3 `defaultmap`, bit4 `ignore_bond`, bit5 `support_auth` (set to 1), bits6-7 `temp_reverse` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBond.java:33-39`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:195-200` |
| 12 | 4 | `custom_info` | user `dataCollectSwitch` mask, vendor default **7** (`YfBtParamConfig.deviceSettings`); some configurations OR bit22 (`0x400000`) [V] `rea-output/coros/spec/A2_helpers.md` §6, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:200` |
| 16 | 1 | `cmd_reverse`(7) + `is_check_cmd`(1) | bits 0-6 zero; `is_check_cmd` is bit 7, set to 1 (checksums on) [V] `rea-output/coros/spec/A2_helpers.md` §5, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBond.java:40-41`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:196` |

Size is **17 bytes** [V] `rea-output/coros/spec/A2_helpers.md` §5 (the frame adds `[cmd,0]` and the
trailing checksum). `YfBtSystemBondPod2` appends one `bond_count` byte;
`YfBtSystemBondAuth` additionally appends a `YfBtAuth` struct (7-byte header [I]) and, if present, the
raw auth blob [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBondPod2.java:8-12`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBondAuth.java:6-9`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:200-212`.

### 4.2 Bind response

`YfBtResultSystemBond` is a **17-byte payload**, not a `protocol_ret`-prefixed response: the parser takes
the bytes after the 2-byte `[cmd,0]` frame header and zero-pads to struct size
[V] `rea-output/coros/spec/A2_helpers.md` §5,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/result/YfBtResultSystemBond.java:10-56`,
`rea-output/coros/jadx-recovered/dex9/sources/uc/b1.java:14-58`.

| off | field |
|---|---|
| 0 | bits 0-3 `bond_state`, bits 4-7 `version` (low nibble first) |
| 1-6 | `ble_mac[6]`; the app renders it reversed (index 5 → 0) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:90-100` |
| 7-14 | union `u` (8 B): `setting` = systemSwitch u32 + EPO 4 B; or `userid` u64 LE; or `authState` = `key_crc16` u16 @7, flags byte @9 (bit0 `key_exist`, bit1 `type`, bit2 `need_random`, bits3-7 reserve), `reason` @10, `random` u32 @11 |
| 15-16 | one LE u16 word: `vendor_id` bits 0-5, `vendor_lock_mode` bits 6-7, `vendor_lock_state` bit 8, `ble_mtu` bits 9-13, `res_ota` bit 14, `is_check_cmd` bit 15 |

`bond_state` values: -1 BEFORE_BIND, 0 RECOVERY, 1 SUCCESS, 2 BOND_BY_OTHER, 3 UNACTIVATED, 4 UN_AUTH,
5 AUTH_FAILED, 6 NOT_PAIRED
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/DeviceBindState.java:57-84`.
(-1 cannot be encoded in 4 bits; wire value 15 decodes to null [I].)

After **any** CONNECT_BOND response, frame checksums are set to `is_check_cmd == 1` for the rest of the
session [V] `rea-output/coros/spec/A2_helpers.md` §3.1,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:77-87`.
`version >= 3` and `ble_mtu > 0` set `N = ble_mtu * 20` (§2); SUCCESS sets `t1.p = true` and releases the
command queue [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:153-186`.

### 4.3 Authentication (only when the watch already holds/asks for a key)

- `REQUEST_AUTH_RANDOM` sends **cmd 196 (0xC4) with payload `{0x00}`**; `SEND_AUTH` sends **cmd 196 with
  payload `{0x01} + YfBtAuth + authBlob`** [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:1643-1649,2277-2284`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j1.java:2757-2765`.
- `YfBtAuth` is a 7-byte header [I]: `tag u8`, `len u16`, then a packed u32 of `signature_len`(9 bits),
  `userid_len`(4), `pkn_len`(9), `pke_len`(4), `sign_key_type`(1), `has_random`(1), `reserve`(2),
  `compress_mode`(2) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtAuth.java:11-21`,
  packing order [I]. The signature/user-id/random blob is appended after the header
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2279-2283`.
- The challenge `random` and flags `need_random`, `key_exist`, `key_crc16`, `type`, `reason` come from the
  CONNECT_BOND response `authState`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:132-151`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtAuthState.java:11-21`.
  The user id is the numeric COROS account id as u64 LE
  [V] `rea-output/coros/jadx-recovered/dex11/sources/com/yf/smart/weloopx/core/model/feature/FeatureModelImp.java:1469-1478,1766-1772`.
- Signing variants (dex11 `FeatureModelImp`):
  - **keyType 0**: RSA `SHA256withRSA` over `random u32 LE + userId u64 LE`, with the **per-user
    PKCS#8 private key** held in `CacheUserKey`/`UserKeyGroup` (account-managed, not app-embedded [I]);
    blob = signature + userId (+random only if `need_random`); `sign_key_type = 1`
    [V] `rea-output/coros/jadx-recovered/dex11/sources/com/yf/smart/weloopx/core/model/feature/FeatureModelImp.java:1798-1833,4077-4081`.
  - **keyType 1**: `AES/CBC/NoPadding` over `SHA-256(random + userId + reversed MAC[6])`, key = server
    key modulus bytes, IV = server key exponent bytes; blob = ciphertext + userId + optional random.
    Its key material is `EncryptUtil.getABuffer()/getBBuffer()`, i.e. `native` methods in `libw4-jni`
    [V] `rea-output/coros/jadx-recovered/dex11/sources/com/yf/smart/weloopx/core/model/feature/FeatureModelImp.java:1834-1888,3970-3972`,
    `rea-output/coros/jadx-recovered/dex9/sources/com/yf/encrypt/EncryptUtil.java:16-49`.
  - "Sending" state (key not yet on device): blob = server `assignArray` + userId (+random)
    [V] `rea-output/coros/jadx-recovered/dex11/sources/com/yf/smart/weloopx/core/model/feature/FeatureModelImp.java:1773-1795`.
- There is **no cloud token in the BLE protocol**; credentials are the user key (or the native vendor key)
  plus the device challenge [V/I].

**Driver constraint:** keyType 1 cannot be implemented (vendor secret in native code); keyType 0 requires a
user-supplied COROS account key/private key. A first bind of an unbound watch (SUCCESS without authState)
needs no key material [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:110-126`,
but this is device- and account-state dependent [I]. v1 of the driver supports unbound or factory-reset
watches only; BOND_BY_OTHER (2), UN_AUTH (4) and AUTH_FAILED (5) fail with a Vietnamese instruction to
unbind in the COROS app or reset the watch (D-113).

## 5. Command framing

### 5.1 Frame layout

The app fragments payloads into `N`-byte packets (`N` from §2) but uses three framings:

A. **Command writes** (`sendCmd`, used on `t` and the optional voice channels; **not** on `w` and not on
   the bulk data channel): with packet size
   `N`, let `c = N-2` and `L = ceil((len(payload) + ck) / c)`, where `ck = 1` when checksums are on and
   `0` otherwise. Packet *i* = `[cmd u8][remaining u8][payload chunk ≤ c]`; `remaining` starts at
   `L-1` and decrements to `0` on the last packet. There is no sequence number and no
   first/continuation flag — only `remaining` distinguishes packets. The checksum is computed **once
   per message over the original payload bytes only** (not cmd/remaining), `sum(byte & 0xFF) & 0xFF`
   with init 0, and appended **only to the last packet** after the remaining payload bytes. Empty
   payload: `[cmd][0x00]` on a normal channel; the single byte `[cmd]` on data-write channel `z`;
   `[cmd][0]` on `w`. Checksums default **on** (`GattCallbackV2.l = true`); after any CONNECT_BOND
   response `l = (is_check_cmd field == 1)`. Consequence of `ck` inside the ceil: an 18-byte payload
   with checksums on and `N=20` produces **two** packets (`[cmd][1][18]` + `[cmd][0][sum]`), not one
   [V] `rea-output/coros/spec/A2_helpers.md` §3.1,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1907-2001,97`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:810-833`.
B. **Special command channel `w`** (`6E400002-…-7F7F70`): `[cmd u8][remaining u8][seq u8][payload chunk]`,
   chunk = `N-3`, no checksum. `seq = (k & 0x7F) | 0x80` on the first packet and `k & 0x7F` on
   continuations; `GattCallbackV2.k` starts at -1 and is never incremented, so the real values are
   `0xFF` first and `0x7F` after [V] `rea-output/coros/spec/A2_helpers.md` §3.1,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1914-1952,96`.
C. **Bulk data writes** (`sendData`/`sendPodData`, used on `z` and POD `D`): exactly `N`-byte fragments
   from `je.a.c(N, headerByteCount, payload)`; the first 0-3 bytes are filled by `applyValueIndex()` per
   the device-negotiated `supportIndex`, with no cmd, countdown or checksum
   [V] `rea-output/coros/spec/A2_helpers.md` §3.3,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:399-425,912-960`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/t1.java:500-551` (`je.a.c` itself is not recovered).
   Header bytes per `supportIndex` (bit0 = supportPkgIndex, bit1 = supportCmdAndFileIndex, from the
   cmd-124 reply):

   | supportIndex | per-fragment header |
   |---:|---|
   | 0 | none |
   | 1 | `[pkgIndex % Q]` |
   | 2 | `[i][dataIndex % 255]` |
   | 3 | `[i][pkgIndex % Q][dataIndex % 255]` |

   `Q` = packets per block for send; RX validates the packet counter modulo `R` (from the cmd-124
   reply) and the data index, dropping packets whose `pkgIndex ≠ receivedCount % R` or `dataIndex`
   does not match. Headers are written into **every** fragment. A data ACK is an empty cmd 124 every
   `R` packets, or cmd 124 + block-header payload when `supportCmdAndFileIndex` is set
   [V] `rea-output/coros/spec/A2_helpers.md` §3.3,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:973-1045`.

Reassembly of command notifications (`uc.k1.receiveCmd`): keyed by `cmd = byte 0`. `len <= 2` is
delivered as-is (no cache, no checksum). `byte1 != 0` appends bytes 2.. to a per-cmd buffer created with
prefix `[cmd, 0]`; the nonzero value itself is never validated. `byte1 == 0` is the final packet: with no
cached buffer, deliver raw when checksums are off **or cmd == 165**, else strip the last byte; with a
cached buffer, append bytes 2..len-3, recompute the sum over `buffer[2..]`, compare with `b[len-1]`,
deliver on match, otherwise log `checkSum error` and kill the transaction (passive transactions ignore
it). The `cmd == 165` exemption exists **only** in the no-cache path (bond responses fit one packet)
[V] `rea-output/coros/spec/A2_helpers.md` §3.2,
`rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:781-834`. A `C2 00 01…` notification is
suppressed only inside the hex-logging helper; it is still dispatched and then dropped because no V2
transaction registers cmd 194 (`0xC2`). The vendor app never replies to it; its meaning is unresolved
[V] `rea-output/coros/spec/A2_helpers.md` §8,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1468-1473,1626-1653`.

### 5.2 ACK and response matching

V2 has **no separate ACK frame type**. Every device response is a normal frame on the same command id:

- Simple transactions (`uc.y0`, most commands) treat buffer index 2 (first byte after `[cmd,0]`) as
  `protocol_ret`; `1` = success, any other value = failure
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2953-2975`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/GenericMasterCommandRequest.java:65-76`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:190-210` [I on the `c()` helper identity].
- The generic master command (outer cmd 204) parses the payload after the 2-byte frame header as protobuf
  `BleCmdPb.SlaveAck{ack_list{cmd, protocol_ret, extra_data}}`; consumers such as HR broadcast treat the
  matching inner command with `protocol_ret == 1` as success
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/GenericMasterCommandRequest.java:61-76,205-248`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:190-210`.
- The `ACK_HEADER_SIZE / ACK_TYPE_OFFSET / ACK_OPS_OFFSET` constants belong to specific sport-config
  requests (`YfBtGetCurrentTrainingRequest`, `YfBtResetSportButtonRequest`,
  `YfBtResetSportMultiTaskRequest`), not to a transport ACK: `ACK_TYPE_OFFSET=3`, `ACK_OPS_OFFSET=4`,
  `ACK_SIZE=5`, indexing the response payload body
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/YfBtResetSportButtonRequest.java:19-21,88-120`,
  `rea-output/coros/recovered_constants.md`.

### 5.3 Worked byte examples (checksum on — pre-bind default `l=true`, N=20)

All example checksums are the 8-bit sum of the payload bytes; the default is cited at
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:97`.

1. `GET_CHARGING_STATE` (cmd 163 = 0xA3), empty payload: `A3 00`
   [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:1456-1458`.
2. `SYNC_TIME` (cmd 140 = 0x8C), 9-byte payload
   `utc u32 LE | f u8 | d u8 | timeFormat u8 | ms u16 LE`, where `utc = Unix − 1388534400`
   (device epoch), `ms = now_ms % 1000`, `timeFormat = 1` for 12-hour (0 for 24-hour), and the timezone
   bytes are `f` (half-hours) **then** `d` (quarter-hours). For 2025-11-28T08:00:00Z
   (`utc = 1764316800 → 0x1665FC00`, UTC+7 → `f=0x0E`, `d=0x1C`, 24 h, ms 0):
   `8C 00 00 FC 65 16 0E 1C 00 00 00 A1`
   [V] payload builder `rea-output/coros/spec/A2_helpers.md` §4,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/n0.java:95-106`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2269-2274`.
3. HR broadcast enable (outer cmd 204 = 0xCC, payload = protobuf `MasterSend` with inner cmd 205):
   `CC 00 0A 07 08 CD 01 12 02 08 01 04`
   (= `MasterSend{send_list=[{cmd:205(0xCD), extra_data:HrmBroadcastSwitch{onoff:1}}]}`)
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:71-75`,
   fields `rea-output/coros/jadx-recovered/dex9/sources/com/yf/coros/blecmd/BleCmdPayloadPb.java:30-35`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/coros/blecmd/BleCmdDefPb.java:19-20`.
4. Its ACK (device→phone, same outer cmd): `CC 00 0A 05 08 CD 01 10 01 F6`
   (= `SlaveAck{ack_list=[{cmd:205, protocol_ret:1}]}`)
   [V] schema `rea-output/coros/jadx-recovered/dex9/sources/com/yf/coros/blecmd/BleCmdPb.java:2105-2210`,
   field numbers `rea-output/coros/recovered_constants.md`.
5. CONNECT_BOND (cmd 165 = 0xA5), userId `1` → `bond_id = 93 67 A5 32` (§4.1), UTC
   2025-11-28T08:00Z → device `0x1665FC00`, tz 0x1C, language 1 (English), 24 h + metric flags 0x20
   (support_auth), custom_info 7, is_check_cmd=1:
   `A5 00 01 93 67 A5 32 00 FC 65 16 1C 01 20 07 00 00 00 80 0D`
   [V] `rea-output/coros/spec/A2_helpers.md` §5; layout §4.1; checksum by §5.1.

Fragmentation and small-payload examples (`N = 20`, checksum on unless stated)
[V] `rea-output/coros/spec/A2_helpers.md` §3.4,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1962-1995`:

- 3-byte payload `11 22 33`, cmd `0x90`: on → `90 00 11 22 33 66`; off → `90 00 11 22 33`.
- 18-byte payload with checksum on: two packets, `[cmd][1][18]` + `[cmd][0][sum]` (20 + 4 bytes).
- 30-byte payload on channel `t`: `[cmd][1][18 bytes]` then `[cmd][0][12 bytes + checksum]`
  = 20 + 15 bytes.
- 50-byte payload `00..31` (`00`=0, `31`=49), cmd `0x90`, `c=18`, `L=3`:
  `90 02 00 01 … 11` (20 B) · `90 01 12 … 23` (20 B) · `90 00 24 … 31 C9` (17 B), where
  `C9 = sum(0..49) & 0xFF`.

### 5.4 Timeouts, retries, write serialisation

- Default command timeout 5000 ms (`YfBtCmdConfig` default); time sync overrides only `repeatCount=3`,
  send threshold 3000 ms and validity 500 ms, keeping the 5000 ms read timeout
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/YfBtCmdConfig.java:11-42`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2269-2274,2880-2905,2989-2999`.
- Global transaction wait limit 180 s
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:77,1136-1145`. Retries are
  per-transaction: only time sync sets `repeatCount=3` and re-sends on each response until exhausted;
  sync-data waits 20 s for the next frame and re-sends cmd 124; other commands rely on the transaction
  read timeout only
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2945-2975`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:669-674`.
- Writes are serialised by `GattCallbackV2.DeviceWriteScheduler`: priority queue (command channels high,
  data normal), send window 2 in-flight packets by default and 1 under packet-loss risk/an adaptive
  "unstable" generation, a 5 s per-write-callback watchdog, backoff retries (5 → 25 → 125 … ms, max 5)
  for submit failures such as GATT busy (201), and hard reconnect on callback status != 0, order
  mismatch or watchdog expiry
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:140-192,239-483,540-617,1677-1879`.

## 6. Command catalog (health-sync relevant)

Wire ids below are the values passed as `cmd` to the frame builder. `protocol_ret` = buffer index 2
(first byte after the `[cmd,0]` header) unless noted. All commands are sent on channel `t` unless stated.

| function | cmd (hex) | request payload | response |
|---|---|---|---|
| CONNECT_BOND | 165 `A5` | `YfBtSystemBond` §4.1 | `YfBtResultSystemBond` §4.2 [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:222-230` |
| SYNC_TIME | 140 `8C` | 9 bytes: `utc u32 LE` (device epoch = Unix − 1388534400), `f u8` (offset/30), `d u8` (offset/15), `timeFormat u8` (1 = 12 h), `ms u16 LE` [V] `rea-output/coros/spec/A2_helpers.md` §4, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/n0.java:95-106` | no payload parsed; success = byte 2 (`protocol_ret`) == 1, retried up to 3× [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2269-2274,2953-2975` |
| SEND_USER_INFO | 139 `8B` | 71-byte `YfBtPerson` struct (packed offsets in A2 §4): `height u8, weight u8, age(7)+sex(1), target_steps u32, target_calories u32, target_time u32, hr_zone[6] u8, hundred_step_k u16, hundred_step_b u16, user_id u64, phone_name[19], hr_zone_flags(2+5+1), max_hr u8, rest_hr u8, sleep_start hh/mm, sleep_stop hh/mm, stryd_cp_utc u32, stryd_cp(10)+muti_conn(1)+reverse(5), hrv_base u8, hrv_morning_count u8, hrv_morning_utc u32` [V] `rea-output/coros/spec/A2_helpers.md` §4, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtPerson.java:8-33`, `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:1918-2004` | `protocol_ret` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:1918-2004` |
| GET_SPORT_SUM | 144 `90` | empty [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/m.java:42-46` | after `[cmd,0]`: `steps u32, distance_cm u32, calories u32`; if len>16: `total_time_s u32, month u8, day u8, floor u16`, else `total_time_min u16` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/m.java:10-39` |
| GET_DAILY_DATA | 124 `7C` on cmd channel; file bytes on data notify | sync request with `dataIndex=5`, see §8 [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:16-31` | magic-delimited daily blob (§9.2), stored as `original`; `dynamicHeartRate` is legacy/dead in 4.11.8 [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:40-57`, `rea-output/coros/spec/C_daily_native.md` §5 |
| GET_SPORT_DATA | 186 `BA` then 124 `7C` per file | header-list request §8.2; then one 124 transfer per file | headers + `SynRecordInfo`/`SynFileInfo`; file bytes on data notify [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l0.java:192-229`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/m0.java:422-435,519-548` |
| TRACK_LIST | 170 `AA` | `op u8 = 0` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/i1.java:244-251` | `[cmd,0]`: `status u8, maxItems u8, totalItems u8, itemMtu u8, u16, then entries itemMtu bytes each: index u8, id u64 (byte-reversed), crc u16, modify_version u16` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/i1.java:46-90` |
| GET_DEVICE_FILE | 182 `B6` | `subCmd u8, count u32, fileType structs…` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/param/QueryDeviceFileParam.java:22-42` | after `[cmd,0]`: `status u8` (1=ok), `count u32`, then `FileHeaderStruct` followed by its `len` bytes, repeated [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:289-325` |
| GET_CHARGING_STATE | 163 `A3` | empty (`A3 00`) [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:1456-1458` | callback only logs success; no value parsed. There is **no battery-level write command** — battery comes from GATT `2A19` notifications (byte 0 = percent) or device cmd 8 frame byte 3 [V] `rea-output/coros/spec/A2_helpers.md` §4, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j1.java:2058-2064,2218-2222`, `rea-output/coros/jadx-recovered/dex9/sources/uc/b.java:24-56` |
| DEVICE_PROFILE | 176 `B0` | type bytes `{0,1,2,4}` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:133-155` | `[cmd,0,ret,(type,len,value)…]`: type 0 = sport-type u8 list, 1 = feature string (UTF-8), 2 = feature bits, 4 = protocol version u16 LE. It returns **no** model/serial/firmware/hardware — those are GATT DIS `0x180A` (`2A24` model, `2A25` serial, `2A27` firmware, `2A28` hardware) [V] `rea-output/coros/spec/A2_helpers.md` §4, `rea-output/coros/jadx-recovered/dex9/sources/uc/c1.java:16-67`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/x0.java:34-52` |
| GET_SETTINGS | 167 `A7` | sequence of `YfBtSettingType.ordinal()` bytes; a single-type request is prefixed with `SWITCH` (0) [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2083-2113` | after `[cmd,0]`: repeated `[type u8][len u8][value]`; parser maps SWITCH/ALARM/FW_INFO/SN/… [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:986-1110` |
| HR broadcast on/off | 204 `CC` (outer), inner 205 `CD` | `MasterSend{MasterSendCmd{cmd=205, extra=HrmBroadcastSwitch{onoff u8, sport_start_utc u32}}}` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:66-75` | `SlaveAck` with inner cmd 205 and `protocol_ret==1` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:190-210` |
| BACKGROUND / time | 8 (device-initiated) | watch sends cmd 8; app replies with 7-byte time payload `utc u32 LE` (device epoch, +500 ms rounded) `\| f u8 \| d u8 \| 12h u8` [V] `rea-output/coros/spec/A2_helpers.md` §4, `rea-output/coros/jadx-recovered/dex9/sources/uc/t.java:19-35` | app treats **frame byte 3** (payload byte 1) as battery percent; payload byte 0 is ignored (**UNRESOLVED**, likely charging state [I]) [V] `rea-output/coros/spec/A2_helpers.md` §4, `rea-output/coros/jadx-recovered/dex9/sources/uc/t.java:36-39`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:694-726` |
| battery | standard GATT | read/notify `00002A19` in `0000180F` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/m0.java:33-48`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/k2.java:24-46` | `u8` percent [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/k2.java:32-44` |
| device info / firmware | standard GATT DIS `0000180A` | read `2A24` model, `2A25` serial, `2A27` firmware, `2A28` hardware [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/m0.java:53-245`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/x0.java:34-52` | UTF-8 strings; firmware stored raw, hardware `2A28` split on spaces (`[vendor] [version] [build]`) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/m0.java:53-90,223-245` |

### 6.1 Sync-data request (cmd 124 = 0x7C)

`uc.f1` builds the request and handles the transfer
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:637-674,732-969`:

```
u8  data_index              // sport = cmd-186 entry tag (88 for SynFileInfo, else the record tag);
                            // daily = literal 5; there is no data index 0 (§8.1)
i32 file_offset             // current byte offset (this.e)
u8  sync_mode               // AUTO_BACKGROUND=0, MANUAL=1, AUTO_FOREGROUND=2, AUTO_SPORTING=3
i32 now_device_seconds      // Unix seconds - 1388534400 (device epoch, §10.1)
u8  timezone_15min          // UTC offset minutes / 15
u8  0x03                    // data-channel protocol version
-- one of --
u8  header_len; u8 header[header_len]        // record blocks: serialized SynBlockHeader
i32 file_type; i32 file_id                   // whole-file blocks (file params)
u8  raw[...]                                 // pre-built payload, used by special channels
```

The header variant is used for `SynRecordInfo`; the file variant for `DeviceFileInfo`; the daily record
has no header/file id, so its request is the 12-byte prefix alone
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:627-666`. Request timeout 1 s; transaction
timeout 20 s [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:669-674`.

**`data_index` for sport is the cmd-186 entry tag, not 0.** `uc.z0` reads each 186 reply entry as
`[tag u8][len u8][payload]` and builds `SyncParam(tag, …)`; every sport `uc.f1` construction site passes
`SyncParam.getFileIndex()` — i.e. that tag — verbatim as the constructor's data index [V]
`rea-output/coros/spec/qa/sport_index_ack.log` Q1. Consequently:

- `tag == 88` (`SynFileInfo`) → **one transaction per `file_id_arr` element**, each identified only by
  the 8-byte trailer `i32 file_type LE | i32 file_id LE`; `data_index` is `0x58` for every such
  transaction. `SynBlockHeader.file_index` is never used as the transfer index — its only consumers are
  the tag-89 cache-file names (§8.3).
- `tag == 89` and every other tag are `SynRecordInfo` **record entries**; their transfer carries
  `u8 len + SynBlockHeader`, and `data_index` is that same tag byte (reply tags 3/4 → bytes `03`/`04`).
- Daily is the literal `new uc.f1(5)` — hard-coded, not looked up from `SynFileType`.
- **There is no `new uc.f1(0)`** in the recovered sources; `0` is only the `SynFileType` SPORT
  value/payload format.

[V] `rea-output/coros/spec/qa/sport_index_ack.log` Q1, `rea-output/coros/spec/qa/ts_block124_variant.log`.

**The FILE variant lives for the whole transaction.** `DeviceFileInfo F` is set once at construction and
never cleared, so a sport whole-file transaction sends `file_type + file_id` on **every** headerless 124
request — not just the first — including the post-ACK EOF probe. HEADER and FILE are mutually exclusive:
when a header is present the `else if` chain emits only the length-prefixed header. The NONE form (12-byte
prefix only) exists only for daily and for record entries with no header [V]
`rea-output/coros/spec/qa/ts_block124_variant.log`.

Response cmd 124 (first 18+ bytes after `[cmd,0]`), parsed at payload offset 2
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:796-969,808,822-856`:

```
i32 data_address            // bytes 2..5
u16 block_size              // bytes 6..7  (q)
i32 remaining_size          // bytes 8..11 (m)
u16 block_crc16             // bytes 12..13 (n)
u8  status                  // byte 14; nonzero = error
u8  packet_size_hint        // byte 15 (logged; R comes next)
u8  packet_number_receive   // byte 16 -> deviceContext.R if >=1
u8  data_index              // byte 17; must equal requested index
u8  support_index           // bit0 pkt index, bit1 cmd+file index
u8  has_original            // ==1 means "use header/next data"
u8  next_header_len; u8 next_header[next_header_len]   // serialized SynBlockHeader
```

`q == 0 && m == 0` terminates with the "no data" stop code; completion test `d()` is
`remaining <= block_size && next_header == null && ack_status == 1`
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:481-483,860-862`.
File bytes arrive on data notify characteristic `A` with 0-3 header bytes per `supportIndex`
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:973-1049`,
`rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:399-425,616-619`.
Every `packetsPerBlock` data packets the app sends an ACK: cmd 124 empty or with the header state when
the device requested cmd+file indexing; cmd 125 (0x7D) carries the next block header
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:744-765,1033-1047`.

Header-list exchange (cmd 186 = 0xBA) [V]
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l0.java:192-229`,
`rea-output/coros/jadx-recovered/dex9/sources/uc/z0.java:21-90`:

```
request  = u8 0x02; u8 n; u8 items[n]; u8 n_headers;
           repeat n_headers: u8 file_index; u8 header_len; u8 header[header_len]
           // the sport task uses n=3, items = {0,2,3} = SPORT, VOICE_NOTE_INDEX, SYSINFO_RECORD
reply    = status u8 (1 = ok); u8 0x02; u8 file_count; u8 entry_count;
           repeat entry_count: u8 tag; u8 len; u8 payload[len]
```

The second field is a count of requested `SynFileType`s (default `{0,2,3}`), each followed by cached
per-index `SynBlockHeader`s; an earlier distillation called the same array `fileIndex` [V for layout,
I for naming]. `tag == 88` ⇒ `SynFileInfo`; `tag == 89` ⇒ `SynRecordInfo` (both go to **file params**);
any other tag ⇒ `SynRecordInfo` in **record params**
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/z0.java:42-83`. A 30 s timeout applies
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/m0.java:422-438`.
A device-initiated form exists too: passive transaction on command **9** parses
`[skip][sum_cmd=1][count][count][tag,len,SynRecordInfo]` and emits `YfBtParamSync`; the app replies
`{0x01}` and starts `YfBtCmd.ON_AUTO_SYNC`
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/s.java:29-77`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:431-444`.

### 6.2 What is *not* a separate command

- **Sleep**: no sleep command exists in V2. Sleep is carried inside the daily sync payload
  (`GET_DAILY_DATA`, data index 5): the stage timeline is tag 4, sleep-HR bursts tag 5, delta-coded sleep
  HR tag 9 (§9.2.3). The app stores the raw blob and parses it in native code elsewhere
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:40-57`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1057-1071`,
  `rea-output/coros/spec/C_daily_native.md` §§1, 2.4-2.5, 2.12.
  `getSleepData` / `getHrvStatus` are not BLE tasks in 4.11.8: `YfBtCmd` only has `GET_DAILY_DATA`,
  `GET_SPORT_DATA`, `GET_SPORT_SUM`, etc.
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/YfBtCmd.java:26-28`.
- **HRV/dynamic HR**: `SLEEP_HRV_HISTORY` / `SLEEP_HRV_HISTORY_30` are *settings types* (ordinals 14/15)
  pushed cloud→device, not a watch→phone read
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/YfBtSettingType.java:8-57`,
  `rea-output/coros/jadx-recovered/dex11/sources/com/yf/smart/weloopx/core/model/feature/FeatureModelImp$syncSettings$3.java:113-128`.
  Historical HR is likewise not a command; history lives in the daily/sport blobs (daily tags 1, 5, 9 —
  §9.2.3) [V].
- **v1 daily** uses the command path (cmd 182, meta response 115, channel 1/2) — §8.10
  [V] `rea-output/coros/jadx-recovered/dex9/sources/pc/f.java:726-740`,
  `rea-output/coros/jadx-recovered/dex9/sources/sc/h.java:11-25`,
  `rea-output/coros/jadx-recovered/dex9/sources/sc/j.java:276-289`.

## 7. Live heart rate (outer 204 / inner 205)

1. **Enable/disable**: send cmd 204 with `MasterSendCmd{cmd=205, extraData=HrmBroadcastSwitch{onoff=1|0,
   sport_start_utc=<session start or 0>}}`
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:66-75`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/coros/blecmd/BleCmdPayloadPb.java:490-780`.
   Exact frame example in §5.3 item 3.
2. **ACK**: the watch replies on the command notify characteristic with outer 204 and a `SlaveAck` whose
   inner `cmd == 205` and `protocol_ret == 1`; anything else is a failure
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:190-210`.
3. **Samples**: `l2` parses a 2–3 byte payload: bit0 of byte0 = 0 → HR = byte1 (8-bit), else
   HR = `byte1 | (byte2 << 8)` (16-bit LE), then emits `YfBtCmd.ON_HEART_RATE`; the matching protobuf is
   `HrSample{sport_start_utc=1, timestamp_s=2, heart_rate=3}`
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l2.java:31-58`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/coros/blecmd/BleCmdPayloadPb.java:30-106`.
   Its wiring to the 204 stream is not visible (constructor result discarded) — treated as [I].
4. The standard BLE HR service (`0000180D`/`00002A37`) is **not** used for live HR by this stack; the
   UUIDs are parsed and discarded, and only 2A19 is routed
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/x0.java:30-36`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1399-1410`.

## 8. History/file sync end to end

### 8.1 Channels, commands and frame envelope

- Command-channel commands used by sync: **186 (0xBA)** sync-header query; **124 (0x7C)** data-block
  request/response; **125 (0x7D)** block ack / next-header push; **9** passive "device has data"
  notification [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1052-1055`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l0.java:229`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:431-444`.
- Command payloads are wrapped as `[cmd u8][remaining u8][payload…]`; data-channel packets carry the
  0-3 `supportIndex` header bytes (`[i][pkgIndex % Q][dataIndex % 255]`) described in §5.1 C.
  `getHeaderByteCount()` returns 0/1/2/3 accordingly
  [V] `rea-output/coros/spec/A2_helpers.md` §3.3,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:616-621,693-702`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1907-1990`.
- Data packets are reassembled with a receive frame of `R = 60` packets of `N = 20` usable bytes by
  default; both are negotiated (`R` is updated from the 124 response)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceContext.java:342-346`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:863-869`.

### 8.2 Discovering what the watch has — sync header (cmd 186)

The sport-sync task calls `m0.d(...)`, which sends one command-186 query and waits 30 s
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/m0.java:422-438`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l0.java:229`.
Request/response layouts and tag semantics are in §6.1. The default requested types are exactly
`{0,2,3}` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l0.java:193`;
`SynFileType` = 0 sport, 1 voice note, 2 voice note index, 3 sysinfo record, 4 syslog record, 5 daily
record [V] `rea-output/coros/native/protos/syn_info.proto`.

`SynBlockHeader` records (sport chunks, resume pointers) arrive as record params; whole files identified
by `(file_type,file_id)` arrive as file params. `SynFileInfo.file_total_size` is carried but the BLE
layer requests by id, not by size [V] `rea-output/coros/native/protos/syn_info.proto`.

### 8.3 Incremental selection: saved headers and force-override marks

- The app persists one block header per **tag slot** as `<deviceId>_<tag>.blk`, where the tag is the
  186 entry tag used as the cmd-124 data index (e.g. `_88.blk` for a `SynFileInfo` file), and echoes
  those headers on the next 186 query under the same tag byte
  [V] `rea-output/coros/jadx-recovered/dex9/sources/vc/h.java:299-317`,
  `rea-output/coros/spec/qa/record_entry_identity.log` Q1.
- On query it merges cached **server** and **device** headers (plus cached entries for indexes 14, 64,
  67) and sends one raw `SynBlockHeader` per index
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l0.java:80-190,197-227`.
- If a saved `ForceOverrideMark` exists, the server header wins unconditionally; otherwise native
  `canOverrideHeader(new, old)` decides server vs device
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l0.java:150-180`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/converter/SportConverter.java:139-142`.
- After a successful header cycle each used force mark moves `USED → NEW(null)` and the server header
  copy is deleted [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/n0.java:59-78`.
- `LastSyncHeader` / `UserSyncHeader` exist in the schema
  [V] `rea-output/coros/native/protos/syn_info.proto`, but this v2 path serializes neither: it sends raw
  per-index headers. Do not invent a `LastSyncHeader` frame for 4.11.8.
- `SynRecordInfo.remain_size` is **dead**: its only accessor is never called anywhere in the app, so
  the protocol has no `remain_size` resume hint in practice. The header carries `index`, `block_size`,
  `block_crc32`, `block_exsit` [V] `rea-output/coros/spec/qa/record_entry_identity.log` Q2,
  `rea-output/coros/native/protos/syn_info.proto`.
- A record entry's cross-query identity is `start_utc + sport_type + random_flag + device_type +
  device_id` (the `vc.h` directory key, plus the block `index`) — not `block_id` and not `file_index`.
  `block_id` is a monotonically increasing header version/progress counter; the native header-merge
  compares it only as a tiebreaker after `start_utc` [V]
  `rea-output/coros/spec/qa/record_entry_identity.log` Q1.

### 8.4 Requesting one block — cmd 124

Request layout and timeouts are in §6.1. Block size `P`: default `4096`; after protocol-config,
`P = (block_size_ratio + 1) * 4096` (negative ratio clamps to 0)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceContext.java:342-346`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/x0.java:176-186`.
A header `block_size` of 0 also means 4096, and the app grows the tracked block size if a received block
is larger [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1325-1338`. File offset is
`block_index * block_size` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1214`.

Before sending, `f1.g()` computes the **phone-side** cache verdict and **overwrites** the 186 reply's
`block_exsit` with it (`if (header.block_exsit != cacheHit) header = header.toBuilder()
.setBlockExsit(cacheHit).build()`), then re-serializes that header into the 124 payload
[V] `rea-output/coros/spec/qa/record_entry_identity.log` Q2,
`rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:585-625`. There is **no pre-124 skip**: a fully
cached item still costs a 124 round trip (and no cmd 125, because no data bytes were received), and
`remain_size` is never consulted. The skip is realised only **after** the 124 reply: the app checks its
own outgoing header's `block_exsit == 1`, advances `e += q`, and immediately sends the next 124
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:957-968`.

Example (illustrative; field layout is [V]): daily first request, AUTO_BACKGROUND, UTC+7
(`timezone_15min = 28 = 0x1C`): `7C 00 | 05 | 00 00 00 00 | 00 | <now LE32> | 1C | 03`.

### 8.5 Receiving data, CRC, resume, ack

- Incoming data-channel bytes are stripped of `support_index` header bytes, appended to a block buffer,
  and an ACK is sent every `R` packets (cmd 124, data characteristic)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:973-1049`.
- At `q` bytes the app concatenates chunks and checks CRC: if `block_crc32 != 0` it uses that, else the
  16-bit `block_crc16` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:367-403`. CRC32 is
  the reflected IEEE table with init `0xFFFFFFFF` and **no final XOR** (JAMCRC)
  [V] `rea-output/coros/recovered_7.dex` (`je.b:14-21`); CRC16 is CCITT-FALSE (poly 0x1021, init 0xFFFF)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/util/e.java:114-128`.
- On CRC/size failure the failure counter rises; after 3 failures the transaction stops with an
  `l1.b(...)` error, otherwise it re-acks/retries
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:404-470`.
- Write position: if `file_offset == 0` and the block is smaller than remaining, the app first tries
  resume from an existing prefix; if the prefix matches it sets `e = existing_length`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:413-465`.
  `DeviceFileCache.a(offset,...)` appends when `offset >= file.length()`, otherwise seeks/overwrites, then
  verifies by read-back comparison (CRC32 over a newly created file)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/DeviceFileCache.java:59-130`.
- After a good block, `e += q` and the app sends block ack **125** with payload
  `i32 offset LE | u8 ack_status | u8 data_index | extra`, where `offset` is the post-block byte offset,
  `ack_status` is 1 = accepted/advance or 0 = retry the same block, and `extra` is [V]
  `rea-output/coros/spec/qa/sport_index_ack.log` Q2,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:487-531`:
  - `i32 file_type LE + i32 file_id LE` (8 bytes) when `DeviceFileInfo F != null` — a tag-88 sport
    whole-file transaction;
  - otherwise `u8 len + SynBlockHeader` when a next header exists (record entries, tag 89);
  - otherwise nothing — daily (index 5) and record entries with no header.

  Three payload examples (offset 4096 = first 4 KiB block accepted):
  ```
  00 10 00 00 | 01 | 58 | 00 00 00 00 | 03 00 00 00   (tag 88: file_type 0, file_id 3; 14 bytes)
  00 10 00 00 | 01 | 03 | 14 <20-byte SynBlockHeader>  (record entry: index 3, header len 0x14)
  00 10 00 00 | 01 | 05                                (daily: index 5, no trailer; 6 bytes)
  ```
  The tag-88 example is sent on air as `7D 00` + those 14 payload bytes (checksums off) [V]
  `rea-output/coros/spec/qa/sport_index_ack.log` Q2. All multi-byte fields are little-endian.
- The device answers 125 with the next header at byte 3 (length-prefixed) or none
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:740-764`. **Early stop:** the completion
  test is `d() = remaining_size <= block_size && next_header == null && ack_status == 1`; when `d()` is
  true the app stops immediately and sends **no** follow-up 124 at all. Otherwise it replaces the
  tracked header with the reply's next header (`null` when absent), then either requests the next block
  (`ack_status != 0`) or waits 300 ms and retries. A headerless follow-up on a sport whole-file
  transaction still carries `file_type + file_id` (the FILE variant is re-attached on every request,
  including the post-ACK EOF probe); a reply with `block_size == 0 && remaining_size == 0` also stops
  with success [V] `rea-output/coros/spec/qa/ts_block124_variant.log`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:481-483,777-794,860-862`.

### 8.6 Stop codes and "SynStopType"

- Stop codes are 64-bit: top byte 0 = **success**, top byte 1 = **error**, byte 1 = category, low 40 bits
  = payload [V] `rea-output/coros/recovered_7.dex` (`ge/a:208-218`); `c(code)` tests only the top byte
  [V] `rea-output/coros/recovered_7.dex` (`ge/a:216-218`). `l1.b(cmd,arg,_,status)` builds an error code
  unless `status == 1`, then a success code
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l1.java:15-21`.
- Named values: `l1.a` = success(0,0,0,1); `l1.b` = failure(0,0,0,22); `l1.c` = (0,0,0,21); `l1.d` =
  (0,0,0,253) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l1.java:5-13`.
  `ge.a.B=1365` (timeout), `C=3423` (cancelled), `D=3937` (send failure), `E=1367` (busy), `R=1394`
  (success, "no more data") [V] `rea-output/coros/recovered_7.dex` (`ge/a:141-157`),
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/m0.java:137`.
- `SynStopType` (0 normal, 1 interrupt, 2 error, 3 UI, 4 max) is **audio-log metadata**, used by
  `SynNetEaseLog.stop_type`, not file sync [V] `rea-output/coros/native/protos/syn_info.proto`.

### 8.7 Marking data as synced, and deletion

- After each good sport block, `vc.h.b(...)` rebuilds the header with the calculated `block_crc32` and
  saves it as the DEVICE header (`<deviceId>_<fileIndex>.blk`)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/vc/h.java:180-183`.
- The next sync sends those headers; the presence of data is what `block_exsit=1` encodes
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:585-625`. This is the app-side "synced"
  marker.
- Received files move `RECEIVING → READY` and are named with `_crc_<hex>`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1296-1311`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/DeviceFileCache.java:227-231`.
- The sync engine issues no automatic delete. Deleting a device file is a separate task
  (`DeleteDeviceFileParam`, command 182 payload)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2709-2710`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/param/DeleteDeviceFileParam.java:27-42`.
  Whether the watch frees a block after `block_exsit=1` is not shown [I/open question].

### 8.8 Daily record on the v2 path (no header query)

Daily data is a file/block transfer on **data index 5** (`SYN_FILE_TYPE_DAILY_RECORD`) — the literal,
hard-coded `new uc.f1(5)`, not a `SynFileType` lookup — started by task case 25, name `daily_data`
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:15-24`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j1.java:1939-1942`,
`rea-output/coros/native/protos/syn_info.proto`. No sync-header query is made; the first 124 request is
the 12-byte prefix and completion is the normal `d()` test. Result = `YfBtResultDailyData.original`, the
magic-delimited daily blob documented in §9.2; `dynamicHeartRate` is legacy and dead in 4.11.8 (§9.2.7)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:42-70`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/result/YfBtResultDailyData.java:10-46`,
`rea-output/coros/spec/C_daily_native.md` §5.

### 8.9 Legacy daily command (protocol v1)

The v1 task executor's case 8 runs `sc.h`
[V] `rea-output/coros/jadx-recovered/dex9/sources/pc/f.java:726-740`. `sc.h` sends an 8-byte meta
request built as `"H2DR" + [182, 0, channel, checksum]`; channel 1 = daily data, channel 2 = dynamic
heart rate [V] `rea-output/coros/jadx-recovered/dex9/sources/sc/h.java:11-25`,
`rea-output/coros/recovered_8.dex` (`com.google.android.gms.measurement.internal.c4:17-28`). It is sent
as legacy frame type 20 and the response meta uses data command **115**
[V] `rea-output/coros/jadx-recovered/dex9/sources/sc/j.java:276-289`,
`rea-output/coros/jadx-recovered/dex9/sources/sc/h.java:13-25`. Meta response: 10 bytes =
`i32 total_size`, `i32 decoded_size`, `u16 crc16`; optional 11th byte = error code (0 ok, 1/2 fail)
[V] `rea-output/coros/jadx-recovered/dex9/sources/sc/j.java:103-150`. Data frames follow; the
accumulated buffer must match the CRC16
[V] `rea-output/coros/jadx-recovered/dex9/sources/sc/j.java:299-313`. This path returns raw bytes, not
protobuf. `getDynamicHeartRate` is the same command with channel 2; the `pc/c` branch is
`if (!deviceContext.k(FunctionCode.DYNAMIC_HEART_RATE)) stop; else request channel 2`
[V] `rea-output/coros/jadx-recovered/dex9/sources/pc/c.java:70-98`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/FunctionCode.java:1256`.
The log text "is new protocol" means "this device has dynamic HR in its daily record", not a different
BLE framing [V].

## 9. File/channel types and payload formats

The **cmd-124 `dataIndex` is not the `SynFileType`**. For a sport transfer it is the cmd-186 entry tag
(88 for a `SynFileInfo` whole file, otherwise the record tag); daily is the literal `5`. There is no
data index 0 [V] `rea-output/coros/spec/qa/sport_index_ack.log` Q1, §6.1.

| `SynFileType` / channel | cmd-124 `dataIndex` | wire payload | decoder | result |
|---|---|---|---|---|
| SPORT (0) | 186 entry tag: `0x58`/88 for `SynFileInfo` (one per `file_id_arr` element), otherwise the record tag (e.g. 3/4) — never 0 | stream of `[type u8][len i32][crc16 u16][data]` blocks | Java + native for 191 | summary/lap/GPS/HR |
| VOICE_NOTE (1) | file-param tag (88/89) | Opus file chunks | `DeviceFileCache` / audio converter | `.opus` file |
| VOICE_NOTE_INDEX (2) | file-param tag (88/89) | opaque index file | none in BLE module | `.dat` file |
| SYSINFO_RECORD (3) | file-param tag (88/89) | opaque | none found | device info blob [I] |
| SYSLOG_RECORD (4) | file-param tag (88/89) | opaque | none found | log blob [I] |
| DAILY_RECORD (5) | literal 5 | magic-delimited daily record stream (§9.2) | `libw4-jni` (`nativeCreateDailyInfoParseDeviceOri`) | `CRSLDaily.DailyInfo` |
| 12,40,42 | literal 12/40/42 | opaque logs/debug/plan | `uc.f1` only | cached bytes |
| 53,55,65,93 | literal 53/55/65/93 | POI/map/duration sport/storage | `uc.f1` only | cached bytes |

Channel numbers are the `uc.f1(int)` constructor arguments, derived for sport/daily as the first column
says [V] `rea-output/coros/spec/qa/sport_index_ack.log` Q1,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j1.java:1939-1942,1952-1970,2487,2615-2642,2712`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/k0.java:15-22`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:20`. Only
0–5 have `SynFileType` names [V] `rea-output/coros/native/protos/syn_info.proto`.

### 9.1 Sport payload (`SynFileType` 0)

Sport files are a sequence of `[item_type u8][data_length i32][data_crc16 u16][data]` blocks;
`item_type` is `CRSLEnumDefine.YFSportDataType` and the CRC is CCITT-FALSE
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4DataBlock.java:19-35`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4SportDataPackage.java:538-565`.
Key types:

- **128 COROS_SUMMARY_INFO** — binary activity/summary block, parsed by `ItemActivityPackage.unpack`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemActivityPackage.java:120-180`.
- **129 COROS_LAP_INFO** — binary lap records, parsed by `ItemNewLapInfoPackage.unpack`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemNewLapInfoPackage.java:32-125`.
- **135 COMBINE_OVERALL** — multi-sport summary head/base inside a type-118 multi-sport file
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemSummaryInfoPackage.java:30-63`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4SportDataPackage.java:180-210`.
- **191 SPORT_INFO_PB** — native-parsed protobuf container; the block payload is itself a
  7-byte-header TLV stream (§9.1.1). Callback emits `CRSSportInfoType`: 0 summary (`SportSummaryPb`),
  1 lap (`SportLapPb`), 3 pace strategy
  [V] `rea-output/coros/spec/C_daily_native.md` §6,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/converter/SportConverter.java:503-504`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4SportDataPackage.java:210-250`,
  `rea-output/coros/native/protos/CRSLEnumDefine.proto`,
  `rea-output/coros/native/protos/CRSLSportField.proto`.
- **100–106, 166** — parallel GPS arrays (time, lat, lon, alt, accuracy, speed, distance)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemGpsPackage.java:45-65`.
- **126/127** — compressed heart-rate frequency blocks (123/109 for other per-second series)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemFrequencyPackage.java:38-76`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4SportDataPackage.java:284-299`.

JNI entry points: `SportConverter.parseDeviceSportOriBlocks` (raw sport file → block list via
`parseDeviceSportOriData`) and `W4Parser.doParseSportData` / `parseSportDataBlocksFormDevice`
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/converter/SportConverter.java:490-504,570-590`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Parser.java:258-273`. `libw4-jni` is
loaded by both classes
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Parser.java:80-82`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/converter/SportConverter.java:119-123`.
The natives return `byte[]`/`ByteBuffer`; Java then parses a length-delimited
`CRSLSportJni.SportDataIndex` (`BufferIndex{type,offset,byte_count}`) and the block list
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/converter/SportConverter.java:570-590`,
`rea-output/coros/native/protos/CRSLJni.proto`.

#### 9.1.1 Block 191 inner framing (`SPORT_INFO_PB`)

For `item_type = 191 (0xBF)` the block payload is a TLV stream with the same 7-byte header shape as the
outer sport block [V] `rea-output/coros/spec/C_daily_native.md` §6:

```
u8  record_type
u32 payload_len              // LE
u16 crc16                    // CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF) over payload
u8  payload[payload_len]
advance = 7 + payload_len
```

- `payload_len == 0` is dropped. A length/truncation error logs `[parse_sport_info_pb]length error` and
  stops; a CRC mismatch logs `[parse_sport_info_pb]data crc error` and **skips that record**, continuing
  at `7 + payload_len`.
- `record_type` is `CRSSportInfoType`: 0 `SUMMARY_PB`, 1 `LAP_PB`, 2 `CUSTOM_CONFIG`, 3 `STRATEGY_PB`,
  4 `CLIMB_ROUTE`, 5 `CRAG_NAV`; the Android app consumes only 0, 1 and 3
  [V] `rea-output/coros/native/protos/CRSLEnumDefine.proto`.
- Payload schemas: type 0 `SportSummaryPb{summary = 1: SportItemPb}`,
  `SportItemPb{map<uint32,FieldValue> data = 1}`; type 1 `SportLapPb{repeated SportItemPb lap = 1}`;
  type 3 `PaceStrategy{summary=1, repeated StrategySection section=2, string strategy_name=3,
  repeated SlopeSegment track_slope=4}` [I: Java stores the raw bytes and parses this schema elsewhere].
  Types 2/4/5 have no parser in this build.
- `FieldValue` has a **single oneof named `data` that contains all 11 fields**: the value fields
  `v_int32=1, v_int64=2, v_uint32=3, v_uint64=4, v_double=5, v_float=6, v_bool=7, v_string=8` **and**
  the metadata `data_type=20, unit_type=21, scale=22` — every field, including those three, carries
  `oneof_index: 0` in the recovered descriptor. At most one field is set on the wire, so a `FieldValue`
  cannot carry a value and its `data_type`/`unit_type`/`scale` at the same time; treat the metadata as
  absent when a value field is present. The driver's `:driver:coros-proto` models `FieldValue`
  **without** a oneof (plain optional fields) so decoding is tolerant [V]
  `rea-output/coros/spec/qa/fieldvalue_check.log`. Map keys are
  `CRSLSportField.FieldType` values, e.g. `start_timestamp=11`, `end_timestamp=13`, `sport_type=4`,
  `total_time=14`, `distance=116`, `calories=125`, `avg_heartrate=126`, `max_heartrate=127`,
  `min_heartrate=128` [V] `rea-output/coros/native/protos/CRSLSportField.proto`.
- There is **no extra container or length prefix** beyond this 7-byte TLV; the outer sport block's own
  length/CRC is in the block header (§9.1).

Test vector (type 0 summary) [V] `rea-output/coros/spec/C_daily_native.md` §7.4:

```
00 17000000 9889 0a150a0b080b12072080a8e288fd310a06080412021864
```

`record_type=0`, `payload_len=0x17=23`, `CRC16(payload)=0x8998` (stored LE `98 89`). The payload
decodes as `start_timestamp(11) = 1717200000000`, `sport_type(4) = 100 (OUTDOOR_RUN)`; Java's callback
subtype is 0.

### 9.2 Daily record (index 5)

#### 9.2.1 BLE path and native contract

The wire bytes are **not** protobuf; the BLE layer returns the raw buffer unchanged. The app hands
`YfBtResultDailyData.original` to native `libw4-jni` (`nativeCreateDailyInfoParseDeviceOri`), which
parses every `device_ori_data` blob independently and merges the result under the same device key into
`CRSLDaily.DailyParseResult.daily_result` [V] `rea-output/coros/spec/C_daily_native.md` §§1.1, 5. No dex9
class calls `System.loadLibrary` for `libPbSource`; that library contains 54 of the 56 recovered
descriptors [V] `rea-output/coros/native/REPORT.md:7`. Modern contract
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/converter/SportConverter.java:458-467`:
input `CRSLDaily.DailyParseParam` (register timestamp/timezone, target, segment time,
`map<string,DailyOriginInfo> device_ori_info`; each `DailyOriginInfo` has repeated
`device_ori_data`) [V] `rea-output/coros/native/protos/CRSLDaily.proto`; JNI
`nativeCreateDailyInfoParseDeviceOri(byte[])`
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/converter/SportConverter.java:386`;
output `CRSLDaily.DailyParseResult` → `map<string,DailyInfo> daily_result`
[V] `rea-output/coros/native/protos/CRSLDaily.proto`.

`DailyInfo` is per device with `map<uint32,DailyHappenDayInfo> day_info` keyed by `happen_day`
(YYYYMMDD in the legacy structs)
[V] `rea-output/coros/native/protos/CRSLDaily.proto`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Minute.java:70-78`.
`DailyHappenDayInfo` carries `summary(3)`, `hrm_ori(5)`, `sleep(11)`, `ppg_hrv(13)`, `rhm(14)`,
`stress_ui(15)`, `stress_ori(16)`, `hrm_ori_new(17)`, `recovery_hr(21)`
[V] `rea-output/coros/native/protos/CRSLDaily.proto`.

#### 9.2.2 Container and record scan

The daily blob is a byte stream of **magic-delimited records**, not protobuf. The native scanner works
left to right [V] `rea-output/coros/spec/C_daily_native.md` §1.2:

- Before the first accepted header, search byte-by-byte for a valid magic header
  (`find_magic_index`). A header that fails validation advances the cursor by 1 byte and re-syncs.
- Once a v2 block header (or a legacy extended v0 header) is accepted, `mi.valid` is **sticky**: every
  following record is decoded at the exact cursor (`fetch_magic_info`); the magic search is a no-op.
- A record whose declared end exceeds the blob ends the scan. A payload length that evaluates negative
  (possible only in compact form) advances 1 byte.
- Repeated block bodies — same `block_id` and body CRC — are skipped by their span
  (`skip_len = current_offset - prev_offset`).
- The first accepted record must be a **v2 block header** (tag `0x1F`) that supplies the `unit_count`
  multiplier `B`; without `B`, compact records evaluate to zero length. [V code logic; I that real blobs
  start with such a header]

Record header forms [V] `rea-output/coros/spec/C_daily_native.md` §1.2.1-1.2.4 (`W` = first u16 LE):

| form | trigger | header | payload length |
|---|---|---|---|
| Compact v1 | bit0 = 0 | 1 byte; `type = (W>>1)&7`, `A = (W>>4)&0xF` | `A*B - 1`; valid only if `B != 0` |
| Main v1 | bit0 = 1, type != 0x1F | 2 bytes; `type = ((W>>5)&0x18) \| ((W>>1)&7)` (5 bits), `A = ((W>>6)&0x3F0) \| ((W>>4)&0xF)` (10 bits) | `A*B - 2`; stride `A*B`; no per-record CRC |
| v2 block header | bit0 = 1, type = 0x1F | 2-byte word + sub-header `A` (≤14), see below | `A` (the sub-header itself); a valid header spans 16 bytes |
| Legacy v0 block | bit0 = 0 **and `byte0 & 0x0F == 0x0F`** | 4 bytes; `b3=(b0+b1+b2)&0xFF`, `type=0x0F`, `A=(b0>>4)&3`, `B=(u32>>8)&0x3F`, extra 12 bits = `((u32&0xC0)<<4) \| ((u32>>14)&0x3FF)` | old-firmware delimiter only; modern watches use v2 |

The main-v1 stride is **`A*B`**, which is what makes the 61-byte vector in §9.2.8 line up. An alternative
assembly reading of the same parser advances by `header_len + A*B`; the two agree only if `header_len`
were 0. **Open:** check the stride first on a real capture — values shifted after the first record are
the symptom [I] (D-115).

v2 block sub-header (`sub`, copied from `cursor + 2`; `B` becomes the `unit_count` for following
records):

| sub off | meaning |
|---:|---|
| 0..1 | `A5 5A` magic (LE `0x5AA5`) |
| 2..3 | unused here |
| 4 | `B` — `unit_count` |
| 5..8 | `block_id` u32 LE, used for repeat detection |
| 9 | written to internal parse state (`mi[0x0d] << 10`) |
| 10 | bit2 written to internal state (`mi[0x12]`) |
| 11 | unused here |
| 12..13 | CRC16-CCITT-FALSE over `sub[0..11]`, init `0xFFFF` |

#### 9.2.3 Record tags and payload layouts

The payload starts at `blob + cursor + header_len`; native copies `min(payload_len, struct_size)` bytes
into a zeroed struct and ignores the excess. All multi-byte integers are little-endian
[V] `rea-output/coros/spec/C_daily_native.md` §2.

| tag | name | struct size | purpose |
|---:|---|---:|---|
| 0 | `fitness_time` | 7 | device clock + timezone anchor |
| 1 | `fitness_hrm` | 5 | minute HR sample |
| 2 | `fitness_exercise` | 11 (bit-packed) | steps/calories/active minutes |
| 3 | — | — | ignored |
| 4 | `fitness_sleep_state` | 5 | sleep-state sample |
| 5 | `fitness_sleep_hr` | 29 | sleep-HR burst |
| 6, 7 | — | — | ignored |
| 8 | container | 1+n | switch on subtype 0-5 below |
| 9 | `sleep_non_fixed_heart` | 5+2n | delta-coded sleep HR |
| 10 | `reset_hrm` | 9 | resting-HR sample |
| 11 | `common_debug` | 50 | debug/psensor/temperature/sleep-perf/battery |
| 12 | `netease_log` | var | embedded `SynNetEaseLog` pb |
| 13 | recovery HR | var | embedded `RecoveryHrRecord` pb |
| ≥ 14 | — | — | ignored |

Fixed-layout records:

| tag | off | type | meaning |
|---:|---:|---|---|
| 0 | 0 | u32 | device-epoch seconds |
| 0 | 4 | i8 | timezone, quarter-hours (`+28` = UTC+7) |
| 0 | 5, 6 | u8 | reserved, observed 0 |
| 1 | 0 | u24 | **minute index** since device epoch (not minute-of-day) |
| 1 | 3 | u8 | heart rate, bpm |
| 1 | 4 | u8 | auto-detect/source flag (`DailyHrmInfo.auto_detect`) |
| 4 | 0 | u32 | device-epoch seconds |
| 4 | 4 | u8 | sleep state code (table below) |
| 5 | 0 | u32 | start device-epoch seconds |
| 5 | 4 | u8 | interval multiplier: effective step = `60*b4` when sleep interval mode = 1, else `1*b4` seconds |
| 5 | 5..28 | u8[24] | heart rates, one per step; `0xFF` terminates early |
| 9 | 0 | u32 | start device-epoch seconds |
| 9 | 4 | u8 | sample count `n`, clamped to `(payload_len-5)/2` |
| 9 | 5+2i | u16 | low byte = delta seconds / 10; high byte = **heart rate, bpm**; timestamps accumulate `t += low*10` |
| 10 | 0 | u32 | device-epoch seconds |
| 10 | 4 | u8 | resting HR, bpm (stored as `DailyHrmInfo` with `type = 1`) |
| 10 | 5..8 | — | unused/reserved |

The high byte of a tag-9 sample is **heart rate in bpm**, not a sleep state — correction from the
decoder work (D-115) against the native spec's label; sleep staging itself comes from tag 4.

Tag 1 sets `timestamp = device_utc(minutes*60)` and
`time_index = local_seconds_since_midnight / (segment_time*60)`, clamped to the day; in this build
`segment_time` is hardcoded to 5 minutes (288 slots/day). Tag 0 sets the parser's current timestamp and
timezone and triggers day-rollover bookkeeping.

Tag 2 — `fitness_exercise` (11 bytes, bit-packed LSB-first from byte 0):

| bits | width | meaning |
|---:|---:|---|
| 0..23 | 24 | start minute since device epoch |
| 24..47 | 24 | end minute since device epoch |
| 48..57 | 10 | duration in **seconds** (ceil to minutes: `(v+59)/60`) |
| 58..75 | 18 | calories (cal) |
| 76..87 | 12 | steps |

The parser clips the segment to the current day window, prorates steps/calories/duration by
`overlap / segment_length` when part falls outside, and accumulates into `DailyTimeSegment`
(`step`, `calorie_cal`, `duration_minute`) and `DailySummaryInfo` (`total_steps`, `total_calories`,
`total_time` in minutes). There is **no distance field** in this record or in `DailyTimeSegment`.

Tag 4 — sleep state codes and their `SleepType` mapping:

| code | name | maps to `SleepType` |
|---:|---|---|
| 0 | wakeup | 5 `Activity` |
| 1 | awake | 0 `Awake` |
| 2 | quiet | 0 `Awake` |
| 3 | light | 1 `Light` |
| 4 | deep | 2 `Deep` |
| 5 | eye | 3 `Eye`/REM |
| 0xE0 | version marker | ignore |
| 0xF9 | take_off | 4 `TakeOff` |
| 0xFA / 0xFB | record_start_v2 / record_stop_v2 | control |
| 0xFC / 0xFD | record_start_v1 / record_stop_v1 | control |
| 0xFE / 0xFF | record_start_v0 / record_stop_v0 | control / terminator |

While scanning, states 0xF9..0xFF also toggle the sleep-HR interval mode between 60 s and 1 s. The
phone sorts samples, merges equal neighbours, drops non-sleep states and builds session ranges.

Tag 8 — container (`subtype u8` at offset 0):

| subtype | name | bytes after subtype | key fields |
|---:|---|---:|---|
| 0 | `fitness_hrv` | 13 | `timestamp u32`, `timezone i8`, `hrv_score`, `hrv_base`, `hr`, `hrv` (ms), `hrv_zone`, `hrv_morning_score`, `hrv_morning_zone`, `sport_filter` |
| 1 | `ppg_hrv` | 35 | bit-packed, see extraction table |
| 2 | `hrv_base` | 16 | `timestamp u32`; bytes 5-7 are logged as ave/base/days but only the timestamp is stored [I] |
| 3 | `rhm` | 26 | HR, HRV, resting HR, SpO2, respiratory rate, stress — see table |
| 4 | `stress` | 20 | `DailyStress` — see table |
| 5 | `ppg_hrv_brief` | 14 | `timestamp u32`, `timezone i8`, `rmssd u8`, `hr_30s u8`, `br_30s u8`, `confidence u8` |

Tag 8 subtype 0 (`fitness_hrv`) byte layout after the subtype byte: `0 u32 timestamp`, `4 i8 timezone`,
`5 hrv_score`, `6 hrv_base`, `7 hr`, `8 hrv` (ms), `9 hrv_zone`, `10 hrv_morning_score`,
`11 hrv_morning_zone`, `12 sport_filter`. The vendor debug log mislabels some fields; trust the native
stores [V/I].

Tag 8 subtype 1 (`ppg_hrv`) extraction — bytes 0..3 = `u32` timestamp, byte 4 = `i8` timezone, packed
bitfield starts at byte 5; `A = u64@5`, `B = u32@13`, `C = u64@13`, `D = u64@21`, `E = u16@29`
(offsets relative to payload start, i.e. after the subtype byte):

| field | extraction | width |
|---|---|---:|
| `status` | `A & 7` | 3 |
| `rmssd` | `(A >> 3) & 0xFFFFFFFF` | 32 |
| `lf` | `(A >> 35) & 0x3FF` | 10 |
| `hf` | `(A >> 45) & 0x3FF` | 10 |
| `hr_30s` | `(A >> 55) \| ((B & 0x1FF) << 9)` | 18 |
| `br_30s` | `(B >> 9) & 0x1FFFF` | 17 |
| `sdnn` | `(C >> 26) & 0xFFFFFFFF` | 32 |
| `sd1` | `((C >> 58) \| ((u32@21) << 6)) & 0xFFFFFFFF` | 32 |
| `sd2` | `(D >> 26) & 0xFFFFFFFF` | 32 |
| `confidence` | `(D >> 58) \| ((E & 0x7FF) << 6)` | 17 |

Tag 8 subtype 3 (`rhm`, offsets after the subtype byte):

| off | type | `DailyRhm` field |
|---:|---|---|
| 0 | u32 | `timestamp` (device seconds) |
| 4 | i8 | `timezone` (quarter-hours) |
| 5 | u8 | `hr` (bpm) |
| 6 | u8 | `hrv_value` |
| 7 | u8 | `hr_rest` (bpm) |
| 8 | u16 | bits 0..5 = `br` (breaths/min); bits 6..12 = `spo2` (%) |
| 10 | u8 | `stress` (0-100 [I]) |
| 11 | u8 | low 3 bits = `stress_level` |
| 12..25 | — | unused/reserved |

Tag 8 subtype 4 (`stress`, offsets after the subtype byte):

| off | type | `DailyStress` field |
|---:|---|---|
| 0 | u32 | `timestamp` (device seconds) |
| 4 | i8 | `timezone` |
| 5 | u8 | `stress` |
| 6 | u8 | `stress_hrv` |
| 7 | u8 | `stress_hr` |
| 8 | u8 | bits 0..2 `score`; bits 3..5 `score_hrv`; bits 6..7 + byte 9 bit 0 `score_hr` |
| 9..19 | — | unused/reserved |

Tag 8 subtype 5 (`ppg_hrv_brief`) offsets after the subtype byte: `0 u32 timestamp`, `4 i8 timezone`,
`5 rmssd`, `6 hr_30s`, `7 br_30s`, `8 confidence`, `9..13` unused.

Tags 11-13:

| tag | layout |
|---:|---|
| 11 | `u8 subtype` + 49 bytes. Subtypes: 0 `DataEventTrack.psensor_event`, 1 `DebugTemperature`, 4 `DebugSleepPerformance`, 7 `DailyInfo.syn_stats_battery_daily` (`u16 pb_size` at +1, `SynStatsBatteryDaily` pb at +3). Diagnostics only |
| 12 | `u8 pb_type` (must be 0), `u16 pb_size`, then `SynNetEaseLog` pb |
| 13 | whole payload is a `RecoveryHrRecord` pb; timestamp layout selected by its `pb_type` (0 = unset, 1/2/3 = layouts); appended to `DailyHappenDayInfo.recovery_hr` |

#### 9.2.4 Time base

- Device epoch = `1388534400` = 2014-01-01T00:00:00Z. Native
  `timestamp_from_device_utc(v) = v + 1388534400 + global_time_offset`, where the process-global offset
  is normally 0, so `unix = raw + 1388534400` when the app has not calibrated.
- Tag 1 and tag 2 start/end values are **minutes** since the device epoch; every other record carries
  **seconds** since the device epoch.
- Timezone fields are signed bytes in 15-minute units; `seconds = tz * 900` (`-20` = UTC−5).
- Day bucket: `happen_day = YYYYMMDD` of `utc + tz*900`; samples are stored per day in
  `DailyInfo.day_info[happen_day]`.
- `time_index` (`DailyHrmInfo`, `DailyTimeSegment`) is the local segment index in the day:
  `clip(local_seconds_since_midnight, 0..86400) / (segment_time*60)`. The daily parser hardcodes
  `segment_time = 5` (288 slots/day) in this build regardless of `DailyParseParam.segment_time` [I:
  the parameter may be ignored].

[V] `rea-output/coros/spec/C_daily_native.md` §3.

#### 9.2.5 CRCs and repeat detection

- The v2 block sub-header carries CRC-16/CCITT-FALSE (poly `0x1021`, init `0xFFFF`) over
  `sub[0..11]`; a bad A5 5A marker or CRC re-syncs the scanner at `cursor + 1`.
- Main/compact v1 records have **no per-record CRC**; framing relies on the magic signature and the
  declared length.
- After the scan, the parser computes `CRC16(blob, len, 0)` and stores the u16 plus the blob length in
  `fitness_parse_result_info`. This is a parse-level checksum; it is **not embedded** in the raw blob.
- `check_block_is_repeat` compares `block_id` and the CRC of the block body (the bytes between this and
  the previous block header); equal bodies are skipped.

[V] `rea-output/coros/spec/C_daily_native.md` §§1.2.3, 1.3.

#### 9.2.6 What the watch stores vs what the phone computes

| value | watch stores | phone computes |
|---|---|---|
| sleep stages | state timeline (tag 4/9) with light/deep/eye/take-off codes | session ranges, stage minutes, main/nap flags, cross-day/duplicate merge |
| sleep HR | bursts (tag 5) | per-session min/max/ave, curve trimming |
| HRV | PPG HRV (8/1, 8/5), `HrvItem` (8/0), `hrv_base` timestamp (8/2) | baseline candidate selection, `SleepSummary.ave_hrv/hrv_base/hrv_std`, scores |
| stress | `DailyStress` (8/4), `DailyRhm.stress` (8/3) | `DailyStressUIInfo` average/time distribution/buckets |
| steps, calories, active time | tag 2 segments | day + 5-min segment accumulation, day rollover |
| distance | **none** | not produced by the daily parser; source unresolved |
| SpO2, respiratory rate | `DailyRhm.spo2/br` (8/3) | stored as-is |
| sleep score | — | `sleep_evaluate`, `calculate_sleep_analysis_all` |

Sleep **staging is watch-side**; session assembly and all scores are phone-side. The phone algorithms
are described by inputs/outputs only and are not ported here. `DailyTimeSegment` has no distance field;
daily distance must come from legacy `W4Minute`, sport data or a phone estimate [I]. Stress score range
is undeclared; 0-100 is [I] [V] `rea-output/coros/spec/C_daily_native.md` §4.

#### 9.2.7 How `original` maps to `device_ori_data`

- On the v2 path (data index 5) only `YfBtResultDailyData.original` is used. It is wrapped as
  `DailyOriginInfo.addDeviceOriData(ByteString.copyFrom(original))` under key `device.g()` (the device
  display name) [V] `rea-output/coros/spec/C_daily_native.md` §5 (dex11
  `SyncViewModel$getDeviceDaily$2.java:106,149-157`).
- `device_ori_data` is a repeated field, but 4.11.8 adds exactly **one** element (`original`), so
  `device_ori_data[0]` is the whole blob.
- `dynamicHeartRate` is fetched only on the legacy v1 path and has **no consumer** in the recovered
  15 dexes (its string occurs only in its own class) — dead data in 4.11.8; ignore it.
- The map key is normalised by GMS `y0.a(key)` before `DailyParseParam.putDeviceOriInfo`; the helper body
  was not recovered, so treat it as opaque [I]. Native echoes the key into
  `DailyParseResult.daily_result` [I].
- `DailyParseParam` also carries `register_timestamp(1)`, `register_timezone(2)`,
  `target_calories(3)`, `target_time(4)` (min), `segment_time(5)`, `system_cur_timestamp(10)`,
  `future_time_length(11)`, `history_time_length(12)` [V]
  `rea-output/coros/native/protos/CRSLDaily.proto`.

#### 9.2.8 Test vectors (synthetic, derived from the native logic)

All CRCs below are CRC-16/CCITT-FALSE (init `0xFFFF`, poly `0x1021`);
`crc16("123456789") = 0x29B1` [V] `rea-output/coros/spec/C_daily_native.md` §7.

**Block header + time + HR + RHM** (timezone 28 = UTC+7; `happen_day = 20240601`):

```
ef03 a55a00000178563412000000c183        # v2 block header: A=14, B=1, block_id=0x12345678
9100 000a97131c0000                      # tag 0 fitness_time: utc=0x13970a00, tz=28, 0, 0
7300 8095534800                          # tag 1 fitness_hrm: minute=0x539580, hr=72, flag=0
d105 03 000a97131c462d374e182102 (14×00) # tag 8/3 rhm
```

Full 61-byte blob:

```
ef03a55a00000178563412000000c1839100000a97131c000073008095534800d10503000a97131c462d374e1821020000000000000000000000000000
```

| record | expected values |
|---|---|
| `fitness_time` | `timestamp = 0x13970A00 + 1388534400 = 1717200000` (2024-06-01T00:00:00Z), `timezone = 28` |
| `fitness_hrm` | `minutes = 0x539580 = 5477760`, `timestamp = 1717200000`, `hrm = 72`, `auto_detect = 0`, `time_index = 84` (07:00 local / 5 min) |
| `rhm` | `timestamp = 1717200000`, `timezone = 28`, `hr = 70`, `hrv_value = 45`, `hr_rest = 55`, packed u16 `0x184E` → `br = 14`, `spo2 = 97`, `stress = 33`, `stress_level = 2` |

**Tag 2 `fitness_exercise`** — record bytes (`A=13`, `W=0x00D5`):
`d500 8095538595535ae001c02b`

| field | bits | value | decoded |
|---|---:|---:|---|
| start minute | 0..23 | `0x539580` | Unix 1717200000 |
| end minute | 24..47 | `0x539585` | Unix 1717200300 |
| duration s | 48..57 | 90 | 2 minutes after ceil |
| calories | 58..75 | 120 | 120 cal |
| steps | 76..87 | 700 | 700 |

Accumulates `DailyTimeSegment{duration_minute += 2, calorie_cal += 120, step += 700}` and
`DailySummaryInfo{total_time += 2, total_calories += 120, total_steps += 700}` for a same-day segment.

**Tag 8 subtype 1 `ppg_hrv`** — record bytes (`A=38`, `W=0x0961`):
`6109 01` + 35-byte payload
`000a97131c53010000e015641f001e00dc000000a00000001801000024000000000000`

Expected `PPGHrvInfo`: `timestamp=1717200000`, `timezone=28`, `status=3`, `rmssd=42`, `lf=700`,
`hf=800`, `hr_30s=62`, `br_30s=15`, `sdnn=55`, `sd1=40`, `sd2=70`, `confidence=9`
[V] `rea-output/coros/spec/C_daily_native.md` §7.

### 9.3 Legacy daily decode output (for comparison)

`W4Parser.parse(rawA, rawB, ..., personInfo, timezone)` calls native `doParseToBuffer` and wraps the
returned block stream in `W4ParseResult`
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Parser.java:803-827`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4ParseResult.java:15-30`. The stream
uses the same `[type][len][crc16][data]` container; types: 83 HRV buffer, 86 fitness other, 87 sleep
records (`W4FitnessSleepInfoEntity`), 89/94 parse status, 90 time segments, 95 day boundaries, 96
timezone changes, 97 heart-rate records, 98 minute records, 99 labels/sleep curve
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4ParseResult.java:121-166`. This
is decoded output, not the raw daily wire layout; the raw grammar is in §9.2
[V] `rea-output/coros/spec/C_daily_native.md` §1. Note that this legacy path uses a **2015** minute
epoch (`W4Minute.BEGIN_SECONDS = 1420041600`), distinct from the daily blob's **2014** device epoch
(§9.2.4).

## 10. Field semantics, units and mapping

### 10.1 Time base and timezone

- **Device-epoch seconds** = Unix − `1388534400` (2014-01-01T00:00:00Z). This is the time base of
  SYNC_TIME `utc`, CONNECT_BOND `utc_count`, the passive cmd-8 reply and the cmd-124 "now" field
  [V] `rea-output/coros/spec/A2_helpers.md` §§4, 5,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/n0.java:95-106`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:191`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:642`; helper `d()` computes
  `(now_ms+500)/1000`, then subtracts 1,388,534,400 if at/above that epoch [V]
  `rea-output/coros/recovered_8.dex` (`com.google.zxing.datamatrix.encoder.b:21-23`),
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/util/e.java:138-140`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/weloop/entity/W4Constants.java:6`.
  `SynBlockHeader.start_utc` is Unix seconds [I] because it builds the sport file name and must match
  `SportInfo.sportStartUtc/1000` (`SportInfo` stores ms)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/SyncParamKt.java:51-54`,
  `rea-output/coros/jadx-recovered/dex9/sources/vc/h.java:206-220`.
  The daily-blob parser uses the same 2014 epoch; tags 1/2 are **minutes** since it, all other daily
  records seconds (§9.2.4).
- Timezone fields are **signed bytes in quarter-hours**: `(UTC offset minutes)/15`, the *current*
  offset including DST, truncated toward zero. `d1.d()` = minutes/15 and `d1.f()` = minutes/30; SYNC_TIME
  and the cmd-8 reply send **`f` first, then `d`**, while CONNECT_BOND `time_zone` and cmd 124 send only
  `d` [V] `rea-output/coros/spec/A2_helpers.md` §2,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/n0.java:103-104`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/t.java:24-25`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:192`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:643`; legacy structs name the field
  `timezoneIn15Minutes`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4TimezoneRecord.java:27-31`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Minute.java:70-78`.
- Legacy `W4Minute` compressed timestamps are **minutes since 2015-01-01 00:00 UTC**
  (`BEGIN_SECONDS = 1420041600`)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Minute.java:12,63,99`.
- Legacy sport summary/lap timestamps and durations are centiseconds in the raw record and are multiplied
  by 10 to **milliseconds** on decode
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemActivityPackage.java:136-147`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemNewLapInfoPackage.java:51-65`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/weloop/entity/W4SummaryInfo.java:73-140`.

### 10.2 Daily summary, steps, calories, distance

`CRSLDaily.DailySummaryInfo`
[V] `rea-output/coros/native/protos/CRSLDaily.proto`: `total_steps(1)` count; `total_calories(2)`
accumulates the daily tag-2 calories (`calorie_cal`; unit follows that field, cal — no separate
active/total pair [V accumulation, I unit]); `floors(3)` count; `total_time(4)` **minutes** [V
§9.2.3]; `target_calories(5)` kcal [I]; `target_time(6)` minutes [I].

`DailyTimeSegment` gives `time_index(1)`, `duration_minute(2)`, `calorie_cal(3)`, `step(4)`
[V] `rea-output/coros/native/protos/CRSLDaily.proto`; it has **no distance field**. The v2 daily grammar
has no distance either: tag 2 carries start/end minutes, duration, calories and steps only
[V] `rea-output/coros/spec/C_daily_native.md` §2.3. Daily distance must therefore come from legacy
`W4Minute.distanceInCm` (centimetres)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Minute.java:70-78`, which packs
step/calorie/distance as three 18-bit values plus a 24-bit minute index in 10 bytes
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Minute.java:43-67`, or from sport
data / a phone-side estimate [I].

### 10.3 Heart rate

| source | fields | unit |
|---|---|---|
| `DailyHrmInfo` | `time_index(1)`, `hrm(2)`, `auto_detect(3)`, `timestamp(4)`, `timezone(5)`, `type(6)` | bpm; `time_index` = local 5-min segment index 0..287 [V §9.2.3]; `timestamp` Unix s (device epoch converted); `timezone` signed 15-min units; `type` 0 = normal (tag 1), 1 = resting marker (tag 10) [V `rea-output/coros/spec/C_daily_native.md` §§2.2, 2.13] |
| `DailyRhm` | `hr(3)`, `hr_rest(11)` | bpm |
| `SleepSummary` | `min_heart(11)`, `max_heart(12)`, `ave_heart(13)` | bpm |
| `DailySleep.hearts` | repeated `TimeValueItem{time(1),value(2)}` | bpm; time = minute offset into sleep [I] |

[V] `rea-output/coros/native/protos/CRSLDaily.proto`,
`rea-output/coros/native/protos/CRSLDailySleep.proto`.

### 10.4 Sleep

Daily sleep input comes from tags 4 (stage timeline), 5 (sleep-HR bursts) and 9 (delta-coded sleep HR);
**staging is watch-side**, while session assembly and scoring are phone-side (§9.2.6)
[V] `rea-output/coros/spec/C_daily_native.md` §4.

`SleepSummary` is the canonical session header
[V] `rea-output/coros/native/protos/CRSLDailySleep.proto`:

- `start_timestamp(1)`, `start_timezone(2)`, `end_timestamp(3)`, `end_timezone(4)` — Unix seconds [I],
  quarter-hour timezone [V]; `happen_day(5)` YYYYMMDD [I].
- `total_time(6)`, `awake_time(7)`, `light_time(8)`, `deep_time(9)`, `eye_time(14)`, `awake_num(10)` —
  minutes/count [I]; explicit seconds versions are `total_time_second(26)`, `awake_time_second(27)`,
  `light_time_second(28)`, `eye_time_second(29)`, `deep_time_second(30)` [V].
- `min_heart(11)`, `max_heart(12)`, `ave_heart(13)`; `hr_interval(15)`; `sleep_algo_version(16)`;
  `local_id(17)`, `device_name(18)`.
- HRV: `ave_hrv(19)`, `hrv_base(20)`, `hrv_std(22)`, `wear_days(21)`.
- `is_main_sleep(35)`, `is_nap_sleep(37)`, `sleep_survey_slot(38)` — main/nap distinction [V].
- `DailySleep`: `summary(1)`, `range(2)`, `hearts(3)`, `heart_ui(4)`, `hrvs(5)`, `range_ori(6)` [V]
  `rea-output/coros/native/protos/CRSLDailySleep.proto`.

Stage enum (`SleepRange.type`, field 3)
[V] `rea-output/coros/native/protos/CRSLDailySleep.proto`: `Awake=0, Light=1, Deep=2, Eye=3,
TakeOff=4, Activity=5, Fuzzy=6`. `SleepRange` = `location(1)`, `length(2)`, `type(3)` plus original-range
variants (4–6) [V].

Legacy binary equivalent confirms the layout: summary `i32 start/end`, timezone `u8`, `u16`
total/awake/light/deep minutes, `u16 awake_num`, `u8 min/max/ave HR`, `u64 localId`, `u16 eye_time`,
`u16 hr_interval`, `u8 algo_version`; ranges are 5 bytes (`u16 location, u16 length, u8 type`); heart
samples are 3 bytes (`u16 minute-offset, u8 bpm`)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4FitnessSleepInfoEntity.java:178-222`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4SleepRange.java:14-41`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4SleepHeart.java:32-35`.

### 10.5 HRV

| source | fields | unit |
|---|---|---|
| `SleepSummary` | `ave_hrv(19)`, `hrv_base(20)`, `hrv_std(22)` | ms [I] |
| `DailySleep.hrvs` | repeated `TimeValueItem` | ms [I], time = minute offset [I] |
| `DailyRhm` | `hrv_value(4)` | ms [I] |
| `PPGHrvInfo` | `rmssd(4)`, `lf(5)`, `hf(6)`, `hr_30s(7)`, `br_30s(8)`, `sdnn(9)`, `sd1(10)`, `sd2(11)`, `confidence(12)`, `status(3)`, `timestamp(1)`, `timezone(2)` | HRV indices ms [I]; lf/hf power [I]; br breaths/min [I] |
| `DailyHappenDayInfo.ppg_hrv(13)` | repeated `PPGHrvInfo` | as above |

[V] `rea-output/coros/native/protos/CRSLDaily.proto`,
`rea-output/coros/native/protos/CRSLDailySleep.proto`.

Daily-blob sources: tag 8/0 → `HrvItem`, 8/1 and 8/5 → `PPGHrvInfo`, 8/2 → `hrv_base` timestamp,
8/3 → `DailyRhm.hrv_value`. The phone selects the `hrv_base` candidate and computes
`ave_hrv/hrv_base/hrv_std` and the sleep scores [V] `rea-output/coros/spec/C_daily_native.md`
§§2.6-2.11, 4.

### 10.6 SpO2, stress and respiratory rate

- SpO2: `DailyRhm.spo2(7)` percent [I]; in the daily blob it is the 7-bit field at tag 8/3 offset 8
  (bits 6..12). No separate SpO2 file/command; feature flag `SPO2=40` only advertises support
  [V] `rea-output/coros/spec/C_daily_native.md` §2.9,
  `rea-output/coros/native/protos/CRSLDaily.proto`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/FunctionCode.java:1288`.
- Stress: `DailyStress` comes from tag 8/4 (`stress(3)`, `stress_hrv(4)`, `stress_hr(5)`, `score(6)`,
  `score_hrv(7)`, `score_hr(8)`, `timestamp(1)`, `timezone(2)`); `DailyRhm.stress(9)`,
  `stress_level(10)` come from tag 8/3
  [V] `rea-output/coros/spec/C_daily_native.md` §§2.9-2.10,
  `rea-output/coros/native/protos/CRSLDaily.proto`. Score range is not declared; the UI summary has
  `ave_stress`/`stress_total_time` [V] — treat 0–100 as unverified [I/open question].
- Respiratory rate: `DailyRhm.br(6)` (tag 8/3 u16 bits 0..5) and `PPGHrvInfo.br_30s(8)`
  (tag 8/1/8/5), breaths/min [I]
  [V] `rea-output/coros/spec/C_daily_native.md` §§2.7, 2.9, 2.11,
  `rea-output/coros/native/protos/CRSLDaily.proto`.
- Gating flags: `SUPPORT_SLEEP_HRV=75`, `SUPPORT_STRESS=81`, `SUPPORT_SLEEP_V3=186`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/FunctionCode.java:1323,1329,1418`;
  they add no new BLE transactions in this stack.

### 10.7 Workouts

Binary summary block 128 (`ItemActivityPackage.unpack`)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemActivityPackage.java:120-180`,
in raw order after `version u8, headLength u8, baseLength u16, diffLength u16`:

| field | raw type | decoded unit |
|---|---|---|
| deviceName | 32-byte ASCII at `headLength`; deviceType u8 | enum |
| startTimestamp / endTimestamp | i64 centiseconds ×10 | Unix ms [I] |
| startTimezone / endTimezone | u8 | 15-min units |
| sportMode / mode / subMode | u8 each | `CRSLSportMode`, `W4Mode`, sub-mode |
| lapDistanceInCm | i32 | cm |
| metricInch / lapCount | u8 / u8 | 0 metric, 1 imperial / count |
| distance | i32 /100 | metres |
| sportDuration | u32 centiseconds ×10 | ms |
| calorie | i32 | calories [I: kcal vs cal not stated] |
| avgHeartRatePerMin / maxHeartRate / minHeartRate | u8 each | bpm |
| hrmVo2max | i32 | ml/kg/min [I] |
| avgTempC / elevationInMeter / declineInMeter | i8 / i16 / i16 | °C / m / m |
| sportType | u16 near end | `CRSLSportType` |

Lap records (block 129)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemNewLapInfoPackage.java:32-125`:
`recordUtc` (i32 s, later i64 centiseconds ×10 → ms), `index`, `lapMode`, `duration` and
`pauseDuration` (centiseconds ×10 → ms), `distanceInCm`, `calorieInCal`, `avg/max/minHeartRate` (bpm),
`avgTempC`, `elev_gain`/`total_descent` (m [I]), `lap_type`, `lap_uuid`, GPS start/end lat/lon (1e-7
deg). The app adds the sport-type value into the first lap's cumulative distance (`+ i3`); this looks
like a legacy sentinel/bug and should not be copied
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemNewLapInfoPackage.java:120-125`.

**Block 129 run-lap trailer** (settled 2026-11-29). After the common lap fields the parser reads a
run-specific trailer starting at payload offset **92** (7-byte TLV header + `baseLength` 85) [V]
`rea-output/coros/spec/qa/ts_block129_trailer.log`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemNewLapInfoPackage.java:238-281`:

| +off | type | field |
|---:|---|---|
| 0 | i32 | `step` |
| 4 | u16 | `avgStepLen` (value masked to 8 bits; the read still consumes 2 bytes) |
| 6 | u8 | `avgCadence` |
| 7 | u8 | `maxCadence` |
| 8 | u16 | `avgMovePace` |
| 10 | u16 | `maxPace` |
| 12 | u16 | `avgPace` |
| 14, 16 | u16 | unused |
| 18 | u16 | `lap_google_ele_asc` |
| 20 | u16 | `lap_google_ele_desc` |
| 22 | u16 | `power` |
| 24 | u16 | `efficiency` |
| 26 | u16 | `vertical_ratio` |
| 28 | u16 | `avg_ground_time` |
| 30 | u16 | `avg_ground_balance` |
| 32 | u16 | `avg_vertical_vibration` |
| 34 | i16 (signed) | `lap_max_slope` |
| 36 | u16 | `lap_legstiffness` |
| 38 | u8 | `grading_system` |
| 39 | u8 | `lap_max_grade` |
| 40 | u8 | `lap_situation` |
| 41 | u16 | `lap_falls` |
| 43 | u32 | `lap_max_fall_height_cm` (`0xFFFFFFFF` = no page) |
| 47 | u16 | `lap_climb_floors` |
| 49 | i16 (signed) | `lap_avg_slope` |
| 51 | 33 bytes | `cpName`, read only when ≥ 33 bytes remain |

This is the **step-first** order, not the block-128 order; `avgStepLen` is a u16, so `avgCadence` is at
+6, not +5 (earlier prose that put cadence at +5 was off by one from that field onward). A standard
92-byte trailer reads only `cpName` (+51..+83); +84..+91 are unread. When the trailer is larger
(`remaining ≥ 96`, i.e. `diffLength ≥ 147`) the parser skips the +84..+141 span, reads and discards an
i32 at +142, then reads `recoveryHR` at +146. The older synthetic test vector was generated from the
block-128 layout and must not be reused for 129; a correct trailer begins
`e8 03 00 00 6e 00 55 5c ...` (step 1000, avgStepLen 110, avgCadence 85, maxCadence 92)
[V layout from the app's parser; I: no real capture on disk yet, validate 129 first when one arrives].

GPS blocks 100–106/166 must be zipped by index, not by block order
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemGpsPackage.java:45-65`;
scales: lat/lon `/1e7` degrees, altitude/accuracy/speed `/10000`, distance `/100` metres, time `u32`
Unix seconds [I] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4GpsArray.java:63-108`.
Workout HR curves (blocks 126/127) are compressed sections
`[start_sec i32][section_len i32][value_size=8][interval_sec u8][u64 value...]`; values are bpm [I]
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/sportdataitem/ItemFrequencyPackage.java:38-76`.

Sport type enum (`CRSLEnumDefine.EnumSportType.CRSLSportType`), selected values:
`OUTDOOR_RUN=100`, `INDOOR_RUN=101`, `TRAIL_RUN=102`, `OUTDOOR_BIKE=200`, `POOL_SWIM=300`,
`OPEN_WATER=301`, `STRENGTH=402`, `WALK=900`, `HYBRID_FITNESS=1200`, `TRIATHLON=10000`,
`FREE_COMBINE=10001`; full table in the proto
[V] `rea-output/coros/native/protos/CRSLEnumDefine.proto`. `SportInfoPb` (block 191) also has
`record_type(1)`, `data(2)`, `version(3)` [V] `rea-output/coros/native/protos/sportinfo.proto`.

### 10.8 Mapping to our record types

| COROS source | our record | conversion |
|---|---|---|
| `DailySummaryInfo.total_steps(1)`, `DailyTimeSegment.step(4)`, `W4Minute.step` | step count | as-is |
| `W4Minute.distanceInCm` | distance | `/100` → metres; the v2 daily blob has no distance field (§9.2.3) |
| `DailySummaryInfo.total_calories(2)`, `DailyTimeSegment.calorie_cal(3)`, `W4Minute.calorieInSmall` | calories | daily tag-2 cal accumulated as-is [V]; minute "small" cal → `/1000` [I] |
| `W4SportSegmentTime.calorieCal`, lap `calorieInCal` | workout calories | cal → `/1000` kcal |
| `DailyHrmInfo`, `DailyRhm.hr`, `DailySleep.hearts`, sport frequency 126/127 | HR sample | bpm + epoch timestamp |
| `DailyRhm.hr_rest(11)` | resting HR | bpm |
| `SleepSummary.min/max/ave_heart` | sleep HR summary | bpm |
| `SleepSummary` + `DailySleep.range` | sleep session + stages | start/end Unix s; SleepType enum; minutes; main/nap flags |
| `SleepSummary.ave_hrv(19)`, `hrv_base(20)`, `DailySleep.hrvs(5)`, `DailyRhm.hrv_value(4)`, `PPGHrvInfo` | HRV sample / baseline | ms [I] |
| `DailyRhm.spo2(7)` | SpO2 sample | percent [I] |
| `DailyStress.stress(3)`, `DailyRhm.stress(9)` | stress sample | 0–100 unverified [I] |
| `DailyRhm.br(6)`, `PPGHrvInfo.br_30s(8)` | respiratory rate | breaths/min [I] |
| sport summary 128 / `SportSummaryPb` | exercise session | start/end ms, duration ms, distance m, calories, avg/max HR, sport type |
| sport lap 129 / `SportLapPb` | exercise laps | start ms, duration ms, distance cm, calories, avg/max/min HR |
| GPS blocks 100–106/166 | GPS track | lat/lon 1e-7°, alt/acc/speed 1e-4, distance /100 m, time s |

## 11. Errors, protocol_ret and recovery

- `protocol_ret` is a per-command byte: `1` = success, anything else is an unenumerated command failure
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:190-210`.
  Internal stop codes are packed by `l1.b(cmd, sub, arg, ret)`; only ret 1 (`l1.a`) is success, other
  constants (21, 22, 253 …) are internal and their names (`ge.a.*`) live in a non-recovered class
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l1.java:8-21` [I].
- Reconnect triggers: write-callback status != 0, callback order mismatch, 5 s callback watchdog, GATT
  dead-object on write, notification-enable failure, discovery failure, protocol load failure
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1677-1879,540-617,1003-1008`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/d0.java:374-382`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:182-211`.
- Before disconnect/reconnect the app calls reflective `BluetoothGatt.refresh()` (`util/g.b`), then
  disconnects/closes and lets the connector retry with backoff
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/util/g.java:17-30`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/m1.java:1290-1313`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/d0.java:374-382`.
- `onServiceChanged` forces re-discovery, but is rate-limited to one re-init per 5 minutes; a second
  event within 5 min is ignored
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/h0.java:392-437`.
- The connector retries with deadlines/backoff and treats GATT 133 specially (only the first two
  attempts get the 133 tolerance), else classifies a physical failure
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/m1.java:769-818`.
- Command failures during sync are usually handled by transaction retry (3 for time sync, 20 s resend
  for sync data) rather than reconnect (§5.4). Stop-code handling is in §8.6.

## 12. Open questions

1. **MTU**: the stack never calls `requestMtu`, so how N exceeds 20 on a real watch is unknown; the
   `ble_mtu * 20` assignment after bond looks like a unit mismatch
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:153-175`.
2. **Device cmd 8 payload byte 0**: ignored by the app; likely charging state [I]. Not resolved in the
   recovered code [V] `rea-output/coros/spec/A2_helpers.md` §4.
3. **Daily blob first header / `unit_count B`**: `B` is set only by a preceding v2 block header; a real
   capture is needed to confirm that every device blob starts with the 16-byte header and that `B` is
   always 1 (the test vectors assume it) [V/I] `rea-output/coros/spec/C_daily_native.md` §§1.2.3, 8.1.
4. **Daily distance source**: absent from tag 2 and from `DailyTimeSegment`; the phone must use legacy
   `W4Minute`, sport data or an estimate [V] `rea-output/coros/spec/C_daily_native.md` §§2.3, 4, 8.5.
5. **`fitness_hrv` (8/0) byte→`HrvItem` mapping**: taken from the native stores; the vendor debug log
   labels some bytes differently. Verify `hrv_base`/`hrv_score` on a capture before trusting them
   [V/I] `rea-output/coros/spec/C_daily_native.md` §§2.6, 8.3.
6. **`common_debug` (tag 11) bit layouts**: subtypes 0/1/4 are [I] (diagnostics only)
   [V] `rea-output/coros/spec/C_daily_native.md` §§2.14, 8.4.
7. **Live-HR wiring**: `l2` is constructed but the result is discarded in `g()`; the 204→HrSample
   registration is not visible
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:673-675`.
8. **Bonding**: whether a V2 watch requires OS pairing and what triggers the pairing prompt is not
   settled; only the legacy connector calls `createBond`
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/a.java:394-411`.
9. **Auth codes**: SEND_AUTH `protocol_ret` values and the state machine after AUTH_FAILED are not
   enumerated [V] `rea-output/coros/spec/A2_helpers.md` §4. (Checksum scope is now resolved: default on,
   then `is_check_cmd` after CONNECT_BOND — §4.2/§5.1.)
10. **`C2 00 01` packets**: handling is known (log-suppressed, dispatched, no registered transaction,
    never answered), but the meaning is not recoverable from the recovered code
    [V] `rea-output/coros/spec/A2_helpers.md` §8,
    `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1468-1473`.
11. **V1 framing**: `pc.i` reuses the V2 command-channel UUIDs with a different stack (`sc.*`); not
    distilled.
12. **`cmd_reverse`**: purpose not documented (`custom_info` is resolved as the `dataCollectSwitch`
    mask, default 7) [V] `rea-output/coros/spec/A2_helpers.md` §§5-6.
13. **`SYSINFO_RECORD` (3) and `SYSLOG_RECORD` (4)** have no consumer/decoder in the BLE dex.
14. **Deletion**: whether the watch frees a block after `block_exsit=1`, or only on the separate delete
    command, is not visible.
15. **`LastSyncHeader`/`UserSyncHeader`** schemas exist but are not serialized by the 4.11.8 v2 path;
    their intended producer is unknown.
16. **First-lap `+ sportType`** in the lap cumulative distance looks like legacy behaviour/bug; verify
    against a capture before reproducing.
17. **`DailyParseParam` map-key normalisation**: `gms.y0.a(key)` body not recovered; treat the key as
    opaque [I] `rea-output/coros/spec/C_daily_native.md` §5.
18. **Sleep scoring and HRV baseline algorithms** are known only by their inputs/outputs; they are not
    ported here [V] `rea-output/coros/spec/C_daily_native.md` §§4, 8.8.
19. **`DailySummaryInfo.total_calories` unit (cal vs kcal) and the `DailyStress` score range** are not
    declared in the proto; `total_time` is confirmed as minutes [V §9.2.3].
20. **Daily record stride**: `A*B` matches the 61-byte vector, but an alternative assembly reading of
    the same parser advances by `header_len + A*B`. Check the stride first on a real capture — a shift
    after the first record is the symptom (D-115, §9.2.2).
21. **Block 129 run-lap trailer on hardware**: offsets are settled from the app's own parser
    (`ts_block129_trailer.log`), but no raw capture exists on disk yet. Validate block 129 first when
    a capture arrives before extending its fields to other kinds (§10.7).

## 13. Driver implementation notes

1. Recognise watches by advertised/BT name using the `YfBtDeviceType` prefix/model table; apply the
   vendor normalisation and match with `equalsIgnoreCase` (not `startsWith`) [V §1,
   `rea-output/coros/spec/A2_helpers.md` §7]. Do not scan-filter on UUIDs — the vendor app itself scans
   unfiltered. v1 accepts only the `COROS` prefix (D-113; see `docs/re-evidence/coros/device-names.md`).
2. After connect + discovery, require `6E400001-…-6F6F70` (write `…02…`, notify `…03…`) **and**
   `6E400001-…-E50E24DCCA9E` (write `…02…`, notify `…03…`); otherwise treat as V1/V3/DFU/POD and bail
   out [V §2]. v1 supports V2 only; all other versions fail cleanly.
3. On API 33+ keep writes `WRITE_TYPE_NO_RESPONSE` and use the byte-array `writeCharacteristic`
   overload [V §2].
4. Enable CCCD notifications on every notify characteristic (2 s per descriptor) before any command;
   default packet size N=20, and use MTU-3 only if you actually request an MTU (the vendor fallback is
   20) [V §2].
5. Frame normal channels as `[cmd][remaining][chunk]`; with checksums on,
   `L = ceil((payload_len+1)/(N-2))`, the 8-bit sum is computed once over the payload only and appended
   to the **last** packet. Channel `w` is `[cmd][remaining][0x7F/0xFF][chunk]` with no checksum. Treat
   `[cmd,0,payload]` response byte 2 as `protocol_ret` (only 1 = success); for outer 204 parse
   `BleCmdPb.SlaveAck` after the 2-byte header [V §5].
6. Implement CONNECT_BOND (0xA5) exactly as §4.1; `bond_id` = CRC-32/MPEG-2 (poly `0x04C11DB7`, init
   `0xFFFFFFFF`, no reflection/final XOR) over the account user id as u64 LE, written u32 LE by default
   (u32 BE on the legacy PACE branch); set support_auth=1 and is_check_cmd=1. Do not send
   profile/settings/sync traffic until it returns SUCCESS [V §4, `rea-output/coros/spec/A2_helpers.md` §1].
7. The bind response's `is_check_cmd` controls checksums for the rest of the session; honour it for TX
   and RX [V §4.2].
8. Do not implement keyType 1 (native vendor AES key). For keyType 0 require a user-provided COROS key;
   fail the bind cleanly otherwise [V §4.3].
9. Implement time sync as cmd 140 with the 9-byte payload: `utc` in device-epoch seconds and timezone
   `f` then `d`; optionally answer device cmd 8 with the 7-byte time payload — this is what the vendor
   app does passively [V §5/§6, `rea-output/coros/spec/A2_helpers.md` §4].
10. Health data: expect cmd 124/186 file transfer. The daily blob grammar is documented in §9.2 and the
    block-191 inner TLV in §9.1.1; the remaining decoding work is the sport binary blocks 128/129/GPS
    [V §6].
11. Implement the `[cmd][remaining][payload]` envelope once; keep command and data channels separate
    [V §8.1].
12. Use cmd 186 only for sport/sysinfo/voice discovery; send requested types `{0,2,3}` and parse tags
    88/89 vs other [V §8.2].
13. Persist per-tag `SynBlockHeader` bytes (`<device>_<tag>.blk`) and force marks; send them on the next
    186 query, otherwise every sync is a full sync. Key record entries by
    `start_utc + sport_type + random_flag + device_type + device_id`, never by `block_id` [V §8.3,
    `rea-output/coros/spec/qa/record_entry_identity.log`].
14. Daily is data index 5 and needs no 186 query; drive it with the same 124/125 engine [V §8.8].
15. Request 124 payload must be exactly `dataIndex, offset, syncMode, nowDeviceSeconds, tz15, 3` plus
    the header/file variant. `dataIndex` is the 186 entry tag for sport (88 for `SynFileInfo`, otherwise
    the record tag) and literal 5 for daily — never 0. A sport whole-file transaction re-attaches
    `file_type + file_id` on every headerless request, including after the final ACK [V §6.1,
    `rea-output/coros/spec/qa/sport_index_ack.log`, `rea-output/coros/spec/qa/ts_block124_variant.log`].
16. Send your own cache verdict as `block_exsit` in the first 124 (it overwrites whatever the 186 reply
    said); do not expect a pre-124 skip and do not read `remain_size`. After the 124 reply, advance by
    the block size when the outgoing header had `block_exsit=1`; stop early per §8.5 [V §8.4,
    `rea-output/coros/spec/qa/record_entry_identity.log`].
17. Validate `block_crc32` as JAMCRC (init 0xFFFFFFFF, no final XOR); fall back to CRC16-CCITT-FALSE
    when the field is 0 [V §8.5].
18. Retry a bad block at most 3 times, then stop with an error code; do not silently truncate [V §8.5].
19. Write blocks at `index*block_size` and support resume from an existing prefix; ack with cmd 125
    only after CRC success. The ack is `i32 offset | u8 status | u8 dataIndex | extra`, where extra is
    `i32 file_type + i32 file_id` for tag 88, `u8 len + header` for a record entry with a next header,
    and nothing for daily [V §8.5, `rea-output/coros/spec/qa/sport_index_ack.log`].
20. Treat stop codes as success iff the top byte is 0; do not map them to `SynStopType` [V §8.6].
21. Parse sport files as `W4DataBlock` streams; handle 128/129 for older files and 191 for newer ones.
    A 191 payload is a 7-byte-header TLV (`record_type, len, crc16, payload`), then `SportSummaryPb`
    (type 0), `SportLapPb` (1) or strategy bytes (3). Decode `FieldValue` as plain optional fields
    rather than a oneof: the vendor's single `data` oneof also holds `data_type/unit_type/scale`
    [V §9.1, §9.1.1, `rea-output/coros/spec/qa/fieldvalue_check.log`].
22. Zip GPS arrays by index and apply the scales in §10.7; reject invalid lat/lon [V §10.7].
23. Parse the daily blob per §9.2: magic-delimited records, v2 block header first (gives `unit_count B`),
    then tags 0-13 / tag-8 subtypes; use the 2014 device epoch and 5-min `time_index` slots. Keep the raw
    file so unknown fields can be re-parsed after a parser update [V §9.2,
    `rea-output/coros/spec/C_daily_native.md`].
24. Implement v1 daily (cmd 182 channel 1/2) only if it is in scope; otherwise gate the driver to V2 and
    report unsupported [V §8.9].
25. Live HR: implement 204/205 enable and parse `HrSample` (or the `l2` 8/16-bit shortcut) from 204
    notifications [V §7].
26. Reconnect on write-callback error/order mismatch/watchdog and refresh the GATT cache first
    (reflection `refresh()`), then reconnect with the connector's backoff [V §11].
27. Take battery from GATT `2A19` notifications (byte 0) or from device cmd 8 frame byte 3; there is no
    battery-level command to send [V `rea-output/coros/spec/A2_helpers.md` §4].

## 14. Out of scope

DFU (`nc.a` / `oc.a`), the V3 helmet/accessory stack (`wc.a`), the POD channel (`ADF70001…`), the voice
assistant service (`DC522617…`), the V1 stack (`pc.i`/`sc.*`, except the legacy daily path noted above),
watch-face/music/POI features and the official **COROS Partner SDK** (AIDL `ICRSPartnerBleService`,
documented in the strings-only analysis) are not part of the direct-BLE watch protocol covered here. The
Partner SDK remains a separate integration path and is not implemented by this driver (D-106, D-113).
