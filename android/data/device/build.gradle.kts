plugins {
    alias(libs.plugins.shub.android.library)
}

android { namespace = "com.saile.shub.data.device" }

dependencies {
    implementation(project(":core:common"))
    implementation(libs.androidx.core.ktx)
}
