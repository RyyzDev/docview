import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    id("com.android.application")
}

android {
    namespace = "com.ryyz.docview"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ryyz.docview"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val signingProps = Properties().apply {
                val propFile = file("signing.properties")
                if (propFile.exists()) propFile.inputStream().use { load(it) }
            }
            val ksPath = System.getenv("DOCVIEW_KEYSTORE")
                ?: signingProps.getProperty("storeFile")
                ?: "docview-release.jks"
            val storePass = System.getenv("DOCVIEW_STORE_PASSWORD")
                ?: signingProps.getProperty("storePassword")
            val alias = System.getenv("DOCVIEW_KEY_ALIAS")
                ?: signingProps.getProperty("keyAlias")
                ?: "docview"
            val keyPass = System.getenv("DOCVIEW_KEY_PASSWORD")
                ?: signingProps.getProperty("keyPassword")
            val ksFile = file(ksPath)
            if (ksFile.exists() && !storePass.isNullOrBlank() && !keyPass.isNullOrBlank()) {
                signingConfig = signingConfigs.create("release") {
                    storeFile = ksFile
                    storePassword = storePass
                    keyAlias = alias
                    keyPassword = keyPass
                }
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/LICENSE.md",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt",
                "META-INF/NOTICE.md",
                "META-INF/INDEX.LIST",
                "META-INF/versions/*/OSGI-INF/MANIFEST.MF",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1"
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Legacy OLE2 (.doc/.xls/.ppt) and POIFS/encryption support only (no poi-ooxml).
    implementation("org.apache.poi:poi:5.4.1")
    implementation("org.apache.poi:poi-scratchpad:5.4.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
}
