package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.file.Message;
import de.waterdu.atlantis.util.text.Placeholder;
import de.waterdu.atlantis.util.text.Text;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * Gives one text of a lang file. The text comes from {@link LangRegistry}, or from the default of the entry if the
 * registry has no text at the path of the entry. The generated lang class of a mod holds one entry for each text.
 * <p>
 * An entry holds only strings and messages, so that an entry of an unloaded addon keeps no class alive.
 */
public final class LangEntry {

    private final String mod;
    private final String path;
    private final Message defaultMessage;
    private final LangPrefixes defaultPrefixes;
    private final Set<String> placeholders;

    /**
     * Creates an entry.
     *
     * @param mod the mod or addon ID that owns the text
     * @param path the path of the text
     * @param defaultMessage the text to give when the registry has none
     * @param defaultPrefixes the prefixes to give when the registry has none
     */
    private LangEntry(String mod, String path, Message defaultMessage, LangPrefixes defaultPrefixes) {
        this.mod = mod;
        this.path = path;
        this.defaultMessage = defaultMessage;
        this.defaultPrefixes = defaultPrefixes;
        this.placeholders = Collections.unmodifiableSet(LangMerge.placeholders(defaultMessage));
    }

    /**
     * Creates an entry.
     *
     * @param mod the mod or addon ID that owns the text
     * @param path the path of the text, such as {@code gym.doesnt_exist}
     * @param defaultMessage the text to give when the registry has none. The entry never changes it.
     * @param defaultPrefixes the prefixes to give when the registry has none. The entry never changes them.
     * @return the new entry
     */
    public static LangEntry of(String mod, String path, Message defaultMessage, LangPrefixes defaultPrefixes) {
        return new LangEntry(mod, path, defaultMessage, defaultPrefixes);
    }

    /**
     * Gives the text with its placeholders filled.
     *
     * @param values the value of each placeholder
     * @return a new mutable text
     */
    public Text format(Placeholder.Value... values) {
        return this.format(false, false, values);
    }

    /**
     * Gives the text with its placeholders filled, with the {@link LangFile#PREFIX} prefix in front.
     *
     * @param values the value of each placeholder. They do not fill the prefix.
     * @return a new mutable text
     */
    public Text prefixed(Placeholder.Value... values) {
        return this.prefixed(LangFile.PREFIX, this.defaultPrefixes.prefix(), false, false, values);
    }

    /**
     * Gives the text with its placeholders filled, with the {@link LangFile#SUCCESS} prefix in front.
     *
     * @param values the value of each placeholder. They do not fill the prefix.
     * @return a new mutable text
     */
    public Text success(Placeholder.Value... values) {
        return this.prefixed(LangFile.SUCCESS, this.defaultPrefixes.success(), false, false, values);
    }

    /**
     * Gives the text with its placeholders filled, with the {@link LangFile#WARNING} prefix in front.
     *
     * @param values the value of each placeholder. They do not fill the prefix.
     * @return a new mutable text
     */
    public Text warning(Placeholder.Value... values) {
        return this.prefixed(LangFile.WARNING, this.defaultPrefixes.warning(), false, false, values);
    }

    /**
     * Gives the form of this entry with the article in front of the text.
     *
     * @return the new form
     */
    public Form article() {
        return new Form(this, true, false);
    }

    /**
     * Gives the form of this entry with or without the plural after the text.
     *
     * @param plural {@code true} to put the plural after the text
     * @return the new form
     */
    public Form plural(boolean plural) {
        return new Form(this, false, plural);
    }

    /**
     * Gives the form of this entry with the plural after the text if the count is not {@code 1}.
     *
     * @param count the number of things that the text names
     * @return the new form
     */
    public Form plural(long count) {
        return this.plural(count != 1);
    }

    /**
     * Gets the placeholder names of the default text, article and plural.
     *
     * @return an unmodifiable set of the names, in the order that they first occur
     */
    public Set<String> placeholders() {
        return this.placeholders;
    }

    /**
     * Gets the path of the text.
     *
     * @return the path, such as {@code gym.doesnt_exist}
     */
    public String path() {
        return this.path;
    }

    /**
     * Gets the owner of the text.
     *
     * @return the mod or addon ID
     */
    public String mod() {
        return this.mod;
    }

    /**
     * Gives the current text with its placeholders filled.
     *
     * @param withArticle {@code true} to put the article in front
     * @param withPlural {@code true} to put the plural after the text
     * @param values the value of each placeholder
     * @return a new mutable text
     */
    private Text format(boolean withArticle, boolean withPlural, Placeholder.Value... values) {
        return current(LangRegistry.texts(this.mod), this.path, this.defaultMessage).get(withArticle, withPlural, values);
    }

    /**
     * Gives the current text with its placeholders filled, with the current prefix in front. The prefix and the text
     * come from the same set of texts of the registry.
     *
     * @param prefixPath the path of the prefix
     * @param defaultPrefix the prefix to use when the registry has none
     * @param withArticle {@code true} to put the article in front
     * @param withPlural {@code true} to put the plural after the text
     * @param values the value of each placeholder. They do not fill the prefix.
     * @return a new mutable text
     */
    private Text prefixed(String prefixPath, Message defaultPrefix, boolean withArticle, boolean withPlural, Placeholder.Value... values) {
        var texts = LangRegistry.texts(this.mod);
        var prefix = current(texts, prefixPath, defaultPrefix).get(false, false);

        return prefix.append(current(texts, this.path, this.defaultMessage).get(withArticle, withPlural, values));
    }

    /**
     * Gets the text of a path from a set of texts of the registry.
     *
     * @param texts the texts of the mod of the entry, or {@code null} if the registry has none
     * @param path the path of the text
     * @param fallback the text to use when the set has none
     * @return the loaded text, or the fallback
     */
    private static Message current(@Nullable Map<String, Message> texts, String path, Message fallback) {
        var message = texts == null ? null : texts.get(path);
        return message == null ? fallback : message;
    }

    /**
     * Checks if the other object is an entry with the same mod and path.
     *
     * @param other the object to compare
     * @return {@code true} if the mod and the path are the same
     */
    @Override
    public boolean equals(@Nullable Object other) {
        return other instanceof LangEntry entry && this.mod.equals(entry.mod) && this.path.equals(entry.path);
    }

    /**
     * Gives a hash code from the mod and the path.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return 31 * this.mod.hashCode() + this.path.hashCode();
    }

    /**
     * Gives the mod and the path, such as {@code aquagyms:gym.doesnt_exist}.
     *
     * @return the mod and the path, joined with {@code :}
     */
    @Override
    public String toString() {
        return this.mod + ":" + this.path;
    }

    /**
     * Gives the text of a {@link LangEntry} with or without its article and plural. A form is immutable: each change
     * gives a new form.
     */
    public static final class Form {

        private final LangEntry entry;
        private final boolean article;
        private final boolean plural;

        /**
         * Creates a form.
         *
         * @param entry the entry of the text
         * @param article {@code true} to put the article in front
         * @param plural {@code true} to put the plural after the text
         */
        private Form(LangEntry entry, boolean article, boolean plural) {
            this.entry = entry;
            this.article = article;
            this.plural = plural;
        }

        /**
         * Gives the text with its placeholders filled.
         *
         * @param values the value of each placeholder
         * @return a new mutable text
         */
        public Text format(Placeholder.Value... values) {
            return this.entry.format(this.article, this.plural, values);
        }

        /**
         * Gives the text with its placeholders filled, with the {@link LangFile#PREFIX} prefix in front.
         *
         * @param values the value of each placeholder. They do not fill the prefix.
         * @return a new mutable text
         */
        public Text prefixed(Placeholder.Value... values) {
            return this.entry.prefixed(LangFile.PREFIX, this.entry.defaultPrefixes.prefix(), this.article, this.plural, values);
        }

        /**
         * Gives the text with its placeholders filled, with the {@link LangFile#SUCCESS} prefix in front.
         *
         * @param values the value of each placeholder. They do not fill the prefix.
         * @return a new mutable text
         */
        public Text success(Placeholder.Value... values) {
            return this.entry.prefixed(LangFile.SUCCESS, this.entry.defaultPrefixes.success(), this.article, this.plural, values);
        }

        /**
         * Gives the text with its placeholders filled, with the {@link LangFile#WARNING} prefix in front.
         *
         * @param values the value of each placeholder. They do not fill the prefix.
         * @return a new mutable text
         */
        public Text warning(Placeholder.Value... values) {
            return this.entry.prefixed(LangFile.WARNING, this.entry.defaultPrefixes.warning(), this.article, this.plural, values);
        }

        /**
         * Gives a form with the article in front of the text, and the plural of this form.
         *
         * @return the new form
         */
        public Form article() {
            return new Form(this.entry, true, this.plural);
        }

        /**
         * Gives a form with or without the plural after the text, and the article of this form.
         *
         * @param plural {@code true} to put the plural after the text
         * @return the new form
         */
        public Form plural(boolean plural) {
            return new Form(this.entry, this.article, plural);
        }

        /**
         * Gives a form with the plural after the text if the count is not {@code 1}, and the article of this form.
         *
         * @param count the number of things that the text names
         * @return the new form
         */
        public Form plural(long count) {
            return this.plural(count != 1);
        }
    }
}
