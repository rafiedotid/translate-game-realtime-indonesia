plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "app.lensora"
    compileSdk = 34
    defaultConfig {
        applicationId = "app.lensora"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.4"
        // Bahasa UI cuma Indonesia/Inggris, locale library lain dibuang.
        resourceConfigurations += listOf("en", "in")
    }
    // APK dipisah per arsitektur supaya library native arsitektur lain
    // tidak ikut terbawa. HP 64-bit pakai arm64, HP lama 32-bit armeabi.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Ditandatangani kunci debug supaya APK release tetap bisa
            // diinstall langsung dan menimpa versi sebelumnya.
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        resources.excludes += setOf(
            "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*",
            "META-INF/*.kotlin_module", "kotlin/**", "DebugProbesKt.bin"
        )
    }
}
dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("com.google.android.material:material:1.12.0")
    // OCR unbundled: model diunduh Play services sekali saat pertama
    // dipakai, tidak nempel di APK. Performa sama sesudah model siap.
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.2")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-japanese:16.0.2")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-korean:16.0.2")
    implementation("com.google.android.gms:play-services-mlkit-text-recognition-chinese:16.0.2")
    implementation("com.google.mlkit:translate:17.0.3")
}
