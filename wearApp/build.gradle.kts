plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

composeCompiler {
    includeTraceMarkers.set(false)
}

android {
    namespace = "com.metrolist.wear"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    defaultConfig {
        // The Wear Data Layer only links apps with the same package name and signature, so both match androidApp.
        applicationId = "com.metrolist.music"
        applicationIdSuffix = providers.gradleProperty("applicationIdSuffix").orNull
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = providers.gradleProperty("appVersion").get()
    }

    val keystorePath = System.getenv("KEYSTORE_PATH").orEmpty()
    val keystorePassword = System.getenv("KEYSTORE_PASSWORD").orEmpty()
    val signingKeyAlias = System.getenv("KEY_ALIAS").orEmpty()
    val signingKeyPassword = System.getenv("KEY_PASSWORD").orEmpty()
    val hasReleaseSigning = listOf(keystorePath, keystorePassword, signingKeyAlias, signingKeyPassword).all { it.isNotBlank() }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = File(keystorePath)
                storePassword = keystorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (hasReleaseSigning) signingConfigs["release"] else null
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        dex.useLegacyPackaging = true
        jniLibs.useLegacyPackaging = true
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
            excludes += "META-INF/CONTRIBUTORS.md"
            excludes += "META-INF/LICENSE.md"
            excludes += "lib/**"
            excludes += "google/protobuf/*.proto"
        }
    }

    lint {
        disable += "MissingTranslation"
    }
}

dependencies {
    implementation(project(":shared"))

    implementation(libs.activity)
    implementation(libs.wear.compose.foundation)
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.compose.navigation)
    implementation(libs.wear.ongoing)
    implementation(libs.wear.input)
    implementation(libs.play.services.wearable)
    implementation(libs.coroutines.play.services)
    implementation(libs.androidx.work.runtime)

    implementation(libs.koin.android)
    implementation(libs.koin.compose)

    implementation(libs.media3.common)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.datasource)
    implementation(libs.media3.ui)

    implementation(libs.coil)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coroutines.guava)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.timber)

    coreLibraryDesugaring(libs.desugaring)
}
