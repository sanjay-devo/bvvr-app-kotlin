import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

// Release signing: environment variables first (CI), then keystore.properties (local, never committed).
//   BVVR_KEYSTORE_FILE / BVVR_KEYSTORE_PASSWORD / BVVR_KEY_ALIAS / BVVR_KEY_PASSWORD
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun signingValue(envKey: String, propKey: String): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("BVVR_KEYSTORE_FILE", "storeFile")
val releaseStorePassword = signingValue("BVVR_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("BVVR_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("BVVR_KEY_PASSWORD", "keyPassword")

// A release build must never come out unsigned or debug-signed: fail early with a clear message.
val releaseRequested = gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }
if (releaseRequested) {
    val missing = listOf(
        "BVVR_KEYSTORE_FILE" to releaseStoreFile,
        "BVVR_KEYSTORE_PASSWORD" to releaseStorePassword,
        "BVVR_KEY_ALIAS" to releaseKeyAlias,
        "BVVR_KEY_PASSWORD" to releaseKeyPassword,
    ).filter { it.second == null }.map { it.first }
    if (missing.isNotEmpty()) {
        throw GradleException(
            "Release signing is not configured. Missing: ${missing.joinToString()} " +
                "(set these environment variables or provide keystore.properties)."
        )
    }
    if (!rootProject.file(releaseStoreFile!!).isFile) {
        throw GradleException("Release keystore not found at BVVR_KEYSTORE_FILE.")
    }
}

android {
    namespace = "com.bvvr.icc"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.bvvr.icc"
        minSdk = 26
        targetSdk = 35
        versionCode = 11
        versionName = "1.0.10"
    }

    signingConfigs {
        create("release") {
            if (releaseStoreFile != null) {
                storeFile = rootProject.file(releaseStoreFile)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseStoreFile != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
        buildConfig = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // 1.0.8: Robolectric tests (notification / toast gate, boot rescheduling) need merged resources.
        unitTests.isIncludeAndroidResources = true
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// Robolectric SDK 35/36 android-all jars need a Java 21 test JVM; the build itself stays on JDK 17.
tasks.withType<Test>().configureEach {
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    maxHeapSize = "2g"
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.service)
    // 1.0.4: video recording (CameraX) and video playback (Media3)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.ui)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    // 1.0.8: JVM Android tests for SDK 34 / 35 / 36 (SDK 35+ android-all jars need a Java 21 test JVM).
    testImplementation(libs.robolectric)
}
