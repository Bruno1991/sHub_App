import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/**
 * Segredos e endpoints vêm de C:\dev\.env (fora do repositório) ou de variáveis de ambiente (CI).
 * Nada sensível é gravado no código: só a URL pública do Worker e a chave PÚBLICA dos manifestos.
 */
val env: Properties = Properties().apply {
    val f = rootDir.resolve(System.getenv("SHUB_ENV_FILE") ?: "../../.env")
    if (f.isFile) f.reader(Charsets.UTF_8).use { load(it) }
}

fun secret(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() } ?: env.getProperty(name)?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotBlank() }

val syncUrl = secret("SHUB_CLOUD_SYNC_URL")?.trimEnd('/') ?: "https://shub.invalid"
// uma ou mais chaves públicas (uma por linha; "#" comenta): o app aceita qualquer uma (troca de chave, RUNBOOKS.md)
val manifestKey = rootDir.resolve("../config/manifest_public_key.txt").readLines().map { it.trim() }
    .filter { it.isNotEmpty() && !it.startsWith("#") }.joinToString(",")
    .also { require(it.isNotEmpty()) { "config/manifest_public_key.txt sem chave" } }
require(syncUrl.startsWith("https://")) { "SHUB_CLOUD_SYNC_URL deve ser https" }

android {
    namespace = "com.saile.shub"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.saile.shub"
        minSdk = 26
        targetSdk = 35
        // 1.x (legado) usou versionCode até 10; 2.x usa major*10000 + minor*100 + patch
        versionCode = 20800
        versionName = "2.8.0"
        buildConfigField("String", "SYNC_SERVER_URL", "\"$syncUrl\"")
        buildConfigField("String", "MANIFEST_PUBLIC_KEY", "\"$manifestKey\"")
    }

    signingConfigs {
        val store = secret("SHUB_KEYSTORE_FILE")
        if (store != null && file(store).isFile) {
            create("release") {
                storeFile = file(store)
                storePassword = secret("SHUB_KEYSTORE_PASSWORD")
                keyAlias = secret("SHUB_KEY_ALIAS")
                keyPassword = secret("SHUB_KEY_PASSWORD")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        abortOnError = true
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "OldTargetApi", "NewerVersionAvailable")
    }
    packaging { resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version") }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:geo"))
    implementation(project(":core:designsystem"))
    implementation(project(":data:device"))
    implementation(project(":data:packages"))
    implementation(project(":feature:home"))
    implementation(project(":feature:sync"))
    implementation(project(":feature:gis"))
    implementation(project(":feature:camera"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.icons)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
