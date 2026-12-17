pluginManagement {
    repositories {
        maven("https://maven.aliyun.com/repository/google") {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
            artifactUrls("https://dl.google.com/dl/android/maven2/")
        }
        maven("https://maven.aliyun.com/repository/central") {
            artifactUrls("https://repo.maven.apache.org/maven2/")
        }
        maven("https://maven.aliyun.com/repository/gradle-plugin") {
            artifactUrls("https://plugins.gradle.org/m2/")
        }

        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // This fixture must consume the modules published by verify.sh first.
        mavenLocal()
        maven("https://maven.aliyun.com/repository/google") {
            artifactUrls("https://dl.google.com/dl/android/maven2/")
        }
        maven("https://maven.aliyun.com/repository/central") {
            artifactUrls("https://repo.maven.apache.org/maven2/")
        }
        maven("https://maven.aliyun.com/repository/public") {
            content { includeGroup("com.tencent.mars") }
        }

        google()
        mavenCentral()
    }
}

rootProject.name = "ffmpeg-runtime-consumer-test"
include(":app")
