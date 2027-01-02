plugins {
    id("com.android.library") version "8.5.2"
    id("org.jetbrains.kotlin.android") version "1.9.25"
}
android {
    namespace = "org.nightmare.director"
    compileSdk = 35
    buildFeatures { buildConfig = false }
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
val godotVersion = providers.gradleProperty("GODOT_ANDROID_VERSION").orNull
    ?: error("Set -PGODOT_ANDROID_VERSION to the exact Godot Android export-template version")
dependencies {
    compileOnly("org.godotengine:godot:$godotVersion")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.29.0")
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.google.mlkit:pose-detection:18.0.0-beta5")
    testImplementation("junit:junit:4.13.2")
}
