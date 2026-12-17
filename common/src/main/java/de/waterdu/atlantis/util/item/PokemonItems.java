package de.waterdu.atlantis.util.item;

import de.waterdu.atlantis.mod.Mods;
import de.waterdu.atlantis.util.java.ExceptionUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Names the items of Pixelmon and Cobblemon, each with a vanilla item in its place when the installed mod has none:
 * {@code PokemonItems.THUNDER_STONE.item()}, {@code .id()}, {@code .configurable()}. See {@link PokemonItem}. Use a
 * constant instead of an ID typed by hand. For an item that is not here, make a {@link PokemonItem} with
 * {@link PokemonItem#of(String, String, String)}.
 *
 * <p>A unit test checks every ID against the jars of Pixelmon and Cobblemon that Atlantis builds against. The
 * constants are in groups, in this order: Poké Balls, evolution stones, other evolution items, medicine, candies and
 * vitamins, battle items, mints, held items, type-enhancing items, gems, Z crystals, berries, key items and gym badges.
 * The fallback is a vanilla item that reads as the same thing, the same for each item of a group where one fits all
 * (every Poké Ball is a snowball, every badge a gold nugget). An item with no vanilla look-alike falls back to paper.
 *
 * <p>To get a whole group, use {@link #pokeBalls()}, {@link #medicine()}, {@link #battleItems()}, {@link #gems()},
 * {@link #zCrystals()}, {@link #berries()} or {@link #badges()}, for example to limit every medicine in a battle rule.
 *
 * <p>When both mods are installed, Pixelmon counts.
 */
public final class PokemonItems {

    private static final List<PokemonItem> ALL = new ArrayList<>();
    private static final List<PokemonItem> POKE_BALLS = new ArrayList<>();
    private static final List<PokemonItem> MEDICINE = new ArrayList<>();
    private static final List<PokemonItem> BATTLE_ITEMS = new ArrayList<>();
    private static final List<PokemonItem> GEMS = new ArrayList<>();
    private static final List<PokemonItem> Z_CRYSTALS = new ArrayList<>();
    private static final List<PokemonItem> BERRIES = new ArrayList<>();
    private static final List<PokemonItem> BADGES = new ArrayList<>();

    public static final PokemonItem ANCIENT_AZURE_BALL = PokemonItems.cobblemon("ancient_azure_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_CITRINE_BALL = PokemonItems.cobblemon("ancient_citrine_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_GREAT_BALL = PokemonItems.both("ancient_great_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_HEAVY_BALL = PokemonItems.both("ancient_heavy_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_IVORY_BALL = PokemonItems.cobblemon("ancient_ivory_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_POKE_BALL = PokemonItems.both("ancient_poke_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_ROSEATE_BALL = PokemonItems.cobblemon("ancient_roseate_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_SLATE_BALL = PokemonItems.cobblemon("ancient_slate_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_ULTRA_BALL = PokemonItems.both("ancient_ultra_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ANCIENT_VERDANT_BALL = PokemonItems.cobblemon("ancient_verdant_ball", "snowball", POKE_BALLS);
    public static final PokemonItem AZURE_BALL = PokemonItems.cobblemon("azure_ball", "snowball", POKE_BALLS);
    public static final PokemonItem BEAST_BALL = PokemonItems.both("beast_ball", "snowball", POKE_BALLS);
    public static final PokemonItem CHERISH_BALL = PokemonItems.both("cherish_ball", "snowball", POKE_BALLS);
    public static final PokemonItem CITRINE_BALL = PokemonItems.cobblemon("citrine_ball", "snowball", POKE_BALLS);
    public static final PokemonItem DIVE_BALL = PokemonItems.both("dive_ball", "snowball", POKE_BALLS);
    public static final PokemonItem DREAM_BALL = PokemonItems.both("dream_ball", "snowball", POKE_BALLS);
    public static final PokemonItem DUSK_BALL = PokemonItems.both("dusk_ball", "snowball", POKE_BALLS);
    public static final PokemonItem FAST_BALL = PokemonItems.both("fast_ball", "snowball", POKE_BALLS);

    /**
     * The Feather Ball. Cobblemon names it the Ancient Feather Ball.
     */
    public static final PokemonItem FEATHER_BALL = PokemonItems.pair("feather_ball", "ancient_feather_ball", "snowball", POKE_BALLS);

    public static final PokemonItem FRIEND_BALL = PokemonItems.both("friend_ball", "snowball", POKE_BALLS);

    /**
     * The Gigaton Ball. Cobblemon names it the Ancient Gigaton Ball.
     */
    public static final PokemonItem GIGATON_BALL = PokemonItems.pair("gigaton_ball", "ancient_gigaton_ball", "snowball", POKE_BALLS);

    public static final PokemonItem GREAT_BALL = PokemonItems.both("great_ball", "snowball", POKE_BALLS);
    public static final PokemonItem GS_BALL = PokemonItems.pixelmon("gs_ball", "snowball", POKE_BALLS);
    public static final PokemonItem HEAL_BALL = PokemonItems.both("heal_ball", "snowball", POKE_BALLS);
    public static final PokemonItem HEAVY_BALL = PokemonItems.both("heavy_ball", "snowball", POKE_BALLS);

    /**
     * The Jet Ball. Cobblemon names it the Ancient Jet Ball.
     */
    public static final PokemonItem JET_BALL = PokemonItems.pair("jet_ball", "ancient_jet_ball", "snowball", POKE_BALLS);

    /**
     * The Leaden Ball. Cobblemon names it the Ancient Leaden Ball.
     */
    public static final PokemonItem LEADEN_BALL = PokemonItems.pair("leaden_ball", "ancient_leaden_ball", "snowball", POKE_BALLS);

    public static final PokemonItem LEVEL_BALL = PokemonItems.both("level_ball", "snowball", POKE_BALLS);
    public static final PokemonItem LOVE_BALL = PokemonItems.both("love_ball", "snowball", POKE_BALLS);
    public static final PokemonItem LURE_BALL = PokemonItems.both("lure_ball", "snowball", POKE_BALLS);
    public static final PokemonItem LUXURY_BALL = PokemonItems.both("luxury_ball", "snowball", POKE_BALLS);
    public static final PokemonItem MASTER_BALL = PokemonItems.both("master_ball", "snowball", POKE_BALLS);
    public static final PokemonItem MOON_BALL = PokemonItems.both("moon_ball", "snowball", POKE_BALLS);
    public static final PokemonItem NEST_BALL = PokemonItems.both("nest_ball", "snowball", POKE_BALLS);
    public static final PokemonItem NET_BALL = PokemonItems.both("net_ball", "snowball", POKE_BALLS);

    /**
     * The Origin Ball. Cobblemon names it the Ancient Origin Ball.
     */
    public static final PokemonItem ORIGIN_BALL = PokemonItems.pair("origin_ball", "ancient_origin_ball", "snowball", POKE_BALLS);

    public static final PokemonItem PARK_BALL = PokemonItems.both("park_ball", "snowball", POKE_BALLS);
    public static final PokemonItem POKE_BALL = PokemonItems.both("poke_ball", "snowball", POKE_BALLS);
    public static final PokemonItem PREMIER_BALL = PokemonItems.both("premier_ball", "snowball", POKE_BALLS);
    public static final PokemonItem QUICK_BALL = PokemonItems.both("quick_ball", "snowball", POKE_BALLS);
    public static final PokemonItem REPEAT_BALL = PokemonItems.both("repeat_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ROSEATE_BALL = PokemonItems.cobblemon("roseate_ball", "snowball", POKE_BALLS);
    public static final PokemonItem SAFARI_BALL = PokemonItems.both("safari_ball", "snowball", POKE_BALLS);
    public static final PokemonItem SLATE_BALL = PokemonItems.cobblemon("slate_ball", "snowball", POKE_BALLS);
    public static final PokemonItem SPORT_BALL = PokemonItems.both("sport_ball", "snowball", POKE_BALLS);
    public static final PokemonItem STRANGE_BALL = PokemonItems.pixelmon("strange_ball", "snowball", POKE_BALLS);
    public static final PokemonItem TIMER_BALL = PokemonItems.both("timer_ball", "snowball", POKE_BALLS);
    public static final PokemonItem ULTRA_BALL = PokemonItems.both("ultra_ball", "snowball", POKE_BALLS);
    public static final PokemonItem VERDANT_BALL = PokemonItems.cobblemon("verdant_ball", "snowball", POKE_BALLS);

    /**
     * The Wing Ball. Cobblemon names it the Ancient Wing Ball.
     */
    public static final PokemonItem WING_BALL = PokemonItems.pair("wing_ball", "ancient_wing_ball", "snowball", POKE_BALLS);

    public static final PokemonItem DAWN_STONE = PokemonItems.both("dawn_stone", "prismarine_crystals");
    public static final PokemonItem DUSK_STONE = PokemonItems.both("dusk_stone", "coal");
    public static final PokemonItem EVERSTONE = PokemonItems.pair("ever_stone", "everstone", "stone");
    public static final PokemonItem FIRE_STONE = PokemonItems.both("fire_stone", "fire_charge");
    public static final PokemonItem ICE_STONE = PokemonItems.both("ice_stone", "packed_ice");
    public static final PokemonItem LEAF_STONE = PokemonItems.both("leaf_stone", "emerald");
    public static final PokemonItem MOON_STONE = PokemonItems.both("moon_stone", "ender_pearl");
    public static final PokemonItem OVAL_STONE = PokemonItems.both("oval_stone", "egg");
    public static final PokemonItem SHINY_STONE = PokemonItems.both("shiny_stone", "quartz");
    public static final PokemonItem SUN_STONE = PokemonItems.both("sun_stone", "sunflower");
    public static final PokemonItem THUNDER_STONE = PokemonItems.both("thunder_stone", "lightning_rod");
    public static final PokemonItem WATER_STONE = PokemonItems.both("water_stone", "heart_of_the_sea");

    public static final PokemonItem AUSPICIOUS_ARMOR = PokemonItems.both("auspicious_armor", "golden_chestplate");
    public static final PokemonItem BLACK_AUGURITE = PokemonItems.both("black_augurite", "obsidian");
    public static final PokemonItem CHIPPED_POT = PokemonItems.both("chipped_pot", "flower_pot");
    public static final PokemonItem CRACKED_POT = PokemonItems.both("cracked_pot", "flower_pot");
    public static final PokemonItem DEEP_SEA_SCALE = PokemonItems.both("deep_sea_scale", "paper");
    public static final PokemonItem DEEP_SEA_TOOTH = PokemonItems.both("deep_sea_tooth", "paper");
    public static final PokemonItem DRAGON_SCALE = PokemonItems.both("dragon_scale", "turtle_scute");
    public static final PokemonItem DUBIOUS_DISC = PokemonItems.both("dubious_disc", "music_disc_11");
    public static final PokemonItem ELECTIRIZER = PokemonItems.both("electirizer", "paper");
    public static final PokemonItem GALARICA_CUFF = PokemonItems.cobblemon("galarica_cuff", "paper");
    public static final PokemonItem GALARICA_WREATH = PokemonItems.both("galarica_wreath", "paper");
    public static final PokemonItem KINGS_ROCK = PokemonItems.both("kings_rock", "golden_helmet");
    public static final PokemonItem LINKING_CORD = PokemonItems.pixelmon("linking_cord", "lead");
    public static final PokemonItem LINK_CABLE = PokemonItems.cobblemon("link_cable", "lead");
    public static final PokemonItem MAGMARIZER = PokemonItems.both("magmarizer", "magma_cream");
    public static final PokemonItem MALICIOUS_ARMOR = PokemonItems.both("malicious_armor", "netherite_chestplate");
    public static final PokemonItem MASTERPIECE_TEACUP = PokemonItems.both("masterpiece_teacup", "bowl");
    public static final PokemonItem METAL_ALLOY = PokemonItems.both("metal_alloy", "iron_ingot");
    public static final PokemonItem METAL_COAT = PokemonItems.both("metal_coat", "iron_ingot");
    public static final PokemonItem PEAT_BLOCK = PokemonItems.both("peat_block", "mud");
    public static final PokemonItem PRISM_SCALE = PokemonItems.both("prism_scale", "paper");
    public static final PokemonItem PROTECTOR = PokemonItems.both("protector", "shield");
    public static final PokemonItem RAZOR_CLAW = PokemonItems.both("razor_claw", "paper");
    public static final PokemonItem RAZOR_FANG = PokemonItems.both("razor_fang", "paper");
    public static final PokemonItem REAPER_CLOTH = PokemonItems.both("reaper_cloth", "paper");
    public static final PokemonItem SACHET = PokemonItems.both("sachet", "paper");
    public static final PokemonItem SCROLL_OF_DARKNESS = PokemonItems.both("scroll_of_darkness", "paper");
    public static final PokemonItem SCROLL_OF_WATERS = PokemonItems.both("scroll_of_waters", "paper");
    public static final PokemonItem SWEET_APPLE = PokemonItems.both("sweet_apple", "apple");
    public static final PokemonItem SYRUPY_APPLE = PokemonItems.both("syrupy_apple", "apple");
    public static final PokemonItem TART_APPLE = PokemonItems.both("tart_apple", "apple");
    public static final PokemonItem UNREMARKABLE_TEACUP = PokemonItems.both("unremarkable_teacup", "bowl");
    public static final PokemonItem UPGRADE = PokemonItems.pair("up_grade", "upgrade", "paper");
    public static final PokemonItem WHIPPED_DREAM = PokemonItems.both("whipped_dream", "cake");

    public static final PokemonItem ANTIDOTE = PokemonItems.both("antidote", "milk_bucket", MEDICINE);
    public static final PokemonItem AWAKENING = PokemonItems.both("awakening", "milk_bucket", MEDICINE);
    public static final PokemonItem BERRY_JUICE = PokemonItems.both("berry_juice", "potion", MEDICINE);
    public static final PokemonItem BIG_MALASADA = PokemonItems.both("big_malasada", "milk_bucket", MEDICINE);
    public static final PokemonItem BURN_HEAL = PokemonItems.both("burn_heal", "milk_bucket", MEDICINE);
    public static final PokemonItem CASTELIACONE = PokemonItems.both("casteliacone", "milk_bucket", MEDICINE);
    public static final PokemonItem ELIXIR = PokemonItems.both("elixir", "honey_bottle", MEDICINE);
    public static final PokemonItem ENERGY_POWDER = PokemonItems.pixelmon("energy_powder", "potion", MEDICINE);
    public static final PokemonItem ENERGY_ROOT = PokemonItems.both("energy_root", "potion", MEDICINE);
    public static final PokemonItem ETHER = PokemonItems.both("ether", "honey_bottle", MEDICINE);
    public static final PokemonItem FINE_REMEDY = PokemonItems.cobblemon("fine_remedy", "potion", MEDICINE);
    public static final PokemonItem FRESH_WATER = PokemonItems.pixelmon("fresh_water", "potion", MEDICINE);
    public static final PokemonItem FULL_HEAL = PokemonItems.both("full_heal", "milk_bucket", MEDICINE);
    public static final PokemonItem FULL_RESTORE = PokemonItems.both("full_restore", "potion", MEDICINE);
    public static final PokemonItem HEAL_POWDER = PokemonItems.both("heal_powder", "milk_bucket", MEDICINE);
    public static final PokemonItem HYPER_POTION = PokemonItems.both("hyper_potion", "potion", MEDICINE);
    public static final PokemonItem ICE_HEAL = PokemonItems.both("ice_heal", "milk_bucket", MEDICINE);
    public static final PokemonItem JUBILIFE_MUFFIN = PokemonItems.cobblemon("jubilife_muffin", "milk_bucket", MEDICINE);
    public static final PokemonItem KOMALA_COFFEE = PokemonItems.pixelmon("komala_coffee", "potion", MEDICINE);
    public static final PokemonItem LAVA_COOKIE = PokemonItems.both("lava_cookie", "milk_bucket", MEDICINE);
    public static final PokemonItem LEMONADE = PokemonItems.pixelmon("lemonade", "potion", MEDICINE);
    public static final PokemonItem LUMIOSE_GALETTE = PokemonItems.both("lumiose_galette", "milk_bucket", MEDICINE);
    public static final PokemonItem MAX_ELIXIR = PokemonItems.both("max_elixir", "honey_bottle", MEDICINE);
    public static final PokemonItem MAX_ETHER = PokemonItems.both("max_ether", "honey_bottle", MEDICINE);
    public static final PokemonItem MAX_POTION = PokemonItems.both("max_potion", "potion", MEDICINE);
    public static final PokemonItem MAX_REVIVE = PokemonItems.both("max_revive", "totem_of_undying", MEDICINE);
    public static final PokemonItem MOOMOO_MILK = PokemonItems.both("moomoo_milk", "milk_bucket", MEDICINE);
    public static final PokemonItem OLD_GATEAU = PokemonItems.both("old_gateau", "milk_bucket", MEDICINE);
    public static final PokemonItem OPEN_FACED_SANDWICH = PokemonItems.cobblemon("open_faced_sandwich", "milk_bucket", MEDICINE);
    public static final PokemonItem PARALYZE_HEAL = PokemonItems.both("paralyze_heal", "milk_bucket", MEDICINE);
    public static final PokemonItem PEWTER_CRUNCHIES = PokemonItems.cobblemon("pewter_crunchies", "milk_bucket", MEDICINE);
    public static final PokemonItem PINAP_JUICE = PokemonItems.pixelmon("pinap_juice", "potion", MEDICINE);
    public static final PokemonItem POTION = PokemonItems.both("potion", "potion", MEDICINE);
    public static final PokemonItem RAGE_CANDY_BAR = PokemonItems.both("rage_candy_bar", "milk_bucket", MEDICINE);
    public static final PokemonItem REMEDY = PokemonItems.cobblemon("remedy", "potion", MEDICINE);
    public static final PokemonItem REVIVAL_HERB = PokemonItems.both("revival_herb", "totem_of_undying", MEDICINE);
    public static final PokemonItem REVIVE = PokemonItems.both("revive", "totem_of_undying", MEDICINE);
    public static final PokemonItem ROSERADE_TEA = PokemonItems.pixelmon("roserade_tea", "potion", MEDICINE);
    public static final PokemonItem SACRED_ASH = PokemonItems.pixelmon("sacredash", "totem_of_undying", MEDICINE);

    /**
     * The Shalour Sable. Cobblemon has a model and a name for it, but no item.
     */
    public static final PokemonItem SHALOUR_SABLE = PokemonItems.pixelmon("shalour_sable", "milk_bucket", MEDICINE);

    public static final PokemonItem SKITTY_SMOOTHIE = PokemonItems.pixelmon("skitty_smoothie", "potion", MEDICINE);
    public static final PokemonItem SMOKED_TAIL_CURRY = PokemonItems.cobblemon("smoked_tail_curry", "milk_bucket", MEDICINE);
    public static final PokemonItem SODA_POP = PokemonItems.pixelmon("soda_pop", "potion", MEDICINE);
    public static final PokemonItem SUPERB_REMEDY = PokemonItems.cobblemon("superb_remedy", "potion", MEDICINE);
    public static final PokemonItem SUPER_POTION = PokemonItems.both("super_potion", "potion", MEDICINE);

    /**
     * The Sweet Heart. It restores HP in Pixelmon. In Cobblemon it is a treat that does not heal.
     */
    public static final PokemonItem SWEET_HEART = PokemonItems.both("sweet_heart", "potion", MEDICINE);

    public static final PokemonItem TAPU_COCOA = PokemonItems.pixelmon("tapu_cocoa", "potion", MEDICINE);

    public static final PokemonItem ABILITY_CAPSULE = PokemonItems.both("ability_capsule", "paper");
    public static final PokemonItem ABILITY_PATCH = PokemonItems.both("ability_patch", "paper");
    public static final PokemonItem CALCIUM = PokemonItems.both("calcium", "experience_bottle");
    public static final PokemonItem CARBOS = PokemonItems.both("carbos", "experience_bottle");
    public static final PokemonItem EXP_CANDY_L = PokemonItems.pair("l_exp_candy", "exp_candy_l", "sugar");
    public static final PokemonItem EXP_CANDY_M = PokemonItems.pair("m_exp_candy", "exp_candy_m", "sugar");
    public static final PokemonItem EXP_CANDY_S = PokemonItems.pair("s_exp_candy", "exp_candy_s", "sugar");
    public static final PokemonItem EXP_CANDY_XL = PokemonItems.pair("xl_exp_candy", "exp_candy_xl", "sugar");
    public static final PokemonItem EXP_CANDY_XS = PokemonItems.pair("xs_exp_candy", "exp_candy_xs", "sugar");
    public static final PokemonItem GOLD_BOTTLE_CAP = PokemonItems.pixelmon("gold_bottle_cap", "gold_nugget");
    public static final PokemonItem HP_UP = PokemonItems.both("hp_up", "experience_bottle");

    /**
     * The vitamin Iron, not an iron ingot.
     */
    public static final PokemonItem IRON = PokemonItems.both("iron", "experience_bottle");

    public static final PokemonItem PP_MAX = PokemonItems.both("pp_max", "experience_bottle");
    public static final PokemonItem PP_UP = PokemonItems.both("pp_up", "experience_bottle");
    public static final PokemonItem PROTEIN = PokemonItems.both("protein", "experience_bottle");
    public static final PokemonItem RARE_CANDY = PokemonItems.both("rare_candy", "sugar");
    public static final PokemonItem SILVER_BOTTLE_CAP = PokemonItems.pixelmon("silver_bottle_cap", "iron_nugget");
    public static final PokemonItem ZINC = PokemonItems.both("zinc", "experience_bottle");

    public static final PokemonItem DIRE_HIT = PokemonItems.both("dire_hit", "blaze_powder", BATTLE_ITEMS);
    public static final PokemonItem GUARD_SPEC = PokemonItems.both("guard_spec", "blaze_powder", BATTLE_ITEMS);
    public static final PokemonItem X_ACCURACY = PokemonItems.both("x_accuracy", "blaze_powder", BATTLE_ITEMS);
    public static final PokemonItem X_ATTACK = PokemonItems.both("x_attack", "blaze_powder", BATTLE_ITEMS);
    public static final PokemonItem X_DEFENSE = PokemonItems.pair("x_defense", "x_defence", "blaze_powder", BATTLE_ITEMS);
    public static final PokemonItem X_SPECIAL_ATTACK = PokemonItems.both("x_special_attack", "blaze_powder", BATTLE_ITEMS);
    public static final PokemonItem X_SPECIAL_DEFENSE = PokemonItems.pair("x_special_defense", "x_special_defence", "blaze_powder", BATTLE_ITEMS);
    public static final PokemonItem X_SPEED = PokemonItems.both("x_speed", "blaze_powder", BATTLE_ITEMS);

    public static final PokemonItem ADAMANT_MINT = PokemonItems.pair("mint_adamant", "adamant_mint", "fern");
    public static final PokemonItem BASHFUL_MINT = PokemonItems.pixelmon("mint_bashful", "fern");
    public static final PokemonItem BOLD_MINT = PokemonItems.pair("mint_bold", "bold_mint", "fern");
    public static final PokemonItem BRAVE_MINT = PokemonItems.pair("mint_brave", "brave_mint", "fern");
    public static final PokemonItem CALM_MINT = PokemonItems.pair("mint_calm", "calm_mint", "fern");
    public static final PokemonItem CAREFUL_MINT = PokemonItems.pair("mint_careful", "careful_mint", "fern");
    public static final PokemonItem DOCILE_MINT = PokemonItems.pixelmon("mint_docile", "fern");
    public static final PokemonItem GENTLE_MINT = PokemonItems.pair("mint_gentle", "gentle_mint", "fern");
    public static final PokemonItem HARDY_MINT = PokemonItems.pixelmon("mint_hardy", "fern");
    public static final PokemonItem HASTY_MINT = PokemonItems.pair("mint_hasty", "hasty_mint", "fern");
    public static final PokemonItem IMPISH_MINT = PokemonItems.pair("mint_impish", "impish_mint", "fern");
    public static final PokemonItem JOLLY_MINT = PokemonItems.pair("mint_jolly", "jolly_mint", "fern");
    public static final PokemonItem LAX_MINT = PokemonItems.pair("mint_lax", "lax_mint", "fern");
    public static final PokemonItem LONELY_MINT = PokemonItems.pair("mint_lonely", "lonely_mint", "fern");
    public static final PokemonItem MILD_MINT = PokemonItems.pair("mint_mild", "mild_mint", "fern");
    public static final PokemonItem MODEST_MINT = PokemonItems.pair("mint_modest", "modest_mint", "fern");
    public static final PokemonItem NAIVE_MINT = PokemonItems.pair("mint_naive", "naive_mint", "fern");
    public static final PokemonItem NAUGHTY_MINT = PokemonItems.pair("mint_naughty", "naughty_mint", "fern");
    public static final PokemonItem QUIET_MINT = PokemonItems.pair("mint_quiet", "quiet_mint", "fern");
    public static final PokemonItem QUIRKY_MINT = PokemonItems.pixelmon("mint_quirky", "fern");
    public static final PokemonItem RASH_MINT = PokemonItems.pair("mint_rash", "rash_mint", "fern");
    public static final PokemonItem RELAXED_MINT = PokemonItems.pair("mint_relaxed", "relaxed_mint", "fern");
    public static final PokemonItem SASSY_MINT = PokemonItems.pair("mint_sassy", "sassy_mint", "fern");
    public static final PokemonItem SERIOUS_MINT = PokemonItems.pair("mint_serious", "serious_mint", "fern");
    public static final PokemonItem TIMID_MINT = PokemonItems.pair("mint_timid", "timid_mint", "fern");

    public static final PokemonItem ABILITY_SHIELD = PokemonItems.both("ability_shield", "paper");
    public static final PokemonItem ABSORB_BULB = PokemonItems.both("absorb_bulb", "paper");
    public static final PokemonItem ADAMANT_ORB = PokemonItems.pixelmon("adamant_orb", "paper");
    public static final PokemonItem ADRENALINE_ORB = PokemonItems.pixelmon("adrenaline_orb", "paper");
    public static final PokemonItem AIR_BALLOON = PokemonItems.both("air_balloon", "paper");
    public static final PokemonItem AMULET_COIN = PokemonItems.pixelmon("amulet_coin", "gold_nugget");
    public static final PokemonItem ASSAULT_VEST = PokemonItems.both("assault_vest", "leather_chestplate");
    public static final PokemonItem BIG_ROOT = PokemonItems.pixelmon("big_root", "hanging_roots");
    public static final PokemonItem BINDING_BAND = PokemonItems.both("binding_band", "paper");
    public static final PokemonItem BLACK_SLUDGE = PokemonItems.both("black_sludge", "slime_ball");
    public static final PokemonItem BLUNDER_POLICY = PokemonItems.both("blunder_policy", "paper");
    public static final PokemonItem BOOSTER_ENERGY = PokemonItems.pixelmon("booster_energy", "paper");
    public static final PokemonItem BRIGHT_POWDER = PokemonItems.both("bright_powder", "glowstone_dust");
    public static final PokemonItem CELL_BATTERY = PokemonItems.both("cell_battery", "paper");
    public static final PokemonItem CHOICE_BAND = PokemonItems.both("choice_band", "paper");
    public static final PokemonItem CHOICE_SCARF = PokemonItems.both("choice_scarf", "paper");
    public static final PokemonItem CHOICE_SPECS = PokemonItems.both("choice_specs", "paper");
    public static final PokemonItem CLEANSE_TAG = PokemonItems.both("cleanse_tag", "paper");
    public static final PokemonItem CLEAR_AMULET = PokemonItems.both("clear_amulet", "paper");
    public static final PokemonItem COVERT_CLOAK = PokemonItems.both("covert_cloak", "paper");
    public static final PokemonItem DAMP_ROCK = PokemonItems.both("damp_rock", "mossy_cobblestone");
    public static final PokemonItem DESTINY_KNOT = PokemonItems.both("destiny_knot", "string");
    public static final PokemonItem EJECT_BUTTON = PokemonItems.both("eject_button", "red_dye");
    public static final PokemonItem EJECT_PACK = PokemonItems.both("eject_pack", "paper");
    public static final PokemonItem ELECTRIC_SEED = PokemonItems.both("electric_seed", "wheat_seeds");
    public static final PokemonItem EVIOLITE = PokemonItems.both("eviolite", "amethyst_shard");
    public static final PokemonItem EXPERT_BELT = PokemonItems.both("expert_belt", "paper");
    public static final PokemonItem EXP_SHARE = PokemonItems.both("exp_share", "paper");
    public static final PokemonItem FLAME_ORB = PokemonItems.both("flame_orb", "fire_charge");
    public static final PokemonItem FLOAT_STONE = PokemonItems.both("float_stone", "paper");
    public static final PokemonItem FOCUS_BAND = PokemonItems.both("focus_band", "paper");
    public static final PokemonItem FOCUS_SASH = PokemonItems.both("focus_sash", "paper");
    public static final PokemonItem GRASSY_SEED = PokemonItems.both("grassy_seed", "wheat_seeds");
    public static final PokemonItem GRIP_CLAW = PokemonItems.both("grip_claw", "paper");
    public static final PokemonItem GRISEOUS_ORB = PokemonItems.pixelmon("griseous_orb", "paper");
    public static final PokemonItem HEAT_ROCK = PokemonItems.both("heat_rock", "magma_block");
    public static final PokemonItem HEAVY_DUTY_BOOTS = PokemonItems.both("heavy_duty_boots", "iron_boots");
    public static final PokemonItem ICY_ROCK = PokemonItems.both("icy_rock", "packed_ice");
    public static final PokemonItem IRON_BALL = PokemonItems.both("iron_ball", "heavy_core");
    public static final PokemonItem LAGGING_TAIL = PokemonItems.both("lagging_tail", "paper");

    /**
     * The Leek, which Farfetch'd holds. Cobblemon names it the Medicinal Leek.
     */
    public static final PokemonItem LEEK = PokemonItems.pair("leek", "medicinal_leek", "stick");

    public static final PokemonItem LEFTOVERS = PokemonItems.both("leftovers", "apple");
    public static final PokemonItem LIFE_ORB = PokemonItems.both("life_orb", "paper");
    public static final PokemonItem LIGHT_CLAY = PokemonItems.both("light_clay", "clay_ball");
    public static final PokemonItem LOADED_DICE = PokemonItems.both("loaded_dice", "paper");
    public static final PokemonItem LUCKY_EGG = PokemonItems.both("lucky_egg", "egg");
    public static final PokemonItem LUMINOUS_MOSS = PokemonItems.both("luminous_moss", "glow_lichen");
    public static final PokemonItem LUSTROUS_ORB = PokemonItems.pixelmon("lustrous_orb", "paper");
    public static final PokemonItem MACHO_BRACE = PokemonItems.pixelmon("macho_brace", "paper");
    public static final PokemonItem MENTAL_HERB = PokemonItems.both("mental_herb", "short_grass");

    /**
     * The held item Metronome.
     */
    public static final PokemonItem METRONOME = PokemonItems.both("metronome", "paper");

    public static final PokemonItem MIRROR_HERB = PokemonItems.both("mirror_herb", "short_grass");
    public static final PokemonItem MISTY_SEED = PokemonItems.both("misty_seed", "wheat_seeds");
    public static final PokemonItem MUSCLE_BAND = PokemonItems.both("muscle_band", "paper");
    public static final PokemonItem POWER_ANKLET = PokemonItems.both("power_anklet", "paper");
    public static final PokemonItem POWER_BAND = PokemonItems.both("power_band", "paper");
    public static final PokemonItem POWER_BELT = PokemonItems.both("power_belt", "paper");
    public static final PokemonItem POWER_BRACER = PokemonItems.both("power_bracer", "paper");
    public static final PokemonItem POWER_HERB = PokemonItems.both("power_herb", "short_grass");
    public static final PokemonItem POWER_LENS = PokemonItems.both("power_lens", "paper");
    public static final PokemonItem POWER_WEIGHT = PokemonItems.both("power_weight", "paper");
    public static final PokemonItem PROTECTIVE_PADS = PokemonItems.both("protective_pads", "paper");
    public static final PokemonItem PSYCHIC_SEED = PokemonItems.both("psychic_seed", "wheat_seeds");
    public static final PokemonItem PUNCHING_GLOVE = PokemonItems.both("punching_glove", "paper");
    public static final PokemonItem QUICK_CLAW = PokemonItems.both("quick_claw", "paper");
    public static final PokemonItem RED_CARD = PokemonItems.both("red_card", "paper");
    public static final PokemonItem RING_TARGET = PokemonItems.both("ring_target", "target");
    public static final PokemonItem ROCKY_HELMET = PokemonItems.both("rocky_helmet", "iron_helmet");
    public static final PokemonItem ROOM_SERVICE = PokemonItems.both("room_service", "paper");
    public static final PokemonItem SAFETY_GOGGLES = PokemonItems.both("safety_goggles", "paper");
    public static final PokemonItem SCOPE_LENS = PokemonItems.both("scope_lens", "spyglass");
    public static final PokemonItem SHED_SHELL = PokemonItems.both("shed_shell", "nautilus_shell");
    public static final PokemonItem SHELL_BELL = PokemonItems.both("shell_bell", "bell");
    public static final PokemonItem SMOKE_BALL = PokemonItems.both("smoke_ball", "paper");
    public static final PokemonItem SMOOTH_ROCK = PokemonItems.both("smooth_rock", "smooth_stone");
    public static final PokemonItem SOOTHE_BELL = PokemonItems.both("soothe_bell", "bell");
    public static final PokemonItem SOUL_DEW = PokemonItems.pixelmon("soul_dew", "paper");
    public static final PokemonItem STICKY_BARB = PokemonItems.both("sticky_barb", "paper");
    public static final PokemonItem TERRAIN_EXTENDER = PokemonItems.both("terrain_extender", "paper");
    public static final PokemonItem THROAT_SPRAY = PokemonItems.both("throat_spray", "paper");
    public static final PokemonItem TOXIC_ORB = PokemonItems.both("toxic_orb", "paper");
    public static final PokemonItem UTILITY_UMBRELLA = PokemonItems.both("utility_umbrella", "paper");
    public static final PokemonItem WEAKNESS_POLICY = PokemonItems.both("weakness_policy", "paper");
    public static final PokemonItem WHITE_HERB = PokemonItems.both("white_herb", "short_grass");
    public static final PokemonItem WIDE_LENS = PokemonItems.both("wide_lens", "spyglass");
    public static final PokemonItem WISE_GLASSES = PokemonItems.both("wise_glasses", "paper");
    public static final PokemonItem ZOOM_LENS = PokemonItems.both("zoom_lens", "spyglass");

    public static final PokemonItem BLACK_BELT = PokemonItems.both("black_belt", "paper");
    public static final PokemonItem BLACK_GLASSES = PokemonItems.both("black_glasses", "paper");

    /**
     * The held item Charcoal. Cobblemon names it the Charcoal Stick.
     */
    public static final PokemonItem CHARCOAL = PokemonItems.pair("charcoal", "charcoal_stick", "charcoal");

    public static final PokemonItem DRAGON_FANG = PokemonItems.both("dragon_fang", "paper");
    public static final PokemonItem FAIRY_FEATHER = PokemonItems.both("fairy_feather", "feather");
    public static final PokemonItem HARD_STONE = PokemonItems.both("hard_stone", "cobblestone");
    public static final PokemonItem MAGNET = PokemonItems.both("magnet", "lodestone");
    public static final PokemonItem MIRACLE_SEED = PokemonItems.both("miracle_seed", "wheat_seeds");
    public static final PokemonItem MYSTIC_WATER = PokemonItems.both("mystic_water", "potion");
    public static final PokemonItem NEVER_MELT_ICE = PokemonItems.both("never_melt_ice", "ice");
    public static final PokemonItem POISON_BARB = PokemonItems.both("poison_barb", "paper");
    public static final PokemonItem SHARP_BEAK = PokemonItems.both("sharp_beak", "paper");
    public static final PokemonItem SILK_SCARF = PokemonItems.both("silk_scarf", "paper");
    public static final PokemonItem SILVER_POWDER = PokemonItems.both("silver_powder", "sugar");
    public static final PokemonItem SOFT_SAND = PokemonItems.both("soft_sand", "sand");
    public static final PokemonItem SPELL_TAG = PokemonItems.both("spell_tag", "paper");
    public static final PokemonItem TWISTED_SPOON = PokemonItems.both("twisted_spoon", "paper");

    public static final PokemonItem BUG_GEM = PokemonItems.both("bug_gem", "amethyst_shard", GEMS);
    public static final PokemonItem DARK_GEM = PokemonItems.both("dark_gem", "amethyst_shard", GEMS);
    public static final PokemonItem DRAGON_GEM = PokemonItems.both("dragon_gem", "amethyst_shard", GEMS);
    public static final PokemonItem ELECTRIC_GEM = PokemonItems.both("electric_gem", "amethyst_shard", GEMS);
    public static final PokemonItem FAIRY_GEM = PokemonItems.both("fairy_gem", "amethyst_shard", GEMS);
    public static final PokemonItem FIGHTING_GEM = PokemonItems.both("fighting_gem", "amethyst_shard", GEMS);
    public static final PokemonItem FIRE_GEM = PokemonItems.both("fire_gem", "amethyst_shard", GEMS);
    public static final PokemonItem FLYING_GEM = PokemonItems.both("flying_gem", "amethyst_shard", GEMS);
    public static final PokemonItem GHOST_GEM = PokemonItems.both("ghost_gem", "amethyst_shard", GEMS);
    public static final PokemonItem GRASS_GEM = PokemonItems.both("grass_gem", "amethyst_shard", GEMS);
    public static final PokemonItem GROUND_GEM = PokemonItems.both("ground_gem", "amethyst_shard", GEMS);
    public static final PokemonItem ICE_GEM = PokemonItems.both("ice_gem", "amethyst_shard", GEMS);
    public static final PokemonItem NORMAL_GEM = PokemonItems.both("normal_gem", "amethyst_shard", GEMS);
    public static final PokemonItem POISON_GEM = PokemonItems.both("poison_gem", "amethyst_shard", GEMS);
    public static final PokemonItem PSYCHIC_GEM = PokemonItems.both("psychic_gem", "amethyst_shard", GEMS);
    public static final PokemonItem ROCK_GEM = PokemonItems.both("rock_gem", "amethyst_shard", GEMS);
    public static final PokemonItem STEEL_GEM = PokemonItems.both("steel_gem", "amethyst_shard", GEMS);
    public static final PokemonItem WATER_GEM = PokemonItems.both("water_gem", "amethyst_shard", GEMS);

    public static final PokemonItem ALORAICHIUM_Z = PokemonItems.pixelmon("aloraichium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem BUGINIUM_Z = PokemonItems.pixelmon("buginium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem DARKINIUM_Z = PokemonItems.pixelmon("darkinium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem DECIDIUM_Z = PokemonItems.pixelmon("decidium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem DRAGONIUM_Z = PokemonItems.pixelmon("dragonium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem EEVIUM_Z = PokemonItems.pixelmon("eevium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem ELECTRIUM_Z = PokemonItems.pixelmon("electrium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem FAIRIUM_Z = PokemonItems.pixelmon("fairium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem FIGHTINIUM_Z = PokemonItems.pixelmon("fightinium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem FIRIUM_Z = PokemonItems.pixelmon("firium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem FLYINIUM_Z = PokemonItems.pixelmon("flyinium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem GHOSTIUM_Z = PokemonItems.pixelmon("ghostium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem GRASSIUM_Z = PokemonItems.pixelmon("grassium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem GROUNDIUM_Z = PokemonItems.pixelmon("groundium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem ICIUM_Z = PokemonItems.pixelmon("icium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem INCINIUM_Z = PokemonItems.pixelmon("incinium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem KOMMONIUM_Z = PokemonItems.pixelmon("kommonium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem LUNALIUM_Z = PokemonItems.pixelmon("lunalium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem LYCANIUM_Z = PokemonItems.pixelmon("lycanium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem MARSHADIUM_Z = PokemonItems.pixelmon("marshadium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem MEWNIUM_Z = PokemonItems.pixelmon("mewnium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem MIMIKIUM_Z = PokemonItems.pixelmon("mimikium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem NORMALIUM_Z = PokemonItems.pixelmon("normalium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem PIKANIUM_Z = PokemonItems.pixelmon("pikanium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem PIKASHUNIUM_Z = PokemonItems.pixelmon("pikashunium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem POISONIUM_Z = PokemonItems.pixelmon("poisonium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem PRIMARIUM_Z = PokemonItems.pixelmon("primarium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem PSYCHIUM_Z = PokemonItems.pixelmon("psychium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem ROCKIUM_Z = PokemonItems.pixelmon("rockium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem SNORLIUM_Z = PokemonItems.pixelmon("snorlium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem SOLGANIUM_Z = PokemonItems.pixelmon("solganium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem STEELIUM_Z = PokemonItems.pixelmon("steelium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem TAPUNIUM_Z = PokemonItems.pixelmon("tapunium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem ULTRANECROZIUM_Z = PokemonItems.pixelmon("ultranecrozium_z", "amethyst_shard", Z_CRYSTALS);
    public static final PokemonItem WATERIUM_Z = PokemonItems.pixelmon("waterium_z", "amethyst_shard", Z_CRYSTALS);

    public static final PokemonItem AGUAV_BERRY = PokemonItems.both("aguav_berry", "sweet_berries", BERRIES);
    public static final PokemonItem APICOT_BERRY = PokemonItems.both("apicot_berry", "sweet_berries", BERRIES);
    public static final PokemonItem ASPEAR_BERRY = PokemonItems.both("aspear_berry", "sweet_berries", BERRIES);
    public static final PokemonItem BABIRI_BERRY = PokemonItems.both("babiri_berry", "sweet_berries", BERRIES);
    public static final PokemonItem CHARTI_BERRY = PokemonItems.both("charti_berry", "sweet_berries", BERRIES);
    public static final PokemonItem CHERI_BERRY = PokemonItems.both("cheri_berry", "sweet_berries", BERRIES);
    public static final PokemonItem CHESTO_BERRY = PokemonItems.both("chesto_berry", "sweet_berries", BERRIES);
    public static final PokemonItem CHILAN_BERRY = PokemonItems.both("chilan_berry", "sweet_berries", BERRIES);
    public static final PokemonItem CHOPLE_BERRY = PokemonItems.both("chople_berry", "sweet_berries", BERRIES);
    public static final PokemonItem COBA_BERRY = PokemonItems.both("coba_berry", "sweet_berries", BERRIES);
    public static final PokemonItem COLBUR_BERRY = PokemonItems.both("colbur_berry", "sweet_berries", BERRIES);
    public static final PokemonItem CUSTAP_BERRY = PokemonItems.both("custap_berry", "sweet_berries", BERRIES);
    public static final PokemonItem ENIGMA_BERRY = PokemonItems.both("enigma_berry", "sweet_berries", BERRIES);
    public static final PokemonItem FIGY_BERRY = PokemonItems.both("figy_berry", "sweet_berries", BERRIES);
    public static final PokemonItem GANLON_BERRY = PokemonItems.both("ganlon_berry", "sweet_berries", BERRIES);
    public static final PokemonItem HABAN_BERRY = PokemonItems.both("haban_berry", "sweet_berries", BERRIES);
    public static final PokemonItem IAPAPA_BERRY = PokemonItems.both("iapapa_berry", "sweet_berries", BERRIES);
    public static final PokemonItem JABOCA_BERRY = PokemonItems.both("jaboca_berry", "sweet_berries", BERRIES);
    public static final PokemonItem KASIB_BERRY = PokemonItems.both("kasib_berry", "sweet_berries", BERRIES);
    public static final PokemonItem KEBIA_BERRY = PokemonItems.both("kebia_berry", "sweet_berries", BERRIES);
    public static final PokemonItem KEE_BERRY = PokemonItems.both("kee_berry", "sweet_berries", BERRIES);
    public static final PokemonItem LANSAT_BERRY = PokemonItems.both("lansat_berry", "sweet_berries", BERRIES);
    public static final PokemonItem LEPPA_BERRY = PokemonItems.both("leppa_berry", "sweet_berries", BERRIES);
    public static final PokemonItem LIECHI_BERRY = PokemonItems.both("liechi_berry", "sweet_berries", BERRIES);
    public static final PokemonItem LUM_BERRY = PokemonItems.both("lum_berry", "sweet_berries", BERRIES);
    public static final PokemonItem MAGO_BERRY = PokemonItems.both("mago_berry", "sweet_berries", BERRIES);
    public static final PokemonItem MARANGA_BERRY = PokemonItems.both("maranga_berry", "sweet_berries", BERRIES);
    public static final PokemonItem MICLE_BERRY = PokemonItems.both("micle_berry", "sweet_berries", BERRIES);
    public static final PokemonItem OCCA_BERRY = PokemonItems.both("occa_berry", "sweet_berries", BERRIES);
    public static final PokemonItem ORAN_BERRY = PokemonItems.both("oran_berry", "sweet_berries", BERRIES);
    public static final PokemonItem PASSHO_BERRY = PokemonItems.both("passho_berry", "sweet_berries", BERRIES);
    public static final PokemonItem PAYAPA_BERRY = PokemonItems.both("payapa_berry", "sweet_berries", BERRIES);
    public static final PokemonItem PECHA_BERRY = PokemonItems.both("pecha_berry", "sweet_berries", BERRIES);
    public static final PokemonItem PERSIM_BERRY = PokemonItems.both("persim_berry", "sweet_berries", BERRIES);
    public static final PokemonItem PETAYA_BERRY = PokemonItems.both("petaya_berry", "sweet_berries", BERRIES);
    public static final PokemonItem RAWST_BERRY = PokemonItems.both("rawst_berry", "sweet_berries", BERRIES);
    public static final PokemonItem RINDO_BERRY = PokemonItems.both("rindo_berry", "sweet_berries", BERRIES);
    public static final PokemonItem ROSELI_BERRY = PokemonItems.both("roseli_berry", "sweet_berries", BERRIES);
    public static final PokemonItem ROWAP_BERRY = PokemonItems.both("rowap_berry", "sweet_berries", BERRIES);
    public static final PokemonItem SALAC_BERRY = PokemonItems.both("salac_berry", "sweet_berries", BERRIES);
    public static final PokemonItem SHUCA_BERRY = PokemonItems.both("shuca_berry", "sweet_berries", BERRIES);
    public static final PokemonItem SITRUS_BERRY = PokemonItems.both("sitrus_berry", "sweet_berries", BERRIES);
    public static final PokemonItem STARF_BERRY = PokemonItems.both("starf_berry", "sweet_berries", BERRIES);
    public static final PokemonItem TANGA_BERRY = PokemonItems.both("tanga_berry", "sweet_berries", BERRIES);
    public static final PokemonItem WACAN_BERRY = PokemonItems.both("wacan_berry", "sweet_berries", BERRIES);
    public static final PokemonItem WIKI_BERRY = PokemonItems.both("wiki_berry", "sweet_berries", BERRIES);
    public static final PokemonItem YACHE_BERRY = PokemonItems.both("yache_berry", "sweet_berries", BERRIES);

    /**
     * The Key Stone for Mega Evolution.
     */
    public static final PokemonItem KEY_STONE = PokemonItems.pixelmon("key_stone", "paper");

    /**
     * The Pokédex. Cobblemon has one in seven colors: this is the red one.
     */
    public static final PokemonItem POKEDEX = PokemonItems.pair("pokedex", "pokedex_red", "book");

    /**
     * The left arrow of the trade machine of Pixelmon, for menu buttons.
     */
    public static final PokemonItem TRADE_HOLDER_LEFT = PokemonItems.pixelmon("trade_holder_left", "spectral_arrow");

    /**
     * The right arrow of the trade machine of Pixelmon, for menu buttons.
     */
    public static final PokemonItem TRADE_HOLDER_RIGHT = PokemonItems.pixelmon("trade_holder_right", "spectral_arrow");

    public static final PokemonItem Z_RING = PokemonItems.pixelmon("z_ring", "paper");

    public static final PokemonItem AISU_BADGE = PokemonItems.pixelmon("aisu_badge", "gold_nugget", BADGES);
    public static final PokemonItem BAGU_BADGE = PokemonItems.pixelmon("bagu_badge", "gold_nugget", BADGES);
    public static final PokemonItem BALANCE_BADGE = PokemonItems.pixelmon("balance_badge", "gold_nugget", BADGES);
    public static final PokemonItem BASIC_BADGE = PokemonItems.pixelmon("basic_badge", "gold_nugget", BADGES);
    public static final PokemonItem BEACON_BADGE = PokemonItems.pixelmon("beacon_badge", "gold_nugget", BADGES);
    public static final PokemonItem BOLT_BADGE = PokemonItems.pixelmon("bolt_badge", "gold_nugget", BADGES);
    public static final PokemonItem BOULDER_BADGE = PokemonItems.pixelmon("boulder_badge", "gold_nugget", BADGES);
    public static final PokemonItem BUG_BADGE = PokemonItems.pixelmon("bug_badge", "gold_nugget", BADGES);
    public static final PokemonItem CASCADE_BADGE = PokemonItems.pixelmon("cascade_badge", "gold_nugget", BADGES);
    public static final PokemonItem CLIFF_BADGE = PokemonItems.pixelmon("cliff_badge", "gold_nugget", BADGES);
    public static final PokemonItem COAL_BADGE = PokemonItems.pixelmon("coal_badge", "gold_nugget", BADGES);
    public static final PokemonItem COBBLE_BADGE = PokemonItems.pixelmon("cobble_badge", "gold_nugget", BADGES);
    public static final PokemonItem CORALEYE_BADGE = PokemonItems.pixelmon("coraleye_badge", "gold_nugget", BADGES);
    public static final PokemonItem DARK_BADGE = PokemonItems.pixelmon("dark_badge", "gold_nugget", BADGES);
    public static final PokemonItem DENDO_BADGE = PokemonItems.pixelmon("dendo_badge", "gold_nugget", BADGES);
    public static final PokemonItem DOKU_BADGE = PokemonItems.pixelmon("doku_badge", "gold_nugget", BADGES);
    public static final PokemonItem DORAGON_BADGE = PokemonItems.pixelmon("doragon_badge", "gold_nugget", BADGES);
    public static final PokemonItem DRAGON_BADGE = PokemonItems.pixelmon("dragon_badge", "gold_nugget", BADGES);
    public static final PokemonItem DYNAMO_BADGE = PokemonItems.pixelmon("dynamo_badge", "gold_nugget", BADGES);
    public static final PokemonItem EARTH_BADGE = PokemonItems.pixelmon("earth_badge", "gold_nugget", BADGES);
    public static final PokemonItem FAIRY_BADGE = PokemonItems.pixelmon("fairy_badge", "gold_nugget", BADGES);
    public static final PokemonItem FAIRY_BADGE_GALAR = PokemonItems.pixelmon("fairy_badge_galar", "gold_nugget", BADGES);
    public static final PokemonItem FEATHER_BADGE = PokemonItems.pixelmon("feather_badge", "gold_nugget", BADGES);
    public static final PokemonItem FEN_BADGE = PokemonItems.pixelmon("fen_badge", "gold_nugget", BADGES);
    public static final PokemonItem FIGHT_BADGE = PokemonItems.pixelmon("fight_badge", "gold_nugget", BADGES);
    public static final PokemonItem FIRE_BADGE = PokemonItems.pixelmon("fire_badge", "gold_nugget", BADGES);
    public static final PokemonItem FOG_BADGE = PokemonItems.pixelmon("fog_badge", "gold_nugget", BADGES);
    public static final PokemonItem FOREST_BADGE = PokemonItems.pixelmon("forest_badge", "gold_nugget", BADGES);
    public static final PokemonItem FREEZE_BADGE = PokemonItems.pixelmon("freeze_badge", "gold_nugget", BADGES);
    public static final PokemonItem GALACTIC_BADGE = PokemonItems.pixelmon("galactic_badge", "gold_nugget", BADGES);
    public static final PokemonItem GHOST_BADGE = PokemonItems.pixelmon("ghost_badge", "gold_nugget", BADGES);
    public static final PokemonItem GLACIER_BADGE = PokemonItems.pixelmon("glacier_badge", "gold_nugget", BADGES);
    public static final PokemonItem GOSUTO_BADGE = PokemonItems.pixelmon("gosuto_badge", "gold_nugget", BADGES);
    public static final PokemonItem GRASS_BADGE = PokemonItems.pixelmon("grass_badge", "gold_nugget", BADGES);
    public static final PokemonItem HEAT_BADGE = PokemonItems.pixelmon("heat_badge", "gold_nugget", BADGES);
    public static final PokemonItem HIVE_BADGE = PokemonItems.pixelmon("hive_badge", "gold_nugget", BADGES);
    public static final PokemonItem ICEBERG_BADGE = PokemonItems.pixelmon("iceberg_badge", "gold_nugget", BADGES);
    public static final PokemonItem ICE_BADGE = PokemonItems.pixelmon("ice_badge", "gold_nugget", BADGES);
    public static final PokemonItem ICICLE_BADGE = PokemonItems.pixelmon("icicle_badge", "gold_nugget", BADGES);
    public static final PokemonItem INSECT_BADGE = PokemonItems.pixelmon("insect_badge", "gold_nugget", BADGES);
    public static final PokemonItem IWA_BADGE = PokemonItems.pixelmon("iwa_badge", "gold_nugget", BADGES);
    public static final PokemonItem JADESTAR_BADGE = PokemonItems.pixelmon("jadestar_badge", "gold_nugget", BADGES);
    public static final PokemonItem JET_BADGE = PokemonItems.pixelmon("jet_badge", "gold_nugget", BADGES);
    public static final PokemonItem JIMEN_BADGE = PokemonItems.pixelmon("jimen_badge", "gold_nugget", BADGES);
    public static final PokemonItem KASAI_BADGE = PokemonItems.pixelmon("kasai_badge", "gold_nugget", BADGES);
    public static final PokemonItem KNUCKLE_BADGE = PokemonItems.pixelmon("knuckle_badge", "gold_nugget", BADGES);
    public static final PokemonItem KURAI_BADGE = PokemonItems.pixelmon("kurai_badge", "gold_nugget", BADGES);
    public static final PokemonItem KUSA_BADGE = PokemonItems.pixelmon("kusa_badge", "gold_nugget", BADGES);
    public static final PokemonItem LEGEND_BADGE = PokemonItems.pixelmon("legend_badge", "gold_nugget", BADGES);
    public static final PokemonItem MARSH_BADGE = PokemonItems.pixelmon("marsh_badge", "gold_nugget", BADGES);
    public static final PokemonItem MIND_BADGE = PokemonItems.pixelmon("mind_badge", "gold_nugget", BADGES);
    public static final PokemonItem MINERAL_BADGE = PokemonItems.pixelmon("mineral_badge", "gold_nugget", BADGES);
    public static final PokemonItem MINE_BADGE = PokemonItems.pixelmon("mine_badge", "gold_nugget", BADGES);
    public static final PokemonItem MIZU_BADGE = PokemonItems.pixelmon("mizu_badge", "gold_nugget", BADGES);
    public static final PokemonItem NOMARU_BADGE = PokemonItems.pixelmon("nomaru_badge", "gold_nugget", BADGES);
    public static final PokemonItem PLAIN_BADGE = PokemonItems.pixelmon("plain_badge", "gold_nugget", BADGES);
    public static final PokemonItem PLANT_BADGE = PokemonItems.pixelmon("plant_badge", "gold_nugget", BADGES);
    public static final PokemonItem PLASMA_BADGE = PokemonItems.pixelmon("plasma_badge", "gold_nugget", BADGES);
    public static final PokemonItem PSYCHIC_BADGE = PokemonItems.pixelmon("psychic_badge", "gold_nugget", BADGES);
    public static final PokemonItem QUAKE_BADGE = PokemonItems.pixelmon("quake_badge", "gold_nugget", BADGES);
    public static final PokemonItem RAINBOW_BADGE = PokemonItems.pixelmon("rainbow_badge", "gold_nugget", BADGES);
    public static final PokemonItem RAIN_BADGE = PokemonItems.pixelmon("rain_badge", "gold_nugget", BADGES);
    public static final PokemonItem RELIC_BADGE = PokemonItems.pixelmon("relic_badge", "gold_nugget", BADGES);
    public static final PokemonItem RISING_BADGE = PokemonItems.pixelmon("rising_badge", "gold_nugget", BADGES);
    public static final PokemonItem ROCK_BADGE = PokemonItems.pixelmon("rock_badge", "gold_nugget", BADGES);
    public static final PokemonItem RUMBLE_BADGE = PokemonItems.pixelmon("rumble_badge", "gold_nugget", BADGES);
    public static final PokemonItem SEARUBY_BADGE = PokemonItems.pixelmon("searuby_badge", "gold_nugget", BADGES);
    public static final PokemonItem SEISHIN_BADGE = PokemonItems.pixelmon("seishin_badge", "gold_nugget", BADGES);
    public static final PokemonItem SENTO_BADGE = PokemonItems.pixelmon("sento_badge", "gold_nugget", BADGES);
    public static final PokemonItem SOUL_BADGE = PokemonItems.pixelmon("soul_badge", "gold_nugget", BADGES);
    public static final PokemonItem SPIKESHELL_BADGE = PokemonItems.pixelmon("spikeshell_badge", "gold_nugget", BADGES);
    public static final PokemonItem STONE_BADGE = PokemonItems.pixelmon("stone_badge", "gold_nugget", BADGES);
    public static final PokemonItem STORM_BADGE = PokemonItems.pixelmon("storm_badge", "gold_nugget", BADGES);
    public static final PokemonItem SUCHIRU_BADGE = PokemonItems.pixelmon("suchiru_badge", "gold_nugget", BADGES);
    public static final PokemonItem THUNDER_BADGE = PokemonItems.pixelmon("thunder_badge", "gold_nugget", BADGES);
    public static final PokemonItem TOBU_BADGE = PokemonItems.pixelmon("tobu_badge", "gold_nugget", BADGES);
    public static final PokemonItem TOXIC_BADGE = PokemonItems.pixelmon("toxic_badge", "gold_nugget", BADGES);
    public static final PokemonItem TRIO_BADGE = PokemonItems.pixelmon("trio_badge", "gold_nugget", BADGES);
    public static final PokemonItem VOLCANO_BADGE = PokemonItems.pixelmon("volcano_badge", "gold_nugget", BADGES);
    public static final PokemonItem VOLTAGE_BADGE = PokemonItems.pixelmon("voltage_badge", "gold_nugget", BADGES);
    public static final PokemonItem WATER_BADGE = PokemonItems.pixelmon("water_badge", "gold_nugget", BADGES);
    public static final PokemonItem WAVE_BADGE = PokemonItems.pixelmon("wave_badge", "gold_nugget", BADGES);
    public static final PokemonItem YOSEI_BADGE = PokemonItems.pixelmon("yosei_badge", "gold_nugget", BADGES);
    public static final PokemonItem ZEPHYR_BADGE = PokemonItems.pixelmon("zephyr_badge", "gold_nugget", BADGES);

    /**
     * Prevents instantiation.
     */
    private PokemonItems() {
        ExceptionUtils.throwCannotInstantiateClassException();
    }

    /**
     * Gets every item of this class, in the order of the source.
     *
     * @return the items, unmodifiable
     */
    public static List<PokemonItem> all() {
        return Collections.unmodifiableList(ALL);
    }

    /**
     * Gets every Poké Ball, in the order of the source.
     *
     * @return the Poké Balls, unmodifiable
     */
    public static List<PokemonItem> pokeBalls() {
        return Collections.unmodifiableList(POKE_BALLS);
    }

    /**
     * Gets every medicine, in the order of the source. A medicine is an item that restores HP or PP, heals a status
     * condition or revives a fainted Pokémon in Pixelmon or in Cobblemon, when a player uses it or a Pokémon holds it.
     * Berries are not medicine here: use {@link #berries()} for them.
     *
     * @return the medicine, unmodifiable
     */
    public static List<PokemonItem> medicine() {
        return Collections.unmodifiableList(MEDICINE);
    }

    /**
     * Gets every battle item (the X items, Dire Hit and Guard Spec), in the order of the source.
     *
     * @return the battle items, unmodifiable
     */
    public static List<PokemonItem> battleItems() {
        return Collections.unmodifiableList(BATTLE_ITEMS);
    }

    /**
     * Gets the gem of each type, in the order of the source.
     *
     * @return the gems, unmodifiable
     */
    public static List<PokemonItem> gems() {
        return Collections.unmodifiableList(GEMS);
    }

    /**
     * Gets every Z crystal, in the order of the source. Only Pixelmon has Z crystals.
     *
     * @return the Z crystals, unmodifiable
     */
    public static List<PokemonItem> zCrystals() {
        return Collections.unmodifiableList(Z_CRYSTALS);
    }

    /**
     * Gets every berry, in the order of the source.
     *
     * @return the berries, unmodifiable
     */
    public static List<PokemonItem> berries() {
        return Collections.unmodifiableList(BERRIES);
    }

    /**
     * Gets every gym badge, in the order of the source. Only Pixelmon has gym badges.
     *
     * @return the badges, unmodifiable
     */
    public static List<PokemonItem> badges() {
        return Collections.unmodifiableList(BADGES);
    }

    /**
     * Checks if Pixelmon is installed.
     *
     * @return {@code true} if Pixelmon is installed
     */
    public static boolean isPixelmon() {
        return Mods.isPresent(Mods.PIXELMON.modId());
    }

    /**
     * Checks if Cobblemon is the installed Pokémon mod.
     *
     * @return {@code true} if Cobblemon is installed and Pixelmon is not
     */
    public static boolean isCobblemon() {
        return !PokemonItems.isPixelmon() && Mods.isPresent(Mods.COBBLEMON.modId());
    }

    /**
     * Gets the namespace of the installed Pokémon mod, for an ID that an admin types without one.
     *
     * @return the namespace of the installed Pokémon mod, or {@code minecraft} when there is none
     */
    public static String namespace() {
        if (PokemonItems.isPixelmon()) {
            return Mods.PIXELMON.modId();
        }
        return PokemonItems.isCobblemon() ? Mods.COBBLEMON.modId() : "minecraft";
    }

    /**
     * Creates an item that both mods have under the same path.
     *
     * @param path the path of the item in both mods
     * @param fallback the path of the vanilla item
     * @return the item
     */
    private static PokemonItem both(String path, String fallback) {
        return PokemonItems.pair(path, path, fallback);
    }

    /**
     * Creates an item that both mods have under the same path, and adds it to a group.
     *
     * @param path the path of the item in both mods
     * @param fallback the path of the vanilla item
     * @param group the list of the group
     * @return the item
     */
    private static PokemonItem both(String path, String fallback, List<PokemonItem> group) {
        return PokemonItems.addTo(group, PokemonItems.both(path, fallback));
    }

    /**
     * Creates an item that the mods have under different paths.
     *
     * @param pixelmon the path of the item in Pixelmon
     * @param cobblemon the path of the item in Cobblemon
     * @param fallback the path of the vanilla item
     * @return the item
     */
    private static PokemonItem pair(String pixelmon, String cobblemon, String fallback) {
        return PokemonItems.add(PokemonItem.of(Mods.PIXELMON.modId() + ":" + pixelmon, Mods.COBBLEMON.modId() + ":" + cobblemon, "minecraft:" + fallback));
    }

    /**
     * Creates an item that the mods have under different paths, and adds it to a group.
     *
     * @param pixelmon the path of the item in Pixelmon
     * @param cobblemon the path of the item in Cobblemon
     * @param fallback the path of the vanilla item
     * @param group the list of the group
     * @return the item
     */
    private static PokemonItem pair(String pixelmon, String cobblemon, String fallback, List<PokemonItem> group) {
        return PokemonItems.addTo(group, PokemonItems.pair(pixelmon, cobblemon, fallback));
    }

    /**
     * Creates an item that only Pixelmon has.
     *
     * @param path the path of the item in Pixelmon
     * @param fallback the path of the vanilla item
     * @return the item
     */
    private static PokemonItem pixelmon(String path, String fallback) {
        return PokemonItems.add(PokemonItem.of(Mods.PIXELMON.modId() + ":" + path, null, "minecraft:" + fallback));
    }

    /**
     * Creates an item that only Pixelmon has, and adds it to a group.
     *
     * @param path the path of the item in Pixelmon
     * @param fallback the path of the vanilla item
     * @param group the list of the group
     * @return the item
     */
    private static PokemonItem pixelmon(String path, String fallback, List<PokemonItem> group) {
        return PokemonItems.addTo(group, PokemonItems.pixelmon(path, fallback));
    }

    /**
     * Creates an item that only Cobblemon has.
     *
     * @param path the path of the item in Cobblemon
     * @param fallback the path of the vanilla item
     * @return the item
     */
    private static PokemonItem cobblemon(String path, String fallback) {
        return PokemonItems.add(PokemonItem.of(null, Mods.COBBLEMON.modId() + ":" + path, "minecraft:" + fallback));
    }

    /**
     * Creates an item that only Cobblemon has, and adds it to a group.
     *
     * @param path the path of the item in Cobblemon
     * @param fallback the path of the vanilla item
     * @param group the list of the group
     * @return the item
     */
    private static PokemonItem cobblemon(String path, String fallback, List<PokemonItem> group) {
        return PokemonItems.addTo(group, PokemonItems.cobblemon(path, fallback));
    }

    /**
     * Adds an item to the list of {@link #all()}.
     *
     * @param item the item
     * @return the item
     */
    private static PokemonItem add(PokemonItem item) {
        ALL.add(item);
        return item;
    }

    /**
     * Adds an item to the list of a group.
     *
     * @param group the list of the group
     * @param item the item
     * @return the item
     */
    private static PokemonItem addTo(List<PokemonItem> group, PokemonItem item) {
        group.add(item);
        return item;
    }
}
