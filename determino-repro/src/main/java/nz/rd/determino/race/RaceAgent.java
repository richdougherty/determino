package nz.rd.determino.race;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * A {@link Race} on a plain JVM: {@code java -javaagent:determino-repro-VERSION-agent.jar=file.race ...}
 * (the jar is built in {@code determino-repro/target}). No sandbox and no debugger.
 * Only the instructions the file names are touched (a call before and after each); at them a thread waits its
 * turn. Nothing else in the program changes, so what the race then does is the real JVM's doing.
 *
 * <p>A thread never waits more than {@code determino.internal.racePatience} ms (default 5000): then the race is given up,
 * with a line on stderr saying at which event, and the program runs on untouched. When the last event has
 * happened, stderr says so.
 *
 * <p>A prototype: classes already loaded when the agent starts, and JDK classes, aren't rewritten (the second
 * needs {@link Gate} on the bootstrap class path).
 */
public final class RaceAgent {
    private RaceAgent() {}

    public static void premain(String file, Instrumentation inst) throws Exception {
        Race race = Race.read(Path.of(file));
        Gate.start(race);
        Set<String> scopes =
                new HashSet<>(); // The classes an event can be in: named by its site, or else the member's owner and
        // classes nested in it.
        for (Race.Event e : race.events()) {
            scopes.add(e.where() != null ? e.where().substring(0, e.where().indexOf('.')) : e.simpleOwner());
        }
        inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(
                    ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes) {
                if (loader == null || name == null) {
                    return null;
                }
                String simple = name.substring(name.lastIndexOf('/') + 1);
                String outer = simple.contains("$") ? simple.substring(0, simple.indexOf('$')) : simple;
                if (!scopes.contains(simple) && !scopes.contains(outer)) {
                    return null;
                }
                try {
                    return rewrite(race, bytes);
                } catch (Throwable t) {
                    System.err.println("[race] could not rewrite " + name + ": " + t);
                    return null;
                }
            }
        });
    }

    /** Null if nothing in the class is an event's instruction. */
    static byte[] rewrite(Race race, byte[] bytes) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        String simple = cn.name.substring(cn.name.lastIndexOf('/') + 1);
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            int line = 0;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in instanceof LineNumberNode l) {
                    line = l.line;
                }
                List<Integer> here = new ArrayList<>();
                for (int i = 0; i < race.events().size(); i++) {
                    Race.Event e = race.events().get(i);
                    String at = simple + "." + m.name;
                    if (e.where() != null && !e.where().equals(at) && !e.where().equals(at + ":" + line)) {
                        continue;
                    }
                    boolean is =
                            switch (e.kind()) {
                                case READ -> in instanceof FieldInsnNode f
                                        && (f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.GETSTATIC)
                                        && f.owner.equals(e.owner().replace('.', '/'))
                                        && f.name.equals(e.member());
                                case WRITE -> in instanceof FieldInsnNode f
                                        && (f.getOpcode() == Opcodes.PUTFIELD || f.getOpcode() == Opcodes.PUTSTATIC)
                                        && f.owner.equals(e.owner().replace('.', '/'))
                                        && f.name.equals(e.member());
                                case CALL -> in instanceof MethodInsnNode c
                                        && c.owner.equals(e.owner().replace('.', '/'))
                                        && c.name.equals(e.member());
                            };
                    if (is) {
                        here.add(i);
                    }
                }
                if (here.isEmpty()) {
                    continue;
                }
                // Which events this instruction can be, as bits: Race.parse allows no more events than an int has.
                int mask = 0;
                for (int i : here) {
                    mask |= 1 << i;
                }
                InsnList before = new InsnList();
                before.add(new org.objectweb.asm.tree.LdcInsnNode(mask));
                before.add(
                        new MethodInsnNode(Opcodes.INVOKESTATIC, "nz/rd/determino/race/Gate", "before", "(I)V", false));
                m.instructions.insertBefore(in, before);
                m.instructions.insert(
                        in,
                        new MethodInsnNode(Opcodes.INVOKESTATIC, "nz/rd/determino/race/Gate", "after", "()V", false));
                changed = true;
            }
        }
        if (!changed) {
            return null;
        }
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }
}
