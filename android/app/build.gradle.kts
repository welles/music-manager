plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// CI passes the version: versionCode = commits that changed android/, versionName = the last of them (short hash).
// Every build of main is a release; the server image brings the APK along and the app updates itself from there.
val appVersionCode = (findProperty("versionCode") as String?)?.toInt() ?: 1
val appVersionName = (findProperty("versionName") as String?) ?: "dev"

// Release signing from the environment (CI secrets); without it the release build stays unsigned.
val keystoreFile = System.getenv("MM_KEYSTORE_FILE")?.let(::file)?.takeIf { it.exists() }

android {
    namespace = "dev.welles.musicmanager"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.welles.musicmanager"
        minSdk = 37
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (keystoreFile != null) {
            create("release") {
                storeFile = keystoreFile
                storePassword = System.getenv("MM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MM_KEY_ALIAS")
                keyPassword = System.getenv("MM_KEY_PASSWORD")
            }
        }
    }

    // Two ways out: "selfhosted" is the APK the server image brings along, which updates itself from the server;
    // "play" is the bundle for Google Play, which updates it there. Play does not allow an app to install its own
    // updates, so that build has no self-update and none of its permissions (src/play/AndroidManifest.xml).
    flavorDimensions += "distribution"
    productFlavors {
        create("selfhosted") {
            dimension = "distribution"
            isDefault = true
            buildConfigField("boolean", "SELF_UPDATE", "true")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "SELF_UPDATE", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(project(":core:api"))
    implementation(project(":core:ui"))
    implementation(project(":feature:update"))
    implementation(project(":feature:player"))
    implementation(project(":feature:library"))
    implementation(project(":feature:admin"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.code.scanner)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.media3.session)
    androidTestImplementation(libs.androidx.media.compat)
    androidTestImplementation(libs.kotlinx.coroutines.guava)
}
