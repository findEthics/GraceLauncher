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
        exclusiveContent {
            forRepository {
                maven {
                    name = "tesseract4androidJitPack"
                    url = uri("https://jitpack.io")
                }
            }
            filter {
                includeGroup("cz.adaptech.tesseract4android")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "Grace Launcher"
include(":app")
