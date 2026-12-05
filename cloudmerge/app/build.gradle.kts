import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.moni.cloudmerge"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.moni.cloudmerge"
        minSdk = 29 // Android 10
        targetSdk = 37
        versionCode = 5
        versionName = "1.3.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // CloudMerge's own "Desktop app" OAuth client for signing in through the browser, so accounts
        // don't have to be added to the phone. See docs/GOOGLE_CLOUD_SETUP.md. Google treats an
        // installed app's client secret as non-confidential (it ships inside every APK).
        val oauth = Properties().apply {
            rootProject.file("oauth.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
        }
        fun prop(k: String) = (providers.gradleProperty(k).orNull ?: oauth.getProperty(k) ?: "").trim().replace("\"", "")
        buildConfigField("String", "BROWSER_CLIENT_ID", "\"${prop("browserClientId")}\"")
        buildConfigField("String", "BROWSER_CLIENT_SECRET", "\"${prop("browserClientSecret")}\"")
        // Access preselected when adding an account (default LIMITED, so strangers do not use up the
        // 100-user allowance of an unverified app): FULL (whole Drive, needs Google verification for
        // more than 100 users) or LIMITED (only CloudMerge's own files, no verification). See docs/PUBLISHING.md.
        val access = prop("defaultDriveAccess").uppercase().ifEmpty { "LIMITED" }
        require(access == "FULL" || access == "LIMITED") { "defaultDriveAccess must be FULL or LIMITED" }
        buildConfigField("String", "DEFAULT_DRIVE_ACCESS", "\"$access\"")
    }

    signingConfigs {
        // Development key committed on purpose: it gives every debug build (local and CI) the same
        // SHA-1, which is what the Google OAuth "Android" client is bound to. Never use it for release.
        getByName("debug") {
            storeFile = rootProject.file("keystore/dev-debug.keystore")
            storePassword = "android"
            keyAlias = "cloudmergedev"
            keyPassword = "android"
        }
        create("release") {
            val ks = providers.gradleProperty("CM_KEYSTORE").orNull
            if (ks != null) {
                storeFile = file(ks)
                storePassword = providers.gradleProperty("CM_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.gradleProperty("CM_KEY_ALIAS").orNull
                keyPassword = providers.gradleProperty("CM_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (providers.gradleProperty("CM_KEYSTORE").isPresent)
                signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
        debug {
            // Same application id as release so one OAuth client (package + SHA-1) covers debug builds.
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

    androidResources {
        // English + Bengali only.
        localeFilters += listOf("en", "bn")
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }

    // rclone for other clouds, built by tools/build-rclone.sh (optional: without it the feature says so).
    val rcloneLibs = rootProject.file("build/rclone/jniLibs")
    if (rcloneLibs.isDirectory) sourceSets.getByName("main").jniLibs.directories.add(rcloneLibs.absolutePath)

    packaging {
        // Extracted to nativeLibraryDir, the only app location Android lets a program run from.
        jniLibs.useLegacyPackaging = true
        resources.excludes += listOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.biometric)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.work.runtime)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.play.services.auth)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.room.testing)
    testImplementation(libs.work.testing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

// Robolectric downloads its Android runtime jar at test time, outside Gradle. Resolve it through
// Gradle instead (cached, proxy-aware, same in CI) and run Robolectric in offline mode.
val robolectricRuntime: Configuration by configurations.creating
dependencies {
    robolectricRuntime("org.robolectric:android-all-instrumented:15-robolectric-13954326-i7")
}
val robolectricJars = layout.buildDirectory.dir("robolectric-jars")
val prepareRobolectricJars by tasks.registering(Sync::class) {
    from(robolectricRuntime)
    into(robolectricJars)
}
tasks.withType<Test>().configureEach {
    dependsOn(prepareRobolectricJars)
    systemProperty("robolectric.offline", "true")
    systemProperty("rclone.test.binary", rootProject.file("build/rclone/host/rclone").absolutePath)
    systemProperty("robolectric.dependency.dir", robolectricJars.get().asFile.absolutePath)
}
