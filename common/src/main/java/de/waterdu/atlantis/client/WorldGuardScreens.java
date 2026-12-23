package de.waterdu.atlantis.client;

import de.waterdu.atlantis.Placeholders;
import de.waterdu.atlantis.Strings;
import de.waterdu.atlantis.trident.AddonProblem;
import de.waterdu.atlantis.trident.TridentLogger;
import de.waterdu.atlantis.trident.WorldGuard;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import de.waterdu.atlantis.util.text.TextUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

import java.util.stream.Collectors;

/**
 * Shows why {@link WorldGuard} refuses to open a world on a client. The client mixins of the world screens call it
 * before the game opens the folder of the world.
 */
public final class WorldGuardScreens {

    private static final int SHOWN_ADDONS = 4;
    private static final int SHOWN_REASON_LENGTH = 120;

    /**
     * Prevents instantiation.
     */
    private WorldGuardScreens() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Makes the screen that tells the player why the world does not open, and logs every addon. The screen closes only
     * with its button, so that the way back always runs.
     *
     * @param refusal the result of {@link WorldGuard#beforeWorld()} or {@link WorldGuard#afterRegistries()}
     * @param back goes back to the menu and releases what the caller holds
     * @return the screen, or {@code null} if the world can open
     */
    public static @Nullable AlertScreen screen(WorldGuard.@Nullable Refusal refusal, Runnable back) {
        if (refusal == null) {
            return null;
        }

        TridentLogger.error("The world does not open, because these addons are not complete: {}", refusal.problems().stream().map(AddonProblem::describe).collect(Collectors.joining("; ")));
        return new AlertScreen(back, Strings.WorldGuard.Title.format().compile(), WorldGuardScreens.message(refusal), CommonComponents.GUI_BACK, false);
    }

    /**
     * Shows the screen of {@link #screen} if the world cannot open.
     *
     * @param minecraft the client
     * @param refusal the result of {@link WorldGuard#beforeWorld()} or {@link WorldGuard#afterRegistries()}
     * @param back goes back to the menu and releases what the caller holds
     * @return {@code true} if the world must not open
     */
    public static boolean refuse(Minecraft minecraft, WorldGuard.@Nullable Refusal refusal, Runnable back) {
        var screen = WorldGuardScreens.screen(refusal, back);
        if (screen == null) {
            return false;
        }

        minecraft.setScreen(screen);
        return true;
    }

    /**
     * Writes the text of the screen. It shows the first addons and shortens long reasons, so that the text fits above
     * the button. The log has all of it.
     *
     * @param refusal why the world does not open
     * @return the text
     */
    static Component message(WorldGuard.Refusal refusal) {
        var problems = refusal.problems();
        var text = Component.empty().append(Strings.WorldGuard.Reason.format().compile()).append("\n");
        for (var problem : problems.subList(0, Math.min(SHOWN_ADDONS, problems.size()))) {
            var reason = TextUtils.escape(WorldGuardScreens.shorten(problem.reason().plain()));
            text.append("\n").append(Strings.WorldGuard.Addon.format(Placeholders.ADDON.with(TextUtils.escape(problem.name())), Placeholders.REASON.with(reason)).compile());
        }

        var hidden = problems.size() - SHOWN_ADDONS;
        if (hidden > 0) {
            text.append("\n").append(Strings.WorldGuard.More.plural(hidden).format(Placeholders.COUNT.with(hidden)).compile());
        }

        var advice = WorldGuard.isSetByProperty()
                ? Strings.WorldGuard.AdviceProperty.format(Placeholders.SETTING.with(TextUtils.escape(WorldGuard.PROPERTY)))
                : Strings.WorldGuard.Advice.format(Placeholders.SETTING.with(TextUtils.escape(WorldGuard.SETTING)));
        text.append("\n\n").append(advice.compile());

        return text;
    }

    /**
     * Shortens a text to one line of at most {@value #SHOWN_REASON_LENGTH} characters.
     *
     * @param text the text
     * @return the text, with an ellipsis if it was longer
     */
    private static String shorten(String text) {
        var line = text.replaceAll("\\s+", " ").strip();
        return line.length() <= SHOWN_REASON_LENGTH ? line : line.substring(0, SHOWN_REASON_LENGTH - 1).strip() + "…";
    }
}
