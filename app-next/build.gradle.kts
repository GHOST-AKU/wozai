plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val versions = groovy.json.JsonSlurper().parse(rootProject.file("i18n/config.json")) as Map<*, *>
val signingStore = providers.environmentVariable("WOZAI_ANDROID_KEYSTORE").orNull
val signingPassword = providers.environmentVariable("WOZAI_ANDROID_KEYSTORE_PASSWORD").orNull
require((signingStore == null) == (signingPassword == null)) {
    "Provide both persistent Android signing variables"
}

// Kotlin's Java source discovery ignores SourceDirectorySet exclusions. Feed both
// compilers the same generated, byte-for-byte view of the shared sources instead.
val sharedJava by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/java")) {
        // All screen entry points belong to the Compose app. Keep the frozen UI out of both compilers.
        exclude(
            "dev/ghost/nearbyim/*Activity.java", "**/AdaptiveScaffold.java", "**/AdaptiveReconnectActions.java",
            "**/AvatarCropView.java", "**/AvatarView.java", "**/AndroidAvatars.java",
            "**/AvatarImages.java", "**/PhotoDecoder.java", "**/SelectionThumbnails.java",
            "**/QrCameraFocus.java", "**/QrCameraPreview.java", "**/QrFocusPoint.java",
            "**/QrPreviewGeometry.java", "**/verification/QrCodes.java", "**/core/ImageOrientation.java"
        )
    }
    from(rootProject.file("third_party/noise-java/src"))
    into(layout.buildDirectory.dir("generated/sharedJava"))
}

// All supported launchers use adaptive icons (API 26+). Android scales the
// highest-density foreground and monochrome layers for smaller displays.
val composeResources by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/main/res")) {
        exclude("mipmap-*/ic_launcher.png", "mipmap-*/ic_launcher_round.png")
        exclude("mipmap-mdpi/*.png", "mipmap-hdpi/*.png", "mipmap-xhdpi/*.png", "mipmap-xxhdpi/*.png")
    }
    into(layout.buildDirectory.dir("generated/composeResources"))
}

val meshJava by tasks.registering(Sync::class) {
    from(rootProject.file("mesh/android-radio/src")) { exclude("**/RadioLab.java") }
    into(layout.buildDirectory.dir("generated/meshJava"))
}
val meshNative by tasks.registering(Exec::class) {
    inputs.files(rootProject.fileTree("mesh/src"), rootProject.file("mesh/Cargo.toml"), rootProject.file("mesh/Cargo.lock"), rootProject.file("tools/package-android-mesh.py"))
    inputs.file(rootProject.file("mesh/target/aarch64-linux-android/release/mesh-lab"))
    outputs.dir(layout.buildDirectory.dir("generated/meshNative"))
    commandLine("python3", rootProject.file("tools/package-android-mesh.py"), "--output",
        layout.buildDirectory.file("generated/meshNative/arm64-v8a/libmesh_core.so").get().asFile)
}
val meshNotices by tasks.registering(Sync::class) {
    from(rootProject.file("mesh/vendor-licenses")) { into("vendor-licenses") }
    from(rootProject.file("mesh/THIRD_PARTY.md"))
    from(rootProject.file("LICENSE"))
    into(layout.buildDirectory.dir("generated/meshAssets/mesh-notices"))
}
val androidNotices by tasks.registering(Sync::class) {
    from(rootProject.file("licenses")) {
        include("noise-java-MIT.txt", "zxing-Apache-2.0.txt")
    }
    from(rootProject.file("docs/licenses/material-icons-LICENSE.txt"))
    from(rootProject.file("licenses/Gradle-Apache-2.0.txt")) { rename { "Apache-2.0.txt" } }
    into(layout.buildDirectory.dir("generated/androidNoticeAssets/open-source"))
}

android {
    namespace = "dev.ghost.nearbyim"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.ghost.nearbyim.next"
        minSdk = 26
        targetSdk = 36
        versionCode = (versions["buildNumber"] as Number).toInt()
        versionName = versions["appVersion"] as String
        ndk { abiFilters += "arm64-v8a" }
    }
    // Match the app language picker, including both Chinese script resources.
    androidResources.localeFilters += (versions["languages"] as List<*>).map {
        (it as Map<*, *>)["androidQualifier"] as String
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    signingConfigs {
        if (signingStore != null) create("persistent") {
            storeFile = file(signingStore)
            storeType = "PKCS12"
            storePassword = signingPassword
            keyAlias = "nearbyim"
            keyPassword = signingPassword
        }
    }
    buildTypes {
        release {
            if (signingStore != null) signingConfig = signingConfigs.getByName("persistent")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "release-rules.pro")
        }
    }
    sourceSets.getByName("main") {
        java.srcDir(layout.buildDirectory.dir("generated/sharedJava"))
        res.srcDir(composeResources)
        java.srcDir(layout.buildDirectory.dir("generated/meshJava"))
        jniLibs.srcDir(layout.buildDirectory.dir("generated/meshNative"))
        assets.srcDir(layout.buildDirectory.dir("generated/meshAssets"))
        assets.srcDir(layout.buildDirectory.dir("generated/androidNoticeAssets"))
    }
    packaging { jniLibs {
        useLegacyPackaging = true
        // This is an already stripped executable; preserve the bound image byte-for-byte.
        keepDebugSymbols += "**/libmesh_core.so"
    } }
    bundle { language { enableSplit = false } }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // The mirror serves the same Maven Central artifacts without the shared runner's direct Central rate limit.
        unitTests.all { it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2") }
    }
}
kotlin { jvmToolchain(17) }
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(sharedJava, meshJava)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.09.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.material3:material3:1.5.0-alpha08")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("com.google.zxing:core:3.5.3")
    val cameraVersion = "1.5.3"
    implementation("androidx.camera:camera-camera2:$cameraVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraVersion")
    implementation("androidx.camera:camera-compose:$cameraVersion")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("io.coil-kt.coil3:coil-core:3.3.0")
    implementation("androidx.window:window:1.5.1")
    implementation("androidx.window:window-java:1.5.1")
    implementation("androidx.core:core:1.16.0")
    compileOnly("androidx.annotation:annotation:1.9.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.named("preBuild").configure {
    dependsOn(composeResources, meshJava, meshNative, meshNotices, androidNotices, ":app:checkI18n", ":app:checkAppIcons", ":app:checkQrArtifact")
}
