package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.file.Message;

/**
 * Holds the default prefixes of a lang file. A {@link LangEntry} uses them when {@link LangRegistry} has no prefixes
 * for its mod.
 *
 * @param prefix the default of {@link LangFile#PREFIX}, put in front of information messages
 * @param success the default of {@link LangFile#SUCCESS}, put in front of success messages
 * @param warning the default of {@link LangFile#WARNING}, put in front of warning and error messages
 */
public record LangPrefixes(Message prefix, Message success, Message warning) {
}
