//! Pipes.

use super::rules::{PipeRules, PAGE};
use super::*;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Pipe {
    /// Pages in order: where in each its bytes begin, and they. What is read from the beginning makes no room at the end.
    pub pages: VecDeque<(usize, VecDeque<u8>)>,
    /// How many open files read it, and write it.
    pub readers: u32,
    pub writers: u32,
}

impl Sockets {
    pub fn pipe(&mut self) -> u32 {
        let n = self.number();
        self.pipes.insert(n, Pipe { readers: 1, writers: 1, ..Pipe::default() });
        n
    }

    pub fn pipe_reads(&mut self, n: u32, max: usize) -> Outcome<Vec<u8>> {
        let p = self.pipes.get_mut(&n).expect("open");
        if p.pages.is_empty() && max > 0 {
            return Ok(if p.writers == 0 { Ok(vec![]) } else { Err(Waits(0)) });
        }
        let mut out = Vec::new();
        while let Some(page) = p.pages.front_mut().filter(|_| out.len() < max) {
            let of = page.1.len().min(max - out.len());
            out.extend(page.1.drain(..of));
            page.0 += of;
            if page.1.is_empty() {
                p.pages.pop_front();
            }
        }
        Ok(Ok(out))
    }

    /// `again`: it has waited, and doesn't look any more whether the last page has room.
    pub fn pipe_writes(&mut self, n: u32, bytes: &[u8], again: bool) -> Outcome<usize> {
        let rules = self.rules();
        let p = self.pipes.get_mut(&n).expect("open");
        if bytes.is_empty() {
            return Ok(Ok(0));
        }
        if p.readers == 0 {
            return Err("EPIPE");
        }
        let mut done = 0;
        let pages = match rules.pipe {
            PipeRules::Bytes { most, whole } => {
                let room = most - p.pages.iter().map(|p| p.1.len()).sum::<usize>();
                let fits = if bytes.len() <= whole && room < bytes.len() { 0 } else { room.min(bytes.len()) };
                if fits > 0 {
                    p.pages.push_back((0, bytes[..fits].iter().copied().collect()));
                }
                return Ok(if fits < bytes.len() { Err(Waits(fits)) } else { Ok(fits) });
            }
            PipeRules::Pages(n) => n,
        };
        let over = bytes.len() % PAGE;
        if let Some(last) = p.pages.back_mut().filter(|l| over > 0 && !again && l.0 + l.1.len() + over <= PAGE) {
            last.1.extend(&bytes[..over]);
            done = over;
        }
        while done < bytes.len() {
            if p.pages.len() >= pages {
                return Ok(Err(Waits(done)));
            }
            let of = PAGE.min(bytes.len() - done);
            p.pages.push_back((0, bytes[done..done + of].iter().copied().collect()));
            done += of;
        }
        Ok(Ok(done))
    }

    /// One open file less on one side of the pipe.
    pub fn pipe_closes(&mut self, n: u32, writes: bool) {
        let p = self.pipes.get_mut(&n).expect("open");
        *(if writes { &mut p.writers } else { &mut p.readers }) -= 1;
        if p.readers + p.writers == 0 {
            self.pipes.remove(&n);
        }
    }

    pub fn pipe_events(&self, n: u32, writes: bool) -> u32 {
        use events::*;
        let p = &self.pipes[&n];
        if writes {
            let room = match self.rules().pipe {
                PipeRules::Pages(n) => p.pages.len() < n,
                PipeRules::Bytes { most, whole } => p.pages.iter().map(|p| p.1.len()).sum::<usize>() + whole <= most,
            };
            (if room { OUT } else { 0 }) | if p.readers == 0 { ERROR } else { 0 }
        } else {
            (if p.pages.is_empty() { 0 } else { IN }) | if p.writers == 0 { GONE } else { 0 }
        }
    }
}
