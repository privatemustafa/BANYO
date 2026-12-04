plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.mustafagumus.colorby"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.mustafagumus.colorby"
        minSdk = 29
        targetSdk = 34
        versionCode = runNumber
        versionName = "1.$runNumber"
    }
    signingConfigs {
        create("cbm") {
            storeFile = file("cbm.keystore")
            storePassword = "colorby"
            keyAlias = "cbm"
            keyPassword = "colorby"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("cbm") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("html") }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.webkit:webkit:1.11.0")
}
