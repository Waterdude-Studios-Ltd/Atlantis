package de.waterdu.atlantis.permission;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link PermissionRegistry}.
 */
class PermissionRegistryTest {

    private static final ClassLoader LOADER = PermissionRegistryTest.class.getClassLoader();

    /**
     * Removes the nodes of other tests.
     */
    @BeforeEach
    void clear() {
        PermissionRegistry.clearForTesting();
        Providers.NODES.clear();
    }

    /**
     * Removes the nodes of this test.
     */
    @AfterEach
    void clearAfter() {
        PermissionRegistry.clearForTesting();
    }

    /**
     * Checks that a manifest adds its nodes with their defaults, and that a node without a default gets
     * {@link PermissionDefault#GAMEMASTER}.
     */
    @Test
    void loadsTheNodesOfAManifest() {
        load("mod_a", """
                {"format": 1, "nodes": [
                    {"node": "mod_a.use", "default": "ALL", "sites": []},
                    {"node": "mod_a.admin", "default": null, "sites": []}
                ]}""");

        assertThat(PermissionRegistry.nodes()).extracting(PermissionRegistry.Node::node).containsExactly("mod_a.admin", "mod_a.use");
        assertThat(Objects.requireNonNull(PermissionRegistry.find("mod_a.use")).fallback()).isEqualTo(PermissionDefault.ALL);
        var admin = Objects.requireNonNull(PermissionRegistry.find("mod_a.admin"));
        assertThat(admin.fallback()).isEqualTo(PermissionDefault.GAMEMASTER);
        assertThat(admin.declared()).isFalse();
        assertThat(admin.owners()).containsExactly("mod_a");
    }

    /**
     * Checks that invalid nodes are skipped, and that a manifest of an unknown format changes nothing.
     */
    @Test
    void skipsInvalidNodesAndUnknownFormats() {
        load("mod_a", """
                {"format": 1, "nodes": [{"node": "Mod_A.Use", "default": "ALL"}, {"node": "single", "default": "ALL"}, {"node": "mod_a.ok", "default": "ALL"}]}""");
        load("mod_b", """
                {"format": 2, "nodes": [{"node": "mod_b.use", "default": "ALL"}]}""");

        assertThat(PermissionRegistry.nodes()).extracting(PermissionRegistry.Node::node).containsExactly("mod_a.ok");
    }

    /**
     * Checks that a manifest with a wrong structure is skipped without an exception, and that the nodes of other
     * owners stay.
     */
    @Test
    void skipsMalformedManifests() {
        load("mod_a", """
                {"format": 1, "nodes": [{"node": "mod_a.ok", "default": "ALL"}]}""");
        load("mod_b", """
                {"format": 1, "nodes": [{"default": "ALL"}]}""");
        load("mod_c", """
                {"format": 1, "nodes": {"node": "mod_c.use"}}""");
        load("mod_d", """
                {"format": 1, "nodes": [{"node": "mod_d.use", "default": "EVERYONE"}]}""");
        load("mod_e", "[]");

        assertThat(PermissionRegistry.nodes()).extracting(PermissionRegistry.Node::node).containsExactly("mod_a.ok");
    }

    /**
     * Checks that a new manifest of an owner replaces its manifest nodes, and keeps its declared nodes and the nodes
     * of the providers that the new manifest still names.
     */
    @Test
    void reloadKeepsDeclaredAndProvidedNodes() {
        var withProvider = """
                {"format": 1, "nodes": [{"node": "addon_a.%2$s", "default": "ALL"}], "providers": [{"class": "%1$s", "method": "list", "default": "ALL"}]}""";
        load("addon_a", withProvider.formatted(Providers.class.getName(), "old"));
        PermissionRegistry.declare("addon_a", "addon_a.declared", PermissionDefault.ALL);
        Providers.NODES.add("addon_a.provided");
        PermissionRegistry.runProviders(owner -> true, owner -> {});

        load("addon_a", withProvider.formatted(Providers.class.getName(), "new"));
        assertThat(PermissionRegistry.nodes()).extracting(PermissionRegistry.Node::node).containsExactly("addon_a.declared", "addon_a.new", "addon_a.provided");

        load("addon_a", """
                {"format": 1, "nodes": []}""");
        assertThat(PermissionRegistry.nodes()).extracting(PermissionRegistry.Node::node).containsExactly("addon_a.declared");
    }

    /**
     * Checks that the stricter default wins when two owners give a node different defaults, and that a declaration
     * without a default does not change the default.
     */
    @Test
    void keepsTheStricterDefault() {
        load("mod_a", """
                {"format": 1, "nodes": [{"node": "shared.node", "default": "ALL"}, {"node": "shared.none", "default": "OWNER"}]}""");
        load("mod_b", """
                {"format": 1, "nodes": [{"node": "shared.node", "default": "OWNER"}, {"node": "shared.none", "default": "NONE"}]}""");
        load("mod_c", """
                {"format": 1, "nodes": [{"node": "shared.node", "default": null}]}""");

        var node = Objects.requireNonNull(PermissionRegistry.find("shared.node"));
        assertThat(node.fallback()).isEqualTo(PermissionDefault.OWNER);
        assertThat(node.conflicting()).isTrue();
        assertThat(node.owners()).containsExactly("mod_a", "mod_b", "mod_c");
        assertThat(Objects.requireNonNull(PermissionRegistry.find("shared.none")).fallback()).isEqualTo(PermissionDefault.NONE);
    }

    /**
     * Checks that a declared node is known, and that removing its owner removes it.
     */
    @Test
    void declaresAndRemovesNodes() {
        assertThat(PermissionRegistry.declare("addon_a", "addon_a.use", PermissionDefault.MODERATOR)).isTrue();
        assertThat(PermissionRegistry.declare("addon_a", "not valid", PermissionDefault.MODERATOR)).isFalse();
        assertThat(PermissionRegistry.countOwnedBy("addon_a")).isEqualTo(1);
        assertThat(Objects.requireNonNull(PermissionRegistry.find("addon_a.use")).fallback()).isEqualTo(PermissionDefault.MODERATOR);

        assertThat(PermissionRegistry.remove("addon_a")).isEqualTo(1);
        assertThat(PermissionRegistry.find("addon_a.use")).isNull();
        assertThat(PermissionRegistry.remove("addon_a")).isZero();
    }

    /**
     * Checks that providers add their nodes, that a second run replaces them, that a map provider gives each node its
     * own default, and that a failing provider does not stop the others.
     */
    @Test
    void providersReplaceTheirNodes() {
        load("mod_a", """
                {"format": 1, "providers": [
                    {"class": "%1$s", "method": "list", "default": "ALL"},
                    {"class": "%1$s", "method": "fails", "default": "ALL"},
                    {"class": "%1$s", "method": "map", "default": "ALL"}
                ]}""".formatted(Providers.class.getName()));
        var waited = new ArrayList<String>();

        Providers.NODES.add("mod_a.first");
        PermissionRegistry.runProviders(owner -> true, waited::add);
        assertThat(Objects.requireNonNull(PermissionRegistry.find("mod_a.first")).fallback()).isEqualTo(PermissionDefault.ALL);
        assertThat(Objects.requireNonNull(PermissionRegistry.find("mod_a.mapped")).fallback()).isEqualTo(PermissionDefault.ADMIN);
        assertThat(waited).containsExactly("mod_a");

        Providers.NODES.clear();
        Providers.NODES.add("mod_a.second");
        PermissionRegistry.runProviders(owner -> true, waited::add);
        assertThat(PermissionRegistry.find("mod_a.first")).isNull();
        assertThat(PermissionRegistry.find("mod_a.second")).isNotNull();

        PermissionRegistry.runProviders("mod_b"::equals, waited::add);
        assertThat(waited).containsExactly("mod_a", "mod_a");
    }

    /**
     * Checks that a listener gets the known nodes at once, then each new node.
     */
    @Test
    void listenersGetNewNodes() {
        PermissionRegistry.declare("mod_a", "mod_a.first", PermissionDefault.ALL);
        var heard = new ArrayList<String>();
        PermissionRegistry.listen(node -> heard.add(node.node() + "=" + node.fallback()));
        PermissionRegistry.declare("mod_a", "mod_a.second", PermissionDefault.NONE);

        assertThat(heard).containsExactly("mod_a.first=ALL", "mod_a.second=NONE");
    }

    /**
     * Loads a manifest.
     *
     * @param owner the owner of the manifest
     * @param json the text of the manifest
     */
    private static void load(String owner, String json) {
        PermissionRegistry.load(owner, json.getBytes(StandardCharsets.UTF_8), LOADER);
    }

    /**
     * The providers of {@link #providersReplaceTheirNodes()}.
     */
    static final class Providers {

        static final List<String> NODES = new ArrayList<>();

        /**
         * Prevents instantiation.
         */
        private Providers() {}

        /**
         * @return the nodes in {@link #NODES}
         */
        static List<String> list() {
            return List.copyOf(NODES);
        }

        /**
         * @return a node with its own default
         */
        static Map<String, PermissionDefault> map() {
            return Map.of("mod_a.mapped", PermissionDefault.ADMIN);
        }

        /**
         * @return never returns
         */
        static List<String> fails() {
            throw new IllegalStateException("provider failure");
        }
    }
}
