plugins {
    alias(libs.plugins.unifiedhealth.android.library)
    alias(libs.plugins.unifiedhealth.hilt)
}

android {
    namespace = "com.unified.health.driver.huawei"
}

dependencies {
    implementation(projects.core.ble)
    implementation(projects.secretProtocol.api)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(projects.core.testing)
}
