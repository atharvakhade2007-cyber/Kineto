import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Single source of truth for the app version. This value becomes BuildConfig.VERSION_NAME,
// which AppVersion.kt exposes to every UI screen as "v" + VERSION_NAME (header and
// Settings both read AppVersion.label). Release version follows the latest git tag
// (v1.3.0 -> 1.3.0), with a property override (-PkinetoVersionName=...) and a safe
// fallback when git is unavailable. Never hardcode a version string in the UI: tag the
// release and rebuild so BuildConfig, header and Settings move together.
val releaseVersionName: String = run {
    val fromProperty = (findProperty("kinetoVersionName") as String?)
        ?.trim()
        ?.removePrefix("v")
        ?.takeIf { it.isNotEmpty() }
    if (fromProperty != null) {
        fromProperty
    } else {
        val fromGit = try {
            val process = ProcessBuilder("git", "describe", "--tags", "--abbrev=0")
                .directory(rootProject.projectDir)
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val exit = process.waitFor()
            if (exit == 0 && output.isNotEmpty()) output.removePrefix("v") else null
        } catch (e: Exception) {
            null
        }
        fromGit?.takeIf { it.isNotEmpty() } ?: "1.0.0"
    }
}

// Release signing credentials come from environment variables first, then from a
// local untracked keystore.properties file. Nothing secret lives in this file.
val keystorePropertiesFile = listOf(
    rootProject.file("keystore.properties"),
    project.file("keystore.properties")
).firstOrNull { it.exists() }
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile != null) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}
val signingCredential: (String, String) -> String? = { envName, propertyName ->
    System.getenv(envName)?.trim()?.takeIf { it.isNotEmpty() }
        ?: keystoreProperties.getProperty(propertyName)?.trim()?.takeIf { it.isNotEmpty() }
}
val releaseStoreFilePath = signingCredential("KINETO_STORE_FILE", "storeFile")
val releaseStorePassword = signingCredential("KINETO_STORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingCredential("KINETO_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingCredential("KINETO_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = !releaseStoreFilePath.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.example.kineto"
    compileSdk = 34
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.example.kineto"
        minSdk = 24
        targetSdk = 34
        versionCode = 3
        versionName = releaseVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = rootProject.file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        // Required by the Nearby Connections library.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // The release badge in the app header reads the version from here.
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.3"
    }

    packaging {
        // Keep every native library uncompressed and 16 KB page aligned.
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += setOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt"
            )
        }
    }

    lint {
        // Report these checks as warnings only. They never block the build.
        warningsAsErrors = false
        abortOnError = false
        checkReleaseBuilds = false
        enable += setOf(
            "UnusedResources",
            "ContentDescription",
            "HardcodedText"
        )
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.0.4")

    // Embedded Ktor server for local / USB tethering file sharing.
    // 2.3.10+ fixes CIO uploads larger than 2 GiB (KTOR-6851).
    implementation("io.ktor:ktor-server-core:2.3.13")
    implementation("io.ktor:ktor-server-cio:2.3.13")

    // QR code generation for the pairing link
    implementation("com.google.zxing:core:3.5.2")

    // In-app QR scanner: CameraX preview + lightweight Play Services ML Kit barcode reading
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("com.google.android.gms:play-services-mlkit-barcode-scanning:18.3.1")

    // Phone-to-phone transfers over Google's Nearby Connections API
    implementation("com.google.android.gms:play-services-nearby:19.3.0")

    // Coroutines (Android main dispatcher)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // Activity + Jetpack Compose
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.compose.ui:ui:1.5.3")
    implementation("androidx.compose.ui:ui-graphics:1.5.3")
    implementation("androidx.compose.ui:ui-tooling-preview:1.5.3")
    implementation("androidx.compose.material3:material3:1.2.0")

    // Nearby Connections pulls in an old fragment artifact. The Activity Result APIs
    // that the app registers need 1.3.0 or newer, so pin it here.
    implementation("androidx.fragment:fragment:1.6.2")

    // Lifecycle & ViewModel
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.0")
    implementation("androidx.core:core-ktx:1.13.0")

    // Background GitHub release checks
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // Focused JVM unit tests for pure logic and header rewrites.
    testImplementation("junit:junit:4.13.2")

    // Instrumented Compose UI tests for the preview flow. They run on a device.
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.5.3")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.5.3")
}
