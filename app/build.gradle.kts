plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.abhi.riff"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "dev.abhi.riff"
        minSdk = 26
        targetSdk = 36
        versionCode = 26
        versionName = "0.10.2-beta"
    }
    // One fixed key for every build, so the in-app updater can install new versions over old ones.
    // Keep riff.keystore private (it's in .gitignore); anyone with it can sign APKs Android treats as Riff.
    signingConfigs {
        getByName("debug") {
            val shared = rootProject.file("riff.keystore")
            if (shared.exists()) {
                storeFile = shared
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }
    buildTypes {
        release {
            // R8 shrinks and optimises the release build. Output is unsigned on purpose:
            // scripts/sign-release.sh signs it with the release key plus the rotation lineage,
            // so it installs as an update over builds signed with the old key (riff.keystore).
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = null
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures { compose = true }
    // No Google-encrypted dependency blob in the APK (required by IzzyOnDroid / F-Droid).
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    testOptions { unitTests { isIncludeAndroidResources = true; all { it.maxHeapSize = "3g" } } }
    packaging { resources.excludes += setOf("META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*") }
}

dependencies {
    implementation(libs.androidx.webkit)
    coreLibraryDesugaring(libs.desugar)
    implementation(project(":core:youtube"))
    implementation(project(":core:playback"))
    implementation(project(":core:account"))
    implementation(project(":core:library"))
    implementation(libs.zxing)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    // README screenshots rendered on the JVM (./gradlew :app:testDebugUnitTest --tests '*Showcase*')
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(platform(libs.compose.bom))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coroutines.guava)
    implementation(libs.androidx.palette)
}
