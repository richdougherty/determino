//! What Android's library asks of ICU for C++ (`libicuuc`, `libicui18n`): names of countries, languages and time
//! zones, and letters in a locale.
//!
//! The library has ICU for Java beside it, which reads the same file of data, so these go there.

use crate::jvm::link::{call, types, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Element, If, Ins, Jvm, Ref};
use Ins::*;

const LOCALE: &str = "android/icu/util/ULocale";
const OF_LOCALE: &str = "Landroid/icu/util/ULocale;";
const TEXT: &str = "Ljava/lang/String;";
const NAMES: &str = "android/icu/text/TimeZoneNames";
const TYPE: &str = "android/icu/text/TimeZoneNames$NameType";

/// These two lists of ICU's for C++ aren't those of the one for Java: they have more.
const COUNTRIES: &str = include_str!("countries.txt");
const LANGUAGES: &str = include_str!("languages.txt");

impl Jvm {
    /// A language tag in a local, as ICU's locale.
    fn icu_locale(&mut self, tag: u16) -> [Ins; 2] {
        let of = self.refer(call(STATICALLY, LOCALE, &format!("forLanguageTag({TEXT}){OF_LOCALE}")));
        [Local(tag), of]
    }

    fn words(&mut self, all: &str) -> Vec<Ins> {
        let all: Vec<_> = (0..).zip(all.split_whitespace()).collect();
        self.texts(all.len() as i64, &all)
    }

    /// Takes an array to one of Strings, each one's `method`.
    fn texts_of(&mut self, array: Ins, method: Ins) -> Vec<Ins> {
        let mut code =
            Code::new(&[array, SetLocal(0), Local(0), Length, self.refer(Ref::NewArray("[Ljava/lang/String;".into()))]);
        code.add(&[SetLocal(1), Const(0), SetLocal(2)]).mark(0);
        code.add(&[Local(2), Local(0), Length, IfTwo(self::If::Ge, label(1)), Local(1), Local(2), Local(0), Local(2)]);
        code.add(&[GetElement(Element::Reference), method, PutElement(Element::Reference), Inc(2, 1), Goto(label(0))]);
        code.mark(1).add(&[Local(1), ReturnValue]).end()
    }

    pub(super) fn art_locales(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (name, takes) = method.split_once('(')?;
        let arguments = types(&format!("({takes}")).0.len() as u16;
        let of_locale =
            |j: &mut Jvm, name: &str, takes: &str| j.refer(call(VIRTUAL, LOCALE, &format!("{name}({takes}){TEXT}")));
        Some(match (class, name) {
            ("com/android/icu/util/UResourceBundleNative", "cacheTimeZoneBundles") => vec![Return],
            ("com/android/icu/util/LocaleNative", "setDefaultNative") => vec![Return],
            ("libcore/icu/ICU", "getScript" | "getISO3Country" | "getISO3Language") => {
                [&self.icu_locale(0)[..], &[of_locale(self, name, ""), ReturnValue]].concat()
            }
            ("libcore/icu/ICU", "getISOCountriesNative") => self.words(COUNTRIES),
            ("libcore/icu/ICU", "getISOLanguagesNative") => self.words(LANGUAGES),
            ("libcore/icu/ICU", "getAvailableLocalesNative") => {
                let named = of_locale(self, "getName", "");
                let all = self.refer(call(STATICALLY, LOCALE, &format!("getAvailableLocales()[{OF_LOCALE}")));
                self.texts_of(all, named)
            }
            (
                "com/android/icu/util/LocaleNative",
                "getDisplayCountryNative"
                | "getDisplayLanguageNative"
                | "getDisplayScriptNative"
                | "getDisplayVariantNative",
            ) => {
                let mut code = self.icu_locale(0).to_vec();
                code.extend(self.icu_locale(1));
                code.extend([of_locale(self, name.strip_suffix("Native")?, OF_LOCALE), ReturnValue]);
                code
            }
            ("com/android/icu/util/CaseMapperNative", "toLowerCase" | "toUpperCase") => {
                // The same object if nothing is changed.
                let by = format!("{name}({OF_LOCALE}{TEXT}){TEXT}");
                let by = self.refer(call(STATICALLY, "android/icu/lang/UCharacter", &by));
                let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
                let mut code = Code::new(&self.icu_locale(1));
                code.add(&[Local(0), by, SetLocal(2), Local(2), Local(0), equals, If(self::If::Eq, label(0))]);
                code.add(&[Local(0), ReturnValue]).mark(0).add(&[Local(2), ReturnValue]).end()
            }
            ("com/android/icu/text/TimeZoneNamesNative", "fillZoneStringsNative") => self.zone_names(arguments),
            _ => return None,
        })
    }

    /// A locale's tag and the rows: each has a zone's name first, and gets the long and the short name, and the two
    /// for the summer. One that is "GMT…" is left out.
    fn zone_names(&mut self, room: u16) -> Vec<Ins> {
        let [names, now, at, row, zone, found] = [0, 2, 4, 5, 6, 7].map(|i| i + room);
        let of = self.refer(call(STATICALLY, NAMES, &format!("getInstance({OF_LOCALE})L{NAMES};")));
        let clock = self.refer(call(STATICALLY, "java/lang/System", "currentTimeMillis()J"));
        let canonical = format!("getCanonicalID({TEXT}){TEXT}");
        let canonical = self.refer(call(STATICALLY, "android/icu/util/TimeZone", &canonical));
        let told = self.refer(call(VIRTUAL, NAMES, &format!("getDisplayName({TEXT}L{TYPE};J){TEXT}")));
        let starts = self.refer(call(VIRTUAL, "java/lang/String", "startsWith(Ljava/lang/String;)Z"));
        let gmt = self.refer(Ref::Text("GMT".into()));
        let mut code = Code::new(&self.icu_locale(0));
        code.add(&[of, SetLocal(names), clock, SetLocalWide(now), Const(0), SetLocal(at)]).mark(0);
        code.add(&[Local(at), Local(1), Length, IfTwo(self::If::Ge, label(1)), Local(1), Local(at)]);
        code.add(&[
            GetElement(Element::Reference),
            SetLocal(row),
            Local(row),
            Const(0),
            GetElement(Element::Reference),
        ]);
        code.add(&[Dup(1, 0), SetLocal(zone), canonical, SetLocal(found), Local(found), If(self::If::Eq, label(2))]);
        code.add(&[Local(found), SetLocal(zone)]).mark(2);
        for (i, which) in (1..).zip(["LONG_STANDARD", "SHORT_STANDARD", "LONG_DAYLIGHT", "SHORT_DAYLIGHT"]) {
            let which = self.field_of(0xb2, TYPE, which, &format!("L{TYPE};"));
            code.add(&[Local(names), Local(zone), which, LocalWide(now), told, SetLocal(found)]);
            code.add(&[Local(found), If(self::If::Eq, label(2 + i)), Local(found), gmt, starts]);
            code.add(&[If(self::If::Ne, label(2 + i)), Local(row), Const(i as i64), Local(found)]);
            code.add(&[PutElement(Element::Reference)]).mark(2 + i);
        }
        code.add(&[Inc(at, 1), Goto(label(0))]).mark(1).add(&[Return]).end()
    }
}
