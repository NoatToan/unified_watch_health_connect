plugins {
    alias(libs.plugins.unifiedhealth.android.library)
    alias(libs.plugins.unifiedhealth.hilt)
}

// Debug/test-only: the app adds this module with `debugImplementation`, so release builds contain
// no mock driver, fake GATT link, demo generator or seeder (see docs/DECISIONS.md D-006, D-201).
// Whether the simulated watches show up is a runtime switch now (Profile > Developer > Demo mode,
// `DemoModeController`, default off), not a build-time flag (D-710 supersedes the old
// `-PunifiedHealth.mockDevice` Gradle property).
android {
    namespace = "com.unified.health.core.demo"
}

dependencies {
    implementation(projects.core.domain)
    implementation(projects.core.data)
    implementation(projects.core.ble)
    implementation(libs.kotlinx.coroutines.android)
    // DemoModeControllerImpl reads/writes the same Preferences DataStore as :core:data's repositories.
    implementation(libs.androidx.datastore.preferences)
    // CorosVirtualWatch only: `:driver:coros-proto` is a pure-JVM, data-only module (Wire-generated
    // message classes compiled from this repo's own .proto files, no vendor business logic, no
    // Android dependency — see its own build.gradle.kts) encoding/decoding the same wire messages
    // `:driver:coros` decodes (MasterSend/SlaveAck/SlaveNotify, SynFileInfo/SynBlockHeader). Reusing
    // it here guarantees byte-for-byte protobuf compatibility instead of a hand-rolled varint/
    // length-delimited encoder reimplementing the same schema a second, unverifiable way. This is the
    // one exception to "a virtual watch depends on no driver module" (Garmin/Huawei/Zepp reimplement
    // their own framing/CRC *and* message shapes independently): those vendors have no protobuf layer
    // to get subtly wrong, COROS's sync engine does, and `:driver:coros`'s own *business logic*
    // (codec/, transport/, sync/) stays off this module's classpath — only the schema module is added.
    implementation(projects.driver.corosProto)

    testImplementation(projects.core.testing)
    // The real Zepp driver against the simulated watch (ZeppVirtualWatchDriverTest), same pairing as the E2E.
    testImplementation(projects.driver.zepp)
}
