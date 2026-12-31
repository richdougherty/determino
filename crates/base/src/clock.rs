//! Time, a layer at a time. The processor counts cycles since it was switched on, and that only goes forward. The
//! kernel makes its two clocks from the counter: the monotonic one, whose rate it may correct but which never jumps
//! or goes back, and the wall clock, which can be set to anything. A program sees a clock only as finely as the
//! kernel shows it, and a wait ends only when one of the kernel's timers goes off.
//!
//! Nothing here moves by itself: `Step::Tick` does it, or the processor's `pace`.
//! Simple: a machine has one counter, not one for each core.

use serde::{Deserialize, Serialize};

const SECOND: i128 = 1_000_000_000;

/// The hardware's.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Counter {
    /// Cycles since the machine was switched on.
    pub cycles: u64,
    pub hertz: u64,
    /// How many go by in each step that one of the machine's threads takes. 0: time stands still until a tick.
    pub pace: u64,
    /// It goes by itself, as a clock outside does.
    pub is_set: bool,
}

impl Counter {
    /// How far it goes in so many nanoseconds.
    pub fn cycles_of(&self, nanoseconds: u64) -> u64 {
        (nanoseconds as u128 * self.hertz as u128 / 1_000_000_000).min(u64::MAX as u128) as u64
    }

    /// So many steps were done.
    pub fn goes_by(&mut self, cycles: u64) {
        if !self.is_set {
            self.cycles = self.cycles.saturating_add(cycles);
        }
    }

    /// What it says so many nanoseconds from now.
    pub fn after(&self, time: u64) -> u64 {
        let more = time as u128 * self.hertz as u128 / SECOND as u128;
        self.cycles.saturating_add(u64::try_from(more).unwrap_or(u64::MAX))
    }
}

/// The kernel's.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Clock {
    /// Since about the machine's start (POSIX: CLOCK_MONOTONIC).
    Monotonic,
    /// Since 1970 (CLOCK_REALTIME).
    Real,
}

/// Until when a thread waits, in the nanoseconds of one of the clocks.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Deadline {
    pub clock: Clock,
    pub at: i64,
}

/// What the kernel keeps to make its clocks from the counter.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Clocks {
    /// When the rate was last changed: the counter and the monotonic clock.
    pub since: (u64, i64),
    /// By how many billionths the kernel makes the counter go faster (NTP does that to correct it).
    pub faster: i64,
    /// What the wall clock is ahead of the monotonic one.
    pub ahead: i64,
    /// A clock is read in whole multiples of so many nanoseconds.
    pub monotonic_grain: i64,
    pub real_grain: i64,
    /// Waits end only at whole multiples of so many nanoseconds.
    pub timer_grain: i64,
}

impl Default for Counter {
    /// A second after the start.
    fn default() -> Counter {
        Counter { cycles: 1_000_000_000, hertz: 1_000_000_000, pace: 0, is_set: false }
    }
}

/// Where a machine's wall clock begins, in nanoseconds since 1970: at the start of 2026.
pub const BEGINNING: i64 = 1_767_225_600 * SECOND as i64;

impl Default for Clocks {
    /// To the nanosecond, as Linux on a recent processor, and at the start of 2026.
    fn default() -> Clocks {
        let ahead = BEGINNING - SECOND as i64;
        Clocks { since: (0, 0), faster: 0, ahead, monotonic_grain: 1, real_grain: 1, timer_grain: 1 }
    }
}

fn up_to_a_multiple(n: i128, of: i64) -> i128 {
    let of = of.max(1) as i128;
    n.div_euclid(of) * of + if n.rem_euclid(of) > 0 { of } else { 0 }
}

impl Clocks {
    /// The monotonic clock when the counter is there, whatever a program is shown.
    fn exact(&self, c: &Counter, cycles: u64) -> i128 {
        let gone = cycles as i128 - self.since.0 as i128;
        self.since.1 as i128 + gone * (SECOND + self.faster as i128) / c.hertz as i128
    }

    pub fn read(&self, c: &Counter, clock: Clock) -> i64 {
        let (n, grain) = match clock {
            Clock::Monotonic => (self.exact(c, c.cycles), self.monotonic_grain),
            Clock::Real => (self.exact(c, c.cycles) + self.ahead as i128, self.real_grain),
        };
        let grain = grain.max(1) as i128;
        (n.div_euclid(grain) * grain).clamp(i64::MIN as i128, i64::MAX as i128) as i64
    }

    /// The monotonic time when the wait ends: once the clock reads as late as that, at the timer's next multiple.
    fn ends(&self, d: Deadline) -> i128 {
        let at = match d.clock {
            Clock::Monotonic => up_to_a_multiple(d.at as i128, self.monotonic_grain),
            Clock::Real => up_to_a_multiple(d.at as i128, self.real_grain) - self.ahead as i128,
        };
        up_to_a_multiple(at, self.timer_grain)
    }

    pub fn reached(&self, c: &Counter, d: Deadline) -> bool {
        self.exact(c, c.cycles) >= self.ends(d)
    }

    /// The fewest cycles until it is reached; none if the counter doesn't go so far.
    pub fn left(&self, c: &Counter, d: Deadline) -> Option<u64> {
        let more = self.ends(d) - self.since.1 as i128;
        let speed = SECOND + self.faster as i128;
        let gone = (more * c.hertz as i128 + speed - 1).div_euclid(speed);
        u64::try_from((self.since.0 as i128 + gone - c.cycles as i128).max(0)).ok()
    }

    /// The machine starts again, and its wall clock says so much.
    pub fn restart(&mut self, c: &Counter, wall: i64) {
        (self.since, self.faster, self.ahead) = ((0, 0), 0, 0);
        self.ahead = wall - self.exact(c, c.cycles) as i64;
    }

    /// The wall clock jumps, forward or back. False: it can't go so far.
    pub fn set(&mut self, by: i64) -> bool {
        let to = self.ahead.checked_add(by);
        self.ahead = to.unwrap_or(self.ahead);
        to.is_some()
    }

    /// From now on both clocks go so many billionths faster than the counter, or slower; neither jumps. False: Linux
    /// doesn't let anyone ask for more than a tenth.
    pub fn slew(&mut self, c: &Counter, billionths: i64) -> bool {
        if billionths.unsigned_abs() > SECOND as u64 / 10 {
            return false;
        }
        self.since = (c.cycles, self.exact(c, c.cycles) as i64);
        self.faster = billionths;
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_changed_rate_makes_no_jump_and_a_wait_ends_when_the_clock_says_so() {
        let (mut c, mut k) = (Counter { hertz: 3_000_000_000, ..Counter::default() }, Clocks::default());
        let before = k.read(&c, Clock::Monotonic);
        assert!(k.slew(&c, -500_000));
        assert_eq!(k.read(&c, Clock::Monotonic), before);
        for clock in [Clock::Monotonic, Clock::Real] {
            for after in [0, 1, 2, 7, 1_000_000_007] {
                let d = Deadline { clock, at: k.read(&c, clock) + after };
                let left = k.left(&c, d).unwrap();
                c.cycles += left;
                assert!(k.reached(&c, d) && k.read(&c, clock) >= d.at);
                if left > 0 {
                    c.cycles -= 1;
                    assert!(!k.reached(&c, d));
                }
            }
        }
        // A second of the counter's is half a millisecond less of the clock's.
        let before = k.read(&c, Clock::Monotonic);
        c.cycles += c.hertz;
        assert!((k.read(&c, Clock::Monotonic) - before - 999_500_000).abs() <= 1);
        assert!(!k.slew(&c, 100_000_001));
    }

    #[test]
    fn a_wait_ends_at_the_timers_next_multiple_and_a_coarse_clock_stands_between_its_own() {
        let mut c = Counter::default();
        let k = Clocks { monotonic_grain: 1_000, timer_grain: 4_000, ..Clocks::default() };
        let start = k.read(&c, Clock::Monotonic);
        assert_eq!(k.left(&c, Deadline { clock: Clock::Monotonic, at: start + 1 }), Some(4_000));
        c.cycles += 999;
        assert_eq!(k.read(&c, Clock::Monotonic), start);
        c.cycles += 1;
        assert_eq!(k.read(&c, Clock::Monotonic), start + 1_000);
    }
}
