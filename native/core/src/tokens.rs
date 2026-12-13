use crate::HIGHLIGHT_LIMIT;

// The IDs are part of tokensV1. They are independent of Kotlin enum ordering.
#[repr(i32)]
enum Kind {
    Keyword = 1,
    Literal = 2,
    Builtin = 3,
    String = 4,
    Comment = 5,
    Number = 6,
}

fn ident_start(c: u8) -> bool {
    c.is_ascii_alphabetic() || matches!(c, b'_' | b'$')
}

fn ident_part(c: u8) -> bool {
    ident_start(c) || c.is_ascii_digit()
}

fn word_kind(word: &[u8]) -> Option<Kind> {
    match word {
        b"async" | b"await" | b"break" | b"case" | b"catch" | b"class" | b"const" | b"continue"
        | b"debugger" | b"default" | b"delete" | b"do" | b"else" | b"export" | b"extends"
        | b"finally" | b"for" | b"from" | b"function" | b"if" | b"import" | b"in"
        | b"instanceof" | b"let" | b"new" | b"of" | b"return" | b"static" | b"super"
        | b"switch" | b"this" | b"throw" | b"try" | b"typeof" | b"var" | b"void" | b"while"
        | b"with" | b"yield" => Some(Kind::Keyword),
        b"true" | b"false" | b"null" | b"undefined" | b"NaN" | b"Infinity" => Some(Kind::Literal),
        b"console" | b"droidx" | b"require" | b"module" | b"exports" | b"globalThis"
        | b"Promise" | b"JSON" | b"Math" | b"Date" | b"Object" | b"Array" | b"Map" | b"Set"
        | b"Error" | b"TypeError" | b"RangeError" | b"SyntaxError" | b"RegExp" | b"Number"
        | b"String" | b"Boolean" | b"Uint8Array" | b"TextEncoder" | b"TextDecoder"
        | b"URLSearchParams" | b"setTimeout" | b"setInterval" | b"clearTimeout"
        | b"clearInterval" | b"atob" | b"btoa" | b"parseInt" | b"parseFloat" | b"isNaN"
        | b"isFinite" => Some(Kind::Builtin),
        _ => None,
    }
}

// Follow the existing highlighter's permissive rules for incomplete literals while typing.
fn number_end(s: &[u8], mut i: usize) -> usize {
    match (s[i], s.get(i + 1)) {
        (b'0', Some(b'x' | b'X')) => {
            i += 2;
            while i < s.len() && (s[i].is_ascii_hexdigit() || s[i] == b'_') {
                i += 1;
            }
        }
        (b'0', Some(b'b' | b'B')) => {
            i += 2;
            while matches!(s.get(i), Some(b'0' | b'1' | b'_')) {
                i += 1;
            }
        }
        _ => {
            while matches!(s.get(i), Some(b'0'..=b'9' | b'_' | b'.')) {
                i += 1;
            }
            if matches!(s.get(i), Some(b'e' | b'E')) {
                i += 1;
                if matches!(s.get(i), Some(b'+' | b'-')) {
                    i += 1;
                }
                while matches!(s.get(i), Some(b'0'..=b'9' | b'_')) {
                    i += 1;
                }
            }
        }
    }
    i + usize::from(s.get(i) == Some(&b'n'))
}

/// Produce non-overlapping (start, end, kind) triples with an exclusive end.
/// This is a syntax highlighter, not a parser or a validator for executable scripts.
pub fn highlight(text: &[u16]) -> Option<Vec<i32>> {
    if text.len() > HIGHLIGHT_LIMIT {
        return None;
    }
    // Every delimiter is ASCII. Map each other UTF-16 unit to a non-delimiter so
    // even supplementary characters and incomplete surrogate pairs retain their offsets.
    let s: Vec<u8> = text.iter().map(|&u| u.min(128) as u8).collect();
    let mut spans = Vec::with_capacity(s.len() / 2);
    let mut i = 0;
    while i < s.len() {
        let start = i;
        let c = s[i];
        let next = s.get(i + 1);
        let kind = match c {
            b'/' if next == Some(&b'/') => {
                i += 2;
                while i < s.len() && s[i] != b'\n' {
                    i += 1;
                }
                Kind::Comment
            }
            b'/' if next == Some(&b'*') => {
                i += 2;
                while i + 1 < s.len() && !(s[i] == b'*' && s[i + 1] == b'/') {
                    i += 1;
                }
                i = (i + 2).min(s.len());
                Kind::Comment
            }
            b'\'' | b'"' | b'`' => {
                i += 1;
                while i < s.len() {
                    let ch = s[i];
                    i += 1;
                    if ch == b'\\' && i < s.len() {
                        i += 1;
                    } else if ch == c {
                        break;
                    }
                }
                Kind::String
            }
            _ if c.is_ascii_digit()
                || (c == b'.'
                    && next.is_some_and(u8::is_ascii_digit)
                    && (i == 0 || !ident_part(s[i - 1]))) =>
            {
                i = number_end(&s, i);
                Kind::Number
            }
            _ if ident_start(c) => {
                i += 1;
                while i < s.len() && ident_part(s[i]) {
                    i += 1;
                }
                if start > 0 && s[start - 1] == b'.' {
                    continue;
                }
                let Some(kind) = word_kind(&s[start..i]) else {
                    continue;
                };
                kind
            }
            _ => {
                i += 1;
                continue;
            }
        };
        spans.extend_from_slice(&[start as i32, i as i32, kind as i32]);
    }
    Some(spans)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn recognizes_direct_names_and_keeps_code_unit_positions() {
        let input: Vec<_> = "🚀const x=0xffn;obj.delete(true)//x"
            .encode_utf16()
            .collect();
        assert_eq!(
            highlight(&input).unwrap(),
            [2, 7, 1, 10, 15, 6, 27, 31, 2, 32, 35, 5]
        );
    }

    #[test]
    fn clips_incomplete_strings_and_comments() {
        for text in ["/*", "/*a", "'\\", "\"🚀", "/*a**", "//\r"] {
            let units: Vec<_> = text.encode_utf16().collect();
            let expected = if text.starts_with('/') { 5 } else { 4 };
            assert_eq!(
                highlight(&units).unwrap(),
                [0, units.len() as i32, expected]
            );
        }
        assert!(highlight(&vec![65; HIGHLIGHT_LIMIT + 1]).is_none());
        assert_eq!(highlight(&vec![65; HIGHLIGHT_LIMIT]).unwrap(), []);
    }
}
