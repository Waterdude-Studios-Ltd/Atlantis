package de.waterdu.atlantis.addon.gradle

import org.gradle.api.GradleException
import org.gradle.testfixtures.ProjectBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Tests the checks of synced values in [GenerateClientClasses] on the compiled classes of `src/syncedExamples`. The
 * `SyncedScanTest` of `common` runs the scan of Atlantis on the same examples.
 */
class GenerateClientClassesTest {

    @TempDir
    lateinit var directory: File

    /**
     * Checks that the build accepts each declaration that Atlantis can read, in Java and Kotlin, inline functions
     * included.
     */
    @Test
    fun readableDeclarationsPass() {
        generate(main = listOf("JavaDeclarations", "KotlinDeclarations", "KotlinDeclarationsKt"))
    }

    /**
     * Checks that the build refuses each Java declaration that Atlantis cannot read, with the class, the line and the
     * rule.
     */
    @Test
    fun unreadableJavaDeclarationsFail() {
        mapOf(
            "NameParameter" to "declares a synced value whose name is not a string constant.",
            "TwoNames" to "declares a synced value whose name is not a string constant.",
            "DefaultName" to "declares a synced value whose name is not a string constant.",
            "InvalidName" to "declares the synced value \"Not Valid\", whose name is not a valid resource location path of at most 191 characters.",
            "TypeParameter" to "declares the synced value typed with a type that is not a class literal.",
            "ArrayType" to "declares the synced value array with an array type, which is not supported. Use a List in a record.",
            "MethodReference" to "declares a synced value through a method reference."
        ).forEach { (name, problem) ->
            val message = refusal(main = listOf("JavaRefusals\$$name"))

            assertTrue(Regex("example\\.synced\\.JavaRefusals\\$$name\\.declare \\(JavaRefusals\\.java:\\d+\\) ${Regex.escape(problem)}\n.*").matches(message), message)
            assertTrue("Synced.perPlayer(\"points\", Integer.class, 0)" in message, message)
        }
    }

    /**
     * Checks that two declarations of one name with other types fail, with both lines.
     */
    @Test
    fun twoTypesOfOneNameFail() {
        val line = lineOf("java", "JavaRefusals.java", "Synced.global(\"twice\", Integer.class")
        val message = refusal(main = listOf("JavaRefusals\$TwoTypes"))

        assertTrue("TwoTypes.declare (JavaRefusals.java:$line) and example.synced.JavaRefusals\$TwoTypes.declare (JavaRefusals.java:${line + 1}) declare the synced value twice" in message, message)
    }

    /**
     * Checks that the build refuses a Kotlin declaration that Atlantis cannot read, and names the line of the call for
     * an inline function.
     */
    @Test
    fun unreadableKotlinDeclarationsFail() {
        val helper = lineOf("kotlin", "KotlinRefusals.kt", "        Synced.global(name")
        val call = lineOf("kotlin", "KotlinRefusals.kt", "KotlinDeclarations.inlined(")
        val sameName = lineOf("kotlin", "KotlinRefusals.kt", "        declare(name, 0)")
        val message = refusal(main = listOf("KotlinHelper", "KotlinInlineCall", "KotlinSameName"))

        assertTrue("example.synced.KotlinHelper.declare (KotlinRefusals.kt:$helper) declares a synced value whose name is not a string constant." in message, message)
        assertTrue("example.synced.KotlinSameName.declare (KotlinRefusals.kt:$sameName) declares a synced value whose name is not a string constant." in message, message)
        assertTrue("example.synced.KotlinInlineCall.declare (KotlinRefusals.kt:$call) declares a synced value whose name is not a string constant." in message, message)
    }

    /**
     * Checks that an inline function that is called with two types fails with the lines of the two calls, not with its
     * own code.
     */
    @Test
    fun twoTypesOfAKotlinInlineFunctionFail() {
        val line = lineOf("kotlin", "KotlinRefusals.kt", "typed(0)")
        val message = refusal(main = listOf("KotlinTwoTypes"))

        assertTrue("KotlinTwoTypes.declare (KotlinRefusals.kt:$line) and example.synced.KotlinTwoTypes.declare (KotlinRefusals.kt:${line + 1}) declare the synced value typed" in message, message)
        assertTrue("global java.lang.Integer and global java.lang.String" in message, message)
    }

    /**
     * Checks that a client class that declares a synced value through a nested class of `Synced` fails.
     */
    @Test
    fun aDeclarationThroughANestedClassInClientCodeFails() {
        val message = refusal(client = listOf("JavaClient\$NestedDeclaration"))

        assertTrue("The client class example.synced.JavaClient\$NestedDeclaration declares a synced value with Synced.global." in message, message)
    }

    /**
     * Checks that each way to call `set` in client code fails, and that `main` can call it.
     */
    @Test
    fun setInClientCodeFails() {
        mapOf(
            "JavaClient\$GlobalSet" to "JavaDeclarations.season",
            "JavaClient\$PlayerSet" to "JavaDeclarations.points",
            "JavaClient\$SetReference" to "JavaDeclarations.season",
            "KotlinSet" to "KotlinDeclarations.getSeason()"
        ).forEach { (name, value) ->
            val message = refusal(client = listOf(name))

            assertTrue(message.startsWith("The client class example.synced.$name sets the synced value $value with set (") && message.endsWith("Only the server sets a value. Put this code in main."), message)
        }

        generate(main = listOf("JavaClient\$GlobalSet", "JavaClient\$PlayerSet", "KotlinSet"))
    }

    /**
     * Checks that client code can read synced values with `local()`, and that `get` of other types is no problem.
     */
    @Test
    fun localInClientCodePasses() {
        generate(client = listOf("JavaClient", "JavaClient\$Local", "KotlinLocal"))

        assertEquals("example.synced.JavaClient\nexample.synced.JavaClient\$Local\nexample.synced.KotlinLocal\n", directory.resolve("output/META-INF/atlantis/client-classes.txt").readText())
    }

    /**
     * Checks that `main` can read synced values with `get`.
     */
    @Test
    fun getInMainPasses() {
        generate(main = listOf("JavaClient\$GlobalGet", "JavaClient\$PlayerGet", "KotlinGet"))
    }

    /**
     * Checks that each way to call `get` in Java client code fails, with the class, the synced value if it is known,
     * the line and `local()`.
     */
    @Test
    fun getInJavaClientCodeFails() {
        mapOf(
            "GlobalGet" to "the synced value JavaDeclarations.season",
            "PlayerGet" to "the synced value JavaDeclarations.points",
            "InLambda" to "the synced value JavaDeclarations.season",
            "Reference" to "the synced value JavaDeclarations.season",
            "UnboundReference" to "a synced value"
        ).forEach { (name, value) ->
            val message = refusal(client = listOf("JavaClient\$$name"))

            assertTrue(
                Regex("The client class example\\.synced\\.JavaClient\\$$name reads $value with get \\(JavaClient\\.java:\\d+\\)\\. get reads the server, so it fails on a client of a server\\. Use local\\(\\)\\.")
                    .matches(message),
                message
            )
        }
    }

    /**
     * Checks that each way to call `get` in Kotlin client code fails, also in a lambda and a method reference that
     * kotlinc puts in classes of their own.
     */
    @Test
    fun getInKotlinClientCodeFails() {
        val line = lineOf("kotlin", "KotlinClient.kt", "KotlinDeclarations.season.get()")
        mapOf("KotlinGet" to "KotlinDeclarations.getSeason()", "KotlinLambda" to "KotlinDeclarations.getPoints()", "KotlinReference" to "").forEach { (name, value) ->
            val message = refusal(client = classNames().filter { it == name || it.startsWith("$name\$") })

            assertTrue("The client class example.synced.$name" in message && value in message && "Use local()." in message, message)
        }

        assertTrue("(KotlinClient.kt:$line)" in refusal(client = listOf("KotlinGet")))
    }

    /**
     * Runs the task and expects it to fail.
     *
     * @param main the names of the example classes in `main`
     * @param client the names of the example classes in `client`
     * @return the message of the failure
     */
    private fun refusal(main: List<String> = emptyList(), client: List<String> = emptyList()): String =
        assertThrows(GradleException::class.java, { generate(main, client) }, "$main $client").message.orEmpty()

    /**
     * Runs the task on example classes.
     *
     * @param main the names of the example classes in `main`
     * @param client the names of the example classes in `client`
     */
    private fun generate(main: List<String> = emptyList(), client: List<String> = emptyList()) {
        val project = ProjectBuilder.builder().withProjectDir(directory.resolve("project").apply { mkdirs() }).build()
        val metadata = directory.resolve("addon.json").apply { writeText("""{"id": "example", "version": "1.0.0", "client": "optional"}""") }
        project.tasks.register("generate", GenerateClientClasses::class.java).get().apply {
            mainClasses.from(classFolder("main", main))
            classes.from(classFolder("client", client))
            this.metadata.set(metadata)
            outputDirectory.set(directory.resolve("output"))
        }.generate()
    }

    /**
     * Makes a class folder with copies of example classes.
     *
     * @param name the name of the folder
     * @param classes the names of the classes, without their package
     * @return the folder
     */
    private fun classFolder(name: String, classes: List<String>): File {
        val folder = directory.resolve(name).apply { deleteRecursively() }
        classes.forEach { className ->
            val path = "$PACKAGE/$className.class"
            val bytes = requireNotNull(javaClass.classLoader.getResourceAsStream(path)) { "no class $path" }.use { it.readBytes() }
            folder.resolve(path).apply { parentFile.mkdirs() }.writeBytes(bytes)
        }

        return folder.apply { mkdirs() }
    }

    /**
     * @return the names of all example classes in Kotlin, without their package
     */
    private fun classNames(): List<String> {
        val folder = File(requireNotNull(javaClass.classLoader.getResource("$PACKAGE/KotlinGet.class")).toURI()).parentFile
        return folder.list().orEmpty().filter { it.endsWith(".class") }.map { it.removeSuffix(".class") }
    }

    /**
     * Finds a line of an example.
     *
     * @param language the folder of the language
     * @param file the name of the source file
     * @param text a text that only this line has
     * @return the number of the line
     */
    private fun lineOf(language: String, file: String, text: String): Int =
        File("src/syncedExamples/$language/$PACKAGE/$file").readLines().withIndex().single { text in it.value }.index + 1

    /**
     * The place of the examples.
     */
    private companion object {
        const val PACKAGE = "example/synced"
    }
}
