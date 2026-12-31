//! Methods that a compiler has instructions of its own for, or a call that has to do with no memory of Java's. In the
//! machine they are called, but any load passes such a call, and a loop with one can load ahead of it. Seen on real JVMs:
//! a loop that waits for a plain field and calls one of these in each turn never ends.

use crate::jvm::{Ins, Jvm};

const BOTH: [&str; 18] = [
    "java/lang/Object.getClass()",
    "java/lang/Class.isInstance(",
    "java/lang/Class.isArray()",
    "java/lang/Class.isPrimitive()",
    "java/lang/Float.floatToRawIntBits(",
    "java/lang/Float.intBitsToFloat(",
    "java/lang/Double.doubleToRawLongBits(",
    "java/lang/Double.longBitsToDouble(",
    "java/lang/Math.abs(D)",
    "java/lang/Math.sqrt(",
    "java/lang/StrictMath.sqrt(",
    "java/lang/Math.sin(",
    "java/lang/Math.cos(",
    "java/lang/Math.tan(",
    "java/lang/Math.log(",
    "java/lang/Math.log10(",
    "java/lang/Math.ceil(",
    "java/lang/Math.rint(",
];

const HOTSPOTS: [&str; 13] = [
    "java/lang/System.nanoTime()",
    "java/lang/System.currentTimeMillis()",
    "java/lang/Class.isAssignableFrom(",
    "java/lang/Class.isInterface()",
    "java/lang/Class.isHidden()",
    "java/lang/Class.getSuperclass()",
    "java/lang/Class.getModifiers()",
    "java/lang/Class.getComponentType()",
    "java/lang/Class.componentType()",
    "java/lang/Math.floor(",
    "java/lang/Math.exp(",
    "java/lang/Math.pow(",
    "java/lang/Math.fma(",
];

const OPENJ9S: [&str; 2] = ["java/lang/StrictMath.sin(", "java/lang/Math.atan2("];

/// Whether the call is of such a method. It ends in it: there is no other that it could come to.
pub(super) fn is_leaf(jvm: &Jvm, ins: Ins) -> bool {
    let (Ins::Call(m) | Ins::CallDirect(m) | Ins::CallVirtual(_, m)) = ins else { return false };
    let name = &jvm.methods[m as usize].name;
    let own = if jvm.flavour.compiles_statements() { &OPENJ9S[..] } else { &HOTSPOTS[..] };
    BOTH.iter().chain(own).any(|n| name.starts_with(n))
}
