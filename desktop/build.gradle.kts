import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.compose")
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    sourceSets["main"].kotlin.srcDir("../shared/src")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.json:json:20250517")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
}

compose.desktop {
    application {
        mainClass = "com.aes.gcm.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "GCM Reader"
            packageVersion = "1.0.0"
            description = "Glucose reader (not a medical device)"
            vendor = "GCM"
            windows {
                menu = true
                shortcut = true
                perUserInstall = true
                dirChooser = true
                // Stable ID so new versions upgrade in place instead of installing side by side.
                upgradeUuid = "6c1f4f0e-6d7a-4c1b-9a51-3a0b8e2f7c11"
            }
        }
    }
}
