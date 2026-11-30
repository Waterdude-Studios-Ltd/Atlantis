package de.waterdu.atlantis.mod.plugin;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the plugin lookup of {@link PluginBridge}.
 */
class PluginBridgeTest {

    /**
     * Checks that a plugin is found by a name in another case, because the plugin manager compares names with their
     * case.
     */
    @Test
    void aPluginIsFoundByANameInAnotherCase() {
        var vault = mock(Plugin.class);
        when(vault.getName()).thenReturn("Vault");
        var manager = mock(PluginManager.class);
        when(manager.getPlugins()).thenReturn(new Plugin[]{vault});

        assertThat(PluginBridge.findPlugin(manager, "vault")).isSameAs(vault);
    }

    /**
     * Checks that the exact name wins, and that an unknown name finds nothing.
     */
    @Test
    void theExactNameWinsAndAnUnknownNameFindsNothing() {
        var exact = mock(Plugin.class);
        var manager = mock(PluginManager.class);
        when(manager.getPlugin("Vault")).thenReturn(exact);
        when(manager.getPlugins()).thenReturn(new Plugin[]{exact});
        when(exact.getName()).thenReturn("Vault");

        assertThat(PluginBridge.findPlugin(manager, "Vault")).isSameAs(exact);
        assertThat(PluginBridge.findPlugin(manager, "Economy")).isNull();
    }
}
