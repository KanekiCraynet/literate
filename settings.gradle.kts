pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        // Google mirror of Maven Central first: repo.maven.apache.org
        // rate-limits (HTTP 429) shared CI egress IPs, which failed
        // PR #143 unit tests downloading a Robolectric runtime jar.
        // The mirror serves identical artifacts; mavenCentral() stays
        // as fallback.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google mirror of Maven Central first: repo.maven.apache.org
        // rate-limits (HTTP 429) shared CI egress IPs, which failed
        // PR #143 unit tests downloading a Robolectric runtime jar.
        // The mirror serves identical artifacts; mavenCentral() stays
        // as fallback.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2") }
        mavenCentral()
    }
}

rootProject.name = "Literate"
include(":app", ":fuzz")

