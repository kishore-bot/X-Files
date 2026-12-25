import dev.oxikt.gradle.plugin.tasks.CargoBuildTask
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.oxikt)
}

kotlin {
    android {
        namespace = "com.xfiles.documentengine"
        compileSdk {
            version = release(libs.versions.compile.sdk.get().toInt()) {
                minorApiLevel = libs.versions.sdk.minor.api.get().toInt()
            }
        }
        minSdk = libs.versions.min.sdk.get().toInt()
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    sourceSets {
        androidMain.dependencies {
            implementation(libs.coroutines.core)
        }
        commonMain.dependencies {
            api(project(":sharedLogic"))
        }
    }
}

cargo {
    packageDirectory = layout.settingsDirectory.dir("engine/crates/document-ffi")
    ndkVersion = libs.versions.ndk.get()
    androidDebugAbis.add("arm64-v8a")
}

// Without this the plugin compiles the engine in Cargo's debug mode, even for a release APK. Its own switch,
// -PreleaseBuild=true, would also build ABIs the app does not ship. Host libraries stay in debug mode.
afterEvaluate {
    tasks.withType<CargoBuildTask>().configureEach {
        if (name.startsWith("cargoBuildAarch64Android")) release.set(true)
    }
}

uniffi {
    generateFromLibrary {
        packageName = "com.xfiles.engine.ffi"
    }
}
