import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// NeoApp exposes the plugin APK as Gecko's resource://android/ package.
val readerAssetsDir = layout.buildDirectory.dir("generated/readerAssets")
val syncReaderAssets by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/assets")) { include("reader/**") }
    into(readerAssetsDir)
}
tasks.named("preBuild") { dependsOn(syncReaderAssets) }

android {
    namespace = "com.neo.browser.gecko"
    compileSdk = 35
    sourceSets.getByName("main").assets.srcDir(readerAssetsDir)

    defaultConfig {
        applicationId = "com.neo.browser.gecko"
        minSdk = 27
        targetSdk = 35
        versionCode = 19
        versionName = "1.0.19"

        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    val keystorePropsFile = rootProject.file("keystore.properties")
    val keystoreProps = Properties().apply {
        if (keystorePropsFile.exists()) {
            keystorePropsFile.inputStream().use { load(it) }
        }
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (keystorePropsFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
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

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    compileOnly(project(":engine-api"))
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:140.0.20250707120347") {
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
        exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib-common")
    }
}
