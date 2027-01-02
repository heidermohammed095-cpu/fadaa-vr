plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.fadaa.vr"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fadaa.vr"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    androidResources {
        // نموذج اليد وصور البيئات تنقرأ مباشرة، ما نحتاج نضغطها
        noCompress += listOf("task", "jpg")
    }
}

dependencies {
    // تتبع اليد: نموذج Google MediaPipe يشتغل على الموبايل بدون إنترنت
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
    // تثبيت الشاشات بالغرفة: يعرف مكان الموبايل بالغرفة (مو بس اتجاهه)
    implementation("com.google.ar:core:1.48.0")
}
