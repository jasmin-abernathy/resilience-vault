plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val telegramApiId = providers.gradleProperty("telegramApiId")
    .orElse(providers.environmentVariable("TELEGRAM_API_ID"))
    .orElse("0")
val telegramApiHash = providers.gradleProperty("telegramApiHash")
    .orElse(providers.environmentVariable("TELEGRAM_API_HASH"))
    .orElse("")

fun quotedBuildConfig(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "org.lepotager.resiliencevault"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.lepotager.resiliencevault"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("int", "TELEGRAM_API_ID", telegramApiId.get())
        buildConfigField("String", "TELEGRAM_API_HASH", quotedBuildConfig(telegramApiHash.get()))
        buildConfigField(
            "boolean",
            "TELEGRAM_CONFIGURED",
            (telegramApiId.get() != "0" && telegramApiHash.get().isNotBlank()).toString()
        )
        buildConfigField("boolean", "TELEGRAM_NATIVE_READY", "false")
        buildConfigField("boolean", "SMS_REMOTE_PANIC_READY", "false")
        buildConfigField("boolean", "PRODUCTION_CRYPTO_READY", "false")
        buildConfigField("boolean", "PORTABLE_BACKGROUND_READY", "false")
        buildConfigField("boolean", "SIMPLEX_BRIDGE_READY", "false")
        buildConfigField("boolean", "SIMPLEX_COOPERATIVE_ERASE_READY", "false")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-recette"
            // No account configuration or production credentials in the installable test APK.
            buildConfigField("int", "TELEGRAM_API_ID", "0")
            buildConfigField("String", "TELEGRAM_API_HASH", "\"\"")
            buildConfigField("boolean", "TELEGRAM_CONFIGURED", "false")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging.resources.excludes += setOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "/META-INF/DEPENDENCIES"
    )
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.01.00"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.2.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    // Pinned: the local KEK one-shot adapter relies on v1.23.0 invoking its Aead encrypt once
    // during serializeEncryptedKeyset. Revalidate that invariant before changing this version.
    // PRODUCTION_CRYPTO_READY remains false until physical-device validation is complete.
    implementation("com.google.crypto.tink:tink-android:1.23.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")

    // Stable AndroidX Test versions from the official January 2026 release line.
    // CI compiles these tests but does not claim emulator/physical-device validation.
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core-ktx:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
