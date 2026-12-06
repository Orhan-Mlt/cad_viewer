plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val occtDir: String = (project.findProperty("occtDir") as String?) ?: "${rootDir}/occt-install"
val dwgDir: String = (project.findProperty("dwgDir") as String?) ?: "${rootDir}/dwg-install"
val abiList: List<String> = ((project.findProperty("abis") as String?) ?: "arm64-v8a").split(",").map { it.trim() }
val ndkVer: String? = project.findProperty("ndkVersion") as String?
val vCode: Int = ((project.findProperty("versionCode") as String?) ?: "1").toInt()

android {
    namespace = "com.orhan.cadviewer"
    compileSdk = 35
    if (ndkVer != null) ndkVersion = ndkVer

    defaultConfig {
        applicationId = "com.orhan.cadviewer"
        minSdk = 26
        targetSdk = 35
        versionCode = vCode
        versionName = "0.1.$vCode"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                arguments += listOf("-DOCCT_ROOT=$occtDir", "-DDWG_ROOT=$dwgDir", "-DANDROID_STL=c++_static")
            }
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include(*abiList.toTypedArray())
            isUniversalApk = false
        }
    }

    signingConfigs {
        create("sabit") {
            storeFile = file("../keystore/cadviewer.jks")
            storePassword = "cadviewer"
            keyAlias = "cadviewer"
            keyPassword = "cadviewer"
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("sabit")
        }
        getByName("debug") {
            signingConfig = signingConfigs.getByName("sabit")
        }
    }
    testBuildType = "release"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    sourceSets {
        getByName("androidTest") {
            assets.srcDirs("../testdata")
        }
    }
    packaging {
        jniLibs { useLegacyPackaging = false }
    }
}

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")
}
