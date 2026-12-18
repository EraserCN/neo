plugins {
    id("com.android.application") version "8.7.3"
}

val ksFile = rootProject.file("../../keystore.properties")
val ksMap: Map<String, String> = if (ksFile.exists()) {
    ksFile.readLines().mapNotNull { line ->
        val i = line.indexOf('=')
        if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
    }.toMap()
} else emptyMap()

android {
    namespace = "com.neo.tools.gmsfidohook"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.neo.tools.gmsfidohook"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (ksMap["storeFile"] != null) {
            create("release") {
                storeFile = file(ksMap["storeFile"]!!)
                storePassword = ksMap["storePassword"]
                keyAlias = ksMap["keyAlias"]
                keyPassword = ksMap["keyPassword"]
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (ksMap["storeFile"] != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
}

dependencies {
    // Compile-time-only Xposed API stubs; the real implementation is provided
    // by the LSPosed framework at runtime and must NOT be packaged.
    compileOnly(files("stubs/xposed-stubs.jar"))
}
