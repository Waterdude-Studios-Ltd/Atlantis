package de.waterdu.atlantis.level.runtime;

import de.waterdu.atlantis.level.level.AtlantisLevelRegistry;
import de.waterdu.atlantis.level.runtime.spec.RuntimeLevelSpec;
import de.waterdu.atlantis.level.runtime.spec.StorageMode;
import de.waterdu.atlantis.test.MinecraftBootstrapped;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the stored definitions of persistent levels in {@link RuntimeLevelStore} and how {@link RuntimeLevels}
 * compares and converts them.
 */
@MinecraftBootstrapped
class RuntimeLevelDefinitionTest {

    private static final RuntimeLevelStore.Definition DEFINITION = new RuntimeLevelStore.Definition("atlantis:superflat", List.of("minecraft:stone"), "minecraft:overworld", 128.0, "tester", 1_900_000_000_000L, true, true, false);

    /**
     * Checks that a definition is written and read back with all its values.
     *
     * @param dir a temporary directory
     */
    @Test
    void definitionsAreWrittenAndReadBack(@TempDir Path dir) {
        var file = dir.resolve(RuntimeLevelStore.FILE_NAME);
        var store = RuntimeLevelStore.load(file);
        store.putDefinition("test:a", DEFINITION);
        store.putDefinition("test:b", new RuntimeLevelStore.Definition("atlantis:superflat", List.of(), "minecraft:overworld", null, "tester", null, false, true, false));

        var loaded = RuntimeLevelStore.load(file);

        assertThat(loaded.definition("test:a")).isEqualTo(DEFINITION);
        assertThat(loaded.definition("test:b").worldBorderSize()).isNull();
        assertThat(loaded.definition("test:b").expiresAt()).isNull();
        loaded.removeDefinition("test:a");
        assertThat(RuntimeLevelStore.load(file).definitions()).containsOnlyKeys("test:b");
    }

    /**
     * Checks that the leftovers at startup do not touch the definitions, and that a persistent level with a definition
     * is not marked removed, because it stays live at a normal stop.
     *
     * @param dir a temporary directory
     */
    @Test
    void leftoversKeepDefinitions(@TempDir Path dir) {
        var store = RuntimeLevelStore.load(dir.resolve(RuntimeLevelStore.FILE_NAME));
        store.putDefinition("test:a", DEFINITION);
        store.markLive("test:a", StorageMode.PERSISTENT, dir);

        store.markLeftoversRemoved();

        assertThat(store.definition("test:a")).isEqualTo(DEFINITION);
        assertThat(store.isRemoved("test:a")).isFalse();
        assertThat(store.live()).isEmpty();
    }

    /**
     * Checks that a definition keeps whether its level is tied to its owner, and that a spec made from it keeps it.
     *
     * @param dir a temporary directory
     */
    @Test
    void anUntiedDefinitionStaysUntied(@TempDir Path dir) {
        var file = dir.resolve(RuntimeLevelStore.FILE_NAME);
        var untied = new RuntimeLevelStore.Definition("atlantis:superflat", List.of(), "minecraft:overworld", null, "addon", null, false, true, false);
        RuntimeLevelStore.load(file).putDefinition("test:untied", untied);

        var loaded = RuntimeLevelStore.load(file).definition("test:untied");
        var key = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("test", "untied"));

        assertThat(loaded.tiedToOwner()).isFalse();
        assertThat(RuntimeLevels.specFromDefinition(key, loaded).tiedToOwner()).isFalse();
    }

    /**
     * Checks that a definition written before {@code tied_to_owner} existed is tied exactly when it is not created
     * again at startup.
     *
     * @param dir a temporary directory
     * @throws IOException if the file cannot be written
     */
    @Test
    void anOldDefinitionDerivesTiedFromAutoRecreate(@TempDir Path dir) throws IOException {
        var file = dir.resolve(RuntimeLevelStore.FILE_NAME);
        Files.writeString(file, """
                {"live": {}, "removed": {}, "persistent": {
                  "test:tied": {"generator": "atlantis:superflat", "args": [], "dimension_type": "minecraft:overworld", "owner": "addon", "auto_recreate": false},
                  "test:untied": {"generator": "atlantis:superflat", "args": [], "dimension_type": "minecraft:overworld", "owner": "addon", "auto_recreate": true}
                }}
                """);

        var store = RuntimeLevelStore.load(file);

        assertThat(store.definition("test:tied").tiedToOwner()).isTrue();
        assertThat(store.definition("test:untied").tiedToOwner()).isFalse();
    }

    /**
     * Checks that level keys with an empty, {@code .} or {@code ..} path part are refused, and that a path outside a
     * folder is refused.
     *
     * @param dir a temporary directory
     */
    @Test
    void keysAndFoldersThatLeaveTheirFolderAreRefused(@TempDir Path dir) {
        assertThat(RuntimeLevels.isValidKey(ResourceLocation.fromNamespaceAndPath("test", "a/b"))).isTrue();
        assertThat(RuntimeLevels.isValidKey(ResourceLocation.fromNamespaceAndPath("test", "../x"))).isFalse();
        assertThat(RuntimeLevels.isValidKey(ResourceLocation.fromNamespaceAndPath("test", "a/./b"))).isFalse();
        assertThat(RuntimeLevels.isValidKey(ResourceLocation.fromNamespaceAndPath("test", "a//b"))).isFalse();
        assertThat(RuntimeLevels.isValidKey(ResourceLocation.fromNamespaceAndPath("test", "a/"))).isFalse();
        assertThatThrownBy(() -> RuntimeLevels.requireInside(dir.resolve("dimensions"), dir.resolve("dimensions/test/../../world"))).isInstanceOf(RuntimeLevelException.class);
        assertThatNoException().isThrownBy(() -> RuntimeLevels.requireInside(dir.resolve("dimensions"), dir.resolve("dimensions/test/a")));
    }

    /**
     * Checks that a spec made from a definition matches the definition and keeps its values.
     */
    @Test
    void specFromDefinitionMatchesIt() {
        var key = ResourceKey.create(Registries.DIMENSION, ResourceLocation.fromNamespaceAndPath("test", "a"));

        var spec = RuntimeLevels.specFromDefinition(key, DEFINITION);

        assertThat(spec.storage()).isEqualTo(StorageMode.PERSISTENT);
        assertThat(spec.owner()).isEqualTo("tester");
        assertThat(spec.worldBorderSize()).isEqualTo(128.0);
        assertThat(spec.deleteFilesOnExpiry()).isTrue();
        assertThat(spec.expiresAt(Instant.EPOCH)).isEqualTo(Instant.ofEpochMilli(1_900_000_000_000L));
        assertThat(RuntimeLevels.matchesDefinition(DEFINITION, spec)).isTrue();
    }

    /**
     * Checks that a different generator, arguments, dimension type or border does not match, and that the owner and
     * the expiry are not compared.
     */
    @Test
    void differentSpecsDoNotMatch() {
        var base = RuntimeLevelSpec.builder("test", "a").storage(StorageMode.PERSISTENT).worldBorder(128);

        assertThat(RuntimeLevels.matchesDefinition(DEFINITION, base.generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone").owner("someone else").build())).isTrue();
        assertThat(RuntimeLevels.matchesDefinition(DEFINITION, base.generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:dirt").build())).isFalse();
        assertThat(RuntimeLevels.matchesDefinition(DEFINITION, base.generator(AtlantisLevelRegistry.VOID_STRUCTURE_GRID_CHUNK_GENERATOR, "minecraft:stone").build())).isFalse();
        assertThat(RuntimeLevels.matchesDefinition(DEFINITION, base.generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone").dimensionType("minecraft:the_nether").build())).isFalse();
        assertThat(RuntimeLevels.matchesDefinition(DEFINITION, RuntimeLevelSpec.builder("test", "a").generator(AtlantisLevelRegistry.SUPERFLAT_CHUNK_GENERATOR, "minecraft:stone").build())).isFalse();
        assertThat(RuntimeLevels.matchesDefinition(DEFINITION, base.generator(registries -> null).build())).isFalse();
    }
}
