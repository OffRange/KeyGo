plugins {
    alias(libs.plugins.keygo.android.compose)
}

android {
    namespace = "de.davis.keygo.core.util"

    testFixtures {
        enable = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

dependencies {
    implementation(libs.okhttp)

    api(libs.androidx.datastore)
    api(libs.google.protobuf.kotlin.lite)

    testImplementation(libs.robolectric)

    testFixturesImplementation(libs.kotlin.test)
    testFixturesImplementation(libs.kotlinx.coroutines.core)
    testFixturesImplementation(project.dependencies.platform(libs.androidx.compose.bom))
    testFixturesImplementation(libs.androidx.compose.runtime) {
        because("https://issuetracker.google.com/issues/259523353#comment32")
    }
}
