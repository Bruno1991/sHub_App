plugins {
    alias(libs.plugins.shub.android.library)
}

android { namespace = "com.saile.shub.data.packages" }

dependencies {
    api(project(":data:device"))
    implementation(project(":core:geo"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.sqlite.bundled)
    testImplementation(libs.sqlite.jdbc)
}
