package nz.rd.determino;

import static org.junit.jupiter.api.Assertions.assertEquals;

import examples.memory.ArraysAndFiles;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What files and connections do with the program's arrays is the program's own reading and writing of them, in its order. */
class ArraysAndFilesTest {
    private static Set<String> outcomes(MemoryModel model, String method, Object way) {
        return Scenario.of(ArraysAndFiles.class, method, way)
                .memoryModel(model)
                .search()
                .bound(2)
                .maxRuns(2000)
                .run()
                .outcomes()
                .keySet();
    }

    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void noLaterReadIsOlderAndNoLaterWriteIsMissed(MemoryModel model) {
        List<String> wrong = new ArrayList<>();
        for (String way : ArraysAndFiles.WAYS) {
            Set<String> read = outcomes(model, "writtenThenRead", way);
            if (!Set.of("0 0", "0 1", "1 1").equals(read)) {
                wrong.add(way + ", written then read: " + read);
            }
            Set<String> found = outcomes(model, "readThenHandedOver", way);
            if (!Set.of("-", "5").equals(found)) {
                wrong.add(way + ", read then handed over: " + found);
            }
            Set<String> alone = outcomes(model, "oneThread", way);
            if (!Set.of("3 3").equals(alone)) {
                wrong.add(way + ", one thread: " + alone);
            }
        }
        assertEquals(List.of(), wrong);
    }

    @ParameterizedTest
    @EnumSource(MemoryModel.class)
    void noReadIsOlderThanWhatAViewGave(MemoryModel model) {
        List<String> wrong = new ArrayList<>();
        for (String view : List.of(
                "ByteBuffer.get",
                "ByteBuffer.hashCode",
                "Objects.hashCode",
                "ByteBuffer.put",
                "Charset.decode",
                "ByteArrayInputStream.read")) {
            Set<String> read = outcomes(model, "readThrough", view);
            if (!Set.of("0 0", "0 1", "1 1").equals(read)) {
                wrong.add(view + ": " + read);
            }
        }
        for (boolean byObjects : new boolean[] {false, true}) {
            Set<String> read = outcomes(model, "hashedThenRead", byObjects);
            if (!Set.of("0 0", "0 1", "1 1").equals(read)) {
                wrong.add("a list's hash, by Objects.hashCode: " + byObjects + ": " + read);
            }
        }
        assertEquals(List.of(), wrong);
    }
}
