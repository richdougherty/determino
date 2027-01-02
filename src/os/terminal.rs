//! The terminal that a machine's console can be: its size, its modes by the names that `stty` has for them, and what
//! becomes of a typed key before a program reads it. Modes, numbers and output are those of Linux and of GNU coreutils 9.4,
//! compared with a pseudoterminal; see `stty(1)` and `termios(3)`.

use super::{Machine, Thing};
use crate::disk::Error;
use crate::guest::{Request, Stop, TYPED_IS_GONE};
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

pub(crate) const SIGINT: i32 = 2;
pub(crate) const SIGQUIT: i32 = 3;
pub(crate) const SIGWINCH: i32 = 28;

/// The names of its device.
const NAMES: [&str; 2] = ["/dev/pts/0", "/dev/tty"];

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Terminal {
    pub columns: u16,
    pub rows: u16,
    /// Of input, output, the line, and what the kernel does itself, as `struct termios` has them.
    modes: [u32; 4],
    characters: [u8; CHARACTERS.len()],
    /// How long each line is that was typed whole and not read yet. What was typed after them can still be changed.
    lines: VecDeque<usize>,
}

const INPUT: usize = 0;
const OUTPUT: usize = 1;
const LINE: usize = 2;
const LOCAL: usize = 3;

/// In the order in which `stty -a` prints them: the group, the name, the bit.
const FLAGS: [(usize, &str, u32); 44] = [
    (LINE, "parenb", 0x100),
    (LINE, "parodd", 0x200),
    (LINE, "cmspar", 0x4000_0000),
    (LINE, "cs8", 0x30),
    (LINE, "hupcl", 0x400),
    (LINE, "cstopb", 0x40),
    (LINE, "cread", 0x80),
    (LINE, "clocal", 0x800),
    (LINE, "crtscts", 0x8000_0000),
    (INPUT, "ignbrk", 0x1),
    (INPUT, "brkint", 0x2),
    (INPUT, "ignpar", 0x4),
    (INPUT, "parmrk", 0x8),
    (INPUT, "inpck", 0x10),
    (INPUT, "istrip", 0x20),
    (INPUT, "inlcr", 0x40),
    (INPUT, "igncr", 0x80),
    (INPUT, "icrnl", 0x100),
    (INPUT, "ixon", 0x400),
    (INPUT, "ixoff", 0x1000),
    (INPUT, "iuclc", 0x200),
    (INPUT, "ixany", 0x800),
    (INPUT, "imaxbel", 0x2000),
    (INPUT, "iutf8", 0x4000),
    (OUTPUT, "opost", 0x1),
    (OUTPUT, "olcuc", 0x2),
    (OUTPUT, "ocrnl", 0x8),
    (OUTPUT, "onlcr", 0x4),
    (OUTPUT, "onocr", 0x10),
    (OUTPUT, "onlret", 0x20),
    (LOCAL, "isig", 0x1),
    (LOCAL, "icanon", 0x2),
    (LOCAL, "iexten", 0x8000),
    (LOCAL, "echo", 0x8),
    (LOCAL, "echoe", 0x10),
    (LOCAL, "echok", 0x20),
    (LOCAL, "echonl", 0x40),
    (LOCAL, "noflsh", 0x80),
    (LOCAL, "xcase", 0x4),
    (LOCAL, "tostop", 0x100),
    (LOCAL, "echoprt", 0x400),
    (LOCAL, "echoctl", 0x200),
    (LOCAL, "echoke", 0x800),
    (LOCAL, "flusho", 0x1000),
];

/// In the order of `stty -a`: the name, its place in `c_cc`, and what it is at first.
const CHARACTERS: [(&str, usize, u8); 17] = [
    ("intr", 0, 3),
    ("quit", 1, 0x1c),
    ("erase", 2, 0x7f),
    ("kill", 3, 0x15),
    ("eof", 4, 4),
    ("eol", 11, 0),
    ("eol2", 16, 0),
    ("swtch", 7, 0),
    ("start", 8, 0x11),
    ("stop", 9, 0x13),
    ("susp", 10, 0x1a),
    ("rprnt", 12, 0x12),
    ("werase", 14, 0x17),
    ("lnext", 15, 0x16),
    ("discard", 13, 0xf),
    ("min", 6, 1),
    ("time", 5, 0),
];

/// How many characters `stty -g` prints.
const SAVED: usize = 32;

/// What a command prints and its status.
struct Told {
    out: String,
    error: String,
    status: i32,
}

impl Told {
    fn out(out: String) -> Told {
        Told { out, error: String::new(), status: 0 }
    }

    fn error(error: String) -> Told {
        Told { out: String::new(), error, status: 1 }
    }
}

/// What a typed key asks for.
enum Asks {
    Nothing,
    Signal(i32),
}

impl Terminal {
    pub(super) fn new(columns: u16, rows: u16) -> Terminal {
        let characters = CHARACTERS.map(|c| c.2);
        Terminal { columns, rows, modes: [0x4500, 0x5, 0xbf, 0x8a3b], characters, lines: VecDeque::new() }
    }

    pub fn has(&self, flag: &str) -> bool {
        FLAGS.iter().find(|f| f.1 == flag).is_some_and(|f| self.modes[f.0] & f.2 == f.2)
    }

    /// The flags that are on, by the names that `stty` has for them.
    pub fn modes(&self) -> Vec<&'static str> {
        FLAGS.iter().map(|f| f.1).filter(|f| self.has(f)).collect()
    }

    fn set(&mut self, flag: &str, on: bool) -> bool {
        let Some(f) = FLAGS.iter().find(|f| f.1 == flag) else { return false };
        self.modes[f.0] = if on { self.modes[f.0] | f.2 } else { self.modes[f.0] & !f.2 };
        true
    }

    fn character(&self, name: &str) -> u8 {
        self.characters[CHARACTERS.iter().position(|c| c.0 == name).expect("it has a name")]
    }

    /// Whether this byte is that special character. One that is undefined is none.
    fn is(&self, byte: u8, name: &str) -> bool {
        byte != 0 && self.character(name) == byte
    }

    /// How many bytes a read can have now.
    pub(crate) fn available(&self, typed: usize) -> usize {
        if self.has("icanon") {
            self.lines.iter().sum()
        } else {
            typed
        }
    }

    /// Whether a read comes back now with what was typed. Simple: the time between two bytes isn't looked at.
    pub(crate) fn is_readable(&self, typed: usize, max: usize) -> bool {
        if self.has("icanon") {
            !self.lines.is_empty()
        } else {
            typed >= (self.character("min") as usize).min(max)
                && (typed > 0 || self.character("time") == 0 || self.character("min") > 0)
        }
    }

    /// For how many nanoseconds a read waits that comes back without a byte then.
    pub(crate) fn patience(&self) -> Option<u64> {
        let gives_up = !self.has("icanon") && self.character("min") == 0 && self.character("time") > 0;
        gives_up.then(|| self.character("time") as u64 * 100_000_000)
    }

    pub(crate) fn read(&mut self, typed: &mut VecDeque<u8>, max: usize) -> Vec<u8> {
        if !self.has("icanon") {
            return typed.drain(..max.min(typed.len())).collect();
        }
        let Some(line) = self.lines.pop_front() else { return vec![] };
        if line > max {
            self.lines.push_front(line - max);
        }
        typed.drain(..max.min(line)).collect()
    }

    /// A key, or a byte of one: it goes to what can be read, does something to the line, or is a signal.
    fn takes(&mut self, byte: u8, typed: &mut VecDeque<u8>, screen: &mut Vec<u8>) -> Asks {
        let byte = match byte {
            b'\r' if self.has("igncr") => return Asks::Nothing,
            b'\r' if self.has("icrnl") => b'\n',
            b'\n' if self.has("inlcr") => b'\r',
            b => b,
        };
        if self.has("isig") {
            let signals = [("intr", SIGINT), ("quit", SIGQUIT)];
            if let Some((_, signal)) = signals.into_iter().find(|(name, _)| self.is(byte, name)) {
                if !self.has("noflsh") {
                    typed.clear();
                    self.lines.clear();
                }
                self.echoes(byte, screen);
                return Asks::Signal(signal);
            }
            // Simple: no program is stopped and goes on later.
            if self.is(byte, "susp") {
                return Asks::Nothing;
            }
        }
        // Simple: output isn't held up.
        if self.has("ixon") && (self.is(byte, "start") || self.is(byte, "stop")) {
            return Asks::Nothing;
        }
        if !self.has("icanon") {
            typed.push_back(byte);
            self.echoes(byte, screen);
            return Asks::Nothing;
        }
        let begins = self.lines.iter().sum::<usize>();
        if self.is(byte, "erase") {
            self.erases(typed, begins, screen);
        } else if self.is(byte, "kill") {
            while typed.len() > begins {
                self.erases(typed, begins, screen);
            }
        } else if self.is(byte, "werase") && self.has("iexten") {
            while typed.len() > begins && typed.back() == Some(&b' ') {
                self.erases(typed, begins, screen);
            }
            while typed.len() > begins && typed.back() != Some(&b' ') {
                self.erases(typed, begins, screen);
            }
        } else if self.is(byte, "eof") {
            self.lines.push_back(typed.len() - begins);
        } else {
            typed.push_back(byte);
            if byte == b'\n' || self.is(byte, "eol") || self.is(byte, "eol2") {
                self.lines.push_back(typed.len() - begins);
            }
            self.echoes(byte, screen);
        }
        Asks::Nothing
    }

    fn echoes(&self, byte: u8, screen: &mut Vec<u8>) {
        if !self.has("echo") {
            if byte == b'\n' && self.has("echonl") && self.has("icanon") {
                screen.push(byte);
            }
        } else if (byte < 32 && !matches!(byte, b'\n' | b'\t') || byte == 127) && self.has("echoctl") {
            screen.extend([b'^', byte ^ 0x40]);
        } else {
            screen.push(byte);
        }
    }

    /// The last letter of the line that is being typed goes, also from the screen.
    fn erases(&self, typed: &mut VecDeque<u8>, begins: usize, screen: &mut Vec<u8>) {
        if typed.len() <= begins {
            return;
        }
        let mut last = typed.pop_back().expect("it is longer");
        while self.has("iutf8") && last & 0xc0 == 0x80 && typed.len() > begins {
            last = typed.pop_back().expect("it is longer");
        }
        if self.has("echo") && self.has("echoe") {
            // Simple: every letter is one column wide.
            let wide = if last < 32 || last == 127 { 2 } else { 1 };
            (0..wide).for_each(|_| screen.extend(b"\x08 \x08"));
        }
    }

    /// Does what the words ask of it, as `stty` does.
    fn stty(&mut self, words: &[&str], typed: usize) -> Told {
        let was_a_line = self.has("icanon");
        let told = self.sets(words);
        self.changed(was_a_line, typed);
        told
    }

    /// What was typed is one line for a program that begins to read lines.
    fn changed(&mut self, was_a_line: bool, typed: usize) {
        if self.has("icanon") != was_a_line {
            self.lines.clear();
            if !was_a_line && typed > 0 {
                self.lines.push_back(typed);
            }
        }
    }

    fn sets(&mut self, words: &[&str]) -> Told {
        let mut words = words.iter();
        if words.len() == 0 {
            return Told::out(self.differs());
        }
        let mut out = String::new();
        while let Some(word) = words.next() {
            let (name, on) = word.strip_prefix('-').map_or((*word, true), |n| (n, false));
            let wrong = |w: &str| {
                Told::error(format!("stty: invalid argument '{w}'\nTry 'stty --help' for more information.\n"))
            };
            let lacks = || {
                Told::error(format!("stty: missing argument to '{word}'\nTry 'stty --help' for more information.\n"))
            };
            match *word {
                "-a" | "--all" => out += &self.all(),
                "-g" | "--save" => out += &self.saved(),
                "size" => out += &format!("{} {}\n", self.rows, self.columns),
                "speed" => out += "38400\n",
                "raw" | "-cooked" => {
                    self.modes[INPUT] = 0;
                    ["opost", "isig", "icanon", "xcase"].iter().for_each(|f| _ = self.set(f, false));
                    self.puts("min", 1);
                    self.puts("time", 0);
                }
                "cooked" | "-raw" => {
                    let on = ["brkint", "ignpar", "istrip", "icrnl", "ixon", "opost", "isig", "icanon"];
                    on.iter().for_each(|f| _ = self.set(f, true));
                }
                "cbreak" | "-cbreak" => _ = self.set("icanon", !on),
                "sane" => {
                    let sane = Terminal::sane();
                    (self.modes, self.characters) = (
                        [sane.modes[INPUT] | self.modes[INPUT] & 0x400, sane.modes[1], self.modes[LINE], sane.modes[3]],
                        sane.characters,
                    );
                }
                "rows" | "cols" | "columns" | "min" | "time" => {
                    let Some(n) = words.next() else { return lacks() };
                    let Ok(n) = n.parse::<u16>() else {
                        return Told::error(format!("stty: invalid integer argument: '{n}'\n"));
                    };
                    match (*word, u8::try_from(n)) {
                        ("rows", _) => self.rows = n,
                        ("min" | "time", Ok(n)) => self.puts(word, n),
                        ("min" | "time", _) => {
                            return Told::error(format!(
                                "stty: invalid integer argument: '{n}': Numerical result out of range\n"
                            ));
                        }
                        _ => self.columns = n,
                    }
                }
                _ if self.set(name, on) => {}
                _ if CHARACTERS.iter().any(|c| c.0 == *word) => {
                    let Some(c) = words.next() else { return lacks() };
                    let byte = match c.as_bytes() {
                        b"undef" | b"^-" | b"" => 0,
                        [c] => *c,
                        b"^?" => 0x7f,
                        [b'^', c] => c.to_ascii_uppercase() ^ 0x40,
                        _ => match c.parse() {
                            Ok(n) => n,
                            Err(_) => return Told::error(format!("stty: invalid integer argument: '{c}'\n")),
                        },
                    };
                    self.puts(word, byte);
                }
                _ if self.restores(word) => {}
                _ => return wrong(word),
            }
        }
        Told::out(out)
    }

    fn puts(&mut self, character: &str, to: u8) {
        let at = CHARACTERS.iter().position(|c| c.0 == character).expect("it has a name");
        self.characters[at] = to;
    }

    /// What `stty sane` makes of it.
    fn sane() -> Terminal {
        Terminal { modes: [0x2102, 0x5, 0xbf, 0x8a3b], ..Terminal::new(0, 0) }
    }

    fn saved(&self) -> String {
        let mut places = [0; SAVED];
        for (c, byte) in CHARACTERS.iter().zip(self.characters) {
            places[c.1] = byte;
        }
        let all = self.modes.into_iter().chain(places.map(u32::from));
        all.map(|n| format!("{n:x}")).collect::<Vec<_>>().join(":") + "\n"
    }

    fn restores(&mut self, saved: &str) -> bool {
        let numbers: Option<Vec<_>> = saved.split(':').map(|n| u32::from_str_radix(n, 16).ok()).collect();
        let Some(numbers) = numbers.filter(|n| n.len() == 4 + SAVED) else { return false };
        self.modes.copy_from_slice(&numbers[..4]);
        self.characters = CHARACTERS.map(|c| numbers[4 + c.1] as u8);
        true
    }

    /// What stands in `struct termios` behind so many bytes, and from 60 on in `struct winsize`: as on x86, Arm and most others.
    fn at(&self, place: u8) -> u32 {
        const SPEED: u32 = 0xf;
        match place {
            0 | 4 | 8 | 12 => self.modes[place as usize / 4],
            17..=48 => {
                let at = CHARACTERS.iter().position(|c| c.1 == place as usize - 17);
                at.map_or(0, |at| self.characters[at] as u32)
            }
            52 | 56 => SPEED,
            60 => self.rows as u32,
            62 => self.columns as u32,
            _ => 0,
        }
    }

    fn puts_at(&mut self, place: u8, to: u32) {
        match place {
            0 | 4 | 8 | 12 => self.modes[place as usize / 4] = to,
            17..=48 => {
                if let Some(at) = CHARACTERS.iter().position(|c| c.1 == place as usize - 17) {
                    self.characters[at] = to as u8;
                }
            }
            60 => self.rows = to as u16,
            62 => self.columns = to as u16,
            // Simple: the speed is always the same.
            _ => {}
        }
    }

    fn flags(&self, group: usize) -> impl Iterator<Item = (String, bool)> + '_ {
        FLAGS.iter().filter(move |f| f.0 == group).map(|f| {
            let on = self.has(f.1);
            (format!("{}{}", if on { "" } else { "-" }, f.1), on)
        })
    }

    fn all(&self) -> String {
        let first = [
            "speed 38400 baud;".into(),
            format!("rows {};", self.rows),
            format!("columns {};", self.columns),
            "line = 0;".into(),
        ];
        let mut out = lines(first.into());
        let number = |name: &str| matches!(name, "min" | "time");
        let characters = CHARACTERS.iter().zip(self.characters);
        let shown =
            characters.map(
                |(c, b)| if number(c.0) { format!("{} = {b};", c.0) } else { format!("{} = {};", c.0, visible(b)) },
            );
        out += &lines(shown.collect());
        for group in [LINE, INPUT, OUTPUT, LOCAL] {
            let mut words: Vec<_> = self.flags(group).map(|f| f.0).collect();
            match group {
                OUTPUT => {
                    words.extend(["-ofill", "-ofdel", "nl0", "cr0", "tab0", "bs0", "vt0", "ff0"].map(String::from))
                }
                LOCAL => words.push("-extproc".into()),
                _ => {}
            }
            out += &lines(words);
        }
        out
    }

    /// What isn't as `sane` leaves it. Of `ixon` it says nothing.
    fn differs(&self) -> String {
        let sane = Terminal::sane();
        let mut out = "speed 38400 baud; line = 0;\n".to_string();
        let characters =
            CHARACTERS.iter().zip(self.characters).filter(|(c, b)| c.2 != *b && !matches!(c.0, "min" | "time"));
        let mut groups = vec![characters.map(|(c, b)| format!("{} = {};", c.0, visible(b))).collect::<Vec<_>>()];
        for group in [LINE, INPUT, OUTPUT, LOCAL] {
            groups.push(
                self.flags(group)
                    .zip(sane.flags(group))
                    .filter(|(a, b)| a != b && !a.0.ends_with("ixon"))
                    .map(|(a, _)| a.0)
                    .collect(),
            );
        }

        groups.into_iter().filter(|g| !g.is_empty()).for_each(|g| out += &lines(g));
        out
    }
}

/// A character as `stty` writes it.
fn visible(c: u8) -> String {
    match c {
        0 => "<undef>".into(),
        128.. => format!("M-{}", visible(c - 128)),
        127 => "^?".into(),
        1..32 => format!("^{}", (c ^ 0x40) as char),
        c => (c as char).to_string(),
    }
}

/// The words in lines of 80 columns. Simple: also where a wider or narrower terminal shows them.
fn lines(words: Vec<String>) -> String {
    let (mut out, mut at) = (String::new(), 0);
    for w in words {
        if at > 0 && at + 1 + w.len() > 80 {
            out.push('\n');
            at = 0;
        } else if at > 0 {
            out.push(' ');
            at += 1;
        }
        out += &w;
        at += w.len();
    }
    out + "\n"
}

/// A command of the shell's as far as those of a terminal need it: its words, and where its input, output and errors go.
#[derive(Default)]
struct Command {
    words: Vec<String>,
    input: Option<String>,
    quiet: [bool; 2],
    joins: bool,
}

/// None: there is more in it than is known here.
fn shell_command(text: &str) -> Option<Command> {
    let mut all: Vec<String> = vec![];
    let (mut word, mut quote, mut has) = (String::new(), None, false);
    for c in text.chars() {
        match (quote, c) {
            (Some(q), c) if c == q => quote = None,
            (Some('"'), '$' | '`' | '\\') | (None, '$' | '`' | '\\' | '|' | ';' | '(' | ')' | '*' | '?' | '\n') => {
                return None
            }
            (Some(_), c) => word.push(c),
            (None, '\'' | '"') => (quote, has) = (Some(c), true),
            (None, ' ' | '\t') => {
                if has || !word.is_empty() {
                    all.push(std::mem::take(&mut word));
                }
                has = false;
            }
            (None, c) => word.push(c),
        }
    }
    if quote.is_some() {
        return None;
    }
    if has || !word.is_empty() {
        all.push(word);
    }
    let mut c = Command::default();
    let mut words = all.into_iter();
    while let Some(w) = words.next() {
        let after = |n: usize, words: &mut std::vec::IntoIter<String>| {
            if w.len() > n {
                Some(w[n..].to_string())
            } else {
                words.next()
            }
        };
        if w == "2>&1" {
            c.joins = true;
        } else if w.starts_with('<') {
            c.input = Some(after(1, &mut words)?);
        } else if w.starts_with('>') || w.starts_with("1>") || w.starts_with("2>") {
            let at = w.find('>').expect("it has one");
            if after(at + 1, &mut words)? != "/dev/null" {
                return None;
            }
            c.quiet[w.starts_with("2>") as usize] = true;
        } else if w.contains(['&', '<', '>']) {
            return None;
        } else {
            c.words.push(w);
        }
    }
    Some(c)
}

impl Machine {
    /// The console is a terminal of this size from now on. If it is one already, its size changes, and programs are told
    /// with SIGWINCH.
    pub fn set_terminal(&mut self, columns: u16, rows: u16) -> Result<(), String> {
        if self.system.is_windows() || self.system.is_mac() {
            return Err("a terminal is modelled only for Linux".into());
        }
        if columns == 0 || rows == 0 {
            return Err("a terminal has at least one column and one row".into());
        }
        match &mut self.terminal {
            None => {
                let mut new = Terminal::new(columns, rows);
                if !self.typed.is_empty() {
                    new.lines.push_back(self.typed.len());
                }
                self.terminal = Some(Box::new(new));
            }
            Some(t) if (t.columns, t.rows) != (columns, rows) => {
                (t.columns, t.rows) = (columns, rows);
                self.signals_all(SIGWINCH);
            }
            Some(_) => {}
        }
        Ok(())
    }

    /// The terminal's signals go to every process. Simple: all are in the group that it belongs to.
    fn signals_all(&mut self, signal: i32) {
        for p in 0..self.processes.len() as u32 {
            if self.processes[p as usize].ended.is_none() {
                // None of a terminal's here stops one.
                let _ = self.send_signal(p, signal);
            }
        }
    }

    /// Somebody types this at the console.
    pub fn types(&mut self, text: &[u8]) {
        for byte in text {
            let Some(t) = &mut self.terminal else {
                self.typed.extend(text);
                return;
            };
            if let Asks::Signal(signal) = t.takes(*byte, &mut self.typed, &mut self.console) {
                self.signals_all(signal);
            }
        }
    }

    pub(crate) fn terminal_mode(&self, at: u8) -> u32 {
        self.terminal.as_ref().map_or(0, |t| t.at(at))
    }

    pub(crate) fn sets_terminal_mode(&mut self, at: u8, to: u32) {
        let Some(t) = &mut self.terminal else { return };
        let (is_canonical, size) = (t.has("icanon"), (t.columns, t.rows));
        t.puts_at(at, to);
        t.changed(is_canonical, self.typed.len());
        if at == TYPED_IS_GONE {
            self.typed.clear();
            t.lines.clear();
        }
        if (t.columns, t.rows) != size {
            self.signals_all(SIGWINCH);
        }
    }

    /// Whether the path is the terminal's.
    pub(crate) fn is_terminal(&self, path: &str) -> bool {
        self.terminal.is_some() && NAMES.contains(&path)
    }

    /// Whether all that is written by this number goes to the end of the file.
    pub(crate) fn appends(&self, p: u32, fd: u32) -> Result<bool, &'static str> {
        let number = self.processes[p as usize].number(fd).ok_or("EBADF")?;
        Ok(self.open[&number].flags & determino_guest::guest::calls::flags::APPEND != 0)
    }

    /// Whether the number leads to it.
    pub(crate) fn leads_to_terminal(&self, p: u32, fd: u32) -> bool {
        let number = self.processes[p as usize].number(fd);
        self.terminal.is_some() && number.is_some_and(|n| self.open[&n].thing == Thing::Console)
    }

    /// Whether this is a read of the terminal that has something to read now.
    pub(crate) fn is_typed_for(&self, p: u32, r: &Request) -> bool {
        let (Some(t), Request::Read { fd, max, .. }) = (&self.terminal, r) else { return false };
        self.leads_to_terminal(p, *fd) && t.is_readable(self.typed.len(), *max as usize)
    }

    /// Whether the thread has just begun a read of the terminal that comes back after a time, typed or not.
    pub(crate) fn begins_to_wait_for_a_key(&mut self, p: u32, t: u32, r: &Request) -> bool {
        let patience = self.terminal.as_ref().and_then(|t| t.patience());
        let Some(lasts) = patience.filter(|_| matches!(r, Request::Read { fd, .. } if self.leads_to_terminal(p, *fd)))
        else {
            return false;
        };
        if self.is_typed_for(p, r) || self.typed_ends || self.processes[p as usize].delays.contains_key(&t) {
            return false;
        }
        self.delays(p, t, lasts);
        true
    }

    /// Echo on or off, and whether it was on.
    pub(crate) fn echoes(&mut self, on: bool) -> Result<bool, Error> {
        let t = self.terminal.as_mut().ok_or("ENOTTY")?;
        let was = t.has("echo");
        t.set("echo", on);
        Ok(was)
    }

    /// Whether a machine with a terminal has this program, though it isn't on its disk.
    pub(crate) fn terminal_program(&self, path: &str) -> bool {
        let name = path.strip_prefix("/usr/bin/").or_else(|| path.strip_prefix("/bin/"));
        self.terminal.is_some() && matches!(name, Some("stty" | "tty" | "sh" | "test"))
    }

    /// Runs one of them to its end. `input`, `output` and `errors`: what its first three numbers lead to.
    pub(crate) fn runs_terminal_program(
        &mut self,
        program: &str,
        words: &[String],
        numbers: [Option<u32>; 3],
    ) -> Result<i32, Stop> {
        let of_console = |n: Option<u32>| n.is_some_and(|n| self.open[&n].thing == Thing::Console);
        let mut is_here = of_console(numbers[0]);
        if program.ends_with("/test") {
            // Its one use for a terminal: whether a number leads to one.
            return match words {
                [t, n] if t == "-t" => Ok(!n.parse().is_ok_and(|n: usize| n < 3 && of_console(numbers[n])) as i32),
                _ => Err(Stop(format!("not emulated: test {}", words.join(" ")))),
            };
        }
        let mut words: Vec<String> = words.to_vec();
        let mut program = program.rsplit('/').next().unwrap_or_default().to_string();
        let mut quiet = [false; 2];
        let mut joins = false;
        if program == "sh" {
            let [c, text] = &words[..] else { return Err(Stop("not emulated: a shell".into())) };
            let command = if c == "-c" { shell_command(text) } else { None };
            let known = command
                .filter(|c| matches!(c.words.first().map(|w| w.rsplit('/').next().unwrap_or(w)), Some("stty" | "tty")));
            let Some(command) = known else { return Err(Stop(format!("not emulated: the shell's command {text}"))) };
            if let Some(input) = command.input {
                is_here = NAMES.contains(&&*input);
            }
            (quiet, joins) = (command.quiet, command.joins);
            words = command.words;
            program = words.remove(0).rsplit('/').next().unwrap_or_default().to_string();
        }
        let terminal = self.terminal.as_mut().expect("the program is there");
        let size = (terminal.columns, terminal.rows);
        let told = if program == "tty" {
            let out = if is_here { NAMES[0] } else { "not a tty" };
            Told { status: !is_here as i32, ..Told::out(format!("{out}\n")) }
        } else {
            let mut asked: Vec<&str> = words.iter().map(|w| w.as_str()).collect();
            let device = asked.iter().position(|w| w.starts_with("-F") || w.starts_with("--file"));
            let device = device.map(|at| {
                let w = asked.remove(at);
                let rest = w.strip_prefix("--file=").or_else(|| w.strip_prefix("-F")).unwrap_or_default();
                if rest.is_empty() && at < asked.len() {
                    asked.remove(at)
                } else {
                    rest
                }
            });
            match device {
                Some(d) if !NAMES.contains(&d) => Told::error(format!("stty: {d}: No such file or directory\n")),
                None if !is_here => Told::error("stty: 'standard input': Inappropriate ioctl for device\n".into()),
                _ => terminal.stty(&asked, self.typed.len()),
            }
        };
        if (terminal.columns, terminal.rows) != size {
            self.signals_all(SIGWINCH);
        }
        let errors = if joins { numbers[1] } else { numbers[2] };
        for (text, to, quiet) in [(told.out, numbers[1], quiet[0]), (told.error, errors, quiet[1])] {
            if let (Some(n), false, false) = (to, quiet, text.is_empty()) {
                self.puts_out(n, text.as_bytes())?;
            }
        }
        Ok(told.status)
    }

    fn puts_out(&mut self, n: u32, bytes: &[u8]) -> Result<(), Stop> {
        match self.open[&n].thing {
            Thing::Console => self.puts_on_console(bytes),
            // Who reads it may have gone.
            Thing::Pipe { of, .. } => _ = self.sockets.pipe_writes(of, bytes, false),
            _ => return Err(Stop("not emulated: a file as the output of stty or tty".into())),
        }
        Ok(())
    }
}
