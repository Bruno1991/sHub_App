plugins {
    alias(libs.plugins.shub.android.library)
}

android { namespace = "com.saile.shub.core.map" }

dependencies {
    implementation(project(":core:geo"))
    implementation(project(":data:packages"))
    implementation(project(":data:field"))
    api(libs.maplibre.android)
}
