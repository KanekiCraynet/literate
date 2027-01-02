//! Search ranking/dedupe core, moved from Kotlin
//! `SearchAliasHelper` + `ComicSearchEngine.genreScore`.
//! The Kotlin version compiled several regexes per call and
//! re-normalized all 36 curated alias groups per title
//! (measured 44 ms/300 titles on a server JVM for group keys
//! alone). Semantics are preserved; see the tests. The
//! approximations (no Unicode tables dependency) are the
//! range sets in `is_case_ignorable` and
//! `is_alphabetic_mark`, episode digits accepting
//! `is_numeric` (Nd/Nl/No) where Android's `\d` is Nd only,
//! and word boundaries counting No characters as word
//! characters where ICU `\w` does not.
//! No Kotlin fallback: a failed load throws, like RustHtml.

use std::collections::HashSet;
use std::sync::OnceLock;

const CURATED: &[&[&str]] = &[
    &["kaoru hana wa rin to saku", "the fragrant flower blooms with dignity", "fragrant flower"],
    &["detective conan", "meitantei conan", "detektif conan", "case closed"],
    &["kimetsu no yaiba", "demon slayer", "kny"],
    &["shingeki no kyojin", "attack on titan", "aot", "snk"],
    &["boku no hero academia", "my hero academia", "mha", "bnha"],
    &["ore dake level up na ken", "solo leveling", "na honjaman level up", "sl"],
    &["omniscient reader's viewpoint", "omniscient reader", "orv", "pembaca mahatahu"],
    &["sousou no frieren", "frieren beyond journey's end", "frieren"],
    &["kusuriya no hitorigoto", "the apothecary diaries", "apothecary diaries"],
    &["tensei shitara slime datta ken", "that time i got reincarnated as a slime", "tensura"],
    &["mushoku tensei", "jobless reincarnation", "mokuen"],
    &["the beginning after the end", "tbate"],
    &["tokidoki bosotto russia-go de dereru tonari no alya-san", "roshidere", "alya sometimes hides her feelings in russian", "roshi-dere"],
    &["otonari no tenshi-sama", "the angel next door spoils me rotten"],
    &["gimai seikatsu", "days with my stepsister"],
    &["keikenzumi", "our dating story", "kimizero"],
    &["lord of the mysteries", "lord of mysteries", "lotm"],
    &["trash of the count's family", "lout of count's family", "tcf"],
    &["kaiju no 8", "8kaijuu", "kaijuu 8-gou"],
    &["jujutsu kaisen", "sorcery fight", "jjk"],
    &["one punch man", "wanpanman", "opm"],
    &["wee!!!", "wee"],
    &["my resentful husband lost his memories", "my husband who hates me has lost his memories", "suamiku yang membenciku kehilangan ingatannya"],
    &["into the light", "into the light once again"],
    &["classroom of the elite", "cote", "youkoso jitsuryoku", "youjitsu"],
    &["re:zero", "re zero", "rezero", "re zero kara hajimeru isekai seikatsu", "rz"],
    &["umineko no naku koro ni", "umineko when they cry", "umineko"],
    &["reverend insanity", "reversed insanity", "gu zhen ren", "ri"],
    &["86 eighty six", "86", "eighty six"],
    &["no game no life", "ngnl"],
    &["shadow slave", "sunny", "ss"],
    &["akashic records of bastard magic instructor", "akashic records", "rokudenashi", "rokudenashi majutsu koushi"],
    &["higehiro", "i shaved then i brought a high school girl home"],
    &["konosuba", "god's blessing on this wonderful world"],
    &["knight's & magic", "knights and magic"],
    &["my food seems to be very cute", "my food looks very cute", "wo de shiwu kan qilai hen keai"],
];

struct Group {
    raw: &'static [&'static str],
    norm: Vec<String>,
    stem: Vec<String>,
}

fn groups() -> &'static [Group] {
    static GROUPS: OnceLock<Vec<Group>> = OnceLock::new();
    GROUPS.get_or_init(|| {
        CURATED
            .iter()
            .map(|raw| Group {
                raw,
                norm: raw.iter().map(|a| normalize(a)).collect(),
                stem: raw.iter().map(|a| stem_alias(&normalize(a))).collect(),
            })
            .collect()
    })
}

/// Kotlin `String.length` (UTF-16 code units), which the
/// original length gates used.
fn utf16_len(s: &str) -> usize {
    s.encode_utf16().count()
}

/// Unicode `Case_Ignorable`, approximated without a Unicode
/// tables dependency: the exact punctuation exceptions
/// (apostrophes, full stop, colon, middle dot and their
/// fullwidth/vertical forms) plus the common format (Cf),
/// modifier-letter/symbol (Lm/Sk) and combining-mark (Mn/Me)
/// ranges. A mark outside these ranges breaks the sigma
/// context instead of being skipped; that only changes the
/// sigma form next to such a mark.
fn is_case_ignorable(ch: char) -> bool {
    matches!(ch,
        // Punctuation exceptions (Word_Break MidLetter /
        // MidNumLet / Single_Quote). Comma, semicolon, hyphen
        // and quotes like " are not ignorable and break it.
        '\'' | '.' | ':' | '\u{00b7}' | '\u{0387}' | '\u{055f}'
        | '\u{05f4}' | '\u{2018}' | '\u{2019}' | '\u{2024}'
        | '\u{2027}' | '\u{fe13}' | '\u{fe52}' | '\u{fe55}'
        | '\u{ff07}' | '\u{ff0e}' | '\u{ff1a}'
        // Format characters (Cf).
        | '\u{00ad}' | '\u{0600}'..='\u{0605}' | '\u{061c}'
        | '\u{06dd}' | '\u{070f}' | '\u{180e}'
        | '\u{200b}'..='\u{200f}' | '\u{202a}'..='\u{202e}'
        | '\u{2060}'..='\u{2064}' | '\u{2066}'..='\u{206f}'
        | '\u{feff}' | '\u{fff9}'..='\u{fffb}'
        | '\u{1bca0}'..='\u{1bca3}' | '\u{1d173}'..='\u{1d17a}'
        | '\u{e0001}' | '\u{e0020}'..='\u{e007f}'
        // Modifier letters / symbols (Lm/Sk).
        | '^' | '`' | '\u{00a8}' | '\u{00af}' | '\u{00b4}'
        | '\u{00b8}' | '\u{02b0}'..='\u{02ff}' | '\u{037a}'
        | '\u{0384}'..='\u{0385}' | '\u{0640}'
        | '\u{06e5}'..='\u{06e6}' | '\u{07f4}'..='\u{07f5}'
        | '\u{10fc}' | '\u{1d2c}'..='\u{1d6a}' | '\u{1d78}'
        | '\u{1d9b}'..='\u{1dbf}' | '\u{1fbd}'
        | '\u{1fbf}'..='\u{1fc1}' | '\u{1fcd}'..='\u{1fcf}'
        | '\u{1fdd}'..='\u{1fdf}' | '\u{1fed}'..='\u{1fef}'
        | '\u{1ffd}'..='\u{1ffe}' | '\u{2071}' | '\u{207f}'
        | '\u{2090}'..='\u{209c}' | '\u{2c7c}'..='\u{2c7d}'
        | '\u{a700}'..='\u{a71f}' | '\u{a788}'
        | '\u{fb1e}' | '\u{ff3e}' | '\u{ff40}' | '\u{ffe3}'
    ) || is_combining_mark(ch)
}

/// Combining marks (Mn/Me), approximated like
/// `is_case_ignorable`: the diacritical, enclosing, half-mark
/// and variation-selector blocks, plus the Hebrew/Arabic/
/// Syriac mark ranges. Used only for the sigma context;
/// normalize drops marks via `is_alphabetic_mark`.
fn is_combining_mark(ch: char) -> bool {
    matches!(ch,
        '\u{0300}'..='\u{036f}' | '\u{0483}'..='\u{0489}'
        | '\u{0591}'..='\u{05bd}' | '\u{05bf}'
        | '\u{05c1}'..='\u{05c2}' | '\u{05c4}'..='\u{05c5}' | '\u{05c7}'
        | '\u{0610}'..='\u{061a}' | '\u{064b}'..='\u{065f}'
        | '\u{0670}' | '\u{06d6}'..='\u{06dc}'
        | '\u{06df}'..='\u{06e4}' | '\u{06e7}'..='\u{06e8}'
        | '\u{06ea}'..='\u{06ed}' | '\u{0711}'
        | '\u{0730}'..='\u{074a}' | '\u{07a6}'..='\u{07b0}'
        | '\u{07eb}'..='\u{07f3}' | '\u{0816}'..='\u{0828}'
        | '\u{0859}'..='\u{085b}' | '\u{08d3}'..='\u{08e1}'
        | '\u{08e3}'..='\u{0902}' | '\u{1ab0}'..='\u{1ac0}'
        | '\u{1dc0}'..='\u{1df5}' | '\u{1dfc}'..='\u{1dff}'
        | '\u{20d0}'..='\u{20f0}' | '\u{2cef}'..='\u{2cf1}'
        | '\u{2de0}'..='\u{2dff}' | '\u{302a}'..='\u{302d}'
        | '\u{3099}'..='\u{309a}' | '\u{a66f}'..='\u{a672}'
        | '\u{a674}'..='\u{a67d}' | '\u{a69e}'..='\u{a69f}'
        | '\u{a6f0}'..='\u{a6f1}' | '\u{fe00}'..='\u{fe0f}'
        | '\u{fe20}'..='\u{fe2f}' | '\u{e0100}'..='\u{e01ef}'
    )
}

/// Characters Rust `is_alphanumeric` keeps but Kotlin's
/// `\p{L}`/`\p{N}` normalize pattern excludes: the
/// Other_Alphabetic marks (Mn/Mc, e.g. Devanagari U+0947,
/// Thai U+0E31) and alphabetic symbols (So, e.g. circled
/// letters). Range set generated from the Unicode 15.1
/// categories intersected with `is_alphanumeric`, merged
/// across gaps with no alphanumeric character; marks added
/// in later Unicode versions may stay. Modifier letters
/// (Lm) are `\p{L}` and stay.
fn is_alphabetic_mark(ch: char) -> bool {
    matches!(ch,
        '\u{0345}'..='\u{036f}' | '\u{05b0}'..='\u{05c7}' | '\u{0610}'..='\u{061a}' | '\u{064b}'..='\u{065f}'
        | '\u{0670}' | '\u{06d6}'..='\u{06e4}' | '\u{06e7}'..='\u{06ed}' | '\u{0711}'
        | '\u{0730}'..='\u{073f}' | '\u{07a6}'..='\u{07b0}' | '\u{0816}'..='\u{0817}' | '\u{081b}'..='\u{0823}'
        | '\u{0825}'..='\u{0827}' | '\u{0829}'..='\u{082c}' | '\u{08d4}'..='\u{0903}' | '\u{093a}'..='\u{093b}'
        | '\u{093e}'..='\u{094f}' | '\u{0955}'..='\u{0957}' | '\u{0962}'..='\u{0963}' | '\u{0981}'..='\u{0983}'
        | '\u{09be}'..='\u{09cc}' | '\u{09d7}' | '\u{09e2}'..='\u{09e3}' | '\u{0a01}'..='\u{0a03}'
        | '\u{0a3e}'..='\u{0a51}' | '\u{0a70}'..='\u{0a71}' | '\u{0a75}'..='\u{0a83}' | '\u{0abe}'..='\u{0acc}'
        | '\u{0ae2}'..='\u{0ae3}' | '\u{0afa}'..='\u{0b03}' | '\u{0b3e}'..='\u{0b57}' | '\u{0b62}'..='\u{0b63}'
        | '\u{0b82}' | '\u{0bbe}'..='\u{0bcc}' | '\u{0bd7}' | '\u{0c00}'..='\u{0c04}'
        | '\u{0c3e}'..='\u{0c56}' | '\u{0c62}'..='\u{0c63}' | '\u{0c81}'..='\u{0c83}' | '\u{0cbe}'..='\u{0cd6}'
        | '\u{0ce2}'..='\u{0ce3}' | '\u{0cf3}'..='\u{0d03}' | '\u{0d3e}'..='\u{0d4c}' | '\u{0d57}'
        | '\u{0d62}'..='\u{0d63}' | '\u{0d81}'..='\u{0d83}' | '\u{0dcf}'..='\u{0ddf}' | '\u{0df2}'..='\u{0df3}'
        | '\u{0e31}' | '\u{0e34}'..='\u{0e3a}' | '\u{0e4d}' | '\u{0eb1}'
        | '\u{0eb4}'..='\u{0ebc}' | '\u{0ecd}' | '\u{0f71}'..='\u{0f83}' | '\u{0f8d}'..='\u{0fbc}'
        | '\u{102b}'..='\u{103e}' | '\u{1056}'..='\u{1059}' | '\u{105e}'..='\u{1060}' | '\u{1062}'..='\u{1064}'
        | '\u{1067}'..='\u{106d}' | '\u{1071}'..='\u{1074}' | '\u{1082}'..='\u{108d}' | '\u{108f}'
        | '\u{109a}'..='\u{109d}' | '\u{1712}'..='\u{1713}' | '\u{1732}'..='\u{1733}' | '\u{1752}'..='\u{1753}'
        | '\u{1772}'..='\u{1773}' | '\u{17b6}'..='\u{17c8}' | '\u{1885}'..='\u{1886}' | '\u{18a9}'
        | '\u{1920}'..='\u{1938}' | '\u{1a17}'..='\u{1a1b}' | '\u{1a55}'..='\u{1a74}' | '\u{1abf}'..='\u{1b04}'
        | '\u{1b35}'..='\u{1b43}' | '\u{1b80}'..='\u{1b82}' | '\u{1ba1}'..='\u{1bad}' | '\u{1be7}'..='\u{1bf1}'
        | '\u{1c24}'..='\u{1c36}' | '\u{1dd3}'..='\u{1df4}' | '\u{24b6}'..='\u{24e9}' | '\u{2de0}'..='\u{2dff}'
        | '\u{a674}'..='\u{a67b}' | '\u{a69e}'..='\u{a69f}' | '\u{a802}' | '\u{a80b}'
        | '\u{a823}'..='\u{a827}' | '\u{a880}'..='\u{a881}' | '\u{a8b4}'..='\u{a8c5}' | '\u{a8ff}'
        | '\u{a926}'..='\u{a92a}' | '\u{a947}'..='\u{a952}' | '\u{a980}'..='\u{a983}' | '\u{a9b4}'..='\u{a9bf}'
        | '\u{a9e5}' | '\u{aa29}'..='\u{aa36}' | '\u{aa43}' | '\u{aa4c}'..='\u{aa4d}'
        | '\u{aa7b}'..='\u{aa7d}' | '\u{aab0}' | '\u{aab2}'..='\u{aab4}' | '\u{aab7}'..='\u{aab8}'
        | '\u{aabe}' | '\u{aaeb}'..='\u{aaef}' | '\u{aaf5}' | '\u{abe3}'..='\u{abea}'
        | '\u{fb1e}' | '\u{10376}'..='\u{1037a}' | '\u{10a01}'..='\u{10a0f}' | '\u{10d24}'..='\u{10d27}'
        | '\u{10eab}'..='\u{10eac}' | '\u{11000}'..='\u{11002}' | '\u{11038}'..='\u{11045}' | '\u{11073}'..='\u{11074}'
        | '\u{11080}'..='\u{11082}' | '\u{110b0}'..='\u{110c2}' | '\u{11100}'..='\u{11102}' | '\u{11127}'..='\u{11132}'
        | '\u{11145}'..='\u{11146}' | '\u{11180}'..='\u{11182}' | '\u{111b3}'..='\u{111bf}' | '\u{111ce}'..='\u{111cf}'
        | '\u{1122c}'..='\u{1123e}' | '\u{11241}' | '\u{112df}'..='\u{112e8}' | '\u{11300}'..='\u{11303}'
        | '\u{1133e}'..='\u{1134c}' | '\u{11357}' | '\u{11362}'..='\u{11363}' | '\u{11435}'..='\u{11445}'
        | '\u{114b0}'..='\u{114c1}' | '\u{115af}'..='\u{115be}' | '\u{115dc}'..='\u{115dd}' | '\u{11630}'..='\u{11640}'
        | '\u{116ab}'..='\u{116b5}' | '\u{1171d}'..='\u{1172a}' | '\u{1182c}'..='\u{11838}' | '\u{11930}'..='\u{1193c}'
        | '\u{11940}' | '\u{11942}' | '\u{119d1}'..='\u{119df}' | '\u{119e4}'
        | '\u{11a01}'..='\u{11a0a}' | '\u{11a35}'..='\u{11a39}' | '\u{11a3b}'..='\u{11a3e}' | '\u{11a51}'..='\u{11a5b}'
        | '\u{11a8a}'..='\u{11a97}' | '\u{11c2f}'..='\u{11c3e}' | '\u{11c92}'..='\u{11cb6}' | '\u{11d31}'..='\u{11d43}'
        | '\u{11d47}' | '\u{11d8a}'..='\u{11d96}' | '\u{11ef3}'..='\u{11f01}' | '\u{11f03}'
        | '\u{11f34}'..='\u{11f40}' | '\u{16f4f}' | '\u{16f51}'..='\u{16f92}' | '\u{16ff0}'..='\u{16ff1}'
        | '\u{1bc9e}' | '\u{1e000}'..='\u{1e02a}' | '\u{1e08f}' | '\u{1e947}'
        | '\u{1f130}'..='\u{1f189}'
    )
}

/// Lowercase, keep letters/numbers, everything else becomes a
/// space, collapse spaces, trim. Kotlin:
/// `lowercase().replace([^\p{L}\p{N}\s], " ").replace(\s+, " ").trim()`
pub fn normalize(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let chars: Vec<char> = raw.chars().collect();
    for (i, ch) in chars.iter().enumerate() {
        // JVM whole-string lowercase applies the Unicode
        // Final_Sigma rule; char::to_lowercase does not.
        // Sigma is final (ς) only when a cased letter precedes
        // it and no cased letter follows, in both directions
        // skipping case-ignorable characters (apostrophes,
        // combining marks, ...). An uncased letter such as 中
        // does not count as cased and breaks the context.
        if *ch == '\u{03a3}' {
            let is_cased = |c: &char| c.is_lowercase() || c.is_uppercase();
            let prev_cased = chars[..i]
                .iter()
                .rev()
                .find(|c| !is_case_ignorable(**c))
                .is_some_and(is_cased);
            let next_cased = chars[i + 1..]
                .iter()
                .find(|c| !is_case_ignorable(**c))
                .is_some_and(is_cased);
            out.push(if prev_cased && !next_cased {
                '\u{03c2}'
            } else {
                '\u{03c3}'
            });
            continue;
        }
        for ch in ch.to_lowercase() {
        if ch.is_alphanumeric() && !is_alphabetic_mark(ch) {
            out.push(ch);
        } else if !out.is_empty() && !out.ends_with(' ') {
            out.push(' ');
        }
        }
    }
    if out.ends_with(' ') {
        out.pop();
    }
    out
}

pub fn canonical_key(title: &str) -> String {
    let norm = normalize(title);
    if norm.is_empty() {
        return String::new();
    }
    for group in groups() {
        if group.norm.contains(&norm) {
            return group.norm[0].clone();
        }
    }
    norm
}

/// `\b([a-z]{3,})s\b` -> `$1`, then `\s+s\b` -> `` on
/// normalized text (tokens are alphanumeric, single spaces).
fn stem_tokens(norm: &str) -> Vec<String> {
    norm.split(' ')
        .enumerate()
        .filter_map(|(i, token)| {
            if i > 0 && token == "s" {
                return None;
            }
            let stemmed = if token.len() >= 4
                && token.ends_with('s')
                && token[..token.len() - 1].bytes().all(|b| b.is_ascii_lowercase())
            {
                &token[..token.len() - 1]
            } else {
                token
            };
            Some(stemmed.to_owned())
        })
        .collect()
}

fn stem_alias(norm: &str) -> String {
    // Article strip too: "Beginning After The End" must group
    // with the curated "the beginning after the end" (the
    // Kotlin aStem skipped this and split the two forms).
    stemmed(norm)
}

fn stemmed(norm: &str) -> String {
    let mut tokens = stem_tokens(norm);
    if tokens.len() > 1 && matches!(tokens[0].as_str(), "the" | "a" | "an") {
        tokens.remove(0);
    }
    tokens.join(" ")
}

/// Word character for `\b` on normalized text. Android's
/// ICU `\w` is Alphabetic + marks + Nd + Pc + join
/// controls; normalized text keeps only letters, numbers
/// and spaces, so alphanumeric is the same set except No
/// characters (e.g. U+00B2), counted as word here.
fn is_word_char(ch: char) -> bool {
    ch.is_alphanumeric()
}

/// First `\bepisode\s*\d+\b` in normalized text, verbatim.
/// Android's `\d` is Unicode Nd, so fullwidth digits count;
/// `is_numeric` also accepts Nl/No (see module header).
fn episode_suffix(norm: &str) -> Option<&str> {
    let mut from = 0;
    while let Some(rel) = norm[from..].find("episode") {
        let at = from + rel;
        let boundary_before = norm[..at]
            .chars()
            .next_back()
            .is_none_or(|ch| !is_word_char(ch));
        let mut end = at + "episode".len();
        while norm[end..].starts_with(' ') {
            end += 1;
        }
        let digits_start = end;
        while let Some(ch) = norm[end..].chars().next() {
            if !ch.is_numeric() {
                break;
            }
            end += ch.len_utf8();
        }
        let boundary_after = norm[end..]
            .chars()
            .next()
            .is_none_or(|ch| !is_word_char(ch));
        if boundary_before && end > digits_start && boundary_after {
            return Some(&norm[at..end]);
        }
        from = at + 1;
    }
    None
}

pub fn canonical_group_key(title: &str) -> String {
    let norm = normalize(title);
    if norm.is_empty() {
        return String::new();
    }
    let ep = episode_suffix(&norm);
    let stem = stemmed(&norm);
    for group in groups() {
        let hit = group.norm.iter().zip(&group.stem).any(|(a, a_stem)| {
            !a.is_empty()
                && (norm == *a
                    || stem == *a_stem
                    || (utf16_len(a) >= 6 && (norm.contains(a.as_str()) || stem.contains(a_stem.as_str()))))
        });
        if hit {
            return match ep {
                Some(ep) => format!("{} {}", group.norm[0], ep),
                None => group.norm[0].clone(),
            };
        }
    }
    if stem.is_empty() {
        norm
    } else {
        stem
    }
}

/// `\b<alias>\b` occurrence in normalized text. Boundaries
/// are Unicode word boundaries: a Latin alias embedded
/// between CJK characters does not match, as on Android.
fn contains_word(haystack: &str, needle: &str) -> bool {
    let first_word = needle.chars().next().is_some_and(is_word_char);
    let last_word = needle.chars().next_back().is_some_and(is_word_char);
    let mut from = 0;
    while let Some(rel) = haystack[from..].find(needle) {
        let at = from + rel;
        let end = at + needle.len();
        let before_word = haystack[..at]
            .chars()
            .next_back()
            .is_some_and(is_word_char);
        let after_word = haystack[end..]
            .chars()
            .next()
            .is_some_and(is_word_char);
        if before_word != first_word && after_word != last_word {
            return true;
        }
        from = at + 1;
    }
    false
}

pub fn curated_aliases(query: &str) -> Vec<String> {
    let norm = normalize(query);
    if norm.is_empty() {
        return Vec::new();
    }
    let mut out: Vec<String> = Vec::new();
    for group in groups() {
        let hit = group.norm.iter().any(|a| {
            *a == norm
                || (utf16_len(a) >= 5 && utf16_len(&norm) >= 4 && a.contains(&norm))
                || (utf16_len(a) >= 6 && contains_word(&norm, a))
        });
        if hit {
            for alias in group.raw {
                if !out.iter().any(|o| o == alias) {
                    out.push((*alias).to_owned());
                }
            }
        }
    }
    let trimmed = query.trim();
    if !out.iter().any(|o| o == trimmed) {
        out.push(trimmed.to_owned());
    }
    out
}

pub fn matches_acronym(title: &str, query: &str) -> bool {
    let norm_q: Vec<u16> = normalize(query).replace(' ', "").encode_utf16().collect();
    if norm_q.len() < 2 || norm_q.len() > 10 {
        return false;
    }
    let norm_title = normalize(title);
    let words: Vec<&str> = norm_title.split(' ').filter(|w| !w.is_empty()).collect();
    if words.len() < 2 {
        return false;
    }
    let initials = |words: &[&str]| -> Vec<u16> {
        words
            .iter()
            .filter_map(|w| w.encode_utf16().next())
            .collect()
    };
    let full = initials(&words);
    if full == norm_q || full.starts_with(&norm_q) {
        return true;
    }
    const STOP: [&str; 12] = [
        "of", "the", "and", "in", "to", "a", "an", "on", "no", "wa", "ni", "kara",
    ];
    let significant: Vec<&str> = words
        .iter()
        .copied()
        .filter(|w| !STOP.contains(w))
        .collect();
    let sig = initials(&significant);
    sig.len() >= 2 && (sig == norm_q || sig.starts_with(&norm_q))
}

pub fn score_title_match(title: &str, variants: &[String]) -> i32 {
    let norm_title = normalize(title);
    if norm_title.is_empty() {
        return 0;
    }
    let title_words: HashSet<&str> = norm_title.split(' ').filter(|w| !w.is_empty()).collect();
    let mut best = 0;
    for (idx, variant) in variants.iter().enumerate() {
        let norm_var = normalize(variant);
        if norm_var.is_empty() {
            continue;
        }
        let var_words: Vec<&str> = norm_var
            .split(' ')
            .filter(|w| utf16_len(w) >= 2)
            .collect();
        let bonus = if idx == 0 { 40 } else { 0 };
        let score = if norm_title == norm_var {
            1000 + bonus
        } else if norm_title.starts_with(&norm_var) {
            820 + bonus
        } else if matches_acronym(title, variant) {
            720 + bonus
        } else if norm_title.contains(&norm_var) {
            660 + bonus
        } else if !var_words.is_empty()
            && var_words
                .iter()
                .all(|w| title_words.iter().any(|tw| tw == w || tw.starts_with(w)))
        {
            480 + var_words.len() as i32 * 25 + bonus
        } else {
            let matched = var_words
                .iter()
                .filter(|w| {
                    title_words
                        .iter()
                        .any(|tw| tw == *w || (utf16_len(w) >= 3 && tw.contains(*w)))
                })
                .count();
            if matched == 0 {
                0
            } else {
                (matched as i32 * 120) / (var_words.len().max(1) as i32)
            }
        };
        if score > best {
            best = score;
        }
    }
    best
}

pub fn genre_score(genres: &[String], variants: &[String]) -> i32 {
    let mut best = 0;
    for variant in variants {
        let q = normalize(variant);
        if q.is_empty() {
            continue;
        }
        for genre in genres {
            let g = normalize(genre);
            let score = if g == q {
                640
            } else if !g.is_empty()
                && (format!(" {g} ").contains(&format!(" {q} "))
                    || format!(" {q} ").contains(&format!(" {g} ")))
            {
                560
            } else {
                0
            };
            if score > best {
                best = score;
            }
        }
    }
    best
}

// Length-prefixed field protocol over the JNI byte arrays:
// each field is `<utf8-byte-len>:<bytes>`, concatenated. Titles
// may contain any separator, so delimiters are not safe.
fn parse_fields(input: &str) -> Option<Vec<String>> {
    let bytes = input.as_bytes();
    let mut fields = Vec::new();
    let mut at = 0;
    while at < bytes.len() {
        let colon = input[at..].find(':')? + at;
        let len: usize = input[at..colon].parse().ok()?;
        let start = colon + 1;
        let end = start.checked_add(len)?;
        fields.push(input.get(start..end)?.to_owned());
        at = end;
    }
    Some(fields)
}

fn encode_fields(fields: &[String]) -> String {
    let mut out = String::new();
    for field in fields {
        out.push_str(&field.len().to_string());
        out.push(':');
        out.push_str(field);
    }
    out
}

/// One JNI entry for every search operation. First field is the
/// operation; malformed input returns empty, which the Kotlin
/// side treats as a native failure and throws.
pub fn search_call(input: &str) -> String {
    let Some(fields) = parse_fields(input) else {
        return String::new();
    };
    let Some((op, rest)) = fields.split_first() else {
        return String::new();
    };
    let out: Vec<String> = match op.as_str() {
        "normalize" if rest.len() == 1 => vec![normalize(&rest[0])],
        "canonicalKey" if rest.len() == 1 => vec![canonical_key(&rest[0])],
        "canonicalGroupKey" if rest.len() == 1 => vec![canonical_group_key(&rest[0])],
        "curatedAliases" if rest.len() == 1 => curated_aliases(&rest[0]),
        "matchesAcronym" if rest.len() == 2 => {
            vec![matches_acronym(&rest[0], &rest[1]).to_string()]
        }
        "scoreTitleMatch" if !rest.is_empty() => {
            vec![score_title_match(&rest[0], &rest[1..]).to_string()]
        }
        "genreScore" => {
            // [genreCount, genres..., variants...]
            let Some(count) = rest.first().and_then(|c| c.parse::<usize>().ok()) else {
                return String::new();
            };
            if rest.len() < 1 + count {
                return String::new();
            }
            vec![genre_score(&rest[1..1 + count], &rest[1 + count..]).to_string()]
        }
        "rankBatch" => {
            // [variantCount, variants..., itemCount,
            //  per item: title, genreCount, genres...]
            // Out per item: score, genreScore, groupKey.
            let mut at = 0;
            let Some(variant_count) = rest.get(at).and_then(|v| v.parse::<usize>().ok()) else {
                return String::new();
            };
            at += 1;
            if rest.len() < at + variant_count {
                return String::new();
            }
            let variants = &rest[at..at + variant_count];
            at += variant_count;
            let Some(item_count) = rest.get(at).and_then(|v| v.parse::<usize>().ok()) else {
                return String::new();
            };
            at += 1;
            let mut out = Vec::with_capacity(item_count * 3);
            for _ in 0..item_count {
                let Some(title) = rest.get(at) else {
                    return String::new();
                };
                at += 1;
                let Some(genre_count) =
                    rest.get(at).and_then(|v| v.parse::<usize>().ok())
                else {
                    return String::new();
                };
                at += 1;
                if rest.len() < at + genre_count {
                    return String::new();
                }
                let genres = &rest[at..at + genre_count];
                at += genre_count;
                out.push(score_title_match(title, variants).to_string());
                out.push(genre_score(genres, variants).to_string());
                out.push(canonical_group_key(title));
            }
            out
        }
        _ => return String::new(),
    };
    let mut framed = vec![out.len().to_string()];
    framed.extend(out);
    encode_fields(&framed)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn variants(list: &[&str]) -> Vec<String> {
        list.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn normalize_matches_kotlin() {
        assert_eq!(normalize("  Re:Zero  Kara-Hajimeru! "), "re zero kara hajimeru");
        assert_eq!(normalize("Omniscient Reader's Viewpoint"), "omniscient reader s viewpoint");
        assert_eq!(normalize("86 -Eighty Six-"), "86 eighty six");
        assert_eq!(normalize("!!!"), "");
        assert_eq!(normalize("Pokémon"), "pokémon");
        assert_eq!(normalize("\u{039f}\u{03a3}"), "\u{03bf}\u{03c2}");
    }

    #[test]
    fn normalize_final_sigma_across_case_ignorables() {
        // CodeRabbit pair: the apostrophe is case-ignorable, so
        // the following Τ keeps sigma medial in both forms.
        assert_eq!(normalize("ΑΣ'ΤΟ"), "ασ το");
        assert_eq!(normalize("ΑΣ'ΤΟ"), normalize("ασ'το"));
        assert_eq!(normalize("ΑΣ\u{2019}ΤΟ"), normalize("ασ\u{2019}το"));
        // Case-ignorable before sigma: Α still counts as the
        // preceding cased letter, so sigma is final.
        assert_eq!(normalize("Α'Σ"), "α ς");
        assert_eq!(normalize("Α'Σ"), normalize("α'ς"));
        assert_eq!(normalize("Α''Σ"), "α ς");
        // Cased letter after an ignorable keeps sigma medial.
        assert_eq!(normalize("ΟΣ'Α"), "οσ α");
        assert_eq!(normalize("ΟΣ'Α"), normalize("οσ'α"));
        // Preceding letter must be cased, not merely alphabetic.
        assert_eq!(normalize("中Σ"), "中σ");
        assert_eq!(normalize("中Σ"), normalize("中σ"));
        assert_eq!(normalize("中'Σ"), "中 σ");
        assert_eq!(normalize("'Σ"), "σ");
        assert_eq!(normalize("Σ"), "σ");
        // Uncased letter after an ignorable does not block the
        // final form.
        assert_eq!(normalize("ΑΣ'中"), "ας 中");
        // Combining marks and modifier letters are ignorable
        // in both directions.
        assert_eq!(normalize("ΑΣ\u{0301}ΤΟ"), "ασ το");
        assert_eq!(normalize("Α\u{0301}Σ"), "α ς");
        assert_eq!(normalize("ΑΣ\u{02b9}ΤΟ"), "ασ\u{02b9}το");
        assert_eq!(normalize("ΑΣ\u{200d}ΤΟ"), "ασ το");
        // Full stop / colon are ignorable; comma and space
        // break the context and sigma stays final.
        assert_eq!(normalize("ΑΣ.ΤΟ"), "ασ το");
        assert_eq!(normalize("ΑΣ:ΤΟ"), "ασ το");
        assert_eq!(normalize("ΑΣ,ΤΟ"), "ας το");
        assert_eq!(normalize("ΑΣ ΤΟ"), "ας το");
        assert_eq!(normalize("ΑΣ"), "ας");
        assert_eq!(normalize("ΑΣΑ"), "ασα");
    }

    #[test]
    fn normalize_drops_combining_marks_like_kotlin() {
        // U+0345 is Other_Alphabetic, so is_alphanumeric keeps
        // it, but Kotlin's \p{L}/\p{N} pattern excludes marks.
        assert_eq!(normalize("a\u{0345}b"), "a b");
        assert_eq!(normalize("a\u{0345}b"), normalize("a b"));
        assert_eq!(canonical_key("a\u{0345}b"), canonical_key("a b"));
        assert_eq!(score_title_match("a\u{0345}b", &variants(&["a b"])), 1040);
        // Modifier letters are \p{L} and stay.
        assert_eq!(normalize("a\u{02b9}b"), "a\u{02b9}b");
        // Alphabetic marks outside the combining blocks:
        // Devanagari vowel sign (Mc) and Thai mark (Mn) are
        // not \p{L}/\p{N}, so Kotlin split the word there.
        assert_eq!(normalize("\u{0926}\u{0947}\u{0935}"), "\u{0926} \u{0935}");
        assert_eq!(
            score_title_match("\u{0926}\u{0947}\u{0935}", &variants(&["\u{0926} \u{0935}"])),
            1040
        );
        assert_eq!(normalize("a\u{0e31}b"), "a b");
        assert_eq!(normalize("a\u{093e}b"), "a b");
        // Circled letters are So, not \p{L}.
        assert_eq!(normalize("a\u{24b6}b"), "a b");
    }

    #[test]
    fn episode_suffix_accepts_unicode_digits() {
        // Android \d is Unicode Nd: fullwidth-numbered
        // episodes stay distinct instead of merging.
        assert_eq!(
            canonical_group_key("Umineko Episode \u{ff11}"),
            "umineko no naku koro ni episode \u{ff11}"
        );
        assert_ne!(
            canonical_group_key("Umineko Episode \u{ff11}"),
            canonical_group_key("Umineko Episode \u{ff12}")
        );
        assert_eq!(
            canonical_group_key("Umineko Episode \u{0661}"),
            "umineko no naku koro ni episode \u{0661}"
        );
        // Boundaries still apply around the suffix.
        assert_eq!(
            canonical_group_key("Umineko Episode \u{ff11}x"),
            "umineko no naku koro ni"
        );
        assert_eq!(
            canonical_group_key("Umineko xepisode 1"),
            "umineko no naku koro ni"
        );
    }

    #[test]
    fn alias_boundaries_are_unicode() {
        // Embedded between CJK word characters there is no
        // word boundary, so the alias group does not expand.
        assert_eq!(
            curated_aliases("\u{65b0}solo leveling\u{7248}"),
            variants(&["\u{65b0}solo leveling\u{7248}"])
        );
        let spaced = curated_aliases("\u{65b0} solo leveling \u{7248}");
        assert!(spaced.contains(&"ore dake level up na ken".to_string()));
    }

    #[test]
    fn canonical_keys_match_kotlin() {
        assert_eq!(canonical_key("Solo Leveling"), "ore dake level up na ken");
        assert_eq!(canonical_key("Unknown Title"), "unknown title");
        assert_eq!(canonical_key("  "), "");
        assert_eq!(
            canonical_group_key("The Heroes Episode 12"),
            "heroe episode 12"
        );
        assert_eq!(
            canonical_group_key("Solo Leveling Episode 3"),
            "ore dake level up na ken episode 3"
        );
        assert_eq!(canonical_group_key("The Apothecary Diaries"), "kusuriya no hitorigoto");
        assert_eq!(canonical_group_key("Demon Slayer"), "kimetsu no yaiba");
        assert_eq!(
            canonical_group_key("Beginning After The End"),
            canonical_group_key("The Beginning After The End")
        );
    }

    #[test]
    fn aliases_match_kotlin() {
        let aliases = curated_aliases("solo leveling");
        assert!(aliases.contains(&"ore dake level up na ken".to_string()));
        assert!(aliases.contains(&"solo leveling".to_string()));
        assert_eq!(curated_aliases(""), Vec::<String>::new());
        assert_eq!(curated_aliases("unknown thing"), variants(&["unknown thing"]));
    }

    #[test]
    fn acronym_and_scores_match_kotlin() {
        assert!(matches_acronym("Attack on Titan", "aot"));
        assert!(matches_acronym("Boku no Hero Academia", "bnha"));
        assert!(!matches_acronym("Solo", "sl"));
        assert_eq!(score_title_match("Solo Leveling", &variants(&["solo leveling"])), 1040);
        assert_eq!(
            score_title_match("Solo Leveling Ragnarok", &variants(&["x", "solo leveling"])),
            820
        );
        assert_eq!(score_title_match("Attack on Titan", &variants(&["aot"])), 760);
        assert_eq!(score_title_match("Nothing Alike", &variants(&["solo leveling"])), 0);
        // Partial-word fallback carries no primary bonus (Kotlin
        // parity): 2 of 5 words = 48, below the 60 cutoff.
        assert_eq!(
            score_title_match("Mother", &variants(&["the beginning after the end"])),
            48
        );
        assert_eq!(
            score_title_match("Alpha Beta", &variants(&["alpha gamma"])),
            60
        );
    }

    #[test]
    fn genre_scores_match_kotlin() {
        let genres = variants(&["Action", "Slice of Life"]);
        assert_eq!(genre_score(&genres, &variants(&["action"])), 640);
        assert_eq!(genre_score(&genres, &variants(&["slice"])), 560);
        assert_eq!(genre_score(&variants(&["Reaction"]), &variants(&["action"])), 0);
        assert_eq!(genre_score(&variants(&["2018"]), &variants(&["18"])), 0);
    }

    #[test]
    fn protocol_round_trip() {
        let input = encode_fields(&variants(&[
            "rankBatch", "1", "solo leveling", "2",
            "Solo Leveling", "1", "Action",
            "Other: Title", "0",
        ]));
        let framed = parse_fields(&search_call(&input)).unwrap();
        assert_eq!(framed[0], "6");
        let out = &framed[1..];
        assert_eq!(out[0], "1040");
        assert_eq!(out[2], "ore dake level up na ken");
        assert_eq!(out.len(), 6);
        assert_eq!(search_call("bogus"), "");
        assert_eq!(search_call("3:xyz"), "");
    }
}
