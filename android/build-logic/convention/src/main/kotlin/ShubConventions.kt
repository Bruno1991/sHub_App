import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/** Valores comuns a todos os módulos do sHub. */
object Shub {
    const val COMPILE_SDK = 35
    const val MIN_SDK = 26
    const val TARGET_SDK = 35
    val JAVA = JavaVersion.VERSION_17
}

internal val Project.libs get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun Project.configureAndroid(ext: CommonExtension<*, *, *, *, *, *>) {
    ext.compileSdk = Shub.COMPILE_SDK
    ext.defaultConfig.minSdk = Shub.MIN_SDK
    ext.compileOptions.sourceCompatibility = Shub.JAVA
    ext.compileOptions.targetCompatibility = Shub.JAVA
    ext.testOptions.unitTests.isReturnDefaultValues = true
    ext.lint.abortOnError = true
    ext.lint.disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "OldTargetApi", "NewerVersionAvailable")
    extensions.getByType<KotlinAndroidProjectExtension>().compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

internal fun Project.configureJvm() {
    extensions.getByType<KotlinJvmProjectExtension>().apply {
        jvmToolchain(17)
    }
}
