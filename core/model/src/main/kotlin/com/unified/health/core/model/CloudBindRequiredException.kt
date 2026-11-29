package com.unified.health.core.model

/**
 * Thrown when pairing [vendor]'s watch needs a vendor cloud account bind before it can continue.
 * The UI catches it, runs the vendor cloud sign-in, then retries pairing with the resulting
 * [CloudBindSession].
 */
class CloudBindRequiredException(
    val vendor: WearableVendor,
    message: String,
) : Exception(message)
