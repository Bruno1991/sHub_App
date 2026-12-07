plugins {
    alias(libs.plugins.shub.android.library)
}

android { namespace = "com.saile.shub.data.device" }

dependencies {
    implementation(libs.androidx.core.ktx)
}
