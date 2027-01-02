use determino_dex::{decode, Dex};

const SHAPES: &[u8] = include_bytes!("Shapes.dex");

/// The expected listing was compared with what `dexdump` of Android 16 says of the same file, instruction by instruction.
#[test]
fn a_file_that_d8_made_is_read_as_dexdump_reads_it() {
    let dex = Dex::read(SHAPES).unwrap();
    let mut out = String::new();
    determino_dex::list(&dex, &mut out).unwrap();
    assert_eq!(out, include_str!("Shapes.expected"));
}

#[test]
fn strings_keep_their_halves_of_surrogates() {
    let dex = Dex::read(SHAPES).unwrap();
    let all: Vec<Vec<u16>> = (0..dex.strings()).map(|s| dex.units(s).unwrap()).collect();
    assert!(all.iter().any(|u| u[..] == [0xd800, 0xe9, 0]), "{all:x?}");
}

/// Whatever is in it, a file is read or refused.
#[test]
fn a_broken_file_is_refused_and_nothing_else_happens() {
    let all = |bytes: &[u8]| {
        let dex = Dex::read(bytes)?;
        for c in &dex.classes {
            for code in c.direct.iter().chain(&c.virtuals).filter_map(|m| m.code.as_ref()) {
                for (_, insn) in decode(&code.units)? {
                    dex.text(&insn)?;
                }
            }
        }
        Ok::<_, determino_dex::Wrong>(())
    };
    all(SHAPES).unwrap();
    for end in 0..SHAPES.len() {
        let _ = all(&SHAPES[..end]);
    }
    for at in 0..SHAPES.len() {
        for with in [0, 1, 0x7f, 0x80, 0xff] {
            let mut bytes = SHAPES.to_vec();
            bytes[at] = with;
            let _ = all(&bytes);
        }
    }
}

/// One of version 41 has a longer header, which tells where it is in a file that can hold several.
#[test]
fn a_file_of_version_41_is_read_if_it_is_the_only_one() {
    let file = |all: u32, at: u32| {
        let mut b = b"dex\n041\0".to_vec();
        b.resize(120, 0);
        b.extend(0u32.to_le_bytes());
        for (place, n) in [(32, 124), (36, 120), (40, 0x1234_5678), (52, 120), (112, all), (116, at)] {
            b[place..place + 4].copy_from_slice(&u32::to_le_bytes(n));
        }
        b
    };
    assert_eq!(determino_dex::Dex::read(&file(124, 0)).ok().map(|d| (d.version, d.classes.len())), Some((41, 0)));
    assert!(determino_dex::Dex::read(&file(500, 0)).is_err());
    assert!(determino_dex::Dex::read(&file(500, 124)).is_err());
}
