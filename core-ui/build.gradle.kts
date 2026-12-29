plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "labs.dx.core.ui"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        vectorDrawables.useSupportLibrary = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.foundation)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    api("io.github.neoruaa.glasmio:glasmio-glass:0.1.2")
    api("io.github.kyant0:backdrop:2.0.1")
    // Frosted glass below API 33, where Glasmio cannot run: GPU blur on 31–32, a light scrim on 26–30.
    implementation(libs.haze)
    implementation(libs.haze.blur)
    debugImplementation(libs.androidx.ui.tooling)
}
