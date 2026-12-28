plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.raven.personalcleaner"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.raven.personalcleaner"
        minSdk = 30
        targetSdk = 34
        versionCode = 5
        versionName = "2.1.1"
    }
    signingConfigs {
        create("release") {
            // The key is unlocked in GitHub Actions from signing/release.keystore.enc
            // with the SIGNING_PASS secret. No password lives in the code.
            storeFile = file("release.keystore")
            storePassword = System.getenv("SIGNING_PASS")
            keyAlias = "personalcleaner"
            keyPassword = System.getenv("SIGNING_PASS")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
dependencies {
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
