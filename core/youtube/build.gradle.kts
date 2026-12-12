plugins { alias(libs.plugins.android.library) }

android {
    namespace = "dev.abhi.riff.youtube"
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
    api(libs.newpipe.extractor)
    implementation(libs.nanojson)
    api(libs.okhttp)
    api(libs.coroutines.android)
    implementation(libs.rxjava)
    implementation(libs.rxandroid)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.core.ktx)
}
