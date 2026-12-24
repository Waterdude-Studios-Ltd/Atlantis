package de.waterdu.atlantis.test;

import de.waterdu.atlantis.client.AtlantisClient;
import de.waterdu.atlantis.file.AtlantisConfig;
import de.waterdu.atlantis.file.AtlantisConfigFinder;
import de.waterdu.atlantis.file.ConfigurationHolder;
import de.waterdu.atlantis.file.storage.Storage;
import de.waterdu.atlantis.mod.ModExtension;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.ModLoaderDelegate;
import de.waterdu.atlantis.mod.proxy.delegate.ServerSession;
import de.waterdu.atlantis.mod.wrapper.modloader.event.ListenerEvent;
import de.waterdu.atlantis.network.internal.AddonSchemas;
import de.waterdu.atlantis.network.internal.MessageRegistry;
import de.waterdu.atlantis.network.internal.SyncedValues;
import de.waterdu.atlantis.network.internal.handshake.Handshake;
import de.waterdu.atlantis.trident.AddonContext;
import de.waterdu.atlantis.trident.AddonOwnership;
import de.waterdu.atlantis.trident.AddonRegistries;
import de.waterdu.atlantis.trident.reload.AddonReloader;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import de.waterdu.atlantis.util.config.Leaderboard;
import de.waterdu.atlantis.util.placeholder.AtlantisPlaceholderProxy;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/**
 * Before each test, installs a new {@link TestModLoader} as {@code Mods.modLoader()}. The loader has its own temporary
 * config directory. After each test, resets the global state of Atlantis. Tests can take the {@link TestModLoader} as
 * a parameter.
 */
public final class AtlantisTestEnvironment implements BeforeEachCallback, AfterEachCallback, ParameterResolver {

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(AtlantisTestEnvironment.class);

    /**
     * Resets the configs, so that no config keeps the directory of a test that ran before. Then creates a temporary
     * config directory and a {@link TestModLoader} for it, activates the loader as the mod loader extension and stores
     * it in the test context.
     *
     * @param context the context of the test
     * @throws IOException if the temporary directory cannot be created
     */
    @Override
    public void beforeEach(ExtensionContext context) throws IOException {
        AtlantisConfig.resetForTesting();
        var configDir = Files.createTempDirectory("atlantis-test");
        var loader = new TestModLoader(configDir);
        var extension = ModExtension.builder()
                .modId("atlantis_test_loader")
                .mainClass(AtlantisTestEnvironment.class)
                .proxy(ModExtension.Loader.ALL, () -> loader)
                .delegates(ModLoaderDelegate.class)
                .modLoader()
                .language(ModExtension.Language.JAVA)
                .priority(ModExtension.Priority.HIGHEST)
                .build();
        Mods.activateForTesting(extension);
        context.getStore(NAMESPACE).put(TestModLoader.class, loader);
    }

    /**
     * Resets the global state of {@link Mods}, the joined connection of the client, the {@link Bootstrapper}, Trident,
     * events, configs, placeholders, the handshake and the message handlers. Then deletes the config directory of the
     * test loader.
     *
     * @param context the context of the test
     */
    @Override
    public void afterEach(ExtensionContext context) {
        Mods.resetForTesting();
        AtlantisClient.resetForTesting();
        Bootstrapper.resetForTesting();
        AddonReloader.resetForTesting();
        AddonContext.clearForTesting();
        AddonOwnership.clearForTesting();
        AddonRegistries.clearForTesting();
        ListenerEvent.clearForTesting();
        Leaderboard.resetForTesting();
        AtlantisPlaceholderProxy.resetForTesting();
        AtlantisConfig.resetForTesting();
        AtlantisConfigFinder.resetForTesting();
        ConfigurationHolder.resetForTesting();
        Storage.SERVER_STARTED.set(false);
        ServerSession.resetForTesting();
        Handshake.resetForTesting();
        MessageRegistry.resetForTesting();
        SyncedValues.resetForTesting();
        AddonSchemas.resetForTesting();
        Storage.SHUTTING_DOWN.set(false);
        var loader = context.getStore(NAMESPACE).remove(TestModLoader.class, TestModLoader.class);
        if (loader != null) {
            deleteRecursively(loader.configDir());
        }
    }

    /**
     * Checks if the parameter is a {@link TestModLoader}.
     *
     * @param parameterContext the context of the parameter
     * @param extensionContext the context of the test
     * @return {@code true} if the parameter type is {@link TestModLoader}
     */
    @Override
    public boolean supportsParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        return parameterContext.getParameter().getType() == TestModLoader.class;
    }

    /**
     * Gets the {@link TestModLoader} that {@link #beforeEach} stored for the test.
     *
     * @param parameterContext the context of the parameter
     * @param extensionContext the context of the test
     * @return the test loader of the test
     */
    @Override
    public Object resolveParameter(ParameterContext parameterContext, ExtensionContext extensionContext) {
        return extensionContext.getStore(NAMESPACE).get(TestModLoader.class, TestModLoader.class);
    }

    /**
     * Deletes the directory and all of its contents. Failures are ignored.
     *
     * @param dir the directory to delete
     */
    private static void deleteRecursively(Path dir) {
        try (var paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException | UncheckedIOException ignored) {
        }
    }
}
