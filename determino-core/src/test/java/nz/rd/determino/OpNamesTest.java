package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import nz.rd.determino.internal.engine.AgentView;
import nz.rd.determino.run.Stepper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * An access made by an {@code Unsafe} or VarHandle call is named for the call, whatever path the engine takes for it
 * under each model: a plain element store used to be a {@code write} (under X86_64 a {@code store}) at
 * {@code Unsafe.putReference}, a release one {@code Unsafe.putReferenceRelease}, and a VarHandle field store a
 * {@code write} under every model. So a script's {@code about} written under one model holds under every one.
 */
class OpNamesTest {
    private static final MemoryModel[] MODELS = {
        MemoryModel.SEQUENTIAL, MemoryModel.X86_64, MemoryModel.JMM, MemoryModel.ARM64
    };

    /** The names of the steps that touch the slot or the field, in order, under {@code model}. */
    private static List<String> names(String how, MemoryModel model) {
        List<String> names = new ArrayList<>();
        try (Stepper run = Scenario.of(examples.OpNames.class, "access", how)
                .memoryModel(model)
                .startAtEveryStep()) {
            for (Stepper.Stop s = run.pending(); s != null; s = run.next()) {
                if (s instanceof Stepper.Stop.Step st
                        && AgentView.of(st.agent()).op().target() instanceof String t
                        && (t.endsWith("[0]") || t.endsWith(".x") || t.endsWith(".v"))
                        && !st.agent().what().startsWith("store reaches memory")) {
                    names.add(st.agent().what());
                }
            }
        }
        return names;
    }

    @ParameterizedTest
    @CsvSource({
        "unsafeElement, Unsafe.putReference",
        "unsafeElementRelease, Unsafe.putReferenceRelease",
        "unsafeElementRead, Unsafe.getReference",
        "vhElement, VarHandle.set",
        "vhElementRelease, VarHandle.setRelease",
        "unsafeField, Unsafe.putInt",
        "vhField, VarHandle.set",
        "vhFieldRelease, VarHandle.setRelease",
        "updater, AtomicIntegerFieldUpdater.set", // under X86_64 a store into the buffer, through the field's own write
        "updaterLazy, AtomicIntegerFieldUpdater.lazySet",
    })
    void anAccessByACallIsNamedForTheCallUnderEveryModel(String how, String call) {
        for (MemoryModel model : MODELS) {
            assertEquals(List.of(call), names(how, model), how + " under " + model);
        }
    }
}
