plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "edu.aub.helpagent"
    compileSdk = 36

    defaultConfig {
        applicationId = "edu.aub.helpagent"
        minSdk = 29
        targetSdk = 36
        versionCode = 5
        versionName = "1.0.4"
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "DEBUG_DRAWER", "true")
        }
        release {
            isMinifyEnabled = false
            // Same key as the debug builds already installed on the team's phones, so the release
            // installs over them as an update (the key stays on the build machine, never in the repo).
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "DEBUG_DRAWER", "false")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1", "META-INF/INDEX.LIST")
    }
    // The LLM model (.task) is NOT bundled; see README for adb push instructions.
    androidResources { noCompress += listOf("task", "map", "onnx") }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.mediapipe.tasks.genai)
    // Image classes (MPImage) for sending a photo to a vision-capable model.
    implementation(libs.mediapipe.tasks.core)
    implementation(libs.zxing.core)
    // The decision model (ml/): ONNX Runtime runs assets/decision/model.int8.onnx offline.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    // Offline street map (OpenStreetMap data in assets/maps/*.map, drawn on the phone; no network).
    implementation("org.mapsforge:mapsforge-core:0.25.0")
    implementation("org.mapsforge:mapsforge-map:0.25.0")
    implementation("org.mapsforge:mapsforge-map-reader:0.25.0")
    implementation("org.mapsforge:mapsforge-themes:0.25.0")
    implementation("org.mapsforge:mapsforge-map-android:0.25.0")
    implementation("com.caverock:androidsvg:1.4")
    implementation(libs.nanohttpd)
    implementation(libs.nanohttpd.websocket)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Rule: no network calls. MediaPipe brings in Google's Data Transport library, which sends usage logs to
// Google. Only MediaPipe's camera/audio tasks use it (TasksStatsProtoLogger -> RemoteLoggingClient); the
// on-device model (tasks-genai) and MPImage do not, so it is left out of the app entirely.
configurations.configureEach {
    exclude(group = "com.google.android.datatransport")
}

// Fails the build if any library brings telemetry or analytics back in.
val checkNoTelemetry by tasks.registering {
    val components = configurations.named("debugRuntimeClasspath").map { c -> c.incoming.resolutionResult.allComponents.map { it.id.displayName } }
    doLast {
        val banned = listOf("datatransport", "firebase-analytics", "firebase-crashlytics", "play-services-measurement", "firebase-installations")
        val found = components.get().filter { id -> banned.any { it in id } }
        if (found.isNotEmpty()) throw GradleException("Telemetry libraries must not be in the app (no network calls): $found")
    }
}
tasks.named("preBuild") { dependsOn(checkNoTelemetry) }
