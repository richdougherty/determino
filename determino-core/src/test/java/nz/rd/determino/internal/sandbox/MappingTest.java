package nz.rd.determino.internal.sandbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import nz.rd.determino.MemoryModel;
import org.junit.jupiter.api.Test;

/** Every hardware model has HotSpot's mapping for its CPU, and x86's says where a store buffer waits. */
class MappingTest {
    @Test
    void everyHardwareModelHasAMapping() {
        for (MemoryModel m : MemoryModel.values()) {
            if (m == MemoryModel.SEQUENTIAL || m == MemoryModel.JMM) {
                assertNull(Mapping.hotSpot(m), m.name());
            } else {
                assertNotNull(Mapping.hotSpot(m), m.name());
            }
        }
    }

    /** x86 orders all but store-load: only a volatile store, a locked instruction and fullFence wait for the buffer. */
    @Test
    void x86WaitsForTheBufferOnlyAtStoreLoad() {
        Mapping x86 = Mapping.hotSpot(MemoryModel.X86_64);
        for (Jmm.Mode mode : Jmm.Mode.values()) {
            assertEquals(Mapping.Access.PLAIN, x86.load(mode), "load " + mode);
            assertEquals(mode == Jmm.Mode.VOLATILE, x86.store(mode).after().storeLoad, "store " + mode);
            assertEquals(Mapping.Barrier.FULL, x86.rmw(mode).before(), "rmw " + mode);
        }
        for (Model.Fence f : Model.Fence.values()) {
            assertEquals(f == Model.Fence.FULL, x86.fence(f).storeLoad, f.name());
        }
    }
}
