plugins {
    id("com.android.application") version "8.5.2"
    id("org.jetbrains.kotlin.android") version "1.9.10"
}

android {
    namespace = "com.subfay.sample"
    compileSdk = 34

    defaultConfig {
        // Use the package name of the app you set up in the Subfay dashboard and Play Console.
        applicationId = "com.example.subfay"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        // ./gradlew installDebug -PsubfayApiKey=pk_test_...
        buildConfigField("String", "SUBFAY_API_KEY", "\"${project.findProperty("subfayApiKey") ?: "pk_test_your_key_here"}\"")
        buildConfigField("String", "SUBFAY_BASE_URL", "\"${project.findProperty("subfayBaseUrl") ?: ""}\"")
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
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.3"
    }
}

dependencies {
    implementation("com.subfay:subfay-android:1.0.0")

    implementation(platform("androidx.compose:compose-bom:2023.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.8.0")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
}
