package com.unified.health.driver.coros.codec.daily

import com.unified.health.core.model.HealthRecord
import java.time.Instant

/**
 * Pure decoder for the COROS daily-record blob delivered on sync data index 5
 * (`YfBtResultDailyData.original`, `rea-output/coros/spec/B_sync_dataformats.md` §1.9/§2.2). No
 * coroutines, no Android, no GATT: the input is the fully reassembled raw blob; the output is
 * vendor-neutral [HealthRecord]s plus anything that cannot be represented as one yet (see
 * [CorosDailyDecodeResult.respiratoryRate]).
 *
 * Never throws for malformed input: every length, bound and CRC is checked by
 * [CorosDailyRecordScanner], and a problem is recorded in [CorosDailyDecodeResult.warnings] instead of
 * raising an exception. Every per-tag payload decoder in [CorosDailyTagPayloads] is total (zero-pads a
 * short payload, truncates a long one) so nothing downstream of the scanner can throw either.
 *
 * Scope note: this decodes the *watch-stored* timeline (steps, heart rate, sleep-stage points, HRV,
 * SpO2, stress, resting heart rate). It does **not** reproduce the vendor's phone-side sleep session/
 * score/baseline computation (`C_daily_native.md` §4) — re-implementing a vendor's own derived-metric
 * algorithm is out of scope by design, the same reasoning `HealthRecord.Vo2Max`'s own KDoc documents
 * for Firstbeat-style estimates.
 *
 * TODO(coros-protocol), release-gated behind the hold-back flag (D-112, `docs/DECISIONS.md`): every
 * `[I]`-tagged unit in [CorosDailyMapper]/[CorosDailyTagPayloads] (stress's 0..100 range, HRV
 * milliseconds, exercise-minutes/active-kcal semantics, the "latest wins" resting-HR tie-break) is
 * unverified on a real watch.
 */
internal object CorosDailyDecoder {

    fun decode(blob: ByteArray): CorosDailyDecodeResult {
        if (blob.isEmpty()) {
            return CorosDailyDecodeResult(emptyList(), emptyList(), listOf("Empty daily blob"), blobCrc16 = 0)
        }
        val scan = CorosDailyRecordScanner.scan(blob)
        val warnings = scan.warnings.toMutableList()
        val mapped = CorosDailyMapper.map(scan.records, warnings)
        return CorosDailyDecodeResult(mapped.records, mapped.respiratoryRate, warnings, scan.blobCrc16)
    }
}

/**
 * @property records vendor-neutral health records decoded from the blob.
 * @property respiratoryRate breaths/min samples: no `HealthRecord` type exists for this metric yet
 *  (`B_sync_dataformats.md` §3.6), kept here so a future record type (or a reprocess of a stored raw
 *  payload) can use it without re-parsing the blob.
 * @property warnings non-fatal problems found while decoding (bad CRC, truncated/unknown record,
 *  implausible timezone, missing time anchor, …); the blob is still decoded as far as possible around
 *  each one.
 * @property blobCrc16 `CRC16/CCITT-FALSE(blob, init=0)`, the parse-level checksum the native parser
 *  reports alongside its own parsed result (`C_daily_native.md` §1.3). It is **not** embedded in the
 *  blob, so there is nothing here to validate it against; exposed for a future caller that
 *  independently knows the expected value.
 */
internal data class CorosDailyDecodeResult(
    val records: List<HealthRecord>,
    val respiratoryRate: List<CorosRespiratoryRateSample>,
    val warnings: List<String>,
    val blobCrc16: Int,
)

/** One respiratory-rate reading (breaths/min) with no `HealthRecord` counterpart
 * (`B_sync_dataformats.md` §3.6 [I]: unit inferred, not declared by name in the recovered proto). */
internal data class CorosRespiratoryRateSample(val time: Instant, val breathsPerMinute: Int)
