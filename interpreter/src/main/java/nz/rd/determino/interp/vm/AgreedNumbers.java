package nz.rd.determino.interp.vm;

import java.util.HashMap;
import java.util.Map;
import nz.rd.determino.interp.classes.ClassSource;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * The numbers by which a JDK's classes speak to its native code: flags for opening a file, errors, options of a socket.
 * They are the operating system's, so a Mac's JDK has others than Linux's. The classes stepped are those of the JDK the
 * referee runs on, and it is their numbers that count, whichever system the run is told to be on: so they are read
 * from the class files.
 */
final class AgreedNumbers {
    private Map<String, Integer> ofFiles;
    private Map<String, String> ofSockets;

    /** A constant of sun.nio.fs.UnixConstants: O_CREAT, ENOTEMPTY. */
    int file(String name) {
        if (ofFiles == null) {
            ofFiles = new HashMap<>();
            for (FieldNode f : ClassSource.ofJdk("sun/nio/fs/UnixConstants").fields) {
                if (f.value instanceof Integer n) {
                    ofFiles.put(f.name, n);
                }
            }
        }
        return ofFiles.get(name);
    }

    /** The level and the number of an option of java.net.StandardSocketOptions, as "1/13": the first given for it, IPv4's. */
    String socket(String option) {
        if (ofSockets == null) {
            ofSockets = new HashMap<>();
            // Filled by code: for each option the field is read, and then an OptionKey is made of two constants.
            ClassNode registry = ClassSource.ofJdk("sun/nio/ch/SocketOptionRegistry$LazyInitialization");
            for (MethodNode m : registry.methods) {
                String of = null;
                int before = 0, last = 0;
                for (AbstractInsnNode i : m.instructions) {
                    if (i instanceof FieldInsnNode f && f.owner.equals("java/net/StandardSocketOptions")) {
                        of = f.name;
                    } else if (i instanceof MethodInsnNode c && c.owner.equals("sun/nio/ch/OptionKey") && c.name.equals("<init>")) {
                        ofSockets.putIfAbsent(of, before + "/" + last);
                    } else if (constant(i) instanceof Integer n) {
                        before = last;
                        last = n;
                    }
                }
            }
        }
        return ofSockets.get(option);
    }

    private static Integer constant(AbstractInsnNode i) {
        if (i instanceof IntInsnNode n && i.getOpcode() != Opcodes.NEWARRAY) {
            return n.operand;
        }
        if (i instanceof LdcInsnNode l && l.cst instanceof Integer n) {
            return n;
        }
        return i.getOpcode() >= Opcodes.ICONST_M1 && i.getOpcode() <= Opcodes.ICONST_5 ? i.getOpcode() - Opcodes.ICONST_0 : null;
    }
}
