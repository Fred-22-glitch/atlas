plugins {
    id("com.android.application") version "8.13.0" apply false
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
}

// Quando compilado a partir de caminho UNC/SMB no Windows, mantém intermediates em disco local
// para evitar falhas de concorrência do SMB, preservando o APK final no diretório do projeto.
if (rootDir.absolutePath.startsWith("\\\\")) {
    val localBuildRoot = File(System.getProperty("java.io.tmpdir"), "atlas-gradle-build")
    allprojects {
        layout.buildDirectory.set(File(localBuildRoot, name))
    }
}
