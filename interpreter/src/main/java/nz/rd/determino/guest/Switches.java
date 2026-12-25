package nz.rd.determino.guest;

/**
 * What a pattern switch's call site does (java.lang.runtime.SwitchBootstraps): the index of the first label, from
 * {@code restart} on, that the target matches, the number of labels if none does, and -1 for null. The JDK builds this
 * out of method handle combinators; the machine links such a call site to these methods instead, which are stepped
 * like the program's own code. Written from the documentation of SwitchBootstraps.
 */
public final class Switches {
    private Switches() {}

    /** Labels: a Class (the target is an instance), a String (equal to it), an Integer (a boxed number or character of that value). */
    public static int typeSwitch(Object target, int restart, Object[] labels) {
        if (target == null) {
            return -1;
        }
        for (int i = restart; i < labels.length; i++) {
            Object label = labels[i];
            if (label instanceof Class<?> c) {
                if (c.isInstance(target)) {
                    return i;
                }
            } else if (label instanceof Integer n) {
                if (target instanceof Number t && (t instanceof Integer || t instanceof Short || t instanceof Byte) && t.intValue() == n
                        || target instanceof Character ch && ch.charValue() == n.intValue()) {
                    return i;
                }
            } else if (label.equals(target)) {
                return i;
            }
        }
        return labels.length;
    }

    /** Labels: a String (the name of the enum constant the target is) or a Class (the target is an instance). */
    public static int enumSwitch(Enum<?> target, int restart, Object[] labels) {
        if (target == null) {
            return -1;
        }
        for (int i = restart; i < labels.length; i++) {
            Object label = labels[i];
            if (label instanceof Class<?> c ? c.isInstance(target) : target.name().equals(label)) {
                return i;
            }
        }
        return labels.length;
    }
}
