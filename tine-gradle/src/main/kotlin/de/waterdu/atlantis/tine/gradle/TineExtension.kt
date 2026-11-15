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
}

/**
 * The `tine { updates { } }` block. It configures the update JSON (in NeoForge's format) that Atlantis reads to tell
 * if the Tine is outdated.
 */
abstract class TineUpdatesExtension {

    /**
     * The public URL of the update JSON. It replaces `${updates_url}` in `tine.json`, and `generateUpdateJson` reads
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
