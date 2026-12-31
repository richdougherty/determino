//! What a terminal of a machine shows: the letters that a program's output leaves on its screen, and where the cursor is.
//! And what such a terminal answers to a program that asks, for example for the cursor's place, as xterm does. The sequences
//! are those of ECMA-48 and of the DEC terminals, by xterm's list of control sequences; colours and styles are left out.

use super::Machine;

/// The screen of a terminal.
pub struct Screen {
    rows: Vec<Vec<char>>,
    /// Row and column, from 0.
    cursor: (usize, usize),
    /// The last column is written, and the next letter goes to the next row.
    is_full: bool,
    wraps: bool,
    /// The first and the last row of those that scroll.
    region: (usize, usize),
    saved: (usize, usize),
    /// Whether each of the two sets of letters has the ones for lines, and which set is used.
    draws: [bool; 2],
    set: usize,
    /// The normal screen while a program has the other one.
    behind: Option<Vec<Vec<char>>>,
    last: char,
}

/// A sequence that asks something, and until where of the output it goes.
struct Question {
    end: usize,
    /// What stands before its numbers, the numbers, and its letter.
    kind: (u8, usize, u8),
}

/// The second place of a wide letter.
const NOTHING: char = '\0';
const TAB: usize = 8;

impl Screen {
    fn new(columns: usize, rows: usize) -> Self {
        let blank = vec![vec![' '; columns]; rows];
        let region = (0, rows - 1);
        let (cursor, saved) = ((0, 0), (0, 0));
        let (is_full, wraps, draws, set, behind, last) = (false, true, [false; 2], 0, None, ' ');
        Screen { rows: blank, cursor, is_full, wraps, region, saved, draws, set, behind, last }
    }

    /// What is on it, without the spaces at the ends.
    pub fn lines(&self) -> Vec<String> {
        let line = |r: &Vec<char>| r.iter().filter(|c| **c != NOTHING).collect::<String>().trim_end().to_string();
        self.rows.iter().map(line).collect()
    }

    /// Its row and its column, from 0.
    pub fn cursor(&self) -> (usize, usize) {
        self.cursor
    }

    fn columns(&self) -> usize {
        self.rows[0].len()
    }

    fn goes_to(&mut self, row: usize, column: usize) {
        self.cursor = (row.min(self.rows.len() - 1), column.min(self.columns() - 1));
        self.is_full = false;
    }

    fn scrolls(&mut self, from: usize, up: bool, times: usize) {
        let (top, bottom) = (from, self.region.1);
        for _ in 0..times.min(bottom + 1 - top) {
            let blank = vec![' '; self.columns()];
            let (gone, new) = if up { (top, bottom) } else { (bottom, top) };
            self.rows.remove(gone);
            self.rows.insert(new, blank);
        }
    }

    fn goes_down(&mut self) {
        self.is_full = false;
        if self.cursor.0 == self.region.1 {
            self.scrolls(self.region.0, true, 1);
        } else if self.cursor.0 + 1 < self.rows.len() {
            self.cursor.0 += 1;
        }
    }

    fn goes_up(&mut self) {
        self.is_full = false;
        if self.cursor.0 == self.region.0 {
            self.scrolls(self.region.0, false, 1);
        } else {
            self.cursor.0 = self.cursor.0.saturating_sub(1);
        }
    }

    fn writes(&mut self, c: char) {
        let c = if self.draws[self.set] { line_of(c) } else { c };
        let width = width(c);
        if width == 0 {
            return;
        }
        self.last = c;
        if self.wraps && (self.is_full || self.cursor.1 + width > self.columns()) {
            self.cursor.1 = 0;
            self.goes_down();
        }
        let (row, column) = self.cursor;
        let at = column.min(self.columns() - width.min(self.columns()));
        self.rows[row][at] = c;
        if width == 2 && at + 1 < self.columns() {
            self.rows[row][at + 1] = NOTHING;
        }
        self.is_full = at + width >= self.columns();
        self.cursor.1 = (at + width).min(self.columns() - 1);
    }

    fn clears(&mut self, row: usize, from: usize, to: usize) {
        self.rows[row][from..to].fill(' ');
    }

    fn control(&mut self, c: char) {
        match c {
            '\r' => self.goes_to(self.cursor.0, 0),
            // The kernel has a terminal go to the line's beginning as well.
            '\n' => {
                self.cursor.1 = 0;
                self.goes_down();
            }
            '\x0b' | '\x0c' => self.goes_down(),
            '\x08' => self.goes_to(self.cursor.0, self.cursor.1.saturating_sub(1)),
            '\t' => self.goes_to(self.cursor.0, (self.cursor.1 / TAB + 1) * TAB),
            '\x0e' => self.set = 1,
            '\x0f' => self.set = 0,
            _ => {}
        }
    }

    /// A sequence of one letter after ESC.
    fn escape(&mut self, c: char) {
        match c {
            '7' => self.saved = self.cursor,
            '8' => self.goes_to(self.saved.0, self.saved.1),
            'D' => self.goes_down(),
            'E' => {
                self.cursor.1 = 0;
                self.goes_down();
            }
            'M' => self.goes_up(),
            'c' => *self = Screen::new(self.columns(), self.rows.len()),
            _ => {}
        }
    }

    /// A sequence after ESC [: what stands before the numbers, these, and the letter.
    fn does(&mut self, before: Option<char>, numbers: &[usize], letter: char) {
        let ((row, column), columns, height) = (self.cursor, self.columns(), self.rows.len());
        let number = |i: usize| numbers.get(i).copied().unwrap_or(0);
        let n = number(0).max(1);
        if let Some(before) = before {
            if before == '?' && matches!(letter, 'h' | 'l') {
                numbers.iter().for_each(|mode| self.has_mode(*mode, letter == 'h'));
            }
            return;
        }
        let (top, bottom) = self.region;
        let within = (top..=bottom).contains(&row);
        match letter {
            // A move stops at the edge of the rows that scroll, from within them.
            'A' | 'F' => {
                let least = if row >= top { top } else { 0 };
                self.goes_to(row.saturating_sub(n).max(least), if letter == 'F' { 0 } else { column });
            }
            'B' | 'e' | 'E' => {
                let most = if row <= bottom { bottom } else { height - 1 };
                self.goes_to((row + n).min(most), if letter == 'E' { 0 } else { column });
            }
            'C' | 'a' => self.goes_to(row, column + n),
            'D' => self.goes_to(row, column.saturating_sub(n)),
            'G' | '`' => self.goes_to(row, n - 1),
            'd' => self.goes_to(n - 1, column),
            'H' | 'f' => self.goes_to(n - 1, number(1).max(1) - 1),
            'J' => match number(0) {
                0 => {
                    self.clears(row, column, columns);
                    (row + 1..height).for_each(|r| self.clears(r, 0, columns));
                }
                1 => {
                    (0..row).for_each(|r| self.clears(r, 0, columns));
                    self.clears(row, 0, column + 1);
                }
                2 => (0..height).for_each(|r| self.clears(r, 0, columns)),
                _ => {}
            },
            'K' => match number(0) {
                0 => self.clears(row, column, columns),
                1 => self.clears(row, 0, column + 1),
                2 => self.clears(row, 0, columns),
                _ => {}
            },
            'L' | 'M' if within => self.scrolls(row, letter == 'M', n),
            'P' | '@' => {
                for _ in 0..n.min(columns - column) {
                    let line = &mut self.rows[row];
                    let (gone, new) = if letter == 'P' { (column, columns - 1) } else { (columns - 1, column) };
                    line.remove(gone);
                    line.insert(new, ' ');
                }
            }
            'X' => self.clears(row, column, (column + n).min(columns)),
            'S' => self.scrolls(top, true, n),
            'T' => self.scrolls(top, false, n),
            'b' => (0..n.min(columns * height)).for_each(|_| self.writes(self.last)),
            'r' => {
                let last = if number(1) == 0 { height } else { number(1).min(height) };
                if n < last {
                    self.region = (n - 1, last - 1);
                    self.goes_to(0, 0);
                }
            }
            's' => self.saved = self.cursor,
            'u' => self.goes_to(self.saved.0, self.saved.1),
            _ => {}
        }
    }

    fn has_mode(&mut self, mode: usize, on: bool) {
        match mode {
            7 => self.wraps = on,
            47 | 1047 | 1049 => {
                let blank = vec![vec![' '; self.columns()]; self.rows.len()];
                if on && self.behind.is_none() {
                    if mode == 1049 {
                        self.saved = self.cursor;
                    }
                    self.behind = Some(std::mem::replace(&mut self.rows, blank));
                } else if let Some(rows) = self.behind.take_if(|_| !on) {
                    self.rows = rows;
                    if mode == 1049 {
                        self.goes_to(self.saved.0, self.saved.1);
                    }
                }
            }
            _ => {}
        }
    }

    /// Writes output on it.
    fn shows(&mut self, text: &str) {
        let mut rest = text.chars().peekable();
        while let Some(c) = rest.next() {
            match c {
                '\x1b' => match rest.next() {
                    Some('[') => {
                        let before = rest.next_if(|c| ('<'..='?').contains(c));
                        let mut words = String::new();
                        let mut between = false;
                        let letter = loop {
                            match rest.next() {
                                Some(c @ ('0'..='9' | ';' | ':')) => words.push(c),
                                Some(' '..='/') => between = true,
                                Some(c @ '@'..='~') => break Some(c),
                                // Another control does what it does, and the sequence goes on.
                                Some(c @ '\0'..='\x1a') => self.control(c),
                                _ => break None,
                            }
                        };
                        let numbers: Vec<usize> = words.split(';').map(number).collect();
                        if let Some(letter) = letter.filter(|_| !between) {
                            self.does(before, &numbers, letter);
                        }
                    }
                    // A text for the terminal itself, such as the window's title.
                    Some(kind @ (']' | 'P' | 'X' | '^' | '_')) => {
                        while let Some(c) = rest.next() {
                            if c == '\x07' && kind == ']' || c == '\x1b' && rest.next_if_eq(&'\\').is_some() {
                                break;
                            }
                        }
                    }
                    Some(set @ ('(' | ')')) => self.draws[(set == ')') as usize] = rest.next() == Some('0'),
                    Some('*' | '+' | '#' | '%' | ' ') => _ = rest.next(),
                    Some(c) => self.escape(c),
                    None => {}
                },
                '\0'..='\x1f' | '\x7f' => self.control(c),
                c => self.writes(c),
            }
        }
    }
}

/// A number of a sequence, 0 if it has none. There is no use for a larger one than this, and it has to be added to others.
fn number(digits: &str) -> usize {
    const MOST: usize = 9999;
    if digits.is_empty() || digits.bytes().any(|b| !b.is_ascii_digit()) {
        return 0;
    }
    digits.parse().map_or(MOST, |n: usize| n.min(MOST))
}

/// How many columns a letter takes. Simple: the blocks of East Asian and of pictures are wide, and only the usual marks that
/// go onto the letter before have none.
fn width(c: char) -> usize {
    match c as u32 {
        0x300..=0x36f | 0x200b..=0x200f | 0x20d0..=0x20ff | 0xfe00..=0xfe0f | 0xfeff => 0,
        0x1100..=0x115f | 0x2e80..=0x303e | 0x3041..=0xa4cf | 0xac00..=0xd7a3 | 0xf900..=0xfaff => 2,
        0xfe30..=0xfe6f | 0xff00..=0xff60 | 0xffe0..=0xffe6 | 0x1f300..=0x1f64f | 0x1f900..=0x1f9ff => 2,
        0x20000..=0x3fffd => 2,
        _ => 1,
    }
}

/// The letter for lines that a DEC terminal shows in place of a small one.
fn line_of(c: char) -> char {
    const LINES: &str = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·";
    let at = (c as usize).checked_sub('`' as usize);
    at.and_then(|at| LINES.chars().nth(at)).unwrap_or(c)
}

/// The questions in an output that end after `from`.
fn questions(output: &[u8], from: usize) -> Vec<Question> {
    // The longest of them: a part of it may have been written before.
    const LONGEST: usize = 8;
    let mut all = Vec::new();
    let mut at = from.saturating_sub(LONGEST);
    while let Some(next) = output[at..].windows(2).position(|w| w == b"\x1b[") {
        at += next + 2;
        let before = output.get(at).copied().filter(|b| (b'<'..=b'?').contains(b));
        let start = at + before.is_some() as usize;
        let digits = output[start..].iter().take_while(|b| b.is_ascii_digit()).count();
        let end = start + digits;
        let Some(letter) = output.get(end) else { break };
        let number = std::str::from_utf8(&output[start..end]).unwrap_or_default().parse().unwrap_or(0);
        if end >= from && matches!(letter, b'n' | b'c' | b't') {
            all.push(Question { end: end + 1, kind: (before.unwrap_or(0), number, *letter) });
        }
    }
    all
}

impl Machine {
    /// What the terminal shows, if the console is one. Simple: as if it had always had the size that it has now.
    pub fn screen(&self) -> Option<Screen> {
        self.screen_after(self.console.len())
    }

    fn screen_after(&self, output: usize) -> Option<Screen> {
        let t = self.terminal.as_ref().filter(|t| t.columns > 0 && t.rows > 0)?;
        let mut screen = Screen::new(t.columns as usize, t.rows as usize);
        screen.shows(&String::from_utf8_lossy(&self.console[..output]));
        Some(screen)
    }

    /// The console gets this output of a program. A terminal answers what it asks, as if it was typed.
    pub(crate) fn puts_on_console(&mut self, bytes: &[u8]) {
        let from = self.console.len();
        self.console.extend_from_slice(bytes);
        if self.terminal.is_none() {
            return;
        }
        for q in questions(&self.console, from) {
            let Some(screen) = self.screen_after(q.end) else { return };
            let (row, column) = (screen.cursor.0 + 1, screen.cursor.1 + 1);
            let answer = match q.kind {
                (0, 5, b'n') => "\x1b[0n".to_string(),
                (0, 6, b'n') => format!("\x1b[{row};{column}R"),
                (b'?', 6, b'n') => format!("\x1b[?{row};{column}R"),
                // A VT100 with advanced video.
                (0, 0, b'c') => "\x1b[?1;2c".to_string(),
                (b'>', 0, b'c') => "\x1b[>0;276;0c".to_string(),
                (0, 18, b't') => format!("\x1b[8;{};{}t", screen.rows.len(), screen.columns()),
                _ => continue,
            };
            self.types(answer.as_bytes());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn after(output: &str) -> Screen {
        let mut s = Screen::new(10, 4);
        s.shows(output);
        s
    }

    #[test]
    fn letters_wrap_only_when_there_is_one_more() {
        let s = after("0123456789");
        assert_eq!((s.lines()[0].as_str(), s.cursor()), ("0123456789", (0, 9)));
        let s = after("0123456789a\nb");
        assert_eq!((s.lines(), s.cursor()), (["0123456789", "a", "b", ""].map(String::from).to_vec(), (2, 1)));
        assert_eq!(after("0123456789\r\nb").lines()[1], "b", "no empty line between");
        assert_eq!(after("12345678今日").lines()[..2], ["12345678今", "日"], "wide ones have two columns");
    }

    #[test]
    fn the_rows_scroll_within_their_region() {
        assert_eq!(after("1\n2\n3\n4\n5").lines(), ["2", "3", "4", "5"]);
        assert_eq!(after("1\n2\n3\n4\x1b[2;3r\x1b[3;1H\nx").lines(), ["1", "3", "x", "4"]);
        assert_eq!(after("1\n2\n3\n4\x1b[2;1H\x1b[L").lines(), ["1", "", "2", "3"]);
        assert_eq!(after("1\n2\n3\n4\x1b[H\x1bM").lines(), ["", "1", "2", "3"]);
    }

    #[test]
    fn sequences_move_clear_and_insert() {
        assert_eq!(after("abcdef\x1b[1;3H\x1b[K").lines()[0], "ab");
        assert_eq!(after("abcdef\x1b[1;3H\x1b[2P\x1b[@").lines()[0], "ab ef");
        assert_eq!(after("abc\x1b[31;1mD\x1b[0m\x1b]0;title\x07E\x1b[2D!").lines()[0], "abc!E");
        assert_eq!(after("\x1b(0lqk\x1b(B|").lines()[0], "┌─┐|");
        let s = after("shell\x1b[?1049h\x1b[2;2Hother\x1b[?1049l$");
        assert_eq!((s.lines()[0].as_str(), s.lines()[1].as_str()), ("shell$", ""));
        assert_eq!(after("a\x1b[3b").lines()[0], "aaaa");
        assert_eq!(after("x\x1b[999;999H").cursor(), (3, 9));
    }

    #[test]
    fn any_number_in_a_sequence_is_as_good_as_a_large_one() {
        for n in ["18446744073709551615", "18446744073709551616", "99999999999999999999999999"] {
            for letter in [
                "A", "B", "C", "D", "E", "F", "G", "H", "J", "K", "L", "M", "P", "S", "T", "X", "@", "b", "d", "m",
                "r", "h",
            ] {
                let s = after(&format!("1\n2\x1b[{n}{letter}\x1b[{n};{n}{letter}\x1b[?{n}{letter}x"));
                assert!(s.cursor().0 < 4 && s.cursor().1 <= 10, "{n}{letter}");
            }
        }
        assert_eq!(after("a\x1b[18446744073709551616Cb").lines()[0], "a        b");
    }
}
