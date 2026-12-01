// Build logic for Libretto's own Gradle tasks, included from the root settings as a plugin build.
// Its tests run with `./gradlew :build-logic:test` from the repository root.
pluginManagement { repositories { mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { mavenCentral() }
}
rootProject.name = "build-logic"
