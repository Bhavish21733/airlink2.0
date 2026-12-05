import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

val remoteProps = Properties().apply {
    val propsFile = rootProject.file("remote.properties")
    if (propsFile.exists()) {
        propsFile.inputStream().use { load(it) }
    }
}

val keystoreProps = Properties().apply {
    val ksFile = rootProject.file("keystore.properties")
    if (ksFile.exists()) {
        ksFile.inputStream().use { load(it) }
    }
}

fun remoteProp(key: String): String =
    (System.getenv(key)?.takeIf { it.isNotBlank() } ?: remoteProps.getProperty(key, ""))
        .trim()
        .replace("\r", "")
        .replace("\n", "")
        .replace("\"", "\\\"")

android {
    namespace = "com.airlink.transfer"
    compileSdk = 36

    defaultConfig {
        val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
        val explicitVersionName = System.getenv("AIRLINK_VERSION_NAME")?.takeIf { it.isNotBlank() }
        applicationId = "com.airlink.transfer"
        minSdk = 26
        targetSdk = 36
        versionCode = maxOf(ciRunNumber, 29)
        versionName = explicitVersionName ?: "1.0.${maxOf(ciRunNumber, 29)}"

        buildConfigField("String", "REMOTE_SIGNALING_WSS_URL", "\"${remoteProp("REMOTE_SIGNALING_WSS_URL")}\"")
        buildConfigField("String", "REMOTE_API_BASE_URL", "\"${remoteProp("REMOTE_API_BASE_URL")}\"")
        buildConfigField("String", "FIREBASE_WEB_API_KEY", "\"${remoteProp("FIREBASE_WEB_API_KEY")}\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"${remoteProp("FIREBASE_PROJECT_ID")}\"")
        buildConfigField("String", "FIREBASE_APP_ID", "\"${remoteProp("FIREBASE_APP_ID")}\"")

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("sideload") {
            dimension = "distribution"
            applicationIdSuffix = ".sideload"
            versionNameSuffix = "-sideload"
            buildConfigField("boolean", "NOTIFICATION_SYNC_SUPPORTED", "false")
            buildConfigField("boolean", "CALL_LOG_SYNC_SUPPORTED", "true")
            buildConfigField("String", "DISTRIBUTION_FLAVOR", "\"sideload\"")
        }
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "NOTIFICATION_SYNC_SUPPORTED", "true")
            buildConfigField("boolean", "CALL_LOG_SYNC_SUPPORTED", "false")
            buildConfigField("String", "DISTRIBUTION_FLAVOR", "\"play\"")
        }
    }

    fun resolveSigning(
        envPrefix: String,
        propPrefix: String,
        allowRootKeystorePropsFallback: Boolean,
        legacyEnvFallback: Boolean = false
    ): List<Any>? {
        val path = System.getenv("${envPrefix}_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
            ?: (if (legacyEnvFallback) System.getenv("AIRLINK_KEYSTORE_PATH")?.takeIf { it.isNotBlank() } else null)
            ?: keystoreProps.getProperty("${propPrefix}StoreFile")?.takeIf { it.isNotBlank() }
            ?: if (allowRootKeystorePropsFallback) keystoreProps.getProperty("storeFile")?.takeIf { it.isNotBlank() } else null
        val pass = System.getenv("${envPrefix}_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
            ?: (if (legacyEnvFallback) System.getenv("AIRLINK_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() } else null)
            ?: keystoreProps.getProperty("${propPrefix}StorePassword")?.takeIf { it.isNotBlank() }
            ?: if (allowRootKeystorePropsFallback) keystoreProps.getProperty("storePassword")?.takeIf { it.isNotBlank() } else null
        val alias = System.getenv("${envPrefix}_KEY_ALIAS")?.takeIf { it.isNotBlank() }
            ?: (if (legacyEnvFallback) System.getenv("AIRLINK_KEY_ALIAS")?.takeIf { it.isNotBlank() } else null)
            ?: keystoreProps.getProperty("${propPrefix}KeyAlias")?.takeIf { it.isNotBlank() }
            ?: if (allowRootKeystorePropsFallback) keystoreProps.getProperty("keyAlias")?.takeIf { it.isNotBlank() } else null
        val keyPass = System.getenv("${envPrefix}_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
            ?: (if (legacyEnvFallback) System.getenv("AIRLINK_KEY_PASSWORD")?.takeIf { it.isNotBlank() } else null)
            ?: keystoreProps.getProperty("${propPrefix}KeyPassword")?.takeIf { it.isNotBlank() }
            ?: if (allowRootKeystorePropsFallback) keystoreProps.getProperty("keyPassword")?.takeIf { it.isNotBlank() } else null

        if (path.isNullOrBlank() || pass.isNullOrBlank() || alias.isNullOrBlank() || keyPass.isNullOrBlank()) {
            return null
        }
        val resolvedFile = file(path)
        if (!resolvedFile.exists()) return null
        return listOf(resolvedFile, pass, alias, keyPass)
    }

    val playSigning = resolveSigning(
        envPrefix = "PLAY",
        propPrefix = "play",
        allowRootKeystorePropsFallback = true,
        legacyEnvFallback = false
    )
    val sideloadSigning = resolveSigning(
        envPrefix = "SIDELOAD",
        propPrefix = "sideload",
        allowRootKeystorePropsFallback = true,
        legacyEnvFallback = true
    )

    signingConfigs {
        if (playSigning != null) {
            create("playRelease") {
                storeFile = playSigning[0] as java.io.File
                storePassword = playSigning[1] as String
                keyAlias = playSigning[2] as String
                keyPassword = playSigning[3] as String
            }
        }
        if (sideloadSigning != null) {
            create("sideloadRelease") {
                storeFile = sideloadSigning[0] as java.io.File
                storePassword = sideloadSigning[1] as String
                keyAlias = sideloadSigning[2] as String
                keyPassword = sideloadSigning[3] as String
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Assigned per flavor inside androidComponents so Play Upload and Sideload QA keys stay strictly isolated.
            signingConfig = null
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
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = true
        textReport = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.fragment:fragment-ktx:1.8.6")

    // Jetpack Compose UI + Material 3
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Embedded HTTP Server (Ktor CIO) for Local Wi-Fi File Transfer, Streaming & Web Dashboard
    val ktorVersion = "2.3.12"
    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-cio:$ktorVersion")
    implementation("io.ktor:ktor-server-cors:$ktorVersion")

    // Google Play Billing for low-cost Pro subscription
    implementation("com.android.billingclient:billing-ktx:7.1.1")

    // QR Code generation for quick PC & Phone-to-Phone pairing
    implementation("com.google.zxing:core:3.5.3")

    // Firebase (Auth, Firestore, Cloud Messaging) for Remote Mode (BoM 35.2.0 merged KTX into main modules)
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
    implementation("com.google.firebase:firebase-messaging")

    // WebSocket Signaling & REST client
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Background boot/token sync (Android 14-16 compliant alternative to BOOT_COMPLETED dataSync FGS)
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // WebRTC P2P + TURN media & encrypted DataChannels
    implementation("io.getstream:stream-webrtc-android:1.3.10")

    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-tooling")
}

androidComponents {
    onVariants(selector().all()) { variant ->
        when (variant.name) {
            "playRelease" -> android.signingConfigs.findByName("playRelease")?.let { cfg ->
                @Suppress("DEPRECATION")
                variant.signingConfig.setConfig(cfg)
            }
            "sideloadRelease" -> android.signingConfigs.findByName("sideloadRelease")?.let { cfg ->
                @Suppress("DEPRECATION")
                variant.signingConfig.setConfig(cfg)
            }
        }
    }
}
