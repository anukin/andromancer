pluginManagement {
    // The optional AndroidX A2UI renderer requires a newer Android Gradle plugin.
    if (listOf("a2uiPreview", "a2uiTrial", "a2uiPersonal").any { providers.gradleProperty(it).orNull == "true" }) {
        resolutionStrategy.eachPlugin {
            if (requested.id.id == "com.android.application") useVersion("9.3.1")
        }
    }
    repositories {
        google()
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

rootProject.name = "Andromancer"
include(":launcher")
