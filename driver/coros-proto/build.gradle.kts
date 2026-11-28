plugins {
    alias(libs.plugins.unifiedhealth.jvm.library)
    alias(libs.plugins.wire)
}

// Square Wire generates Kotlin message classes from the .proto files under src/main/proto (Wire's
// default source path). D-112/D-114: these are OUR OWN minimal .proto files, written by hand from
// a DeepSeek distillation of the vendor's decompiled descriptors -- the vendor's own .proto/.dex
// files are never copied into this repo. See each .proto file's header comment for provenance.
wire {
    kotlin {
        // Every default here is intentional for a pure Kotlin/JVM module with no other consumers
        // yet: javaInterop = false (no Java callers), android = false (no Parcelable), generates
        // idiomatic immutable data classes with a `val ADAPTER: ProtoAdapter<T>` on the companion.
    }
}

dependencies {
    // The Wire Gradle plugin already adds wire-runtime to the `api` configuration automatically
    // (it must: generated types expose com.squareup.wire.ProtoAdapter/okio.ByteString in their
    // public API). Declared again explicitly, through the version catalog, so the dependency and
    // its pinned version are visible in this build file instead of only implied by the plugin.
    api(libs.wire.runtime)
}
