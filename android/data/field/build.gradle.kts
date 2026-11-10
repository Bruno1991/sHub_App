plugins {
    alias(libs.plugins.shub.android.library)
    alias(libs.plugins.ksp)
}

android { namespace = "com.saile.shub.data.field" }

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":data:device"))
    implementation(project(":core:common"))
    api(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.kotlinx.coroutines.core)
}
