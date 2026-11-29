package com.unified.health.core.model

import java.net.URI
import java.net.URLDecoder

/**
 * Parses a raw QR-scan string into a [QrPairingHint], trying each vendor's format in turn. Pure
 * Kotlin/JVM, no Android types, so it is directly unit-testable and reusable from the camera
 * screen and from the manual-entry fallback.
 *
 * Adding a vendor = add a [SubParser] implementation to [parsers]; nothing else changes.
 */
object QrPairingParser {

    /** One vendor's QR shape. */
    private interface SubParser {
        /** Returns the hint when [raw] is a complete, valid code for this vendor, else null. */
        fun parse(raw: String): QrPairingHint?

        /** True when [raw] looks like this vendor's shape even though [parse] returned null. */
        fun looksLikeThisVendor(raw: String): Boolean
    }

    private val parsers: List<SubParser> = listOf(ZeppParser, HuaweiParser, GarminParser)

    /** The parsed hint, or null when [raw] does not match any known vendor format. */
    fun parse(raw: String): QrPairingHint? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        for (parser in parsers) {
            parser.parse(trimmed)?.let { return it }
        }
        return null
    }

    /**
     * For a QR that [parse] could not turn into a hint: tells the UI which brand it still looks
     * like (e.g. a Garmin link with neither `deviceId` nor `productNumber`, or a Huawei Health
     * link without a usable name/PIN), so it can say "<Brand> QR detected — choose your watch
     * from the list" instead of a generic error.
     */
    fun isLikelyVendorQr(raw: String): VendorQrBrand? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // Host signals (Zepp already defers to a Huawei host itself) are stronger than the
        // generic query keys (`n`/`name`/`bt_name`/`r`/`pin`/`mac`/`sn`) Huawei's own heuristic
        // also recognises — a Garmin link that happens to carry a `name=`/`sn=` key must still be
        // reported as Garmin, not Huawei. So every vendor's host test runs first, and only then
        // does the Huawei key heuristic get a turn.
        return when {
            ZeppParser.looksLikeThisVendor(trimmed) -> VendorQrBrand.ZEPP
            HuaweiParser.looksLikeThisVendorHost(trimmed) -> VendorQrBrand.HUAWEI
            GarminParser.looksLikeThisVendor(trimmed) -> VendorQrBrand.GARMIN
            HuaweiParser.looksLikeThisVendorKey(trimmed) -> VendorQrBrand.HUAWEI
            else -> null
        }
    }

    // --- Zepp / Amazfit / Xiaomi --------------------------------------------------------------

    private object ZeppParser : SubParser {
        private val macHex12 = Regex("^[0-9A-Fa-f]{12}$")

        override fun parse(raw: String): QrPairingHint.Zepp? {
            // A Huawei Health URL can also carry a `mac` value; the host decides that one so the
            // Huawei parser (checked next) gets it instead of producing a wrong Zepp hint.
            if (isHuaweiHost(raw)) return null
            val params = parseQuery(raw)
            val macRaw = params["macaddress"] ?: params["mac"] ?: return null
            if (!macHex12.matches(macRaw)) return null
            return QrPairingHint.Zepp(
                mac = MacAddressFormat.normalizeOrNull(macRaw) ?: return null,
                pnpNumber = params["pnpnumber"]?.toIntOrNull(),
                pnpVersion = params["pnpversion"]?.toIntOrNull(),
            )
        }

        override fun looksLikeThisVendor(raw: String): Boolean {
            // A Huawei host is a stronger signal than a `mac` key it happens to share; bare query
            // strings keep the original Zepp-first precedence.
            if (isHuaweiHost(raw)) return false
            // Lenient on purpose: a macAddress/mac key with a malformed value is still "shaped
            // like" a Zepp code, just not a usable one.
            return parseQuery(raw).let { it["macaddress"] ?: it["mac"] } != null
        }
    }

    // --- Huawei / Honor ------------------------------------------------------------------------

    private object HuaweiParser : SubParser {
        /** A real watch-displayed PIN is 4-6 digits; `t=97` watch links put a long cloud token in `r`. */
        private val pinDigits = Regex("^\\d{4,6}$")

        override fun parse(raw: String): QrPairingHint.Huawei? {
            val params = parseQuery(raw)
            // `t` is present on watch-printed codes but absent from some Huawei Health links. If
            // the key is there but not a number, still reject rather than guessing the watch type.
            val type = if (params.containsKey("t")) params["t"]?.toIntOrNull() ?: return null else null
            val name = params.firstNonBlank("n", "name", "bt_name") ?: return null
            // Only a PIN-shaped `r`/`pin` is kept: the long cloud token some watches encode there
            // is not a BLE PIN and must not be surfaced (or logged) as one.
            val pin = params.firstNonBlank("r", "pin")?.takeIf(pinDigits::matches)
            // Without a type the name+PIN pair is what makes the payload distinctive; a lone name
            // stays unrecognised (matching the watch-printed form's requirement).
            if (type == null && pin == null) return null
            return QrPairingHint.Huawei(type, name, pin)
        }

        override fun looksLikeThisVendor(raw: String): Boolean = looksLikeThisVendorHost(raw) || looksLikeThisVendorKey(raw)

        /**
         * A Huawei/Honor health-link host is clearly Huawei even when the query carries no usable
         * name/PIN (the caller then offers "choose from the list"). Split out from
         * [looksLikeThisVendor] so [isLikelyVendorQr] can run every vendor's host test before
         * falling back to [looksLikeThisVendorKey]'s generic query keys.
         */
        fun looksLikeThisVendorHost(raw: String): Boolean = isHuaweiHost(raw)

        /**
         * True when [raw] carries a Huawei-shaped query key, independent of host. A bare "t=<n>"
         * key is distinctive enough on its own (no other vendor uses it); the other keys cover
         * Huawei Health links that omit `t` but still name the watch or carry a PIN/MAC/serial —
         * but those same generic names (`name`, `sn`, …) can also appear on another vendor's own
         * link, so [isLikelyVendorQr] only consults this after every vendor's host test has had a
         * turn. A bare `mac` is still claimed by Zepp first, by design.
         */
        fun looksLikeThisVendorKey(raw: String): Boolean {
            val params = parseQuery(raw)
            return params["t"]?.toIntOrNull() != null ||
                params.firstNonBlank("n", "name", "bt_name", "r", "pin", "mac", "sn") != null
        }

        private fun Map<String, String>.firstNonBlank(vararg keys: String): String? {
            for (key in keys) {
                val value = this[key]?.takeIf { it.isNotBlank() }
                if (value != null) return value
            }
            return null
        }
    }

    // --- Garmin ----------------------------------------------------------------------------------

    private object GarminParser : SubParser {
        private val hostSuffixes = listOf("garmin.com", "garmin.cn")
        private const val PAIR_PATH = "/mobile-link/gcm/pair-device"

        override fun parse(raw: String): QrPairingHint.Garmin? {
            if (!looksLikeThisVendor(raw)) return null
            val uri = toUri(raw) ?: return null
            if (uri.path?.contains(PAIR_PATH) != true) return null
            val params = parseQuery(uri.rawQuery.orEmpty())
            val unitId = params["deviceid"]?.toLongOrNull()
            val productNumber = params["productnumber"]?.takeIf { it.isNotBlank() }
            // applicationKey (if present) is intentionally never read: it is a Garmin-cloud OAuth
            // scope id, not a BLE pairing secret (docs/DECISIONS.md D-901).
            if (unitId == null && productNumber == null) return null
            return QrPairingHint.Garmin(unitId, productNumber)
        }

        override fun looksLikeThisVendor(raw: String): Boolean {
            val host = toUri(raw)?.host?.lowercase() ?: return false
            return hostSuffixes.any { host.endsWith(it) }
        }

        private fun toUri(raw: String): URI? = runCatching { URI(raw.trim()) }.getOrNull()
    }

    /**
     * Tolerant query-string parser: works on a full URL (`scheme://host/path?a=b`) or a bare
     * `a=b&c=d` string (what the Zepp/Huawei watches actually print), is whitespace-tolerant, and
     * URL-decodes each key/value. Keys are lower-cased so vendor aliases differing only by case
     * (`PIN` / `pin`) are found with a single lookup.
     */
    private fun parseQuery(raw: String): Map<String, String> {
        val query = raw.substringAfter('?', raw)
        return query.split('&')
            .mapNotNull { pair ->
                val trimmedPair = pair.trim()
                if (trimmedPair.isEmpty()) return@mapNotNull null
                val key = trimmedPair.substringBefore('=').trim()
                if (key.isEmpty()) return@mapNotNull null
                val value = trimmedPair.substringAfter('=', "").trim()
                decode(key).lowercase() to decode(value)
            }
            .toMap()
    }

    private fun decode(value: String): String = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}

/** A Huawei Health / Huawei pairing link host or one of its subdomains (`healthapp.huawei.com`). */
private const val HUAWEI_HOST = "huawei.com"

/** True for a URL (or a scheme-less `host/path?…`) whose host is `huawei.com` or a subdomain. */
private fun isHuaweiHost(raw: String): Boolean {
    val host = hostOf(raw) ?: return false
    return host == HUAWEI_HOST || host.endsWith(".$HUAWEI_HOST")
}

private fun hostOf(raw: String): String? {
    val trimmed = raw.trim()
    runCatching { URI(trimmed) }.getOrNull()?.host?.takeIf { it.isNotBlank() }?.let { return it.lowercase() }
    // URI parses a scheme-less "healthapp.huawei.com/path?query" as a relative path, so read the
    // leading authority by hand. Query strings contain '=' and are not hosts.
    val authority = trimmed.substringBefore('/').substringBefore('?')
    return authority.lowercase().takeIf { '.' in it && '=' !in it }
}

/** Shared MAC-address parsing/formatting, used by [QrPairingParser] and the manual-entry dialog. */
object MacAddressFormat {
    private val hex12 = Regex("^[0-9A-Fa-f]{12}$")

    /** Accepts 12 hex chars with or without `:`/`-` separators; returns `AA:BB:CC:DD:EE:FF` (uppercase) or null. */
    fun normalizeOrNull(raw: String): String? {
        val stripped = raw.trim().replace(":", "").replace("-", "")
        if (!hex12.matches(stripped)) return null
        return stripped.uppercase().chunked(2).joinToString(":")
    }
}
