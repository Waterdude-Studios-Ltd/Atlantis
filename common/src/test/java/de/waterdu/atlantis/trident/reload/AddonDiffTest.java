package de.waterdu.atlantis.trident.reload;

import de.waterdu.atlantis.trident.TridentMessage;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.RecordComponentNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that {@link AddonDiff} finds and classifies changes between ASM-generated class pairs.
 */
class AddonDiffTest {

    private static final String NAME = "test.Sample";
    private static final TridentInstrumentation.Capabilities STOCK =
            new TridentInstrumentation.Capabilities(true, true, true, false);
    private static final TridentInstrumentation.Capabilities ENHANCED =
            new TridentInstrumentation.Capabilities(true, true, true, true);
    private static final TridentInstrumentation.Capabilities NONE =
            new TridentInstrumentation.Capabilities(false, false, false, false);

    /**
     * Describes a class to generate.
     *
     * @param access the access flags of the class
     * @param interfaces the internal names of the interfaces
     * @param fields the fields as name and access flags, all of type {@code int}
     * @param methods the methods that return an {@code int}, as name and constant to return
     * @param mixinTargets the internal names of the mixin targets, or {@code null} for a normal class
     * @param priority the mixin priority, or {@code -1} for none
     */
    private record Spec(int access, List<String> interfaces, Map<String, Integer> fields, Map<String, Integer> methods,
                        List<String> mixinTargets, int priority) {

        /**
         * @return a public class with one field {@code count} and one method {@code value()I} that returns 1
         */
        static Spec base() {
            return new Spec(Opcodes.ACC_PUBLIC, List.of(), Map.of("count", Opcodes.ACC_PRIVATE), Map.of("value", 1),
                    List.of(), -1);
        }

        /**
         * @param methods the new methods
         * @return a copy with other methods
         */
        Spec methods(Map<String, Integer> methods) {
            return new Spec(this.access, this.interfaces, this.fields, methods, this.mixinTargets, this.priority);
        }

        /**
         * @param fields the new fields
         * @return a copy with other fields
         */
        Spec fields(Map<String, Integer> fields) {
            return new Spec(this.access, this.interfaces, fields, this.methods, this.mixinTargets, this.priority);
        }

        /**
         * @param interfaces the new interfaces
         * @return a copy with other interfaces
         */
        Spec interfaces(List<String> interfaces) {
            return new Spec(this.access, interfaces, this.fields, this.methods, this.mixinTargets, this.priority);
        }

        /**
         * @param targets the internal names of the mixin targets
         * @param priority the mixin priority, or {@code -1} for none
         * @return a copy that is a mixin class
         */
        Spec mixin(List<String> targets, int priority) {
            return new Spec(this.access, this.interfaces, this.fields, this.methods, targets, priority);
        }
    }

    /**
     * Generates the bytes of the class.
     *
     * @param spec the description of the class
     * @return the bytes of the class file
     */
    private static byte[] generate(Spec spec) {
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        writer.visit(Opcodes.V21, spec.access() | Opcodes.ACC_SUPER, NAME.replace('.', '/'), null, "java/lang/Object",
                spec.interfaces().toArray(String[]::new));

        if (!spec.mixinTargets().isEmpty()) {
            var annotation = writer.visitAnnotation(AddonDiff.MIXIN_DESCRIPTOR, false);
            var values = annotation.visitArray("value");
            for (var target : spec.mixinTargets()) {
                values.visit(null, Type.getObjectType(target));
            }

            values.visitEnd();

            if (spec.priority() >= 0) {
                annotation.visit("priority", spec.priority());
            }

            annotation.visitEnd();
        }

        spec.fields().forEach((name, access) -> writer.visitField(access, name, "I", null, null).visitEnd());
        spec.methods().forEach((name, constant) -> {
            var method = writer.visitMethod(Opcodes.ACC_PUBLIC, name, "()I", null, null);
            method.visitCode();
            method.visitLdcInsn(constant);
            method.visitInsn(Opcodes.IRETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
        });

        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * Compares one class in two versions.
     *
     * @param oldSpec the old class
     * @param newSpec the new class
     * @return the differences
     */
    private static AddonDiff diff(Spec oldSpec, Spec newSpec) {
        return AddonDiff.compute(Map.of(NAME, generate(oldSpec)), Map.of(NAME, generate(newSpec)));
    }

    /**
     * Checks that identical bytes give an empty diff.
     */
    @Test
    void identicalClassesHaveNoChanges() {
        var diff = diff(Spec.base(), Spec.base());

        assertThat(diff.isEmpty()).isTrue();
    }

    /**
     * Checks that a changed method body is a body-only change, which a stock JVM can redefine.
     */
    @Test
    void methodBodyChangeIsBodyOnly() {
        var diff = diff(Spec.base(), Spec.base().methods(Map.of("value", 2)));

        assertThat(diff.changed()).containsOnlyKeys(NAME);
        var change = diff.changed().get(NAME);
        assertThat(change.kind()).isEqualTo(AddonDiff.ClassChange.Kind.BODY_ONLY);
        assertThat(change.differences()).isEmpty();
        assertThat(AddonDiff.plan(diff, STOCK, name -> true).redefine()).containsExactly(NAME);
    }

    /**
     * Checks that an added method is a schema change, which only enhanced redefinition allows.
     */
    @Test
    void addedMethodIsSchemaChange() {
        var diff = diff(Spec.base(), Spec.base().methods(Map.of("value", 1, "other", 3)));

        var change = diff.changed().get(NAME);
        assertThat(change.kind()).isEqualTo(AddonDiff.ClassChange.Kind.SCHEMA);
        assertThat(change.differences()).containsExactly("added method other()I");

        var stock = AddonDiff.plan(diff, STOCK, name -> true);
        assertThat(stock.allowed()).isFalse();
        assertThat(stock.refused()).singleElement().satisfies(refusal -> {
            assertThat(refusal.name()).isEqualTo(NAME);
            assertThat(refusal.reason()).contains("added method other()I");
            assertThat(refusal.details().parts()).contains(new TridentMessage.Part("added method other()I", true));
        });
        assertThat(AddonDiff.plan(diff, ENHANCED, name -> true).redefine()).containsExactly(NAME);
    }

    /**
     * Checks that a changed field modifier is a schema change.
     */
    @Test
    void changedFieldModifierIsSchemaChange() {
        var diff = diff(Spec.base(), Spec.base().fields(Map.of("count", Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC)));

        var change = diff.changed().get(NAME);
        assertThat(change.kind()).isEqualTo(AddonDiff.ClassChange.Kind.SCHEMA);
        assertThat(change.differences()).containsExactly("changed modifiers of field count: private -> private static");
    }

    /**
     * Checks that a removed field is a schema change.
     */
    @Test
    void removedFieldIsSchemaChange() {
        var diff = diff(Spec.base(), Spec.base().fields(Map.of()));

        assertThat(diff.changed().get(NAME).differences()).containsExactly("removed field count I");
    }

    /**
     * Checks that an added interface is a schema change.
     */
    @Test
    void addedInterfaceIsSchemaChange() {
        var diff = diff(Spec.base(), Spec.base().interfaces(List.of("java/lang/Runnable")));

        var change = diff.changed().get(NAME);
        assertThat(change.kind()).isEqualTo(AddonDiff.ClassChange.Kind.SCHEMA);
        assertThat(change.differences()).containsExactly("added interface java/lang/Runnable");
    }

    /**
     * Checks that a swap of two fields is a schema change, because HotSpot refuses to change the field order.
     */
    @Test
    void reorderedFieldsAreSchemaChange() {
        var first = new LinkedHashMap<String, Integer>();
        first.put("a", Opcodes.ACC_PRIVATE);
        first.put("b", Opcodes.ACC_PRIVATE);
        var second = new LinkedHashMap<String, Integer>();
        second.put("b", Opcodes.ACC_PRIVATE);
        second.put("a", Opcodes.ACC_PRIVATE);

        var change = diff(Spec.base().fields(first), Spec.base().fields(second)).changed().get(NAME);

        assertThat(change.kind()).isEqualTo(AddonDiff.ClassChange.Kind.SCHEMA);
        assertThat(change.differences()).containsExactly("reordered fields: [a, b] -> [b, a]");
    }

    /**
     * Checks that a swap of two interfaces is a schema change.
     */
    @Test
    void reorderedInterfacesAreSchemaChange() {
        var diff = diff(Spec.base().interfaces(List.of("java/lang/Runnable", "java/io/Serializable")), Spec.base().interfaces(List.of("java/io/Serializable", "java/lang/Runnable")));

        var change = diff.changed().get(NAME);
        assertThat(change.kind()).isEqualTo(AddonDiff.ClassChange.Kind.SCHEMA);
        assertThat(change.differences()).containsExactly("reordered interfaces: [java/lang/Runnable, java/io/Serializable] -> [java/io/Serializable, java/lang/Runnable]");
    }

    /**
     * Checks that a changed generic type of a record component is a schema change.
     */
    @Test
    void changedRecordComponentSignatureIsSchemaChange() {
        var oldNode = new ClassNode();
        oldNode.superName = "java/lang/Record";
        oldNode.recordComponents = List.of(new RecordComponentNode("items", "Ljava/util/List;", "Ljava/util/List<Ljava/lang/String;>;"));
        var newNode = new ClassNode();
        newNode.superName = "java/lang/Record";
        newNode.recordComponents = List.of(new RecordComponentNode("items", "Ljava/util/List;", "Ljava/util/List<Ljava/lang/Integer;>;"));

        assertThat(AddonDiff.schemaDifferences(oldNode, newNode)).singleElement().asString().startsWith("changed record components");
    }

    /**
     * Checks that changes to classes that are not loaded are deferred, also without the agent.
     */
    @Test
    void unloadedClassesAreDeferred() {
        var diff = diff(Spec.base(), Spec.base().methods(Map.of("value", 1, "other", 3)));

        var plan = AddonDiff.plan(diff, NONE, name -> false);
        assertThat(plan.allowed()).isTrue();
        assertThat(plan.deferred()).containsExactly(NAME);
        assertThat(plan.redefine()).isEmpty();
    }

    /**
     * Checks that a body change of a mixin whose target is loaded needs the agent, and that it needs nothing if the mixin
     * is left out because it applies to nothing.
     */
    @Test
    void aMixinThatAppliesToNothingNeedsNoAgent() {
        var change = new AddonDiff.MixinChange("a.DeclinedMixin", AddonDiff.MixinChange.Kind.BODY_ONLY, List.of(), List.of("game.Target"));
        var diff = new AddonDiff(Set.of(), Set.of(), Map.of(), Map.of(change.name(), change));

        assertThat(AddonDiff.plan(diff, NONE, name -> true).allowed()).isFalse();
        assertThat(AddonDiff.plan(diff.withoutMixins(Set.of(change.name())), NONE, name -> true).allowed()).isTrue();
    }

    /**
     * Checks that a body change of a loaded class is refused without the agent.
     */
    @Test
    void loadedClassNeedsAgent() {
        var diff = diff(Spec.base(), Spec.base().methods(Map.of("value", 2)));

        var plan = AddonDiff.plan(diff, NONE, name -> true);
        assertThat(plan.refused()).singleElement().satisfies(refusal -> assertThat(refusal.reason()).contains("agent"));
    }

    /**
     * Checks that added and removed classes are found.
     */
    @Test
    void findsAddedAndRemovedClasses() {
        var bytes = generate(Spec.base());
        var diff = AddonDiff.compute(Map.of("a.Old", bytes), Map.of("a.New", bytes));

        assertThat(diff.added()).containsExactly("a.New");
        assertThat(diff.removed()).containsExactly("a.Old");
        assertThat(AddonDiff.plan(diff, NONE, "a.Old"::equals).stale()).containsExactly("a.Old");
    }

    /**
     * Checks that mixin classes are detected and reported apart from normal classes.
     */
    @Test
    void detectsMixins() {
        var mixin = Spec.base().mixin(List.of("net/minecraft/server/MinecraftServer"), -1);

        assertThat(AddonDiff.isMixin(generate(mixin))).isTrue();
        assertThat(AddonDiff.isMixin(generate(Spec.base()))).isFalse();

        var added = AddonDiff.compute(Map.of(), Map.of(NAME, generate(mixin)));
        assertThat(added.added()).isEmpty();
        assertThat(added.mixins().get(NAME).kind()).isEqualTo(AddonDiff.MixinChange.Kind.ADDED);
        assertThat(added.mixins().get(NAME).targets()).containsExactly("net.minecraft.server.MinecraftServer");
    }

    /**
     * Checks that a changed handler body is a body-only mixin change, and an added handler is structural.
     */
    @Test
    void classifiesMixinChanges() {
        var mixin = Spec.base().mixin(List.of("net/minecraft/server/MinecraftServer"), -1);

        var body = diff(mixin, mixin.methods(Map.of("value", 2)));
        assertThat(body.changed()).isEmpty();
        assertThat(body.mixins().get(NAME).kind()).isEqualTo(AddonDiff.MixinChange.Kind.BODY_ONLY);
        assertThat(AddonDiff.plan(body, STOCK, name -> true).mixins()).containsExactly(NAME);

        var structural = diff(mixin, mixin.methods(Map.of("value", 1, "handler", 0)));
        var change = structural.mixins().get(NAME);
        assertThat(change.kind()).isEqualTo(AddonDiff.MixinChange.Kind.STRUCTURAL);
        assertThat(change.differences()).containsExactly("added method handler()I");
        assertThat(AddonDiff.plan(structural, STOCK, name -> true).allowed()).isFalse();
        assertThat(AddonDiff.plan(structural, ENHANCED, name -> true).mixins()).containsExactly(NAME);
    }

    /**
     * Checks that changed mixin targets and priority are structural changes.
     */
    @Test
    void changedMixinTargetsAndPriorityAreStructural() {
        var mixin = Spec.base().mixin(List.of("a/Target"), -1);
        var changed = Spec.base().mixin(List.of("a/Target", "a/Other"), 500);

        var change = diff(mixin, changed).mixins().get(NAME);
        assertThat(change.kind()).isEqualTo(AddonDiff.MixinChange.Kind.STRUCTURAL);
        assertThat(change.differences()).containsExactly(
                "changed mixin targets: [a.Target] -> [a.Other, a.Target]",
                "changed mixin priority: 1000 -> 500");
        assertThat(change.targets()).containsExactly("a.Other", "a.Target");
    }

    /**
     * Checks that the hash is the SHA-256 of the bytes in lowercase hexadecimal text.
     */
    @Test
    void hashesWithSha256() {
        assertThat(AddonDiff.hash(new byte[0]))
                .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    }
}
