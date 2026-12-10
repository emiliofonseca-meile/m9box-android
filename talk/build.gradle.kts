/*
 * M9 Box - Conversas (Talk) native module
 *
 * Library module holding the talk-android v25.0.2 code (namespace com.nextcloud.talk), pruned and adapted
 * for the M9 Box app. Every adaptation in the sources carries an "M9:" comment, so the diff against the
 * upstream tag stays readable. See docs/conversas/2026-12-03-conversas-nativo-design.md (Box repo).
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
plugins {
    alias(libs.plugins.android.library)
    // M9: kapt is kept inside the library because the upstream code relies on LoganSquare, AutoDagger2 and
    // Dagger annotation processors (Java). The app module itself stays on KSP.
    alias(libs.plugins.android.legacy.kapt)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.parcelize)
    alias(libs.plugins.kotlin.serialization)
}

val daggerVersion = libs.versions.daggerVersion.get()
val roomVersion = libs.versions.roomVersion.get()
val lifecycleVersion = libs.versions.lifecycleViewmodelKtxVersion.get()
val coilVersion = libs.versions.coilVersion.get()
val markwonVersion = libs.versions.markwonVersion.get()
val media3Version = libs.versions.media3.get()
val workVersion = libs.versions.workRuntime.get()
val okhttpVersion = "4.12.0"
val retrofit2Version = "3.0.0"
val emojiVersion = "1.6.0"
val materialDialogsVersion = "3.3.0"
val parcelerVersion = "1.1.13"
val coroutinesVersion = libs.versions.kotlinxCoroutinesVersion.get()

android {
    namespace = "com.nextcloud.talk"
    compileSdk = 37

    // M9: SafeEmojiTest runs the emoji2 classes (Paint, TextView) on the JVM
    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
        vectorDrawables.useSupportLibrary = true
        javaCompileOptions {
            annotationProcessorOptions {
                arguments["room.schemaLocation"] = "$projectDir/schemas"
            }
        }
        // M9: upstream reads these from the Talk app's own manifest placeholder; the library keeps the value.
        buildConfigField("String", "PERMISSION_LOCAL_BROADCAST", "\"PRIVATE_BROADCAST\"")
        // M9: background blur in calls (MediaPipe) is out of this phase
        buildConfigField("boolean", "BACKGROUND_BLUR_ENABLED", "false")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging.resources.excludes += setOf(
        "META-INF/LICENSE.txt", "META-INF/LICENSE", "META-INF/NOTICE.txt", "META-INF/NOTICE",
        "META-INF/DEPENDENCIES", "META-INF/rxjava.properties"
    )

    lint {
        abortOnError = false
        warningsAsErrors = false
    }
}

kotlin.compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)

kapt {
    correctErrorTypes = true
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

configurations.configureEach {
    exclude(group = "org.jetbrains", module = "annotations-java5") // via prism4j
    exclude(group = "com.google.firebase", module = "firebase-core")
    exclude(group = "com.google.firebase", module = "firebase-analytics")
    exclude(group = "com.google.firebase", module = "firebase-measurement-connector")
}

dependencies {
    testImplementation(libs.junit.junit)
    kapt("org.jetbrains.kotlin:kotlin-metadata-jvm:${libs.versions.kotlin.get()}")

    implementation("androidx.compose.foundation:foundation-layout:1.12.0")
    implementation("androidx.compose.runtime:runtime:1.12.0")
    implementation("androidx.preference:preference-ktx:1.2.1")
    implementation("androidx.datastore:datastore-core:1.2.1")
    implementation("androidx.datastore:datastore-preferences:1.2.1")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:${libs.versions.kotlinxSerializationJson.get()}")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-rx2:$coroutinesVersion")

    implementation(libs.appcompat)
    implementation(libs.material)
    implementation(libs.constraintlayout)
    implementation("androidx.emoji2:emoji2:$emojiVersion")
    // M9: no emoji2-bundled (NotoColorEmojiCompat.ttf, 9.4 MB of the download): downloadable font, see SafeEmoji
    implementation("androidx.emoji2:emoji2-views:$emojiVersion")
    implementation("androidx.emoji2:emoji2-views-helper:$emojiVersion")
    implementation("androidx.emoji2:emoji2-emojipicker:$emojiVersion")
    implementation("org.michaelevans.colorart:library:0.0.3")
    implementation("androidx.work:work-runtime:$workVersion")
    implementation("androidx.work:work-rxjava2:$workVersion")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.2.0")
    implementation(libs.flexbox)
    // M9: no dav4jvm. The app's android-library brings 3.x and the Talk code was written against 2.x (other
    // packages): R8 found the classes missing. Its users (file browser, WebDAV upload) are out of this phase.
    implementation(libs.conscrypt.android)
    implementation(libs.qrcodescanner)
    implementation(libs.exifinterface)

    implementation("androidx.lifecycle:lifecycle-runtime-ktx:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-livedata-ktx:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-process:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-common:$lifecycleVersion")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:$lifecycleVersion")

    implementation("androidx.biometric:biometric:1.1.0")

    implementation("io.reactivex.rxjava2:rxandroid:2.1.1")
    implementation("io.reactivex.rxjava2:rxjava:2.2.21")

    implementation("com.squareup.okhttp3:okhttp:$okhttpVersion")
    implementation("com.squareup.okhttp3:okhttp-urlconnection:$okhttpVersion")

    implementation("com.bluelinelabs:logansquare:1.3.7")
    implementation("com.fasterxml.jackson.core:jackson-core:2.20.1")
    kapt("com.bluelinelabs:logansquare-compiler:1.3.7")

    implementation("com.squareup.retrofit2:retrofit:$retrofit2Version")
    implementation("com.squareup.retrofit2:adapter-rxjava2:$retrofit2Version")
    implementation("com.squareup.retrofit2:converter-gson:$retrofit2Version")
    implementation("de.mannodermaus.retrofit2:converter-logansquare:1.4.1")

    implementation("com.google.dagger:dagger:$daggerVersion")
    kapt("com.google.dagger:dagger-compiler:$daggerVersion")
    implementation("com.github.lukaspili.autodagger2:autodagger2:1.1")
    kapt("com.github.lukaspili.autodagger2:autodagger2-compiler:1.1")
    compileOnly("javax.annotation:javax.annotation-api:1.3.2")
    kapt("javax.annotation:javax.annotation-api:1.3.2")

    implementation(libs.eventbus)

    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-rxjava2:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")

    implementation("org.parceler:parceler-api:$parcelerVersion")
    implementation("com.github.ddB0515.FlexibleAdapter:flexible-adapter:5.1.1")
    implementation("com.github.ddB0515.FlexibleAdapter:flexible-adapter-ui:5.1.1")
    implementation("org.apache.commons:commons-lang3:3.20.0")
    implementation("com.google.code.findbugs:jsr305:3.0.2")
    implementation("joda-time:joda-time:2.14.3")
    implementation("io.coil-kt:coil:$coilVersion")
    implementation("io.coil-kt:coil-gif:$coilVersion")
    implementation("io.coil-kt:coil-svg:$coilVersion")
    implementation("io.coil-kt:coil-compose:$coilVersion")

    implementation("com.afollestad.material-dialogs:core:$materialDialogsVersion")
    implementation("com.afollestad.material-dialogs:datetime:$materialDialogsVersion")
    implementation("com.afollestad.material-dialogs:bottomsheets:$materialDialogsVersion")
    implementation("com.afollestad.material-dialogs:lifecycle:$materialDialogsVersion")

    implementation(libs.gson)

    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version")
    implementation("androidx.media3:media3-transformer:$media3Version")
    implementation("androidx.media3:media3-effect:$media3Version")

    implementation(libs.photoview) // M9: Baseflow fork, same classes as chrisbanes:PhotoView 2.3.0
    implementation(libs.android.gif.drawable)

    implementation("io.noties.markwon:core:$markwonVersion")
    implementation("io.noties.markwon:ext-strikethrough:$markwonVersion")
    implementation("io.noties.markwon:ext-tasklist:$markwonVersion")
    implementation("io.noties.markwon:ext-tables:$markwonVersion")

    implementation("io.github.crow-misia.libyuv:libyuv-android:0.43.2")

    // Avatar picker
    implementation("com.github.nextcloud-deps:ImagePicker:2.1.0.2")
    implementation("com.github.yalantis:ucrop:2.2.11")

    implementation(libs.loaderviewlibrary)

    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.sharetarget:sharetarget:1.2.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation(libs.ui)
    implementation(libs.common.core)
    implementation("com.github.nextcloud-deps:android-talk-webrtc:132.6834.0")

    implementation(platform(libs.compose.bom))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3:1.4.0")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.13.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
