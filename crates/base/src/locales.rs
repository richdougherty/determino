//! Which language, country, and character set the variables of a POSIX system ask for: `LC_ALL`, `LC_CTYPE`, `LANG`.

/// The categories that a program sets all at once: one that isn't there, and none is set.
const CATEGORIES: [&str; 6] = ["LC_CTYPE", "LC_MESSAGES", "LC_NUMERIC", "LC_TIME", "LC_COLLATE", "LC_MONETARY"];

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Locale {
    pub language: String,
    pub country: Option<String>,
    pub script: Option<&'static str>,
    /// As the system calls it.
    pub letters: &'static str,
}

impl Locale {
    /// Of a system that has `C`, `C.UTF-8`, and every language with a country in UTF-8 or in western Europe's letters,
    /// where its name says so: `de_DE.UTF-8`.
    fn read(name: &str) -> Option<Locale> {
        let (name, variant) = name.split_once('@').unwrap_or((name, ""));
        let (place, letters) = name.split_once('.').unwrap_or((name, ""));
        let known = match &*letters.replace('-', "").to_ascii_lowercase() {
            "utf8" => Some("UTF-8"),
            "iso88591" => Some("ISO-8859-1"),
            "iso885915" => Some("ISO-8859-15"),
            _ => None,
        };
        let english = |country: Option<&str>, letters| {
            Some(Locale { language: "en".into(), country: country.map(Into::into), script: None, letters })
        };
        match place {
            "C" | "POSIX" if letters.is_empty() => return english(Some("US"), "ANSI_X3.4-1968"),
            "C" if known == Some("UTF-8") => return english(None, "UTF-8"),
            _ => {}
        }
        let (language, country) = place.split_once('_')?;
        let is = |s: &str, sizes: [usize; 2], letter: fn(&u8) -> bool| {
            sizes.contains(&s.len()) && s.as_bytes().iter().all(letter)
        };
        if !is(language, [2, 3], u8::is_ascii_lowercase) || !is(country, [2, 2], u8::is_ascii_uppercase) {
            return None;
        }
        let script = match variant {
            "latin" => Some("Latn"),
            "cyrillic" => Some("Cyrl"),
            _ => None,
        };
        Some(Locale { language: language.into(), country: Some(country.into()), script, letters: known? })
    }

    /// Of what is shown, and of letters and numbers; none if no variable says anything.
    pub fn of(variable: impl Fn(&str) -> Option<String>) -> Option<[Locale; 2]> {
        let says = |name: &str| variable(name).filter(|v| !v.is_empty());
        let (all, other) = (says("LC_ALL"), says("LANG"));
        let of = |category: &str| all.clone().or_else(|| says(category)).or_else(|| other.clone());
        if CATEGORIES.iter().all(|c| of(c).is_none()) {
            return None;
        }
        let read = |category: &str| Locale::read(&of(category).unwrap_or("C".into()));
        let c = || Locale::read("C").expect("it is there");
        let are_there = CATEGORIES.iter().all(|c| read(c).is_some());
        Some(["LC_MESSAGES", "LC_CTYPE"].map(|m| read(m).filter(|_| are_there).unwrap_or_else(c)))
    }
}

/// Where ISO-8859-15 has another letter than ISO-8859-1.
const WITH_THE_EURO: [(u8, char); 8] =
    [(0xa4, '€'), (0xa6, 'Š'), (0xa8, 'š'), (0xb4, 'Ž'), (0xb8, 'ž'), (0xbc, 'Œ'), (0xbd, 'œ'), (0xbe, 'Ÿ')];

/// The text that a JVM makes of UTF-8 for which it uses these letters.
pub fn misread(text: &str, letters: &str) -> String {
    let is_ascii = letters.starts_with("ANSI");
    match letters {
        "UTF-8" => text.into(),
        _ if is_ascii => text.bytes().map(|b| if b > 127 { '\u{fffd}' } else { b as char }).collect(),
        "ISO-8859-15" => {
            text.bytes().map(|b| WITH_THE_EURO.iter().find(|l| l.0 == b).map_or(b as char, |l| l.1)).collect()
        }
        _ => text.bytes().map(|b| b as char).collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::{misread, Locale};

    #[test]
    fn text_is_misread_in_the_letters_of_the_locale() {
        // ä and ¤ are C3 A4 and C2 A4.
        assert_eq!(misread("ä", "UTF-8"), "ä");
        assert_eq!(misread("ä", "ISO-8859-1"), "Ã¤");
        assert_eq!(misread("ä", "ISO-8859-15"), "Ã€");
        assert_eq!(misread("aä", "ANSI_X3.4-1968"), "a\u{fffd}\u{fffd}");
    }

    /// As JDK 21 told them, on a computer that had these.
    #[test]
    fn a_locale_is_named_by_variables_and_one_that_isnt_there_unsets_all() {
        let told = |variables: &[(&str, &str)]| {
            let value = |name: &str| variables.iter().find(|v| v.0 == name).map(|v| v.1.to_string());
            let show = |l: &Locale| {
                let country = l.country.clone().unwrap_or_default();
                format!("{} {country} {}", l.language, l.letters)
            };
            Locale::of(value).map(|[shown, letters]| [show(&shown), show(&letters)])
        };
        let (german, english) = ("de DE UTF-8", "en US ANSI_X3.4-1968");
        for (variables, shown, letters) in [
            (&[("LC_ALL", "C")][..], english, english),
            (&[("LC_ALL", "C.UTF-8")], "en  UTF-8", "en  UTF-8"),
            (&[("LC_ALL", ""), ("LANG", "de_DE.UTF-8")], german, german),
            (&[("LC_ALL", "C"), ("LANG", "de_DE.UTF-8")], english, english),
            (&[("LANG", "de_DE.UTF-8"), ("LC_CTYPE", "fr_CA.utf8")], german, "fr CA UTF-8"),
            (&[("LANG", "de_DE.UTF-8"), ("LC_MESSAGES", "C")], english, german),
            (&[("LC_MESSAGES", "de_DE.UTF-8")], german, english),
            (&[("LANG", "de_DE.UTF-8"), ("LC_NUMERIC", "xx")], english, english),
            (&[("LANG", "en_US.ISO-8859-1")], "en US ISO-8859-1", "en US ISO-8859-1"),
        ] {
            assert_eq!(told(variables), Some([shown.to_string(), letters.to_string()]), "{variables:?}");
        }
        assert_eq!(told(&[("TZ", "UTC")]), None);
    }
}
