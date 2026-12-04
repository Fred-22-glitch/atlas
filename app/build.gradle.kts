import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.alfredo.atlas"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.alfredo.atlas"
        minSdk = 26
        targetSdk = 35
        versionCode = 10
        versionName = "1.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
}

if (rootDir.absolutePath.startsWith("\\\\")) {
    tasks.configureEach {
        if (name == "assembleDebug") {
            doLast {
                val builtApk = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
                val projectApkDir = File(projectDir, "build/outputs/apk/debug")
                if (builtApk.exists()) {
                    projectApkDir.mkdirs()
                    builtApk.copyTo(File(projectApkDir, "app-debug.apk"), overwrite = true)
                }
            }
        }
        if (name == "testDebugUnitTest") {
            doLast {
                val builtResults = layout.buildDirectory.dir("test-results/testDebugUnitTest").get().asFile
                val projectResultsDir = File(projectDir, "build/test-results/testDebugUnitTest")
                if (builtResults.exists()) {
                    projectResultsDir.mkdirs()
                    builtResults.listFiles()?.filter { it.isFile && it.name.endsWith(".xml") }?.forEach { xml ->
                        xml.copyTo(File(projectResultsDir, xml.name), overwrite = true)
                    }
                }
            }
        }
    }
}
