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
    }
}

rootProject.name = "YuaDL"

include(":core:model")
include(":core:network")
include(":core:media")
include(":core:selector")
include(":core:downloader")
include(":core:updater")
include(":core:security")
include(":core:database")
include(":extractor:douyin")
include(":extractor:weibo")
include(":app")
