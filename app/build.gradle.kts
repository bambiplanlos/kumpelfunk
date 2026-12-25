import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.compose")
}

kotlin { jvmToolchain(21) }

fun properties(file: File) = Properties().apply { if (file.isFile) file.inputStream().use(::load) }

// Firebase-Datei und Ort des Signierschlüssels stehen nur auf diesem PC, nicht im Git.
val local = properties(rootProject.file("local.properties"))
@Suppress("UNCHECKED_CAST")
val firebase: Map<String, String> = File(local.getProperty("kumpelfunk.firebase", "fehlt")).takeIf { it.isFile }?.let {
    val json = groovy.json.JsonSlurper().parse(it) as Map<String, Any>
    val project = json["project_info"] as Map<String, String>
    val client = (json["client"] as List<Map<String, Any>>).first()
    mapOf(
        "FIREBASE_PROJECT" to project.getValue("project_id"),
        "FIREBASE_SENDER" to project.getValue("project_number"),
        "FIREBASE_APP" to (client["client_info"] as Map<String, String>).getValue("mobilesdk_app_id"),
        "FIREBASE_KEY" to (client["api_key"] as List<Map<String, String>>).first().getValue("current_key"),
    )
}.orEmpty()
val signing = properties(File(local.getProperty("kumpelfunk.signing", "fehlt")))

// -Pr8Tests: Gerätetests gegen den verkleinerten Prüf-Build statt gegen die Entwicklungsversion.
val r8Tests = providers.gradleProperty("r8Tests").isPresent

android {
    if (r8Tests) testBuildType = "r8"
    namespace = "de.kumpelfunk.app"
    compileSdk = 36
    // Nur zum Verkleinern der mitgelieferten Bibliotheken (llvm-strip).
    ndkVersion = "27.2.12479018"
    defaultConfig {
        applicationId = "de.kumpelfunk.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 27
        versionName = "1.17.1"
        for (name in listOf("FIREBASE_PROJECT", "FIREBASE_SENDER", "FIREBASE_APP", "FIREBASE_KEY")) {
            buildConfigField("String", name, "\"${firebase[name].orEmpty()}\"")
        }
        buildConfigField("String", "DEFAULT_SERVER", "\"https://kumpelfunk.de\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    if (!signing.isEmpty) {
        signingConfigs.create("release") {
            storeFile = File(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("storePassword")
        }
    }
    buildTypes {
        debug { ndk { abiFilters += "arm64-v8a" } }
        release {
            // x86_64 brauchen Chromebooks und die Prüfgeräte von Google.
            ndk { abiFilters += setOf("arm64-v8a", "armeabi-v7a", "x86_64") }
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Wie die Store-Version, aber neben ihr installierbar und mit einem Testserver auf dem PC (adb reverse).
        create("r8") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            applicationIdSuffix = ".r8"
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters.clear(); abiFilters += "arm64-v8a" }
            buildConfigField("String", "DEFAULT_SERVER", "\"http://127.0.0.1:8080\"")
            if (r8Tests) proguardFile("r8-test-rules.pro")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    packaging {
        resources.excludes += setOf("libsignal_jni*.dylib", "signal_jni*.dll", "libsignal_jni*.so")
        jniLibs.excludes += "**/libsignal_jni_testing.so"
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.3")
    implementation(project(":core"))
    implementation("org.signal:libsignal-android:${rootProject.extra["libsignalVersion"]}")
    implementation("net.zetetic:sqlcipher-android:4.10.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.sqlite:sqlite:2.5.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.media3:media3-transformer:1.8.0")
    implementation("androidx.media3:media3-effect:1.8.0")
    implementation("androidx.media3:media3-common:1.8.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("androidx.core:core-telecom:1.1.0")
    implementation("com.google.firebase:firebase-messaging:24.1.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    if (r8Tests) "r8Implementation"("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(kotlin("test"))
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}

// Ohne diese Angaben entstünde eine Version, die niemand wecken oder aktualisieren kann.
gradle.taskGraph.whenReady {
    if (allTasks.any { it.project == project && it.name in setOf("bundleRelease", "assembleRelease") }) {
        check(firebase.isNotEmpty()) { "kumpelfunk.firebase fehlt in local.properties" }
        check(!signing.isEmpty) { "kumpelfunk.signing fehlt in local.properties" }
    }
}
