plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val hostUiTests = providers.gradleProperty("hostUiTests").orNull == "true"
android {
    namespace = "com.zve10.szcheck"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.zve10.szcheck"
        minSdk = 26
        targetSdk = 34
        versionCode = 26
        versionName = "1.0.7"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64") }

    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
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
    if (providers.gradleProperty("liveReleaseTest").orNull == "true") {
        sourceSets["test"].java.srcDir("src/liveTest/java")
    }
    if (hostUiTests) {
        sourceSets["test"].java.srcDir("src/hostUiTest/java")
        testOptions.unitTests.isIncludeAndroidResources = true
        testOptions.unitTests.all {
            // Robolectric simulates Android pipes using JDK file descriptors.
            it.jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
            it.maxHeapSize = "2048m"
            val sandbox = layout.buildDirectory.dir("test-sandbox").get().asFile
            it.doFirst { check(sandbox.isDirectory || sandbox.mkdirs()) }
            it.systemProperty("user.home", sandbox.absolutePath)
            providers.gradleProperty("roboRepo").orNull?.let { repo ->
                it.systemProperty("robolectric.dependency.repo.url", repo)
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    val composeBom = platform("androidx.compose:compose-bom:2024.09.02")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
    if (hostUiTests) {
        testImplementation("org.robolectric:robolectric:4.14.1")
        testImplementation("androidx.compose.ui:ui-test-junit4")
    }
}
