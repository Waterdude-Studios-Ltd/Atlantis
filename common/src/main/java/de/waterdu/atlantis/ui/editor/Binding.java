package de.waterdu.atlantis.ui.editor;

import de.waterdu.atlantis.file.AtlantisConfigProxy;
import de.waterdu.atlantis.file.datatypes.Configuration;
import de.waterdu.atlantis.util.java.ReflectionUtils;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Binds one value that an editor page changes: a getter, a setter and a save step. Each write goes through the setter
 * and then runs the save step, so a page never leaves a change that is not saved.
 *
 * <p>Make a binding from lambdas with {@link #of}, or from the name of a field with {@link #field} or a
 * {@link Target}. A field binding finds the field when it is made, also in the superclasses, and makes it accessible,
 * so the field can be private. It throws at once if the field does not exist, is static or is final.
 *
 * <pre>{@code
 * var settings = Binding.config(CONFIG, Settings.class);
 * Binding<Integer> turnTime = settings.field("turnTime");
 * var fee = Binding.target(gymData.fee(), () -> CONFIG.save(gym));
 * Binding<Integer> amount = fee.field("amount");
 * }</pre>
 *
 * @param <T> the type of the value
 */
public final class Binding<T> {

    private static final Map<Class<?>, Class<?>> BOXES = Map.of(
            boolean.class, Boolean.class,
            byte.class, Byte.class,
            short.class, Short.class,
            int.class, Integer.class,
            long.class, Long.class,
            float.class, Float.class,
            double.class, Double.class,
            char.class, Character.class
    );

    private final String name;
    private final Class<?> type;
    private final boolean nullable;
    private final Supplier<? extends @Nullable T> getter;
    private final Consumer<? super @Nullable T> setter;
    private final Runnable save;
    private final Runnable changed;

    /**
     * Creates a binding.
     *
     * @param name the name of the value, for messages
     * @param type the type of the value, with primitive types boxed
     * @param nullable {@code true} if the value can be {@code null}
     * @param getter gets the value
     * @param setter sets the value
     * @param save saves the value
     */
    private Binding(String name, Class<?> type, boolean nullable, Supplier<? extends @Nullable T> getter, Consumer<? super @Nullable T> setter, Runnable save) {
        this(name, type, nullable, getter, setter, save, () -> {});
    }

    /**
     * Creates a binding with a task after each write.
     *
     * @param name the name of the value, for messages
     * @param type the type of the value, with primitive types boxed
     * @param nullable {@code true} if the value can be {@code null}
     * @param getter gets the value
     * @param setter sets the value
     * @param save saves the value
     * @param changed runs after each write and its save
     */
    private Binding(String name, Class<?> type, boolean nullable, Supplier<? extends @Nullable T> getter, Consumer<? super @Nullable T> setter, Runnable save, Runnable changed) {
        this.name = name;
        this.type = type;
        this.nullable = nullable;
        this.getter = getter;
        this.setter = setter;
        this.save = save;
        this.changed = changed;
    }

    /**
     * Makes a binding from lambdas.
     *
     * @param type the type of the value. Pages use it, for example to pick the number type.
     * @param getter gets the value
     * @param setter sets the value
     * @param save saves the object that holds the value, for example {@code () -> CONFIG.save(gym)}
     * @param <T> the type of the value
     * @return the binding
     */
    public static <T> Binding<T> of(Class<T> type, Supplier<? extends @Nullable T> getter, Consumer<? super @Nullable T> setter, Runnable save) {
        return new Binding<>(type.getSimpleName(), Binding.box(type), !type.isPrimitive(), getter, setter, save);
    }

    /**
     * Makes a binding for a field of an object.
     *
     * @param target the object that holds the field
     * @param name the name of the field, in the class of the object or a superclass
     * @param save saves the object that holds the value, for example {@code () -> CONFIG.save(gym)}
     * @param <T> the type of the field
     * @return the binding
     * @throws IllegalArgumentException if the field does not exist, is static or is final
     */
    public static <T> Binding<T> field(Object target, String name, Runnable save) {
        return Binding.target(target, save).field(name);
    }

    /**
     * Makes a target for the fields of one object. All bindings of the target use the same save step.
     *
     * @param target the object that holds the fields
     * @param save saves the object, for example {@code () -> CONFIG.save(gym)}
     * @return the target
     */
    public static Target target(Object target, Runnable save) {
        Objects.requireNonNull(target, "target");
        return new Target(target.getClass(), () -> target, save);
    }

    /**
     * Makes a target for the fields of an object that the supplier gets again for each read and write. Use it for an
     * object that a reload replaces.
     *
     * @param type the class of the object, which the field names are checked against
     * @param target gets the object
     * @param save saves the object
     * @return the target
     */
    public static Target target(Class<?> type, Supplier<?> target, Runnable save) {
        return new Target(type, target, save);
    }

    /**
     * Makes a target for the fields of a configuration. Each read and write gets the configuration from the proxy
     * again, so the binding still works after a reload. The save step is {@code config.save(type)}.
     *
     * @param config the config proxy of the mod, such as {@code CONFIG}
     * @param type the class of the configuration
     * @return the target
     */
    public static Target config(AtlantisConfigProxy.Impl config, Class<? extends Configuration> type) {
        return new Target(type, () -> config.get(type), () -> config.save(type));
    }

    /**
     * Gets the value.
     *
     * @return the value
     */
    public @Nullable T get() {
        return this.getter.get();
    }

    /**
     * Sets the value through the setter, then saves.
     *
     * @param value the new value
     * @throws IllegalArgumentException if the value is {@code null} and the value cannot be {@code null}
     */
    public void set(@Nullable T value) {
        if (value == null && !this.nullable) {
            throw new IllegalArgumentException(this.name + " cannot be null");
        }

        this.setter.accept(value);
        this.save.run();
        this.changed.run();
    }

    /**
     * Sets the value to the result of the change, then saves.
     *
     * @param change gets the new value from the current value
     */
    public void update(UnaryOperator<@Nullable T> change) {
        this.set(change.apply(this.get()));
    }

    /**
     * Runs the save step without a write. Use it after a change inside the value, such as an element of a list.
     */
    public void save() {
        this.save.run();
    }

    /**
     * Gets the name of the value: the class and field name for a field binding, such as {@code Settings.turnTime}.
     *
     * @return the name of the value
     */
    public String name() {
        return this.name;
    }

    /**
     * Gets the type of the value. A primitive type is boxed: an {@code int} field gives {@code Integer.class}.
     *
     * @return the type of the value
     */
    public Class<?> type() {
        return this.type;
    }

    /**
     * Checks if the value can be {@code null}. A field of a primitive type cannot.
     *
     * @return {@code true} if the value can be {@code null}
     */
    public boolean isNullable() {
        return this.nullable;
    }

    /**
     * Checks if the type of the value is the class or a subclass of it.
     *
     * @param type the class
     * @return {@code true} if a value of this binding is an instance of the class
     */
    public boolean is(Class<?> type) {
        return type.isAssignableFrom(this.type);
    }

    /**
     * Makes a binding of another type that reads and writes through this binding, with the same save step.
     *
     * @param type the new type
     * @param to converts a value of this binding to the new type
     * @param from converts a value of the new type back
     * @param <U> the new type
     * @return the new binding
     */
    public <U> Binding<U> map(Class<U> type, Function<@Nullable T, @Nullable U> to, Function<@Nullable U, @Nullable T> from) {
        return new Binding<>(this.name, Binding.box(type), this.nullable, () -> to.apply(this.get()), value -> this.setter.accept(from.apply(value)), this.save, this.changed);
    }

    /**
     * Makes a binding that runs a task after each write and its save, for example to rebuild a command whose name
     * changed. {@link #save()} alone does not run the task.
     *
     * <pre>{@code
     * fields.text("Command Name", command.<String>field("name").onChange(COMMAND::refresh));
     * }</pre>
     *
     * @param task the task
     * @return the new binding
     */
    public Binding<T> onChange(Runnable task) {
        var before = this.changed;
        return new Binding<>(this.name, this.type, this.nullable, this.getter, this.setter, this.save, () -> {
            before.run();
            task.run();
        });
    }

    /**
     * Checks that the type of the value is the class or a subclass of it. Pages call it when they are made.
     *
     * @param type the class that the page needs
     * @param page the name of the page, for the message
     * @return this binding
     * @throws IllegalArgumentException if the type does not match
     */
    public Binding<T> require(Class<?> type, String page) {
        if (!this.is(type)) {
            throw new IllegalArgumentException("A " + page + " needs a value of type " + type.getSimpleName() + ", but " + this.name + " is " + this.type.getSimpleName());
        }

        return this;
    }

    /**
     * Boxes a primitive type.
     *
     * @param type the type
     * @return the box of a primitive type, or the type itself
     */
    static Class<?> box(Class<?> type) {
        return BOXES.getOrDefault(type, type);
    }

    /**
     * Makes bindings for the fields of one object, with one save step. Get one with {@link #target(Object, Runnable)},
     * {@link #target(Class, Supplier, Runnable)} or {@link #config(AtlantisConfigProxy.Impl, Class)}.
     */
    public static final class Target {

        private final Class<?> type;
        private final Supplier<?> target;
        private final Runnable save;

        /**
         * Creates a target.
         *
         * @param type the class of the object
         * @param target gets the object
         * @param save saves the object
         */
        private Target(Class<?> type, Supplier<?> target, Runnable save) {
            this.type = type;
            this.target = target;
            this.save = save;
        }

        /**
         * Makes a binding for a field of the object. The field is found now, so a wrong name fails when the page
         * builds, not when an admin clicks.
         *
         * @param name the name of the field, in the class or a superclass
         * @param <T> the type of the field
         * @return the binding
         * @throws IllegalArgumentException if the field does not exist, is static or is final
         */
        @SuppressWarnings("unchecked")
        public <T> Binding<T> field(String name) {
            var field = ReflectionUtils.field(this.type, name);
            Target.check(field);

            var label = this.type.getSimpleName() + "." + name;
            var type = field.getType();
            return new Binding<>(
                    label,
                    Binding.box(type),
                    !type.isPrimitive(),
                    () -> (T) ReflectionUtils.read(field, this.target.get()),
                    value -> ReflectionUtils.write(field, this.target.get(), value),
                    this.save
            );
        }

        /**
         * Makes a target for the object that a field of this object holds, such as a section of a configuration. The
         * object is read from the field again on each access, and the save step is the save step of this target.
         *
         * <pre>{@code
         * var queue = Binding.config(CONFIG, Settings.class).section("queue");
         * Binding<Integer> interval = queue.field("checkIntervalTicks");
         * }</pre>
         *
         * @param name the name of the field that holds the section, in the class or a superclass
         * @return the target of the section
         * @throws IllegalArgumentException if the field does not exist or is static
         */
        public Target section(String name) {
            var field = ReflectionUtils.field(this.type, name);
            if (Modifier.isStatic(field.getModifiers())) {
                throw new IllegalArgumentException(field.getDeclaringClass().getName() + "." + name + " is static, so it is not a section");
            }

            return new Target(field.getType(), () -> Objects.requireNonNull(ReflectionUtils.read(field, this.target.get()), name), this.save);
        }

        /**
         * Makes a target for an object that the supplier gets again for each access, with the save step of this
         * target. Use it for an object that this object holds in a map or behind a method.
         *
         * <pre>{@code
         * var menus = Binding.config(CONFIG, Menus.class);
         * var gyms = menus.section(MenuLayout.class, () -> CONFIG.get(Menus.class).layout(Menu.GYMS));
         * }</pre>
         *
         * @param type the class of the object, which the field names are checked against
         * @param section gets the object
         * @return the target of the section
         */
        public Target section(Class<?> type, Supplier<?> section) {
            return new Target(type, section, this.save);
        }

        /**
         * Gets the object, as the supplier gives it now.
         *
         * @return the object
         */
        public Object get() {
            return this.target.get();
        }

        /**
         * Runs the save step of the target.
         */
        public void save() {
            this.save.run();
        }

        /**
         * Checks that a field can be bound.
         *
         * @param field the field
         * @throws IllegalArgumentException if the field is static or final
         */
        private static void check(Field field) {
            var modifiers = field.getModifiers();
            var label = field.getDeclaringClass().getName() + "." + field.getName();
            if (Modifier.isStatic(modifiers)) {
                throw new IllegalArgumentException(label + " is static, so an editor cannot bind it");
            }

            if (Modifier.isFinal(modifiers)) {
                throw new IllegalArgumentException(label + " is final, so an editor cannot set it");
            }
        }
    }
}
