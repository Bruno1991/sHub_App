plugins {
    alias(libs.plugins.shub.android.library)
}

android { namespace = "com.saile.shub.core.map" }

dependencies {
    implementation(project(":core:geo"))
    implementation(project(":data:packages"))
    api(libs.maplibre.android)
    api(libs.androidsvg)
}
