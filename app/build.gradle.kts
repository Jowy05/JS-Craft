import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Pruebas en vivo con el motor real en emulador x86_64: -PengineTestLibs=<carpeta con x86_64/libsoulshale.so>
val engineTestLibs = project.findProperty("engineTestLibs") as String?

// Firma de release: variables de entorno JSCRAFT_* o, si faltan, keystore.properties en la raiz (ignorado por Git).
// Ver docs/FIRMA.md. Sin clave, la APK de release sale sin firmar: nunca se usa la clave de depuracion por defecto.
val signingFile = rootProject.file("keystore.properties")
val signingProps = Properties().apply {
    if (signingFile.isFile) signingFile.reader(Charsets.UTF_8).use { load(it) }
}

fun signingValue(env: String, prop: String): String? =
    providers.environmentVariable(env).orNull?.takeIf { it.isNotBlank() }
        ?: signingProps.getProperty(prop)?.takeIf { it.isNotBlank() }

val releaseStorePath = signingValue("JSCRAFT_KEYSTORE_FILE", "storeFile")
val releaseStorePassword = signingValue("JSCRAFT_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("JSCRAFT_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("JSCRAFT_KEY_PASSWORD", "keyPassword") ?: releaseStorePassword
val releaseStore = releaseStorePath?.let { rootProject.file(it) }

val releaseSigningMissing = listOfNotNull(
    "JSCRAFT_KEYSTORE_FILE / storeFile".takeIf { releaseStorePath == null },
    "JSCRAFT_KEYSTORE_PASSWORD / storePassword".takeIf { releaseStorePassword == null },
    "JSCRAFT_KEY_ALIAS / keyAlias".takeIf { releaseKeyAlias == null }
)
val releaseSigningAbsent = releaseSigningMissing.size == 3
val releaseSigningError = when {
    releaseSigningAbsent -> null
    releaseSigningMissing.isNotEmpty() -> "Firma de release incompleta. Falta: ${releaseSigningMissing.joinToString()}. Ver docs/FIRMA.md"
    releaseStore?.isFile != true -> "No existe el almacen de claves de release: $releaseStore. Ver docs/FIRMA.md"
    else -> null
}

android {
    namespace = "dev.jowy05.jscraft"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.jowy05.jscraft"
        minSdk = 29
        targetSdk = 34
        versionCode = 16
        versionName = "0.7.0"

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

    // Las pruebas en vivo dentro de la misma APK de debug: -PpruebasDentro. Un Xiaomi pide permiso en pantalla
    // por cada instalación, y así basta con uno.
    if (project.hasProperty("pruebasDentro")) {
        sourceSets {
            getByName("debug") {
                java.srcDir("src/androidTest/java")
                manifest.srcFile("src/androidTest/PruebasDentro.xml")
            }
        }
    }

    signingConfigs {
        if (!releaseSigningAbsent && releaseSigningError == null) {
            create("release") {
                storeFile = releaseStore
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
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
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

// Solo al empaquetar release: debug, tests y Lint no necesitan clave.
val checkReleaseSigning = tasks.register("checkReleaseSigning") {
    doLast {
        releaseSigningError?.let { throw GradleException(it) }
        if (releaseSigningAbsent) {
            logger.warn("AVISO: no hay clave de release. La APK saldra SIN FIRMAR y Android no dejara instalarla. Ver docs/FIRMA.md")
        }
    }
}
tasks.matching { it.name == "packageRelease" || it.name == "packageReleaseBundle" }.configureEach {
    dependsOn(checkReleaseSigning)
}

dependencies {
    // Para abrir el paquete de Java, que viene en .tar.xz. Android no trae ese formato. Sin dependencias propias, unos 60 KB en la APK.
    implementation("org.tukaani:xz:1.12")
    // Intencionalmente sin Jetpack Compose, sin Material3 ni AndroidX pesados:
    // usa unicamente el framework nativo de Android para consumo minimo de RAM (~15-25 MB PSS).
    testImplementation("junit:junit:4.13.2")
    // En los tests de JVM, el org.json de Android es un stub que siempre falla.
    testImplementation("org.json:json:20240303")
}
