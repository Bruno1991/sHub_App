plugins {
    alias(libs.plugins.shub.android.feature)
}

android { namespace = "com.saile.shub.feature.sync" }

dependencies {
    implementation(project(":data:device"))
    implementation(project(":data:packages"))
    implementation(libs.androidx.work.runtime)
}
