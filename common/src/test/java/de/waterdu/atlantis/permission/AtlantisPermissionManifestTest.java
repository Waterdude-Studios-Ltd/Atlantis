package de.waterdu.atlantis.permission;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks the permission manifest that the build writes for the classes of Atlantis.
 */
class AtlantisPermissionManifestTest {

    /**
     * Checks that the manifest lists every node that Atlantis checks, with the default of the check, and no providers.
     *
     * @throws IOException if the manifest cannot be read
     */
    @Test
    void listsTheNodesOfAtlantis() throws IOException {
        var loader = AtlantisPermissionManifestTest.class.getClassLoader();
        String json;
        try (var stream = Objects.requireNonNull(loader.getResourceAsStream(PermissionRegistry.MANIFEST), "the manifest is not on the class path")) {
            json = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }

        var manifest = PermissionRegistry.parse("atlantis", json, loader);
        var nodes = new LinkedHashMap<String, PermissionDefault>();
        manifest.declarations().forEach(declaration -> nodes.put(declaration.node(), declaration.fallback()));

        assertThat(nodes).containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                Map.entry("atlantis.command", PermissionDefault.ALL),
                Map.entry("atlantis.command.mods", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.reload", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.permissions", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.logpages", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.schematics", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.decorate", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.testpage", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.levelinfo", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.goto", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.command.prompt", PermissionDefault.ALL),
                Map.entry("atlantis.notify.updates", PermissionDefault.GAMEMASTER),
                Map.entry("atlantis.trident.manage", PermissionDefault.OWNER),
                Map.entry("atlantis.level.manage", PermissionDefault.OWNER)
        ));
        assertThat(manifest.providers()).isEmpty();
    }
}
