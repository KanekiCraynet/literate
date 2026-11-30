import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val supabaseUrl = (System.getenv("SUPABASE_URL") ?: localProps.getProperty("SUPABASE_URL") ?: "").trim()
val supabaseAnonKey = (System.getenv("SUPABASE_ANON_KEY") ?: localProps.getProperty("SUPABASE_ANON_KEY") ?: "").trim()
val googleWebClientId = (System.getenv("GOOGLE_WEB_CLIENT_ID") ?: localProps.getProperty("GOOGLE_WEB_CLIENT_ID") ?: "").trim()

android {
    namespace = "com.literate.novel"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.literate.novel"
        minSdk = 24
        targetSdk = 34
        versionCode = project.findProperty("versionCode")?.toString()?.toIntOrNull() ?: 4
        versionName = project.findProperty("versionName")?.toString()?.takeIf { it.isNotBlank() } ?: "1.0.3"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        resourceConfigurations += listOf("en", "in")
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"$googleWebClientId\"")
    }

    signingConfigs {
        create("release") {
            storeFile = file("literate-release.jks")
            storePassword = System.getenv("LITERATE_STORE_PASS") ?: "Literate2026!"
            keyAlias = "literate_release"
            keyPassword = System.getenv("LITERATE_KEY_PASS") ?: "Literate2026!"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    kotlinOptions {
        jvmTarget = "21"
    }
    configurations.all {
        resolutionStrategy.force("org.jetbrains.kotlin:kotlin-reflect:2.0.20")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeCompiler {
        enableStrongSkippingMode = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.kotlin_module",
                "/META-INF/versions/**",
                "DebugProbesKt.bin"
            )
        }
    }
}

dependencies {
    // ML Kit Translate 17.0.3 (latest) still depends on OkHttp 3.0.0 /
    // Okio 1.6.0, both with known CVEs (GHSA-3cqm-mf7h-prrj,
    // GHSA-4hc2-jh7r-wrc3, GHSA-w33c-445m-f8w7). Force the patched
    // versions; OkHttp 4.12.0 was built against Okio 3.6.0.
    constraints {
        implementation("com.squareup.okhttp3:okhttp:4.12.0")
        implementation("com.squareup.okio:okio:3.6.0")
    }

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")

    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("com.google.android.gms:play-services-auth:21.2.0")
}
