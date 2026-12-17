plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.workshopdl"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.workshopdl"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/DEPENDENCIES"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/versions/**/OSGI-INF/MANIFEST.MF"
            excludes += "/META-INF/*.kotlin_module"
            excludes += "/META-INF/versions/9/module-info.class"
            excludes += "/META-INF/io.netty.versions.properties"
            excludes += "/META-INF/native-image/**"
            excludes += "/META-INF/LICENSE*"
            excludes += "/META-INF/NOTICE*"
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Client Steam (connexion anonyme pour le test)
    implementation("in.dragonbra:javasteam:1.8.0")

    // Téléchargement des items "depot" (module officiel de JavaSteam)
    implementation("in.dragonbra:javasteam-depotdownloader:1.8.0")
    implementation("com.squareup.okio:okio:3.9.1")

    // Sur Android, JavaSteam cherche BouncyCastle (org.bouncycastle...) pour son chiffrement
    // (déchiffrement des manifests) et ne l'embarque pas lui-même.
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")

    // Les chunks de Steam sont compressés en Zstd. JavaSteam ne l'embarque pas (compileOnly).
    // Sur Android il faut la variante AAR, qui contient les bibliothèques natives.
    implementation("com.github.luben:zstd-jni:1.5.6-4@aar")

    // Les manifests et certains chunks sont compressés en LZMA (format "VZip"). Même principe.
    implementation("org.tukaani:xz:1.10")
}
