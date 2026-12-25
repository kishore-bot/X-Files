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

uniffi {
    generateFromLibrary {
        packageName = "com.xfiles.engine.ffi"
    }
}
