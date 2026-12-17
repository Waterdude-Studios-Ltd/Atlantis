package de.waterdu.atlantis.tine.gradle

import org.gradle.api.Action
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Nested

/**
 * The `tine { }` extension of the Tine plugin.
 */
abstract class TineExtension {

    /**
     * Whether `assemble`, and so `build`, also writes the Tine file `build/libs/<name>-<version>.tine`, a copy of the
     * jar for the `mods` folder of a server, where the loaders do not see it. The `tineFile` task writes it in any case.
     * Defaults to the Gradle property `tine.tineFile`, or `false`.
     */
    abstract val tineFile: Property<Boolean>

    /**
     * The settings of the Tine's update JSON.
     */
    @get:Nested
    abstract val updates: TineUpdatesExtension

    /**
     * Configures the settings of the Tine's update JSON.
     *
     * @param action the action that configures [updates]
     */
    fun updates(action: Action<in TineUpdatesExtension>) = action.execute(updates)

    /**
     * The hotswap settings of the Tine Server run.
     */
    @get:Nested
    abstract val hotswap: TineHotswapExtension

    /**
     * Configures the hotswap settings of the Tine Server run.
     *
     * @param action the action that configures [hotswap]
     */
    fun hotswap(action: Action<in TineHotswapExtension>) = action.execute(hotswap)

    /**
     * The settings of the lang class. The mod ID is always the `id` of `tine.json`.
     */
    @get:Nested
    abstract val lang: LangExtension

    /**
     * Configures the package and the name of the lang class.
     *
     * @param action the action that configures [lang]
     */
    fun lang(action: Action<in LangExtension>) = action.execute(lang)
}

/**
 * The `tine { hotswap { } }` block. It configures how the Tine Server run replaces the code of the dev Tine while the
 * server runs.
 */
abstract class TineHotswapExtension {

    /**
     * Whether the Tine Server run loads Atlantis' agent and turns on Trident's hotswap, reload and file watcher.
     * Defaults to the Gradle property `tine.hotswap.enabled`, or `true`.
     */
    abstract val enabled: Property<Boolean>

    /**
     * Whether the Tine Server run uses a JetBrains Runtime with enhanced class redefinition. It then allows changes to
     * fields, methods and mixin injectors, not only to method bodies. Defaults to the Gradle property
     * `tine.hotswap.jbr`, or `false`.
     */
    abstract val jbr: Property<Boolean>

    /**
     * Whether Trident watches the dev Tine's output directories and applies changes when they are written. Defaults
     * to `true`.
     */
    abstract val watch: Property<Boolean>

    /**
     * What Trident does when the watcher sees a change: `hotswap`, `reload` or `notify`. If it is not set, Trident
     * uses its own default.
     */
    abstract val watchAction: Property<String>

    /**
     * The RCON port of the Tine Server run, which `tineReload` connects to. Defaults to `25575`.
     */
    abstract val rconPort: Property<Int>
}

/**
 * The `tine { updates { } }` block. It configures the update JSON (in NeoForge's format) that Atlantis reads to tell
 * if the Tine is outdated.
 */
abstract class TineUpdatesExtension {

    /**
     * The public URL of the update JSON. It replaces `${updatesUrl}` in `tine.json`, and `generateUpdateJson` reads
     * the current file from it.
     */
    abstract val url: Property<String>

    /**
     * The homepage to write to the update JSON. Defaults to the `issues` of `tine.json`.
     */
    abstract val homepage: Property<String>

    /**
     * The changelog of this version. It takes priority over [changelogFile].
     */
    abstract val changelog: Property<String>

    /**
     * A Markdown changelog, for example `CHANGELOG.md`. The section whose heading starts with this version becomes the
     * changelog.
     */
    abstract val changelogFile: RegularFileProperty

    /**
     * Whether this version becomes `<mc>-recommended`. Defaults to `true` for versions without a pre-release
     * qualifier (no `-`).
     */
    abstract val recommended: Property<Boolean>

    /**
     * The Minecraft versions that this version supports, each a key in the update JSON. Defaults to the Minecraft
     * version that the Tine compiles against.
     */
    abstract val minecraft: ListProperty<String>
}
