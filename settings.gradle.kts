pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "Readr"
include(":app")
include(":core-ui")
include(":core-domain")
include(":core-data")
include(":pdf")
include(":tts")
include(":playback")
include(":storage")
include(":pocket_tts_pack")
include(":phonon_tts_pack")
include(":ask_model_part1_pack")
include(":ask_model_part2_pack")
