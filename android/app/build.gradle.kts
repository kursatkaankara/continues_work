import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// CI passes the release version; local builds get a dev version.
val appVersionName = System.getenv("CW_VERSION") ?: "0.1.0-dev"
val appVersionCode = System.getenv("CW_BUILD_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "io.github.kursatkaankara.continuewatch"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.kursatkaankara.continuewatch"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        create("release") {
            // A stable key keeps updates installable over each other. The repository
            // ships one; set the CW_KEYSTORE_* secrets in CI to use your own.
            storeFile = file(System.getenv("CW_KEYSTORE_FILE") ?: rootProject.file("keystore/continuewatch.jks").path)
            storePassword = System.getenv("CW_KEYSTORE_PASSWORD") ?: "continuewatch"
            keyAlias = System.getenv("CW_KEY_ALIAS") ?: "continuewatch"
            keyPassword = System.getenv("CW_KEY_PASSWORD") ?: "continuewatch"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    sourceSets {
        getByName("main") {
            // shared/player.html is used by the macOS app too.
            assets.srcDir(rootProject.file("../shared"))
        }
        getByName("debug") {
            // Frame capture self-test (SelfTestActivity): a local test video.
            assets.srcDir(rootProject.file("../ci/testdata"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/previous-compilation-data.bin")
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")

    implementation("androidx.work:work-runtime-ktx:2.10.0")

    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
