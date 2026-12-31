import java.net.HttpURLConnection
import java.net.URI
import java.time.LocalDate
import groovy.json.JsonSlurper
import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}


/**
 * patch.json is generated on every build, never hand-written.
 *
 * The copy that used to ship inside the APK was hand-written and said appVersion 1.7.39 /
 * assetsVersion v10.375 while the build was 1.7.46 / v10.539: a false statement inside the app.
 * It is now written from this build's own versionName/versionCode and from the bundled web
 * pack's app-version.json, so it cannot drift again. Nothing reads it today; that is not a
 * reason to ship a file that lies.
 */
abstract class GenPatchJson : DefaultTask() {
    private val liveAppVersion = "https://magdy111.github.io/computer-team-tools/app-version.json"
    private val liveWebVersion = "https://magdy111.github.io/computer-team-tools/downloads/web/web-version.json"

    @get:Input abstract val versionName: Property<String>
    @get:Input abstract val versionCode: Property<Int>
    @get:InputFile abstract val webAppVersion: RegularFileProperty
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    /** The live files that say which web pack the site serves, and which build id each one carries. */
    private fun fetchJson(url: String): Map<*, *>? = try {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("Cache-Control", "no-cache")
        val text = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        JsonSlurper().parseText(text) as Map<*, *>
    } catch (t: Throwable) {
        null
    }

    @TaskAction
    fun write() {
        val bundled = JsonSlurper().parse(webAppVersion.get().asFile) as Map<*, *>
        val webVer = bundled["version"]?.toString().orEmpty()
        val bundledBuild = bundled["build"]?.toString().orEmpty()
        val liveApp = fetchJson(liveAppVersion)
        val liveWeb = fetchJson(liveWebVersion)
        val appBuild = liveApp?.get("build")?.toString().orEmpty()
        val webBuild = liveWeb?.get("build")?.toString().orEmpty()
        // Two published files name the build with different identifiers today: the root app-version.json
        // carries the full commit, web-version.json carries the short content stamp. That is recorded here,
        // not compared, until the publisher makes them mean the same thing. What is NOT tolerated is silence.
        val mismatch = appBuild.isNotBlank() && webBuild.isNotBlank() && appBuild != webBuild
        val json = buildString {
            append("{\n")
            append(" \"appVersion\": \"").append(versionName.get()).append("\",\n")
            append(" \"versionCode\": ").append(versionCode.get()).append(",\n")
            append(" \"assetsVersion\": \"").append(webVer).append("\",\n")
            append(" \"bundledBuild\": \"").append(bundledBuild).append("\",\n")
            append(" \"liveAssetsVersion\": \"").append(liveApp?.get("version")?.toString().orEmpty()).append("\",\n")
            append(" \"liveAppBuild\": \"").append(appBuild).append("\",\n")
            append(" \"liveWebBuild\": \"").append(webBuild).append("\",\n")
            append(" \"buildSourceMismatch\": ").append(mismatch).append(",\n")
            if (mismatch) {
                append(" \"buildSourceMismatchDetail\": {\"appVersionBuild\": \"").append(appBuild)
                    .append("\", \"webVersionBuild\": \"").append(webBuild).append("\"},\n")
            }
            append(" \"bundledAt\": \"").append(LocalDate.now().toString()).append("\",\n")
            append(" \"generated\": true\n")
            append("}\n")
        }
        val f = outDir.get().asFile.resolve("patch.json")
        f.parentFile.mkdirs()
        f.writeText(json)
    }
}


/**
 * The build refuses to ship a web pack that is not the one the site serves.
 *
 * The APK carries a copy of the published pack. That copy drifted to v10.539 while the site went to v10.637:
 * ninety-eight publishes of reading fixes that a fresh install would never have. Nothing failed, because nothing
 * checked. This task is that check - it reads the live app-version.json and fails the build when the bundled
 * copy is not that version, instead of letting a stale pack ride along inside a release.
 *
 * A build with no network fails too: "could not verify" is not the same as "verified".
 */
abstract class VerifyWebPack : DefaultTask() {
    @get:InputFile abstract val bundled: RegularFileProperty
    @get:Input abstract val liveUrl: Property<String>

    @TaskAction
    fun check() {
        val bundledJson = JsonSlurper().parse(bundled.get().asFile) as Map<*, *>
        val bundledVersion = bundledJson["version"]?.toString().orEmpty()
        val liveText = try {
            val connection = URI(liveUrl.get()).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (t: Throwable) {
            throw GradleException("cannot verify the bundled web pack: " + liveUrl.get() + " -> " + t.message)
        }
        val liveJson = JsonSlurper().parseText(liveText) as Map<*, *>
        val liveVersion = liveJson["version"]?.toString().orEmpty()
        if (liveVersion.isBlank()) throw GradleException("the live manifest has no version: " + liveUrl.get())
        if (bundledVersion != liveVersion) {
            throw GradleException(
                "bundled web pack is " + bundledVersion + " but the site serves " + liveVersion +
                    ". Re-extract the live pack into app/src/main/assets/web before building."
            )
        }
        // The version number is not the identity: v10.656 shipped twice with different builds, and a
        // phone holding the older one was told it was current. The build id has to match too.
        val bundledBuild = bundledJson["build"]?.toString().orEmpty()
        val liveBuild = liveJson["build"]?.toString().orEmpty()
        if (bundledBuild.isNotBlank() && liveBuild.isNotBlank() && bundledBuild != liveBuild) {
            throw GradleException(
                "bundled web pack is " + bundledVersion + " build " + bundledBuild +
                    " but the site serves the same version as build " + liveBuild +
                    ". Re-extract the live pack so the APK carries the build the site serves."
            )
        }
        logger.lifecycle(
            "web pack verified: bundled " + bundledVersion + "/" + bundledBuild +
                " == live " + liveVersion + "/" + liveBuild
        )
    }
}

android {
    namespace = "com.matbo.imeilog"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.matbo.imeilog"
        minSdk = 24
        targetSdk = 35
        versionCode = 87
        versionName = "1.7.56"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resourceConfigurations += listOf("ar", "en")
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile", "keystore/imeilog.jks"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias", "imeilog")
            keyPassword = keystoreProps.getProperty("keyPassword")
            // All three schemes, so the phone accepts the update whatever it checks: v1 (JAR) for
            // old Android, v2 for 7+, v3 for key rotation on 9+. One keystore, never changed.
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        // The shipping build: no R8, exactly what the phones already run.
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // The size experiment: the same code through R8 + resource shrinking.
        create("releaseR8") {
            initWith(getByName("release"))
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            matchingFallbacks += listOf("release")
        }
        debug {
            applicationIdSuffix = ".debug"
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
        buildConfig = true
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/DEPENDENCIES")
        jniLibs {
            useLegacyPackaging = true
        }
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.testLogging { events("passed", "failed", "skipped") }
                it.maxHeapSize = "700m"
            }
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    // the asset loader that gives the web app a real https origin
    implementation("androidx.webkit:webkit:1.11.0")

    // tests run on the JVM: the Android framework comes from Robolectric, bzip2 from commons-compress
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.apache.commons:commons-compress:1.26.2")
    // the app itself applies APK patches now, so bzip2 is needed in the shipped build too
    implementation("org.apache.commons:commons-compress:1.26.2")
}

dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

// The generated patch.json rides into the APK as an asset of every variant.
androidComponents {
    onVariants { variant ->
        val cap = variant.name.replaceFirstChar { it.uppercase() }
        val gen = tasks.register<GenPatchJson>("genPatchJson$cap") {
            versionName.set(android.defaultConfig.versionName)
            versionCode.set(android.defaultConfig.versionCode)
            webAppVersion.set(layout.projectDirectory.file("src/main/assets/web/app-version.json"))
            outDir.set(layout.buildDirectory.dir("generated/patchJson/" + variant.name))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(gen, GenPatchJson::outDir)
    }
}

// Every variant carries the same web pack, so one verification covers all of them.
val verifyWebPack by tasks.registering(VerifyWebPack::class) {
    bundled.set(layout.projectDirectory.file("src/main/assets/web/app-version.json"))
    liveUrl.set("https://magdy111.github.io/computer-team-tools/app-version.json")
}
tasks.named("preBuild") { dependsOn(verifyWebPack) }
