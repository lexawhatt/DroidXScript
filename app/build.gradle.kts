plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "uz.droidxscript"
    compileSdk = 36

    defaultConfig {
        applicationId = "uz.droidxscript"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "0.6.0-beta"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    val review = providers.gradleProperty("droidxReview").orNull == "true"
    sourceSets.getByName("debug").java.srcDir(if (review) "src/review/java" else "src/standard/java")
    sourceSets.getByName("release").java.srcDir("src/standard/java")
    if (review) {
        buildTypes.getByName("debug").applicationIdSuffix = ".review"
        sourceSets.getByName("debug").res.srcDir("src/review/res")
    }

    buildTypes {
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
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

if (providers.gradleProperty("droidxRustSearch").orNull == "true") {
    val libs = layout.buildDirectory.dir("generated/searchJni")
    val buildSearch = tasks.register<Exec>("buildSearch") {
        commandLine("bash", rootProject.file("tools/build-search.sh"), libs.get().asFile)
        outputs.dir(libs)
        // Cargo handles incremental compilation, including linker and toolchain changes.
        outputs.upToDateWhen { false }
    }
    android.sourceSets.getByName("debug").jniLibs.srcDir(libs)
    tasks.matching { it.name == "preDebugBuild" }.configureEach { dependsOn(buildSearch) }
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
