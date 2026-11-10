plugins {
    alias(libs.plugins.shub.android.feature)
}

android { namespace = "com.saile.shub.feature.camera" }

dependencies {
    implementation(project(":core:geo"))
    implementation(project(":data:device"))
    implementation(project(":data:field"))
    implementation(project(":data:packages"))
    implementation(project(":core:map"))
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.exifinterface)
}
