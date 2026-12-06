package de.waterdu.atlantis.util.java.collection;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import de.waterdu.atlantis.util.java.interfaces.Weighted;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * Tests {@link WeightedSet} and its type adapter.
 */
class WeightedSetTest {

    private Locale previous;

    /**
     * Saves the default locale and sets it to {@link Locale#ROOT}, so that number formats do not change between
     * systems.
     */
    @BeforeEach
    void useRootLocale() {
        this.previous = Locale.getDefault();
        Locale.setDefault(Locale.ROOT);
    }

    /**
     * Sets the default locale back to the one that {@link #useRootLocale()} saved.
     */
    @AfterEach
    void restoreLocale() {
        Locale.setDefault(this.previous);
    }

    /**
     * Holds a name and its own weight.
     *
     * @param name the name of the item
     * @param weight the weight of the item
     */
    record Item(String name, double weight) implements Weighted {}

    /**
     * Checks that an empty set is empty and that {@link WeightedSet#get} returns {@code null}.
     */
    @Test
    void emptySetReturnsNull() {
        var set = WeightedSet.<String>newWeightedSet();

        assertThat(set.isEmpty()).isTrue();
        assertThat(set.isEffectivelyEmpty()).isTrue();
        assertThat(set.get(new Random(1))).isNull();
    }

    /**
     * Checks that {@link WeightedSet#add} does not add a duplicate element or an element with a weight of zero or
     * less.
     */
    @Test
    void addRejectsDuplicatesAndNonPositiveWeights() {
        var set = new WeightedSet<String>();

        assertThat(set.add(2, "a")).isTrue();
        assertThat(set.add(3, "a")).isFalse();
        assertThat(set.add(0, "b")).isFalse();
        assertThat(set.add(-1, "c")).isFalse();
        assertThat(set).hasSize(1);
        assertThat(set.weight()).isEqualTo(2);
    }

    /**
     * Checks that {@link WeightedSet#contains} and {@link WeightedSet#containsAll} find only added elements.
     */
    @Test
    void containsAndContainsAll() {
        var set = new WeightedSet<String>();
        set.add("a");
        set.add("b");

        assertThat(set.contains("a")).isTrue();
        assertThat(set.contains("z")).isFalse();
        assertThat(set.containsAll(List.of("a", "b"))).isTrue();
        assertThat(set.containsAll(List.of("a", "z"))).isFalse();
    }

    /**
     * Checks that plain elements get the default element weight, that {@link Weighted} elements use their own
     * weight, and that a missing element has a weight of zero.
     */
    @Test
    void defaultAndWeightedElementWeights() {
        var set = new WeightedSet<Object>();
        set.setDefaultElementWeight(4);
        set.add("plain");
        set.add(new Item("heavy", 6));

        assertThat(set.getWeight("plain")).isEqualTo(4);
        assertThat(set.getWeight(new Item("heavy", 6))).isEqualTo(6);
        assertThat(set.getWeight("missing")).isZero();
        assertThat(set.getChance("plain")).isEqualTo(0.4);
    }

    /**
     * Checks that {@link WeightedSet#getAndDo} selects each element about as often as its weight predicts.
     */
    @Test
    void selectionFollowsTheWeights() {
        var set = new WeightedSet<String>();
        set.add(1, "rare");
        set.add(3, "common");
        var random = new Random(1234);
        var counts = new HashMap<String, Integer>();
        var samples = 40_000;

        set.getAndDo(random, samples, value -> counts.merge(value, 1, Integer::sum));

        assertThat(counts.get("rare") / (double) samples).isCloseTo(0.25, within(0.02));
        assertThat(counts.get("common") / (double) samples).isCloseTo(0.75, within(0.02));
    }

    /**
     * Checks that {@link WeightedSet#remove} lowers the total weight and that the removed element is not selected.
     */
    @Test
    void removeRebuildsWeights() {
        var set = new WeightedSet<String>();
        set.add(1, "a");
        set.add(2, "b");
        set.add(3, "c");

        assertThat(set.remove("b")).isTrue();
        assertThat(set.remove("b")).isFalse();

        assertThat(set.weight()).isEqualTo(4);
        assertThat(set).containsExactlyInAnyOrder("a", "c");
        var random = new Random(5);
        for (var i = 0; i < 1000; i++) {
            assertThat(set.get(random)).isIn("a", "c");
        }
    }

    /**
     * Checks that removal through the iterator, also through {@code removeIf}, updates the weights.
     */
    @Test
    void iteratorRemovalUpdatesTheWeights() {
        var set = new WeightedSet<String>();
        set.add(1, "a");
        set.add(2, "b");
        set.add(3, "c");

        var iterator = set.iterator();
        while (iterator.hasNext()) {
            if (iterator.next().equals("b")) {
                iterator.remove();
            }
        }

        set.removeIf("c"::equals);

        assertThat(set).containsExactly("a");
        assertThat(set.contains("b")).isFalse();
        assertThat(set.weight()).isEqualTo(1);
        assertThat(set.add(2, "b")).isTrue();
    }

    /**
     * Checks the bulk operations, the array and stream views, and that {@link WeightedSet#clear()} sets the weight
     * to zero.
     */
    @Test
    void bulkOperations() {
        var set = new WeightedSet<String>();

        assertThat(set.addAll(List.of("a", "b", "c"))).isTrue();
        assertThat(set.addAll(List.of("a"))).isFalse();
        assertThat(set.retainAll(List.of("a", "b"))).isTrue();
        assertThat(set).containsExactlyInAnyOrder("a", "b");
        assertThat(set.removeAll(List.of("a", "z"))).isTrue();
        assertThat(set).containsExactly("b");
        assertThat(set.toArray()).containsExactly("b");
        assertThat(set.toArray(new String[0])).containsExactly("b");
        assertThat(set.stream()).containsExactly("b");
        set.clear();
        assertThat(set.isEmpty()).isTrue();
        assertThat(set.weight()).isZero();
    }

    /**
     * Checks that {@link WeightedSet#getChanceString} gives the chance as a percentage with up to the given number
     * of decimals and no trailing zeros.
     */
    @Test
    void chanceString() {
        var set = new WeightedSet<String>();
        set.add(1, "a");
        set.add(1, "b");
        set.add(1, "c");
        set.add(1, "d");

        assertThat(set.getChanceString("a", 2)).isEqualTo("25");
        assertThat(set.getChanceString("a", 0)).isEqualTo("25");
        set.add(4, "e");
        assertThat(set.getChanceString("e", 2)).isEqualTo("50");
        set.add(1, "f");
        assertThat(set.getChanceString("a", 2)).isEqualTo("11.11");
        assertThat(set.getChanceString("a", 1)).isEqualTo("11.1");
    }

    /**
     * Checks that the type adapter reads and writes {@link Weighted} elements and uses their own weights.
     */
    @Test
    void typeAdapterRoundTripsWithWeights() {
        var adapter = new WeightedSet.TypeAdapter<>(Item.class);
        Gson gson = new GsonBuilder().registerTypeAdapter(WeightedSet.TypeAdapter.typeOf(Item.class), adapter).create();

        WeightedSet<Item> set = gson.fromJson("[{\"name\":\"a\",\"weight\":1},{\"name\":\"b\",\"weight\":3}]", WeightedSet.TypeAdapter.typeOf(Item.class));

        assertThat(set.weight()).isEqualTo(4);
        assertThat(set.getChance(new Item("b", 3))).isEqualTo(0.75);
        assertThat(gson.toJson(set, WeightedSet.TypeAdapter.typeOf(Item.class))).contains("\"name\":\"a\"").contains("\"name\":\"b\"");
    }

    /**
     * Checks that the type adapter gives each element of a plain type a weight of one.
     */
    @Test
    void typeAdapterUsesUnitWeightForPlainTypes() {
        Gson gson = new GsonBuilder().registerTypeAdapter(WeightedSet.TypeAdapter.typeOf(String.class), new WeightedSet.TypeAdapter<>(String.class)).create();

        WeightedSet<String> set = gson.fromJson("[\"a\",\"b\"]", WeightedSet.TypeAdapter.typeOf(String.class));

        assertThat(set.getWeight("a")).isEqualTo(1);
        assertThat(set.weight()).isEqualTo(2);
    }

    /**
     * Checks that the type adapter keeps elements with a weight of 0 and duplicates, which the set cannot select, and
     * writes them back in their order.
     */
    @Test
    void typeAdapterKeepsElementsThatCannotBeSelected() {
        var type = WeightedSet.TypeAdapter.typeOf(Item.class);
        Gson gson = new GsonBuilder().registerTypeAdapter(type, new WeightedSet.TypeAdapter<>(Item.class)).create();
        var json = "[{\"name\":\"a\",\"weight\":1.0},{\"name\":\"off\",\"weight\":0.0},{\"name\":\"a\",\"weight\":1.0},{\"name\":\"b\",\"weight\":2.0}]";

        WeightedSet<Item> set = gson.fromJson(json, type);

        assertThat(set.weight()).isEqualTo(3);
        assertThat(set.contains(new Item("off", 0))).isFalse();
        assertThat(gson.toJson(set, type)).isEqualTo(json);
    }

    /**
     * Checks that the chance text uses a period as the decimal separator in every locale.
     */
    @Test
    void chanceStringIgnoresTheDefaultLocale() {
        Locale.setDefault(Locale.GERMANY);
        var set = new WeightedSet<String>();
        set.add(1, "a");
        set.add(7, "b");

        assertThat(set.getChanceString("a", 2)).isEqualTo("12.5");
        assertThat(set.getChanceString("b", 2)).isEqualTo("87.5");
    }
}
