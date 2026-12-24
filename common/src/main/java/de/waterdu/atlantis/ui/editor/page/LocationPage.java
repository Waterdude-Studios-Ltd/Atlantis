package de.waterdu.atlantis.ui.editor.page;

import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.editor.Binding;
import de.waterdu.atlantis.ui.editor.EditorPage;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.level.ConfigurableLevel;
import de.waterdu.atlantis.util.level.LevelPosition;
import de.waterdu.atlantis.util.level.LocalPosition;
import de.waterdu.atlantis.util.text.Tags;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.ApiStatus;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Sets a location to where the player stands. A {@link LevelPosition} value stores the position, the rotation and the
 * level together. A {@link LocalPosition} value stores the position and the rotation, and the addon keeps the level
 * itself. Each change saves at once.
 *
 * <p>The page has one row: 2 "Set to Where You Stand", 3 "Set to the Block Center" (the center of the block the
 * player stands in, the yaw turned to the nearest 90 degrees, and the pitch 0), 4 the current value, 5 "Teleport
 * There" and 6 "Clear" when the page is clearable, both only while the location is set. "Go Back" is on the
 * navigation bar below the chest.
 *
 * <pre>{@code
 * AtlantisUI.open(player, new LocationPage("Warp Position", gym.field("warpPosition"), this).clearable());
 * }</pre>
 */
public final class LocationPage extends EditorPage {

    private final Binding<Object> binding;
    private boolean clearable;

    /**
     * Creates a location page.
     *
     * @param title the title of the page
     * @param binding the location, of type {@link LevelPosition} or {@link LocalPosition}
     * @param parent the page that "Go Back" opens, or {@code null} to close
     * @throws IllegalArgumentException if the value is not a {@link LevelPosition} or a {@link LocalPosition}
     */
    @SuppressWarnings("unchecked")
    public LocationPage(Object title, Binding<?> binding, @Nullable Page parent) {
        super(title, parent);
        this.binding = (Binding<Object>) LocationPage.check(binding);
    }

    /**
     * Checks that a binding holds a location.
     *
     * @param binding the binding
     * @return the binding
     * @throws IllegalArgumentException if the value is not a {@link LevelPosition} or a {@link LocalPosition}
     */
    @ApiStatus.Internal
    public static Binding<?> check(Binding<?> binding) {
        if (!binding.is(LevelPosition.class) && !binding.is(LocalPosition.class)) {
            throw new IllegalArgumentException("A location page needs a LevelPosition or a LocalPosition, but " + binding.name() + " is " + binding.type().getSimpleName());
        }

        return binding;
    }

    /**
     * Adds a "Clear" button that sets the location to {@code null}, for a location that is not required.
     *
     * @return this page
     */
    public LocationPage clearable() {
        this.clearable = true;
        return this;
    }

    /**
     * Gets the number of rows: 1.
     *
     * @return 1
     */
    @Override
    protected int rows() {
        return 1;
    }

    /**
     * Adds the value button and the buttons that set, show and clear the location.
     *
     * @param player the player who views the page
     * @param buttons the collector that receives the buttons
     */
    @Override
    protected void addPageButtons(PlayerReference player, ButtonCollector buttons) {
        var value = this.binding.get();
        buttons.collect(Button.builder()
                .name(Tags.GREEN + "Set to Where You Stand")
                .item(Blocks.LIME_STAINED_GLASS_PANE)
                .index(NumberPage.VALUE_INDEX - 2)
                .sync()
                .onClick(click -> this.set(click.player(), false))
        );

        buttons.collect(Button.builder()
                .name(Tags.GREEN + "Set to the Block Center")
                .loreLine(Tags.GRAY + "Yaw to the nearest 90 degrees, pitch 0")
                .item(Blocks.GREEN_STAINED_GLASS_PANE)
                .index(NumberPage.VALUE_INDEX - 1)
                .sync()
                .onClick(click -> this.set(click.player(), true))
        );

        buttons.collect(Button.builder()
                .name(Tags.DARK_AQUA + "Current Location")
                .lore(LocationPage.describe(value))
                .item(Items.COMPASS)
                .index(NumberPage.VALUE_INDEX)
        );

        if (value != null) {
            buttons.collect(Button.builder()
                    .name(Tags.AQUA + "Teleport There")
                    .item(Items.ENDER_PEARL)
                    .index(NumberPage.VALUE_INDEX + 1)
                    .sync()
                    .onClick(click -> this.teleport(click.player()))
            );
        }

        if (this.clearable && value != null) {
            buttons.collect(Button.builder()
                    .name(Tags.RED + "Clear")
                    .item(Blocks.RED_STAINED_GLASS_PANE)
                    .index(NumberPage.VALUE_INDEX + 2)
                    .sync()
                    .onClick(click -> {
                        this.binding.set(null);
                        this.refresh(click.player());
                    })
            );
        }
    }

    /**
     * Sets the location to where the player stands, saves, and shows the page again.
     *
     * @param player the player
     * @param center {@code true} to snap the location to the center of the block
     */
    private void set(PlayerReference player, boolean center) {
        var entity = player.entity();
        if (entity == null) {
            return;
        }

        var position = center ? LocationPage.snap(entity.getX(), entity.getY(), entity.getZ(), entity.getYRot()) : new LocalPosition(entity);
        this.binding.set(this.binding.is(LevelPosition.class) ? LevelPosition.of(ConfigurableLevel.of(entity.level()), position) : position);
        this.refresh(player);
    }

    /**
     * Teleports the player to the location. A {@link LocalPosition} is in the level of the player.
     *
     * @param player the player
     */
    private void teleport(PlayerReference player) {
        var entity = player.entity();
        var value = this.binding.get();
        if (entity == null || value == null) {
            return;
        }

        LocationPage.teleport(entity, value);
    }

    /**
     * Teleports a player to a location.
     *
     * @param player the player
     * @param location a {@link LevelPosition} or a {@link LocalPosition}
     */
    private static void teleport(ServerPlayer player, Object location) {
        if (location instanceof LevelPosition position) {
            position.teleport(player);
        } else if (location instanceof LocalPosition position) {
            position.teleport(player);
        }
    }

    /**
     * Snaps a position to the center of its block. The yaw turns to the nearest multiple of 90 degrees, and the pitch
     * is 0.
     *
     * @param x the x coordinate
     * @param y the y coordinate, which stays as it is
     * @param z the z coordinate
     * @param yaw the yaw, in degrees
     * @return the position at the center of the block, with a yaw from -180 (included) to 180 (excluded)
     */
    static LocalPosition snap(double x, double y, double z, float yaw) {
        var snapped = Mth.wrapDegrees(Math.round(yaw / 90.0F) * 90.0F);
        return new LocalPosition(Math.floor(x) + 0.5, y, Math.floor(z) + 0.5, 0.0F, snapped);
    }

    /**
     * Describes a location in lines of lore.
     *
     * @param value a {@link LevelPosition}, a {@link LocalPosition} or {@code null}
     * @return the lines: the coordinates, the rotation and, for a {@link LevelPosition}, the level
     */
    @ApiStatus.Internal
    public static List<String> describe(@Nullable Object value) {
        var lines = new ArrayList<String>();
        LocalPosition position = null;
        if (value instanceof LevelPosition level) {
            position = level.position();
        } else if (value instanceof LocalPosition local) {
            position = local;
        }

        if (position == null) {
            lines.add(Tags.GRAY + "Not set");
            return lines;
        }

        lines.add(Tags.GRAY + "X " + Tags.WHITE + LocationPage.format(position.x) + " " + Tags.GRAY + "Y " + Tags.WHITE + LocationPage.format(position.y) + " " + Tags.GRAY + "Z " + Tags.WHITE + LocationPage.format(position.z));
        lines.add(Tags.GRAY + "Yaw " + Tags.WHITE + LocationPage.format(position.yRot()) + " " + Tags.GRAY + "Pitch " + Tags.WHITE + LocationPage.format(position.xRot()));
        if (value instanceof LevelPosition level) {
            lines.add(Tags.GRAY + "Level " + Tags.WHITE + level.levelKey().location());
        }

        return lines;
    }

    /**
     * Formats a coordinate or an angle with at most two decimals.
     *
     * @param value the value
     * @return the text, such as {@code 10.5} or {@code -90}
     */
    private static String format(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }
}
