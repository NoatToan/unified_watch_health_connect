package com.unified.health.driver.coros

import android.util.Log
import com.unified.health.core.ble.gatt.GattClient
import com.unified.health.core.ble.gatt.StandardUuids
import com.unified.health.core.ble.scan.Advertisement
import java.util.Locale
import java.util.UUID

/**
 * Bond state as last seen in a scan result; [GattClient] exposes no authoritative bond API.
 * TODO(coros-capture): read `BluetoothDevice.getBondState()` live through a platform bridge for an
 * authoritative value.
 */
internal enum class CorosBondState { BONDED, NOT_BONDED, UNKNOWN }

/** What the last advertisement for one address told us; kept only for capture diagnostics. */
internal data class SeenAdvertisement(val name: String?, val isBonded: Boolean)

/**
 * Bounded, thread-safe memo of the last COROS advertisement per address. The scanner walks
 * `recognize()` for every advertisement and [CorosDriver.openSession] only receives a MAC address,
 * so this is the only place the advertised name and scan-time bond state are available to the
 * session. It is diagnostic state only: it never changes recognition scores or protocol behaviour.
 */
internal class CorosCaptureRecorder {

    private val seen = LinkedHashMap<String, SeenAdvertisement>()

    @Synchronized
    fun record(advertisement: Advertisement) {
        val key = advertisement.address.uppercase(Locale.ROOT)
        seen.remove(key) // Re-insert so the iteration order is least-recently-seen first.
        seen[key] = SeenAdvertisement(advertisement.name, advertisement.isBonded)
        while (seen.size > MAX_ENTRIES) {
            seen.remove(seen.keys.first())
        }
    }

    @Synchronized
    fun lastSeen(address: String): SeenAdvertisement? = seen[address.uppercase(Locale.ROOT)]

    private companion object {
        const val MAX_ENTRIES = 16
    }
}

/** Vendor UUID families worth logging when seen, independent of which this driver actually uses (`CorosUuids`). */
internal enum class CorosVendorFamily(val label: String, val serviceUuids: List<UUID>) {
    COMMAND_CHANNEL("6E400001 (command, weloop)", listOf(CorosUuids.COMMAND_SERVICE)),
    ALT_COMMAND_CHANNEL("6E400001 (alt command, §2 v/w/x)", listOf(CorosUuids.ALT_COMMAND_SERVICE)),
    DATA_CHANNEL("6E400001 (data, Nordic UART)", listOf(CorosUuids.DATA_SERVICE)),
    ADF70001("ADF70001", listOf(CorosUuids.ADF7_SERVICE)),
    NORDIC_DFU("Nordic DFU 00001530", listOf(CorosUuids.NORDIC_DFU_SERVICE)),
}

/**
 * What the driver observed at session-open time, logged once for comparison against a future real
 * watch / HCI snoop log: advertised name, bond state, the discovered known service/characteristic
 * UUIDs and which vendor UUID families are present. Log only (task TT, scope item 11) — since
 * [CorosSession] now implements the real V2 protocol, this no longer gates any behaviour or backs an
 * exception the way it did in the connectivity-only driver (T0).
 *
 * Limitation, by design: [GattClient] only answers `hasService(uuid)`/`findCharacteristic(uuid)`,
 * so unknown UUIDs cannot be enumerated. The snapshot therefore probes the verified COROS + SIG
 * candidate list and records only the ones present.
 */
internal data class CorosCaptureSnapshot(
    val address: String,
    val advertisedName: String?,
    val bondState: CorosBondState,
    val serviceUuids: Set<UUID>,
    val characteristicUuids: Set<UUID>,
    val vendorFamilies: Set<CorosVendorFamily>,
) {
    /** Both GATT families the V2 session requires (`CorosUuids.REQUIRED_V2_SERVICES`) were found. */
    val hasRequiredV2Layout: Boolean
        get() = CorosUuids.REQUIRED_V2_SERVICES.all { it in serviceUuids }

    fun summary(): String = buildString {
        append("advertisedName=").append(advertisedName ?: "<unknown>")
        append(", address=").append(address)
        append(", bond=").append(bondState.name.lowercase(Locale.ROOT))
        append(", hasRequiredV2Layout=").append(hasRequiredV2Layout)
        append(", vendorFamilies=")
        append(if (vendorFamilies.isEmpty()) "none" else vendorFamilies.joinToString(",") { it.label })
        append(", services=[").append(serviceUuids.joinToString(",") { it.toString() }).append(']')
        append(", characteristics=[").append(characteristicUuids.joinToString(",") { it.toString() }).append(']')
    }
}

/** Single place that turns a live [GattClient] into a [CorosCaptureSnapshot]. */
internal object CorosCaptureProbe {

    private val knownServices: List<UUID> = listOf(
        StandardUuids.DEVICE_INFORMATION_SERVICE,
        StandardUuids.BATTERY_SERVICE,
        StandardUuids.HEART_RATE_SERVICE,
        StandardUuids.CURRENT_TIME_SERVICE,
        CorosUuids.COMMAND_SERVICE,
        CorosUuids.ALT_COMMAND_SERVICE,
        CorosUuids.DATA_SERVICE,
        CorosUuids.ADF7_SERVICE,
        CorosUuids.NORDIC_DFU_SERVICE,
    )

    private val knownCharacteristics: List<Pair<UUID, UUID>> = listOf(
        StandardUuids.DEVICE_INFORMATION_SERVICE to StandardUuids.MANUFACTURER_NAME,
        StandardUuids.DEVICE_INFORMATION_SERVICE to StandardUuids.MODEL_NUMBER,
        StandardUuids.DEVICE_INFORMATION_SERVICE to StandardUuids.SERIAL_NUMBER,
        StandardUuids.DEVICE_INFORMATION_SERVICE to StandardUuids.HARDWARE_REVISION,
        StandardUuids.DEVICE_INFORMATION_SERVICE to StandardUuids.FIRMWARE_REVISION,
        StandardUuids.DEVICE_INFORMATION_SERVICE to StandardUuids.SOFTWARE_REVISION,
        StandardUuids.DEVICE_INFORMATION_SERVICE to StandardUuids.PNP_ID,
        StandardUuids.BATTERY_SERVICE to StandardUuids.BATTERY_LEVEL,
        StandardUuids.HEART_RATE_SERVICE to StandardUuids.HEART_RATE_MEASUREMENT,
        StandardUuids.CURRENT_TIME_SERVICE to StandardUuids.CURRENT_TIME,
        CorosUuids.COMMAND_SERVICE to CorosUuids.COMMAND_WRITE,
        CorosUuids.COMMAND_SERVICE to CorosUuids.COMMAND_NOTIFY,
        CorosUuids.ALT_COMMAND_SERVICE to CorosUuids.ALT_COMMAND_WRITE,
        CorosUuids.ALT_COMMAND_SERVICE to CorosUuids.ALT_COMMAND_NOTIFY,
        CorosUuids.DATA_SERVICE to CorosUuids.DATA_WRITE,
        CorosUuids.DATA_SERVICE to CorosUuids.DATA_NOTIFY,
        CorosUuids.ADF7_SERVICE to CorosUuids.ADF7_CHAR_1,
        CorosUuids.ADF7_SERVICE to CorosUuids.ADF7_CHAR_2,
        CorosUuids.NORDIC_DFU_SERVICE to CorosUuids.NORDIC_DFU_CONTROL_POINT,
        CorosUuids.NORDIC_DFU_SERVICE to CorosUuids.NORDIC_DFU_PACKET,
    )

    fun snapshot(gatt: GattClient, seen: SeenAdvertisement?): CorosCaptureSnapshot {
        val services = LinkedHashSet<UUID>()
        for (service in knownServices) {
            if (gatt.hasService(service)) services.add(service)
        }
        val characteristics = LinkedHashSet<UUID>()
        for ((service, characteristic) in knownCharacteristics) {
            if (service in services && gatt.findCharacteristic(characteristic, service) != null) {
                characteristics.add(characteristic)
            }
        }
        val families = LinkedHashSet<CorosVendorFamily>()
        for (family in CorosVendorFamily.entries) {
            if (family.serviceUuids.any { gatt.hasService(it) }) families.add(family)
        }
        return CorosCaptureSnapshot(
            address = gatt.address,
            advertisedName = seen?.name,
            bondState = when {
                seen == null -> CorosBondState.UNKNOWN
                seen.isBonded -> CorosBondState.BONDED
                else -> CorosBondState.NOT_BONDED
            },
            serviceUuids = services,
            characteristicUuids = characteristics,
            vendorFamilies = families,
        )
    }
}

/** Logs the snapshot once per session open; keeps the full UUID set out of normal UI errors. */
internal fun logCaptureDiagnostics(snapshot: CorosCaptureSnapshot) {
    Log.i("CorosCapture", "COROS capture diagnostics: ${snapshot.summary()}")
}
