plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "ru.enot.calllock"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.enot.calllock"
        minSdk = 24
        targetSdk = 30
        versionCode = 3
        versionName = "0.3"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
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
}

// Приложение намеренно не использует AndroidX и вообще никаких сторонних
// библиотек — только классы фреймворка Android. Так APK получается около
// 1 МБ, что важно для Android 11 Go Edition с 2 ГБ ОЗУ.
dependencies {
}
