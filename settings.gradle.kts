pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories { google(); mavenCentral() }
}
rootProject.name = "Kelpline-Android"
include(":app")

// Windows still has programs that can't write long paths, so the output can go elsewhere.
providers.gradleProperty("out").orNull?.let { out ->
    gradle.beforeProject { layout.buildDirectory = file("$out/$name") }
}
