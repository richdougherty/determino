//! What was done to a world, as text: by it a history is written down, saved with its world, and done again elsewhere.
//!
//! There are three kinds of lines. A step in its own form, `0/0/1`, `drain 0/0/1`. A run, `run 1200 hold 0/0/2`, which chooses its steps
//! itself: so many, and what is said beyond the plain order. And `changed`, for whatever else was done: the world after it has to
//! be there.

use crate::drive::history::{Bookmark, History};
use crate::drive::policy::{of_one_word, one_word, Policy};
use crate::drive::Who;
use crate::drive::{Begins, Run};
use crate::guest::Stop;
use crate::host::Log;
use crate::world::{Step, World};
use serde::{Deserialize, Serialize};
use std::fmt;
use std::fs::File;
use std::io::{BufRead, BufReader, BufWriter, Read, Write};
use std::path::Path;
use std::str::FromStr;

#[derive(Clone, Debug)]
pub enum Line {
    Step(Step),
    /// As many steps as it has for `most`. Its points don't count.
    Run(Box<Run>),
    Changed,
}

impl fmt::Display for Line {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        let run = match self {
            Line::Step(s) => return write!(f, "{s}"),
            Line::Changed => return write!(f, "changed"),
            Line::Run(r) => r,
        };
        let plain = Run::default();
        write!(f, "run {}", run.most)?;
        if run.policy != plain.policy {
            write!(f, " {}", run.policy)?;
        }
        if run.time != plain.time {
            write!(f, " time {}", run.time)?;
        }
        if run.time != plain.time && !run.since.is_empty() {
            write!(f, " since {}", joined(&run.since))?;
        }
        if run.drift.iter().any(|n| *n != 0) {
            write!(f, " drift {}", joined(&run.drift))?;
        }
        if let Some((n, fault)) = run.fails {
            write!(f, " fails {n} {fault}")?;
        }
        for (word, all) in [("hold", &run.hold), ("only", &run.only), ("for", &run.asked)] {
            if !all.is_empty() {
                write!(f, " {word}")?;
                all.iter().try_for_each(|(m, p, t)| write!(f, " {m}/{p}/{t}"))?;
            }
        }
        for name in &run.hold_named {
            write!(f, " hold-named {}", one_word(name))?;
        }
        for (word, is_so) in [("no-arrivals", !run.arrives), ("no-disk", !run.disk), ("all-the-time", run.uses_up_time)]
        {
            if is_so {
                write!(f, " {word}")?;
            }
        }
        if let Begins::At(Some(round)) = &run.begins {
            write!(f, " from {}", one_word(&serde_json::to_string(round).map_err(|_| fmt::Error)?))?;
        }
        Ok(())
    }
}

impl FromStr for Line {
    type Err = String;

    fn from_str(s: &str) -> Result<Line, String> {
        let mut words = s.split_whitespace().peekable();
        match words.peek() {
            Some(&"changed") => return Ok(Line::Changed),
            Some(&"run") => words.next(),
            _ => return s.parse().map(Line::Step),
        };
        let wrong = || format!("invalid run description: {s}");
        let number = |w: Option<&str>| w.and_then(|w| w.parse::<u64>().ok()).ok_or_else(wrong);
        let mut run = Run { most: number(words.next())?, begins: Begins::At(None), ..Run::default() };
        while let Some(word) = words.next() {
            match word {
                "time" => run.time = number(words.next())?,
                "since" => run.since = numbers(words.next()).ok_or_else(wrong)?,
                "drift" => run.drift = numbers(words.next()).ok_or_else(wrong)?,
                "all-the-time" => run.uses_up_time = true,
                "fails" => {
                    let n = number(words.next())?;
                    (run.calls, run.fails) = (true, Some((n, words.next().ok_or_else(wrong)?.parse()?)));
                }
                "hold-named" => run.hold_named.push(words.next().and_then(of_one_word).ok_or_else(wrong)?),
                "from" => {
                    let round = words.next().and_then(of_one_word).ok_or_else(wrong)?;
                    run.begins = Begins::At(Some(serde_json::from_str(&round).map_err(|_| wrong())?));
                }
                "no-arrivals" => run.arrives = false,
                "no-disk" => run.disk = false,
                "hold" | "only" | "for" => {
                    let all = match word {
                        "hold" => &mut run.hold,
                        "only" => &mut run.only,
                        _ => &mut run.asked,
                    };
                    while let Some(who) = words.peek().and_then(|w| who(w)) {
                        all.push(who);
                        words.next();
                    }
                    if all.is_empty() {
                        return Err(wrong());
                    }
                }
                _ => {
                    let (name, value) = Policy::word(word).ok_or_else(wrong)?;
                    run.policy.set(name, value)?;
                }
            }
        }
        Ok(Line::Run(Box::new(run)))
    }
}

/// One for each machine.
fn joined<T: ToString>(numbers: &[T]) -> String {
    numbers.iter().map(T::to_string).collect::<Vec<_>>().join(",")
}

fn numbers<T: FromStr>(word: Option<&str>) -> Option<Vec<T>> {
    word?.split(',').map(|n| n.parse().ok()).collect()
}

fn who(word: &str) -> Option<Who> {
    let mut n = word.split('/').map(|n| n.parse().ok());
    let who = (n.next()??, n.next()??, n.next()??);
    n.next().is_none().then_some(who)
}

/// A history in a file: the world where it begins, what was done, and the world after each change that isn't known.
#[derive(Serialize, Deserialize)]
struct Session<W> {
    /// The version that wrote it, which has to come first: by it a session is told from a world.
    determino: String,
    /// Each with its place then in the log.
    done: Vec<(Vec<String>, usize)>,
    /// So many of these, and so many steps of the next: there the world is.
    at: (usize, u64),
    /// After so many of what was done.
    worlds: Vec<(usize, W)>,
    /// What came from the host, with host passthrough.
    log: Option<Log>,
    #[serde(default)]
    /// The session's own, as text.
    policy: String,
    bookmarks: Vec<Bookmark>,
}

/// So many bytes of a file are more than what it begins with and the version.
const FIRST: u64 = 64;
const VERSION: &str = env!("CARGO_PKG_VERSION");

impl History {
    /// Into a file: with all there is to go back over, if it is kept, and else only the world. [`History::load`] reads both.
    pub fn save(&self, path: &Path) -> Result<(), String> {
        if !self.is_kept() {
            return self.world().save(path);
        }
        let mut file = BufWriter::new(File::create(path).map_err(|e| e.to_string())?);
        self.write(&mut file)?;
        file.flush().map_err(|e| e.to_string())
    }

    /// The same into whatever takes bytes.
    pub fn write(&self, to: impl Write) -> Result<(), String> {
        if !self.is_kept() {
            return self.world().write(to);
        }
        let (done, at, worlds) = self.parts();
        let done = done.iter().map(|(d, told)| (d.iter().map(Line::to_string).collect(), *told)).collect();
        let (log, bookmarks) = (self.world().log(), self.bookmarks.clone());
        let policy = self.policy().to_string();
        let session = Session { determino: VERSION.into(), done, at, worlds, log, policy, bookmarks };
        serde_json::to_writer(to, &session).map_err(|e| e.to_string())
    }

    /// Does again all that was done, so it takes as long as that did. Only the version that wrote a history does it alike.
    pub fn load(path: &Path) -> Result<History, String> {
        let file = BufReader::with_capacity(1 << 20, File::open(path).map_err(|e| e.to_string())?);
        History::read(file, &path.display().to_string())
    }

    /// The same from whatever has the bytes, and what to call it if it can't be read.
    pub fn read(mut file: impl BufRead, path: &str) -> Result<History, String> {
        // What it is, and by which version, however little comes at a time.
        let mut start = vec![];
        file.by_ref().take(FIRST).read_to_end(&mut start).map_err(|e| e.to_string())?;
        let file = std::io::Cursor::new(start.clone()).chain(file);
        if !start.starts_with(b"{\"determino\":") {
            let world = serde_json::from_reader::<_, World>(file);
            return world.map(History::from).map_err(|e| format!("this version cannot read world in {path}: {e}"));
        }
        let end = start.iter().skip(13).position(|b| *b == b',').map_or(start.len(), |n| n + 13);
        let by = String::from_utf8_lossy(&start[13..end]).trim_matches('"').to_string();
        if by != VERSION {
            return Err(format!(
                "{path} was written by determino {by}, and only that does it again alike. This is {VERSION}"
            ));
        }
        let wrong = |e: String| format!("this version can't read the session in {path}: {e}");
        let mut session: Session<World> = serde_json::from_reader(file).map_err(|e| wrong(e.to_string()))?;
        if let Some(log) = &session.log {
            session.worlds.iter_mut().for_each(|w| w.1.set_log(log));
        }
        let line = |l: &String| l.parse::<Line>();
        let lines = |(d, told): &(Vec<String>, usize)| Ok((d.iter().map(line).collect::<Result<_, String>>()?, *told));
        let done = session.done.iter().map(lines).collect::<Result<_, _>>().map_err(wrong)?;
        let mut h = History::again(done, session.at, session.worlds).map_err(|e| wrong(e.0))?;
        h.bookmarks = session.bookmarks;
        h.set_policy(session.policy.parse().map_err(wrong)?);
        Ok(h)
    }

    /// What was done since the history began, up to now.
    pub fn script(&self) -> Vec<Line> {
        let (done, (i, n), _) = self.parts();
        let mut all: Vec<Line> = done[..i].iter().flat_map(|d| d.0.clone()).collect();
        match done.get(i).map(|d| &d.0[..]) {
            Some([Line::Run(run)]) if n > 0 => all.push(Line::Run(Box::new(Run { most: n, ..(**run).clone() }))),
            Some(steps) => all.extend_from_slice(&steps[..n as usize]),
            None => {}
        }
        all
    }

    /// Does what a script says. If a line can't be done as it stands: which, and those before it have been done.
    pub fn run_script(&mut self, script: &[Line]) -> Result<(), Stop> {
        for (n, line) in script.iter().enumerate() {
            let wrong = |why: String| Stop(format!("line {}, {line}: {why}", n + 1));
            match line {
                Line::Step(s) if self.step(*s)? => {}
                Line::Step(_) => return Err(wrong("this can't happen now".into())),
                Line::Run(r) => {
                    let (_, steps) = self.run(&Run { points: vec![], ..(**r).clone() })?;
                    if steps != r.most {
                        return Err(wrong(format!("after {steps} steps nothing more could happen")));
                    }
                }
                Line::Changed => return Err(wrong("what was changed there isn't known".into())),
            }
        }
        Ok(())
    }
}
