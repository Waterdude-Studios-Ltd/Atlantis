package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.util.java.ReflectionUtils;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the field lookup, the writes, the save step and the checks of {@link Binding}.
 */
class BindingTest {

    private final AtomicInteger saves = new AtomicInteger();

    /**
     * Checks that a field binding reads and writes a private field and saves after each write.
     */
    @Test
    void aFieldBindingWritesThenSaves() {
        var settings = new Settings();
        Binding<Integer> turnTime = Binding.field(settings, "turnTime", this.saves::incrementAndGet);

        turnTime.set(45);

        assertThat(settings.turnTime).isEqualTo(45);
        assertThat(turnTime.get()).isEqualTo(45);
        assertThat(this.saves.get()).isEqualTo(1);
        assertThat(turnTime.type()).isEqualTo(Integer.class);
        assertThat(turnTime.name()).isEqualTo("Settings.turnTime");
        assertThat(turnTime.isNullable()).isFalse();
    }

    /**
     * Checks that a field of a superclass is found, and that a subclass field with the same name hides it.
     */
    @Test
    void fieldsOfSuperclassesAreFound() {
        var gym = new Gym();
        Binding<String> name = Binding.field(gym, "name", this.saves::incrementAndGet);
        Binding<Long> weight = Binding.field(gym, "weight", this.saves::incrementAndGet);

        name.set("Rock");
        weight.set(3L);

        assertThat(gym.name()).isEqualTo("Rock");
        assertThat(gym.weight).isEqualTo(3L);
        assertThat(((Facility) gym).weight).as("the field of the superclass is hidden").isEqualTo(0);
        assertThat(ReflectionUtils.field(Gym.class, "name").getDeclaringClass()).isEqualTo(Facility.class);
    }

    /**
     * Checks that a wrong field name, a final field and a static field fail when the binding is made.
     */
    @Test
    void aBadFieldFailsWhenTheBindingIsMade() {
        var settings = new Settings();

        assertThatThrownBy(() -> Binding.field(settings, "missing", () -> {})).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("missing");
        assertThatThrownBy(() -> Binding.field(settings, "fixed", () -> {})).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("final");
        assertThatThrownBy(() -> Binding.field(settings, "shared", () -> {})).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("static");
    }

    /**
     * Checks that a primitive field refuses {@code null} without a write or a save.
     */
    @Test
    void aPrimitiveRefusesNull() {
        var settings = new Settings();
        Binding<Integer> turnTime = Binding.field(settings, "turnTime", this.saves::incrementAndGet);

        assertThatThrownBy(() -> turnTime.set(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(settings.turnTime).isEqualTo(30);
        assertThat(this.saves.get()).isZero();
    }

    /**
     * Checks that a target with a supplier gets the object again for each write, as after a reload.
     */
    @Test
    void aSuppliedTargetFollowsTheNewObject() {
        var current = new AtomicReference<>(new Settings());
        var target = Binding.target(Settings.class, current::get, this.saves::incrementAndGet);
        Binding<Integer> turnTime = target.field("turnTime");
        var replacement = new Settings();
        current.set(replacement);

        turnTime.set(10);

        assertThat(replacement.turnTime).isEqualTo(10);
        assertThat(target.get()).isSameAs(replacement);
    }

    /**
     * Checks a binding from lambdas, {@link Binding#update}, {@link Binding#save} and {@link Binding#map}.
     */
    @Test
    void lambdasUpdateAndMap() {
        var value = new AtomicReference<>("a");
        var binding = Binding.of(String.class, value::get, value::set, this.saves::incrementAndGet);

        binding.update(old -> old + "b");
        Binding<Integer> length = binding.map(Integer.class, text -> text == null ? 0 : text.length(), number -> "x".repeat(number == null ? 0 : number));
        length.set(3);
        binding.save();

        assertThat(value.get()).isEqualTo("xxx");
        assertThat(length.get()).isEqualTo(3);
        assertThat(length.type()).isEqualTo(Integer.class);
        assertThat(this.saves.get()).isEqualTo(3);
    }

    /**
     * Checks that {@link Binding#require} accepts the type and its subclasses, and refuses other types.
     */
    @Test
    void requireChecksTheType() {
        Binding<List<Integer>> slots = Binding.field(new Settings(), "slots", () -> {});

        assertThat(slots.require(List.class, "slot list page")).isSameAs(slots);
        assertThat(slots.is(ArrayList.class)).isTrue();
        assertThatThrownBy(() -> slots.require(String.class, "text page")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Settings.slots");
    }

    /**
     * Checks that a section target reads its object from the field on each access, and saves with the save step of
     * its parent target.
     */
    @Test
    void aSectionFollowsItsFieldAndSavesThroughTheParent() {
        var settings = new Settings();
        var root = Binding.target(settings, this.saves::incrementAndGet);
        Binding<Integer> interval = root.section("queue").field("interval");
        Binding<Integer> mapped = root.section(Queue.class, () -> settings.queue).field("interval");

        interval.set(40);
        settings.queue = new Queue();
        mapped.set(60);

        assertThat(settings.queue.interval).isEqualTo(60);
        assertThat(interval.get()).isEqualTo(60);
        assertThat(this.saves.get()).isEqualTo(2);
        assertThatThrownBy(() -> root.section("shared")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("static");
    }

    /**
     * Checks that the tasks of {@link Binding#onChange} run in order after each write and its save, also through a
     * mapped binding, and not for a save alone.
     */
    @Test
    void changeTasksRunAfterTheSave() {
        var order = new ArrayList<String>();
        Binding<Integer> turnTime = Binding.<Integer>field(new Settings(), "turnTime", () -> order.add("save"))
                .onChange(() -> order.add("first"))
                .onChange(() -> order.add("second"));

        turnTime.set(10);
        turnTime.map(String.class, String::valueOf, Integer::valueOf).set("20");
        turnTime.save();

        assertThat(order).containsExactly("save", "first", "second", "save", "first", "second", "save");
        assertThat(turnTime.get()).isEqualTo(20);
    }

    /**
     * A configuration with fields that editors bind.
     */
    private static final class Settings {

        private static int shared = 1;

        private final int fixed = 2;
        private int turnTime = 30;
        private ArrayList<Integer> slots = new ArrayList<>();
        private Queue queue = new Queue();
    }

    /**
     * A section of the configuration.
     */
    private static final class Queue {

        private int interval = 20;
    }

    /**
     * A superclass that declares fields for its subclasses.
     */
    private static class Facility {

        private String name = "";
        private int weight;

        String name() {
            return this.name;
        }
    }

    /**
     * A subclass that hides a field of its superclass.
     */
    private static final class Gym extends Facility {

        private long weight;
    }
}
