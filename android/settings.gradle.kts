pluginManagement {
    includeBuild("build-logic")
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

rootProject.name = "sHub"

include(":app")
include(":core:common", ":core:geo", ":core:designsystem")
include(":data:device", ":data:packages", ":data:field")
include(":feature:home", ":feature:gis", ":feature:route", ":feature:camera", ":feature:sync")
