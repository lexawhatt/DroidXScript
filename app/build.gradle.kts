plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val rustCore = providers.gradleProperty("droidxRustCore").orNull == "true"

android {
    namespace = "uz.droidxscript"
    compileSdk = 36

    defaultConfig {
        applicationId = "uz.droidxscript"
        minSdk = 26
        targetSdk = 34
        buildConfigField("boolean", "RUST_CORE", "false")
        versionCode = 6
        versionName = "0.6.0-beta"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    sourceSets.getByName("test").java.srcDir("src/sharedTest/java")
    sourceSets.getByName("androidTest").java.srcDir("src/sharedTest/java")

    buildTypes {
        debug {
            buildConfigField("boolean", "RUST_CORE", rustCore.toString())
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

if (rustCore) {
    val libs = layout.buildDirectory.dir("generated/coreJni")
    val buildAndroidCore = tasks.register<Exec>("buildAndroidCore") {
        commandLine("bash", rootProject.file("tools/build-core.sh"), libs.get().asFile)
        outputs.dir(libs)
        // Cargo tracks its own inputs, including changes to the target linker.
        outputs.upToDateWhen { false }
    }
    android.sourceSets.getByName("debug").jniLibs.srcDir(libs)
    tasks.matching { it.name == "preDebugBuild" }.configureEach { dependsOn(buildAndroidCore) }

    val buildHostCore = tasks.register<Exec>("buildHostCore") {
        workingDir(rootProject.file("native"))
        commandLine("cargo", "build", "--locked", "--release", "--target-dir", "target", "-p", "droidx-jni")
    }
    tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach {
        dependsOn(buildHostCore)
        systemProperty("java.library.path", rootProject.file("native/target/release").absolutePath)
        inputs.dir(rootProject.file("native/core/src"))
        inputs.dir(rootProject.file("native/android/src"))
        inputs.file(rootProject.file("native/Cargo.lock"))
    }
}

dependencies {

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.javascriptengine:javascriptengine:1.1.1")
    implementation("androidx.concurrent:concurrent-futures-ktx:1.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}