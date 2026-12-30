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
        versionCode = 2
        versionName = "0.2.0"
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
            // Only for trying it out. A version for others needs a key of its own.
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
    packaging { resources.excludes += listOf("META-INF/*", "kotlin/**", "DebugProbesKt.bin") }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.media3:media3-exoplayer:1.11.2")
    implementation("androidx.media3:media3-session:1.11.2")
}
