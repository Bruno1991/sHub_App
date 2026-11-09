import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType

/** Módulo de funcionalidade: biblioteca Android + Compose + design system. */
class AndroidFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("shub.android.library")
        pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
        extensions.getByType<LibraryExtension>().buildFeatures.compose = true
        dependencies {
            val bom = platform(libs.findLibrary("androidx-compose-bom").get())
            add("implementation", bom)
            add("implementation", project(":core:designsystem"))
            add("implementation", project(":core:common"))
            for (lib in listOf(
                "androidx-compose-ui", "androidx-compose-material3", "androidx-compose-icons",
                "androidx-compose-ui-tooling-preview", "androidx-lifecycle-runtime-compose",
                "androidx-lifecycle-viewmodel-compose", "androidx-activity-compose", "androidx-core-ktx"
            )) add("implementation", libs.findLibrary(lib).get())
            add("debugImplementation", libs.findLibrary("androidx-compose-ui-tooling").get())
        }
    }
}
