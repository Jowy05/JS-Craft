plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.jowy05.jscraft"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.jowy05.jscraft"
        minSdk = 29
        targetSdk = 34
        versionCode = 10
        versionName = "0.5.2"

        if (!project.hasProperty("uiTestAllAbis")) {
            ndk {
                abiFilters += "arm64-v8a"
            }
        }
    }

    if (project.hasProperty("uiTestAllAbis")) {
        sourceSets {
            getByName("main") {
                jniLibs.setSrcDirs(emptyList<String>())
            }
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
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // Intencionalmente sin Jetpack Compose, sin Material3 ni AndroidX pesados:
    // usa unicamente el framework nativo de Android para consumo minimo de RAM (~15-25 MB PSS).
    testImplementation("junit:junit:4.13.2")
}
