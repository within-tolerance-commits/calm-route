pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.(android|testing).*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.(android|testing).*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}
rootProject.name = "calm-route"
include(":router", ":mapbuilder")
// `-ProuterOnly` lets the routing engine build and test without an Android SDK.
if (providers.gradleProperty("routerOnly").isPresent) {
    rootProject.buildFileName = "router-only.gradle.kts"
} else {
    include(":app")
}
