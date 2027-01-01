//! `-agentlib:jdwp=...`, as for the `java` command: a debugger comes over a socket of the real computer, and only from that
//! computer. What the program says is printed, and lines that somebody types are typed at the machine's console.

use super::wire::{packet, GREETING};
use super::Debugger;
use crate::world::World;
use std::io::{BufRead, Read, Write};
use std::net::{Ipv4Addr, TcpListener, TcpStream};
use std::sync::mpsc::{channel, Receiver, Sender};
use std::time::Duration;

/// How the debugger comes.
pub struct TransportConfig {
    /// It connects to us, or we to it.
    listens: bool,
    /// The program waits for it.
    waits: bool,
    port: u16,
}

enum Said {
    Comes(TcpStream),
    Packet(Vec<u8>),
    Typed(String),
    /// The debugger is gone.
    Goes,
}

/// So many steps go by before the connection is looked at.
const AT_ONCE: u64 = 200_000;

impl TransportConfig {
    /// `transport=dt_socket,server=y,suspend=n,address=5005`, in any order.
    pub fn of(options: &str) -> Result<TransportConfig, String> {
        let (mut comes, mut transport) = (TransportConfig { listens: false, waits: true, port: 0 }, "");
        let truth = |v: &str| match v {
            "y" => Ok(true),
            "n" => Ok(false),
            _ => Err(format!("neither y nor n: {v}")),
        };
        for option in options.split(',') {
            match option.split_once('=').ok_or(format!("not understood: {option}"))? {
                ("transport", t) => transport = t,
                ("server", v) => comes.listens = truth(v)?,
                ("suspend", v) => comes.waits = truth(v)?,
                ("address", a) => {
                    let (host, port) = a.rsplit_once(':').unwrap_or(("localhost", a));
                    if !["localhost", "127.0.0.1", "*"].contains(&host) {
                        return Err(format!("only a debugger on this computer: {host}"));
                    }
                    comes.port = port.parse().map_err(|_| format!("no port: {port}"))?;
                }
                // Whether it says that it listens.
                ("quiet", _) => {}
                (name, _) => return Err(format!("not here: {name} for a debugger")),
            }
        }
        if transport != "dt_socket" {
            return Err("a debugger comes by transport=dt_socket".into());
        }
        Ok(comes)
    }

    /// Another computer can't reach it: one of any address is of this computer, too.
    pub fn open(&self) -> Result<Open, String> {
        let (sends, said) = channel();
        let at = (Ipv4Addr::LOCALHOST, self.port);
        let mut port = self.port;
        if self.listens {
            let listener = TcpListener::bind(at).map_err(|e| format!("port {port}: {e}"))?;
            port = listener.local_addr().map_err(|e| e.to_string())?.port();
            let sends = sends.clone();
            // One after another: who comes while another is there waits for its end.
            std::thread::spawn(move || {
                while let Ok((stream, _)) = listener.accept() {
                    let _ = hears(stream, &sends);
                }
            });
        } else {
            let stream = TcpStream::connect(at).map_err(|e| format!("no debugger at port {port}: {e}"))?;
            let sends = sends.clone();
            std::thread::spawn(move || hears(stream, &sends));
        }
        Ok(Open { port, listens: self.listens, waits: self.waits, sends, said })
    }
}

/// A port at which a debugger is waited for, or a connection to one.
pub struct Open {
    pub port: u16,
    pub listens: bool,
    waits: bool,
    sends: Sender<Said>,
    said: Receiver<Said>,
}

impl Open {
    /// The first machine's first JVM goes on under the debugger to its end: how that was. If `typed`, the lines of our own
    /// standard input are typed at the machine's console.
    pub fn serve(self, mut world: World, typed: bool) -> Result<i32, String> {
        if world.machines.first().and_then(|m| m.processes.first()).is_none_or(|p| p.jvm().is_none()) {
            return Err("a debugger needs a Java program on the first machine".into());
        }
        world.run_until_main((0, 0, 0), |_, _| {}).map_err(|e| e.to_string())?;
        let sends = self.sends;
        if typed {
            std::thread::spawn(move || {
                for line in std::io::stdin().lock().lines().map_while(Result::ok) {
                    if sends.send(Said::Typed(line)).is_err() {
                        return;
                    }
                }
            });
        }
        follows(Debugger::new(world, (0, 0)), self.waits, &self.said)
    }
}

/// Somebody who has connected has to greet within this time.
const GREETS_WITHIN: Duration = Duration::from_secs(10);

/// Waits for the debugger's greeting, tells of it, and passes on each packet that comes, until it goes. Whoever doesn't greet was
/// never there.
fn hears(mut stream: TcpStream, sends: &Sender<Said>) -> std::io::Result<()> {
    let mut greeting = [0; GREETING.len()];
    stream.set_read_timeout(Some(GREETS_WITHIN))?;
    stream.read_exact(&mut greeting)?;
    if greeting != *GREETING {
        return Ok(());
    }
    stream.set_read_timeout(None)?;
    stream.set_nodelay(true)?;
    if sends.send(Said::Comes(stream.try_clone()?)).is_err() {
        return Ok(());
    }
    let heard = passes_on(&mut stream, sends);
    let _ = sends.send(Said::Goes);
    heard
}

fn passes_on(stream: &mut TcpStream, sends: &Sender<Said>) -> std::io::Result<()> {
    let (mut come, mut some) = (vec![], [0; 4096]);
    loop {
        let n = stream.read(&mut some)?;
        if n == 0 {
            return Ok(());
        }
        come.extend(&some[..n]);
        while let Some(p) = packet(&mut come).map_err(std::io::Error::other)? {
            if sends.send(Said::Packet(p)).is_err() {
                return Ok(());
            }
        }
    }
}

fn follows(mut debugger: Debugger, waits: bool, said: &Receiver<Said>) -> Result<i32, String> {
    let mut stream: Option<TcpStream> = None;
    let mut printed = 0;
    // Until the debugger is there, or nobody waits for it.
    let mut stands = waits;
    if !waits {
        debugger.resume_all();
    }
    loop {
        let goes = !stands && debugger.is_running();
        let next = said.try_recv().ok();
        let mut moved = next.is_some();
        match next {
            Some(Said::Comes(mut s)) => {
                // Only the first finds the program at its beginning. One that is gone already is told of by `Goes`.
                let begun = debugger.begin(stands);
                let _ = s.write_all(GREETING).and_then(|()| s.write_all(&begun));
                stream = Some(s);
                stands = false;
            }
            Some(Said::Packet(p)) => {
                let answer = debugger.handle_packet(&p);
                if let Some(s) = &mut stream {
                    let _ = s.write_all(&answer);
                }
            }
            Some(Said::Typed(line)) => debugger.world.type_text(0, &format!("{line}\n")),
            Some(Said::Goes) => {
                // This closes the connection: whoever hears has let go of it.
                stream = None;
                debugger.detach();
            }
            None if goes => {
                let (events, went) = debugger.run_for(AT_ONCE).map_err(|e| e.to_string())?;
                if let (Some(s), false) = (&mut stream, events.is_empty()) {
                    let _ = s.write_all(&events);
                }
                moved = went;
            }
            None => {}
        }
        // Byte for byte: the program may be in the middle of a character.
        let console = &debugger.world.machines[0].console;
        if console.len() > printed {
            let mut out = std::io::stdout();
            let _ = out.write_all(&console[printed..]).and_then(|()| out.flush());
            printed = console.len();
        }
        if debugger.has_ended() {
            return Ok(debugger.status().unwrap_or(0));
        }
        if !moved {
            std::thread::sleep(Duration::from_millis(5));
        }
    }
}
