package de.waterdu.atlantis.trident.mixin;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.launch.MixinInitialisationError;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests when {@link AddonMixins} keeps the mixin configs of addons for later, when it adds them, and what it does with a
 * config that fails.
 */
class AddonMixinsTest {

    private static final long WAIT_SECONDS = 60;

    /**
     * Drops the configs that a test kept.
     */
    @AfterEach
    void clearDeferred() {
        AddonMixins.clearDeferred();
    }

    /**
     * Checks that a thread that selects configs, as Mixin does on another mod loading thread, does not stop this
     * thread from adding the configs that were kept for later.
     */
    @Test
    void anotherSelectingThreadDoesNotStopTheAdd() throws InterruptedException {
        var selecting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var other = new Thread(() -> AddonMixins.whileSelecting(() -> {
            selecting.countDown();
            AddonMixinsTest.await(release);
            return null;
        }));
        other.start();

        try {
            assertThat(selecting.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            AddonMixins.defer(Map.of("kept.mixins.json", "kept"));
            var added = new LinkedHashMap<String, String>();
            AddonMixins.registerDeferred(added::putAll);

            assertThat(AddonMixins.isSelecting()).isFalse();
            assertThat(added).containsExactly(Map.entry("kept.mixins.json", "kept"));
        } finally {
            release.countDown();
            other.join();
        }
    }

    /**
     * Checks that the thread that selects configs keeps them, and that the same thread adds them after it stops
     * selecting.
     */
    @Test
    void theSelectingThreadKeepsTheConfigsUntilItStops() {
        AddonMixins.defer(Map.of("kept.mixins.json", "kept"));
        var added = new LinkedHashMap<String, String>();
        AddonMixins.whileSelecting(() -> {
            AddonMixins.registerDeferred(added::putAll);
            return null;
        });

        assertThat(added).isEmpty();

        AddonMixins.registerDeferred(added::putAll);

        assertThat(added).containsExactly(Map.entry("kept.mixins.json", "kept"));
    }

    /**
     * Checks that a config that fails, with an exception or with an error, is left out, that the configs after it are
     * still added, and that only the failed ones count as left out.
     */
    @Test
    void aConfigThatFailsLeavesOutOnlyItself() {
        var owners = new LinkedHashMap<String, String>();
        owners.put("error.mixins.json", "first");
        owners.put("exception.mixins.json", "first");
        owners.put("good.mixins.json", "second");

        var added = AddonMixins.addEach(owners, config -> {
            if (config.startsWith("error")) {
                throw new MixinInitialisationError("Error initialising mixin config " + config);
            }

            if (config.startsWith("exception")) {
                throw new IllegalStateException();
            }
        });

        assertThat(added).containsExactly(Map.entry("good.mixins.json", "second"));
        assertThat(AddonMixins.isLeftOut("error.mixins.json")).isTrue();
        assertThat(AddonMixins.isLeftOut("exception.mixins.json")).isTrue();
        assertThat(AddonMixins.isLeftOut("good.mixins.json")).isFalse();
    }

    /**
     * Checks that an error of the JVM is not treated as an error of the config, also when Mixin wrapped it because it
     * happened in a parent config.
     */
    @Test
    void anErrorOfTheJvmIsThrown() {
        var error = new OutOfMemoryError("test");
        var wrapped = new MixinInitialisationError("Error initialising parent mixin config", error);

        assertThatThrownBy(() -> AddonMixins.addEach(Map.of("memory.mixins.json", "first"), config -> {
            throw wrapped;
        })).isSameAs(error);
        assertThat(AddonMixins.isLeftOut("memory.mixins.json")).isFalse();
    }

    /**
     * Checks that only a config that Mixin already has with the ID of the same addon counts as registered early. One
     * that has another owner, or none, stays in the map.
     */
    @Test
    void onlyAConfigOfTheSameAddonCountsAsEarly() {
        var owners = new LinkedHashMap<>(Map.of("same.mixins.json", "addon", "other.mixins.json", "addon", "none.mixins.json", "addon", "new.mixins.json", "addon"));
        var registered = new HashMap<String, IMixinConfig>();
        registered.put("same.mixins.json", AddonMixinsTest.config("addon"));
        registered.put("other.mixins.json", AddonMixinsTest.config("another"));
        registered.put("none.mixins.json", AddonMixinsTest.config(null));

        assertThat(AddonMixins.removeEarly(owners, registered)).containsExactly("same.mixins.json");
        assertThat(owners).containsOnlyKeys("other.mixins.json", "none.mixins.json", "new.mixins.json");
    }

    /**
     * Creates a config that has only the decoration with the ID of its owner.
     *
     * @param owner the ID of the owner, or {@code null} for a config without the decoration
     * @return the config
     */
    private static IMixinConfig config(@Nullable String owner) {
        return (IMixinConfig) Proxy.newProxyInstance(AddonMixinsTest.class.getClassLoader(), new Class<?>[] {IMixinConfig.class}, (proxy, method, args) -> switch (method.getName()) {
            case "hasDecoration" -> owner != null;
            case "getDecoration" -> owner;
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    /**
     * Waits for a latch, at most {@value #WAIT_SECONDS} seconds.
     *
     * @param latch the latch
     */
    private static void await(CountDownLatch latch) {
        try {
            latch.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
