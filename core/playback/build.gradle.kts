plugins { alias(libs.plugins.android.library) }

android {
    namespace = "dev.abhi.riff.playback"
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
    implementation(project(":core:library"))
    implementation(project(":core:account"))
    api(libs.media3.exoplayer)
    api(libs.media3.session)
    implementation(libs.coroutines.guava)
    implementation(libs.androidx.palette)
}
