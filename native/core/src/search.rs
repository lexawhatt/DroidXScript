use crate::SEARCH_LIMIT;

/// Reuse the JNI input copies for ASCII folding. Kotlin owns Unicode case matching.
pub fn find(text: &mut [u16], query: &mut [u16], exact: bool, limit: usize) -> Option<Vec<i32>> {
    if text.len() > SEARCH_LIMIT || query.len() > SEARCH_LIMIT {
        return None;
    }
    if !exact && (!fold_ascii(query) || !fold_ascii(text)) {
        return None;
    }
    Some(offsets(text, query, limit))
}

fn fold_ascii(units: &mut [u16]) -> bool {
    for unit in units {
        if *unit > 127 {
            return false;
        }
        *unit = (*unit as u8).to_ascii_lowercase() as u16;
    }
    true
}

// KMP bounds the work for repetitive input even when a long prefix almost matches.
fn offsets(text: &[u16], query: &[u16], limit: usize) -> Vec<i32> {
    let mut hits = Vec::new();
    if limit == 0 || query.is_empty() || query.len() > text.len() {
        return hits;
    }
    let mut prefix = vec![0_u32; query.len()];
    let mut matched = 0;
    for i in 1..query.len() {
        while matched > 0 && query[i] != query[matched] {
            matched = prefix[matched - 1] as usize;
        }
        if query[i] == query[matched] {
            matched += 1;
        }
        prefix[i] = matched as u32;
    }
    matched = 0;
    for (i, &unit) in text.iter().enumerate() {
        while matched > 0 && unit != query[matched] {
            matched = prefix[matched - 1] as usize;
        }
        if unit == query[matched] {
            matched += 1;
            if matched == query.len() {
                hits.push((i + 1 - matched) as i32);
                if hits.len() == limit {
                    break;
                }
                matched = 0;
            }
        }
    }
    hits
}

#[cfg(test)]
mod tests {
    use super::{fold_ascii, SEARCH_LIMIT};
    fn offsets(t: &[u16], q: &[u16]) -> Vec<i32> {
        super::offsets(t, q, SEARCH_LIMIT)
    }

    #[test]
    fn respects_utf16_and_nonoverlap() {
        let text: Vec<_> = "🚀aaaaa".encode_utf16().collect();
        assert_eq!(offsets(&text, &[97, 97]), [2, 4]);
        assert_eq!(offsets(&text, &text[..2]), [0]);
        assert!(offsets(&text, &[]).is_empty());
        assert!(offsets(&[], &text).is_empty());
        assert!(!fold_ascii(&mut [0xd800]));
        let mut mixed = [65, 97, 90];
        assert!(fold_ascii(&mut mixed));
        assert_eq!(mixed, [97, 97, 122]);
    }

    #[test]
    fn exhaustive_binary_strings_agree_with_naive_search() {
        fn bits(k: u32) -> Vec<u16> {
            (0..k.ilog2()).map(|i| ((k >> i) & 1) as u16).collect()
        }
        for t in 1..512 {
            let text = bits(t);
            for q in 2..64 {
                let query = bits(q);
                let mut expected = vec![];
                let mut pos = 0;
                while pos < text.len() {
                    if text[pos..].starts_with(&query) {
                        expected.push(pos as i32);
                        pos += query.len();
                    } else {
                        pos += 1;
                    }
                }
                assert_eq!(offsets(&text, &query), expected);
            }
        }
    }

    #[test]
    fn long_repetitive_prefix() {
        let mut query = vec![65; SEARCH_LIMIT / 2];
        query.push(66);
        assert!(offsets(&vec![65; SEARCH_LIMIT], &query).is_empty());
    }
}

#[cfg(test)]
mod dispatch_tests {
    use super::*;

    #[test]
    fn explicit_cap_stops_dense_search_and_unicode_delegates() {
        let mut text = vec![65; SEARCH_LIMIT];
        assert_eq!(find(&mut text, &mut [97], false, 2), Some(vec![0, 1]));
        assert_eq!(find(&mut text, &mut [97], true, 0), Some(vec![]));
        assert_eq!(find(&mut [0xd800], &mut [65], false, 10), None);
        assert_eq!(find(&mut [0xd800], &mut [0xd800], true, 10), Some(vec![0]));
        text.push(65);
        assert_eq!(find(&mut text, &mut [65], true, 10), None);
    }
}
