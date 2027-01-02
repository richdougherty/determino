//! A key as text, as the library prints it.

use super::ec::EcKey;
use super::key::Key;
use determino_base::crypto::big::{bits, to_bytes};

/// What is printed of a key, each write by itself: so many spaces before each line.
struct Lines(usize, Vec<String>);

impl Lines {
    fn text(&mut self, text: impl Into<String>) {
        self.1.push(text.into());
    }

    fn spaces(&mut self, more: usize) {
        (0..self.0 + more).for_each(|_| self.text(" "));
    }

    /// Bytes in lines of 15, as OpenSSL prints them.
    fn hex(&mut self, all: &[u8]) {
        for (i, b) in all.iter().enumerate() {
            if i % 15 == 0 {
                self.text("\n");
                self.spaces(4);
            }
            self.text(format!("{b:02x}{}", if i + 1 == all.len() { "" } else { ":" }));
        }
        self.text("\n");
    }

    fn number(&mut self, name: &str, n: &[u32]) {
        self.spaces(0);
        match n {
            [] => self.text(format!("{name} 0\n")),
            [_] | [_, _] => {
                let n = n.iter().rev().fold(0u64, |all, w| all << 32 | *w as u64);
                self.text(format!("{name} {n} ({n:#x})\n"));
            }
            _ => {
                self.text(name);
                // With a byte before it where its first bit is set.
                self.hex(&to_bytes(n, bits(n) / 8 + 1).expect("room"));
            }
        }
    }
}

impl Key {
    /// Each write by itself, with so many spaces before each line.
    pub(crate) fn printed(&self, only_parameters: bool, spaces: usize) -> Vec<String> {
        let mut out = Lines(spaces, vec![]);
        out.spaces(0);
        match self {
            Key::Rsa(k) | Key::JavasRsa(k, _) if !only_parameters => {
                out.text(format!("Public-Key: ({} bit)\n", bits(&k.n)));
                out.number("Modulus:", &k.n);
                k.e.iter().for_each(|e| out.number("Exponent:", e));
            }
            Key::Ec(EcKey { curve, .. }) | Key::JavasEc(curve, _) => {
                let curve = ["unknown curve", "P-224", "P-256", "P-384", "P-521"][curve.number];
                if only_parameters {
                    out.text(format!("ECDSA-Parameters: ({curve})\n"));
                } else {
                    out.text(format!("Public-Key: ({curve})\n"));
                }
                if let (false, Key::Ec(k)) = (only_parameters, self) {
                    out.spaces(0);
                    out.text("pub:");
                    out.hex(&k.curve.written(&k.point));
                }
            }
            _ => out
                .text(format!("{} algorithm unsupported\n", if only_parameters { "Parameters" } else { "Public Key" })),
        }
        out.1
    }
}
