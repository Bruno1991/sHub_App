plugins {
    alias(libs.plugins.shub.android.library)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.saile.shub.core.designsystem"
    buildFeatures { compose = true }
}

dependencies {
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.ui)
    api(libs.androidx.compose.material3)
    api(libs.androidx.compose.icons)
    implementation(libs.androidx.compose.ui.tooling.preview)
}
