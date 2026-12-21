import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {

    override fun apply(target: Project) = with(target) {
        with(pluginManager) {
            apply(catalog.plugin["android-application"])
        }

        extensions.configure<ApplicationExtension> {
            val major = configureCompileSdk(catalog)

            defaultConfig {
                minSdk = catalog.version["minSdk"]
                targetSdk = major
            }
        }
    }
}