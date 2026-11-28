package com.unified.health.driver.coros.codec

import java.util.Locale

/**
 * Advertised/bonded-name recognition table, flattened from `YfBtDeviceType`'s per-model prefix and
 * model lists (A2 §7; the two SafeSound-abbreviated rows (HA05/06/07) expanded per a DeepSeek
 * re-read of `YfBtDeviceType.java:173-181`, 2026-11-28). Matching is `equalsIgnoreCase` on the whole
 * advertised name, **not** `startsWith` (A2 §7 correction #5) — a bare `PACE` does not match
 * `PACE 2`, so every variant a real watch might advertise has its own entry below.
 *
 * `OTHER`/`OTHER IMPORT` (type 100, `kind = -1`) is deliberately **not** included: it reads as a
 * manual-import sentinel in the vendor's own data model, not a real over-the-air advertised name,
 * and including the bare word "OTHER" would risk matching unrelated devices.
 *
 * This driver does not track *which* row matched (model/kind), only whether the advertised name is
 * some COROS device, so the whole table is flattened into one case-insensitive set.
 *
 * Design choice beyond the table (see [matches]): the vendor's own scanner additionally applies a
 * name-normalization step (A2 §7 cites `R8:gms.y0:11-82`) that, per a DeepSeek re-read, strips a
 * trailing token when the WHOLE token parses as `Long.parseLong(token, 16)` — with **no** minimum
 * length or letter requirement. Applied literally, that collapses legitimate table entries like
 * `GPS 500`/`KIPRUN 500` down to `GPS`/`KIPRUN` (neither of which is a recognised name on its own),
 * because a short decimal suffix such as `"500"` is *also* valid hex. Replicating that exactly would
 * make recognition *worse*, not better, so [matches] tries the literal name first (every table entry
 * above is already the literal expected name) and only uses the hex-strip as a fallback for the one
 * case it was clearly meant for: a trailing serial suffix the table could never enumerate (A doc's
 * own example, `PACE 2 A1B2C3` -> `PACE 2`).
 */
internal object CorosDeviceNames {

    /**
     * Case-insensitive exact match against the known-name table, or the "COROS " prefix rule for
     * models not (yet) in the table. [name] is used as advertised, then with one trailing serial
     * suffix stripped if the literal name alone does not match (see class doc).
     */
    fun matches(name: String?): Boolean {
        val trimmed = name?.trim()?.removeSuffix(" - Find My")?.trim()
        if (trimmed.isNullOrEmpty()) return false
        if (trimmed.startsWith("COROS", ignoreCase = true)) return true
        if (isKnownLiteral(trimmed)) return true
        val withoutSerial = stripTrailingHexToken(trimmed) ?: return false
        return isKnownLiteral(withoutSerial)
    }

    private fun isKnownLiteral(name: String): Boolean = name.uppercase(Locale.ROOT) in KNOWN_NAMES_UPPER

    /** Drops a trailing space-separated token that parses whole as a hex integer (A doc §1, A2 §7). */
    private fun stripTrailingHexToken(name: String): String? {
        val lastSpace = name.lastIndexOf(' ')
        if (lastSpace <= 0 || lastSpace == name.length - 1) return null
        val token = name.substring(lastSpace + 1)
        return if (runCatching { token.toLong(16) }.isSuccess) name.substring(0, lastSpace) else null
    }

    private val KNOWN_NAMES: Set<String> = setOf(
        // 9 COROS_PACE
        "PACE", "COROS PACE", "COROS M1",
        // 11 OMNI
        "COROS OMNI BLE", "COROS OMNI", "Coros",
        // 13 LINX
        "Coros Helmets", "COROS HELMET", "COROS HELMET BLE", "COROS LINX",
        // 14 B13 / APEXs
        "APEXs", "APEX 42mm", "COROS APEXs", "COROS APEX 42mm", "COROS B13",
        // 15 B15 / APEX
        "APEX", "APEX 46mm", "COROS APEX", "COROS APEX 46mm", "COROS B15",
        // 16 B16 / VERTIX
        "VERTIX", "COROS VERTIX", "COROS B16",
        // 17 B17 / VERTIX R, APEX PRO
        "VERTIX R", "APEX PRO", "COROS VERTIX R", "COROS APEX PRO", "COROS B17",
        // 18/19/20 HA05/06/07 SafeSound (expanded per DeepSeek re-read, see class doc)
        "SAFESOUND-R", "SAFESOUND-R BLE", "COROS SAFESOUND-R", "COROS SAFESOUND-R BLE", "COROS HA05",
        "SAFESOUND-U", "SAFESOUND-U BLE", "COROS SAFESOUND-U", "COROS SAFESOUND-U BLE", "COROS HA06",
        "SAFESOUND-M", "SAFESOUND-M BLE", "COROS SAFESOUND-M", "COROS SAFESOUND-M BLE", "COROS HA07",
        // 21 FD01 / POD
        "POD", "COROS POD", "COROS FD01",
        // 22 B18 / PACE 2
        "PACE 2", "COROS PACE 2", "COROS B18",
        // 23 B19 / VERTIX 2
        "VERTIX 2", "COROS VERTIX 2", "COROS VERTIX2", "COROS B19",
        // 24 M1D / KIPRUN 500, GPS 500
        "KIPRUN 500", "GPS 500", "COROS M1D", "COROS M1D_4R9",
        // 25 B20 / APEX 2 Pro
        "APEX 2 Pro", "COROS APEX 2 Pro", "COROS B20",
        // 26 B21 / APEX 2
        "APEX 2", "COROS APEX 2", "COROS B21",
        // 27 FD05 / POD 2
        "POD 2", "COROS POD 2", "COROS FD05",
        // 28 BY01 / LYNX, DURA
        "COROS LYNX", "COROS DURA", "COROS BY01",
        // 29 HR31/HR01
        "Heart Rate", "COROS Heart Rate", "COROS HR31", "COROS HR01",
        // 30 FD02 / Speed
        "Speed", "COROS Speed", "COROS FD02",
        // 31 FD03 / Cadence
        "Cadence", "COROS Cadence", "COROS FD03",
        // 32 B15D / GPS 900
        "GPS 900", "COROS B15D",
        // 39 S501 / HYDROP
        "COROS HYDROP", "COROS S501",
    )

    private val KNOWN_NAMES_UPPER: Set<String> = KNOWN_NAMES.mapTo(HashSet()) { it.uppercase(Locale.ROOT) }
}
