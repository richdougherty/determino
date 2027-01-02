//! Processes that others start, and what they can do to one another.

use super::{windows, Body, Machine, Process, Program};
use crate::disk::Error;
use crate::guest::calls::{Launch, SignalAction, KILL};
use crate::guest::{Answer, Bytes, Stop};
use crate::jvm::Jvm;
use std::collections::BTreeMap;

/// The words, each with a nought behind it.
fn words(bytes: &[u8]) -> Vec<String> {
    let mut all: Vec<_> = bytes.split(|b| *b == 0).map(|w| String::from_utf8_lossy(w).into_owned()).collect();
    all.pop();
    all
}

impl Process {
    /// A new thread of the JVM tells Java's code of a signal. Simple: HotSpot has one for that from the beginning.
    fn tells_its_code(&mut self, signal: i32) {
        let Program::Jvm(j) = &self.program else { return };
        let Some((by, object)) = self.platform_threads(j).first().map(|t| (t.0, t.1.object)) else { return };
        let new = self.spawn(None);
        if let Body::Jvm(t) = &mut self.threads.living_mut(new).body {
            t.dispatches(signal, object);
        }
        self.memory.begin(by, new);
        if let Program::Jvm(j) = &mut self.program {
            j.daemons.insert(new);
        }
    }

    /// A path as the kernel has it: one that doesn't begin at the root is meant from the process's directory.
    pub(crate) fn whole(&self, path: String) -> String {
        if self.directory == "/" {
            path
        } else if self.directory.starts_with("C:") {
            windows::from(&self.directory, &path)
        } else if path.is_empty() || path.starts_with('/') {
            path
        } else {
            format!("{}/{path}", self.directory)
        }
    }
}

impl Machine {
    /// Whoever drives the world controls each process that is started with this program. If there is no such file, one is
    /// made that says nothing.
    pub fn register_scripted_program(&mut self, path: &str) -> Result<(), String> {
        let here = self.disk.here(path)?;
        if self.disk.find(&here).is_err() {
            self.disk.put(&here, Vec::new())?;
        }
        if let crate::disk::Place::Node(n) = self.disk.find(&here)? {
            self.disk.set_mode(n, 0o755);
            self.disk.is_put(n);
        }
        self.programs.insert(self.disk.canonicalize(&here)?);
        Ok(())
    }

    /// The number of the new process, or why there is none. An error of ours: the program is there, and can't be had here.
    pub(crate) fn launches(&mut self, p: u32, t: u32, l: &Launch) -> Result<Answer, Stop> {
        let by = &self.processes[p as usize];
        let text = |b: &Bytes| String::from_utf8_lossy(&by.bytes(t, b)).trim_end_matches('\0').to_string();
        let program = text(&l.program);
        let arguments = words(&by.bytes(t, &l.words));
        let Program::Jvm(j) = &by.program else { return Err(Stop("only a JVM starts others here".into())) };
        let by_line = self.rules().has_command_lines;
        let environment = l.environment.as_ref().map_or_else(|| j.environment.clone(), |e| words(&by.bytes(t, e)));
        let environment: Vec<_> = environment.into_iter().filter(|e| !(by_line && e.is_empty())).collect();
        let directory = l.directory.as_ref().map(text);
        let found = if by_line {
            self.finds_by_line(p, &program, &j.environment, directory)
        } else {
            let found = self.finds_program(p, &program, &j.environment, directory);
            found.map(|(path, directory)| {
                (path, directory, program, arguments.into_iter().map(|a| (a, false)).collect())
            })
        };
        let (path, directory, program, arguments) = match found {
            Ok(found) => found,
            Err(e) => return Ok(Answer::Error(e.into())),
        };
        // The JDK's other programs start a JVM too.
        let named = path.strip_prefix("/jdk/bin/").map_or("", |n| n.strip_suffix(".exe").unwrap_or(n));
        let is_free = !self.programs.contains(&path);
        let of_tool = if is_free { crate::jvm::launcher::tool(named, arguments.clone()) } else { None };
        let new = if let Some(arguments) = of_tool.or_else(|| (named == "java").then(|| arguments.clone())) {
            let like = self.first_jvm().expect("one runs");
            let (memory, salt) = (like.0.clone(), like.1.salt + self.processes.len() as u64);
            let mut new = Jvm::launched(like.1, &arguments, &environment, &directory, &self.disk).map_err(Stop)?;
            new.salt = salt;
            self.with_process(memory, Program::Jvm(Box::new(new)))
        } else if self.terminal_program(&path) && !self.programs.contains(&path) {
            // Simple: it does its work before the process that starts it goes on.
            let words: Vec<_> = arguments.into_iter().map(|a| a.0).collect();
            let theirs = l.numbers.map(|fd| self.processes[p as usize].number(fd));
            let status = self.runs_terminal_program(&path, &words, theirs)?;
            let new = self.add_scripted(&program, words);
            self.processes[new as usize].parent = Some(p);
            self.ends(new, status);
            return Ok(Answer::Word(self.number_of(new)));
        } else if self.programs.contains(&path) {
            let new = self.add_scripted(&program, arguments.into_iter().map(|a| a.0).collect()) as usize;
            if let Program::Scripted(s) = &mut self.processes[new].program {
                s.environment = environment;
            }
            new
        } else if by_line && !path.to_lowercase().ends_with(".bat") && !path.to_lowercase().ends_with(".cmd") && {
            let bytes = self.disk.find(&path).and_then(|p| self.disk.bytes(&p).map(|b| b.starts_with(b"MZ")));
            bytes == Ok(false)
        } {
            // No program begins so.
            return Ok(Answer::Error("ENOEXEC".into()));
        } else {
            return Err(Stop(format!("not emulated: the program {path}, which a process starts")));
        };
        let theirs = l.numbers.map(|fd| self.processes[p as usize].number(fd));
        let umask = self.processes[p as usize].umask;
        for n in theirs.into_iter().flatten() {
            self.open.get_mut(&n).expect("it is open").users += 1;
        }
        let process = &mut self.processes[new];
        process.parent = Some(p);
        process.directory = directory;
        process.umask = umask;
        // The console that each process begins with.
        for n in std::mem::replace(&mut process.numbers, theirs.to_vec()).into_iter().flatten() {
            self.closed(n);
        }
        Ok(Answer::Word(self.number_of(new as u32)))
    }

    /// The program's file by its real name, and the directory in which the process begins.
    fn finds_program(
        &self,
        p: u32,
        program: &str,
        environment: &[String],
        directory: Option<String>,
    ) -> Result<(String, String), Error> {
        let by = &self.processes[p as usize];
        let directory = match directory {
            Some(d) => {
                let d = by.whole(d);
                let place = self.disk.find(&d)?;
                if self.disk.bytes(&place).is_ok() {
                    return Err("ENOTDIR");
                }
                self.may(&place, 1)?;
                self.disk.canonicalize(&d)?
            }
            None => by.directory.clone(),
        };
        // An empty part of the path is the directory itself. Who has no path is given this one.
        let path = environment.iter().find_map(|e| e.strip_prefix("PATH=")).unwrap_or("/bin:/usr/bin");
        let places = if program.contains('/') { "" } else { path };
        let mut wrong = "ENOENT";
        for place in places.split(':') {
            let file = if place.is_empty() { program.to_string() } else { format!("{place}/{program}") };
            let file = if file.starts_with('/') { file } else { format!("{directory}/{file}") };
            let found = self.disk.find(&file).and_then(|place| {
                self.may(&place, 1)?;
                // A directory is none.
                self.disk.bytes(&place).map_err(|_| "EACCES")?;
                self.disk.canonicalize(&file)
            });
            match found {
                Err("ENOENT") if self.terminal_program(&file) => return Ok((file, directory)),
                Ok(file) => return Ok((file, directory)),
                Err("EACCES") => wrong = "EACCES",
                Err(e @ ("ENOENT" | "ENOTDIR" | "ELOOP")) if places.is_empty() => return Err(e),
                Err("ENOENT" | "ENOTDIR" | "ELOOP") => {}
                Err(e) => return Err(e),
            }
        }
        Err(wrong)
    }

    /// The same on Windows, from a command line: the program's file, the directory, the program as it was said, and the
    /// words after it, with whether each has a `*` or `?` outside quotes. Without quotes a name goes to the first blank after which there is such a file.
    #[allow(clippy::type_complexity)]
    fn finds_by_line(
        &self,
        p: u32,
        line: &str,
        environment: &[String],
        directory: Option<String>,
    ) -> Result<(String, String, String, Vec<(String, bool)>), Error> {
        let by = &self.processes[p as usize];
        let line = line.trim_start_matches([' ', '\t']);
        let ends: Vec<_> = match line.strip_prefix('"') {
            Some(rest) => vec![(1, rest.find('"').map_or(line.len(), |at| at + 1))],
            None => {
                let blanks = line.char_indices().filter(|(_, c)| matches!(c, ' ' | '\t')).map(|(at, _)| (0, at));
                blanks.chain([(0, line.len())]).collect()
            }
        };
        let path = environment.iter().find_map(|e| {
            let (name, value) = e.split_once('=')?;
            name.eq_ignore_ascii_case("PATH").then_some(value)
        });
        let mut wrong = None;
        for (from, to) in ends {
            let program = &line[from..to];
            let has_place = program.contains(['\\', '/', ':']);
            if program.trim().is_empty() {
                return Err("EINVAL");
            }
            // A name that is searched for, and one with its place: that is taken as it stands first.
            let also = format!("{program}.exe");
            let files = match (has_place, program.contains('.')) {
                (false, true) => vec![program],
                (false, false) => vec![&*also],
                (true, _) if program.ends_with('.') => vec![program],
                (true, _) => vec![program, &*also],
            };
            // The JVM's own directory first, then that of the process, and the system's.
            let places = [r"C:\jdk\bin", ".", r"C:\Windows\system32", r"C:\Windows\system", r"C:\Windows"];
            let places = places.into_iter().chain(path.unwrap_or_default().split(';')).filter(|p| !p.is_empty());
            let places = if has_place { vec![""] } else { places.collect() };
            for file in places.iter().flat_map(|place| files.iter().map(move |file| (place, file))) {
                let file = if has_place { file.1.to_string() } else { format!("{}\\{}", file.0, file.1) };
                let found = self.disk.here(&by.whole(file)).and_then(|file| Ok((self.disk.find(&file)?, file)));
                let Ok((there, file)) = found else { continue };
                if self.disk.bytes(&there).is_err() {
                    if has_place {
                        // It is a directory.
                        wrong = wrong.or(Some("EACCES"));
                        break;
                    }
                    continue;
                }
                let file = self.disk.canonicalize(&file)?;
                let directory = match directory {
                    Some(d) if d.is_empty() => return Err("ENONAME"),
                    Some(d) => {
                        let whole = self.disk.here(&by.whole(d))?;
                        let is_one = self.disk.find(&whole).is_ok_and(|d| self.disk.bytes(&d).is_err());
                        let whole = if is_one { self.disk.canonicalize(&whole)? } else { return Err("ENODIRECTORY") };
                        if whole == "/" {
                            whole
                        } else {
                            windows::to_windows_path(&whole)
                        }
                    }
                    None => by.directory.clone(),
                };
                // What a program is told is the line; it takes that apart itself, quotes or not.
                let rest = &line[(to + from).min(line.len())..];
                let words = windows::parts(&format!("x {rest}")).split_off(1);
                return Ok((file, directory, program.to_string(), words));
            }
        }
        Err(wrong.unwrap_or("ENOENT"))
    }

    /// Is this one of the process's children that it hasn't waited for? If they aren't reaped, any
    /// process will do.
    fn is_child(&self, p: u32, n: i64) -> Option<&Process> {
        let found = self.process_of(n).map(|n| &self.processes[n]);
        found.filter(|c| c.parent == Some(p) || !self.rules().children_are_reaped)
    }

    /// Can the process go on that waits for the end of this one?
    pub(crate) fn has_waited(&self, p: u32, n: i64) -> bool {
        self.is_child(p, n).is_none_or(|c| c.ended.is_some())
    }

    /// How the child ended. If that is all that the parent wants of it, nothing is left of it then.
    pub(crate) fn waited(&mut self, p: u32, n: i64, reaps: bool) -> Result<Answer, Error> {
        let status = self.is_child(p, n).ok_or("ECHILD")?.ended.expect("it is ready");
        let rules = self.rules();
        if reaps && rules.children_are_reaped {
            let n = self.process_of(n).expect("the same");
            self.processes[n].parent = None;
        }
        Ok(Answer::Word((rules.exit_status)(status) as i64))
    }

    /// A JVM gets a Java agent, and a thread that starts it.
    pub(crate) fn attach(&mut self, p: i64, agent: &str) -> Option<u32> {
        self.gets_a_thread(p, |j| j.attaches(agent))
    }

    /// The JVM that asks gets an agent, and will start it itself.
    pub(crate) fn has_agent(&mut self, p: u32, agent: &str) -> u32 {
        let process = &mut self.processes[p as usize];
        let Program::Jvm(j) = &mut process.program else { unreachable!("a JVM asks") };
        let (n, old) = j.gets_agent(agent);
        for t in process.threads.iter_mut() {
            if let Body::Jvm(t) = &mut t.body {
                t.stands_in(&old);
            }
        }
        n
    }

    pub(crate) fn is_jvm(&self, n: &str) -> bool {
        let there = n.parse().ok().and_then(|n| self.process_of(n)).map(|n| &self.processes[n]);
        there.is_some_and(|p| p.ended.is_none() && matches!(p.program, Program::Jvm(_)))
    }

    pub(crate) fn calls_back(&mut self, whom: &str) -> Option<u32> {
        let mut words = whom.split(' ');
        let p = words.next()?.parse().ok()?;
        let (port, key) = (words.next()?.parse().ok()?, words.next()?);
        self.gets_a_thread(p, |j| (0, j.calls_back(port, key), BTreeMap::new()))
    }

    pub(crate) fn jvms_told(&self) -> String {
        let all = (0..self.processes.len() as u32).map(|p| (self.number_of(p), &self.processes[p as usize]));
        let running = all.filter(|(_, p)| p.ended.is_none());
        running
            .filter_map(|(n, p)| match &p.program {
                Program::Jvm(j) => Some(format!("{n}\n{}\n", j.program_line())),
                Program::Toy(_) | Program::Scripted(_) => None,
            })
            .collect()
    }

    /// A thread of its own for a JVM that runs: it begins in the second that `what` gives, and frames of the old methods stand in
    /// for those that were made anew.
    fn gets_a_thread(&mut self, p: i64, what: impl FnOnce(&mut Jvm) -> (u32, u32, BTreeMap<u32, u32>)) -> Option<u32> {
        let process = self.process_of(p).and_then(|n| self.processes.get_mut(n)).filter(|p| p.ended.is_none())?;
        let Program::Jvm(j) = &process.program else { return None };
        let (by, object) = process.platform_threads(j).first().map(|t| (t.0, t.1.object))?;
        let new = process.spawn(None);
        let Program::Jvm(j) = &mut process.program else { return None };
        let (n, begins, old) = what(j);
        j.daemons.insert(new);
        for t in process.threads.iter_mut() {
            if let Body::Jvm(t) = &mut t.body {
                t.stands_in(&old);
            }
        }
        if let Body::Jvm(t) = &mut process.threads.living_mut(new).body {
            t.begins_in(begins, object);
        }
        process.memory.begin(by, new);
        Some(n)
    }

    pub(crate) fn has_started(&self, p: i64, agent: u32) -> Option<i64> {
        let there = self.process_of(p).map(|n| &self.processes[n]).filter(|p| p.ended.is_none());
        match there.map(|p| &p.program) {
            Some(Program::Jvm(j)) => j.agents[agent as usize].started,
            _ => Some(-1),
        }
    }

    /// The process gets a signal; nought only asks whether it is there. False: there is none of that number.
    pub fn send_signal(&mut self, p: u32, signal: i32) -> Result<bool, Stop> {
        let rules = self.rules();
        if !rules.signals_can_be_sent && signal == KILL {
            return Ok(self.kill(p));
        }
        let Some(process) = self.processes.get_mut(p as usize) else { return Ok(false) };
        if process.ended.is_some() {
            // One that nobody has waited for yet is there.
            return Ok(process.parent.is_some());
        }
        // Simple: a JVM that nobody told about them prints its threads at the first on a real machine. The others are of writes
        // that nobody reads, and of files that are too large.
        let is_a_jvms = matches!(process.program, Program::Jvm(_)) && [3, 13, 25].contains(&signal);
        match process.heeds.get(&signal) {
            Some(SignalAction::Ignores) => {}
            Some(SignalAction::Tells) => process.tells_its_code(signal),
            None if signal == 0 || is_a_jvms || rules.quiet_signals.contains(&signal) => {}
            None if rules.stopping_signals.contains(&signal) => {
                return Err(Stop(format!("a process stopped by signal {signal} isn't modelled")));
            }
            None => self.ends(p, (rules.ended_by_signal)(signal)),
        }
        Ok(true)
    }
}
