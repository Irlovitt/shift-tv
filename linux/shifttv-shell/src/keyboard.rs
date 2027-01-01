//! The on-screen keyboard: everything that takes typing works with only a remote. The arrows move
//! between keys and OK presses one. A real keyboard still types straight into the box.
//!
//! Key labels are words or plain characters, never symbols like a backspace arrow: Shift TV's own
//! font doesn't have those, and a minimal Linux install may have no other font.

use crate::sheet::Item;

const LETTERS: [&str; 4] = ["1234567890", "qwertyuiop", "asdfghjkl-", "zxcvbnm.:/"];
/// Everything else on a US keyboard, so any password can be typed.
const SYMBOLS: [&str; 4] = ["1234567890", "!@#$%^&*()", "_+=~`'\"?,;", "[]{}<>\\|\u{a3}\u{20ac}"];

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Shift {
    Off,
    /// Capitals for one letter.
    Once,
    /// Capitals until Shift is pressed again.
    Lock,
}

pub enum Press {
    Type(char),
    Delete,
    /// Shift, or letters to symbols: only the keys changed.
    Changed,
}

pub struct Keyboard {
    pub shift: Shift,
    symbols: bool,
}

impl Keyboard {
    pub fn new(shift: Shift) -> Self {
        Keyboard { shift, symbols: false }
    }

    fn rows(&self) -> [&'static str; 4] {
        if self.symbols { SYMBOLS } else { LETTERS }
    }

    fn cased(&self, c: char) -> char {
        if self.shift == Shift::Off { c } else { c.to_ascii_uppercase() }
    }

    /// The keys, as lines of a dialog. Ids are places ("key:row:column"), so the highlight stays put
    /// when Shift or the symbols change what's on them.
    pub fn items(&self) -> Vec<Item> {
        let mut v: Vec<Item> = self
            .rows()
            .iter()
            .enumerate()
            .map(|(r, keys)| Item::Keys(keys.chars().enumerate().map(|(c, k)| (self.cased(k).to_string(), format!("key:{r}:{c}"), 1.0)).collect()))
            .collect();
        let shift = match self.shift {
            _ if self.symbols => "",
            Shift::Off => "Shift",
            Shift::Once => "SHIFT",
            Shift::Lock => "CAPS LOCK",
        };
        let mut last = vec![
            (if self.symbols { "ABC" } else { "#+=" }.to_string(), "key:symbols".to_string(), 2.0),
            ("Space".into(), "key:space".into(), 4.0),
            ("Delete".into(), "key:delete".into(), 2.0),
        ];
        if !shift.is_empty() {
            last.insert(0, (shift.into(), "key:shift".into(), 2.0));
        } else {
            last[1].2 = 6.0;
        }
        v.push(Item::Keys(last));
        v
    }

    /// What pressing a key does, or None if the id isn't a key.
    pub fn press(&mut self, id: &str) -> Option<Press> {
        Some(match id.strip_prefix("key:")? {
            "shift" => {
                self.shift = match self.shift {
                    Shift::Off => Shift::Once,
                    Shift::Once => Shift::Lock,
                    Shift::Lock => Shift::Off,
                };
                Press::Changed
            }
            "symbols" => {
                self.symbols = !self.symbols;
                Press::Changed
            }
            "space" => Press::Type(' '),
            "delete" => Press::Delete,
            place => {
                let (r, c) = place.split_once(':')?;
                let k = self.rows().get(r.parse::<usize>().ok()?)?.chars().nth(c.parse().ok()?)?;
                let k = self.cased(k);
                if self.shift == Shift::Once && k.is_ascii_alphabetic() {
                    self.shift = Shift::Off;
                }
                Press::Type(k)
            }
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn typed(k: &mut Keyboard, id: &str) -> Option<char> {
        match k.press(id) {
            Some(Press::Type(c)) => Some(c),
            _ => None,
        }
    }

    #[test]
    fn every_password_character() {
        let mut all: String = LETTERS.concat() + &SYMBOLS.concat() + " ";
        all += &LETTERS.concat().to_uppercase();
        for c in ' '..='~' {
            assert!(all.contains(c), "no key for {c}");
        }
        for r in LETTERS.iter().chain(&SYMBOLS) {
            assert_eq!(r.chars().count(), 10);
        }
    }

    #[test]
    fn shift() {
        let mut k = Keyboard::new(Shift::Once);
        // A digit doesn't use up Shift; the first letter does.
        assert_eq!(typed(&mut k, "key:0:0"), Some('1'));
        assert_eq!(typed(&mut k, "key:1:0"), Some('Q'));
        assert_eq!(typed(&mut k, "key:1:0"), Some('q'));
        k.press("key:shift");
        k.press("key:shift");
        assert_eq!((typed(&mut k, "key:1:0"), typed(&mut k, "key:1:1")), (Some('Q'), Some('W')));
        k.press("key:symbols");
        assert_eq!(typed(&mut k, "key:1:0"), Some('!'));
        assert!(k.press("save").is_none() && k.press("key:9:9").is_none());
    }
}
