rootProject.name = "LeoAndroidBaseUtil"

// https://developer.android.com/studio/build?hl=zh-cn#settings-file
pluginManagement {
    /**
     * The pluginManagement {repositories {...}} block configures the
     * repositories Gradle uses to search or download the Gradle plugins and
     * their transitive dependencies. Gradle pre-configures support for remote
     * repositories such as JCenter, Maven Central, and Ivy. You can also use
     * local repositories or define your own remote repositories. The code below
     * defines the Gradle Plugin Portal, Google's Maven repository,
     * and the Maven Central Repository as the repositories Gradle should use to
     * look for its dependencies.
     */
    repositories {
        // Try domestic mirrors before the upstream plugin repositories.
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

        gradlePluginPortal()
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }

    // resolutionStrategy {
    //     eachPlugin {
    //         // println("id=${requested.id.id} version=${requested.version}
    //         // namespace=${requested.id.namespace}")
    //         // when (requested.id.id) {
    //         //     "com.android.application",
    //         //     "com.android.library",
    //         //     "com.android.dynamic-feature" -> {
    //         //         val agpCoordinates: String by settings
    //         //         useModule(agpCoordinates)
    //         //     }
    //         //     "androidx.navigation.safeargs.kotlin" -> {
    //         //         val navigationCoordinates: String by settings
    //         //         useModule(navigationCoordinates)
    //         //     }
    //         //     "de.mannodermaus.android-junit5" -> {
    //         //         val androidJunit5Coordinates: String by settings
    //         //         useModule(androidJunit5Coordinates) // navigationVersion
    //         //     }
    //         // }
    //     }
    // }
}

dependencyResolutionManagement {
    /**
     * The dependencyResolutionManagement {repositories {...}}
     * block is where you configure the repositories and dependencies used by
     * all modules in your project, such as libraries that you are using to
     * create your application. However, you should configure module-specific
     * dependencies in each module-level build.gradle file. For new projects,
     * Android Studio includes Google's Maven repository and the
     * Maven Central Repository by default,
     * but it does not configure any dependencies (unless you select a
     * template that requires some).
     */
    @Suppress("UnstableApiUsage")
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    @Suppress("UnstableApiUsage")
    repositories {
        // Missing metadata falls through; incomplete mirrors can use upstream artifact files.
        maven("https://maven.aliyun.com/repository/google") {
            artifactUrls("https://dl.google.com/dl/android/maven2/")
        }
        maven("https://maven.aliyun.com/repository/central") {
            artifactUrls("https://repo.maven.apache.org/maven2/")
        }
        maven("https://maven.aliyun.com/repository/public") {
            content { includeGroup("com.tencent.mars") }
        }
        maven("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/") {
            content {
                includeGroup("com.leovp.android")
                includeGroup("io.karn")
                includeGroupByRegex("com\\.github\\..+")
            }
            artifactUrls("https://jitpack.io")
        }

        google()
        mavenCentral()
        maven("https://jitpack.io")
        maven("https://oss.sonatype.org/content/repositories/snapshots/")
    }
}

// https://docs.gradle.org/7.0/release-notes.html
// Type-safe project accessors
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

include(
    ":log",
    ":pref",
    ":http",
    ":floatview",
    ":demo",
    ":demo-dex",
    ":screencapture",
    ":basenetty",
    ":androidbase",
    ":android-restricted",
    ":camera2live",
    ":camerax",
    ":audio",
    ":adpcm-ima-qt-codec",
    ":h264-hevc-decoder",
    ":adpcm-ima-qt-codec-h264-hevc-decoder",
    ":draw-on-screen",
    ":aidl-client",
    ":ffmpeg-javacpp",
    ":circle-progressbar",
    ":dex",
    ":yuv",
    ":jpeg",
    ":opengl",
    ":nfc",

    ":lib-bytes",
    ":lib-json",
    ":lib-compress",
    ":lib-image",
    ":lib-exif",
    ":lib-network",
    ":lib-reflection",
    ":lib-common-android",
    ":lib-common-kotlin",
    ":lib-mvvm",
    ":lib-compose"
    // ":ffmpeg-sdk"
)
