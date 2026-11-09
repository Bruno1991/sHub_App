import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies

/** Biblioteca Kotlin pura (sem Android): lógica testável na JVM. */
class JvmLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")
        configureJvm()
        dependencies {
            add("testImplementation", libs.findLibrary("junit").get())
        }
    }
}
