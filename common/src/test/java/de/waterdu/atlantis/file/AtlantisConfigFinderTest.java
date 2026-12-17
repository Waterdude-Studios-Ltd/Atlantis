package de.waterdu.atlantis.file;

import de.waterdu.atlantis.file.ConfigFixtures.FallbackStorageConfiguration;
import de.waterdu.atlantis.file.ConfigFixtures.FirstConfiguration;
import de.waterdu.atlantis.file.ConfigFixtures.LastConfiguration;
import de.waterdu.atlantis.file.ConfigFixtures.NotAConfiguration;
import de.waterdu.atlantis.file.ConfigFixtures.SampleAon;
import de.waterdu.atlantis.file.ConfigFixtures.SampleConfiguration;
import de.waterdu.atlantis.file.ConfigFixtures.SampleData;
import de.waterdu.atlantis.file.ConfigFixtures.SampleLang;
import de.waterdu.atlantis.file.ConfigFixtures.SamplePlayerData;
import de.waterdu.atlantis.file.ConfigFixtures.VolatileConfiguration;
import de.waterdu.atlantis.file.auto.BasicConfiguration;
import de.waterdu.atlantis.file.auto.BasicData;
import de.waterdu.atlantis.file.auto.FileBackedObject;
import de.waterdu.atlantis.file.auto.I18nFile;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.file.storage.Flatfile;
import de.waterdu.atlantis.file.storage.Volatile;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.wrapper.modloader.event.UEvent;
import de.waterdu.atlantis.test.AtlantisTestEnvironment;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import de.waterdu.atlantis.test.TestModLoader;
import de.waterdu.atlantis.util.bootstrap.Bootstrapper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static de.waterdu.atlantis.file.ConfigTestSupport.awaitContent;
import static de.waterdu.atlantis.file.ConfigTestSupport.awaitUntil;
import static de.waterdu.atlantis.file.ConfigTestSupport.modDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests {@link AtlantisConfigFinder}.
 */
@MinecraftBootstrapped
@ExtendWith(AtlantisTestEnvironment.class)
class AtlantisConfigFinderTest {

    /**
     * Checks that each config annotation registers one config of the matching kind.
     *
     * @param loader the test mod loader
     */
    @Test
    void registersOneConfigPerAnnotation(TestModLoader loader) {
        loader.annotated(BasicConfiguration.class, SampleConfiguration.class)
                .annotated(BasicData.class, SampleData.class)
                .annotated(I18nFile.class, SampleLang.class)
                .annotated(FileBackedObject.class, SampleAon.class);

        findAndInit(loader);

        var instance = AtlantisConfig.of(ConfigFixtures.MOD);
        assertThat(instance.configs.keySet()).containsExactlyInAnyOrder(
                SampleConfiguration.class.getCanonicalName(),
                SampleData.class.getCanonicalName(),
                SampleLang.class.getCanonicalName(),
                SampleAon.class.getCanonicalName()
        );
        assertThat(instance.ready()).isTrue();
        assertThat(instance.config(SampleLang.class.getCanonicalName()).isLang()).isTrue();
        assertThat(instance.config(SampleAon.class.getCanonicalName()).isAON()).isTrue();
        assertThat(instance.config(SampleData.class.getCanonicalName()).shouldForceLoad()).isTrue();
    }

    /**
     * Checks that the files of each config are written in the directory of the mod that owns them.
     *
     * @param loader the test mod loader
     */
    @Test
    void filesAreCreatedInTheOwningModsDirectory(TestModLoader loader) {
        loader.annotated(BasicConfiguration.class, SampleConfiguration.class)
                .annotated(BasicData.class, SampleData.class)
                .annotated(I18nFile.class, SampleLang.class)
                .annotated(FileBackedObject.class, SampleAon.class);

        findAndInit(loader);

        var dir = loader.configDir().resolve(ConfigFixtures.MOD);
        assertThat(modDir()).isEqualTo(dir);
        assertThat(awaitContent(dir.resolve("sampleconfiguration.json"), "\"text\"")).contains("\"number\": 1", "\"text\": \"default\"");
        assertThat(awaitContent(dir.resolve("lang.json"), "\"greeting\"")).contains("Hello %name%");
        assertThat(awaitContent(dir.resolve("commented.aon"), "count")).contains("# Sample AON file", "# How many things");
        assertThat(dir.resolve("sampledata")).isDirectory();
    }

    /**
     * Checks that the owner mod of a config is the mod in its annotation, and that the config uses that mod's proxy.
     *
     * @param loader the test mod loader
     */
    @Test
    void ownerModIsTheAnnotationsMod(TestModLoader loader) {
        loader.annotated(BasicConfiguration.class, SampleConfiguration.class);

        findAndInit(loader);

        assertThat(AtlantisConfig.findOwnerMod(SampleConfiguration.class)).isEqualTo(ConfigFixtures.MOD);
        assertThat(new SampleConfiguration().proxy()).isSameAs(AtlantisConfigProxy.of(ConfigFixtures.MOD));
    }

    /**
     * Checks that configs register in their load order, not in the order of the scan.
     *
     * @param loader the test mod loader
     */
    @Test
    void registersInLoadOrder(TestModLoader loader) {
        loader.annotated(FileBackedObject.class, LastConfiguration.class, SampleAon.class, FirstConfiguration.class);
        var registered = recordRegistrations();

        findAndInit(loader);

        assertThat(registered).containsExactly(FirstConfiguration.class, SampleAon.class, LastConfiguration.class);
    }

    /**
     * Checks that a {@link UEvent#REGISTER_CONFIG} listener can change the file that a config writes to.
     *
     * @param loader the test mod loader
     */
    @Test
    void registerListenerCanChangeThePath(TestModLoader loader) {
        loader.annotated(BasicConfiguration.class, SampleConfiguration.class);
        Mods.modLoader().event(UEvent.REGISTER_CONFIG).listen(payload -> {
            payload.setPath("renamed.json");
            return InteractionResult.PASS;
        });

        findAndInit(loader);

        awaitUntil("renamed.json is written", () -> ConfigTestSupport.read(modDir().resolve("renamed.json")).contains("\"number\""));
        assertThat(modDir().resolve("sampleconfiguration.json")).doesNotExist();
    }

    /**
     * Checks that an annotated class that is not a configuration is not registered.
     *
     * @param loader the test mod loader
     */
    @Test
    void skipsAnnotatedClassesThatAreNotConfigurations(TestModLoader loader) {
        loader.annotated(BasicConfiguration.class, NotAConfiguration.class, SampleConfiguration.class);

        findAndInit(loader);

        assertThat(AtlantisConfig.of(ConfigFixtures.MOD).configs.keySet()).containsExactly(SampleConfiguration.class.getCanonicalName());
    }

    /**
     * Checks that a config uses the storage in its annotation, and flatfile storage when none is set.
     *
     * @param loader the test mod loader
     */
    @Test
    void usesTheAnnotatedStorage(TestModLoader loader) {
        loader.annotated(FileBackedObject.class, VolatileConfiguration.class, SampleAon.class);

        findAndInit(loader);

        var instance = AtlantisConfig.of(ConfigFixtures.MOD);
        assertThat(instance.config(VolatileConfiguration.class.getCanonicalName()).storage()).isInstanceOf(Volatile.class);
        assertThat(instance.config(SampleAon.class.getCanonicalName()).storage()).isInstanceOf(Flatfile.class);
    }

    /**
     * Checks that a config uses flatfile storage when its annotated storage cannot be created.
     *
     * @param loader the test mod loader
     */
    @Test
    void fallsBackToFlatfileWhenTheStorageCannotBeCreated(TestModLoader loader) {
        loader.annotated(FileBackedObject.class, FallbackStorageConfiguration.class);

        findAndInit(loader);

        assertThat(AtlantisConfig.of(ConfigFixtures.MOD).config(FallbackStorageConfiguration.class.getCanonicalName()).storage()).isInstanceOf(Flatfile.class);
    }

    /**
     * Checks that a second call to {@link AtlantisConfigFinder#find()} does not register the configs again.
     *
     * @param loader the test mod loader
     */
    @Test
    void findOnlyScansOnce(TestModLoader loader) {
        loader.annotated(BasicConfiguration.class, SampleConfiguration.class);
        var registered = recordRegistrations();
        Bootstrapper.bootstrap(loader);

        AtlantisConfigFinder.find();
        AtlantisConfigFinder.find();
        AtlantisConfigFinder.init(true);

        assertThat(registered).containsExactly(SampleConfiguration.class);
    }

    /**
     * Checks that a second init registers nothing, but that {@link AtlantisConfigFinder#restoreFromBackup()} lets the
     * next init register the configs again.
     *
     * @param loader the test mod loader
     */
    @Test
    void restoreFromBackupAllowsRegisteringAgain(TestModLoader loader) {
        loader.annotated(BasicConfiguration.class, SampleConfiguration.class);
        var registered = recordRegistrations();
        findAndInit(loader);

        AtlantisConfigFinder.init(true);
        assertThat(registered).as("init consumes the found configs").hasSize(1);

        AtlantisConfigFinder.restoreFromBackup();
        AtlantisConfigFinder.init(true);
        assertThat(registered).containsExactly(SampleConfiguration.class, SampleConfiguration.class);
    }

    /**
     * Checks that a class that is registered again, as {@code forcedImmediate} does, is not added a second time, and
     * that the backup keeps one entry for it.
     *
     * @param loader the test mod loader
     */
    @Test
    void registeringAFoundClassAgainDoesNotDuplicateIt(TestModLoader loader) {
        loader.annotated(BasicConfiguration.class, SampleConfiguration.class);
        var registered = recordRegistrations();
        var annotation = SampleConfiguration.class.getAnnotation(BasicConfiguration.class);
        Bootstrapper.bootstrap(loader);
        AtlantisConfigFinder.find();

        AtlantisConfigFinder.tryRegister(annotation, SampleConfiguration.class);
        AtlantisConfigFinder.init(true);
        AtlantisConfigFinder.restoreFromBackup();
        AtlantisConfigFinder.tryRegister(annotation, SampleConfiguration.class);
        AtlantisConfigFinder.init(true);
        AtlantisConfigFinder.restoreFromBackup();
        AtlantisConfigFinder.init(true);

        assertThat(registered).containsExactly(SampleConfiguration.class, SampleConfiguration.class, SampleConfiguration.class);
    }

    /**
     * Checks that the teardown of a Tine writes its queued player data at once, without a hand-off to the server
     * thread, which waits for the teardown.
     *
     * @param loader the test mod loader
     */
    @Test
    void unregisteringATineWritesQueuedDataWithoutTheServerThread(TestModLoader loader) {
        var server = mock(MinecraftServer.class);
        when(server.isRunning()).thenReturn(true);
        loader.server(server);
        var writes = new AtomicInteger();
        var storage = new Volatile() {

            /**
             * Counts the write and completes it at once.
             *
             * @param config the config of the data
             * @param data the data instance to write
             * @param <T> the configuration type
             * @return a future of {@code true}
             */
            @Override
            public <T extends Configuration> CompletableFuture<Boolean> writeSpecific(Config<T> config, T data) {
                writes.incrementAndGet();
                return CompletableFuture.completedFuture(true);
            }
        };
        var config = StorageTestConfigs.registerFor("teardowntine", SamplePlayerData.class, "players", storage);
        var data = new SamplePlayerData(UUID.randomUUID());
        config.put(data);
        config.write(data);
        var start = System.nanoTime();

        AtlantisConfigFinder.unregisterTine("teardowntine");

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(writes).hasValue(1);
        verify(server, never()).execute(any());
    }

    /**
     * Bootstraps the loader, then finds and initializes the configs.
     *
     * @param loader the test mod loader
     */
    private static void findAndInit(TestModLoader loader) {
        Bootstrapper.bootstrap(loader);
        AtlantisConfigFinder.find();
        AtlantisConfigFinder.init(true);
    }

    /**
     * Listens for {@link UEvent#REGISTER_CONFIG} and records the configuration class of each registration.
     *
     * @return a list that fills as configs register
     */
    private static List<Class<?>> recordRegistrations() {
        var registered = new ArrayList<Class<?>>();
        Mods.modLoader().event(UEvent.REGISTER_CONFIG).listen(payload -> {
            registered.add(payload.classes().getConfigurationClass());
            return InteractionResult.PASS;
        });
        return registered;
    }
}
