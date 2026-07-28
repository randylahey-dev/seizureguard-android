import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Real bot token / chat ID come from secrets.properties (gitignored) so the
// source stays publishable. Missing file just means empty defaults and the
// app asks for them in onboarding.
val secrets = Properties().apply {
    val f = rootProject.file("secrets.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "dev.randylahey.seizureguard"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.randylahey.seizureguard"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "DEFAULT_BOT_TOKEN", "\"${secrets.getProperty("telegram.botToken", "")}\"")
        buildConfigField("String", "DEFAULT_CHAT_ID", "\"${secrets.getProperty("telegram.chatId", "")}\"")
    }

    signingConfigs {
        create("release") {
            val ks = rootProject.file("seizureguard-release.jks")
            if (ks.exists()) {
                storeFile = ks
                storePassword = secrets.getProperty("keystore.password", "SeizureGuard2026")
                keyAlias = secrets.getProperty("keystore.alias", "seizureguard")
                keyPassword = secrets.getProperty("keystore.keyPassword", "SeizureGuard2026")
            }
        }
    }

    buildTypes {
        release {
            // Deliberately NOT minified. R8 can break reflection-dependent paths in
            // ways that only show up at runtime, and this app's failure mode is
            // "the alert silently never fires". Until it has been exercised on real
            // hardware, correctness beats a smaller APK.
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (rootProject.file("seizureguard-release.jks").exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.runtime:runtime")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
}
