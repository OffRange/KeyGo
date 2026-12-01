enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "KeyGoV2"
include(":app")
include(":automation-processor")
include(":automation")
include(":legacy-migration")
include(":core:item")
include(":core:util")
include(":core:security")
include(":core:biometrics")
include(":core:ui")
include(":core:rust")
include(":core:sync")
include(":core:qr-scanner")
include(":feature:credentials")
include(":feature:list_screen")
include(":feature:item:core")
include(":feature:item:create")
include(":feature:totp")
include(":feature:item:view")
include(":core:identity")
include(":feature:vault")
include(":feature:auth")
include(":feature:autofill")
include(":feature:credit-card")
include(":feature:settings")
include(":feature:backup")
include(":feature:onboarding")
include(":feature:password-health")
include(":feature:account")
