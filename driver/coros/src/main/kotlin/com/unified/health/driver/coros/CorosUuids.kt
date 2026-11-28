package com.unified.health.driver.coros

import java.util.UUID

/**
 * GATT identifiers used by the COROS V2 watch protocol (`YfBtProtocolV2`) and the other GATT
 * families the app's dex still references.
 *
 * Section numbers refer to `rea-output/coros/spec/A_connection_transport.md` (`A`) and
 * `A2_helpers.md` (`A2`). Confidence tags: [V] verified in the decompiled V2 stack
 * (`jadx-recovered/dex9/sources/com/yf/lib/bluetooth/protocol/version2/GattCallbackV2.java:1195-1251`),
 * [I] inferred, [Ext] external (well-known public UUID).
 */
internal object CorosUuids {

    /**
     * V2 **command channel** (A §2 `s/t/u`, A §3.9/§6 "channel `t`"): every bind/time/device-profile/
     * HR-broadcast command in this driver goes here. The suffix decodes as ASCII `weloop` — COROS's
     * predecessor brand name, matching `com.yf.smart.weloopx.app.WeLoopApplication` still being the
     * app's `Application` class name [V]. Write = `…0002…`, notify = `…0003…` [V].
     */
    val COMMAND_SERVICE: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-77656C6F6F70")
    val COMMAND_WRITE: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-77656C6F6F70")
    val COMMAND_NOTIFY: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-77656C6F6F70")

    /** @see COMMAND_SERVICE */
    val WELOOP_UART_SERVICE: UUID get() = COMMAND_SERVICE
    val WELOOP_UART_WRITE: UUID get() = COMMAND_WRITE
    val WELOOP_UART_NOTIFY: UUID get() = COMMAND_NOTIFY

    /**
     * V2 **data channel** (A §2 `y/z/A`, required alongside [COMMAND_SERVICE]): sync/file transfer
     * (cmd 124/125/186, TS). Reuses the public Nordic UART Service UUID pattern [Ext]; write =
     * `…0002…`, notify = `…0003…` [V].
     */
    val DATA_SERVICE: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
    val DATA_WRITE: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
    val DATA_NOTIFY: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")

    /** @see DATA_SERVICE */
    val NORDIC_UART_SERVICE: UUID get() = DATA_SERVICE
    val NORDIC_UART_WRITE: UUID get() = DATA_WRITE
    val NORDIC_UART_NOTIFY: UUID get() = DATA_NOTIFY

    /**
     * Both GATT families a V2 watch must expose (A §2 "Required-layout rule"); checked after service
     * discovery. V1/V3/V0 devices reuse some of the same characteristic numbers under a different
     * service suffix or a different base UUID entirely and are out of scope for v1 (A §2 table).
     */
    val REQUIRED_V2_SERVICES: Set<UUID> = setOf(COMMAND_SERVICE, DATA_SERVICE)

    /**
     * Optional alternate command channel with special 3-byte framing (A §2 `v/w/x`, A2 §3.1 "Special
     * channel `w`"). Not used by this driver (v1 only needs the required command/data channels).
     */
    val ALT_COMMAND_SERVICE: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-77757C7F7F70")
    val ALT_COMMAND_WRITE: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-77757C7F7F70")
    val ALT_COMMAND_NOTIFY: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-77757C7F7F70")

    /** @see ALT_COMMAND_SERVICE */
    val WELOOP_UART_ALT_SERVICE: UUID get() = ALT_COMMAND_SERVICE
    val WELOOP_UART_ALT_WRITE: UUID get() = ALT_COMMAND_WRITE
    val WELOOP_UART_ALT_NOTIFY: UUID get() = ALT_COMMAND_NOTIFY

    /** POD channel (A §2 `B/C/D`); not used by this driver. Kept for capture-diagnostics logging. */
    val ADF7_SERVICE: UUID = UUID.fromString("ADF70001-6B99-45E9-98E6-DF67A4C3D291")
    val ADF7_CHAR_1: UUID = UUID.fromString("ADF70002-6B99-45E9-98E6-DF67A4C3D291")
    val ADF7_CHAR_2: UUID = UUID.fromString("ADF70003-6B99-45E9-98E6-DF67A4C3D291")

    /**
     * Nordic Semiconductor legacy DFU service/control-point/packet (V0, A §2 table). Not used by
     * this driver (V0 is out of scope for v1). Kept for capture-diagnostics logging.
     */
    val NORDIC_DFU_SERVICE: UUID = UUID.fromString("00001530-1212-EFDE-1523-785FEABCD123")
    val NORDIC_DFU_CONTROL_POINT: UUID = UUID.fromString("00001531-1212-EFDE-1523-785FEABCD123")
    val NORDIC_DFU_PACKET: UUID = UUID.fromString("00001532-1212-EFDE-1523-785FEABCD123")

    /**
     * Every custom service that marks a device as "some kind of COROS transport" for capture
     * diagnostics and the recognition bonus signal (A §1: scanning is unfiltered and identity is
     * decided by name, not by UUID — so this is deliberately **not** the primary recognition signal,
     * see `CorosDriver.recognize`).
     */
    val VENDOR_SERVICES: Set<UUID> = setOf(
        COMMAND_SERVICE,
        DATA_SERVICE,
        ALT_COMMAND_SERVICE,
        ADF7_SERVICE,
        NORDIC_DFU_SERVICE,
    )
}
