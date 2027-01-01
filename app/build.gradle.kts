import org.gradle.api.tasks.testing.Test
import org.gradle.api.artifacts.dsl.LockMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jetbrains.kotlin.konan.properties.Properties
import java.io.FileInputStream

plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.detekt)
}

val keystorePropertiesFile: File = rootProject.file("keystore.properties")
val keystoreProperties = Properties()
if (keystorePropertiesFile.exists()) {
    keystoreProperties.load(FileInputStream(keystorePropertiesFile))
}

fun hasSigningVars(): Boolean {
    return providers.environmentVariable("SIGNING_KEY_ALIAS").orNull != null
            && providers.environmentVariable("SIGNING_KEY_PASSWORD").orNull != null
            && providers.environmentVariable("SIGNING_STORE_FILE").orNull != null
            && providers.environmentVariable("SIGNING_STORE_PASSWORD").orNull != null
}

// Opt-in diagnostic APK for manual ART profile collection on a wiped AOSP emulator.
// Same FOSS release classpath/lock and application ID, but not minified or debuggable.
// Never permit a release keystore or a production packaging task in capture mode.
val shomerProfileCapture = providers.gradleProperty("shomerProfileCapture").orNull == "true"
if (shomerProfileCapture) {
    check(!keystorePropertiesFile.exists() &&
        listOf("SIGNING_KEY_ALIAS", "SIGNING_KEY_PASSWORD", "SIGNING_STORE_FILE", "SIGNING_STORE_PASSWORD")
            .none { providers.environmentVariable(it).isPresent }) {
        "Profile capture must never use production signing material"
    }
    check(gradle.startParameter.taskNames == listOf(":app:assembleFossRelease")) {
        "Profile capture is restricted to :app:assembleFossRelease on a disposable emulator"
    }
}

// Pin transitive dependencies for the shipped FOSS variant and its host tests.
val lockedFossClasspaths = setOf(
    "fossDebugCompileClasspath", "fossDebugRuntimeClasspath",
    "fossReleaseCompileClasspath", "fossReleaseRuntimeClasspath",
    "fossDebugUnitTestCompileClasspath", "fossDebugUnitTestRuntimeClasspath"
)
dependencyLocking { lockMode.set(LockMode.STRICT) }
configurations.configureEach {
    if (name in lockedFossClasspaths) resolutionStrategy.activateDependencyLocking()
}

base {
    val versionCode = project.property("VERSION_CODE").toString().toInt()
    archivesName = "shomer-phone-$versionCode" + if (shomerProfileCapture) "-PROFILE-CAPTURE-ONLY" else ""
}

android {
    compileSdk = project.libs.versions.app.build.compileSDKVersion.get().toInt()

    defaultConfig {
        applicationId = project.property("APP_ID").toString()
        minSdk = project.libs.versions.app.build.minimumSDK.get().toInt()
        targetSdk = project.libs.versions.app.build.targetSDK.get().toInt()
        versionName = project.property("VERSION_NAME").toString()
        versionCode = project.property("VERSION_CODE").toString().toInt()
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            register("release") {
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
            }
        } else if (hasSigningVars()) {
            register("release") {
                keyAlias = providers.environmentVariable("SIGNING_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("SIGNING_KEY_PASSWORD").get()
                storeFile = file(providers.environmentVariable("SIGNING_STORE_FILE").get())
                storePassword = providers.environmentVariable("SIGNING_STORE_PASSWORD").get()
            }
        } else {
            logger.warn("Warning: No signing config found. Build will be unsigned.")
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = !shomerProfileCapture
            isShrinkResources = !shomerProfileCapture
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (shomerProfileCapture) {
                signingConfig = signingConfigs.getByName("debug")
            } else if (keystorePropertiesFile.exists() || hasSigningVars()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    flavorDimensions.add("variants")
    productFlavors {
        register("core")
        register("foss")
        register("gplay")
    }

    sourceSets {
        getByName("main").java.directories.add("src/main/kotlin")
        getByName("test").java.directories.add("src/test/kotlin")
    }

    compileOptions {
        val currentJavaVersionFromLibs =
            JavaVersion.valueOf(libs.versions.app.build.javaVersion.get())
        sourceCompatibility = currentJavaVersionFromLibs
        targetCompatibility = currentJavaVersionFromLibs
    }

    dependenciesInfo {
        includeInApk = false
    }

    androidResources {
        @Suppress("UnstableApiUsage")
        generateLocaleConfig = true
        // only languages with a real translation (at least ~10 % of the app's texts), so the language list in the
        // settings doesn't offer ones that would show up in English anyway; regional variants fall back to the main one
        localeFilters += listOf(
            "en", "en-rGB", "ar", "be", "bg", "bqi", "bs", "ca", "cs", "da", "de", "el", "eo", "es", "et", "eu", "fa",
            "fi", "fr", "ga", "gl", "hi", "hr", "hu", "ia", "in", "it", "iw", "ja", "kab", "ko", "lt", "lv", "ml",
            "nb-rNO", "nl", "oc", "pa-rPK", "pl", "pt", "pt-rBR", "pt-rPT", "ro", "ru", "sk", "sl", "sr", "sv", "ta",
            "th", "tr", "uk", "vi", "zh-rCN", "zh-rHK", "zh-rTW"
        )
    }

    tasks.withType<KotlinCompile> {
        compilerOptions.jvmTarget.set(
            JvmTarget.fromTarget(project.libs.versions.app.build.kotlinJVMTarget.get())
        )
    }

    namespace = "com.shomer.phone"

    lint {
        checkReleaseBuilds = false
        abortOnError = true
        warningsAsErrors = false
        baseline = file("lint-baseline.xml")
        lintConfig = rootProject.file("lint.xml")
    }

    bundle {
        language {
            enableSplit = false
        }
    }
}

detekt {
    baseline = file("detekt-baseline.xml")
    config.setFrom("$rootDir/detekt.yml")
    buildUponDefaultConfig = true
    allRules = false
}

dependencies {
    implementation(libs.fossify.commons)
    implementation(libs.indicator.fast.scroll)
    implementation(libs.autofit.text.view)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.eventbus)
    implementation(libs.libphonenumber)
    implementation(libs.geocoder)
    detektPlugins(libs.compose.detekt)
    testImplementation("junit:junit:4.13.2")
}


// Synthetic test CA only for host JVM workers; never APK resources or signing material.
tasks.withType<Test>().configureEach {
    val fixture = providers.environmentVariable("SHOMER_VVM_TEST_KEYSTORE").orNull
    if (!fixture.isNullOrBlank()) {
        systemProperty("javax.net.ssl.trustStore", fixture)
        systemProperty("javax.net.ssl.trustStorePassword", "synthetic-test")
        systemProperty("shomer.vvm.fixture.keystore", fixture)
    }
}
