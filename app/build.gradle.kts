import java.io.File
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.alfredo.atlas"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.alfredo.atlas"
        minSdk = 26
        targetSdk = 35
        versionCode = 20
        versionName = "2.0.0"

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
        compose = true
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
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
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
