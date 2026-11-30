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
        google()
        mavenCentral()
    }
}

rootProject.name = "music-manager-android"

include(":app")
include(":core:api")
include(":core:ui")
include(":feature:update")
include(":feature:player")
include(":feature:library")
include(":feature:admin")
