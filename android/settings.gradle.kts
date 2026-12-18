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
        // QuickJS for Mihon extensions, as Mihon gets it.
        maven(url = "https://www.jitpack.io") { content { includeGroup("com.github.zhanghai.quickjs-java") } }
    }
}

rootProject.name = "Noctra"
include(":app")
