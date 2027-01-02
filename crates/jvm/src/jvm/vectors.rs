//! The Vector API (`jdk.incubator.vector`). Each of its operations has a body in Java, which does it lane by lane: that is what
//! HotSpot's interpreter runs, and what runs here. The JVM says only how wide a processor's vectors are.

use crate::jvm::{Flavour, Jvm, Trouble};

const WIDTH: &str = "-XX:MaxVectorSize=";

pub(crate) fn is_of_vectors(option: &str) -> bool {
    option.starts_with(WIDTH)
}

impl Jvm {
    /// The widest vectors of the processor, in bytes: those of AVX2, NEON, or VSX. HotSpot for ARM of 32 bits uses half of
    /// what NEON has, and on s390x a register for numbers. A RISC-V one has none here, as without the extension V.
    fn usual_width(&self) -> u32 {
        match &*self.architecture {
            "amd64" | "i386" => 32,
            "arm" | "s390x" => 8,
            "riscv64" => 0,
            _ => 16,
        }
    }

    /// `-XX:MaxVectorSize=`, if it is that one.
    pub(crate) fn vector_option(&mut self, text: &str) -> Option<Result<(), String>> {
        let n = text.strip_prefix(WIDTH)?;
        match self.flavour {
            Flavour::OpenJ9 => {
                return Some(Err(format!("not an option that this JVM has: {text}")));
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let most = match &*self.architecture {
            "riscv64" => return Some(Err(format!("this processor has no vectors: {text}"))),
            "amd64" | "i386" => 64,
            "s390x" => 8,
            _ => 16,
        };
        Some(match n.parse() {
            Ok(n) if (4..=most).contains(&n) && u32::is_power_of_two(n) => {
                self.vectors = n;
                Ok(())
            }
            _ => Err(format!("not a width in bytes that this processor has: {text}")),
        })
    }

    /// Of what a processor can do, by the names that HotSpot has for it, what is about vectors.
    pub(crate) fn vector_features(&self) -> &'static str {
        match (&*self.architecture, self.vectors) {
            ("amd64" | "i386", 64) => "avx, avx2, fma, avx512f, avx512dq, avx512cd, avx512bw, avx512vl",
            ("amd64" | "i386", _) => "avx, avx2, fma",
            ("aarch64", _) => "fp, asimd",
            _ => "",
        }
    }

    /// How many values of this primitive type the widest vector has. -1: it is no type of a vector's.
    pub(crate) fn lanes(&self, class: u32) -> Result<i64, Trouble> {
        let width = if self.vectors == 0 { self.usual_width() } else { self.vectors };
        if width == 0 {
            return Ok(-1);
        }
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let each = match &*self.classes[class as usize].name {
            "byte" => 1,
            "short" => 2,
            "int" | "float" => 4,
            "long" | "double" => 8,
            _ if is_openj9 => {
                return Err(Trouble::Throw("java/lang/IllegalArgumentException", None));
            }
            "boolean" => 1,
            "char" => 2,
            _ => return Ok(-1),
        };
        Ok((width / each) as i64)
    }
}
