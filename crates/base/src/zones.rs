//! Time zones as the variable `TZ` can spell them out (POSIX): `CET-1CEST,M3.5.0,M10.5.0/3`. Zones by name are the JDK's.

const HOUR: i64 = 3600;
const DAY: i64 = 24 * HOUR;

/// When one of the two changes comes, each year.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Day {
    /// Of the year, from 1 on; the 29th of February never counts.
    Of365(i64),
    /// Of the year, from 0 on, and it counts.
    Of366(i64),
    /// Month, week (5: the last), and day of the week from Sunday on.
    Week(i64, i64, i64),
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Zone {
    /// Seconds east of Greenwich.
    usual: i64,
    /// The same in summer; from when to when: the day, and the seconds from its start by the clock until then.
    summer: Option<(i64, [(Day, i64); 2])>,
}

struct Left<'a>(&'a str);

impl Left<'_> {
    fn takes(&mut self, c: char) -> bool {
        let rest = self.0.strip_prefix(c);
        self.0 = rest.unwrap_or(self.0);
        rest.is_some()
    }

    /// At least three letters, or anything between `<` and `>`.
    fn name(&mut self) -> Option<()> {
        if self.takes('<') {
            let end = self.0.find('>').filter(|n| *n >= 3)?;
            self.0 = &self.0[end + 1..];
            return Some(());
        }
        let end = self.0.find(|c: char| !c.is_ascii_alphabetic()).unwrap_or(self.0.len());
        self.0 = &self.0[end..];
        (end >= 3).then_some(())
    }

    fn number(&mut self, most: i64) -> Option<i64> {
        let end = self.0.find(|c: char| !c.is_ascii_digit()).unwrap_or(self.0.len());
        let n = self.0[..end].parse().ok().filter(|n| *n <= most)?;
        self.0 = &self.0[end..];
        Some(n)
    }

    /// `[+-]hours[:minutes[:seconds]]`, in seconds.
    fn time(&mut self, most_hours: i64) -> Option<i64> {
        let below = !self.takes('+') && self.takes('-');
        let mut all = self.number(most_hours)? * HOUR;
        for each in [60, 1] {
            if !self.takes(':') {
                break;
            }
            all += self.number(59)? * each;
        }
        Some(if below { -all } else { all })
    }

    fn change(&mut self) -> Option<(Day, i64)> {
        let day = if self.takes('J') {
            Day::Of365(self.number(365).filter(|n| *n > 0)?)
        } else if self.takes('M') {
            let mut part = |least: i64, most, ends| {
                let n = self.number(most).filter(|n| *n >= least)?;
                (ends || self.takes('.')).then_some(n)
            };
            Day::Week(part(1, 12, false)?, part(1, 5, false)?, part(0, 6, true)?)
        } else {
            Day::Of366(self.number(365)?)
        };
        let at = if self.takes('/') { self.time(167)? } else { 2 * HOUR };
        Some((day, at))
    }
}

/// Days from 1970 to this day of the calendar.
fn days(year: i64, month: i64, day: i64) -> i64 {
    // Years that begin in March, so that the odd day comes last.
    let (y, m) = if month > 2 { (year, month - 3) } else { (year - 1, month + 9) };
    365 * y + y.div_euclid(4) - y.div_euclid(100) + y.div_euclid(400) + (153 * m + 2) / 5 + day - 1 - 719_468
}

impl Day {
    /// Days from 1970 on.
    fn of(self, year: i64) -> i64 {
        let first = days(year, 1, 1);
        match self {
            Day::Of366(n) => first + n,
            Day::Of365(n) => first + n - 1 + (n > 59 && days(year, 3, 1) - first == 60) as i64,
            Day::Week(month, week, day) => {
                let first = days(year, month, 1);
                // The first of 1970 was a Thursday.
                let one = first + (day - (first + 4)).rem_euclid(7);
                let next = if month == 12 { days(year + 1, 1, 1) } else { days(year, month + 1, 1) };
                (0..week).rev().map(|n| one + 7 * n).find(|d| *d < next).expect("each day comes four times")
            }
        }
    }
}

impl Zone {
    /// None: it isn't such a one, and then the C library takes Greenwich's time.
    pub fn read(text: &str) -> Option<Zone> {
        let mut left = Left(text);
        left.name()?;
        let usual = -left.time(24)?;
        let has_summer = left.name().is_some();
        if !has_summer {
            return Some(Zone { usual, summer: None });
        }
        let at = if left.0.starts_with(['+', '-']) || left.0.starts_with(|c: char| c.is_ascii_digit()) {
            -left.time(24)?
        } else {
            usual + HOUR
        };
        // Those of the United States, if none are given.
        let mut changes = [(Day::Week(3, 2, 0), 2 * HOUR), (Day::Week(11, 1, 0), 2 * HOUR)];
        if left.takes(',') {
            let first = left.change()?;
            changes = [first, left.takes(',').then(|| left.change())??];
        }
        Some(Zone { usual, summer: Some((at, changes)) })
    }

    /// Both offsets in seconds, that in summer last.
    pub fn offsets(&self) -> [i64; 2] {
        [self.usual, self.summer.map_or(self.usual, |s| s.0)]
    }

    /// Whether it is summer time so many seconds after 1970.
    pub fn is_summer(&self, now: i64) -> bool {
        let Some((summer, [begins, ends])) = self.summer else { return false };
        let year = 1970 + (now + self.usual).div_euclid(DAY) * 400 / 146_097;
        // The division can be a day off at a year's end.
        let year = (year - 1..=year + 1).rev().find(|y| days(*y, 1, 1) * DAY <= now + self.usual).unwrap_or(year);
        let begin = begins.0.of(year) * DAY + begins.1 - self.usual;
        let end = ends.0.of(year) * DAY + ends.1 - summer;
        if begin <= end {
            (begin..end).contains(&now)
        } else {
            !(end..begin).contains(&now)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_zone_that_is_spelled_out_changes_when_its_rules_say() {
        let at = |y, m, d, h: i64| days(y, m, d) * DAY + h * HOUR;
        let paris = Zone::read("CET-1CEST,M3.5.0,M10.5.0/3").unwrap();
        assert_eq!(paris.offsets(), [3600, 7200]);
        // In 2026 on the 29th of March and the 25th of October, at one o'clock in Greenwich both times.
        let changes = [at(2026, 3, 29, 1), at(2026, 10, 25, 1)];
        assert_eq!(changes.map(|c| paris.is_summer(c)), [true, false]);
        assert_eq!(changes.map(|c| paris.is_summer(c - 1)), [false, true]);
        let south = Zone::read("NZST-12NZDT,M9.5.0,M4.1.0/3").unwrap();
        assert!(south.is_summer(at(2026, 1, 1, 0)) && !south.is_summer(at(2026, 7, 1, 0)));
        let america = Zone::read("EST5EDT").unwrap();
        assert!(america.is_summer(at(2026, 3, 8, 7)) && !america.is_summer(at(2026, 3, 8, 7) - 1));
        // The 60th day is the first of March, or the 29th of February if that counts.
        let days = |text: &str| Zone::read(text).unwrap();
        assert!(!days("AAA0BBB,J60/0,J61/0").is_summer(at(2024, 2, 29, 5)));
        assert!(days("AAA0BBB,59/0,60/0").is_summer(at(2024, 2, 29, 5)));
        assert_eq!(days("<+0545>-5:45").offsets(), [20700; 2]);
        for wrong in ["", "A3", "ABC", "ABC-", "ABC25", "<AB3", "AAA3BBB,M13.1.0,M4.1.0"] {
            assert_eq!(Zone::read(wrong), None, "{wrong}");
        }
    }
}
