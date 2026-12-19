package de.waterdu.atlantis.addon.gradle

import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.testing.Test
import org.gradle.api.tasks.testing.junitplatform.JUnitPlatformOptions
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.named
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test as JUnitTest

/**
 * Tests the test setup that [AddonTests] gives an addon.
 */
class AddonTestsTest {

    /**
     * Checks that the test task runs on the JUnit Platform, that JUnit 5 is a test dependency, and that the test
     * classpath has the compile classpath of the main source set.
     */
    @JUnitTest
    fun testsRunWithJUnitAndTheMainClasspath() {
        val project = ProjectBuilder.builder().build()
        project.pluginManager.apply("java")
        val compileOnly = project.files("atlantis-common.jar")
        project.dependencies.add("compileOnly", compileOnly)

        AddonTests.configure(project)

        val test = project.tasks.named<Test>("test").get()
        val main = project.extensions.getByType<SourceSetContainer>().getByName("main")
        val testDependencies = project.configurations.getByName("testImplementation").dependencies.map { "${it.group}:${it.name}" }

        assertTrue(test.options is JUnitPlatformOptions)
        assertTrue("org.junit.jupiter:junit-jupiter" in testDependencies)

        listOf("testImplementation", "testRuntimeOnly", "testCompileOnly").forEach { project.configurations.getByName(it).dependencies.clear() }
        assertTrue(test.classpath.files.containsAll(main.compileClasspath.files))
        assertTrue(project.file("atlantis-common.jar") in test.classpath.files)
    }
}
