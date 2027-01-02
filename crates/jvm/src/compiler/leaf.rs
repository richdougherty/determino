//! Methods that a compiler has instructions of its own for, or a call that has to do with no memory of Java's. In the
//! machine they are called, but any load passes such a call, and a loop with one can load ahead of it. Seen on real JVMs:
//! a loop that waits for a plain field and calls one of these in each turn never ends.

use crate::jvm::flavour::Flavour;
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

/// Android's compiler has no barrier for these. They are native; what it has beside them are methods in Java, whose code
/// has to do with no memory either.
const ANDROIDS: [&str; 30] = [
    "java/lang/Float.floatToRawIntBits(",
    "java/lang/Float.intBitsToFloat(",
    "java/lang/Double.doubleToRawLongBits(",
    "java/lang/Double.longBitsToDouble(",
    "java/lang/Math.sqrt(",
    "java/lang/Math.sin(",
    "java/lang/Math.cos(",
    "java/lang/Math.tan(",
    "java/lang/Math.asin(",
    "java/lang/Math.acos(",
    "java/lang/Math.atan(",
    "java/lang/Math.atan2(",
    "java/lang/Math.sinh(",
    "java/lang/Math.cosh(",
    "java/lang/Math.tanh(",
    "java/lang/Math.exp(",
    "java/lang/Math.expm1(",
    "java/lang/Math.log(",
    "java/lang/Math.log10(",
    "java/lang/Math.pow(",
    "java/lang/Math.cbrt(",
    "java/lang/Math.hypot(",
    "java/lang/Math.ceil(",
    "java/lang/Math.floor(",
    "java/lang/Math.rint(",
    "java/lang/Math.nextAfter(",
    "java/lang/Math.fma(",
    "java/lang/Math.multiplyHigh(",
    "java/lang/Integer.reverse(",
    "java/lang/Long.reverse(",
];

/// Whether the call is of such a method. It ends in it: there is no other that it could come to.
pub(super) fn is_leaf(jvm: &Jvm, ins: Ins) -> bool {
    let (Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) | Ins::CallVirtual(_, m)) = ins else {
        return false;
    };
    let name = &jvm.methods[m as usize].name;
    let (both, own) = match jvm.flavour {
        Flavour::Art => (&[][..], &ANDROIDS[..]),
        _ if jvm.flavour.compiles_statements => (&BOTH[..], &OPENJ9S[..]),
        _ => (&BOTH[..], &HOTSPOTS[..]),
    };
    both.iter().chain(own).any(|n| name.starts_with(n))
}
