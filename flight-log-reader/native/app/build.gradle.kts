plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Side-by-side trial APK. Production identifiers, updater and signing are unchanged.
val fleetPreview = providers.gradleProperty("plovFleetPreview").map { it == "true" }.orElse(false).get()
val otgPreview = providers.gradleProperty("plovOtgPreview").orNull == "true"

android {
    namespace = "app.flightlog.reader"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.flightlog.reader"
        minSdk = 26
        targetSdk = 34
        versionCode = 19
        versionName = "0.9.0"
        manifestPlaceholders["plovAppLabel"] = "@string/app_name"
    }

    // Постоянный ключ подписи из секретов CI (PLOV_KEYSTORE_*): иначе каждая сборка получает
    // новый отладочный ключ, и Android не ставит обновление поверх («конфликтует с другим пакетом»).
    // Без секретов (локально, в форках) сборка подписывается отладочным ключом, как раньше.
    val plovKeystore = System.getenv("PLOV_KEYSTORE_PATH")?.let { file(it) }?.takeIf { it.exists() }
        ?.takeIf { !System.getenv("PLOV_KEYSTORE_PASSWORD").isNullOrEmpty() }
    signingConfigs {
        if (plovKeystore != null) create("plov") {
            storeFile = plovKeystore
            storePassword = System.getenv("PLOV_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("PLOV_KEY_ALIAS") ?: "plov"
            keyPassword = System.getenv("PLOV_KEYSTORE_PASSWORD")
        }
    }
    val signing = signingConfigs.findByName("plov") ?: signingConfigs.getByName("debug")

    buildTypes {
        debug {
            if (otgPreview) {
                applicationIdSuffix = ".otgpreview"
                versionNameSuffix = "-otg-preview"
                manifestPlaceholders["plovAppLabel"] = "PLOV OTG · тест"
            } else if (fleetPreview) {
                applicationIdSuffix = ".fleetpreview"
                versionNameSuffix = "-fleet-preview"
                manifestPlaceholders["plovAppLabel"] = "PLOV Парк · тест"
            }
            signingConfig = if (fleetPreview || otgPreview) signingConfigs.getByName("debug") else signing
        }
        release {
            isMinifyEnabled = false
            signingConfig = signing
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Фоновая проверка обновлений раз в сутки.
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// Allow local debug builds, but never publish a fallback key from CI.
if (System.getenv("GITHUB_ACTIONS") == "true") {
    val signer = android.sdkDirectory.resolve("build-tools/${android.buildToolsVersion}/apksigner")
    tasks.matching { it.name == "assembleDebug" }.configureEach {
        doLast {
            val apk = project.file("build/outputs/apk/debug/app-debug.apk")
            val proc = ProcessBuilder(signer.absolutePath, "verify", "--print-certs", apk.absolutePath)
                .redirectErrorStream(true).start()
            val report = proc.inputStream.bufferedReader().readText()
            check(proc.waitFor() == 0 && report.lineSequence().any {
                it == "Signer #1 certificate SHA-256 digest: 2e575d71133e30b0c3c48e7a75f48d66d2395a058c453514042308fbe7802ef2"
            }) { "APK must be signed with the PLOV v0.8.5 certificate" }
        }
    }
}
