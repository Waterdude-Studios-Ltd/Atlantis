package de.waterdu.atlantis.permission;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests {@link PermissionDefault}.
 */
class PermissionDefaultTest {

    /**
     * Checks that each default compares the permission level as the vanilla levels do, and that {@link PermissionDefault#ALL}
     * and {@link PermissionDefault#NONE} ignore the level.
     */
    @Test
    void testsPermissionLevels() {
        assertThat(PermissionDefault.ALL.test(0)).isTrue();
        assertThat(PermissionDefault.NONE.test(4)).isFalse();
        assertThat(PermissionDefault.GAMEMASTER.test(1)).isFalse();
        assertThat(PermissionDefault.GAMEMASTER.test(2)).isTrue();
        assertThat(PermissionDefault.OWNER.test(3)).isFalse();
        assertThat(PermissionDefault.OWNER.test(4)).isTrue();
    }

    /**
     * Checks that {@link PermissionDefault#NONE} is the strictest default, followed by the higher operator levels.
     */
    @Test
    void ordersByStrictness() {
        assertThat(PermissionDefault.ALL.stricter(PermissionDefault.MODERATOR)).isEqualTo(PermissionDefault.MODERATOR);
        assertThat(PermissionDefault.OWNER.stricter(PermissionDefault.GAMEMASTER)).isEqualTo(PermissionDefault.OWNER);
        assertThat(PermissionDefault.OWNER.stricter(PermissionDefault.NONE)).isEqualTo(PermissionDefault.NONE);
        assertThat(PermissionDefault.NONE.stricter(PermissionDefault.ALL)).isEqualTo(PermissionDefault.NONE);
    }

    /**
     * Checks that a check without a player only passes for {@link PermissionDefault#ALL}.
     */
    @Test
    void offlineChecksWithoutAPlayer() {
        assertThat(PermissionDefault.ALL.test((net.minecraft.server.level.ServerPlayer) null)).isTrue();
        assertThat(PermissionDefault.MODERATOR.test((net.minecraft.server.level.ServerPlayer) null)).isFalse();
    }
}
