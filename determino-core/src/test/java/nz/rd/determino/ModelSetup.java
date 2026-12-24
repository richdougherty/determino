package nz.rd.determino;

import java.util.function.UnaryOperator;

/**
 * A memory model as a test sets a scenario up for it, by name: one of the {@link MemoryModel}s, a model under a set of
 * edition ({@link #typical}: {@code X86_64+2026-12-typical}), or the JMM with dependency ordering
 * ({@link #JMM_DEPENDENCY_ORDERING}). For tests that loop over models.
 */
public record ModelSetup(String name, UnaryOperator<Scenario> setup) implements UnaryOperator<Scenario> {
    /** What was JMM_DEPENDENCIES. */
    public static final ModelSetup JMM_DEPENDENCY_ORDERING = new ModelSetup("JMM_DEPENDENCY_ORDERING",
            s -> s.memoryModel(MemoryModel.JMM).dependencyOrdering());

    /** {@code model} under {@link Edition#E2026_12_TYPICAL}: for x86_64 and AArch64, what OpenJDK's JIT compiler and the CPU can show together. */
    public static ModelSetup typical(MemoryModel model) {
        return new ModelSetup(model.name() + "+" + Edition.E2026_12_TYPICAL.text(),
                s -> s.memoryModel(model).edition(Edition.E2026_12_TYPICAL));
    }

    /** {@code model} as it is. */
    public static ModelSetup of(MemoryModel model) {
        return new ModelSetup(model.name(), s -> s.memoryModel(model));
    }

    /**
     * Every {@link MemoryModel}, then x86_64 and AArch64 {@link #typical}, and {@link #JMM_DEPENDENCY_ORDERING}.
     */
    public static java.util.List<ModelSetup> all() {
        java.util.List<ModelSetup> all = new java.util.ArrayList<>();
        for (MemoryModel m : MemoryModel.values()) {
            all.add(of(m));
        }
        all.add(typical(MemoryModel.X86_64));
        all.add(typical(MemoryModel.ARM64));
        all.add(JMM_DEPENDENCY_ORDERING);
        return all;
    }

    @Override
    public Scenario apply(Scenario s) {
        return setup.apply(s);
    }

    @Override
    public String toString() {
        return name;
    }
}
