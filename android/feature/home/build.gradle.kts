plugins {
    alias(libs.plugins.shub.android.feature)
}

android { namespace = "com.saile.shub.feature.home" }

dependencies {
    implementation(project(":data:packages"))
}
