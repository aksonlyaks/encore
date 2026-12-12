plugins { alias(libs.plugins.android.library) }

android {
    namespace = "dev.abhi.riff.account"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugar)
    implementation(project(":core:youtube"))
    api(libs.okhttp)
    api(libs.coroutines.android)
}

