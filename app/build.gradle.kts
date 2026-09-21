plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "com.v1b3.hrsl"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.v1b3.hrsl"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.addAll(setOf("arm64-v8a", "armeabi-v7a", "x86_64"))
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
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("Boolean", "IS_HARDENED_SECURITY", "true")
            buildConfigField("Boolean", "ENABLE_DEV_LOGGING", "false")
            buildConfigField("Boolean", "DEV_BYPASS_AUTH", "false")
            resValue("string", "app_name", "HRSL")
        }
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-dev"
            buildConfigField("Boolean", "IS_HARDENED_SECURITY", "false")
            buildConfigField("Boolean", "ENABLE_DEV_LOGGING", "true")
            buildConfigField("Boolean", "DEV_BYPASS_AUTH", "true")
            resValue("string", "app_name", "HRSL Debug")
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api"
        )
    }
}

dependencies {
    // Jetpack Compose BOM
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Navigation & Lifecycle
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // AndroidX Media3 (ExoPlayer) & NextLib FFmpeg Decoders
    val media3Version = "1.9.3"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version")
    implementation("androidx.media3:media3-exoplayer-dash:$media3Version")
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version")
    implementation("io.github.anilbeesetti:nextlib-media3ext:1.9.3-0.12.0")
    // Image loading
    implementation("io.coil-kt:coil-compose:2.7.0")

    // Networking, HTML parsing & Coroutines
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jsoup:jsoup:1.18.3")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // CloudStream Core API (MainAPI, APIHolder, ExtractorLink, Plugin runtime)
    implementation("com.lagradost.api:library-android:1.0.1")

    // AppCompat required by CNCVerse plugin context cast
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Jackson JSON mapper required by CNCVerse plugin
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.13.1")

    // Explicit NiceHttp 0.4.18 required by precompiled DEX plugins
    implementation("com.github.Blatzar:NiceHttp:0.4.18")

    // Ktor HTTP required by FourKHDHub and CloudStream extractors
    implementation("io.ktor:ktor-http:3.5.0")
}
