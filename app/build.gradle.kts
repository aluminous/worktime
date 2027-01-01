plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "us.alumino.worktime"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "us.alumino.worktime"
        minSdk = 34
        targetSdk = 36
        // CI passes -PversionCode (minutes since 1970): Google Play wants a higher one each time.
        versionCode = providers.gradleProperty("versionCode").map { it.toInt() }.getOrElse(1)
        versionName = "0.1.0"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        // For Google Play: optimised like `fast`, without the debug tools. Left unsigned here;
        // the shared workflow in aluminous/actions signs it (.github/workflows/android.yml).
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = null
        }
        // Debug's app id and signing key (so `adb install -r` swaps debug <-> fast and keeps the
        // data) and its debug tools, but not debuggable and R8-optimised: the build for daily use
        // and for every performance number. Not obfuscated, line numbers kept (proguard-rules.pro).
        create("fast") {
            initWith(getByName("debug"))
            isDebuggable = false
            // simpleperf / Perfetto can still profile it on the phone.
            isProfileable = true
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // `fast` ships the debug tools (DebugTriggerReceiver + its manifest entry, SyntheticWorld)
    // straight from src/debug, without copying them. Their tests stay in src/testDebug: AGP 9 creates
    // host unit tests only for the test build type (debug), so there is no testFastUnitTest.
    sourceSets {
        named("fast") {
            kotlin.directories += "src/debug/kotlin"
            manifest.srcFile("src/debug/AndroidManifest.xml")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions.unitTests.all {
        // MapBenchmark (MAP_BENCH=1, see docs/map-perf.md) prints its report and needs the heap
        // for the `year` world; the other tests print nothing.
        it.testLogging.showStandardStreams = true
        it.maxHeapSize = "4g"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.core)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
}
