import com.android.build.api.dsl.CommonExtension
import org.gradle.api.artifacts.VersionCatalog

/**
 * Configures compile sdk and returns the major version part
 */
internal fun CommonExtension.configureCompileSdk(catalog: VersionCatalog): Int {
    val (major, minor) = catalog.findVersion("compileSdk").get().requiredVersion
        .split('.')
        .map(String::toInt)
        .let { it[0] to it.getOrElse(1) { 0 } }

    compileSdk {
        version = release(major) { minorApiLevel = minor }
    }

    return major
}
