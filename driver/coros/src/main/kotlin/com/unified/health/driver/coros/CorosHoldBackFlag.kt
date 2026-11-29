package com.unified.health.driver.coros

/**
 * D-112 hold-back flag: [com.unified.health.core.model.DeviceCapability.HISTORY_SYNC] and the sync
 * path (cmd 124/125/186 block transfer) are enabled only in debug builds, until a real watch or HCI
 * capture confirms the sync engine byte-for-byte. The project has no other feature-flag mechanism
 * (checked: no `FeatureFlags`-style object anywhere in the repo), so this module enables
 * `buildFeatures.buildConfig` itself (`driver/coros/build.gradle.kts`) and reads `BuildConfig.DEBUG`,
 * exactly as the task brief's fallback instructs.
 *
 * `BuildConfig.HISTORY_SYNC_FORCED` (`driver/coros/build.gradle.kts`) is the escape hatch for a
 * non-debug build: passing `-Pcoros.historySync=true` to Gradle sets it to `true`. This is for
 * test/verification builds only — for example a release APK sideloaded onto a real COROS watch for
 * the D-112 real-watch check — and production releases must not pass that property until the
 * sync engine is verified byte-for-byte. Without the property the field is `false` and behaviour is
 * unchanged.
 *
 * With the flag off, [CorosSession] keeps today's honest behaviour: no [com.unified.health.core.model.DeviceCapability.HISTORY_SYNC]
 * capability and a short Vietnamese message from `sync()`; live heart rate and battery are
 * unaffected either way.
 */
internal object CorosHoldBackFlag {
    val HISTORY_SYNC_ENABLED: Boolean = BuildConfig.DEBUG || BuildConfig.HISTORY_SYNC_FORCED
}
