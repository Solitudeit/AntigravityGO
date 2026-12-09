import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Properties

plugins {
    id("com.android.application")
    id("kotlin-android")
    id("dev.flutter.flutter-gradle-plugin")
}

// versionCode from build minute (UTC+8), monotonic, never downgrades.
val buildMinute: Int = run {
    val now = ZonedDateTime.now(ZoneId.of("Asia/Shanghai"))
    (now.year - 2026) * 100_000_000 + now.monthValue * 1_000_000 +
        now.dayOfMonth * 10_000 + now.hour * 100 + now.minute
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}

android {
    namespace = "io.github.agy.app"
    compileSdk = 36

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    defaultConfig {
        applicationId = "io.github.agy.app"
        // java.nio.file symlink handling needs API 26
        minSdk = 26
        // Deliberate: API 29+ SELinux forbids exec from app data dir.
        // 28 is what lets proot run without root.
        targetSdk = 28
        versionCode = buildMinute
        versionName = "0.1.0"
    }

    signingConfigs {
        if (keystoreProps.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (keystoreProps.containsKey("storeFile")) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    packaging {
        // Real files in nativeLibraryDir: the only place SELinux lets us exec
        // a packaged binary. Without this, proot cannot start.
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += listOf(
                "**/libproot.so",
                "**/libproot-loader.so",
                "**/libtalloc.so",
                "**/libandroid-shmem.so"
            )
        }
    }

    androidResources {
        // rootfs.tar.xz is streamed by the installer; never double-compress.
        noCompress += listOf("gz", "xz", "zst", "tar")
    }

    lint {
        // targetSdk 28 is intentional; do not fail the build over it.
        disable += "ExpiredTargetSdkVersion"
        abortOnError = false
    }
}

flutter {
    source = "../.."
}

dependencies {
    // xz + tar streaming for the bundled rootfs
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
}
