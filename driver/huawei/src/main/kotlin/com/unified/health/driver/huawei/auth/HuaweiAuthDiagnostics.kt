package com.unified.health.driver.huawei.auth

import android.util.Log
import com.unified.health.driver.huawei.HuaweiSession
import com.unified.health.driver.huawei.codec.LinkParameters

/**
 * Auth mechanism implied by the 0x0101 link parameters, named for the one-line `HuaweiAuthDiag`
 * log and the per-mode connect error.
 *
 * `NONE` is the vendor's "device does not need authentic" branch ([V] `cke.java:60-65`); every
 * other value is the first mechanism of [HuaweiAuthMode.candidatesFor], whose mapping is verified
 * in code ([V] `cke.java:38-43`, `cnc.java:16-18`, `cni.java:18-20`, `cmz.java:9-11`):
 * 4 → HiChain3, 1/3 → HiChain, 2/8 → HiChainLite, anything else → legacy HMAC.
 */
internal fun modeFor(authVersion: Int, authType: Int): String =
    if (authVersion == 0) "NONE" else HuaweiAuthMode.candidatesFor(authType).first().name

/** Code path [HuaweiSession.open] takes after 0x0101; [wireName] is part of the diag line. */
internal enum class HuaweiAuthPath(val wireName: String) {
    /** authVersion 0: no app auth (vendor debug-branch parity, unverified on hardware). */
    SKIP_AUTH("skip-auth"),

    /** A sealed [com.unified.health.secret.api.SecretAuth] advertises the required capability. */
    SEALED("sealed"),

    /** An internal [HuaweiAuthenticator] is bound for the required mechanism (debug/test). */
    VENDOR_AUTH("vendor-auth"),

    /** Nothing can authenticate this watch; the session fails with [unsupportedAuthMessage]. */
    UNSUPPORTED("unsupported"),
}

/**
 * Path implied by the auth version and what the driver could select. A watch that demands auth
 * never falls back to clear text silently: a missing implementation is [HuaweiAuthPath.UNSUPPORTED].
 */
internal fun pathFor(authVersion: Int, sealedSelected: Boolean, vendorAuthenticatorSelected: Boolean): HuaweiAuthPath = when {
    authVersion == 0 -> HuaweiAuthPath.SKIP_AUTH
    sealedSelected -> HuaweiAuthPath.SEALED
    vendorAuthenticatorSelected -> HuaweiAuthPath.VENDOR_AUTH
    else -> HuaweiAuthPath.UNSUPPORTED
}

/**
 * Renders the single greppable line logged once per connection after 0x0101:
 * `HuaweiAuthDiag authVersion=0x%04x authType=%d bondStatus=%s encryption=%d mode=%s path=%s`,
 * plus ` impl=<id>` on the sealed path. [sealedImplementationId] is the implementation's stable
 * public id; no key material, random or PIN ever reaches this line.
 */
internal fun authDiagnosticLine(
    link: LinkParameters,
    path: HuaweiAuthPath,
    sealedImplementationId: String? = null,
): String {
    val line = "HuaweiAuthDiag authVersion=0x%04x authType=%d bondStatus=%s encryption=%d mode=%s path=%s".format(
        link.authVersion,
        link.authType,
        link.bondStatus,
        link.encryptionMethod,
        modeFor(link.authVersion, link.authType),
        path.wireName,
    )
    return if (path == HuaweiAuthPath.SEALED && sealedImplementationId != null) "$line impl=$sealedImplementationId" else line
}

/**
 * User-facing reason a watch with a non-zero auth version cannot be opened by this build. The app
 * shows the exception message, so each mode names the missing vendor material and the supported
 * alternative instead of a generic "not implemented" text. A selected sealed implementation never
 * uses this: its own exception propagates unchanged.
 */
internal fun unsupportedAuthMessage(link: LinkParameters): String {
    val message = when (HuaweiAuthMode.candidatesFor(link.authType).first()) {
        HuaweiAuthMode.LEGACY_HMAC ->
            "This watch uses Huawei's legacy HMAC app authentication. It needs the CAK secret embedded in " +
                "Huawei Health's white-box crypto, which Unified Health will not extract or embed. " +
                "Use Huawei Health + Health Connect for this watch."
        HuaweiAuthMode.HICHAIN_LITE ->
            "This watch uses HiChainLite (PIN). First pairing derives its key from the watch PIN plus " +
                "Huawei's white-box CAK; the PIN alone is not enough and the CAK will not be used. " +
                "Use Huawei Health + Health Connect."
        HuaweiAuthMode.HICHAIN ->
            "This watch uses Huawei HiChain, which runs in Huawei's EMUI deviceauth system service " +
                "(signature/permission-gated). Unified Health cannot call it. Use Huawei Health + " +
                "Health Connect. A clean-room HiChain implementation may be added later."
        HuaweiAuthMode.HICHAIN3 ->
            "This watch uses Huawei HiChain3. Unified Health will not bundle or call Huawei's hichain " +
                "library. A clean-room PIN-based implementation is required and is not enabled in this " +
                "build. Use Huawei Health + Health Connect for now."
    }
    return message + if (link.keyMissing) KEY_MISS_HINT else ""
}

/** Suffix when TLV 9 = 2: the watch lost the bond keys while the phone still reports bonded. */
internal const val KEY_MISS_HINT = " The watch also reports lost bond keys: unpair it in Android Bluetooth settings."

/**
 * Receives the one-line auth diagnostic. Production reports it through [Logcat]; tests substitute
 * a recorder to assert the exact line and that a connect emits exactly one.
 */
internal fun interface HuaweiAuthDiagnosticSink {
    fun report(line: String)

    companion object {
        /** Production sink: one INFO line under the session's logcat tag. */
        val Logcat: HuaweiAuthDiagnosticSink = HuaweiAuthDiagnosticSink { line ->
            Log.i(HuaweiSession.TAG, line)
        }
    }
}
