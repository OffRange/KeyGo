plugins {
    alias(libs.plugins.keygo.android.compose)
}

android {
    namespace = "de.davis.keygo.core.qr_scanner"

    flavorDimensions += listOf("store")
    productFlavors {
        create("playStore") {
            dimension = "store"
        }

        create("fdroid") {
            dimension = "store"
        }
    }
}

dependencies {
    implementation(libs.com.google.accompanist.permissions)

    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.compose)
    implementation(libs.androidx.camera.lifecycle)

    "playStoreImplementation"(libs.gms.mlkit.barcode.scanning)
    "fdroidImplementation"(libs.zxing.barcode.scanning)

    implementation(projects.core.security)
}
