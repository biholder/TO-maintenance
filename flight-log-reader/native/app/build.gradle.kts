plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Side-by-side trial APK. Production identifiers, updater and signing are unchanged.
val fleetPreview = providers.gradleProperty("plovFleetPreview").map { it == "true" }.orElse(false).get()

android {
    namespace = "app.flightlog.reader"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.flightlog.reader"
        minSdk = 26
        targetSdk = 34
        versionCode = 18
        versionName = "0.8.5"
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
            if (fleetPreview) {
                applicationIdSuffix = ".fleetpreview"
                versionNameSuffix = "-fleet-preview"
                manifestPlaceholders["plovAppLabel"] = "PLOV Парк · тест"
            }
            signingConfig = if (fleetPreview) signingConfigs.getByName("debug") else signing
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
