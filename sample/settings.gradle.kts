// A standalone build so the SDK's own build (and JitPack) stay as they are.
// Run it from this folder: ./gradlew installDebug
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "subfay-sample"

// Builds against the SDK in this repo. In your app use the published package instead.
includeBuild("..") {
    dependencySubstitution {
        substitute(module("com.subfay:subfay-android")).using(project(":"))
    }
}
