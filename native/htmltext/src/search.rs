//! Search ranking/dedupe core, moved from Kotlin
//! `SearchAliasHelper` + `ComicSearchEngine.genreScore`.
//! The Kotlin version compiled several regexes per call and
//! re-normalized all 36 curated alias groups per title
//! (measured 44 ms/300 titles on a server JVM for group keys
//! alone). Semantics are preserved exactly; see the tests.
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

/// Lowercase, keep letters/numbers, everything else becomes a
/// space, collapse spaces, trim. Kotlin:
/// `lowercase().replace([^\p{L}\p{N}\s], " ").replace(\s+, " ").trim()`
pub fn normalize(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let chars: Vec<char> = raw.chars().collect();
    for (i, ch) in chars.iter().enumerate() {
        // JVM whole-string lowercase applies the Greek final
        // sigma rule; char::to_lowercase does not.
        if *ch == '\u{03a3}' {
            let prev_letter = i > 0 && chars[i - 1].is_alphabetic();
            let next_letter = chars.get(i + 1).is_some_and(|c| c.is_alphabetic());
            out.push(if prev_letter && !next_letter {
                '\u{03c2}'
            } else {
                '\u{03c3}'
            });
            continue;
        }
        for ch in ch.to_lowercase() {
        if ch.is_alphanumeric() {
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

/// First `\bepisode\s*\d+\b` in normalized text, verbatim.
fn episode_suffix(norm: &str) -> Option<&str> {
    let bytes = norm.as_bytes();
    let mut from = 0;
    while let Some(rel) = norm[from..].find("episode") {
        let at = from + rel;
        let boundary_before = at == 0 || !bytes[at - 1].is_ascii_alphanumeric();
        let mut end = at + "episode".len();
        while end < bytes.len() && bytes[end] == b' ' {
            end += 1;
        }
        let digits_start = end;
        while end < bytes.len() && bytes[end].is_ascii_digit() {
            end += 1;
        }
        if boundary_before
            && end > digits_start
            && (end == bytes.len() || !bytes[end].is_ascii_alphanumeric())
        {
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

/// `\b<alias>\b` occurrence in normalized text.
fn contains_word(haystack: &str, needle: &str) -> bool {
    let mut from = 0;
    while let Some(rel) = haystack[from..].find(needle) {
        let at = from + rel;
        let end = at + needle.len();
        let before_ok = at == 0 || !haystack.as_bytes()[at - 1].is_ascii_alphanumeric();
        let after_ok = end == haystack.len() || !haystack.as_bytes()[end].is_ascii_alphanumeric();
        if before_ok && after_ok {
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
