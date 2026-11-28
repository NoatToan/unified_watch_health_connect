# Danh sách tên thiết bị COROS tồn tại trong `classes.dex` (bằng chứng [V])

Trích bằng (cụm liên tục trong string pool — dòng 431997–432066 của `strings_classes.txt`):
```bash
grep -n "^COROS APEX$\|^COROS_PACE$" strings_classes.txt    # định vị cụm
sed -n '431997,432066p' strings_classes.txt | grep -v "VALUE$"
```

```
COROS APEX           COROS APEX 2         COROS APEX 2 Pro     COROS APEX 42mm
COROS APEX 46mm      COROS APEX PRO       COROS APEXs
COROS B13  B15  B15D  B16  B17  B18  B19  B20  B21              (model nội bộ/thử nghiệm?)
COROS BY01           COROS Cadence        COROS DURA
COROS FD01 FD02 FD03 FD05
COROS HA05 HA06 HA07
COROS HELMET         COROS HELMET BLE
COROS HR01           COROS HR31           COROS Heart Rate     (dây đo nhịp tim rời)
COROS HYDROP
COROS LINX           COROS LYNX
COROS M1             COROS M1D            COROS M1D_4R9
COROS OMNI           COROS OMNI BLE
COROS PACE           COROS PACE 2
COROS POD            COROS POD 2
COROS S501
COROS SAFESOUND-M(+ " BLE")  COROS SAFESOUND-R(+ " BLE")  COROS SAFESOUND-U(+ " BLE")
COROS Speed
COROS VERTIX         COROS VERTIX 2       COROS VERTIX R       COROS VERTIX2

Hằng số nhóm: COROS_COMMON, COROS_LINX, COROS_OMNI, COROS_PACE
```

Ngoài ra, mẫu dữ liệu nhúng (JSON test/demo) nhắc tới `"COROS PACE Pro"` (dòng 133145 của
`strings_classes.txt`) — model không có trong danh sách tĩnh trên, có thể là model mới hơn bản build
này (app build 2026-10, model PACE Pro có thể ra sau danh sách tĩnh được biên dịch, hoặc chuỗi tới từ
dữ liệu demo không đại diện cho danh sách quét đầy đủ).

Bằng chứng tầng cầu nối React Native (xác nhận domain "COROSRNBridgeModule" làm cầu nối UI RN ↔ native,
phù hợp với nhận định ở `00-methodology.md` rằng BLE vẫn chạy ở tầng Kotlin/Java gốc):
```
COROSRNBridgeModule
COROSRNBridgeModule.kt
COROSRNRepo
COROSRNUtil
```

## Dùng trong driver

`CorosDriver` chỉ so khớp tiền tố `COROS` (`NAME_PREFIXES = ["COROS"]`, xem
`driver/coros/src/main/kotlin/com/unified/health/driver/coros/CorosDriver.kt`): mọi tên trong bảng trên
đều bắt đầu bằng `COROS ` hoặc `COROS_`, và tiền tố chung này bao trùm toàn bộ danh sách. App COROS gốc
nhận diện thiết bị bằng bảng tên `YfBtDeviceType`: chuẩn hoá tên (bỏ hậu tố serial dạng ` <hex>`) rồi
so khớp danh sách prefix/model theo từng type [V]
`rea-output/coros/jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/YfBtDeviceType.java:73-220`.
Driver **không** chấp nhận tên model trần `VERTIX`/`APEX` — các từ đó dễ trùng với thiết bị hãng khác;
chỉ tên bắt đầu bằng `COROS` mới được tính điểm `NAME`.

> **Sửa 2026-11-28:** đoạn cũ nói driver cũng nhận `VERTIX`/`APEX` không tiền tố — không đúng với code
> hiện tại (`CorosDriver.NAME_PREFIXES = ["COROS"]`). Lý do ban đầu (bắt chước driver Garmin) không còn
> áp dụng; bảng nhận diện của app gốc nằm ở `YfBtDeviceType` như trên.
