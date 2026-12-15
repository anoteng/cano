plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val gitCommitCount: Int by lazy {
    runCatching {
        providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }
            .standardOutput.asText.get().trim().toInt()
    }.getOrDefault(1)
}

android {
    namespace = "no.noteng.cano"
    compileSdk = 36

    defaultConfig {
        applicationId = "no.noteng.cano"
        minSdk = 26
        targetSdk = 36
        versionCode = gitCommitCount
        versionName = "0.1.0"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    }
}

// Bundle FORMAT.md (the AI instructions) so the app can copy/share it.
val copyFormatDoc by tasks.registering(Copy::class) {
    from(rootProject.file("../FORMAT.md"))
    into(layout.buildDirectory.dir("generated/formatAssets"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/formatAssets"))
tasks.named("preBuild") { dependsOn(copyFormatDoc) }

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.navigation.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.maplibre.android)
    implementation(libs.tink.android)
    implementation(libs.zxing.core)
    implementation(libs.work.runtime.ktx)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
}
