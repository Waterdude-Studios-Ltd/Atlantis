package de.waterdu.atlantis.lang;

import de.waterdu.atlantis.Atlantis;
import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Loads the texts of Atlantis into {@link LangRegistry} for a unit test, as a server does at start, but without an
 * owner file. A test can then change a text with {@link LangRegistry#set(String, String, Message)}.
 */
public final class AtlantisLangTesting {

    private AtlantisLangTesting() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Loads the texts of the lang file of Atlantis. Each text is its default. The test removes them with
     * {@link LangRegistry#remove(String)} when it ends.
     *
     * @throws UncheckedIOException if the lang file of Atlantis cannot be read
     * @throws IllegalStateException if the lang file of Atlantis is not valid TOML
     */
    public static void load() {
        try (var stream = Objects.requireNonNull(AtlantisLangTesting.class.getResourceAsStream("/" + LangFile.PATH), LangFile.PATH)) {
            LangRegistry.putForTesting(Atlantis.ID, LangFile.parse(new String(stream.readAllBytes(), StandardCharsets.UTF_8)).entries());
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the lang file of Atlantis", e);
        } catch (LangFile.ParseException e) {
            throw new IllegalStateException("The lang file of Atlantis is not valid TOML", e);
        }
    }
}
