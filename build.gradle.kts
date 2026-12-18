plugins {
    id("com.android.library") version "8.5.2"
    id("org.jetbrains.kotlin.android") version "1.9.10"
    id("maven-publish")
}

android {
    namespace = "com.subfay.sdk"
    compileSdk = 34

    defaultConfig {
        minSdk = 21
        targetSdk = 34

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.3"
    }
}

dependencies {
    // Google Play Billing: the SDK runs purchases itself
    implementation("com.android.billingclient:billing:7.1.1")

    // Kotlin Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // OkHttp for networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // JSON parsing
    implementation("org.json:json:20231013")

    // Jetpack Compose (optional, for Compose helpers)
    implementation(platform("androidx.compose:compose-bom:2023.10.01"))
    implementation("androidx.compose.runtime:runtime")
    implementation("androidx.compose.foundation:foundation")

    // AndroidX Core
    implementation("androidx.core:core-ktx:1.12.0")

    // Testing
    testImplementation("junit:junit:4.13.2")
    // android.jar's org.json is a stub in local unit tests; use the real one.
    testImplementation("org.json:json:20231013")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}

publishing {
    publications {
        create<MavenPublication>("release") {
            groupId = "com.subfay"
            artifactId = "subfay-android"
            version = "2.0.0"

            afterEvaluate {
                from(components["release"])
            }

            pom {
                name.set("Subfay Android SDK")
                description.set("Android SDK for Subfay: Google Play purchases checked by Subfay, entitlements, offerings and paywall")
                url.set("https://github.com/subfay/subfay-android")

                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }

                developers {
                    developer {
                        id.set("subfay")
                        name.set("Subfay")
                        email.set("support@subfay.com")
                    }
                }

                scm {
                    connection.set("scm:git:git://github.com/subfay/subfay-android.git")
                    developerConnection.set("scm:git:ssh://github.com/subfay/subfay-android.git")
                    url.set("https://github.com/subfay/subfay-android")
                }
            }
        }
    }
}
