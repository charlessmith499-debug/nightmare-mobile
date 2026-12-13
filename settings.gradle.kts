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
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Nightmare"
include(":app")
