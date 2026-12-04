plugins {
    alias(libs.plugins.keygo.android.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "de.davis.keygo.feature.totp"
}

dependencies {
    implementation(projects.core.rust)
    implementation(projects.core.ui)
    implementation(projects.core.security)
    implementation(projects.core.item)
    implementation(projects.core.util)
    implementation(projects.feature.listScreen)

    testImplementation(testFixtures(projects.core.security))
    testImplementation(testFixtures(projects.core.item))
    testImplementation(testFixtures(projects.core.util))
    testImplementation(testFixtures(projects.core.rust))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.junit)
}
