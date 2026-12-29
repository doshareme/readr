plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
}

android {
    namespace = "labs.dx.readr"
    compileSdk = 37

    defaultConfig {
        applicationId = "labs.dx.readr"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "1.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    // Voice models and Ask's model ship as on-demand Play asset packs, fetched on first use.
    assetPacks += listOf(":pocket_tts_pack", ":phonon_tts_pack", ":ask_model_part1_pack", ":ask_model_part2_pack")

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // Bouncy Castle's post-quantum tables (~8 MB); pdfbox only uses the classic provider.
            excludes += "/org/bouncycastle/pqc/**"
        }
    }
}

// A release bundle without the model zips would ship empty voice packs.
tasks.matching { it.name == "bundleRelease" }.configureEach {
    doFirst {
        val missing = listOf(
            "pocket_tts_pack/src/main/assets/pocket-tts.zip",
            "phonon_tts_pack/src/main/assets/phonon-tts.zip",
            "ask_model_part1_pack/src/main/assets/ask-model.part1",
            "ask_model_part2_pack/src/main/assets/ask-model.part2",
        ).filterNot { rootProject.file(it).isFile }
        check(missing.isEmpty()) { "Missing model packs: $missing. Run scripts/build-model-packs.sh first." }
    }
}

dependencies {
    implementation(project(":core-ui"))
    implementation(project(":core-domain"))
    implementation(project(":core-data"))
    implementation(project(":pdf"))
    implementation(project(":tts"))
    implementation(project(":playback"))
    implementation(project(":storage"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.util)
    implementation(libs.androidx.foundation)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.hilt.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.media)
    implementation(libs.play.app.update.ktx)
    implementation(libs.mlkit.genai.summarization)
    implementation(libs.litertlm.android)

    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.truth)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.arch.core.testing)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}
