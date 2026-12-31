plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0"
}

android {
    namespace = "kelpline"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "io.github.underdev778.kelpline"
        minSdk = 26
        targetSdk = 36
        // Two digits for each part, so that a newer version always has a larger number.
        versionCode = 50000
        versionName = "5.0.0"
        // Nearly every phone since 2017. The Rust part is built for this one.
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes {
        debug {
            // Tests get a copy of their own, so that they never touch the user's one.
            applicationIdSuffix = ".check"
            resValue("string", "name", "Kelpline check")
        }
        release {
            resValue("string", "name", "Kelpline")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro")
            // Android only updates an app with one that has the same signature. What is released
            // is signed with the key that `release.ps1` checks for.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    // The copy for checks as fast as the real app, for measuring it.
    buildTypes.create("swift") {
        initWith(buildTypes["release"])
        applicationIdSuffix = ".check"
        matchingFallbacks += "release"
        resValue("string", "name", "Kelpline check")
        isProfileable = true
    }
    sourceSets["swift"].java.directories.add("src/debug/java")
    sourceSets["swift"].kotlin.directories.add("src/debug/java")
    sourceSets["swift"].manifest.srcFile("src/debug/AndroidManifest.xml")
    buildFeatures { compose = true; resValues = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Where `rust.ps1` puts the shared part.
    sourceSets["main"].jniLibs.directories.add(
        providers.gradleProperty("rust").getOrElse("$rootDir/rust-libs")
    )
    // The copy for checks can have a Rust part of its own, which knows made-up services.
    providers.gradleProperty("rustCheck").orNull?.let { own ->
        listOf("debug", "swift").forEach { sourceSets[it].jniLibs.directories.add(own) }
    }
    // The screens on a PC, without a phone: `gradlew testDebugUnitTest -PrustHost=<folder>`, where
    // the folder has `kelp_phone.dll` with the feature `screen-check`. -Ppictures=<folder> keeps
    // a picture of every page.
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all { tests ->
            val host = providers.gradleProperty("rustHost").orNull
            tests.enabled = host != null
            tests.maxHeapSize = "3g"
            // The slow ones run beside each other.
            tests.maxParallelForks = 2
            tests.systemProperty("java.library.path", host.orEmpty())
            tests.systemProperty("robolectric.graphicsMode", "NATIVE")
            tests.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            tests.systemProperty("robolectric.bindRealServices", "true")
            tests.jvmArgs("--enable-native-access=ALL-UNNAMED")
            listOf("site", "pictures").forEach { name -> providers.gradleProperty(name).orNull?.let { tests.systemProperty(name, it) } }
            providers.gradleProperty("site").orNull?.let { site ->
                tests.environment("KELPLINE_CHECK_OPEN", site)
                tests.environment("KELPLINE_CHECK_LYRICS", "$site/lyrics")
                tests.environment("KELPLINE_CHECK_UPDATE", "$site/release")
            }
            tests.testLogging { events("passed", "failed"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
        }
    }
    packaging { resources.excludes += listOf("META-INF/*", "kotlin/**", "DebugProbesKt.bin") }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-session:1.11.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
}
