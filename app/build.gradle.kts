plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Pruebas en vivo con el motor real en emulador x86_64: -PengineTestLibs=<carpeta con x86_64/libsoulshale.so>
val engineTestLibs = project.findProperty("engineTestLibs") as String?

android {
    namespace = "dev.jowy05.jscraft"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.jowy05.jscraft"
        minSdk = 29
        targetSdk = 34
        versionCode = 11
        versionName = "0.5.3"

        testInstrumentationRunner = "dev.jowy05.jscraft.live.EngineLiveRunner"

        if (engineTestLibs != null) {
            ndk {
                abiFilters += "x86_64"
            }
        } else if (!project.hasProperty("uiTestAllAbis")) {
            ndk {
                abiFilters += "arm64-v8a"
            }
        }
    }

    if (engineTestLibs != null) {
        sourceSets {
            getByName("main") {
                jniLibs.setSrcDirs(listOf(engineTestLibs))
            }
        }
    } else if (project.hasProperty("uiTestAllAbis")) {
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

    buildFeatures {
        buildConfig = true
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
    // En los tests de JVM, el org.json de Android es un stub que siempre falla.
    testImplementation("org.json:json:20240303")
}
