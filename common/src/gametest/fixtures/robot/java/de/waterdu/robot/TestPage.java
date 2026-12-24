package de.waterdu.robot;

import de.waterdu.atlantis.ui.api.AtlantisUI;
import de.waterdu.atlantis.ui.api.button.Button;
import de.waterdu.atlantis.ui.api.button.ButtonCollector;
import de.waterdu.atlantis.ui.api.button.ConfirmedButtons;
import de.waterdu.atlantis.ui.api.page.Page;
import de.waterdu.atlantis.ui.api.page.PageKey;
import de.waterdu.atlantis.ui.api.page.PageOptions;
import de.waterdu.atlantis.util.entity.PlayerReference;
import net.minecraft.world.item.Items;

/**
 * A page that is not draggable. The diamond is a "Buy one" button for single clicks, and the emerald runs its action only after a
 * confirmation. Both show the page again after that. The paper counts each click and changes only its own name, so the screen
 * of the client stays open, and it sends one more click when a double click is released.
 */
@PageKey(RobotAddon.ID + ":test")
public final class TestPage implements Page {

    private static final int BUY = 11;
    private static final int COUNT = 13;
    private static final int CONFIRM = 15;

    private int bought;
    private int clicks;
    private int confirmed;

    /**
     * Gets the options of the page.
     *
     * @param player the viewer
     * @return the options
     */
    @Override
    public PageOptions options(PlayerReference player) {
        return PageOptions.builder().title("Test page").rows(3).build();
    }

    /**
     * Adds the three buttons.
     *
     * @param player the viewer
     * @param collector gets the buttons
     */
    @Override
    public void addButtons(PlayerReference player, ButtonCollector collector) {
        collector.collect(Button.builder().name("Bought: " + this.bought).item(Items.DIAMOND).index(BUY).sync().onLeftClick(click -> {
            this.bought++;
            AtlantisUI.update(player, this);
        }));
        var paper = Button.builder().name("Clicks: " + this.clicks).item(Items.PAPER).index(COUNT).sync();
        var counter = paper.build();
        collector.collect(paper.onClick(click -> {
            this.clicks++;
            counter.setName("Clicks: " + this.clicks);
        }));
        collector.collect(ConfirmedButtons.confirmed(Button.builder().name("Confirmed: " + this.confirmed).item(Items.EMERALD).index(CONFIRM).sync(), null, "Click again", click -> {
            this.confirmed++;
            AtlantisUI.update(player, this);
        }));
    }
}
