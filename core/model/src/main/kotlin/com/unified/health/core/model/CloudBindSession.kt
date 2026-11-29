package com.unified.health.core.model

import java.time.Instant

/**
 * Account-level bind material obtained from a vendor cloud after the user signs in, used while
 * pairing a watch that requires cloud-assisted binding.
 *
 * [serviceToken] and [security] are bearer credentials and [cUserId] identifies the account
 * binding: keep the object in memory only, never persist it and never log the raw values.
 * [toString] is redacted so the object can be logged safely.
 */
data class CloudBindSession(
    val userId: String,
    val cUserId: String,
    val serviceToken: String,
    val security: String,
    val region: String,
    val phoneId: String,
    val obtainedAt: Instant,
) {
    override fun toString(): String =
        "CloudBindSession(userId=$userId, region=$region, serviceToken=<redacted>, " +
            "security=<redacted>, cUserId=<redacted>, phoneId=$phoneId)"
}
