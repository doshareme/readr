plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.hilt.android)
    alias(libs.plugins.ksp)
}

fun readSecretValue(vararg keys: String): String {
    val environmentValue = keys.firstNotNullOfOrNull { key ->
        System.getenv(key)?.takeIf { it.isNotBlank() }
    }
    if (environmentValue != null) return environmentValue

    val files = listOf("local.properties", ".env", ",env")
    val values = files
        .map(rootProject::file)
        .filter { it.exists() }
        .flatMap { it.readLines() }
        .mapNotNull { line ->
            val trimmed = line.trim()
            if (trimmed.isBlank() || trimmed.startsWith("#") || !trimmed.contains("=")) {
                null
            } else {
                val key = trimmed.substringBefore("=").trim()
                val value = trimmed.substringAfter("=").trim().trim('"', '\'')
                key to value
            }
        }
        .toMap()
    return keys.firstNotNullOfOrNull { key -> values[key]?.takeIf { it.isNotBlank() } }.orEmpty()
}

val cloudVoiceEnabled = providers.gradleProperty("readr.cloudVoice").orNull.toBoolean()
val storyModeEnabled = cloudVoiceEnabled && providers.gradleProperty("readr.storyMode").orNull.toBoolean()

android {
    namespace = "labs.dx.tts"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        // Cloud voice (Rumik) and Story Mode ambient sounds are hidden for this release.
        // Turn them back on with readr.cloudVoice=true / readr.storyMode=true in gradle.properties.
        // While they are off, their API keys are not compiled into the app.
        buildConfigField("boolean", "CLOUD_VOICE_ENABLED", cloudVoiceEnabled.toString())
        buildConfigField("boolean", "STORY_MODE_ENABLED", storyModeEnabled.toString())
        buildConfigField(
            "String",
            "RUMIK_API_KEY",
            "\"${(if (cloudVoiceEnabled) readSecretValue("RUMIK_API_KEY", "SILK_API_KEY") else "").replace("\\", "\\\\").replace("\"", "\\\"")}\""
        )
        buildConfigField(
            "String",
            "FREESOUND_API_TOKEN",
            "\"${(if (storyModeEnabled) readSecretValue("FREESOUND_API_TOKEN") else "").replace("\\", "\\\\").replace("\"", "\\\"")}\""
        )
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        buildConfig = true
    }

    androidResources {
        noCompress += listOf("onnx", "json", "wav", "bin")
    }
}

dependencies {
    implementation(project(":core-domain"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.hilt.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.play.asset.delivery.ktx)
    implementation("com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v1.13.5")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("net.java.dev.jna:jna:5.17.0@aar")

    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
}
