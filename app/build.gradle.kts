plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.sj1873828.mediatel"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.sj1873828.mediatel"
        minSdk = 26
        targetSdk = 36
        versionCode = 10033
        versionName = "1.0.33"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        resourceConfigurations += listOf("es", "en")
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isCrunchPngs = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true }
    packaging { resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}") }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    // libVLC integrada en el paquete (reproductor interno VLC):
    // decodifica AC-3/E-AC-3/DTS/TrueHD multicanal que el
    // hardware de Fire TV no decodifica (vídeos que se veían sin
    // sonido), sin abrir VLC externo. Sustituye al decoder
    // FFmpeg de Media3 de la 1.0.30, que cerraba la app en Fire TV.
    implementation("org.videolan.android:libvlc-all:3.6.4")
    // libmpv integrada (motor MPV interno, máxima compatibilidad)
    implementation("io.github.abdallahmehiz:mpv-android-lib:0.1.12")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.github.tdlib-android:core:0.1.6")
    testImplementation("junit:junit:4.13.2")
}
