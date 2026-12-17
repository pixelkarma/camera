pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google { content { excludeGroup("io.github.google-ai-edge") } }
        mavenCentral()
    }
}

rootProject.name = "PkCamera"
include(":app")
