plugins { id("com.android.application") }

android {
    namespace = "io.gittask.app"
    compileSdk = 37
    compileSdkMinor = 1
    buildToolsVersion = "36.0.0"

    val microsoftId = providers.gradleProperty("gitTaskMicrosoftClientId")
        .orElse(providers.environmentVariable("GITTASK_MICROSOFT_CLIENT_ID")).orElse("").get()
    val personalInstall = providers.gradleProperty("gitTaskPersonalInstall").orNull == "true"
    require(microsoftId.isEmpty() || microsoftId.matches(Regex("[0-9a-fA-F-]{36}")))
    defaultConfig {
        buildConfigField("String", "MICROSOFT_CLIENT_ID", "\"$microsoftId\"")
        applicationId = "io.gittask.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "2.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        debug { applicationIdSuffix = ".qa" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Preserve the installed package and its registered Google OAuth certificate.
            if (personalInstall) {
                applicationIdSuffix = ".qa"
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }
    sourceSets.getByName("debug").res.srcDir("src/qa/res")
    if (personalInstall) sourceSets.getByName("release").res.srcDir("src/qa/res")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    buildFeatures { buildConfig = true }
    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21) }
}

// SESL replaces these modules under their original AndroidX package names.
configurations.configureEach {
    listOf(
        "androidx.core" to "core", "androidx.core" to "core-ktx",
        "androidx.appcompat" to "appcompat",
        "androidx.fragment" to "fragment", "androidx.fragment" to "fragment-ktx",
        "androidx.customview" to "customview",
        "androidx.coordinatorlayout" to "coordinatorlayout",
        "androidx.drawerlayout" to "drawerlayout",
        "androidx.viewpager" to "viewpager", "androidx.viewpager2" to "viewpager2",
        "androidx.preference" to "preference", "androidx.recyclerview" to "recyclerview",
        "androidx.slidingpanelayout" to "slidingpanelayout",
        "androidx.swiperefreshlayout" to "swiperefreshlayout",
        "com.google.android.material" to "material",
    ).forEach { (group, module) -> exclude(group = group, module = module) }
}

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.android.gms:play-services-auth:21.4.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("org.robolectric:robolectric:4.16.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("junit:junit:4.13.2")

    implementation("io.github.tribalfs:oneui-design:0.9.20+oneui8") {
        // Optional picker modules share an Android namespace. This app uses the system picker.
        exclude(group = "sesl.androidx.picker", module = "picker-app")
        exclude(group = "sesl.androidx.picker", module = "picker-color")
        // CameraX and ML Kit are only used by One UI's QR scanner, which the app does not expose.
        exclude(group = "androidx.camera")
        exclude(group = "com.google.android.gms", module = "play-services-mlkit-barcode-scanning")
        exclude(group = "com.google.mlkit", module = "barcode-scanning-common")
    }
    implementation("io.github.oneuiproject:icons:1.1.0")
    implementation("androidx.activity:activity:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")

    testImplementation("org.json:json:20250517")
}
