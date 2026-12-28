//! A world by hand, a command a line. Plain text in and out, so that a program can hold it as well as a person.

use determino::drive::{java_machine_on, toy_machine, COMPONENTS};
use determino::jvm::collect::Collects;
use determino::jvm::image::Image;
use determino::jvm::limits::Fails;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::BTreeMap;
use std::io::{BufRead, Write};
use std::path::Path;

const USAGE: &str =
    "determino [x86 | arm[-8.0 | -neoverse][-interpreted | -mixed] | armv7[-interpreted | -mixed] | power[-interpreted | -mixed] | views | jam] [lossy] [ext4 | btrfs | apfs] [pace:N] [seed:N] [gc:off | gc:on] [stack:N] [heap:N] [jdk:DIRECTORY]
            [processors:N] [jvm:openj9] [bits:32] [ipv6] [quirk:NAME[:off]]... [give:ARGUMENT]... [-Dname=value | --add-exports=... | --add-opens=... | --add-reads=... | --add-modules=...] MACHINE...
  MACHINE: java:DIRECTORY:MAIN or toy:FILE; each is one machine, numbered from 0;
  java:FILE.jar[:MAIN], java:DIRECTORY:FILE.jar, java:DIRECTORY:PATH:MAIN with a class path as a.jar,lib/b.jar,. ;
  give: an argument for the main class, each with a give: of its own; processors: how many a program is told of (4);
  x86: stores wait in a buffer;
  arm: a 64-bit ARM processor, where loads and stores may act in another order than the program's: with the instructions
  that HotSpot's C2 makes; arm-interpreted: with its interpreter's; arm-8.0, arm-8.0-interpreted: for a processor
  without atomic instructions; arm-neoverse: for those on which JDK 25 makes some barriers differently;
  armv7: an ARM processor of 32 bits, where a store can reach one thread before another; armv7-interpreted;
  power: a POWER processor, where each store reaches one thread after the other; power-interpreted;
  views: a load may see an older value; jam: the same, by Java's access modes and nothing more;
  lossy: a packet may be lost;
  ext4: what is written is on the disk later, and may not outlast the power; btrfs: so too, and fsync makes one file safe;
  apfs: a Mac's, on a drive with a memory of its own that only FileChannel.force makes it write;
  pace: so many cycles, or nanoseconds, go by in each step; without it time stands still until a tick;
  seed: random bytes, identity hashes, and the orders of Set.of, of methods by reflection and of names in a directory
  follow from it;
  gc: a collection comes with System.gc(); off: that does nothing; on: also with the step collect.
  stack: each thread can be N calls deep, then comes a StackOverflowError; the JDK's start needs some 25; without it
  the stack has the bytes of a real one;
  heap: N bytes, or with k or m, of objects, then comes an OutOfMemoryError; the JDK's start needs less than 400k.
  jvm: openj9 for its rules under the JDK's classes, or hotspot, as it is without that;
  bits: a processor of 32 bits, x86 or ARM by the memory, where a plain long goes in two halves; so it is without that
  too if the JDK is one for 32 bits;
  quirk: a fault of a JVM or a system that the machines have, or haven't, whatever their JDK does; see determino quirks;
  jdk: where the JDK is that the machines after it have; without it JAVA_HOME's, or else the `java` command's;
  -agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005: no commands here, but a debugger that comes over
  the network, such as jdb or an IDE's: of the first machine, and from this computer only;
  -D, --add-exports and so on: as for the `java` command, with the `=`: --add-opens=java.base/java.lang=ALL-UNNAMED.
determino quirks: the faults that can be switched on and off
determino versions: what differs between the JDKs that can run, and what is done about it";

const DEBUGGER: &str = "-agentlib:jdwp=";

const HELP: &str = "can              what can happen now
STEP             take it: 0/0/1 (machine/process/thread), drain 0/0/1, older 0/0/1/1, deliver 1, lose 1, twice 1,
                 arrive 0/3/0 (what machine 0's socket 3 has sent gets there; arrive 0/3/5: 5 bytes of it),
                 reset 0/3 (the other end's reset comes to it), give-up 0/3 (its kernel stops asking again),
                 cut 0/1 (nothing gets from machine 0 to 1 any more), mend 0/1,
                 later 0/0/1 (on ARM and POWER: goes on without this load or store), late 0/0/1/0/0 (does the first of those
                 that were put off, in the first way), reach 0/0/7/2 (on POWER: number 7 of what is on its way, see
                 look memory, comes to thread 2),
                 tick 0/5000000 (machine/cycles), set 0/-1000 (wall clock, ns), slew 0/500 (billionths),
                 room 0/4 (on Linux: the disk is full but for 4 pages of 4096 bytes; room 0/-1: always enough),
                 refuse 0/12/0 (on ext4: the drive will not write page 0 of file 12 when it next gets it),
                 tear 0/12/0/512/1024 (on ext4: of that page the drive has written these bytes, and not the rest yet),
                 send 0/12, page 0/12/0, commit 0, written 0/7 (the disk's own), power 0,
                 collect 0/0 (machine/process, with gc:on; collect 0/0/soft lets go of soft references too),
                 for the next collection (see look gone): keep 0/0/812 (it leaves this object), first 0/0/812 (this
                 reference comes first), forget 0/0/1/2/3 (thread, frame, local: it holds its object no more),
                 fail 0/0/1 (what the thread stands before fails: a call, a new object, a thread's start),
                 high 0/0/1 (on 32 bits: of the two halves of a long that it stands before, the high one goes first),
                 overlook 0/0/1 (on JDK 21: it notifies a thread that wakes at that moment, and that takes no note of it),
                 shut 0/0/1 (on Linux: half of the close of a listener that it stands before),
                 early 0/0/1 (on Windows: its timed park or wait is over up to 16 ms before its time),
                 compile 0/0/900/0/0 (machine/process/method/from which instruction/what C2 chooses, all in one number),
                 quick 0/0/900/0 (C1 makes code of it, which leaves nothing to choose),
                 over 0/0/1 (the thread goes over to a loop's compiled code), discard 0/0/900 (that code goes),
                 settle 0 (its stores are in memory, and all its threads have seen them); empty: the last again
code M/P METHOD  a method, as in Main.run(I)V: its number, its instructions, what was compiled of it and how
until T TEXT     thread T (0/0/1) alone until it stands before a step with this text
main T           a JVM's first thread T alone until its next step is the main class's; then save FILE spares its start
failing T WHAT   thread T alone until it stands before a call (stack), new object (heap) or start that can fail
alone T          thread T alone until it waits or is gone
type M TEXT      somebody types a line at machine M's console
finish [N]       to the end in a plain order, or about N steps
cost             steps, objects and bytes made since the last cost, on all machines, and the classes with most bytes
look [WHAT] [M]  a component of machine M: clock threads memory locks jvm gone disk console net
snapshot NAME    keep a copy of the world; restore NAME goes back to it
save FILE        write the world down; load FILE reads it back
quit";

type Made = BTreeMap<String, (u64, u64)>;

struct Hand {
    world: World,
    steps: u64,
    /// How it stood at the last cost.
    counted: (u64, Made),
    kept: BTreeMap<String, World>,
    last: String,
}

fn who(s: &str) -> Result<(u32, u32, u32), String> {
    match s.parse()? {
        Step::Thread(m, p, t) => Ok((m, p, t)),
        _ => Err(format!("no thread is written \"{s}\"")),
    }
}

impl Hand {
    /// Not of the world, so that worlds that are the same but for the way there stay equal.
    fn cost(&mut self) -> String {
        let mut now = Made::new();
        for (class, n) in (0..self.world.machines.len() as u32).flat_map(|m| self.world.allocated(m)) {
            let of = now.entry(class).or_default();
            *of = (of.0 + n.0, of.1 + n.1);
        }
        let (steps, before) = std::mem::replace(&mut self.counted, (self.steps, now.clone()));
        let new = |(class, n): (String, (u64, u64))| {
            let old = before.get(&class).copied().unwrap_or_default();
            (class, n.0.saturating_sub(old.0), n.1.saturating_sub(old.1))
        };
        let mut all: Vec<_> = now.into_iter().map(new).filter(|a| a.1 > 0).collect();
        let (objects, bytes) = all.iter().fold((0, 0), |s, a| (s.0 + a.1, s.1 + a.2));
        all.sort_by_key(|a| std::cmp::Reverse(a.2));
        let most: String = all.iter().take(12).map(|(c, n, b)| format!("  {c}: {n} objects, {b} bytes\n")).collect();
        format!("{} steps, {objects} objects, {bytes} bytes\n{most}", self.steps - steps)
    }

    fn consoles(&self) -> Vec<String> {
        (0..self.world.machines.len() as u32).map(|m| self.world.console(m)).collect()
    }

    fn command(&mut self, line: &str) -> Result<String, String> {
        let words: Vec<&str> = line.splitn(3, ' ').collect();
        let word = |i: usize| words.get(i).copied().filter(|w| !w.is_empty());
        let need = |i: usize| word(i).ok_or("something is missing: see help");
        let mut out = String::new();
        match words[0] {
            "help" => return Ok(HELP.into()),
            "can" => {
                let can = self.world.can().map_err(|e| e.to_string())?;
                let all: Vec<_> = can.into_iter().map(|s| self.world.describe(s)).collect();
                return Ok(if all.is_empty() { "nothing: the end".into() } else { all.join("\n") });
            }
            "until" => {
                let (met, n) = self.world.until_counted(who(need(1)?)?, need(2)?).map_err(|e| e.to_string())?;
                self.steps += n;
                out = if met { String::new() } else { "it waits or is gone before that\n".into() };
            }
            "main" => {
                let (met, n) = self.world.until_main(who(need(1)?)?, |_, _| {}).map_err(|e| e.to_string())?;
                self.steps += n;
                out = if met { format!("{n} steps\n") } else { "it doesn't come to a main class\n".into() };
            }
            "failing" => {
                let what = match need(2)? {
                    "stack" => Fails::Stack,
                    "heap" => Fails::Heap,
                    "start" => Fails::Start,
                    _ => return Err("stack, heap or start".into()),
                };
                let who = who(need(1)?)?;
                let (met, n) = self.world.until_it_can_fail(who, what).map_err(|e| e.to_string())?;
                self.steps += n;
                let s = Step::Fail(who.0, who.1, who.2);
                return Ok(if met { self.world.describe(s) } else { "it waits or is gone before that".into() });
            }
            "alone" => {
                let n = self.world.alone(who(need(1)?)?).map_err(|e| e.to_string())?;
                self.steps += n;
                out = format!("{n} steps\n");
            }
            "code" => {
                let (m, p) = need(1)?.split_once('/').ok_or("no process is written so")?;
                let number = |n: &str| n.parse::<u32>().map_err(|_| "no process is written so");
                return self.world.code(number(m)?, number(p)?, need(2)?).map_err(|e| e.to_string());
            }
            "cost" => out = self.cost(),
            "type" => {
                let m: u32 = need(1)?.parse().map_err(|_| "no such machine")?;
                if m as usize >= self.world.machines.len() {
                    return Err("no such machine".into());
                }
                self.world.types(m, &format!("{}\n", word(2).unwrap_or("")));
            }
            "finish" => {
                let most = word(1).map_or(Ok(u64::MAX), |n| n.parse().map_err(|_| "how many steps?"))?;
                let n = self.world.goes_on(most).map_err(|e| e.to_string())?;
                self.steps += n;
                out = format!("{n} steps\n");
            }
            "look" => {
                let (what, m) = match (word(1), word(2)) {
                    (Some(m), None) if m.parse::<u32>().is_ok() => (None, m),
                    (what, m) => (what, m.unwrap_or("0")),
                };
                let m = m.parse().map_err(|_| "no such machine")?;
                let these = what.map_or(COMPONENTS.to_vec(), |w| vec![w]);
                for c in these {
                    let shown = self.world.look(c, m).ok_or(format!("no {c} on machine {m}"))?;
                    out += &format!("-- {c}\n{shown}");
                }
                return Ok(out.trim_end_matches('\n').into());
            }
            "snapshot" => drop(self.kept.insert(need(1)?.into(), self.world.clone())),
            "restore" => self.world = self.kept.get(need(1)?).ok_or("no snapshot of that name")?.clone(),
            "save" => std::fs::write(need(1)?, self.world.written()).map_err(|e| e.to_string())?,
            "load" => self.world = World::read(&std::fs::read_to_string(need(1)?).map_err(|e| e.to_string())?)?,
            _ => {
                let s: Step = line.parse().map_err(|e| format!("{e}: see help"))?;
                out = self.world.describe(s) + "\n";
                if !self.world.step(s).map_err(|e| e.to_string())? {
                    return Err(format!("can't happen now: {}", out.trim_end()));
                }
                self.steps += 1;
            }
        }
        Ok(out.trim_end_matches('\n').into())
    }
}

fn main() -> Result<(), String> {
    let mut world = World::default();
    let args: Vec<String> = std::env::args().skip(1).collect();
    if args == ["quirks"] {
        print!("{}", determino::quirks::shown());
        return Ok(());
    }
    if args == ["versions"] {
        print!("{}", determino::jvm::version::shown());
        return Ok(());
    }
    let memory = args.iter().find_map(|a| Memory::named(a)).unwrap_or(Memory::plain());
    let mut jdk = None;
    for a in &args {
        let memory = memory.clone();
        let name = format!("m{}", world.machines.len());
        if a.starts_with(DEBUGGER) || determino::jvm::modules::is_option(a) {
            continue;
        }
        match a.split(':').collect::<Vec<_>>()[..] {
            [name] if Memory::named(name).is_some() => {}
            ["pace" | "seed" | "stack" | "heap" | "processors", _]
            | ["give", ..]
            | ["gc", "off" | "on"]
            | ["bits", "32"]
            | ["jvm", _]
            | ["ipv6"]
            | ["ext4" | "btrfs" | "apfs"]
            | ["quirk", _]
            | ["quirk", _, "off"] => {}
            ["lossy"] => world.network.lossy = true,
            ["jdk", home] => jdk = Some(Image::of(Path::new(home))?),
            ["java", files, ref more @ ..] if more.len() < 3 && (!more.is_empty() || files.ends_with(".jar")) => {
                let (path, main) = match *more {
                    [path, main] => (Some(path), main),
                    [main] => (None, main),
                    _ => (None, ""),
                };
                let jdk = jdk.clone().map_or_else(Image::of_this_computer, Ok)?;
                world.add(java_machine_on(jdk, &name, memory, Path::new(files), path, main)?);
            }
            ["toy", file] => {
                let text = std::fs::read_to_string(file).map_err(|e| format!("{file}: {e}"))?;
                world.add(toy_machine(&name, memory, &text));
            }
            _ => return Err(format!("not understood: {a}\n{USAGE}")),
        }
    }
    if let Some(name) = args.iter().find_map(|a| a.strip_prefix("jvm:")) {
        world.machines.iter_mut().try_for_each(|m| m.has_jvm(name))?;
    }
    if let Some(n) = args.iter().find_map(|a| a.strip_prefix("pace:")) {
        let n = n.parse().map_err(|_| USAGE)?;
        world.machines.iter_mut().for_each(|m| m.counter.pace = n);
    }
    if let Some(n) = args.iter().find_map(|a| a.strip_prefix("seed:")) {
        let n = n.parse().map_err(|_| USAGE)?;
        world.machines.iter_mut().for_each(|m| m.seed(n));
    }
    for (arg, when) in [("gc:off", Collects::Never), ("gc:on", Collects::Always)] {
        if args.iter().any(|a| a == arg) {
            world.machines.iter_mut().for_each(|m| m.collects(when));
        }
    }
    if args.iter().any(|a| a == "ipv6") {
        world.machines.iter_mut().for_each(|m| m.has_ipv6());
    }
    if args.iter().any(|a| a == "bits:32") {
        world.machines.iter_mut().try_for_each(|m| m.has_32_bits())?;
    }
    for q in args.iter().filter_map(|a| a.strip_prefix("quirk:")) {
        let (name, on) = q.strip_suffix(":off").map_or((q, true), |name| (name, false));
        world.machines.iter_mut().try_for_each(|m| m.quirk(name, on))?;
    }
    let number = |name: &str| match args.iter().find_map(|a| a.strip_prefix(name)) {
        None => Ok(0),
        Some(n) => {
            let (n, unit) = n.strip_suffix('k').map_or((n, 1), |n| (n, 1 << 10));
            let (n, unit) = n.strip_suffix('m').map_or((n, unit), |n| (n, 1 << 20));
            n.parse().map(|n: u32| n as u64 * unit).map_err(|_| USAGE)
        }
    };
    let small = |name: &str| number(name).and_then(|n| u32::try_from(n).map_err(|_| USAGE));
    let (stack, heap) = (small("stack:")?, number("heap:")?);
    world.machines.iter_mut().for_each(|m| m.limits(stack, heap));
    if args.iter().any(|a| a == "ext4") {
        world.machines.iter_mut().for_each(|m| m.disk.with_ext4(4096));
    }
    if args.iter().any(|a| a == "btrfs") {
        world.machines.iter_mut().for_each(|m| m.disk.with_btrfs(4096));
    }
    if args.iter().any(|a| a == "apfs") {
        world.machines.iter_mut().for_each(|m| m.disk.with_apfs(4096));
    }
    for a in args.iter().filter(|a| determino::jvm::modules::is_option(a)) {
        world.machines.iter_mut().try_for_each(|m| m.option(a))?;
    }
    let given: Vec<String> = args.iter().filter_map(|a| a.strip_prefix("give:")).map(String::from).collect();
    world.machines.iter_mut().for_each(|m| m.arguments(&given));
    if args.iter().any(|a| a.starts_with("processors:")) {
        let n = small("processors:")?.max(1);
        world.machines.iter_mut().for_each(|m| m.processors(n));
    }
    if world.machines.is_empty() {
        return Err(USAGE.into());
    }
    if let Some(options) = args.iter().find_map(|a| a.strip_prefix(DEBUGGER)) {
        let open = determino::debugger::connection::Comes::of(options)?.opens()?;
        if open.listens {
            println!("Listening for transport dt_socket at address: {}", open.port);
        }
        std::process::exit(open.runs(world, true)?);
    }
    let mut hand = Hand { world, steps: 0, counted: Default::default(), kept: Default::default(), last: String::new() };
    let prompt = || {
        print!("> ");
        let _ = std::io::stdout().flush();
    };
    prompt();
    for line in std::io::stdin().lock().lines() {
        let line = line.map_err(|e| e.to_string())?;
        let line = if line.trim().is_empty() { hand.last.clone() } else { line.trim().to_string() };
        if line == "quit" {
            break;
        }
        if !line.is_empty() {
            let before = hand.consoles();
            let answer = hand.command(&line);
            // Before the answer, and also when it is an error: what was said on the way there.
            for (m, (now, was)) in hand.consoles().iter().zip(before).enumerate() {
                now.strip_prefix(&was).unwrap_or("").lines().for_each(|l| println!("console {m}: {l}"));
            }
            match answer {
                Ok(s) if s.is_empty() => {}
                Ok(s) => println!("{s}"),
                Err(s) => println!("error: {s}"),
            }
        }
        hand.last = line;
        prompt();
    }
    Ok(())
}
