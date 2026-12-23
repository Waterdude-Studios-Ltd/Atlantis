package de.waterdu.atlantis.addon.gradle.lang

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider

/**
 * Reads the lang file, `META-INF/atlantis/lang.toml`, checks it with [LangSources], and writes its Java class with
 * [LangClassWriter] to [outputDirectory]. Without a lang file, the task only empties [outputDirectory]. The task fails
 * with every error of the file, and logs its warnings.
 */
@CacheableTask
abstract class GenerateLangClass : DefaultTask() {

    /**
     * The lang file. If it is not set, the project has no lang file and gets no class.
     */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val langFile: RegularFileProperty

    /**
     * The ID of the mod or addon that owns the texts. It must not be blank if the project has a lang file.
     */
    @get:Input
    abstract val modId: Property<String>

    /**
     * The package of the class. It must not be blank if the project has a lang file.
     */
    @get:Input
    abstract val packageName: Property<String>

    /**
     * The simple name of the class.
     */
    @get:Input
    abstract val className: Property<String>

    /**
     * The setting that sets [modId], which the error of a blank mod ID names. Defaults to
     * `atlantisLang { modId = ... }`.
     */
    @get:Internal
    abstract val modIdSetting: Property<String>

    /**
     * The setting that sets [packageName], which the error of a blank package names. Defaults to
     * `atlantisLang { packageName = ... }`.
     */
    @get:Internal
    abstract val packageNameSetting: Property<String>

    /**
     * The source folder that gets the class, in the folder of its package.
     */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    init {
        modIdSetting.convention("atlantisLang { modId = ... }")
        packageNameSetting.convention("atlantisLang { packageName = ... }")
    }

    /**
     * Empties the output folder, then reads the lang file and writes the class.
     *
     * @throws GradleException if the lang file has an error, or the mod ID, the package or the class name is not valid
     */
    @TaskAction
    fun generate() {
        val output = outputDirectory.get().asFile
        output.deleteRecursively()
        output.mkdirs()

        val file = langFile.orNull?.asFile ?: return
        val mod = modId.get()
        val javaPackage = packageName.get()
        if (mod.isBlank()) {
            throw GradleException("Set the mod ID of the lang class: ${modIdSetting.get()}")
        }

        if (javaPackage.isBlank()) {
            throw GradleException("Set the package of the lang class: ${packageNameSetting.get()}")
        }

        val java = try {
            val source = LangSources.parse(file.readText(Charsets.UTF_8), LangClassWriter.LANG_FILE)
            source.warnings.forEach { logger.warn(it) }
            LangClassWriter.write(source, mod, javaPackage, className.get())
        } catch (e: LangSourceException) {
            throw GradleException("The lang file ${file.path} is not valid:\n" + e.errors.joinToString("\n") { "  - $it" })
        } catch (e: IllegalArgumentException) {
            throw GradleException(e.message.orEmpty(), e)
        }

        val target = output.resolve(javaPackage.replace('.', '/')).resolve("${className.get()}.java")
        target.parentFile.mkdirs()
        target.writeText(java, Charsets.UTF_8)
    }
}

/**
 * Registers `generateLangClass` for the source set and adds its output to the Java sources of the source set, so that
 * the source set compiles the class. The lang file is the first `META-INF/atlantis/lang.toml` in the resource folders
 * of the source set. An absent provider counts as a blank value, which fails the task only if there is a lang file.
 *
 * @param modId the ID of the mod or addon that owns the texts
 * @param packageName the package of the class
 * @param className the simple name of the class
 * @param sourceSetName the name of the source set whose lang file to read
 * @return the task
 * @throws GradleException if the project already has the task, because it applies two plugins that register it
 */
fun Project.registerLangClass(
    modId: Provider<String>,
    packageName: Provider<String>,
    className: Provider<String>,
    sourceSetName: String = SourceSet.MAIN_SOURCE_SET_NAME,
): TaskProvider<GenerateLangClass> {
    val sourceSet = extensions.getByType(SourceSetContainer::class.java).getByName(sourceSetName)
    val taskName = if (sourceSetName == SourceSet.MAIN_SOURCE_SET_NAME) "generateLangClass" else "generate${sourceSetName.replaceFirstChar { it.uppercase() }}LangClass"
    if (taskName in tasks.names) {
        throw GradleException("The project already has the task $taskName. Apply the addon plugin (de.waterdu.atlantis.addon) or the lang plugin (de.waterdu.atlantis.lang), not both: the addon plugin writes the lang class too.")
    }

    val resourceDirs = sourceSet.resources.sourceDirectories
    val task = tasks.register(taskName, GenerateLangClass::class.java) {
        group = "atlantis"
        description = "Writes the lang class of the ${sourceSet.name} lang file."
        langFile.set(layout.file(provider { resourceDirs.files.map { it.resolve(LangClassWriter.LANG_FILE) }.firstOrNull { it.isFile } }))
        this.modId.set(modId.orElse(""))
        this.packageName.set(packageName.orElse(""))
        this.className.set(className)
        outputDirectory.set(layout.buildDirectory.dir("generated/sources/atlantisLang/${sourceSet.name}/java"))
    }
    sourceSet.java.srcDir(task)

    return task
}
