package de.waterdu.atlantis.addon.gradle.runs

import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Tests the `client` source set that the addon plugin turns on for every addon, and the list of its classes,
 * `META-INF/atlantis/client-classes.txt`, in real addon builds.
 */
class ClientSourceSetTest {

    /**
     * Checks that a Java class in `src/client/java` goes into the jar, that the list in the jar names it and its nested
     * class in sorted order, and that a reused configuration cache keeps the task up to date. The first run does not
     * use the configuration cache, because Loom writes the Minecraft jars of a new Loom cache while it configures, and
     * that makes the next run calculate the task graph again.
     */
    @Test
    fun aClientClassIsListed() {
        val build = addon("client-java", "optional")
        build.files["src/client/java/example/ExampleClient.java"] = """
            |package example;
            |
            |import net.minecraft.client.Minecraft;
            |
            |public final class ExampleClient {
            |    public static Minecraft minecraft() {
            |        return Minecraft.getInstance();
            |    }
            |
            |    static final class Hud {
            |    }
            |}
            |""".trimMargin()

        build.run("jar")

        val entries = jarEntries(build)
        assertTrue("example/ExampleClient.class" in entries, "the jar holds the client class: $entries")
        assertTrue("example/Example.class" in entries, "the jar holds the main class: $entries")
        assertEquals("example.ExampleClient\nexample.ExampleClient\$Hud\n", clientClasses(build))

        build.runAgain("jar", "--configuration-cache")
        val again = build.runAgain("jar", "--configuration-cache")
        assertTrue("Configuration cache entry reused." in again.output, again.output)
        assertEquals(TaskOutcome.UP_TO_DATE, again.task(":$TASK")?.outcome)
    }

    /**
     * Checks that the list names the Kotlin classes of `src/client/kotlin`.
     */
    @Test
    fun kotlinClientClassesAreListed() {
        val build = addon("client-kotlin", "required")
        build.addonPluginRequest = "kotlin(\"jvm\") version \"2.2.20\"\n    id(\"de.waterdu.atlantis.addon\")"
        build.files["src/client/kotlin/example/Hud.kt"] = """
            |package example
            |
            |import net.minecraft.client.Minecraft
            |
            |object Hud {
            |    fun minecraft(): Minecraft = Minecraft.getInstance()
            |}
            |""".trimMargin()

        build.run("jar")

        val entries = jarEntries(build)
        assertTrue("example/Hud.class" in entries, "the jar holds the Kotlin client class: $entries")
        assertEquals("example.Hud\n", clientClasses(build))
    }

    /**
     * Checks that an addon without client code and without `client` in its `addon.json` builds as before: the jar has
     * no list, and its entries are the main classes and resources, the permission manifest and the manifest.
     */
    @Test
    fun aServerOnlyAddonBuildsAsBefore() {
        val build = addon("server-only", null)

        val output = build.run("jar").output

        assertNull(clientClasses(build), "a jar without client classes has no list")
        assertEquals(
            setOf("META-INF/", "META-INF/MANIFEST.MF", "META-INF/atlantis/", "META-INF/atlantis/permissions.json", "addon.json", "example/", "example/Example.class"),
            jarEntries(build).toSet()
        )
        assertFalse("has no client classes" in output, "a server-only addon gets no warning: $output")
    }

    /**
     * Checks that `client` other than `none` without a client class gives a warning and still builds.
     */
    @Test
    fun aClientPartWithoutClassesWarns() {
        val build = addon("client-empty", "optional")

        val output = build.run("jar").output

        assertTrue("addon.json sets client to \"optional\", but the client source set has no classes." in output, output)
        assertNull(clientClasses(build))
    }

    /**
     * Checks that a `main` class cannot use a client class of Minecraft, because `main` compiles against the classes of
     * the server.
     */
    @Test
    fun mainCannotUseAClientClass() {
        val build = addon("main-uses-client", null)
        build.files["src/main/java/example/Example.java"] = """
            |package example;
            |
            |import net.minecraft.client.Minecraft;
            |
            |public final class Example {
            |    public static Minecraft minecraft() {
            |        return Minecraft.getInstance();
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("compileJava").output

        assertTrue("package net.minecraft.client does not exist" in output, output)
    }

    /**
     * Checks that a `main` class that names the client API of Atlantis fails the jar and names the class and the type,
     * because a dedicated server never loads `de.waterdu.atlantis.client`, and that the same call in a `client` class
     * builds.
     */
    @Test
    fun onlyTheClientSourceSetNamesTheClientApiOfAtlantis() {
        val build = addon("main-uses-client-api", "optional")
        val call = """
            |package example;
            |
            |import de.waterdu.atlantis.client.ClientMods;
            |
            |public final class %s {
            |    public static void listen() {
            |        ClientMods.client();
            |    }
            |}
            |""".trimMargin()
        build.files["src/main/java/example/Example.java"] = call.format("Example")

        val output = build.fail("jar").output

        assertTrue("The main class example.Example names de.waterdu.atlantis.client.ClientDelegate, de.waterdu.atlantis.client.ClientMods, which a dedicated server never loads. Move the code to src/client." in output, output)

        build.files["src/main/java/example/Example.java"] = "package example;\n\npublic final class Example {\n}\n"
        build.files["src/client/java/example/ExampleClient.java"] = call.format("ExampleClient")
        build.run("jar")

        assertEquals("example.ExampleClient\n", clientClasses(build))
    }

    /**
     * Checks that a Kotlin `main` class that names the client API of Atlantis only in a generic signature fails the
     * jar, also in an addon without client code and without `client` in its `addon.json`.
     */
    @Test
    fun aKotlinMainClassThatNamesTheClientApiOfAtlantisFails() {
        val build = addon("main-uses-client-api-kotlin", null)
        build.addonPluginRequest = KOTLIN_PLUGINS
        build.files["src/main/kotlin/example/Hud.kt"] = """
            |package example
            |
            |import de.waterdu.atlantis.client.ClientDelegate
            |
            |object Hud {
            |    fun delegates(): List<ClientDelegate> = emptyList()
            |}
            |""".trimMargin()

        val output = build.fail("jar").output

        assertTrue("The main class example.Hud names de.waterdu.atlantis.client.ClientDelegate, which a dedicated server never loads. Move the code to src/client." in output, output)
    }

    /**
     * Checks that client classes fail the build when `client` is `none`, and that the message names `client` and
     * `"none"`.
     */
    @Test
    fun clientNoneWithClientClassesFails() {
        val build = addon("client-none", "none")
        build.files["src/client/java/example/ExampleClient.java"] = "package example;\n\npublic final class ExampleClient {\n}\n"

        val output = build.fail("jar").output

        assertTrue("addon.json sets client to \"none\", but the client source set has classes: example.ExampleClient." in output, output)
    }

    /**
     * Checks that client classes fail the build when `addon.json` has no `client` value, and that the message says that
     * this means `"none"`.
     */
    @Test
    fun clientClassesWithoutAClientValueFail() {
        val build = addon("client-missing", null)
        build.files["src/client/java/example/ExampleClient.java"] = "package example;\n\npublic final class ExampleClient {\n}\n"

        val output = build.fail("jar").output

        assertTrue("addon.json has no client value, which means \"none\", but the client source set has classes: example.ExampleClient." in output, output)
    }

    /**
     * Checks that a message record in the client source set fails to compile with a message that says that it belongs
     * in `main`.
     */
    @Test
    fun aMessageRecordInTheClientSourceSetIsRefused() {
        val build = addon("client-message", "optional")
        build.files["src/client/java/example/Ping.java"] = """
            |package example;
            |
            |import de.waterdu.atlantis.network.AddonMessage;
            |
            |public record Ping(int count) implements AddonMessage {
            |}
            |""".trimMargin()

        val output = build.fail("compileClientJava").output

        assertTrue("message example.Ping is in the client source set. Messages must be in main." in output, output)
    }

    /**
     * Checks that an `@Addon` class with an `@Addon.Setup` method in the client source set fails to compile with
     * messages that name both and say that they belong in `main`.
     */
    @Test
    fun addonSetupInTheClientSourceSetIsRefused() {
        val build = addon("client-setup", "optional")
        build.files["src/client/java/example/ExampleClient.java"] = """
            |package example;
            |
            |import de.waterdu.atlantis.trident.Addon;
            |
            |@Addon
            |public final class ExampleClient {
            |    @Addon.Setup
            |    static void setup() {
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("compileClientJava").output

        assertTrue("@Addon class example.ExampleClient is in the client source set. It must be in main." in output, output)
        assertTrue("@Addon.Setup method example.ExampleClient.setup is in the client source set. It must be in main." in output, output)
    }

    /**
     * Checks that a synced value that a client class declares fails the build of the client classes, not only the jar,
     * with a message that names the class and says that synced values belong in `main`.
     */
    @Test
    fun aSyncedDeclarationInTheClientSourceSetIsRefused() {
        val build = addon("client-synced", "optional")
        build.files["src/client/java/example/ExampleClient.java"] = """
            |package example;
            |
            |import de.waterdu.atlantis.network.Synced;
            |
            |public final class ExampleClient {
            |    public static Synced.Global<Integer> points;
            |
            |    static void declare() {
            |        points = Synced.global("points", Integer.class, 0);
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("clientClasses").output

        assertTrue("The client class example.ExampleClient declares a synced value with Synced.global. Synced values must be declared in main." in output, output)
    }

    /**
     * Checks that a per-player synced value that a client class declares fails the build.
     */
    @Test
    fun aPerPlayerSyncedDeclarationInTheClientSourceSetIsRefused() {
        val build = addon("client-synced-player", "optional")
        build.files["src/client/java/example/ExampleClient.java"] = """
            |package example;
            |
            |import de.waterdu.atlantis.network.Synced;
            |
            |public final class ExampleClient {
            |    public static Synced.PerPlayer<Integer> points;
            |
            |    static void declare() {
            |        points = Synced.perPlayer("points", Integer.class, 0);
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("jar").output

        assertTrue("The client class example.ExampleClient declares a synced value with Synced.perPlayer. Synced values must be declared in main." in output, output)
    }

    /**
     * Checks that a synced value that a Kotlin client class declares fails the build.
     */
    @Test
    fun aKotlinSyncedDeclarationInTheClientSourceSetIsRefused() {
        val build = addon("client-synced-kotlin", "optional")
        build.addonPluginRequest = "kotlin(\"jvm\") version \"2.2.20\"\n    id(\"de.waterdu.atlantis.addon\")"
        build.files["src/client/kotlin/example/Hud.kt"] = """
            |package example
            |
            |import de.waterdu.atlantis.network.Synced
            |
            |object Hud {
            |    lateinit var points: Synced.Global<Int>
            |
            |    fun declare() {
            |        points = Synced.global("points", Int::class.javaObjectType, 0)
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("jar").output

        assertTrue("The client class example.Hud declares a synced value with Synced.global. Synced values must be declared in main." in output, output)
    }

    /**
     * Checks that a client class that calls `get` or `set` of a synced value fails the build of the client
     * classes, that `local()` passes, and that a declaration that Atlantis cannot read fails the build of the jar.
     */
    @Test
    fun syncedValuesAreChecked() {
        val build = addon("synced-checks", "optional")
        val main = """
            |package example;
            |
            |import de.waterdu.atlantis.network.Synced;
            |
            |public final class Example {
            |    public static Synced.Global<String> season;
            |
            |    static void setup() {
            |        season = Synced.global("season", String.class, "none");
            |    }
            |}
            |""".trimMargin()
        val client = """
            |package example;
            |
            |public final class ExampleClient {
            |    static String season() {
            |        return Example.season.get();
            |    }
            |}
            |""".trimMargin()
        build.files["src/main/java/example/Example.java"] = main
        build.files["src/client/java/example/ExampleClient.java"] = client

        val get = build.fail("clientClasses").output
        assertTrue("The client class example.ExampleClient reads the synced value Example.season with get (ExampleClient.java:5)." in get, get)

        build.files["src/client/java/example/ExampleClient.java"] = client.replace("static String season()", "static void season()").replace("return Example.season.get()", "Example.season.set(\"winter\")")
        val set = build.fail("clientClasses").output
        assertTrue("The client class example.ExampleClient sets the synced value Example.season with set (ExampleClient.java:5)." in set, set)

        build.files["src/client/java/example/ExampleClient.java"] = client.replace("get()", "local()")
        build.run("jar")

        build.files["src/main/java/example/Example.java"] = main.replace("setup()", "setup(String name)").replace("\"season\"", "name")
        val declaration = build.fail("jar").output
        assertTrue("example.Example.setup (Example.java:9) declares a synced value whose name is not a string constant." in declaration, declaration)
    }

    /**
     * Checks that a method reference to `Synced.global` in a client class fails the build.
     */
    @Test
    fun aSyncedMethodReferenceInTheClientSourceSetIsRefused() {
        val build = addon("client-synced-reference", "optional")
        build.files["src/client/java/example/ExampleClient.java"] = """
            |package example;
            |
            |import de.waterdu.atlantis.network.Synced;
            |
            |public final class ExampleClient {
            |    interface Declaration {
            |        Synced.Global<Integer> declare(String name, Class<Integer> type, Integer defaultValue);
            |    }
            |
            |    static final Declaration DECLARATION = Synced::global;
            |}
            |""".trimMargin()

        val output = build.fail("jar").output

        assertTrue("The client class example.ExampleClient declares a synced value with Synced.global. Synced values must be declared in main." in output, output)
    }

    /**
     * Checks that `@Addon` and its lifecycle annotations on Kotlin client classes fail the build, because Kotlin gets no
     * check from Atlantis' annotation processors, with messages that name each class and method and say that they
     * belong in `main`.
     */
    @Test
    fun kotlinAddonAnnotationsInTheClientSourceSetAreRefused() {
        val build = addon("client-addon-kotlin", "optional")
        build.addonPluginRequest = KOTLIN_PLUGINS
        build.files["src/client/kotlin/example/Hud.kt"] = """
            |package example
            |
            |import com.google.gson.JsonElement
            |import com.google.gson.JsonObject
            |import de.waterdu.atlantis.trident.Addon
            |
            |@Addon
            |object Hud {
            |    @Addon.Setup
            |    @JvmStatic
            |    fun setup() {
            |    }
            |
            |    @Addon.Teardown
            |    @JvmStatic
            |    fun teardown() {
            |    }
            |
            |    @Addon.Persist
            |    @JvmStatic
            |    fun persist(): JsonElement = JsonObject()
            |
            |    @Addon.Restore
            |    @JvmStatic
            |    fun restore(state: JsonElement) {
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("jar").output

        assertTrue("@Addon class example.Hud is in the client source set. It must be in main." in output, output)
        for (annotation in listOf("Setup", "Teardown", "Persist", "Restore")) {
            val method = annotation.lowercase()
            assertTrue("@Addon.$annotation method example.Hud.$method is in the client source set. It must be in main." in output, output)
        }
    }

    /**
     * Checks that Kotlin client classes that implement `AddonMessage` or `AddonRequest` fail the build, with messages
     * that name each class and say that messages belong in `main`.
     */
    @Test
    fun kotlinMessagesInTheClientSourceSetAreRefused() {
        val build = addon("client-message-kotlin", "optional")
        build.addonPluginRequest = KOTLIN_PLUGINS
        build.files["src/client/kotlin/example/Ping.kt"] = """
            |package example
            |
            |import de.waterdu.atlantis.network.AddonMessage
            |import de.waterdu.atlantis.network.AddonRequest
            |
            |data class Ping(val count: Int) : AddonMessage
            |
            |data class Ask(val count: Int) : AddonRequest<Ping>
            |""".trimMargin()

        val output = build.fail("jar").output

        assertTrue("message example.Ping is in the client source set. Messages must be in main." in output, output)
        assertTrue("message example.Ask is in the client source set. Messages must be in main." in output, output)
    }

    /**
     * Checks that a Kotlin `@Addon.Client` method in an object builds, and that two in the client source set fail the
     * build with a message that names both.
     */
    @Test
    fun kotlinClientEntryPointsAreChecked() {
        val build = addon("client-entry-kotlin", "optional")
        build.addonPluginRequest = KOTLIN_PLUGINS
        build.files["src/client/kotlin/example/Hud.kt"] = """
            |package example
            |
            |import de.waterdu.atlantis.trident.Addon
            |
            |object Hud {
            |    @Addon.Client
            |    @JvmStatic
            |    fun client() {
            |    }
            |}
            |""".trimMargin()

        build.run("jar")
        assertEquals("example.Hud\n", clientClasses(build))

        build.files["src/client/kotlin/example/Overlay.kt"] = """
            |package example
            |
            |import de.waterdu.atlantis.trident.Addon
            |
            |class Overlay {
            |    companion object {
            |        @Addon.Client
            |        @JvmStatic
            |        fun client() {
            |        }
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("jar").output

        assertTrue("The client source set has more than one @Addon.Client method: example.Hud.client, example.Overlay.client. An addon has at most one." in output, output)
    }

    /**
     * Checks that a Kotlin `@Addon.Client` method that would never run fails the build in the words of the Java
     * processor: one in an object without `@JvmStatic`, which is not static, and a static one with a parameter.
     */
    @Test
    fun kotlinClientMethodsOfTheWrongShapeAreRefused() {
        val build = addon("client-entry-shape-kotlin", "optional")
        build.addonPluginRequest = KOTLIN_PLUGINS
        build.files["src/client/kotlin/example/Hud.kt"] = """
            |package example
            |
            |import de.waterdu.atlantis.trident.Addon
            |
            |object Hud {
            |    @Addon.Client
            |    fun client() {
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("jar").output

        assertTrue("client must be a static ()V method: example.Hud.client is not static. In Kotlin, add @JvmStatic to it." in output, output)

        build.files["src/client/kotlin/example/Hud.kt"] = """
            |package example
            |
            |import de.waterdu.atlantis.trident.Addon
            |
            |object Hud {
            |    @Addon.Client
            |    @JvmStatic
            |    fun client(count: Int) {
            |    }
            |}
            |""".trimMargin()

        val again = build.fail("jar").output

        assertTrue("client must be a static ()V method: example.Hud.client is (I)V." in again, again)
    }

    /**
     * Checks that a Kotlin `@Addon.Client` method in a companion object with a name of its own builds, because
     * `@JvmStatic` puts the static method into the outer class, and that a method without `@JvmStatic` there fails.
     */
    @Test
    fun aNamedCompanionObjectCanHoldTheClientEntryPoint() {
        val build = addon("client-entry-named-companion", "optional")
        build.addonPluginRequest = KOTLIN_PLUGINS
        val hud = """
            |package example
            |
            |import de.waterdu.atlantis.trident.Addon
            |
            |class Hud {
            |    companion object Entry {
            |        @Addon.Client
            |        @JvmStatic
            |        fun client() {
            |        }
            |    }
            |}
            |""".trimMargin()
        build.files["src/client/kotlin/example/Hud.kt"] = hud

        build.run("jar")

        assertEquals("example.Hud\nexample.Hud\$Entry\n", clientClasses(build))

        build.files["src/client/kotlin/example/Hud.kt"] = hud.replace("        @JvmStatic\n", "")
        val output = build.fail("jar").output

        assertTrue("client must be a static ()V method: example.Hud\$Entry.client is not static. In Kotlin, add @JvmStatic to it." in output, output)
    }

    /**
     * Checks that a client class that names a Fabric type fails the build and that the message names both, here
     * `EnvType` in code, which compiles because the plugin puts it on the class path. The annotation `@Environment` on
     * a class, a field and a method is allowed.
     */
    @Test
    fun aClientClassThatNamesAFabricTypeFails() {
        val build = addon("client-fabric-type", "optional")
        val annotated = """
            |package example;
            |
            |import net.fabricmc.api.EnvType;
            |import net.fabricmc.api.Environment;
            |
            |@Environment(EnvType.CLIENT)
            |public final class ExampleClient {
            |    @Environment(EnvType.CLIENT)
            |    static int width;
            |
            |    @Environment(EnvType.CLIENT)
            |    static String side() {
            |        return "client";
            |    }
            |}
            |""".trimMargin()
        build.files["src/client/java/example/ExampleClient.java"] = annotated

        build.run("jar")

        build.files["src/client/java/example/ExampleClient.java"] = annotated.replace("\"client\"", "EnvType.CLIENT.name()")
        val output = build.fail("clientClasses").output

        assertTrue("The client class example.ExampleClient names net.fabricmc.api.EnvType, which NeoForge does not have. Client code may name Fabric types only in the annotation @Environment." in output, output)
    }

    /**
     * Checks that `addonClientElements`, which the client runs of NeoForge load, has the resources folder of `client`
     * that the build script sets after it applied the plugin.
     */
    @Test
    fun theClientElementsFollowTheResourcesFolder() {
        val build = addon("client-resources-dir", "optional")
        build.build = """
            |sourceSets.named("client") { output.setResourcesDir(layout.buildDirectory.dir("elsewhere")) }
            |
            |tasks.register("probe") {
            |    val files = configurations.named("addonClientElements").map { it.outgoing.artifacts.files.files.map(File::getName) }
            |    doLast { println("PROBE " + files.get()) }
            |}
            |""".trimMargin()

        val output = build.run("probe").output

        assertTrue(Regex("PROBE \\[.*\\belsewhere\\b.*]").containsMatchIn(output), output)
    }

    /**
     * Checks that a client class whose name Trident refuses at runtime fails the build and is named, here the class of
     * an object in a Kotlin function whose back-ticked name has a space.
     */
    @Test
    fun aClientClassNameThatTridentRefusesFailsTheBuild() {
        val build = addon("client-class-name-kotlin", "optional")
        build.addonPluginRequest = KOTLIN_PLUGINS
        build.files["src/client/kotlin/example/Hud.kt"] = """
            |package example
            |
            |fun `draw hud`(): Runnable = object : Runnable {
            |    override fun run() {
            |    }
            |}
            |""".trimMargin()

        val output = build.fail("jar").output

        val message = Regex("The client class example\\.HudKt\\S* hud\\S* has a name that Trident refuses: each part between the dots may hold only Java identifier characters and -\\. Rename it\\.")
        assertTrue(message.containsMatchIn(output), output)
    }

    /**
     * Checks that a client class that uses a client class of Minecraft, which Loom marks with `@Environment`, compiles
     * with `-Werror` and without the warning of an unknown `EnvType` constant, and that client code still cannot import
     * other classes of Fabric Loader.
     */
    @Test
    fun aClientClassCompilesWithoutTheEnvTypeWarning() {
        val build = addon("client-env-type", "optional")
        build.build = WERROR
        build.files["src/client/java/example/ExampleClient.java"] = """
            |package example;
            |
            |import net.minecraft.client.Minecraft;
            |
            |public final class ExampleClient {
            |    public static Minecraft minecraft() {
            |        return Minecraft.getInstance();
            |    }
            |}
            |""".trimMargin()

        val output = build.run("compileClientJava").output

        assertFalse("unknown enum constant" in output, output)

        build.files["src/client/java/example/Loader.java"] = """
            |package example;
            |
            |import net.fabricmc.loader.api.FabricLoader;
            |
            |public final class Loader {
            |    public static FabricLoader loader() {
            |        return FabricLoader.getInstance();
            |    }
            |}
            |""".trimMargin()
        val loader = build.fail("compileClientJava").output

        assertTrue("package net.fabricmc.loader.api does not exist" in loader, loader)
    }

    /**
     * Checks that a client class in the `mixins` or `server` list of a mixin config that `addon.json` lists fails the
     * build with a message that names the config and the class and says to move it to `client`, and that it builds in
     * the `client` list.
     */
    @Test
    fun aClientMixinInTheWrongListFails() {
        val build = addon("client-mixin-list", "optional")
        build.files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0", "client": "optional", "mixins": ["functional.mixins.json"]}"""
        build.files["src/client/java/example/mixin/HudMixin.java"] = "package example.mixin;\n\npublic final class HudMixin {\n}\n"
        build.files["src/client/java/example/mixin/screen/ScreenMixin.java"] = "package example.mixin.screen;\n\npublic final class ScreenMixin {\n}\n"
        build.files["src/main/resources/functional.mixins.json"] = mixinConfig(mixins = "\"HudMixin\"", server = "\"screen.ScreenMixin\"", client = "")

        val output = build.fail("jar").output

        assertTrue("The mixin config functional.mixins.json lists the client class example.mixin.HudMixin in \"mixins\". A dedicated server does not have it, so move it to \"client\"." in output, output)
        assertTrue("The mixin config functional.mixins.json lists the client class example.mixin.screen.ScreenMixin in \"server\". A dedicated server does not have it, so move it to \"client\"." in output, output)

        build.files["src/main/resources/functional.mixins.json"] = mixinConfig(mixins = "", server = "", client = "\"HudMixin\", \"screen.ScreenMixin\"")
        build.run("jar")
    }

    /**
     * Gives a mixin config with the package `example.mixin` and the given lists.
     *
     * @param mixins the entries of `mixins`, as JSON strings joined by commas
     * @param server the entries of `server`, as JSON strings joined by commas
     * @param client the entries of `client`, as JSON strings joined by commas
     * @return the text of the config
     */
    private fun mixinConfig(mixins: String, server: String, client: String): String =
        """{"required": true, "package": "example.mixin", "compatibilityLevel": "JAVA_21", "mixins": [$mixins], "server": [$server], "client": [$client]}"""

    /**
     * Makes an addon build with a main class and an `addon.json`.
     *
     * @param name the name of the folder of the build
     * @param client the `client` value of `addon.json`, or `null` to leave it out
     * @return the build
     */
    private fun addon(name: String, client: String?): AddonBuild {
        val build = AddonBuild(name)
        val clientValue = client?.let { ", \"client\": \"$it\"" }.orEmpty()
        build.files["src/main/resources/addon.json"] = """{"id": "functional", "version": "1.0.0"$clientValue}"""
        build.files["src/main/java/example/Example.java"] = "package example;\n\npublic final class Example {\n}\n"
        return build
    }

    /**
     * Lists the entries of the jar of a build.
     *
     * @param build the build
     * @return the names of the entries
     */
    private fun jarEntries(build: AddonBuild): List<String> = ZipFile(jar(build)).use { zip -> zip.entries().toList().map { it.name } }

    /**
     * Reads the list of client classes in the jar of a build.
     *
     * @param build the build
     * @return the text of the list, or `null` if the jar has no list
     */
    private fun clientClasses(build: AddonBuild): String? = ZipFile(jar(build)).use { zip ->
        zip.getEntry(LIST)?.let { entry -> zip.getInputStream(entry).use { it.readBytes().decodeToString() } }
    }

    /**
     * Finds the jar of a build.
     *
     * @param build the build
     * @return the jar
     */
    private fun jar(build: AddonBuild): File = build.dir.resolve("build/libs").listFiles { file -> file.name.endsWith(".jar") }
        ?.singleOrNull()
        ?: throw AssertionError("The build has no single jar in build/libs")

    private companion object {
        const val TASK = "generateClientClasses"
        const val LIST = "META-INF/atlantis/client-classes.txt"
        const val KOTLIN_PLUGINS = "kotlin(\"jvm\") version \"2.2.20\"\n    id(\"de.waterdu.atlantis.addon\")"
        const val WERROR = "tasks.named<JavaCompile>(\"compileClientJava\") { options.compilerArgs.add(\"-Werror\") }"
    }
}
