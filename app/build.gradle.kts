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
        versionCode = 10030
        versionName = "1.0.30"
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
    // Decodificador de audio FFmpeg (fork de Jellyfin del
    // decoder-ffmpeg de Media3, que Google no publica en Maven):
    // sin él, vídeos grandes con audio AC-3/E-AC-3/DTS/TrueHD se
    // veían sin sonido en aparatos cuyo hardware no decodifica
    // esos códecs. DefaultRenderersFactory lo carga por reflexión
    // (androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer) con
    // EXTENSION_RENDERER_MODE_ON, como wdmedia-Android activa las
    // extensiones con PREFER + fallback de decodificador.
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("io.github.tdlib-android:core:0.1.6")
    testImplementation("junit:junit:4.13.2")
}
