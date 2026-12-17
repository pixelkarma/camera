plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val cameraVersion = providers.fileContents(rootProject.layout.projectDirectory.file("VERSION"))
    .asText.get().trim()
val versionParts = cameraVersion.split('.').map { it.toIntOrNull() ?: -1 }
require(versionParts.size == 3 && versionParts.all { it in 0..999 }) {
    "VERSION must use MAJOR.MINOR.PATCH with each part between 0 and 999"
}
val (major, minor, patch) = versionParts

android {
    namespace = "com.pixelkarma.camera"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pixelkarma.camera"
        minSdk = 29
        targetSdk = 35
        versionCode = major * 1_000_000 + minor * 1_000 + patch
        versionName = cameraVersion
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.compose.ui:ui:1.8.2")
    implementation("androidx.compose.foundation:foundation:1.8.2")
    implementation("io.github.google-ai-edge:litert:0.1.0")
    testImplementation("junit:junit:4.13.2")
    constraints {
        implementation("androidx.lifecycle:lifecycle-common-java8:2.8.7")
        implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.8.7")
        implementation("androidx.collection:collection:1.5.0")
        implementation("androidx.compose.material:material-ripple:1.8.2")
        implementation("androidx.compose.animation:animation:1.8.2")
    }
}
