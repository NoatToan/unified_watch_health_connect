plugins {
    alias(libs.plugins.unifiedhealth.android.library)
    alias(libs.plugins.unifiedhealth.hilt)
}

android {
    namespace = "com.unified.health.driver.coros"
    // D-112 hold-back flag: HISTORY_SYNC and the sync path are gated on BuildConfig.DEBUG (no other
    // feature-flag mechanism exists in this project, see CorosHoldBackFlag) until a real watch /
    // HCI capture confirms the sync engine byte-for-byte.
    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        // D-112 escape hatch: `-Pcoros.historySync=true` forces BuildConfig.HISTORY_SYNC_FORCED to
        // true for a test/verification build only (e.g. a release APK sideloaded onto a real COROS
        // watch), see CorosHoldBackFlag. Read via providers.gradleProperty (not
        // project.findProperty) so the property is tracked as a build-configuration input and the
        // build stays configuration-cache safe. No property -> "false", i.e. no default change.
        val historySyncForced = providers.gradleProperty("coros.historySync")
            .map { it == "true" }
            .getOrElse(false)
        buildConfigField("boolean", "HISTORY_SYNC_FORCED", historySyncForced.toString())
    }
}

dependencies {
    implementation(projects.core.ble)
    implementation(projects.driver.corosProto)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(projects.core.testing)
}
