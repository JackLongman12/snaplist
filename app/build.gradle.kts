import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.listingprep"
    compileSdk = 35

    // CI passes -PversionCode=<run number> so each GitHub build installs over the last one.
    val buildNumber = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1

    defaultConfig {
        applicationId = "com.listingprep"
        minSdk = 33 // Built for a Galaxy S26 Ultra; no need to support old phones.
        targetSdk = 35
        versionCode = buildNumber
        versionName = "${project.findProperty("appVersion") ?: "1.0"} (build $buildNumber)"

        // The S26 Ultra is 64-bit ARM; skip native libs for other CPUs to roughly halve the APK.
        ndk { abiFilters += "arm64-v8a" }
    }

    // Release signing key comes from GitHub secrets (see .github/workflows/build.yml).
    val signingStore = System.getenv("SIGNING_STORE_FILE")?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (signingStore != null) {
            create("release") {
                storeFile = file(signingStore)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 shrinks and optimizes the code: smaller APK and noticeably smoother Compose.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures { compose = true }
    // Plain JVM unit tests (app/src/test): Android calls return defaults instead of throwing.
    testOptions { unitTests.isReturnDefaultValues = true }
    composeCompiler {
        // Lets Compose skip redrawing list rows whose item didn't change.
        stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("compose-stability.conf"))
    }
    packaging {
        jniLibs { pickFirsts += "**/libc++_shared.so" }
        // License and manifest files that several libraries (Jackson, the Claude SDK) all ship.
        resources {
            excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/INDEX.LIST")
            pickFirsts += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Built-in camera.
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.11.0")

    // On-device ML: text and barcode reading, and the phone's built-in Gemini Nano.
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0") // barcodes and QR codes, model bundled
    implementation("com.google.mlkit:genai-prompt:1.0.0-beta5") // the phone's built-in Gemini Nano (AICore)

    // Optional cloud writing with Claude (off by default; your own Anthropic API key).
    implementation("com.anthropic:anthropic-java:3.17.0")
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}
