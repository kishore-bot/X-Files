// Security: the same pins as below, for the Gradle plugins' own classpath. The `subprojects` block
// doesn't reach it, so the Android Gradle plugin kept resolving the vulnerable versions (Dependabot).
// This block has to come before `plugins` and can't see anything declared after it.
buildscript {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            when ("${requested.group}:${requested.name}") {
                "org.bouncycastle:bcprov-jdk18on",
                "org.bouncycastle:bcpkix-jdk18on",
                "org.bouncycastle:bcutil-jdk18on" -> useVersion("1.87")
                "org.bitbucket.b_c:jose4j" -> useVersion("0.9.7")
                "org.jdom:jdom2" -> useVersion("2.0.6.1")
                "org.apache.commons:commons-lang3" -> useVersion("3.22.0")
                "com.google.guava:guava" -> useVersion("33.8.0-jre")
            }
        }
    }
}

plugins {
    alias(libs.plugins.oxikt) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.kmp.library) apply false
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    alias(libs.plugins.google.services) apply false
}

// Security: bump vulnerable transitive dependencies to their patched versions (Dependabot alerts).
// These arrive through document libraries (POI, PDFBox, Wire, …), not the version catalog, so they
// can only be pinned here. eachDependency only changes the resolved version when the coordinate is
// actually on the graph and never downgrades a higher one; the PR check builds every module against it.
subprojects {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            when ("${requested.group}:${requested.name}") {
                // CVE in the JCE provider used by PDF and ZIP crypto; move the PKIX helper with it.
                "org.bouncycastle:bcprov-jdk18on", "org.bouncycastle:bcpkix-jdk18on" -> useVersion("1.87")
                "com.squareup.wire:wire-runtime" -> useVersion("6.4.7")
                // ML Kit Translate still asks for 3.0.0, which accepts some wrong certificates.
                "com.squareup.okhttp3:okhttp" -> useVersion("4.12.1")
                // Hilt reads Kotlin metadata with this library, and ships one older than the compiler.
                "org.jetbrains.kotlin:kotlin-metadata-jvm" -> useVersion(libs.versions.kotlin.get())
                "org.bitbucket.b_c:jose4j" -> useVersion("0.9.7")
                "org.jdom:jdom2" -> useVersion("2.0.6.1")
                "org.apache.commons:commons-lang3" -> useVersion("3.22.0")
                "org.apache.httpcomponents:httpclient" -> useVersion("4.5.14")
                // Guava ships -jre and -android flavours under the same number; keep whichever is requested.
                "com.google.guava:guava" ->
                    useVersion(if (requested.version?.endsWith("-android") == true) "33.8.0-android" else "33.8.0-jre")
            }
        }
    }
}
