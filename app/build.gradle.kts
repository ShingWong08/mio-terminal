plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.shingwong08.mioterminal"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"
    // Same NDK as ShingWong08/adb-for-arm64.
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "dev.shingwong08.mioterminal"
        // Android 11: Wireless Debugging, and the bundled adb is linked against API 30.
        minSdk = 30
        // Follows the newest stable platform. targetSdk >= 29 forbids execve() of files in the
        // app's own data directory, so an updated adb in filesDir is loaded through
        // /system/bin/linker64 instead (see docs/DESIGN.md section 5.5).
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"

        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.1.2"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Replaced by the CI release key in the release workflow (phase 6).
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        // Extract lib*.so to nativeLibraryDir at install time: the adb launcher and the bundled
        // adb are executables and must exist as real files there. They stay compressed in the APK.
        jniLibs.useLegacyPackaging = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
