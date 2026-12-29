plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The one place to change the version is gradle.properties. "1.2.3" becomes code 10203.
val appVersion = providers.gradleProperty("appVersion").get()
val (major, minor, patch) = appVersion.split(".").map(String::toInt)

// The release pipeline provides the private signing key. Without it, builds are
// signed with your own Android debug key, which is fine for trying things out.
val signingKey = providers.environmentVariable("SIGNING_KEYSTORE").orNull
val signingPassword = providers.environmentVariable("SIGNING_PASSWORD").orNull

android {
    namespace = "io.github.mohamadkrayem.dalt"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.mohamadkrayem.dalt"
        minSdk = 24
        targetSdk = 35
        versionCode = major * 10_000 + minor * 100 + patch
        versionName = appVersion
    }
    signingConfigs {
        if (signingKey != null) create("release") {
            storeFile = file(signingKey)
            storePassword = signingPassword
            keyAlias = "dalt"
            keyPassword = signingPassword
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // Android has this built in.
}
