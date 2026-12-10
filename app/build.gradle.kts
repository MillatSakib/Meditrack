plugins {
    alias(libs.plugins.android.application)
}

// Read credentials from root `.env` (never committed) with environment variable fallback.
val dotEnvMap: Map<String, String> = mutableMapOf<String, String>().apply {
    val envFile = rootProject.file(".env")
    if (envFile.exists()) {
        envFile.readLines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isNotEmpty() && !line.startsWith("#") && line.contains("=")) {
                val eq = line.indexOf("=")
                val key = line.substring(0, eq).trim()
                var value = line.substring(eq + 1).trim()
                if ((value.startsWith("\"") && value.endsWith("\"") && value.length >= 2) ||
                    (value.startsWith("'") && value.endsWith("'") && value.length >= 2)) {
                    value = value.substring(1, value.length - 1)
                }
                if (key.isNotEmpty()) {
                    put(key, value)
                }
            }
        }
    }
}

fun envSecret(key: String, defaultValue: String = ""): String {
    val raw = dotEnvMap[key] ?: System.getenv(key) ?: defaultValue
    return raw.replace("\\", "\\\\").replace("\"", "\\\"")
}

android {
    namespace = "com.example.meditrack"
    compileSdk = 34

    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        applicationId = "com.example.meditrack"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "CLOUDFLARE_ACCOUNT_ID", "\"${envSecret("CLOUDFLARE_ACCOUNT_ID")}\"")
        buildConfigField("String", "CLOUDFLARE_API_TOKEN", "\"${envSecret("CLOUDFLARE_API_TOKEN")}\"")
        buildConfigField("String", "MONGODB_URI", "\"${envSecret("MONGODB_URI")}\"")
        buildConfigField("String", "MONGODB_DATABASE", "\"${envSecret("MONGODB_DATABASE", "meditrack")}\"")
        buildConfigField("String", "MONGODB_FALLBACK_HOSTS", "\"${envSecret("MONGODB_FALLBACK_HOSTS")}\"")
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
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.constraintlayout)
    implementation(libs.material)
    implementation(libs.biometric)
    implementation(libs.mlkit.text.recognition)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303")
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}