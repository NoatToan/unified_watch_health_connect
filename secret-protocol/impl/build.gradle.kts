import java.io.File

plugins {
    alias(libs.plugins.unifiedhealth.android.library)
    alias(libs.plugins.unifiedhealth.hilt)
}

// Absolute paths, evaluated once at configuration time and reused by both the source sets and
// the unlock task, so nothing reads the project at execution time.
val repoRootPath = rootDir.absolutePath
val unlockedRootPath = layout.buildDirectory.dir("unlocked").get().asFile.absolutePath
// AGP resolves source directories during configuration and drops an absent one, which would make
// a configuration-cache entry stored on a locked build ignore sources unsealed later. Creating
// the empty trees here keeps both roots registered; the unlock script still removes them before
// compilation on a locked build.
File(unlockedRootPath, "src").mkdirs()
File(unlockedRootPath, "test").mkdirs()

android {
    namespace = "com.unified.health.secret.impl"

    sourceSets {
        // Filled by unlockSecretProtocol right before compilation; absent on a locked build.
        // AGP 9 deprecates srcDir() in favour of the mutable path set.
        getByName("main").kotlin.directories.add("$unlockedRootPath/src")
        getByName("test").kotlin.directories.add("$unlockedRootPath/test")
    }
}

// The script always clears build/unlocked first, so toggling lock/unlock takes effect; with no
// bundle or key it exits 0 and the stub builds alone.
val unlockSecretProtocol = tasks.register<Exec>("unlockSecretProtocol") {
    group = "secret-protocol"
    description = "Unseal the encrypted secret-protocol bundle into build/unlocked, or clear it when locked"
    commandLine("bash", "$repoRootPath/scripts/secret-protocol-unlock.sh")
    workingDir = File(repoRootPath)
    outputs.upToDateWhen { false }
}

tasks.matching {
    it.name == "preBuild" ||
        it.name.startsWith("ksp") ||
        (it.name.startsWith("compile") && it.name.endsWith("Kotlin"))
}.configureEach {
    dependsOn(unlockSecretProtocol)
}

dependencies {
    implementation(projects.secretProtocol.api)
    implementation(projects.core.ble)
    implementation(projects.core.model)
    implementation(libs.kotlinx.coroutines.android)

    // Kept for the sealed core, which is unsealed into this module later; the plaintext stub uses none.
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.bouncycastle.prov)

    testImplementation(projects.core.testing)
}
