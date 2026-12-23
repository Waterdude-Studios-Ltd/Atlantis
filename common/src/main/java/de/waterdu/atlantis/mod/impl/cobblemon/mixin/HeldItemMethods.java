package de.waterdu.atlantis.mod.impl.cobblemon.mixin;

import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Names the code of Cobblemon that the mixins in {@code de.waterdu.atlantis.mixin.cobblemon} change. Checked in the
 * bytecode of Cobblemon 1.8.3, whose jars for NeoForge and Fabric have the same calls. It names no class of Cobblemon or
 * Minecraft, because {@link CobblemonMixinPlugin} uses it before these classes load.
 *
 * <p>No Fabric mapping changes the names of Cobblemon. The targets of the mixins thus leave out each descriptor, which
 * has names of Minecraft. {@code take} is a method of Minecraft, so it has one target for each set of names: Mojang names
 * on NeoForge and in a Fabric development run, intermediary names on a normal Fabric server.
 */
public final class HeldItemMethods {

    static final String POKEMON = "com.cobblemon.mod.common.pokemon.Pokemon";
    public static final String OFFER_ITEM = "offerItem";
    public static final String PICK_UP = "create$lambda$0$0$0";
    public static final String SWAP_COSMETIC_ITEM = "Lcom/cobblemon/mod/common/pokemon/Pokemon;swapCosmeticItem";
    public static final String SWAP_HELD_ITEM = "Lcom/cobblemon/mod/common/pokemon/Pokemon;swapHeldItem";
    public static final String SWAP_HELD_ITEM_DEFAULT = "Lcom/cobblemon/mod/common/pokemon/Pokemon;swapHeldItem$default";
    public static final String TAKE = "Lcom/cobblemon/mod/common/entity/pokemon/PokemonEntity;take";
    public static final String TAKE_INTERMEDIARY = "Lcom/cobblemon/mod/common/entity/pokemon/PokemonEntity;method_6103";

    /**
     * The names of the methods that move an item, and of those that ask the listeners and read what they decided. A method
     * that calls another one of them than in {@link #CHANGES} changed.
     */
    static final Set<String> WATCHED = Set.of(
            "emit", "isCanceled", "getReceiving", "getReturning", "getDecrement",
            "swapHeldItem", "swapHeldItem$default", "swapCosmeticItem", "swapCosmeticItem$default", "giveOrDropItemStack",
            "giveOrDropItemStack$default", "dropItem", "take", "shrink", "split", "consume", "copyAndClear", "grow", "add",
            "addItem", "drop", "setItem", "setItemInHand", "setItemSlot", "placeItemBackInInventory", "removeItem",
            "removeItemNoUpdate", "discard"
    );

    private static final String PRE = "Lcom/cobblemon/mod/common/api/events/pokemon/HeldItemEvent$Pre;";
    private static final String EMIT = "Lcom/cobblemon/mod/common/api/reactive/EventObservable;emit([Ljava/lang/Object;)V";

    /**
     * The calls of the two methods of a Pokémon that change an item. They move nothing before they know if a listener
     * canceled the event.
     */
    private static final List<String> SWAP_CALLS = List.of(
            EMIT, PRE + "isCanceled()Z", PRE + "getReceiving()Lnet/minecraft/world/item/ItemStack;", PRE + "getDecrement()Z",
            PRE + "getReceiving()Lnet/minecraft/world/item/ItemStack;", "Lnet/minecraft/world/item/ItemStack;shrink(I)V",
            PRE + "getReturning()Lnet/minecraft/world/item/ItemStack;", PRE + "getDecrement()Z", EMIT,
            PRE + "getReturning()Lnet/minecraft/world/item/ItemStack;"
    );

    private static final Method SWAP_HELD = new Method(
            POKEMON, "swapHeldItem(Lnet/minecraft/world/item/ItemStack;ZZ)Lnet/minecraft/world/item/ItemStack;", SWAP_CALLS
    );
    private static final Method SWAP_COSMETIC = new Method(
            POKEMON, "swapCosmeticItem(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;", SWAP_CALLS
    );

    /**
     * What each mixin changes, with the code that it relies on.
     */
    static final Map<String, Change> CHANGES = Map.of(
            "MixinPokemonEntity", new Change("the offer of a held or cosmetic item", List.of(new Method(
                    "com.cobblemon.mod.common.entity.pokemon.PokemonEntity",
                    OFFER_ITEM + "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Z)Z",
                    List.of(
                            SWAP_COSMETIC_ITEM + "(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;",
                            SWAP_HELD_ITEM + "(Lnet/minecraft/world/item/ItemStack;ZZ)Lnet/minecraft/world/item/ItemStack;",
                            "Lcom/cobblemon/mod/common/util/PlayerExtensionsKt;giveOrDropItemStack(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;Z)V"
                    )
            ), SWAP_HELD, SWAP_COSMETIC)),
            "MixinPickUpItemTask", new Change("the pick-up of an item", List.of(new Method(
                    "com.cobblemon.mod.common.entity.pokemon.ai.tasks.PickUpItemTask",
                    PICK_UP + "(Lnet/minecraft/world/entity/ai/behavior/declarative/BehaviorBuilder$Instance;"
                            + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;Lcom/bedrockk/molang/Expression;"
                            + "Lcom/bedrockk/molang/Expression;Lnet/minecraft/server/level/ServerLevel;"
                            + "Lcom/cobblemon/mod/common/entity/pokemon/PokemonEntity;J)Z",
                    List.of(
                            TAKE + "(Lnet/minecraft/world/entity/Entity;I)V",
                            SWAP_HELD_ITEM_DEFAULT + "(Lcom/cobblemon/mod/common/pokemon/Pokemon;Lnet/minecraft/world/item/ItemStack;ZZILjava/lang/Object;)Lnet/minecraft/world/item/ItemStack;",
                            "Lcom/cobblemon/mod/common/entity/pokemon/ai/tasks/PickUpItemTask;dropItem(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)V"
                    )
            ), SWAP_HELD))
    );

    private static final Pattern INTERMEDIARY = Pattern.compile("net/minecraft/class_\\d+(?:\\$class_\\d+)*|method_\\d+");

    /**
     * The Mojang name of each intermediary name of Minecraft 1.21.1 that {@link #WATCHED} and {@link #CHANGES} need.
     *
     * <p>On a normal Fabric server, the check is thus weaker than with Mojang names. It finds only a new call of a method in
     * this table there, while each method with a watched name counts with Mojang names, for example
     * {@code ContainerHelper.removeItem}. So a later Cobblemon can fit on Fabric and not on NeoForge.
     */
    private static final Map<String, String> MOJANG_NAMES = Map.ofEntries(
            Map.entry("net/minecraft/class_1297", "net/minecraft/world/entity/Entity"),
            Map.entry("net/minecraft/class_1657", "net/minecraft/world/entity/player/Player"),
            Map.entry("net/minecraft/class_1799", "net/minecraft/world/item/ItemStack"),
            Map.entry("net/minecraft/class_3218", "net/minecraft/server/level/ServerLevel"),
            Map.entry("net/minecraft/class_7898$class_7900", "net/minecraft/world/entity/ai/behavior/declarative/BehaviorBuilder$Instance"),
            Map.entry("net/minecraft/class_7906", "net/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor"),
            Map.entry("method_5434", "removeItem"),
            Map.entry("method_5441", "removeItemNoUpdate"),
            Map.entry("method_5447", "setItem"),
            Map.entry("method_5673", "setItemSlot"),
            Map.entry("method_6103", "take"),
            Map.entry("method_6122", "setItemInHand"),
            Map.entry("method_6979", "setItem"),
            Map.entry("method_7270", "addItem"),
            Map.entry("method_7328", "drop"),
            Map.entry("method_7329", "drop"),
            Map.entry("method_7367", "add"),
            Map.entry("method_7378", "removeItem"),
            Map.entry("method_7394", "add"),
            Map.entry("method_7398", "placeItemBackInInventory"),
            Map.entry("method_7933", "grow"),
            Map.entry("method_7934", "shrink"),
            Map.entry("method_7971", "split"),
            Map.entry("method_31472", "discard"),
            Map.entry("method_32338", "placeItemBackInInventory"),
            Map.entry("method_51164", "copyAndClear"),
            Map.entry("method_57008", "consume")
    );

    private HeldItemMethods() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Replaces the intermediary names in the name or the descriptor of a member with the Mojang names. Names that the
     * tables of this class do not need stay.
     *
     * @param name a name or a descriptor from the bytecode of Cobblemon
     * @return the name or the descriptor with Mojang names
     */
    static String toMojang(String name) {
        return INTERMEDIARY.matcher(name).replaceAll(match -> Matcher.quoteReplacement(MOJANG_NAMES.getOrDefault(match.group(), match.group())));
    }

    /**
     * What a mixin changes.
     *
     * @param action what the code does, for the log
     * @param methods the method that the mixin changes, then the other methods that it relies on
     */
    record Change(String action, List<Method> methods) {

        /**
         * @return the method that the mixin changes
         */
        Method target() {
            return this.methods.getFirst();
        }
    }

    /**
     * A method of Cobblemon.
     *
     * @param owner the name of the class, with dots
     * @param signature the name and the descriptor of the method, with Mojang names
     * @param calls the calls of watched methods, in the order of the code, with Mojang names
     */
    record Method(String owner, String signature, List<String> calls) {

        /**
         * @return the name of the method
         */
        String name() {
            return this.signature.substring(0, this.signature.indexOf('('));
        }
    }
}
