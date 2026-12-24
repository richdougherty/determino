package nz.rd.determino.internal.sandbox;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.MethodInsnNode;

/**
 * The calls of the JDK's that end a run by name: what would reach the host, or a state the JVM has once, and isn't
 * modelled. Looked up after {@link JdkHooks}, for a call the program's code makes and for one by reflection or a handle.
 */
final class JdkRefusals {
    private JdkRefusals() {}

    /**
     * Refused in all code, the JDK's copies' too, whatever the arguments: under each reason, a class and its methods
     * ({@code new}, its constructors).
     */
    private static final String EVERYWHERE =
            """
            the JVM's providers, which the JDK's code looks up; not modelled per run:
                java.security.Security addProvider insertProviderAt removeProvider
            JVM-wide; not modelled per run:
                java.beans.PropertyEditorManager registerEditor setEditorSearchPath
                java.beans.Introspector setBeanInfoSearchPath
                java.rmi.server.RMISocketFactory setFailureHandler
                javax.imageio.spi.IIORegistry registerServiceProvider registerServiceProviders
                javax.imageio.spi.IIORegistry deregisterServiceProvider deregisterAll
                javax.imageio.spi.IIORegistry setOrdering unsetOrdering registerApplicationClasspathSpis
                javax.imageio.ImageIO scanForPlugins
                javax.swing.UIManager put setLookAndFeel installLookAndFeel setInstalledLookAndFeels
                javax.swing.UIManager addAuxiliaryLookAndFeel removeAuxiliaryLookAndFeel
                java.awt.KeyboardFocusManager setCurrentKeyboardFocusManager
                javax.swing.ToolTipManager setInitialDelay setDismissDelay setReshowDelay setEnabled
                javax.swing.ToolTipManager setLightWeightPopupEnabled
            JVM-wide, once per JVM; not modelled per run:
                java.net.URLConnection setContentHandlerFactory
                java.io.ObjectInputFilter$Config setSerialFilter setSerialFilterFactory
                javax.naming.spi.NamingManager setInitialContextFactoryBuilder setObjectFactoryBuilder
                java.rmi.server.RMISocketFactory setSocketFactory
            the host JVM's flight recorder; not modelled:
                jdk.jfr.FlightRecorder getFlightRecorder addListener addPeriodicEvent
                jdk.jfr.Recording new
                jdk.jfr.consumer.RecordingStream new
                jdk.jfr.consumer.EventStream openRepository
            the host's sound devices; not modelled:
                javax.sound.sampled.AudioSystem getMixerInfo getMixer getLine getClip getSourceDataLine
                javax.sound.sampled.AudioSystem getTargetDataLine getSourceLineInfo getTargetLineInfo isLineSupported
                javax.sound.midi.MidiSystem getMidiDeviceInfo getMidiDevice getReceiver getTransmitter
            the host user's own, on the host's disk; not modelled:
                java.util.prefs.Preferences userRoot systemRoot userNodeForPackage systemNodeForPackage
                java.util.prefs.Preferences importPreferences
            """;

    /** Refused in the program's code and its libraries': the JDK's copies call them for what they need themselves. */
    private static final String IN_THE_PROGRAM =
            """
            a watch service on the host's disk; not modelled:
                java.nio.file.FileSystem newWatchService
            a real operating-system process; not modelled:
                java.lang.ProcessBuilder start startPipeline
                java.lang.Runtime exec
            a real ICMP echo or TCP probe; not modelled:
                java.net.InetAddress isReachable
            a preview API of the JDK's; not modelled:
                java.util.concurrent.StructuredTaskScope new open
                java.util.concurrent.StructuredTaskScope$ShutdownOnFailure new
                java.util.concurrent.StructuredTaskScope$ShutdownOnSuccess new
            """;

    private static final Map<String, String> ALL = read(EVERYWHERE);
    private static final Map<String, String> PROGRAM = read(IN_THE_PROGRAM);

    /** {@code java.io.File}'s methods that only work on its name: they run as they are. The rest that has no hook is refused. */
    static final Set<String> FILE_PURE = Set.of(
            "getName",
            "getParent",
            "getParentFile",
            "getPath",
            "isAbsolute",
            "toPath",
            "compareTo",
            "equals",
            "hashCode",
            "toString",
            "isHidden",
            "<init>");

    /** By class and method ({@code java/io/File.exists}), what a run is told. */
    private static Map<String, String> read(String table) {
        Map<String, String> out = new HashMap<>();
        String why = null;
        for (String line : table.lines().toList()) {
            if (!line.startsWith(" ")) {
                why = line.substring(0, line.length() - 1);
                continue;
            }
            String[] words = line.strip().split(" ");
            String simple = words[0].substring(words[0].lastIndexOf('.') + 1).replace('$', '.');
            for (int i = 1; i < words.length; i++) {
                boolean made = words[i].equals("new");
                String key = words[0].replace('.', '/') + "." + (made ? "<init>" : words[i]);
                String what = (made ? "new " + simple : simple + "." + words[i]) + " (" + why + ")";
                if (out.put(key, what) != null) {
                    throw new IllegalStateException("refused twice: " + key);
                }
            }
        }
        return Map.copyOf(out);
    }

    /** What a run is told that makes {@code call}, which has no hook; null if it isn't refused by name. */
    static String of(MethodInsnNode call, RewriteContext ctx) {
        String owner = Program.realName(call.owner);
        return of(owner, call.name, call.desc, call.getOpcode() == Opcodes.INVOKESTATIC, ctx.asProgram() || ctx.isLogging());
    }

    /** The same of a method that {@code from}'s code calls by reflection or a handle, and has no hook. */
    static String of(Method called, Class<?> from) {
        return of(
                Program.realName(Type.getInternalName(called.getDeclaringClass())),
                called.getName(),
                Type.getMethodDescriptor(called),
                Modifier.isStatic(called.getModifiers()),
                !Program.isCopy(from));
    }

    /** The same of a constructor that the program calls by reflection or a handle. */
    static String of(Constructor<?> called) {
        return of(
                Program.realName(Type.getInternalName(called.getDeclaringClass())),
                "<init>",
                Type.getConstructorDescriptor(called),
                false,
                true);
    }

    private static String of(String owner, String name, String desc, boolean isStatic, boolean program) {
        String key = owner + "." + name;
        String what = ALL.get(key);
        if (what != null || !program) {
            return what;
        }
        if (owner.equals("java/io/File") && !FILE_PURE.contains(name)) {
            return "java.io.File." + name + " on the host's disk (not modelled)";
        }
        if (owner.equals("java/nio/file/Files") && isStatic) {
            return "java.nio.file.Files." + name + desc + " on the host's disk (not modelled)";
        }
        return PROGRAM.get(key);
    }

    /** The methods refused by name ({@code java/io/File.exists}): for tests. */
    static Set<String> keys() {
        Set<String> out = new java.util.HashSet<>(ALL.keySet());
        out.addAll(PROGRAM.keySet());
        return out;
    }
}
