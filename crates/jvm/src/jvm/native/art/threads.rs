//! Native methods of `Thread` that Android 17 has beside those of OpenJDK's.

use crate::jvm::native::files::{label, Code};
use crate::jvm::{If, Ins, Jvm};
use Ins::*;

/// The niceness that Linux gets for each of Java's priorities, from 1 on.
const NICENESS: [i64; 10] = [19, 16, 13, 10, 0, -2, -4, -5, -6, -8];

/// The priority that a niceness from -20 on is nearest to: how many of them in a row have 10, 9, 8 and so on.
const PRIORITIES: [(i64, i64); 9] = [(-6, 10), (-5, 9), (-4, 8), (-2, 7), (0, 6), (6, 5), (12, 4), (15, 3), (18, 2)];

impl Jvm {
    pub(super) fn art_thread_17(&mut self, method: &str) -> Option<Vec<Ins>> {
        let mut code = Code::new(&[]);
        Some(match method {
            "nicenessForPriority(I)I" => {
                for (n, niceness) in (0..).zip(NICENESS) {
                    code.add(&[Local(0), Const(n as i64 + 1), IfTwo(self::If::Ne, label(n))]);
                    code.add(&[Const(niceness), ReturnValue]).mark(n);
                }
                code.add(&[Const(0), ReturnValue]).end()
            }
            "priorityForNiceness(I)I" => {
                for (n, (below, priority)) in (0..).zip(PRIORITIES) {
                    code.add(&[Local(0), Const(below), IfTwo(self::If::Ge, label(n))]);
                    code.add(&[Const(priority), ReturnValue]).mark(n);
                }
                code.add(&[Const(1), ReturnValue]).end()
            }
            // Only for the scheduler, and every thread has its turn here by the script.
            "setPriority0(II)V" => vec![Return],
            "setNiceness0(I)I" => vec![Const(0), ReturnValue],
            _ => return None,
        })
    }
}
