plugins {
    alias(libs.plugins.shub.android.feature)
}

android { namespace = "com.saile.shub.feature.gis" }

dependencies {
    implementation(project(":core:geo"))
    implementation(project(":data:device"))
    implementation(project(":data:packages"))
    implementation(project(":data:field"))
    implementation(libs.maplibre.android)
}
