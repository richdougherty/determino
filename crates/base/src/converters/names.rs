//! The names of converters, from `cnvalias.icu`: each has those of several standards, and a name may be that of several
//! converters in different standards.

/// An option at the end of a name.
pub(super) const SWAP: &str = ",swaplfnl";

#[derive(Debug, Default)]
pub(super) struct Names {
    /// ICU's own.
    pub(super) names: Vec<String>,
    standards: Vec<String>,
    /// All names as they are compared, in order, with the converter.
    any: Vec<(String, usize)>,
    /// By standard, the last of which is for all names, and then by converter.
    lists: Vec<Vec<Vec<String>>>,
    /// Names that stand for several converters.
    ambiguous: Vec<String>,
}

#[derive(Default)]
pub(super) struct Options {
    pub(super) version: u32,
    pub(super) swaps: bool,
    pub(super) locale: String,
}

/// Case, zeros at the start of a number and all but letters and digits don't matter.
pub(super) fn compared(name: &str) -> String {
    let all: Vec<char> = name.chars().collect();
    let (mut made, mut in_number) = (String::new(), false);
    for (n, c) in all.iter().enumerate() {
        match c {
            '0' if !in_number && all.get(n + 1).is_some_and(|c| c.is_ascii_digit()) => continue,
            '0' => {}
            _ => in_number = c.is_ascii_digit(),
        }
        if c.is_ascii_alphanumeric() {
            made.push(c.to_ascii_lowercase());
        }
    }
    made
}

impl Names {
    pub(super) fn read(data: &[u8]) -> Option<Self> {
        let data = data.get(u16::from_le_bytes(data.get(..2)?.try_into().ok()?) as usize..)?;
        let size = |n: usize| Some(u32::from_le_bytes(data.get(4 * n..4 * n + 4)?.try_into().ok()?) as usize);
        let unit = |n: usize| Some(u16::from_le_bytes(data.get(2 * n..2 * n + 2)?.try_into().ok()?) as usize);
        let count = size(0)?;
        let mut parts = vec![];
        let mut at = 2 * (count + 1);
        for n in 1..=count {
            parts.push((at, size(n)?));
            at += size(n)?;
        }
        let units = |n: usize| (parts[n].0..parts[n].0 + parts[n].1).map(unit).collect::<Option<Vec<_>>>();
        let text = |n: usize| {
            let bytes = data.get(2 * (parts[7].0 + n)..)?.split(|b| *b == 0).next()?;
            Some(String::from_utf8_lossy(bytes).into_owned())
        };
        let texts = |n: Vec<usize>| n.into_iter().map(text).collect::<Option<Vec<_>>>();
        let (names, standards) = (texts(units(0)?)?, texts(units(1)?)?);
        let any = texts(units(2)?)?;
        let of = units(3)?;
        // The two highest bits: has the name an option in it, and is it that of several?
        let ambiguous = any.iter().zip(&of).filter(|(_, n)| *n & 0x8000 != 0).map(|(a, _)| compared(a)).collect();
        let any = any.iter().zip(of).map(|(a, n)| (compared(a), n & 0xfff)).collect();
        let (table, rows) = (units(4)?, units(5)?);
        let list = |at: usize| match at {
            0 => Some(vec![]),
            _ => texts(rows.get(at + 1..at + 1 + rows.get(at)?)?.to_vec()),
        };
        let lists = table.chunks(names.len()).map(|row| row.iter().map(|at| list(*at)).collect::<Option<_>>());
        Some(Self { lists: lists.collect::<Option<_>>()?, names, standards, any, ambiguous })
    }

    fn find(&self, name: &str) -> Option<usize> {
        let name = compared(name);
        self.any.binary_search_by(|(n, _)| n.as_str().cmp(&name)).ok().map(|n| self.any[n].1)
    }

    /// The number of a converter. A name may have `x-` ahead of it.
    pub(super) fn converter(&self, name: &str) -> Option<usize> {
        if name.is_empty() {
            return None;
        }
        self.find(name).or_else(|| self.find(name.strip_prefix("x-")?))
    }

    /// ICU's own name, if it is known, and the options that stood behind the name or stand behind ICU's own.
    pub(super) fn resolve(&self, name: &str) -> (String, Options) {
        let mut options = Options::default();
        let given = options.take(name);
        match self.converter(&given) {
            Some(n) => {
                let name = options.take(&self.names[n]);
                (name, options)
            }
            None => (given, options),
        }
    }

    pub(super) fn of_standard(&self, name: &str, standard: &str) -> Vec<&str> {
        let Some(row) = self.standards.iter().position(|s| s.eq_ignore_ascii_case(standard)) else { return vec![] };
        // The last is for ICU's own use.
        let (Some(n), true) = (self.find(name), row + 1 < self.standards.len()) else { return vec![] };
        // A standard may have other names for it, and none that it prefers. Then it counts as having none.
        let has_none = |list: &Vec<String>| list.first().is_none_or(|n| n.is_empty());
        let mut list = &self.lists[row][n];
        let bare = compared(name);
        if has_none(list) && self.ambiguous.contains(&bare) {
            // Another converter that has the name too, in any standard, and that this one names.
            let has = |row: &Vec<Vec<String>>, c: usize| row[c].iter().any(|a| compared(a) == bare);
            let others = self.lists.iter().flat_map(|row| (0..self.names.len()).filter(move |c| has(row, *c)));
            if let Some(c) = others.into_iter().find(|c| !has_none(&self.lists[row][*c])) {
                list = &self.lists[row][c];
            }
        }
        if has_none(list) {
            return vec![];
        }
        list.iter().map(|n| n.as_str()).collect()
    }

    pub(super) fn all_of(&self, name: &str) -> Vec<&str> {
        let Some(n) = self.find(name) else { return vec![] };
        self.lists.last().map_or(vec![], |row| row[n].iter().map(|n| n.as_str()).collect())
    }
}

impl Options {
    /// Takes them from behind a name and returns the name.
    fn take(&mut self, name: &str) -> String {
        let mut parts = name.split(',');
        let name = parts.next().unwrap_or_default().into();
        for part in parts {
            if let Some(version) = part.strip_prefix("version=") {
                match version.chars().next() {
                    None => self.version = 0,
                    Some(c) => self.version = c.to_digit(10).unwrap_or(self.version),
                }
            } else if let Some(locale) = part.strip_prefix("locale=") {
                self.locale = locale.into();
            } else if part.starts_with(&SWAP[1..]) {
                self.swaps = true;
            }
        }
        name
    }
}
