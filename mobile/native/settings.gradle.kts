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

rootProject.name = "ArchstoneConnect"
include(":app")
// CRM Call Sync, built in. Its source is the standalone app's (callsync/ at the top of the repository); see callsync-lib.
include(":callsync")
project(":callsync").projectDir = file("callsync-lib")
