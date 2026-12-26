plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val xpVersionName: String = (project.findProperty("xpairVersionName") as String?) ?: "0.1.0"
val xpVersionCode: Int = ((project.findProperty("xpairVersionCode") as String?) ?: "1").toInt()

android {
    namespace = "com.el5hatib.xpair"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.el5hatib.xpair"
        minSdk = 26
        targetSdk = 34
        versionCode = xpVersionCode
        versionName = xpVersionName
    }

    signingConfigs {
        create("release") {
            storeFile = file("../../keystore/xpair-release.jks")
            storePassword = "xpair-release"
            keyAlias = "xpair"
            keyPassword = "xpair-release"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
