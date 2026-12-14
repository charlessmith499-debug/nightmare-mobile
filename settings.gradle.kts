pluginManagement {
    // Resolve the same pinned plugin directly from its published Maven
    // module; avoid transient plugin-marker resolution failures in CI.
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "io.github.takahirom.roborazzi" && requested.version != null) {
                useModule("io.github.takahirom.roborazzi:roborazzi-gradle-plugin:${requested.version}")
            }
        }
    }
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        // CI sometimes fails to resolve the pinned Roborazzi module.
        // Limit the Google-hosted Central mirror to this group only.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            content { includeGroup("io.github.takahirom.roborazzi") }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // CI sometimes fails to resolve the pinned Roborazzi module.
        // Limit the Google-hosted Central mirror to this group only.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            content { includeGroup("io.github.takahirom.roborazzi") }
        }
        mavenCentral()
    }
}

rootProject.name = "Nightmare"
include(":app")
