plugins {
    id("com.android.library") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
}
android {
    namespace = "com.abrah.nightmare.bridge.verification"
    compileSdk = 35
    defaultConfig { minSdk = 31 }
    sourceSets {
        getByName("main") {
            java.srcDir("../../app/src/main/java")
            java.setIncludes(listOf(
                "**/DirectorBridgeClient.kt",
                "**/DirectorBridgeSession.kt",
                "**/DirectorWifiDirectPeer.kt",
                "**/DirectorPhoneConnection.kt"
            ))
            manifest.srcFile("src/main/AndroidManifest.xml")
        }
        getByName("test") {
            java.srcDir("../../app/src/test/java")
            java.setIncludes(listOf("**/DirectorBridgeClientTest.kt"))
        }
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
