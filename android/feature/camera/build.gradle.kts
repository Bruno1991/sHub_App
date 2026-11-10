plugins {
    alias(libs.plugins.shub.android.feature)
}

android { namespace = "com.saile.shub.feature.camera" }

dependencies {
    implementation(project(":core:geo"))
    implementation(project(":data:device"))
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.effects)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidsvg)
}
