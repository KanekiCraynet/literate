//! Single-pass HTML-to-text conversion for chapter bodies.
//!
//! This replaces the Kotlin implementation that used to live in
//! `NovelProvider.kt` (`htmlText` / `htmlParagraphs`): it compiled
//! about ten regexes and rescanned the fragment on every call,
//! once per paragraph. This version walks the input once, and
//! there is no Kotlin fallback.
//!
//! One deliberate divergence: numeric entities naming a lone UTF-16
//! surrogate (for example `&#55296;`) are left as-is here, because a
//! Rust `char` cannot hold one. The Kotlin version emits the lone
//! surrogate. Provider HTML carrying such an entity is already
//! malformed, and leaving the text visible beats corrupting it.

pub mod search;

/// Decode the small entity set the providers actually emit.
/// `&amp;` decodes in the same left-to-right pass, so `&amp;lt;`
/// becomes `&lt;`, never `<` — matching the Kotlin order where the
/// `&amp;` replacement runs last.
pub fn decode_entities(raw: &str) -> String {
    if !raw.contains('&') {
        return raw.to_owned();
    }
    let mut out = String::with_capacity(raw.len());
    let bytes = raw.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'&' {
            if let Some((ch, len)) = parse_entity(&raw[i..]) {
                out.push(ch);
                i += len;
                continue;
            }
        }
        let ch_len = utf8_len(bytes[i]);
        out.push_str(&raw[i..i + ch_len]);
        i += ch_len;
    }
    out
}

fn utf8_len(first: u8) -> usize {
    match first {
        0..=0x7F => 1,
        0xC0..=0xDF => 2,
        0xE0..=0xEF => 3,
        _ => 4,
    }
}

/// Parse one entity at the start of `s` (which begins with `&`).
/// Returns the decoded char and the entity's byte length.
fn parse_entity(s: &str) -> Option<(char, usize)> {
    const NAMED: [(&str, char); 7] = [
        ("&nbsp;", ' '),
        ("&quot;", '"'),
        ("&#39;", '\''),
        ("&apos;", '\''),
        ("&lt;", '<'),
        ("&gt;", '>'),
        ("&amp;", '&'),
    ];
    for (name, ch) in NAMED {
        if s.starts_with(name) {
            return Some((ch, name.len()));
        }
    }
    let rest = s.strip_prefix("&#")?;
    let (digits, radix) = match rest.strip_prefix(['x', 'X']) {
        // The Kotlin regex is &#x...; only: uppercase X stays literal.
        Some(hex) if rest.starts_with('x') => (hex, 16),
        _ => (rest, 10),
    };
    // Scan valid digits first: searching for ';' first would rescan
    // the whole suffix on input like "&#" repeated (no ';' at all).
    let end = digits
        .bytes()
        .position(|b| !(b as char).is_digit(radix))
        .unwrap_or(digits.len());
    if end == 0 || !digits[end..].starts_with(';') {
        return None;
    }
    let num = &digits[..end];
    let code = u32::from_str_radix(num, radix).ok()?;
    let ch = char::from_u32(code)?;
    Some((ch, s.len() - digits.len() + end + 1))
}

/// Case-insensitive search for an ASCII needle in `haystack`,
/// starting at byte offset `from`. Returns the byte index.
fn find_ascii_ci(haystack: &str, needle: &str, from: usize) -> Option<usize> {
    let h = haystack.as_bytes();
    let n = needle.as_bytes();
    if n.is_empty() || h.len() < from + n.len() {
        return None;
    }
    // Jump between candidate first bytes (either case) instead of
    // comparing at every byte.
    let mut i = from;
    while i + n.len() <= h.len() {
        i += h[i..].iter().position(|&b| b.eq_ignore_ascii_case(&n[0]))?;
        if i + n.len() <= h.len() && h[i..i + n.len()].eq_ignore_ascii_case(n) {
            return Some(i);
        }
        i += 1;
    }
    None
}

/// Remove `<script... </script>` and `<style... </style>` spans,
/// matching the Kotlin non-greedy regexes: the opening tag name has
/// no word boundary (`<scriptx>` also opens a span), and an unclosed
/// span is left in place for the tag stripper.
fn strip_spans<'a>(fragment: &'a str, open: &str, close: &str) -> std::borrow::Cow<'a, str> {
    if find_ascii_ci(fragment, open, 0).is_none() {
        return std::borrow::Cow::Borrowed(fragment);
    }
    let mut out = String::with_capacity(fragment.len());
    let mut i = 0;
    while let Some(start) = find_ascii_ci(fragment, open, i) {
        match find_ascii_ci(fragment, close, start) {
            Some(end) => {
                out.push_str(&fragment[i..start]);
                out.push(' ');
                i = end + close.len();
            }
            None => break,
        }
    }
    out.push_str(&fragment[i..]);
    std::borrow::Cow::Owned(out)
}

fn strip_script_style(fragment: &str) -> std::borrow::Cow<'_, str> {
    // Sequential passes, like the Kotlin regexes: script first,
    // then style, so an unclosed script cannot shield a style span.
    let no_script = strip_spans(fragment, "<script", "</script>");
    match strip_spans(&no_script, "<style", "</style>") {
        std::borrow::Cow::Borrowed(_) => no_script,
        owned => std::borrow::Cow::Owned(owned.into_owned()),
    }
}

/// True when `tag` (including the angle brackets) matches the Kotlin
/// `<br\s*/?>` pattern.
fn is_br_tag(tag: &str) -> bool {
    let inner = &tag.as_bytes()[1..tag.len() - 1];
    if inner.len() < 2 || !inner[..2].eq_ignore_ascii_case(b"br") {
        return false;
    }
    let rest = &inner[2..];
    let rest = match rest.iter().position(|b| !matches!(b, b' ' | b'\t' | b'\n' | 0x0C | b'\r')) {
        Some(at) => &rest[at..],
        None => &[][..],
    };
    rest.is_empty() || rest == b"/"
}

/// True when `tag` matches the Kotlin `</p\s*>` pattern.
fn is_close_p_tag(tag: &str) -> bool {
    let inner = &tag.as_bytes()[1..tag.len() - 1];
    inner.len() >= 2
        && inner[..2].eq_ignore_ascii_case(b"/p")
        && inner[2..]
            .iter()
            .all(|b| matches!(b, b' ' | b'\t' | b'\n' | 0x0C | b'\r'))
}

/// Visible text of an HTML fragment, whitespace collapsed.
pub fn html_text(fragment: &str) -> String {
    let scoped = strip_script_style(fragment);
    let mut raw = String::with_capacity(scoped.len());
    let bytes = scoped.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'<' {
            if let Some(rel_end) = scoped[i..].find('>') {
                if rel_end > 1 {
                    let tag = &scoped[i..=i + rel_end];
                    if is_br_tag(tag) {
                        raw.push('\n');
                    } else if is_close_p_tag(tag) {
                        raw.push_str("\n\n");
                    } else {
                        raw.push(' ');
                    }
                    i += rel_end + 1;
                    continue;
                }
            }
        }
        if bytes[i] == b'&' {
            if let Some((ch, len)) = parse_entity(&scoped[i..]) {
                raw.push(ch);
                i += len;
                continue;
            }
        }
        let ch_len = utf8_len(bytes[i]);
        raw.push_str(&scoped[i..i + ch_len]);
        i += ch_len;
    }
    collapse_whitespace(&raw)
}

/// The Kotlin tail: `[ \t]+` to one space, `\n[ \t]+` to `\n`,
/// `\n{3,}` to `\n\n`, then trim. One pass: a run of spaces/tabs
/// collapses to a single space unless it follows a newline, where
/// it disappears; three or more newlines collapse to two. Note the
/// Kotlin order means `a \n\n\n b` keeps the space before the
/// newlines; this pass does the same.
fn collapse_whitespace(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut chars = raw.chars().peekable();
    while let Some(ch) = chars.next() {
        match ch {
            ' ' | '\t' => {
                while matches!(chars.peek(), Some(' ' | '\t')) {
                    chars.next();
                }
                if !out.ends_with('\n') {
                    out.push(' ');
                }
            }
            '\n' => {
                // Count the whole run: newlines separated only by
                // spaces/tabs are one run, because the Kotlin
                // `\n[ \t]+` pass deletes those spaces first.
                let mut count = 1;
                loop {
                    match chars.peek() {
                        Some('\n') => {
                            chars.next();
                            count += 1;
                        }
                        Some(' ' | '\t') => {
                            // Look past the spaces: only consume
                            // them when another newline follows.
                            let mut lookahead = chars.clone();
                            while matches!(lookahead.peek(), Some(' ' | '\t')) {
                                lookahead.next();
                            }
                            if lookahead.peek() == Some(&'\n') {
                                chars = lookahead;
                            } else {
                                break;
                            }
                        }
                        _ => break,
                    }
                }
                out.push('\n');
                if count >= 2 {
                    out.push('\n');
                }
            }
            _ => out.push(ch),
        }
    }
    out.trim().to_owned()
}

/// Value of attribute `name` (`src` / `data-src`) in an `<img` tag
/// (without the closing `>`), double quotes only. The attribute
/// must follow whitespace, so `data-src` never matches `src`.
fn img_attr<'a>(tag: &'a str, name: &str) -> Option<&'a str> {
    let bytes = tag.as_bytes();
    let pat_len = name.len() + 2; // name + ="
    // Skip other attributes' quoted values: alt='Use data-src="x"'
    // must not match the data-src inside the alt text.
    let mut quote: Option<u8> = None;
    let mut at = 5;
    while at + pat_len <= tag.len() {
        match quote {
            Some(q) => {
                if bytes[at] == q {
                    quote = None;
                }
            }
            None if bytes[at] == b'\'' || bytes[at] == b'"' => quote = Some(bytes[at]),
            None if bytes[at - 1].is_ascii_whitespace()
                && bytes[at..at + name.len()].eq_ignore_ascii_case(name.as_bytes())
                && &bytes[at + name.len()..at + pat_len] == b"=\"" =>
            {
                let value = &tag[at + pat_len..];
                let end = value.find('"')?;
                return (!value[..end].trim().is_empty()).then_some(&value[..end]);
            }
            None => {}
        }
        at += 1;
    }
    None
}

/// First `<img ... src="...">` source in `fragment`, matching the
/// Kotlin regex `<img[^>]+src="([^"]+)"[^>]*>`: at least one
/// character between `<img` and `src=`, double quotes only. A real
/// `src` wins; `data-src` alone still counts, as it did under the
/// Kotlin regex (lazy-loaded illustrations).
fn first_img_src(fragment: &str) -> Option<(usize, &str)> {
    let mut from = 0;
    while let Some(start) = find_ascii_ci(fragment, "<img", from) {
        let tag_end = fragment[start..].find('>').map(|e| start + e)?;
        let tag = &fragment[start..tag_end];
        if let Some(src) = img_attr(tag, "src").or_else(|| img_attr(tag, "data-src")) {
            return Some((start, src));
        }
        from = start + 4;
    }
    None
}

/// Paragraphs of a chapter body fragment, blank spacers dropped.
/// Illustrations keep their place as `[[IMG:url]]` entries, the
/// format the reader already renders.
pub fn html_paragraphs(fragment: &str) -> String {
    let scoped = strip_script_style(fragment);
    let mut blocks: Vec<String> = Vec::new();
    let mut i = 0;
    // Cached next-token positions: rescanning the suffix for the
    // next image (or paragraph) on every iteration is quadratic on
    // a long image-free chapter.
    let mut next_p: Option<Option<usize>> = None;
    let mut next_img: Option<Option<(usize, &str)>> = None;
    while i < scoped.len() {
        if matches!(next_p, Some(Some(at)) if at < i) {
            next_p = None;
        }
        if matches!(next_img, Some(Some((at, _))) if at < i) {
            next_img = None;
        }
        let p_at = *next_p.get_or_insert_with(|| {
            find_ascii_ci(&scoped, "<p", i).filter(|&at| {
                scoped[at..].find('>').is_some_and(|e| {
                    // <p[^>]*> : the char after p may be anything but >
                    e >= 2
                })
            })
        });
        let img = *next_img.get_or_insert_with(|| {
            first_img_src(&scoped[i..]).map(|(offset, src)| (i + offset, src))
        });
        let img_at = img.map(|(at, _)| at);
        let next = match (p_at, img_at) {
            (Some(a), Some(b)) => a.min(b),
            (Some(a), None) => a,
            (None, Some(b)) => b,
            (None, None) => break,
        };
        if Some(next) == img_at && (p_at.is_none() || next < p_at.unwrap()) {
            // Standalone image token.
            let Some((tag_start, src)) = img else { break };
            let src = src.to_owned();
            if !src.trim().is_empty() {
                blocks.push(format!("[[IMG:{}]]", decode_entities(&src)));
            }
            i = scoped[tag_start..]
                .find('>')
                .map(|e| tag_start + e + 1)
                .unwrap_or(scoped.len());
            next_img = None;
            continue;
        }
        // Paragraph token: <p[^>]*>(.*?)</p>
        let open_end = scoped[next..].find('>').map(|e| next + e + 1).unwrap();
        let Some(close_at) = find_ascii_ci(&scoped, "</p>", open_end) else {
            // Unclosed paragraph: skip the opening tag and keep
            // scanning, so a following image is not lost.
            i = open_end;
            continue;
        };
        let inner = &scoped[open_end..close_at];
        let inner_img = first_img_src(inner).map(|(_, src)| src.to_owned());
        let text = html_text(inner);
        if !text.is_empty() {
            blocks.push(text);
        }
        if let Some(src) = inner_img {
            if !src.trim().is_empty() {
                blocks.push(format!("[[IMG:{}]]", decode_entities(&src)));
            }
        }
        i = close_at + 4;
    }
    if blocks.is_empty() {
        html_text(&scoped)
    } else {
        blocks.join("\n\n")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn entities_decode_once() {
        assert_eq!(decode_entities("&amp;lt;"), "&lt;");
        assert_eq!(decode_entities("a&nbsp;b &quot;c&quot; &#39;d&#39;"), "a b \"c\" 'd'");
        assert_eq!(decode_entities("&#65;&#x42;&#X43;"), "AB&#X43;");
        assert_eq!(decode_entities("&#99999999; &#xZZ; &unknown;"), "&#99999999; &#xZZ; &unknown;");
        assert_eq!(decode_entities("plain"), "plain");
        // No ';' anywhere: digit scan must reject at once, and a
        // digit run not closed by ';' stays literal.
        assert_eq!(decode_entities("&#&#&#"), "&#&#&#");
        assert_eq!(decode_entities("&#65x; &#x41x;"), "&#65x; &#x41x;");
    }

    #[test]
    fn text_strips_tags_script_style() {
        assert_eq!(
            html_text("<p>Hello <b>world</b></p><script>var x=1;</script><style>.a{}</style>"),
            "Hello world"
        );
        assert_eq!(html_text("a<br>b<br/>c<br />d"), "a\nb\nc\nd");
        assert_eq!(html_text("<p>one</p><p>two</p>"), "one\n\ntwo");
        assert_eq!(html_text("  spaced \t out  "), "spaced out");
        assert_eq!(html_text("&lt;p&gt;literal&lt;/p&gt;"), "<p>literal</p>");
        assert_eq!(html_text("unclosed <script>kept text"), "unclosed kept text");
    }

    #[test]
    fn paragraphs_keep_images_in_place() {
        assert_eq!(
            html_paragraphs("<p>First.</p><p><img src=\"https://x/y.jpg\"></p><p>Second &amp; last.</p>"),
            "First.\n\n[[IMG:https://x/y.jpg]]\n\nSecond & last."
        );
        assert_eq!(
            html_paragraphs("<p>Text <img src=\"a.png\"> tail</p>"),
            "Text tail\n\n[[IMG:a.png]]"
        );
        assert_eq!(html_paragraphs("no paragraphs<br>here"), "no paragraphs\nhere");
        assert_eq!(html_paragraphs("<p>  </p>"), "");
        // Review batch: uppercase SRC, data-src shadow, unclosed
        // paragraph before an image, unclosed script before style,
        // newline run split by spaces, multibyte tag name.
        assert_eq!(
            html_paragraphs("<p>x</p><IMG SRC=\"up.jpg\">"),
            "x\n\n[[IMG:up.jpg]]"
        );
        assert_eq!(
            html_paragraphs("<img data-src=\"lazy.jpg\" src=\"real.jpg\">"),
            "[[IMG:real.jpg]]"
        );
        assert_eq!(
            html_paragraphs("<p>unclosed <img src=\"after.jpg\">"),
            "[[IMG:after.jpg]]"
        );
        assert_eq!(
            html_text("<script>unclosed <style>.a{}</style>visible"),
            "unclosed visible"
        );
        assert_eq!(html_text("a<br><br> \n b"), "a\n\nb");
        assert_eq!(html_text("<\u{1f600}tag>text"), "text");
        assert_eq!(html_paragraphs("<img src=\" \">"), "");
        // data-src alone is the lazy-load URL, not a placeholder to
        // drop; a real src still wins over it (asserted above).
        assert_eq!(
            html_paragraphs("<p>Text</p><img data-src=\"real.jpg\">"),
            "Text\n\n[[IMG:real.jpg]]"
        );
        // Long image-free chapter: cached scan, same output.
        assert_eq!(
            html_paragraphs("<img alt='Use data-src=\"sample.jpg\"' data-src=\"real.jpg\">"),
            "[[IMG:real.jpg]]"
        );
        let plain = "<p>para</p>".repeat(2000);
        assert_eq!(html_paragraphs(&plain).matches("para").count(), 2000);
    }
}

// Compiled on the host too: JVM unit tests load the host build.
mod jni_bridge {
    //! Zero-dependency JNI over UTF-8 byte arrays. The `jni` crate
    //! pulls 30 packages for two calls; the four vtable slots used
    //! here are fixed by the JNI specification and verified against
    //! the NDK 27 `jni.h` (GetArrayLength 171, NewByteArray 176,
    //! GetByteArrayRegion 200, SetByteArrayRegion 208, counting the
    //! four reserved slots). Returning null on any failure makes
    //! the Kotlin side throw; there is no fallback.
    use super::search::search_call;
    use super::{decode_entities, html_paragraphs, html_text};
    use std::ffi::c_void;

    type JNIEnv = *mut *const usize;
    type JObject = *mut c_void;

    unsafe fn slot<T>(env: JNIEnv, index: usize) -> T {
        let table = *env;
        std::mem::transmute_copy(&*table.add(index))
    }

    unsafe fn convert(env: JNIEnv, input: JObject, f: fn(&str) -> String) -> JObject {
        if env.is_null() || input.is_null() {
            return std::ptr::null_mut();
        }
        let get_length: unsafe extern "system" fn(JNIEnv, JObject) -> i32 = slot(env, 171);
        let new_array: unsafe extern "system" fn(JNIEnv, i32) -> JObject = slot(env, 176);
        let get_region: unsafe extern "system" fn(JNIEnv, JObject, i32, i32, *mut i8) =
            slot(env, 200);
        let set_region: unsafe extern "system" fn(JNIEnv, JObject, i32, i32, *const i8) =
            slot(env, 208);

        let len = get_length(env, input);
        if len < 0 {
            return std::ptr::null_mut();
        }
        let mut bytes = vec![0u8; len as usize];
        get_region(env, input, 0, len, bytes.as_mut_ptr().cast::<i8>());
        let Ok(text) = std::str::from_utf8(&bytes) else {
            return std::ptr::null_mut();
        };
        let out = f(text).into_bytes();
        let Ok(out_len) = i32::try_from(out.len()) else {
            return std::ptr::null_mut();
        };
        let array = new_array(env, out_len);
        if array.is_null() {
            return std::ptr::null_mut();
        }
        set_region(env, array, 0, out_len, out.as_ptr().cast::<i8>());
        array
    }

    #[no_mangle]
    pub extern "system" fn Java_com_literate_novel_data_RustHtml_htmlTextNative(
        env: JNIEnv,
        _this: JObject,
        input: JObject,
    ) -> JObject {
        unsafe { convert(env, input, html_text) }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_literate_novel_data_RustHtml_decodeEntitiesNative(
        env: JNIEnv,
        _this: JObject,
        input: JObject,
    ) -> JObject {
        unsafe { convert(env, input, decode_entities) }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_literate_novel_data_RustHtml_htmlParagraphsNative(
        env: JNIEnv,
        _this: JObject,
        input: JObject,
    ) -> JObject {
        unsafe { convert(env, input, html_paragraphs) }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_literate_novel_data_RustSearch_searchCallNative(
        env: JNIEnv,
        _this: JObject,
        input: JObject,
    ) -> JObject {
        unsafe { convert(env, input, search_call) }
    }
}
