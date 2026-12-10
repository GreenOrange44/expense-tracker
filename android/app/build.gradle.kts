plugins {
    alias(libs.plugins.android.application) // turns this module into an installable APK (AGP 9+ also compiles Kotlin itself)
    alias(libs.plugins.kotlin.compose)      // the Compose compiler plugin (rewrites @Composable functions)
    alias(libs.plugins.ksp)                 // runs code generators at build time (Room uses it)
    alias(libs.plugins.room)                // exports Room schema JSON for migrations
}

android {
    namespace = "dev.swayam.expensetracker"
    // compileSdk = which Android APIs the code may call (build time only).
    // Compose 1.13 needs API 37.1+, a "minor" SDK release, hence the minorApiLevel.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.swayam.expensetracker"
        minSdk = 26        // Android 8.0: gives us java.time natively
        targetSdk = 36
        versionCode = 1
        versionName = "0.2.0"
        // Runs instrumented tests (src/androidTest) on a device or emulator.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

room {
    // Every schema version is written here as JSON and committed to git.
    // Room compares versions to check and test migrations (see docs/learn/01-skeleton.md).
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    constraints {
        // Navigation pulls serialization-core 1.7.3; room-testing needs 1.8.1. The test APK
        // must use the app's versions, so the mismatch crashed MigrationTest (AbstractMethodError).
        // A constraint raises the floor without making it a real dependency of our code.
        implementation(libs.kotlinx.serialization.core) { because("room-testing needs >= 1.8.1") }
    }
    implementation(project(":parser"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Background work that survives process death, Doze and reboots (architecture §2.3)
    implementation(libs.androidx.work.runtime.ktx)

    testImplementation(libs.junit)

    // Instrumented tests: run ON the emulator, because they need real SQLite.
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.junit)
}
