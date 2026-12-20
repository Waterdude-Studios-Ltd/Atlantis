package de.waterdu.atlantis.addon.gradle

import org.gradle.api.Action
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Nested

/**
 * The `addon { }` extension of the addon plugin.
 */
abstract class AddonExtension {

    /**
     * Whether `assemble`, and so `build`, also writes the addon file `build/libs/<name>-<version>.addon`, a copy of the
     * jar for the `mods` folder of a server, where the loaders do not see it. The `addonFile` task writes it in any
     * case. Defaults to the Gradle property `addon.addonFile`, or `false`.
     */
    abstract val addonFile: Property<Boolean>

    /**
     * The settings of the addon's update JSON.
     */
    @get:Nested
    abstract val updates: AddonUpdatesExtension

    /**
     * Configures the settings of the addon's update JSON.
     *
     * @param action the action that configures [updates]
     */
    fun updates(action: Action<in AddonUpdatesExtension>) = action.execute(updates)

    /**
     * The hotswap settings of the server runs of the cells.
     */
    @get:Nested
    abstract val hotswap: AddonHotswapExtension

    /**
     * Configures the hotswap settings of the server runs of the cells.
     *
     * @param action the action that configures [hotswap]
     */
    fun hotswap(action: Action<in AddonHotswapExtension>) = action.execute(hotswap)

    /**
     * The settings of the lang class. The mod ID is always the `id` of `addon.json`.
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
 * The `addon { hotswap { } }` block. It configures how the server runs of the cells replace the code of the addon while
 * the server runs.
 */
abstract class AddonHotswapExtension {

    /**
     * Whether the server runs load Atlantis' agent and turn on Trident's hotswap, reload and file watcher. Defaults to
     * the Gradle property `addon.hotswap.enabled`, or `true`.
     */
    abstract val enabled: Property<Boolean>

    /**
     * Whether the Gradle tasks of the server runs use a JetBrains Runtime with enhanced class redefinition. It then
     * allows changes to fields, methods and mixin injectors, not only to method bodies. Defaults to the Gradle property
     * `addon.hotswap.jbr`, or `false`.
     */
    abstract val jbr: Property<Boolean>

    /**
     * Whether Trident watches the dev addon's output directories and applies changes when they are written. Defaults
     * to `true`.
     */
    abstract val watch: Property<Boolean>

    /**
     * What Trident does when the watcher sees a change: `hotswap`, `reload` or `notify`. If it is not set, Trident
     * uses its own default.
     */
    abstract val watchAction: Property<String>

    /**
     * Not used. Each cell has its own RCON port, from [de.waterdu.atlantis.addon.gradle.runs.RunNetwork.rconPort].
     */
    @Deprecated("Each cell has its own RCON port, so this setting has no effect.")
    abstract val rconPort: Property<Int>
}

/**
 * The `addon { updates { } }` block. It configures the update JSON (in NeoForge's format) that Atlantis reads to tell
 * if the addon is outdated.
 */
abstract class AddonUpdatesExtension {

    /**
     * The public URL of the update JSON. It replaces `${updatesUrl}` in `addon.json`, and `generateUpdateJson` reads
     * the current file from it.
     */
    abstract val url: Property<String>

    /**
     * The homepage to write to the update JSON. Defaults to the `issues` of `addon.json`.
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
     * version that the addon compiles against.
     */
    abstract val minecraft: ListProperty<String>
}
