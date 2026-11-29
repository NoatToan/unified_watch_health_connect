plugins {
    alias(libs.plugins.unifiedhealth.android.feature)
}

android {
    namespace = "com.unified.health.feature.devices"
}

dependencies {
    // The scan flow surfaces BluetoothUnavailableException when Bluetooth is off or a permission
    // was revoked; the ViewModel catches that type so the scan fails with a message instead of
    // crashing the process.
    implementation(projects.core.ble)

    // "Pair with QR code": CameraX preview/analysis + ZXing decoder (no Google Play Services
    // dependency, needed so Huawei phones without GMS can still scan). D-900, docs/DECISIONS.md.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
}
