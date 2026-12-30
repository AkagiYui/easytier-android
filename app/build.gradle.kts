plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val nativeAbi = providers.environmentVariable("ET_ANDROID_ABI").getOrElse("arm64-v8a")

require(nativeAbi in setOf("arm64-v8a", "x86_64")) { "Unsupported Android ABI" }

val nativeDir = layout.buildDirectory.dir("generated/native")
val buildCore by
    tasks.registering(Exec::class) {
        workingDir = rootDir
        inputs.dir(rootProject.file("native"))
        inputs.file(rootProject.file("scripts/native.py"))
        inputs.file(rootProject.file("scripts/tunnel.py"))
        inputs.property("abi", nativeAbi)
        outputs.dir(nativeDir.map { it.dir(nativeAbi) })
        outputs.file(layout.buildDirectory.file("generated/upstream.json"))
        commandLine("python3", "scripts/native.py")
    }

android {
    namespace = "io.github.akagiyui.easytier"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "io.github.akagiyui.easytier"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += nativeAbi }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (System.getenv("ET_KEYSTORE") != null) {
            create("distribution") {
                storeFile = file(System.getenv("ET_KEYSTORE"))
                storePassword = System.getenv("ET_STORE_PASSWORD")
                keyAlias = System.getenv("ET_KEY_ALIAS")
                keyPassword = System.getenv("ET_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("distribution")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        // The disposable CI identity must never replace the locally signed application.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }
    sourceSets["main"].jniLibs.srcDir(nativeDir)
    // su must execute the immutable helper installed by PackageManager.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            // Already stripped and hashed in scripts/native.py.
            keepDebugSymbols +=
                setOf("**/libet_android.so", "**/libettun.so", "**/libhev-socks5-tunnel.so")
        }
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

tasks.matching { it.name.endsWith("JniLibFolders") }.configureEach { dependsOn(buildCore) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.zxing:core:3.5.4")
    implementation("androidx.camera:camera-camera2:1.5.1")
    implementation("androidx.camera:camera-lifecycle:1.5.1")
    implementation("androidx.camera:camera-view:1.5.1")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
