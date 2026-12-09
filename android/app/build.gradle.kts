import java.net.URI
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun validateApiBaseUrl(rawUrl: String, allowedSchemes: Set<String>, propertyName: String): String {
    val normalized = rawUrl.trim().trimEnd('/')
    val uri = runCatching { URI(normalized) }.getOrNull()
    require(
        '"' !in normalized &&
            '\\' !in normalized &&
            uri != null &&
            uri.scheme?.lowercase() in allowedSchemes &&
            !uri.host.isNullOrBlank() &&
            uri.path.orEmpty().endsWith("/api/v1") &&
            uri.query == null &&
            uri.fragment == null,
    ) {
        "$propertyName must be a ${allowedSchemes.joinToString("/") { it.uppercase() }} URL ending in /api/v1"
    }
    return normalized
}

val debugApiBaseUrl = validateApiBaseUrl(
    rawUrl = providers.gradleProperty("careerpilotDebugApiBaseUrl")
        .orElse("http://10.0.2.2:8012/api/v1")
        .get(),
    allowedSchemes = setOf("http", "https"),
    propertyName = "careerpilotDebugApiBaseUrl",
)

val rawReleaseApiBaseUrl = providers.gradleProperty("careerpilotReleaseApiBaseUrl")
    .orElse("")
    .get()
    .trim()
    .trimEnd('/')
val releaseTaskRequested = gradle.startParameter.taskNames.any { taskName ->
    val leaf = taskName.substringAfterLast(':')
    leaf.contains("Release", ignoreCase = true) ||
        leaf in setOf("assemble", "bundle", "build", "check", "lint")
}
val releaseApiBaseUrl = if (releaseTaskRequested || rawReleaseApiBaseUrl.isNotEmpty()) {
    validateApiBaseUrl(
        rawUrl = rawReleaseApiBaseUrl,
        allowedSchemes = setOf("https"),
        propertyName = "careerpilotReleaseApiBaseUrl",
    )
} else {
    ""
}

android {
    namespace = "com.careerpilot.app"
    compileSdk = 35
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.careerpilot.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "API_BASE_URL", "\"\"")
    }

    buildTypes {
        debug {
            buildConfigField("String", "API_BASE_URL", "\"$debugApiBaseUrl\"")
            manifestPlaceholders["usesCleartextTraffic"] = "true"
        }
        release {
            isMinifyEnabled = false
            buildConfigField("String", "API_BASE_URL", "\"$releaseApiBaseUrl\"")
            manifestPlaceholders["usesCleartextTraffic"] = "false"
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
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
