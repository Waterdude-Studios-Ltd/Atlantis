package de.waterdu.atlantis.addon.gradle

import org.gradle.api.Project
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType

/**
 * Sets up unit tests for an addon: JUnit 5 in `src/test/java`, with the same classpath as the main code.
 *
 * Loom puts the remapped `atlantis-common` (a `modCompileOnly` dependency) and Minecraft on the test compile
 * classpath, but `atlantis-common` is not on the test runtime classpath. So each `Test` task also gets the compile
 * classpath of the main source set. The tests run without Minecraft's bootstrap and without mixins: methods that
 * Atlantis injects into Minecraft classes (such as `player.audience()`) do not exist at test runtime, and code that
 * reads registries must call `SharedConstants.tryDetectVersion()` and `Bootstrap.bootStrap()` first.
 */
object AddonTests {

    const val JUNIT_BOM = "org.junit:junit-bom:5.11.4"
    const val JUNIT_JUPITER = "org.junit.jupiter:junit-jupiter"
    const val JUNIT_LAUNCHER = "org.junit.platform:junit-platform-launcher"

    /**
     * Adds JUnit 5 to the test classpath, runs each `Test` task on the JUnit Platform, and adds the compile classpath
     * of the main source set to the classpath of each `Test` task.
     *
     * @param project the addon project, with the `java` plugin applied
     */
    fun configure(project: Project) = with(project) {
        dependencies.apply {
            add("testImplementation", platform(JUNIT_BOM))
            add("testImplementation", JUNIT_JUPITER)
            add("testRuntimeOnly", JUNIT_LAUNCHER)
            add("testCompileOnly", "org.jspecify:jspecify:1.0.0")
        }

        val main = extensions.getByType<SourceSetContainer>().getByName("main")
        tasks.withType<Test>().configureEach {
            useJUnitPlatform()
            classpath += main.compileClasspath
        }
    }
}
