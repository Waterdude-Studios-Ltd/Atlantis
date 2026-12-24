package de.waterdu.robot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.mod.proxy.delegate.PokemonDelegate;
import de.waterdu.atlantis.mod.wrapper.pokemon.pokemon.UPokemon;
import de.waterdu.atlantis.util.entity.PlayerReference;
import de.waterdu.atlantis.util.java.ExceptionUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Prepares a scenario on the server, and tells what the server knows of a player.
 */
final class Stage {

    private static final int FLOOR = -60;
    private static final int SIZE = 8;
    private static final int HEIGHT = 6;
    private static final int DISTANCE = 2;
    private static final int LEVEL = 20;
    private static final int MOVES = 1;

    private Stage() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gives a player the state that each scenario starts from: in survival mode at the start of the flat world, with no
     * items, no Pokémon, and nothing else around. What the addon was told is forgotten.
     *
     * @param player the player
     */
    static void reset(ServerPlayer player) {
        Witness.reset();
        player.closeContainer();
        player.setGameMode(GameType.SURVIVAL);
        player.inventoryMenu.setCarried(ItemStack.EMPTY);
        player.getInventory().clearContent();
        player.inventoryMenu.broadcastFullState();
        player.setHealth(player.getMaxHealth());

        if (Mods.isDelegatePresent(PokemonDelegate.class)) {
            var reference = PlayerReference.get(player);
            var party = Mods.pokemon().party(reference);
            party.retrieveAll();
            List.copyOf(party.all()).forEach(party::remove);
            var pc = Mods.pokemon().pc(reference);
            List.copyOf(pc.all()).forEach(pc::remove);
        }

        var level = player.serverLevel();
        var others = new ArrayList<Entity>();
        level.getAllEntities().forEach(others::add);
        others.stream().filter(entity -> !(entity instanceof Player)).forEach(Entity::discard);
        BlockPos.betweenClosed(-SIZE, FLOOR, -SIZE, SIZE, FLOOR + HEIGHT, SIZE).forEach(position -> level.setBlockAndUpdate(position, Blocks.AIR.defaultBlockState()));
        player.teleportTo(level, 0.5, FLOOR, 0.5, 0, 0);
    }

    /**
     * Gives a player items.
     *
     * @param player the player
     * @param count the number
     * @param name the name of the item
     * @throws IllegalStateException if the inventory is full
     */
    static void give(ServerPlayer player, int count, String name) {
        if (!player.getInventory().add(new ItemStack(Names.find(name), count))) {
            throw new IllegalStateException("The inventory has no space for " + count + " " + name);
        }
    }

    /**
     * Gives a player a Pokémon. It knows only one move, so that it can learn others at an evolution. With four moves, a
     * screen would ask which one to forget.
     *
     * @param player the player
     * @param species the species
     * @param item the name of the item that it holds, or {@value Names#NOTHING}
     * @param stored {@code true} to put it into the PC and not into the party
     */
    static void givePokemon(ServerPlayer player, String species, String item, boolean stored) {
        var pokemon = Mods.pokemon().spec(species, "level:" + LEVEL).create();
        for (var slot = pokemon.moveset().size() - 1; slot >= MOVES; slot--) {
            pokemon.moveset().remove(slot);
        }

        if (!item.equals(Names.NOTHING)) {
            pokemon.setHeldItem(new ItemStack(Names.find(item)));
        }

        var reference = PlayerReference.get(player);
        var added = stored ? Mods.pokemon().pc(reference).add(pokemon) : Mods.pokemon().party(reference).add(pokemon);
        if (!added) {
            throw new IllegalStateException("There is no space for " + species);
        }
    }

    /**
     * Places a block in front of a player, as the item of the block does.
     *
     * @param player the player
     * @param name the name of the block
     * @return the position of the block
     */
    static JsonObject place(ServerPlayer player, String name) {
        if (!(Names.find(name) instanceof BlockItem item)) {
            throw new IllegalArgumentException(name + " is no block");
        }

        var ground = Stage.groundAhead(player);
        var hit = new BlockHitResult(Vec3.upFromBottomCenterOf(ground, 1), Direction.UP, ground, false);
        if (!item.place(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, new ItemStack(item), hit)).consumesAction()) {
            throw new IllegalStateException(name + " cannot stand in front of the player");
        }

        return Stage.describe(ground.above());
    }

    /**
     * Finds the ground some steps in front of a player.
     *
     * @param player the player
     * @return the position of the block
     */
    static BlockPos groundAhead(ServerPlayer player) {
        return player.blockPosition().relative(player.getDirection(), DISTANCE).below();
    }

    /**
     * Describes a position.
     *
     * @param position the position
     * @return its coordinates
     */
    static JsonObject describe(BlockPos position) {
        var described = new JsonObject();
        described.addProperty("x", position.getX());
        described.addProperty("y", position.getY());
        described.addProperty("z", position.getZ());
        return described;
    }

    /**
     * Describes a player as the server sees them.
     *
     * @param player the player
     * @return the cursor, the inventory, the Pokémon, what the addon was told, and the clicks that pages took
     */
    static JsonObject state(ServerPlayer player) {
        var state = new JsonObject();
        state.addProperty("creative", player.isCreative());
        state.addProperty("cursor", Names.withCount(player.containerMenu.getCarried()));
        state.add("inventory", Names.count(player.getInventory()));
        state.add("told", Witness.told());
        state.add("clicks", Witness.clicks());
        if (Mods.isDelegatePresent(PokemonDelegate.class)) {
            var reference = PlayerReference.get(player);
            state.add("party", Stage.describe(Mods.pokemon().party(reference).all()));
            state.add("pc", Stage.describe(Mods.pokemon().pc(reference).all()));
        }
        return state;
    }

    /**
     * Describes the Pokémon of a storage.
     *
     * @param storage the Pokémon
     * @return the name and the held item of each one
     */
    private static JsonArray describe(Collection<? extends UPokemon<?>> storage) {
        var described = new JsonArray();
        for (var pokemon : storage) {
            var entry = new JsonObject();
            entry.addProperty("name", pokemon.species().name());
            entry.addProperty("holds", Names.of(pokemon.heldItem()));
            described.add(entry);
        }
        return described;
    }
}
