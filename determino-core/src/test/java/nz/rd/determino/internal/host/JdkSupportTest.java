package nz.rd.determino.internal.host;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.List;
import nz.rd.determino.Scenario;
import nz.rd.determino.run.Oracle;
import org.junit.jupiter.api.Test;

/** A run on an unsupported JDK fails before anything else, saying why: every run calls {@code JdkSupport}'s check first. */
class JdkSupportTest {
    @Test
    void theSupportedJdksAreTheOnesWhoseNativesWereReviewed() {
        assertEquals(List.of(21, 25), JdkSupport.supported());
        assertTrue(JdkSupport.supported().contains(Runtime.version().feature()), "this JVM: " + Runtime.version());
    }

    @Test
    void anotherJdkIsRefusedWithTheReason() throws Exception {
        var problem = JdkSupport.class.getDeclaredMethod("problem", int.class, boolean.class);
        problem.setAccessible(true);
        String why = (String) problem.invoke(null, 17, false);
        assertTrue(why.startsWith("determino supports JDK 21 and 25, and this is Java "), why);
        assertTrue(why.contains("-Ddetermino.anyJdk=true"), why);
        assertNull(problem.invoke(null, 17, true));
    }

    /**
     * The inventory of the JDK's natives lists Linux, macOS and Windows JDKs ({@code # JDKs: 21 21-macos 21-windows 25
     * 25-macos 25-windows}): a {@code -macos} or {@code -windows} entry is the same feature version. It was read as a
     * number, and the line's reading stopped at the first such entry: JDK 25 was refused as unsupported.
     */
    @Test
    void theInventorysMacosJdksAreItsFeatureVersions() {
        assertEquals(List.of("21", "21-macos", "21-windows", "25", "25-macos", "25-windows"), JdkSupport.inventoried());
        assertEquals(List.of(21, 25), JdkSupport.supported());
    }

    /**
     * Linux, macOS and Windows are supported: the inventory lists their JDKs' natives, and on Windows the host agent
     * gives a run POSIX paths ({@code PosixPaths}). Any other system is refused before anything runs, as an
     * unreviewed JDK is, unless {@code -Ddetermino.anyJdk=true}: its natives aren't listed.
     */
    @Test
    void linuxMacosAndWindowsRunAndAnotherOperatingSystemIsRefusedWithTheReason() throws Exception {
        var problem = JdkSupport.class.getDeclaredMethod("problem", int.class, String.class, boolean.class);
        problem.setAccessible(true);
        int feature = Runtime.version().feature();
        for (String os : new String[] {"FreeBSD", "SunOS", null}) {
            String why = (String) problem.invoke(null, feature, os, false);
            assertTrue(why.startsWith("determino runs on Linux, macOS and Windows, and this JVM's operating system is "
                    + os + ":"), why);
            assertEquals(JdkSupport.unsupportedSystem(os), why);
            assertTrue(why.contains("-Ddetermino.anyJdk=true"), why);
            assertNull(problem.invoke(null, feature, os, true), os);
        }
        for (String os : new String[] {"Linux", "Mac OS X", "Windows 11", "Windows Server 2022"}) {
            assertNull(problem.invoke(null, feature, os, false), os);
        }
    }

    @Test
    void aRunChecksTheJdkFirst() throws Exception {
        Field checked = JdkSupport.class.getDeclaredField("checked");
        checked.setAccessible(true);
        checked.setBoolean(null, false);
        Scenario.main(examples.HelloWorld.class).run(Oracle.usual());
        assertTrue(checked.getBoolean(null), "a run didn't check the JDK");
    }

    /**
     * An ASM too old for this JDK is refused with what to do. It ended the run {@code THREW}, as if the program had
     * thrown, after a warning for each JDK class the host agent couldn't rewrite.
     */
    @Test
    void anAsmThatCantReadThisJdksClassesIsRefusedWithTheReason() throws Exception {
        byte[] object;
        try (var in = Object.class.getResourceAsStream("Object.class")) {
            object = in.readAllBytes();
        }
        assertNull(JdkSupport.asmProblem(object));
        object[6] = 1; // A class file version from far in the future: what today's is to an old ASM.
        String why = JdkSupport.asmProblem(object);
        assertTrue(why.contains("can't read this JDK's classes: Unsupported class file major version"), why);
        assertTrue(why.contains("org.ow2.asm:asm"), why);
    }
}
