//! The faults that whoever drives a world can bring about at this moment, as steps.

use crate::guest::Stop;
use crate::world::{Step, World};

/// Which part of a world a fault is one of.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Part {
    Network,
    /// A system call of a thread that fails, or does less than it was asked for.
    Call,
    Thread,
    Process,
    Machine,
}

impl World {
    /// Every step that makes something go wrong and can be done now, by the part of the world that it is one of: a
    /// packet that is lost, doubled or damaged, a connection that is reset or given up, a link that is cut or mended;
    /// a system call that fails with one of its usual errors or does only a part; a thread that wakes for no reason or
    /// can't have what it asks for; a process that is ended; a machine that loses its power.
    ///
    /// Each was tried on a copy, so each can be done. Time and the clocks aren't among them: see [`Step::Tick`],
    /// [`Step::Set`]. Nor are those of the disk that need a place to be chosen: [`Step::Refuse`], [`Step::Evict`], [`Step::Tear`],
    /// [`Step::Rot`], [`Step::DiskSpace`].
    pub fn faults(&self) -> Result<Vec<(Part, Step)>, Stop> {
        use Step::*;
        let mut all = vec![];
        for s in self.can()? {
            match s {
                Lose(_) | Twice(_) | Damage(_) | Reset(..) | GiveUp(..) | Shut(..) => all.push((Part::Network, s)),
                Early(..) => all.push((Part::Thread, s)),
                _ => {}
            }
        }
        let mut tried = vec![];
        for (m, machine) in (0..).zip(&self.machines) {
            for n in (0..self.machines.len() as u32).filter(|n| *n != m) {
                let cut = self.network.cut.contains(&(m, n));
                all.push((Part::Network, if cut { Mend(m, n) } else { Cut(m, n) }));
            }
            for (p, process) in (0..).zip(&machine.processes) {
                for t in (0..process.threads.len() as u32).filter(|t| !self.is_gone((m, p, *t))) {
                    let errors = machine.possible_errors(p, t)?;
                    all.extend(errors.into_iter().map(|e| (Part::Call, Refused(m, p, t, e))));
                    tried.extend([(Part::Call, Short(m, p, t, 1)), (Part::Call, Partly(m, p, t, 1))]);
                    tried.extend([Fail(m, p, t), Wake(m, p, t), Overlook(m, p, t)].map(|s| (Part::Thread, s)));
                }
                if process.threads.iter().any(|t| !t.gone) {
                    // Windows has no signals to send.
                    let signal = (!machine.system.is_windows()).then_some(Signal(m, p, 15));
                    all.extend(signal.into_iter().chain([Kill(m, p)]).map(|s| (Part::Process, s)));
                }
            }
            all.push((Part::Machine, Power(m)));
        }
        all.extend(tried.into_iter().filter(|(_, s)| self.clone().step(*s) == Ok(true)));
        all.sort_by_key(|(part, _)| *part as u8);
        Ok(all)
    }

    /// The steps that cut every link between machines of different groups, both ways. A machine in no group is in
    /// one of its own.
    pub fn partition(&self, groups: &[Vec<u32>]) -> Vec<Step> {
        let group = |m: u32| groups.iter().position(|g| g.contains(&m)).unwrap_or(groups.len() + m as usize);
        let all = 0..self.machines.len() as u32;
        let pairs = all.clone().flat_map(|a| all.clone().map(move |b| (a, b)));
        let apart = pairs.filter(|(a, b)| a != b && group(*a) != group(*b));
        apart.filter(|pair| !self.network.cut.contains(pair)).map(|(a, b)| Step::Cut(a, b)).collect()
    }

    /// The number of the file that a path of a machine's disk leads to, as [`Step::Rot`] and [`Step::Refuse`] take it.
    pub fn file_number(&self, m: u32, path: &str) -> Option<u32> {
        match self.machines.get(m as usize)?.disk.find(path) {
            Ok(crate::disk::Place::Node(n)) => Some(n),
            _ => None,
        }
    }

    /// The steps that mend every link that is cut.
    pub fn heal(&self) -> Vec<Step> {
        self.network.cut.iter().map(|(a, b)| Step::Mend(*a, *b)).collect()
    }
}
