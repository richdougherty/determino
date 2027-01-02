//! The `BIO`s over Java's streams: what the library reads from them and writes to them, while Java's code does both.

use crate::jvm::native::art::crypto::errors::{gone, null, wrong, Why, ELSE, REASONS};
use crate::jvm::native::art::crypto::{Objects, Thing};
use crate::jvm::Trouble;
use determino_base::crypto::tls::signatures::Private;
use determino_base::crypto::x509::pem::{Block, Element as Whole};
use determino_base::crypto::x509::printed::Out;
use determino_base::crypto::x509::{self};
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// How far it is with what it reads.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) enum Taking {
    Lines(Block),
    Bytes(Whole),
    /// What the block was called, if it was one, or what is wrong.
    Done(Result<(String, Vec<u8>), (String, String)>),
}

/// A `BIO` over a stream of Java's.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Stream {
    /// Objects stay where they are.
    object: i64,
    /// Whether its end is one, and not only for now.
    pub(super) ends: bool,
    pub(super) taking: Option<Taking>,
    pub(super) writes: VecDeque<Vec<u8>>,
    /// What went wrong behind the last write.
    wrong: Option<(String, String)>,
}

impl Stream {
    pub(crate) fn object(&self) -> i64 {
        self.object
    }

    /// How many bytes to ask for next, or 0 if it has what it needs.
    pub(crate) fn wants(&mut self) -> i64 {
        match &self.taking {
            Some(Taking::Lines(_)) => 65,
            Some(Taking::Bytes(b)) => match b.wants() {
                Some(n) => n as i64,
                None => {
                    let Some(Taking::Bytes(b)) = self.taking.take() else { unreachable!("seen just before") };
                    self.taking = Some(Taking::Done(Ok((String::new(), b.held()))));
                    0
                }
            },
            _ => 0,
        }
    }

    /// What came: nothing at the end.
    pub(crate) fn takes(&mut self, read: Vec<u8>) {
        let done = match &mut self.taking {
            Some(Taking::Lines(b)) => b.takes(read),
            Some(Taking::Bytes(b)) => b.takes(&read).err().map(Err),
            _ => unreachable!("nothing was wanted"),
        };
        if let Some(done) = done {
            self.taking = Some(Taking::Done(done.map_err(said)));
        }
    }

    /// The next write, or none any more.
    pub(crate) fn next(&mut self) -> Result<Option<Vec<u8>>, Trouble> {
        match (self.writes.pop_front(), &self.wrong) {
            (Some(w), _) => Ok(Some(w)),
            (None, None) => Ok(None),
            (None, Some(_)) => {
                let e = why(&self.wrong.take().expect("seen just before"));
                Err(wrong(e.0, e.1, ELSE))
            }
        }
    }
}

/// As it was before it was written down.
fn why(said: &(String, String)) -> Why {
    let one = REASONS.iter().find(|r| r.0 == said.0 && r.1 == said.1);
    one.map_or(x509::UNTOLD, |r| (r.0, r.1))
}

fn said(why: Why) -> (String, String) {
    (why.0.into(), why.1.into())
}

impl Objects {
    pub(crate) fn stream(&mut self, n: i64) -> Result<&mut Stream, Trouble> {
        if n == 0 {
            return Err(null(Some("bio == null")));
        }
        match self.things.get_mut(&n) {
            Some(Thing::Stream(s)) => Ok(s),
            _ => Err(gone("a stream")),
        }
    }

    pub(crate) fn adds_stream(&mut self, object: i64, ends: bool) -> Result<Option<i64>, Trouble> {
        if object == 0 {
            return Err(null(Some("stream == null")));
        }
        let stream = Stream { object, ends, taking: None, writes: VecDeque::new(), wrong: None };
        Ok(Some(self.adds(Thing::Stream(stream))))
    }

    /// The objects of Java's that the library holds: streams, and keys.
    pub(crate) fn held(&self) -> impl Iterator<Item = i64> + '_ {
        let of_links = self.tls.links.values().filter_map(|l| match l.config.credential.private {
            Some(Private::ElsewhereRsa(object, _) | Private::ElsewhereEc(object, _)) => Some(object),
            _ => None,
        });
        self.things.values().map(|t| t.of_java()).chain(of_links).filter(|o| *o != 0)
    }

    /// What a stream gave.
    pub(super) fn taken(&mut self, n: i64, class: &'static str) -> Result<(String, Vec<u8>), Trouble> {
        let Some(Taking::Done(done)) = self.stream(n)?.taking.take() else { unreachable!("read to the end before") };
        done.map_err(|e| why(&e)).map_err(|e| wrong(e.0, e.1, class))
    }

    /// Hands over what was printed.
    pub(super) fn prints(&mut self, n: i64, out: Out, made: Result<(), Why>) -> Result<Option<i64>, Trouble> {
        if let Some(name) = out.untold {
            let says = format!("what BoringSSL on Android calls {name} isn't modelled");
            return Err(crate::guest::Stop(says).into());
        }
        let stream = self.stream(n)?;
        stream.writes = out.writes.into();
        stream.wrong = made.err().map(said);
        Ok(None)
    }
}
