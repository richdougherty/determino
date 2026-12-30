//! How long a link takes, by its latency and its bandwidth: what was sent over it can arrive once that time has gone by on
//! the clock of the machine that sent it. When that is stands beside what was sent, so a change of the link is for what is sent from then on.

use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// Of what goes through a queue: how many of the things in it, and when they can come out, the first first. What isn't
/// counted here was sent over a link without latency, and is held back by nothing but what stands before it.
#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Due(VecDeque<(usize, i64)>);

impl Due {
    /// So many are in the queue: those that came last can come out then.
    pub fn stamp(&mut self, length: usize, at: i64) {
        // What never went out was taken back from the end.
        while let Some(more) = self.count().checked_sub(length).filter(|n| *n > 0) {
            let last = self.0.back_mut().expect("some are counted");
            last.0 -= last.0.min(more);
            if last.0 == 0 {
                self.0.pop_back();
            }
        }
        let new = length - self.count();
        match self.0.back_mut() {
            _ if new == 0 => {}
            Some(last) if last.1 == at => last.0 += new,
            _ => self.0.push_back((new, at)),
        }
    }

    pub fn count(&self) -> usize {
        self.0.iter().map(|(n, _)| n).sum()
    }

    /// How many of those in the queue can come out by now.
    pub fn ready(&self, length: usize, now: i64) -> usize {
        let mut n = 0;
        for (count, at) in &self.0 {
            if *at > now {
                return n.min(length);
            }
            n += count;
        }
        length
    }

    /// When the first can come out, if that was said.
    pub fn first(&self) -> Option<i64> {
        self.0.front().map(|(_, at)| *at)
    }

    /// The first ones came out.
    pub fn took(&mut self, mut n: usize) {
        while let Some(first) = self.0.front_mut().filter(|_| n > 0) {
            let of = n.min(first.0);
            (first.0, n) = (first.0 - of, n - of);
            if first.0 == 0 {
                self.0.pop_front();
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::Due;

    #[test]
    fn what_was_sent_first_comes_out_first_and_each_at_its_time() {
        let mut due = Due::default();
        assert_eq!(due.ready(3, 0), 3, "nothing was said of these");
        due.stamp(3, 10);
        due.stamp(5, 7);
        assert_eq!(
            (due.ready(5, 7), due.ready(5, 9), due.ready(5, 10)),
            (0, 0, 5),
            "the last two are behind the others"
        );
        due.stamp(6, 20);
        assert_eq!(due.ready(6, 10), 5);
        due.took(4);
        assert_eq!((due.first(), due.ready(2, 10)), (Some(7), 1));
        due.stamp(1, 30);
        assert_eq!(due.ready(1, 10), 1, "the one of 20 was taken back");
        due.took(1);
        assert_eq!(due, Due::default());
    }
}
