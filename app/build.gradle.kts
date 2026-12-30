import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover)
}

// Local-only signing credentials. keystore.properties and the keystore itself
// are gitignored; see README for how to create them. Without the file the
// release build still assembles, but the APK is left unsigned.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

// Bump both values together, then tag the release (see README → Releases).
val appVersionCode = 19
val appVersionName = "1.1.5"

// Robolectric normally downloads its Android runtime jars from Maven Central
// while the test JVM is running. Resolve them through Gradle instead and hand
// Robolectric a local directory, so tests do not depend on the test process
// having network access (which also keeps CI and offline builds reliable).
// Keep the two SDK versions in separate configurations so Gradle's conflict
// resolution does not replace one with the other.
val robolectricDepsDir = layout.buildDirectory.dir("robolectric-deps")
val robolectricRuntimeSdk by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
val robolectricCompileSdk by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
val prepareRobolectricDeps by tasks.registering(Sync::class) {
    description = "Stages the Android runtime jars used by Robolectric tests"
    from(robolectricRuntimeSdk)
    from(robolectricCompileSdk)
    into(robolectricDepsDir)
}

android {
    namespace = "com.whatamesss.pulsempd"
    compileSdk = 34
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "com.whatamesss.pulsempd"
        minSdk = 26
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName

        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=none")
            }
        }
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (keystoreProperties.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Include the app version in the release APK filename.
    applicationVariants.all {
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl)
                .outputFileName = "pulsempd-$appVersionName-release.apk"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
            // Robolectric loads a full Android runtime per test class. The
            // Gradle default (512 MB) is tight once Kover instruments the
            // classes, and a slow CI runner is where that shows up first.
            all { test ->
                test.maxHeapSize = "2g"
                test.systemProperty("robolectric.offline", "true")
                test.systemProperty(
                    "robolectric.dependency.dir",
                    robolectricDepsDir.get().asFile.absolutePath
                )
                test.dependsOn(prepareRobolectricDeps)
                test.testLogging {
                    exceptionFormat =
                        org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = true
        explainIssues = true
        textReport = true
        baseline = file("lint-baseline.xml")
        disable += setOf(
            "AndroidGradlePluginVersion",
            "GradleDependency",
            "DataExtractionRules",
            "Overdraw",
            "UnusedResources",
            "MonochromeLauncherIcon",
            "SetTextI18n",
            "HardcodedText",
            // This is a sideloaded server app; the battery exemption is the point.
            "BatteryLife",
            // compileSdk/targetSdk stay on 34: AGP 8.3 does not support 35 and
            // targetSdk 35 would force edge-to-edge on Android 15.
            "OldTargetApi"
        )
    }
}

// This app is only ever built and installed as a release variant. Disabling
// the debug variant keeps `assemble`, `install`, tests, lint, and coverage on
// the release build so nothing can drift between "debug" and "release".
androidComponents {
    beforeVariants(selector().withBuildType("debug")) { variant ->
        variant.enable = false
    }
}

detekt {
    buildUponDefaultConfig = true
    allRules = false
    config.setFrom(files("$rootDir/detekt.yml"))
    baseline = file("$rootDir/detekt-baseline.xml")
}

tasks.register("qualityCheck") {
    group = "verification"
    description = "Runs release tests, lint, detekt, and Kotlin coverage"
    dependsOn(
        "testReleaseUnitTest",
        "lintRelease",
        "detekt",
        "koverXmlReportRelease",
        "koverHtmlReportRelease"
    )
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit4)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    robolectricRuntimeSdk(libs.robolectric.android.all.sdk34)
    robolectricCompileSdk(libs.robolectric.android.all.sdk35)
    testImplementation(libs.androidx.test.core)
}
