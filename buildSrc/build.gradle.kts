plugins {
    `kotlin-dsl`
}

kotlin {
    jvmToolchain(19)
}

dependencies {
    implementation(libs.kotlinGradlePlugin)
}
