# COROS Android 4.11.8 — BLE device protocol (direct watch connection)

**History.** Versions of this document before 2026-11-28 were reconstructed from `strings`/class inventory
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
> `recovered_constants.md` (constant tables). Line numbers refer to the recovered sources.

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
  name, matches it against per-type prefix lists first and model lists second; unmatched names become
  `NULL`. Normalisation strips a trailing `" <hex>"` serial suffix (e.g. `PACE 2 A1B2C3` → `PACE 2`)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceType.java:73-143`.
- Static type table (type id → name prefixes / models), key rows
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceType.java:147-220`:
  `COROS_PACE`=9 (`PACE`, `COROS PACE`), OMNI=11, LINX=13, B13/APEXs=14, B15/APEX=15, B16/VERTIX=16,
  B17/VERTIX R·APEX PRO=17, HA05/06/07 SafeSound=18-20, FD01/POD=21, B18/PACE 2=22, B19/VERTIX 2=23,
  M1D/KIPRUN 500·GPS 500=24, B20/APEX 2 Pro=25, B21/APEX 2=26, FD05/POD 2=27, BY01/LYNX·DURA=28,
  HR31=29, FD02=30, FD03=31, B15D/GPS 900=32, S501/HYDROP=39, OTHER=100.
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
   command 8 (`BACKGROUND`) with a 7-byte time payload `utc u32 LE | tzA u8 | tzB u8 | 12h-flag u8`
   (10-byte frame incl. checksum, e.g. `08 00 40 C2 0A 6B 1C 00 00 93`)
   [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/t.java:19-35`,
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
are the constructor arguments, packing LSB-first [I]
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBond.java:10-41`.

| off | size | field | source / meaning |
|---|---|---|---|
| 0 | 1 | `phone_type` | 1 = Android, 0 = iOS [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:182-184` |
| 1 | 4 | `bond_id[4]` | hash helper `je.b.a(seed=-1, 8, userId u64 LE)` output as u32 LE; helper class not recovered, CRC32-like [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/param/YfBtParamConfig.java:83-103` [I] |
| 5 | 4 | `utc_count` | current UTC seconds [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:191-192` |
| 9 | 1 | `time_zone` | `d1.d()` time-zone byte [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:193` |
| 10 | 1 | `language` | device language setting [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:194` |
| 11 | 1 | packed flags | bit0 `time_format`, bit1 `metric_inch`, bit2 `activate`, bit3 `defaultmap`, bit4 `ignore_bond`, bit5 `support_auth` (set to 1), bits6-7 `temp_reverse` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBond.java:33-39`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:195-200` |
| 12 | 4 | `custom_info` | device settings mask [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:200` |
| 16 | 1 | `cmd_reverse`(7) + `is_check_cmd`(1) | `is_check_cmd` is set to 1 [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBond.java:40-41`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:196` |

Size 17 bytes [I from the width table]. `YfBtSystemBondPod2` appends one `bond_count` byte;
`YfBtSystemBondAuth` additionally appends a `YfBtAuth` struct (7-byte header [I]) and, if present, the
raw auth blob [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBondPod2.java:8-12`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtSystemBondAuth.java:6-9`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:200-212`.

### 4.2 Bind response

Response struct `YfBtResultSystemBond` is parsed by the app: `bond_state` (4 bits) + `version` (4 bits)
share the first byte; then `ble_mac[6]`, a union `u = YfBtSystemAct{setting | userid u64 | authState}`,
`vendor_id`, `vendor_lock_mode`, `vendor_lock_state`, `ble_mtu`, `res_ota`, `is_check_cmd`
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/result/YfBtResultSystemBond.java:10-56`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/result/YfBtSystemAct.java:7-20`
(`isUnion()` true). `bond_state` values: -1 BEFORE_BIND, 0 RECOVERY, 1 SUCCESS, 2 BOND_BY_OTHER,
3 UNACTIVATED, 4 UN_AUTH, 5 AUTH_FAILED, 6 NOT_PAIRED
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/DeviceBindState.java:57-84`.

The response's `is_check_cmd` byte toggles frame checksums for the rest of the session; `version >= 3`
triggers the `ble_mtu * 20` N change; SUCCESS sets `t1.p = true` and releases the command queue
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/v0.java:77-87,153-186`.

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

A. **Command writes** (`sendCmd`, used on `t` and on `w` for notifications/voice):
   `[cmd u8][remaining-packets u8][payload chunk]` with chunk = `N-2`; the final packet is shorter and,
   when checksums are enabled (`is_check_cmd`), ends with one checksum byte = sum of all payload bytes &
   0xFF — A normal channel with empty payload sends `[cmd][0x00]`; on data channel `z` it would be
   `[cmd]`. `remaining-packets` counts down: L-1 on the first packet, 0 on the last
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1953-2001,1930-1951`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:810-833`.
B. **Special command channel `w`** (`6E400002-…-7F7F70`): `[cmd u8][remaining u8][seq u8][payload chunk]`,
   chunk = `N-3`, no checksum. The first packet of a multi-packet message has bit 7 of `seq` set; a
   single-packet message also carries bit 7. The sequence counter `GattCallbackV2.k` starts at -1, is
   masked with 0x7F on each send and is never incremented, so `seq` is effectively `0x7F`, first packet
   `0xFF` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1914-1952,96`.
C. **Bulk data writes** (`sendData`/`sendPodData`, used on `z` and POD `D`): exactly `N`-byte fragments
   from `je.a.c(N, headerByteCount, payload)`; the first 0-3 bytes are filled by `applyValueIndex()` per
   the device-negotiated `supportIndex` (none / packet / file / both), with no cmd, countdown or checksum
   visible [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:399-425,912-960`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/t1.java:500-551` (`je.a.c` itself is not recovered).

Reassembly of command notifications (`uc.k1.receiveCmd`): keyed by byte 0; `len <= 2` is delivered as-is;
`byte1 != 0` appends bytes 2.. to a per-cmd buffer; `byte1 == 0` closes it, appends the last bytes
(dropping/validating the checksum when enabled and cmd != 165), and delivers a synthetic
`[cmd, 0, payload…]` buffer to the transaction
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:781-834`. If checksums are on and
`cmd == 165` the last byte is not treated as a checksum
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:801-805`. A `C2 00 01…` notification is
explicitly skipped by the logger (likely a protocol control packet)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1468-1473`.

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
2. `SYNC_TIME` (cmd 140 = 0x8C, 9-byte payload: `utc u32 LE | tzA u8 | tzB u8 | 12h u8 | ms u16 LE`)
   for 2026-11-28T12:00:00Z (`utc = 0x6B0AC240`, tz bytes 0x1C/0x00, ms 0):
   `8C 00 40 C2 0A 6B 1C 00 00 00 00 93`
   [V] payload builder `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/n0.java:95-106`,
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
5. CONNECT_BOND (cmd 165 = 0xA5), illustrative `bond_id = 68 79 CE 7E` (hash output not reproducible
   from the recovered helper), utc 0x6B0AC240, tz 0x1C, language 0, flags 0x26 (metric+activate+
   support_auth), custom_info 0, is_check_cmd=1:
   `A5 00 01 68 79 CE 7E 40 C2 0A 6B 1C 00 26 00 00 00 00 80 67`
   [V] layout §4.1; checksum by §5.1.

Fragmentation example: a 30-byte payload on channel `t` becomes `[cmd][1][18 bytes]` then
`[cmd][0][12 bytes + checksum]` = 20 + 15 bytes
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1962-1995`.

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
| SYNC_TIME | 140 `8C` | `utc u32 LE, tzA u8, tzB u8, 12h u8, ms u16 LE` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/n0.java:95-106` | empty/`protocol_ret` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2269-2274` |
| SEND_USER_INFO | 139 `8B` | `YfBtPerson` struct: `height u8, weight u8, age(7)+sex(1), target_steps u32, target_calories u32, target_time u32, hr_zone[6] u8, hundred_step_k u16, hundred_step_b u16, user_id u64, phone_name[19], hr_zone_flags(2+5+1), max_hr u8, rest_hr u8, sleep_start hh/mm, sleep_stop hh/mm, stryd_cp_utc u32, stryd_cp(10)+muti_conn(1)+reverse(5), hrv_base u8, hrv_morning_count u8, hrv_morning_utc u32` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/YfBtPerson.java:8-33`, `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:1918-2004` | `protocol_ret` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:1918-2004` |
| GET_SPORT_SUM | 144 `90` | empty [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/m.java:42-46` | after `[cmd,0]`: `steps u32, distance_cm u32, calories u32`; if len>16: `total_time_s u32, month u8, day u8, floor u16`, else `total_time_min u16` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/m.java:10-39` |
| GET_DAILY_DATA | 124 `7C` on cmd channel; file bytes on data notify | sync request with `dataIndex=5`, see §8 [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:16-31` | opaque daily blob (stored as "original") [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:40-57` |
| GET_SPORT_DATA | 186 `BA` then 124 `7C` per file | header-list request §8.2; then one 124 transfer per file | headers + `SynRecordInfo`/`SynFileInfo`; file bytes on data notify [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/l0.java:192-229`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/m0.java:422-435,519-548` |
| TRACK_LIST | 170 `AA` | `op u8 = 0` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/i1.java:244-251` | `[cmd,0]`: `status u8, maxItems u8, totalItems u8, itemMtu u8, u16, then entries itemMtu bytes each: index u8, id u64 (byte-reversed), crc u16, modify_version u16` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/i1.java:46-90` |
| GET_DEVICE_FILE | 182 `B6` | `subCmd u8, count u32, fileType structs…` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/param/QueryDeviceFileParam.java:22-42` | after `[cmd,0]`: `status u8` (1=ok), `count u32`, then `FileHeaderStruct` followed by its `len` bytes, repeated [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:289-325` |
| GET_CHARGING_STATE | 163 `A3` | empty [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:1456-1458` | `protocol_ret` (value not surfaced by app) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j1.java:2060-2064`, `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:915-925` |
| DEVICE_PROFILE | 176 `B0` | type bytes `{0,1,2,4}` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:133-155` | after `[cmd,0]`: `status`, then repeated `[type u8][len u8][value]`; type 4 = protocol version u16 LE [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/c1.java:16-67` |
| GET_SETTINGS | 167 `A7` | sequence of `YfBtSettingType.ordinal()` bytes; a single-type request is prefixed with `SWITCH` (0) [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:2083-2113` | after `[cmd,0]`: repeated `[type u8][len u8][value]`; parser maps SWITCH/ALARM/FW_INFO/SN/… [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/y0.java:986-1110` |
| HR broadcast on/off | 204 `CC` (outer), inner 205 `CD` | `MasterSend{MasterSendCmd{cmd=205, extra=HrmBroadcastSwitch{onoff u8, sport_start_utc u32}}}` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:66-75` | `SlaveAck` with inner cmd 205 and `protocol_ret==1` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/HeartRateBroadcastRequest.java:190-210` |
| BACKGROUND / time | 8 (device-initiated) | watch sends cmd 8; app replies with 7-byte time payload [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/t.java:19-35` | app treats `data[3]` as battery percent [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/t.java:36-39`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:694-726` |
| battery | standard GATT | read/notify `00002A19` in `0000180F` [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/m0.java:33-48`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/k2.java:24-46` | `u8` percent [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/k2.java:32-44` |
| device info / firmware | standard GATT DIS `0000180A` | read `2A24` model, `2A25` serial, `2A27` firmware, `2A28` hardware [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/m0.java:53-245`, `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/x0.java:34-52` | UTF-8 strings; firmware stored raw, hardware `2A28` split on spaces (`[vendor] [version] [build]`) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/m0.java:53-90,223-245` |

### 6.1 Sync-data request (cmd 124 = 0x7C)

`uc.f1` builds the request and handles the transfer
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:637-674,732-969`:

```
u8  data_index              // 0,3,5,... ; see §8.1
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

- **Sleep**: no sleep command exists in V2. Sleep is part of the daily sync payload (`GET_DAILY_DATA`,
  data index 5) and/or the generic record list; the app stores the raw blob and parses it elsewhere
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:40-57`,
  `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1057-1071` [I on which blob contains sleep].
  `getSleepData` / `getHrvStatus` are not BLE tasks in 4.11.8: `YfBtCmd` only has `GET_DAILY_DATA`,
  `GET_SPORT_DATA`, `GET_SPORT_SUM`, etc.
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/YfBtCmd.java:26-28`.
- **HRV/dynamic HR**: `SLEEP_HRV_HISTORY` / `SLEEP_HRV_HISTORY_30` are *settings types* (ordinals 14/15)
  pushed cloud→device, not a watch→phone read
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/YfBtSettingType.java:8-57`,
  `rea-output/coros/jadx-recovered/dex11/sources/com/yf/smart/weloopx/core/model/feature/FeatureModelImp$syncSettings$3.java:113-128`.
  Historical HR is likewise not a command; history lives in the daily/sport blobs [V/I].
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
- Command payloads are wrapped as `[cmd u8][packet_sequence u8][payload…]`; data-channel packets carry
  `[cmd?][pkt_index?][file_index?][chunk]` with optional bytes selected by `supportIndex` bits.
  `getHeaderByteCount()` returns 0/1/2/3 accordingly
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/k1.java:616-621,693-702`,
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

- The app persists one block header per file index as `<deviceId>_<file_index>.blk`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/vc/h.java:299-317`.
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
- `SynRecordInfo.remain_size` is the resume hint; the header carries `index`, `block_size`,
  `block_crc32`, `block_exsit` [V] `rea-output/coros/native/protos/syn_info.proto`.

### 8.4 Requesting one block — cmd 124

Request layout and timeouts are in §6.1. Block size `P`: default `4096`; after protocol-config,
`P = (block_size_ratio + 1) * 4096` (negative ratio clamps to 0)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceContext.java:342-346`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/x0.java:176-186`.
A header `block_size` of 0 also means 4096, and the app grows the tracked block size if a received block
is larger [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1325-1338`. File offset is
`block_index * block_size` [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1214`.

Before sending, `f1.g()` asks the cache whether that block (same index + same CRC32) is already present,
sets `block_exsit = 1` if so, and re-serializes the header
[V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:585-625`. This is the skip mechanism: the
watch may omit an existing block. A response with `block_exsit == 1` makes the app advance `e += q` and
immediately request the next header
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
- After a good block, `e += q` and the app sends block ack **125**
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:517-530`: `i32 new_file_offset`,
  `u8 ack_status` (1 = accepted/advance, 0 = retry same header), `u8 data_index`, optional next header
  (length-prefixed) or `file_type,file_id`
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:487-530`.
- The device answers 125 with the next header at byte 3 (length-prefixed)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:740-764`. The app advances the header
  (`h(A)`), then either requests the next block (`ack_status != 0`) or waits 300 ms and retries
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:777-794`.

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

Daily data is a file/block transfer on **data index 5** (`SYN_FILE_TYPE_DAILY_RECORD`), started by task
case 25 with `new uc.f1(5)`, name `daily_data`
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:15-24`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j1.java:1939-1942`,
`rea-output/coros/native/protos/syn_info.proto`. No sync-header query is made; the first 124 request is
the 12-byte prefix and completion is the normal `d()` test. Result = `YfBtResultDailyData.original`
(raw) [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:42-70`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/result/YfBtResultDailyData.java:10-46`.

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

| data index | `SynFileType` | wire payload | decoder | result |
|---:|---|---|---|---|
| 0 | SPORT (0) | stream of `[type u8][len i32][crc16 u16][data]` blocks | Java + native for 191 | summary/lap/GPS/HR |
| 1 | VOICE_NOTE (1) | Opus file chunks | `DeviceFileCache` / audio converter | `.opus` file |
| 2 | VOICE_NOTE_INDEX (2) | opaque index file | none in BLE module | `.dat` file |
| 3 | SYSINFO_RECORD (3) | opaque | none found | device info blob [I] |
| 4 | SYSLOG_RECORD (4) | opaque | none found | log blob [I] |
| 5 | DAILY_RECORD (5) | proprietary packed daily record | `libw4-jni` (`parseDailyDeviceOri`) | `CRSLDaily.DailyInfo` |
| 12,40,42 | not in `SynFileType` | opaque logs/debug/plan | `uc.f1` only | cached bytes |
| 53,55,65,93 | not in `SynFileType` | POI/map/duration sport/storage | `uc.f1` only | cached bytes |

Channel numbers are the `uc.f1(int)` data indexes
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j1.java:1939-1942,1952-1970,2487,2615-2642,2712`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/k0.java:15-22`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:20`. Only
0–5 have `SynFileType` names [V] `rea-output/coros/native/protos/syn_info.proto`.

### 9.1 Sport (index 0)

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
- **191 SPORT_INFO_PB** — native-parsed protobuf container; callback emits `CRSSportInfoType`: 0 summary
  (`SportSummaryPb`), 1 lap (`SportLapPb`), 3 pace strategy
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/converter/SportConverter.java:503-504`,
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

### 9.2 Daily record (index 5)

The wire bytes are **not** protobuf; the app hands the raw buffer to native code. No dex9 class calls
`System.loadLibrary` for `libPbSource`; that library contains 54 of the 56 recovered descriptors
[V] `rea-output/coros/native/REPORT.md:7`. Modern contract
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

The BLE layer returns `original` plus `dynamicHeartRate` as two byte arrays
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/result/YfBtResultDailyData.java:6-46`;
how the caller splits them into `device_ori_data` entries is outside the BLE module [I/open question].

### 9.3 Legacy daily decode output (for comparison)

`W4Parser.parse(rawA, rawB, ..., personInfo, timezone)` calls native `doParseToBuffer` and wraps the
returned block stream in `W4ParseResult`
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Parser.java:803-827`,
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4ParseResult.java:15-30`. The stream
uses the same `[type][len][crc16][data]` container; types: 83 HRV buffer, 86 fitness other, 87 sleep
records (`W4FitnessSleepInfoEntity`), 89/94 parse status, 90 time segments, 95 day boundaries, 96
timezone changes, 97 heart-rate records, 98 minute records, 99 labels/sleep curve
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4ParseResult.java:121-166`. This
is decoded output, not necessarily the raw daily wire layout [I]; the raw grammar lives in `libw4-jni`
C++ and is an open question.

## 10. Field semantics, units and mapping

### 10.1 Time base and timezone

- Command-channel "now" is device-epoch seconds
  [V] `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:642`; helper `d()` computes
  `(now_ms+500)/1000`, then subtracts 1,388,534,400 if at/above that epoch, i.e. device-epoch ↔ Unix
  conversion [V] `rea-output/coros/recovered_8.dex` (`com.google.zxing.datamatrix.encoder.b:21-23`),
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/util/e.java:138-140`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/weloop/entity/W4Constants.java:6`.
  `SynBlockHeader.start_utc` is Unix seconds [I] because it builds the sport file name and must match
  `SportInfo.sportStartUtc/1000` (`SportInfo` stores ms)
  [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/device/SyncParamKt.java:51-54`,
  `rea-output/coros/jadx-recovered/dex9/sources/vc/h.java:206-220`.
- Timezone fields are **quarter-hours**: `(UTC offset minutes)/15`
  [V] `rea-output/coros/recovered_8.dex` (`com.google.android.gms.measurement.internal.d1:59-61`);
  legacy structs name the field `timezoneIn15Minutes`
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
total/active kcal [I] (no separate active/total pair); `floors(3)` count; `total_time(4)` minutes [I]
(explicit minute fields exist elsewhere); `target_calories(5)` kcal [I]; `target_time(6)` minutes [I].

`DailyTimeSegment` gives `time_index(1)`, `duration_minute(2)`, `calorie_cal(3)`, `step(4)`
[V] `rea-output/coros/native/protos/CRSLDaily.proto`; it has **no distance field**. Daily distance
exists only in legacy `W4Minute.distanceInCm` (centimetres)
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Minute.java:70-78`, which packs
step/calorie/distance as three 18-bit values plus a 24-bit minute index in 10 bytes
[V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/w4/sport/W4Minute.java:43-67`.

### 10.3 Heart rate

| source | fields | unit |
|---|---|---|
| `DailyHrmInfo` | `time_index(1)`, `hrm(2)`, `auto_detect(3)`, `timestamp(4)`, `timezone(5)`, `type(6)` | bpm; time_index = minute-of-day sample [I]; timestamp Unix s [I]; timezone 15 min |
| `DailyRhm` | `hr(3)`, `hr_rest(11)` | bpm |
| `SleepSummary` | `min_heart(11)`, `max_heart(12)`, `ave_heart(13)` | bpm |
| `DailySleep.hearts` | repeated `TimeValueItem{time(1),value(2)}` | bpm; time = minute offset into sleep [I] |

[V] `rea-output/coros/native/protos/CRSLDaily.proto`,
`rea-output/coros/native/protos/CRSLDailySleep.proto`.

### 10.4 Sleep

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

### 10.6 SpO2, stress and respiratory rate

- SpO2: `DailyRhm.spo2(7)` percent [I]; no separate SpO2 file/command, feature flag `SPO2=40` only
  advertises support [V] `rea-output/coros/native/protos/CRSLDaily.proto`,
  `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/type/FunctionCode.java:1288`.
- Stress: `DailyStress.stress(3)`, `stress_hrv(4)`, `stress_hr(5)`, `score(6)`, `score_hrv(7)`,
  `score_hr(8)`, `timestamp(1)`, `timezone(2)`; `DailyRhm.stress(9)`, `stress_level(10)`
  [V] `rea-output/coros/native/protos/CRSLDaily.proto`. Score range is not declared; the UI summary has
  `ave_stress`/`stress_total_time` [V] — treat 0–100 as unverified [I/open question].
- Respiratory rate: `DailyRhm.br(6)` and `PPGHrvInfo.br_30s(8)`, breaths/min [I]
  [V] `rea-output/coros/native/protos/CRSLDaily.proto`.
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
| `W4Minute.distanceInCm` | distance | `/100` → metres |
| `DailySummaryInfo.total_calories(2)`, `W4Minute.calorieInSmall` | calories | summary assumed kcal [I]; minute "small" cal → `/1000` [I] |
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
2. **Time-zone bytes**: `d1.f()`/`d1.d()` are external helpers; exact semantics (UTC offset vs zone
   index, DST, 15-min units) are not fully visible beyond the `/15` rule in §10.1
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/n0.java:103-104`,
   `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/u0.java:192-193`.
3. **Data blob decoding**: daily/sport files are opaque vendor blobs parsed by app/native code
   (`SportConverter`), not by the BLE layer
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/j0.java:40-57`,
   `rea-output/coros/jadx-recovered/dex9/sources/uc/f1.java:1057-1071`. The raw daily grammar inside
   `device_ori_data` is implemented in `libw4-jni` C++; only its protobuf I/O contract and the legacy
   decoded block stream are visible (tracked as TN-b).
4. **Live-HR wiring**: `l2` is constructed but the result is discarded in `g()`; the 204→HrSample
   registration is not visible
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/YfBtProtocolV2.java:673-675`.
5. **Bonding**: whether a V2 watch requires OS pairing and what triggers the pairing prompt is not
   settled; only the legacy connector calls `createBond`
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/connector/a.java:394-411`.
6. **Auth codes / checksum scope**: SEND_AUTH `protocol_ret` values and the state machine after
   AUTH_FAILED are not enumerated, and the exact command set for which the watch requires checksums is
   not defined.
7. **`C2 00 01` packets**: logged but ignored; likely a keepalive/ACK, unverified
   [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1468-1473`.
8. **V1 framing**: `pc.i` reuses the V2 command-channel UUIDs with a different stack (`sc.*`); not
   distilled.
9. **`custom_info` / `cmd_reverse`**: purposes not documented in code.
10. **How `YfBtResultDailyData.original` and `dynamicHeartRate` map to `DailyOriginInfo.device_ori_data`
    entries** and the per-device map key is not shown in the BLE module
    [V] `rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/request/result/YfBtResultDailyData.java:6-46`.
11. **`DailySummaryInfo.total_time`/`total_calories` units and the `DailyStress` score range** are not
    declared in the proto.
12. **`SYSINFO_RECORD` (3) and `SYSLOG_RECORD` (4)** have no consumer/decoder in the BLE dex.
13. **Deletion**: whether the watch frees a block after `block_exsit=1`, or only on the separate delete
    command, is not visible.
14. **`LastSyncHeader`/`UserSyncHeader`** schemas exist but are not serialized by the 4.11.8 v2 path;
    their intended producer is unknown.
15. **Block 191 framing**: the native callback yields protobuf summary/lap/strategy buffers, but the
    length/record delimiters inside the 191 block are not exposed in Java.
16. **First-lap `+ sportType`** in the lap cumulative distance looks like legacy behaviour/bug; verify
    against a capture before reproducing.

## 13. Driver implementation notes

1. Recognise watches by advertised/BT name using the `YfBtDeviceType` prefix/model table; do not
   scan-filter on UUIDs — the vendor app itself scans unfiltered [V §1]. v1 accepts only the `COROS`
   prefix (D-113; see `docs/re-evidence/coros/device-names.md`).
2. After connect + discovery, require `6E400001-…-6F6F70` (write `…02…`, notify `…03…`) **and**
   `6E400001-…-E50E24DCCA9E` (write `…02…`, notify `…03…`); otherwise treat as V1/V3/DFU/POD and bail
   out [V §2]. v1 supports V2 only; all other versions fail cleanly.
3. On API 33+ keep writes `WRITE_TYPE_NO_RESPONSE` and use the byte-array `writeCharacteristic`
   overload [V §2].
4. Enable CCCD notifications on every notify characteristic (2 s per descriptor) before any command;
   default packet size N=20, and use MTU-3 only if you actually request an MTU (the vendor fallback is
   20) [V §2].
5. Frame normal channels as `[cmd][countdown][chunk]` + trailing 8-bit sum when checksums are on;
   channel `w` as `[cmd][countdown][0x7F/0xFF][chunk]` with no checksum. Treat `[cmd,0,payload]`
   response byte 2 as `protocol_ret` (only 1 = success); for outer 204 parse `BleCmdPb.SlaveAck` after
   the 2-byte header [V §5].
6. Implement CONNECT_BOND (0xA5) exactly as §4.1; `bond_id` derives from the account user id via the
   vendor hash helper; set support_auth=1 and is_check_cmd=1. Do not send profile/settings/sync traffic
   until it returns SUCCESS [V §4].
7. The bind response's `is_check_cmd` controls checksums for the rest of the session; honour it for TX
   and RX [V §4.2].
8. Do not implement keyType 1 (native vendor AES key). For keyType 0 require a user-provided COROS key;
   fail the bind cleanly otherwise [V §4.3].
9. Implement time sync as cmd 140 with the 9-byte payload; optionally answer device cmd 8 with the
   7-byte time payload — this is what the vendor app does passively [V §5/§6].
10. Health data: expect cmd 124/186 file transfer with opaque blobs; budget a separate decoding effort
    (native format), not just BLE work [V §6].
11. Implement the `[cmd][pkt][payload]` envelope once; keep command and data channels separate [V §8.1].
12. Use cmd 186 only for sport/sysinfo/voice discovery; send requested types `{0,2,3}` and parse tags
    88/89 vs other [V §8.2].
13. Persist per-file `SynBlockHeader` bytes and force marks; send them on the next 186 query, otherwise
    every sync is a full sync [V §8.3].
14. Daily is data index 5 and needs no 186 query; drive it with the same 124/125 engine [V §8.8].
15. Request 124 payload must be exactly `dataIndex, offset, syncMode, nowDeviceSeconds, tz15, 3` plus
    the header/file variant [V §6.1].
16. Treat `block_exsit=1` as "skip"; advance by `block_size`, not by received bytes [V §8.4].
17. Validate `block_crc32` as JAMCRC (init 0xFFFFFFFF, no final XOR); fall back to CRC16-CCITT-FALSE
    when the field is 0 [V §8.5].
18. Retry a bad block at most 3 times, then stop with an error code; do not silently truncate [V §8.5].
19. Write blocks at `index*block_size` and support resume from an existing prefix; ack with cmd 125
    only after CRC success [V §8.5].
20. Treat stop codes as success iff the top byte is 0; do not map them to `SynStopType` [V §8.6].
21. Parse sport files as `W4DataBlock` streams; handle 128/129 for older files and 191 for newer ones
    [V §9.1].
22. Zip GPS arrays by index and apply the scales in §10.7; reject invalid lat/lon [V §10.7].
23. Parse daily through a port of `parseDailyDeviceOri` (or embed the same logic); keep the raw file so
    unknown fields can be re-parsed after a parser update [V §9.2].
24. Implement v1 daily (cmd 182 channel 1/2) only if it is in scope; otherwise gate the driver to V2 and
    report unsupported [V §8.9].
25. Live HR: implement 204/205 enable and parse `HrSample` (or the `l2` 8/16-bit shortcut) from 204
    notifications [V §7].
26. Reconnect on write-callback error/order mismatch/watchdog and refresh the GATT cache first
    (reflection `refresh()`), then reconnect with the connector's backoff [V §11].

## 14. Out of scope

DFU (`nc.a` / `oc.a`), the V3 helmet/accessory stack (`wc.a`), the POD channel (`ADF70001…`), the voice
assistant service (`DC522617…`), the V1 stack (`pc.i`/`sc.*`, except the legacy daily path noted above),
watch-face/music/POI features and the official **COROS Partner SDK** (AIDL `ICRSPartnerBleService`,
documented in the strings-only analysis) are not part of the direct-BLE watch protocol covered here. The
Partner SDK remains a separate integration path and is not implemented by this driver (D-106, D-113).
