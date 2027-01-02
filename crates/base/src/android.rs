//! The class library of Android's runtime: jars whose classes are all in a few DEX files.

use crate::zip::inflate::{End, Inflate};
use determino_dex::Dex;
use std::collections::BTreeMap;

/// The first jar of the class library, below the root of an Android system. The image goes by this path.
pub const LIBRARY: &str = "apex/com.android.art/javalib/core-oj.jar";

/// The others that `dalvikvm` has in its boot class path, in their order.
const OTHERS: [&str; 6] = [
    "apex/com.android.art/javalib/core-libart.jar",
    "apex/com.android.art/javalib/okhttp.jar",
    "apex/com.android.art/javalib/bouncycastle.jar",
    "apex/com.android.art/javalib/apache-xml.jar",
    "apex/com.android.i18n/javalib/core-icu4j.jar",
    "apex/com.android.conscrypt/javalib/conscrypt.jar",
];

/// What the JVM reads as the file of a class that is in a DEX file: this, the number of the DEX file, and that of the class.
/// Simple: a real one maps the whole file when it starts, and then reads nothing.
pub const PLACE: &[u8; 8] = b"in a dex";

#[derive(Default)]
pub(crate) struct Library {
    pub(crate) dexes: Vec<Dex>,
    /// What each of its files is, by name: resources, and for a class its place.
    pub(crate) files: BTreeMap<String, Vec<u8>>,
    /// The jars themselves, by their paths.
    pub(crate) jars: Vec<(String, Vec<u8>)>,
}

/// Of an Android system in this directory.
pub(crate) fn library(root: &std::path::Path) -> Result<Library, String> {
    let mut all = Library::default();
    for name in [LIBRARY].iter().chain(&OTHERS) {
        let path = root.join(name);
        let jar = match std::fs::read(&path) {
            Ok(jar) => jar,
            Err(e) if *name == LIBRARY => return Err(format!("{}: {e}", path.display())),
            Err(_) => continue,
        };
        all.jars.push((name.to_string(), jar.clone()));
        let files = unpacked(&jar).ok_or(format!("{} isn't a jar", path.display()))?;
        let at = format!("/{name}");
        for (name, bytes) in files {
            if !name.ends_with(".dex") {
                all.files.entry(name).or_insert(bytes);
                continue;
            }
            let dex = Dex::read(&bytes).map_err(|e| format!("{}: {}", path.display(), e.0))?;
            let dex = dex.from_file(if name == "classes.dex" { at.clone() } else { format!("{at}!{name}") });
            for (n, c) in dex.classes.iter().enumerate() {
                let ty = dex.descriptor(c.ty).map_err(|e| e.0)?;
                let name = format!("{}.class", ty.trim_start_matches('L').trim_end_matches(';'));
                let place = [&PLACE[..], &(all.dexes.len() as u32).to_be_bytes(), &(n as u32).to_be_bytes()].concat();
                all.files.entry(name).or_insert(place);
            }
            all.dexes.push(dex);
        }
    }
    Ok(all)
}

/// The files of a ZIP file, in its own order.
pub fn unpacked(zip: &[u8]) -> Option<Vec<(String, Vec<u8>)>> {
    let number = |at: usize, n: usize| Some(zip.get(at..at + n)?.iter().rev().fold(0, |v, b| v << 8 | *b as usize));
    let end = zip.windows(4).rposition(|w| w == b"PK\x05\x06")?;
    let (count, mut at) = (number(end + 10, 2)?, number(end + 16, 4)?);
    let mut all = vec![];
    for _ in 0..count {
        if zip.get(at..at + 4)? != b"PK\x01\x02" {
            return None;
        }
        let (way, packed, size) = (number(at + 10, 2)?, number(at + 20, 4)?, number(at + 24, 4)?);
        let (name, more, says) = (number(at + 28, 2)?, number(at + 30, 2)?, number(at + 32, 2)?);
        let place = number(at + 42, 4)?;
        let text = String::from_utf8(zip.get(at + 46..at + 46 + name)?.to_vec()).ok()?;
        at += 46 + name + more + says;
        let from = place + 30 + number(place + 26, 2)? + number(place + 28, 2)?;
        let bytes = zip.get(from..from + packed)?;
        let bytes = match way {
            0 => bytes.to_vec(),
            8 => {
                let mut out = Vec::with_capacity(size);
                // One more than there is room for shows that it ends there.
                let (end, _) = Inflate::new(false).run(bytes, &mut out, size + 1);
                if end != End::Finished || out.len() != size {
                    return None;
                }
                out
            }
            _ => return None,
        };
        if !text.ends_with('/') {
            all.push((text, bytes));
        }
    }
    Some(all)
}
