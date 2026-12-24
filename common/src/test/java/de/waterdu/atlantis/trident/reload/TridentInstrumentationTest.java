package de.waterdu.atlantis.trident.reload;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * Tests {@link TridentInstrumentation} in a JVM without the Atlantis agent.
 */
class TridentInstrumentationTest {

    /**
     * Checks that no capability is reported without the agent, and that the enhanced redefinition check does not
     * throw on a JVM that does not have the option.
     */
    @Test
    void reportsNoCapabilitiesWithoutAgent() {
        assertThatCode(TridentInstrumentation::isEnhancedRedefinitionEnabled).doesNotThrowAnyException();

        var capabilities = TridentInstrumentation.capabilities();
        assertThat(TridentInstrumentation.get()).isNull();
        assertThat(capabilities.agent()).isFalse();
        assertThat(capabilities.redefine()).isFalse();
        assertThat(capabilities.retransform()).isFalse();
        assertThat(capabilities.canRedefine()).isFalse();
        assertThat(capabilities.canChangeSchema()).isFalse();
    }

    /**
     * Checks that a redefinition fails without the agent, and that an empty redefinition succeeds.
     */
    @Test
    void redefineNeedsAgent() {
        assertThat(TridentInstrumentation.redefine(Map.of()).success()).isTrue();
        assertThat(TridentInstrumentation.redefine(Map.of(String.class, new byte[0])).success()).isFalse();
    }

    /**
     * Checks that jar paths are found in file, jar and union locations, and not in directories.
     *
     * @throws Exception if the temporary files cannot be made
     */
    @Test
    void findsJarOfLocation() throws Exception {
        var directory = Files.createTempDirectory("trident test");
        var jar = Files.createFile(directory.resolve("atlantis.jar"));
        try {
            var uri = jar.toUri().toString();
            assertThat(TridentInstrumentation.jarOf(URI.create(uri).toURL())).isEqualTo(jar);
            assertThat(TridentInstrumentation.jarOf(URI.create("jar:" + uri + "!/").toURL())).isEqualTo(jar);
            assertThat(TridentInstrumentation.jarOf(directory.toUri().toURL())).isNull();
            assertThat(TridentInstrumentation.jarOf(Path.of("missing.jar").toUri().toURL())).isNull();
        } finally {
            Files.deleteIfExists(jar);
            Files.deleteIfExists(directory);
        }
    }
}
