//! A guest that isn't a JVM: a small assembler, read from the machine's disk. It is here to see whether the line
//! between a machine and what runs on it is in the right place.
//!
//! One instruction a line, `#` for a comment. Registers are `r0` to `r7`; an operand is a register or a number; a
//! place is a number or a name `x0`, `x1` ...
//!
//! ```text
//! label:   set r n   add r n   jnz r label   jmp label   exit
//! load r x   store x n   cas r x old new   fence   lock x   unlock x   spawn r label   join r
//! now r   wall r   until n (of the monotonic clock)
//! print text {r0} {msg}   send machine port text   recv port
//! ```

use crate::guest::{stop, Answer, Bytes, MonitorActor, Request, Stop};
use crate::memory::arm::Known;
use crate::memory::{Order, Swap, Swaps};
use determino_base::clock::{Clock, Deadline};
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Toy {
    pub path: String,
    /// The program's lines, once it has been read.
    lines: Vec<String>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Thread {
    /// The next line, once the program runs.
    at: usize,
    registers: [i64; 8],
    /// Of each, when it was known.
    known: [Known; 8],
    /// The packet last received.
    message: String,
    begin: Begin,
}

/// The first thread reads the program.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Begin {
    Open,
    Read(u32),
    Close(u32),
    Runs,
}

impl Toy {
    pub fn new(path: &str) -> Toy {
        Toy { path: path.into(), lines: Vec::new() }
    }

    pub fn place(&self, a: u64) -> Option<String> {
        Some(format!("x{}", a / 8))
    }

    fn label(&self, name: &str) -> Result<usize, Stop> {
        let found = self.lines.iter().position(|l| l.strip_suffix(':') == Some(name));
        found.ok_or_else(|| Stop(format!("a label {name} in the toy's program, which isn't there")))
    }
}

impl Thread {
    pub fn new(argument: Option<i64>) -> Thread {
        let (at, begin) = argument.map_or((0, Begin::Open), |a| (a as usize, Begin::Runs));
        Thread { at, registers: [0; 8], known: [Known::default(); 8], message: String::new(), begin }
    }

    pub fn shown(&self, toy: &Toy) -> String {
        let line = toy.lines.get(self.at).map_or("the end", |l| l);
        format!("  line {} \"{line}\", registers {:?}, message {:?}\n", self.at, self.registers, self.message)
    }

    fn register(&self, word: &str) -> Option<usize> {
        word.strip_prefix('r').and_then(|n| n.parse().ok()).filter(|n| *n < 8)
    }

    /// The load of this number, which was left open, is done.
    pub fn loaded(&mut self, number: u32, value: i64, known: Known) {
        for (r, k) in self.registers.iter_mut().zip(&mut self.known) {
            if k.open() == Some(number) {
                (*r, *k) = (value, known);
            }
        }
    }

    fn value(&self, word: &str) -> Result<i64, Stop> {
        let register = self.register(word).map(|n| self.registers[n]);
        register
            .or_else(|| word.trim_start_matches('x').parse().ok())
            .ok_or_else(|| Stop(format!("the toy's word \"{word}\"")))
    }

    fn filled(&self, text: &str) -> String {
        let mut out = text.replace("{msg}", &self.message);
        for (i, v) in self.registers.iter().enumerate() {
            out = out.replace(&format!("{{r{i}}}"), &v.to_string());
        }
        out
    }

    pub fn next(&self, toy: &Toy) -> Result<Request, Stop> {
        match self.begin {
            Begin::Open => {
                return Ok(Request::Open { path: Bytes::Own(toy.path.clone().into_bytes()), flags: 0, mode: 0 })
            }
            Begin::Read(fd) => return Ok(Request::Read { fd, max: 1 << 20, at: None }),
            Begin::Close(fd) => return Ok(Request::Close { fd }),
            Begin::Runs => {}
        }
        let Some(line) = toy.lines.get(self.at) else {
            return Ok(Request::Exit);
        };
        let w: Vec<&str> = line.split(' ').collect();
        let v = |i: usize| self.value(w.get(i).copied().unwrap_or(""));
        let known = |i: usize| w.get(i).and_then(|w| self.register(w)).map_or(Known::default(), |r| self.known[r]);
        // What a store stores, it may come to know later, and what is overwritten doesn't matter.
        let needs = |i: &usize| !matches!((w[0], i), ("store", 2) | ("load" | "cas" | "set", 1));
        if let Some(n) = (1..w.len()).filter(needs).find_map(|i| known(i).open()) {
            return Ok(Request::Loaded(n));
        }
        // Each of its places has eight bytes.
        let place = |i: usize| {
            v(i).and_then(|n| match u32::try_from(n) {
                Ok(n) => Ok(8 * n as u64),
                Err(_) => stop(format!("the toy's place {n}")),
            })
        };
        Ok(match w[0] {
            "load" => {
                Request::Load { at: place(2)?, size: 8, order: Order::Plain, base: 0, leads: false, address: known(2) }
            }
            "store" => {
                let (address, known) = (known(1), known(2));
                Request::Store { at: place(1)?, size: 8, value: v(2)?, order: Order::Plain, address, known }
            }
            "cas" => Request::Swap(Swap {
                at: place(2)?,
                size: 8,
                old: v(3)?,
                new: v(4)?,
                order: Swaps::Volatile,
                weak: false,
                tells: true,
                address: known(2),
                known: known(4),
            }),
            "fence" => Request::Fence,
            "lock" => Request::Lock(place(1)?),
            "unlock" => Request::Unlock(place(1)?, MonitorActor::Code),
            "spawn" => Request::Spawn(toy.label(w.get(2).copied().unwrap_or(""))? as i64),
            "join" => Request::Join(v(1)? as u32),
            "print" => Request::Write {
                fd: 1,
                bytes: Bytes::Own((self.filled(line.get(6..).unwrap_or("")) + "\n").into_bytes()),
                at: None,
            },
            "send" => {
                let text = line.splitn(4, ' ').nth(3).unwrap_or("");
                Request::Send {
                    machine: v(1)? as u32,
                    port: v(2)? as u32,
                    bytes: Bytes::Own(self.filled(text).into_bytes()),
                }
            }
            "recv" => Request::Receive { port: v(1)? as u32 },
            "now" => Request::Clock(Clock::Monotonic),
            "wall" => Request::Clock(Clock::Real),
            "until" => Request::Sleep(Deadline { clock: Clock::Monotonic, at: v(1)? }),
            "exit" => Request::Exit,
            "set" | "add" | "jnz" | "jmp" => Request::Own,
            l if l.ends_with(':') => Request::Own,
            _ => return stop(format!("the toy's instruction \"{line}\"")),
        })
    }

    pub fn done(&mut self, toy: &mut Toy, answer: Answer) -> Result<(), Stop> {
        match self.begin {
            Begin::Open => {
                self.begin = Begin::Read(answer.word()? as u32);
                return Ok(());
            }
            Begin::Read(fd) => {
                let text = String::from_utf8_lossy(&answer.bytes()?).into_owned();
                let lines = text.lines().map(|l| l.split('#').next().unwrap_or("").trim());
                toy.lines = lines.filter(|l| !l.is_empty()).map(String::from).collect();
                self.begin = Begin::Close(fd);
                return Ok(());
            }
            Begin::Close(_) => {
                self.begin = Begin::Runs;
                return Ok(());
            }
            Begin::Runs => {}
        }
        let w: Vec<&str> = toy.lines[self.at].split(' ').collect();
        let register = |i: usize| -> Result<usize, Stop> {
            let n = w.get(i).and_then(|w| w.strip_prefix('r')).and_then(|n| n.parse().ok()).filter(|n| *n < 8);
            n.ok_or_else(|| Stop(format!("the toy's instruction \"{}\"", w.join(" "))))
        };
        let mut at = self.at + 1;
        let of = |i: usize| w.get(i).and_then(|w| self.register(w)).map_or(Known::default(), |r| self.known[r]);
        match w[0] {
            "load" | "cas" => self.known[register(1)?] = answer.known(),
            "spawn" | "now" | "wall" => self.known[register(1)?] = Known::default(),
            "set" => self.known[register(1)?] = of(2),
            "add" => self.known[register(1)?] = of(1).and(of(2)),
            _ => {}
        }
        match w[0] {
            "cas" => {
                let old = self.value(w.get(3).copied().unwrap_or(""))?;
                self.registers[register(1)?] = (answer.word()? == old) as i64;
            }
            "load" | "spawn" | "now" | "wall" => self.registers[register(1)?] = answer.word()?,
            "recv" => self.message = String::from_utf8_lossy(&answer.bytes()?).into_owned(),
            "print" => drop(answer.word()?),
            "set" => self.registers[register(1)?] = self.value(w.get(2).copied().unwrap_or(""))?,
            "add" => {
                let r = register(1)?;
                self.registers[r] = self.registers[r].wrapping_add(self.value(w.get(2).copied().unwrap_or(""))?)
            }
            "jmp" => at = toy.label(w.get(1).copied().unwrap_or(""))?,
            "jnz" if self.registers[register(1)?] != 0 => at = toy.label(w.get(2).copied().unwrap_or(""))?,
            _ => {}
        }
        self.at = at;
        Ok(())
    }
}
