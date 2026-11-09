plugins {
    `kotlin-dsl`
}

java { toolchain { languageVersion.set(JavaLanguageVersion.of(17)) } }

dependencies {
    compileOnly(libs.android.gradle.plugin)
    compileOnly(libs.kotlin.gradle.plugin)
    compileOnly(libs.compose.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("androidLibrary") { id = "shub.android.library"; implementationClass = "AndroidLibraryConventionPlugin" }
        register("androidFeature") { id = "shub.android.feature"; implementationClass = "AndroidFeatureConventionPlugin" }
        register("jvmLibrary") { id = "shub.jvm.library"; implementationClass = "JvmLibraryConventionPlugin" }
    }
}
