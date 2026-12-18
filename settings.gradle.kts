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
        maven {
            url = uri("https://maven.mozilla.org/maven2/")
        }
        maven {
            url = uri("https://jitpack.io")
        }
    }
}
rootProject.name = "NeoBrowser"
include(":app", ":engine-api", ":gecko-plugin")
