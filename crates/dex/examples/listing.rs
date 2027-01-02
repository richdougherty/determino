//! `listing FILE...`: each class of DEX files with its members and their instructions.
use determino_dex::{list, Dex};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    use std::io::Write;
    for file in std::env::args().skip(1) {
        let mut out = String::new();
        list(&Dex::read(&std::fs::read(file)?)?, &mut out)?;
        std::io::stdout().write_all(out.as_bytes())?;
    }
    Ok(())
}
