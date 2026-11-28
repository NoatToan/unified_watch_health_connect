package com.unified.health.driver.coros

import com.unified.health.core.ble.driver.LinkRequirements
import com.unified.health.core.ble.driver.RecognitionScore
import com.unified.health.core.ble.driver.SessionContext
import com.unified.health.core.ble.driver.WearableDriver
import com.unified.health.core.ble.driver.WearableSession
import com.unified.health.core.ble.gatt.GattClient
import com.unified.health.core.ble.scan.Advertisement
import com.unified.health.core.model.HealthRecord
import com.unified.health.core.model.WearableVendor
import com.unified.health.driver.coros.codec.CorosDeviceNames
import com.unified.health.driver.coros.codec.daily.CorosDailyDecoder
import com.unified.health.driver.coros.codec.sport.CorosSportFileDecoder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject

/**
 * COROS watches (APEX/PACE/VERTIX/DURA/M1/OMNI GPS watches, plus HR01/HR31 heart-rate straps, POD
 * GPS pods, Cadence/Speed sensors…) over the V2 BLE protocol (`YfBtProtocolV2`), distilled from the
 * decompiled COROS 4.11.8 app (`rea-output/coros/spec/A_connection_transport.md`,
 * `A2_helpers.md`). V0/V1/V3 watches reuse some of the same GATT numbers under a different service
 * suffix or base UUID and are out of scope for v1; [CorosSession] fails them with a short,
 * Vietnamese, user-facing message rather than guessing their framing (task TT).
 *
 * Session setup runs the explicit [CorosConnectionStateMachine] (`OpenFreshGatt -> Connecting ->
 * DiscoverServices -> InitializeProtocol -> Ready`, with `PrepareServiceRediscovery`) and logs a
 * [CorosCaptureSnapshot] for future comparison against a real watch. History sync (cmd 124/125/186)
 * is a separate, not-yet-implemented track (D-112 hold-back): this driver never declares
 * [com.unified.health.core.model.DeviceCapability.HISTORY_SYNC].
 */
class CorosDriver internal constructor(
    private val capture: CorosCaptureRecorder,
    internal val connectionStateMachine: CorosConnectionStateMachine,
    /** Background dispatcher for every session this driver opens; overridden by tests with a `TestDispatcher`. */
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Held for the driver's lifetime so a sync interrupted mid-file can resume on reconnect (see its own KDoc). */
    private val partialFileCache: CorosPartialFileCache = CorosPartialFileCache(),
) : WearableDriver {

    @Inject constructor() : this(CorosCaptureRecorder(), CorosConnectionStateMachine())

    override val vendor = WearableVendor.COROS

    /**
     * The V2 watch path never calls `createBond` (A doc §3.10: only the legacy V0/V1 connector
     * does) — D-113 revises the earlier `bond = true` default (D-105) to `false`. The vendor app
     * also never calls `requestMtu` (A doc §2): packet size `N` is driven entirely by the
     * CONNECT_BOND reply (`ble_mtu`), not by the OS MTU, so `mtu = null` here means "do not request
     * one", which `LinkRequirements`/`GattConnector` already support without any `core:ble` change.
     */
    override val linkRequirements = LinkRequirements(bond = false, mtu = null)

    /**
     * Name-table recognition (A2 §7), plus the existing "COROS " prefix rule for models not (yet) in
     * the table — see [CorosDeviceNames]. Service UUIDs in adverts are a bonus signal only: the
     * vendor app itself scans unfiltered and decides identity purely by name (A doc §1), and
     * [CorosUuids.DATA_SERVICE] reuses the well-known public Nordic UART Service UUID, which is not
     * vendor-exclusive. A name match plus both required V2 services present scores higher than a
     * name match alone, never the other way around.
     */
    override fun recognize(advertisement: Advertisement): Int {
        val nameMatches = CorosDeviceNames.matches(advertisement.name)
        val score = when {
            !nameMatches -> RecognitionScore.NONE
            CorosUuids.REQUIRED_V2_SERVICES.all { advertisement.hasService(it) } -> RecognitionScore.VENDOR_SERVICE
            else -> RecognitionScore.NAME
        }
        // Bounded diagnostic memo, not protocol behaviour: openSession only gets a MAC address, and
        // the capture-diagnostics log should include the advertised name and scan-time bond state.
        if (score != RecognitionScore.NONE) capture.record(advertisement)
        return score
    }

    override suspend fun openSession(gatt: GattClient, context: SessionContext): WearableSession =
        CorosSession.open(
            gatt,
            stateMachine = connectionStateMachine,
            seen = capture.lastSeen(gatt.address),
            config = CorosSessionConfig(
                dispatcher = dispatcher,
                credentials = context.credentials,
                credentialWriter = context.credentialWriter,
                partialFileCache = partialFileCache,
            ),
        )

    /**
     * Re-decodes a stored `coros.daily`/`coros.sport` [HealthRecord.RawPayload] (D-420-style
     * recovery, like [com.unified.health.driver.garmin.GarminDriver.reprocess]) without a live
     * session, so a decoder-only fix can re-derive records for a device that is not currently
     * connected. [CorosFileSync.DAILY_RAW_KIND]/[CorosFileSync.SPORT_RAW_KIND] are the only kinds
     * this driver ever stores.
     */
    override suspend fun reprocess(payload: HealthRecord.RawPayload): List<HealthRecord> {
        if (payload.vendor != WearableVendor.COROS) return emptyList()
        return when (payload.kind) {
            CorosFileSync.DAILY_RAW_KIND -> CorosDailyDecoder.decode(payload.bytes).records
            CorosFileSync.SPORT_RAW_KIND -> CorosSportFileDecoder.decode(payload.bytes).records
            else -> emptyList()
        }
    }
}
