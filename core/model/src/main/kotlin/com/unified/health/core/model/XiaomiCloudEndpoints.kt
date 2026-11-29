package com.unified.health.core.model

/**
 * Xiaomi cloud endpoints and host allowlist used by the Xiaomi bind flow.
 *
 * This object only names hosts and paths; it is a host allowlist, not a transport policy. The HTTP
 * client must still enforce HTTPS and never follow a redirect to a host rejected by
 * [isAllowedHost].
 */
object XiaomiCloudEndpoints {
    const val ACCOUNT_HOST = "account.xiaomi.com"
    const val API_ACCOUNT_HOST = "api.account.xiaomi.com"
    const val STS_HOST = "sts-hlth.io.mi.com"
    const val HEALTH_HOST = "hlth.io.mi.com"
    const val REGION_HEALTH_HOST = "region.hlth.io.mi.com"
    const val HEALTH_PATH_PREFIX = "/healthapp"
    const val BIND_HELLO_PATH = "/bind/hello"
    const val BIND_ECDH_PATH = "/bind/ecdh"
    const val BIND_PATH = "/bind/bind"
    const val BIND_HELLO_URL_SUFFIX = "/healthapp/bind/hello"
    const val BIND_ECDH_URL_SUFFIX = "/healthapp/bind/ecdh"
    const val BIND_URL_SUFFIX = "/healthapp/bind/bind"

    private val FIXED_HOSTS = setOf(
        ACCOUNT_HOST,
        API_ACCOUNT_HOST,
        STS_HOST,
        HEALTH_HOST,
        REGION_HEALTH_HOST,
    )

    /** Health host for [region]: the mainland host for blank/`cn`, otherwise `<region>.hlth.io.mi.com`. */
    fun healthHost(region: String): String =
        if (region.isBlank() || region.equals("cn", ignoreCase = true)) {
            HEALTH_HOST
        } else {
            "${region.lowercase()}.$HEALTH_HOST"
        }

    /**
     * True when [host] (case-insensitive) is one of the fixed Xiaomi cloud hosts or a single-label
     * subdomain of [HEALTH_HOST], e.g. `vn.hlth.io.mi.com`. Schemes, paths, ports and multi-label
     * subdomains are rejected. HTTPS enforcement belongs to the HTTP client.
     */
    fun isAllowedHost(host: String): Boolean {
        val normalized = host.lowercase()
        if (normalized in FIXED_HOSTS) return true
        val suffix = ".$HEALTH_HOST"
        if (!normalized.endsWith(suffix)) return false
        val label = normalized.removeSuffix(suffix)
        return label.isNotEmpty() && !label.contains('.')
    }
}
