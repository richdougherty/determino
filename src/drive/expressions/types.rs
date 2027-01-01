//! Types as Java's source has them, of the descriptors and signatures of class files (JVMS 4.3 and 4.7.9.1).

/// What a class is called in source, by its name in a class file.
pub(super) type Names<'a> = dyn Fn(&str) -> String + 'a;

/// A type, and which type variables it names.
pub(super) fn of_signature(signature: &str, names: &Names, variables: &mut Vec<String>) -> Option<String> {
    let mut s = Signature { left: signature, names, variables };
    s.one().filter(|_| s.left.is_empty())
}

/// What a class or a method has between `<` and `>`, without these; empty if there is nothing. And the variables.
pub(super) fn parameters(signature: &str, names: &Names) -> Option<(String, Vec<String>)> {
    let Some(left) = signature.strip_prefix('<') else { return Some(Default::default()) };
    let mut s = Signature { left, names, variables: &mut vec![] };
    let (mut all, mut own) = (vec![], vec![]);
    while !s.skips('>') {
        let name = s.until(':')?;
        let mut bounds = vec![];
        loop {
            if !s.left.starts_with(':') {
                bounds.push(s.one()?);
            }
            if !s.skips(':') {
                break;
            }
        }
        all.push(format!("{name} extends {}", bounds.join(" & ")));
        own.push(name);
    }
    Some((all.join(", "), own))
}

struct Signature<'a> {
    left: &'a str,
    names: &'a Names<'a>,
    variables: &'a mut Vec<String>,
}

impl Signature<'_> {
    fn skips(&mut self, c: char) -> bool {
        let rest = self.left.strip_prefix(c);
        self.left = rest.unwrap_or(self.left);
        rest.is_some()
    }

    /// What is before this, which is left out.
    fn until(&mut self, c: char) -> Option<String> {
        let (found, rest) = self.left.split_once(c)?;
        self.left = rest;
        Some(found.into())
    }

    fn one(&mut self) -> Option<String> {
        let first = self.left.chars().next()?;
        self.left = &self.left[first.len_utf8()..];
        let simple = match first {
            'Z' => "boolean",
            'B' => "byte",
            'C' => "char",
            'S' => "short",
            'I' => "int",
            'J' => "long",
            'F' => "float",
            'D' => "double",
            '[' => return self.one().map(|of| of + "[]"),
            'T' => {
                let name = self.until(';')?;
                self.variables.push(name.clone());
                return Some(name);
            }
            'L' => return self.class(),
            _ => return None,
        };
        Some(simple.into())
    }

    fn class(&mut self) -> Option<String> {
        let end = self.left.find([';', '<'])?;
        let (name, rest) = self.left.split_at(end);
        self.left = rest;
        let mut out = (self.names)(name);
        loop {
            if self.skips('<') {
                out += "<";
                while !self.skips('>') {
                    if !out.ends_with('<') {
                        out += ", ";
                    }
                    if self.skips('*') {
                        out += "?";
                        continue;
                    }
                    if self.skips('+') {
                        out += "? extends ";
                    } else if self.skips('-') {
                        out += "? super ";
                    }
                    out += &self.one()?;
                }
                out += ">";
            } else if self.skips('.') {
                let end = self.left.find([';', '<', '.'])?;
                let (name, rest) = self.left.split_at(end);
                self.left = rest;
                out += &format!(".{name}");
            } else {
                return self.skips(';').then_some(out);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn source(signature: &str) -> Option<String> {
        of_signature(signature, &|n| n.replace(['/', '$'], "."), &mut vec![])
    }

    #[test]
    fn signatures_are_written_as_source() {
        for (signature, is) in [
            ("I", "int"),
            ("[[J", "long[][]"),
            ("Ljava/util/Map$Entry;", "java.util.Map.Entry"),
            (
                "Ljava/util/Map<Ljava/lang/String;Ljava/util/List<[I>;>;",
                "java.util.Map<java.lang.String, java.util.List<int[]>>",
            ),
            ("LBox<*+TT;>;", "Box<?, ? extends T>"),
            ("LBox<**>;", "Box<?, ?>"),
            ("LBox<-LA;*>.In<LB;>;", "Box<? super A, ?>.In<B>"),
        ] {
            assert_eq!(source(signature).as_deref(), Some(is));
        }
        assert_eq!(source("LBox"), None);
        let all = parameters("<T:Ljava/lang/Object;U::LA<TT;>;:LB;>(TT;)V", &|n| n.replace('/', ".")).unwrap();
        assert_eq!(all, ("T extends java.lang.Object, U extends A<T> & B".into(), vec!["T".into(), "U".into()]));
        assert_eq!(parameters("(I)V", &|n| n.into()).unwrap(), Default::default());
    }
}
