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
        Clocks { ahead, monotonic_grain: 1, real_grain: 1, timer_grain: 1 }
    }
}

/// A time as RFC 3339 writes it, such as `2028-02-29T23:59:50Z` or `2028-02-29T23:59:50.5+01:00`: in nanoseconds since 1970.
pub fn parse_time(text: &str) -> Result<i64, String> {
    time_of(text).ok_or_else(|| format!("{text:?} is not a time between 1970 and 2262 such as 2028-02-29T23:59:50Z"))
}

fn time_of(text: &str) -> Option<i64> {
    let number = |t: &str, digits: usize| {
        (t.len() == digits && t.bytes().all(|b| b.is_ascii_digit())).then(|| t.parse::<i64>().ok())?
    };
    let pair = |t: &str, most: i64| {
        let (hours, minutes) = t.split_once(':')?;
        let (hours, minutes) = (number(hours, 2)?, number(minutes, 2)?);
        (hours <= most && minutes < 60).then_some(hours * 60 + minutes)
    };
    let (date, rest) = text.split_once(['T', ' '])?;
    let mut parts = date.split('-');
    let (year, month, day) = (number(parts.next()?, 4)?, number(parts.next()?, 2)?, number(parts.next()?, 2)?);
    let is_leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    let days = match month {
        2 => 28 + is_leap as i64,
        4 | 6 | 9 | 11 => 30,
        1..=12 => 31,
        _ => return None,
    };
    if parts.next().is_some() || !(1..=days).contains(&day) {
        return None;
    }
    let (time, ahead) = match rest.strip_suffix('Z') {
        Some(time) => (time, 0),
        None => {
            let (time, offset) = rest.split_at(rest.rfind(['+', '-'])?);
            let minutes = pair(&offset[1..], 23)?;
            (time, if offset.starts_with('-') { -minutes } else { minutes })
        }
    };
    let (time, fraction) = time.split_once('.').map_or((time, None), |(t, f)| (t, Some(f)));
    let (minutes, seconds) = time.rsplit_once(':')?;
    let (minutes, seconds) = (pair(minutes, 23)?, number(seconds, 2).filter(|s| *s < 60)?);
    let nanoseconds = match fraction {
        None => 0,
        Some(f) if (1..=9).contains(&f.len()) => number(f, f.len())? * 10_i64.pow(9 - f.len() as u32),
        Some(_) => return None,
    };
    // Days since 1970, of years that begin in March, so that a leap day is a year's last.
    let (y, m) = if month > 2 { (year, month - 3) } else { (year - 1, month + 9) };
    let days = 365 * y + y / 4 - y / 100 + y / 400 + (153 * m + 2) / 5 + day - 1 - 719_468;
    let seconds = (days * 1440 + minutes - ahead) * 60 + seconds;
    seconds.checked_mul(SECOND as i64)?.checked_add(nanoseconds).filter(|n| *n >= 0)
}

fn up_to_a_multiple(n: i128, of: i64) -> i128 {
    let of = of.max(1) as i128;
    n.div_euclid(of) * of + if n.rem_euclid(of) > 0 { of } else { 0 }
}

impl Clocks {
    /// The monotonic clock when the counter is there, whatever a program is shown.
    fn exact(&self, c: &Counter, cycles: u64) -> i128 {
        cycles as i128 * SECOND / c.hertz as i128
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
        let end = (self.ends(d) * c.hertz as i128 + SECOND - 1).div_euclid(SECOND);
        u64::try_from((end - c.cycles as i128).max(0)).ok()
    }

    /// The machine starts again, and its wall clock says so much.
    pub fn restart(&mut self, c: &Counter, wall: i64) {
        self.ahead = wall - self.exact(c, c.cycles) as i64;
    }

    /// The wall clock jumps, forward or back. False: it can't go so far.
    pub fn set(&mut self, by: i64) -> bool {
        let to = self.ahead.checked_add(by);
        self.ahead = to.unwrap_or(self.ahead);
        to.is_some()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_time_is_read_as_rfc_3339_writes_it() {
        let at = |t| parse_time(t).map(|n| (n / 1_000_000_000, n % 1_000_000_000));
        assert_eq!(parse_time("2026-01-01T00:00:00Z"), Ok(BEGINNING));
        // By `date -u -d ... +%s`.
        assert_eq!(at("1970-01-01T00:00:00Z"), Ok((0, 0)));
        assert_eq!(at("2028-02-29T23:59:50Z"), Ok((1_835_481_590, 0)));
        assert_eq!(at("2100-03-01T00:00:00Z"), Ok((4_107_542_400, 0)));
        assert_eq!(at("2028-03-01T00:59:50.5+01:00"), Ok((1_835_481_590, 500_000_000)));
        assert_eq!(at("2028-02-29 18:59:50-05:00"), Ok((1_835_481_590, 0)));
        for wrong in [
            "",
            "2027-02-29T00:00:00Z",
            "2100-02-29T00:00:00Z",
            "2028-02-29",
            "2028-02-29T23:59:50",
            "2028-13-01T00:00:00Z",
            "2028-01-01T24:00:00Z",
            "2028-01-01T00:00:60Z",
            "2028-01-01T00:00:00.Z",
            "1969-12-31T23:59:59Z",
            "2300-01-01T00:00:00Z",
            "2028-1-1T00:00:00Z",
            "+028-01-01T00:00:00Z",
            "2028-01-01T00:00Z",
            "é",
        ] {
            assert!(parse_time(wrong).is_err(), "{wrong}");
        }
    }

    #[test]
    fn a_wait_ends_when_the_clock_says_so_whatever_the_counters_frequency() {
        let (mut c, k) = (Counter { hertz: 2_998_500_000, ..Counter::default() }, Clocks::default());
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
