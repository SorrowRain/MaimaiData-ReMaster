import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
}

val localPropertiesFile = rootProject.file("local.properties")
val localProperties = Properties().apply {
    if (localPropertiesFile.exists()) {
        FileInputStream(localPropertiesFile).use { load(it) }
    }
}

fun resolveBuildProperty(key: String, envKey: String): String {
    val fromLocal = localProperties.getProperty(key)?.trim().orEmpty()
    if (fromLocal.isNotEmpty()) return fromLocal
    return System.getenv(envKey)?.trim().orEmpty()
}

fun escapeBuildConfigLiteral(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

val edgeServiceBaseUrl = resolveBuildProperty("edgeService.baseUrl", "EDGE_SERVICE_BASE_URL")
val edgePublicKeyK1 = resolveBuildProperty("edgeService.publicKeyK1", "EDGE_PUBLIC_KEY_K1")
val edgePublicKeyK2 = resolveBuildProperty("edgeService.publicKeyK2", "EDGE_PUBLIC_KEY_K2")
val appDisplayName = "Starfold"

android {
    namespace = "dev.sorrowrain.starfold"
    compileSdk = 35
    sourceSets.getByName("main").assets.srcDir("../../shared_archive")

    defaultConfig {
        // Keep the installed app identity so existing users can upgrade in place.
        applicationId = "dev.sorrowrain.maimaidata"
        minSdk = 26
        targetSdk = 35
        versionCode = 16
        versionName = "1.3.0"

        // Keep the launcher label, share credits and exported filenames in sync.
        resValue("string", "app_name", appDisplayName)
        buildConfigField("String", "APP_NAME", "\"$appDisplayName\"")

        buildConfigField("String", "EDGE_SERVICE_BASE_URL", "\"${escapeBuildConfigLiteral(edgeServiceBaseUrl)}\"")
        buildConfigField("String", "EDGE_PUBLIC_KEY_K1", "\"${escapeBuildConfigLiteral(edgePublicKeyK1)}\"")
        buildConfigField("String", "EDGE_PUBLIC_KEY_K2", "\"${escapeBuildConfigLiteral(edgePublicKeyK2)}\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                val storePath = keystoreProperties.getProperty("storeFile")
                if (!storePath.isNullOrBlank()) {
                    storeFile = rootProject.file(storePath)
                }
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        debug {
            val host = resolveBuildProperty("syncService.host", "SYNC_SERVICE_HOST")
            val key = resolveBuildProperty("syncService.accessKey", "SYNC_SERVICE_ACCESS_KEY")
            buildConfigField("String", "SYNC_SERVICE_HOST", "\"${escapeBuildConfigLiteral(host)}\"")
            buildConfigField("String", "SYNC_SERVICE_ACCESS_KEY", "\"${escapeBuildConfigLiteral(key)}\"")
        }
        release {
            // Ship only public Edge configuration. The legacy backend key is for local debugging.
            buildConfigField("String", "SYNC_SERVICE_HOST", "\"\"")
            buildConfigField("String", "SYNC_SERVICE_ACCESS_KEY", "\"\"")
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSigning = signingConfigs.findByName("release")
            if (releaseSigning != null && releaseSigning.storeFile?.exists() == true) {
                signingConfig = releaseSigning
            }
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.sqlite.framework)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.browser)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(libs.kotlinx.coroutines.test)
}
