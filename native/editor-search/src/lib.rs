//! Bounded, non-overlapping search over the UTF-16 offsets used by Compose.
#![deny(unsafe_code)]

use jni::{
    objects::{JCharArray, JClass},
    sys::{jboolean, jintArray},
    JNIEnv,
};

const LIMIT: usize = 512 * 1024;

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
fn offsets(text: &[u16], query: &[u16]) -> Vec<i32> {
    let mut hits = Vec::new();
    if query.is_empty() || query.len() > text.len() {
        return hits;
    }
    let mut prefix = vec![0_usize; query.len()];
    let mut matched = 0;
    for i in 1..query.len() {
        while matched > 0 && query[i] != query[matched] {
            matched = prefix[matched - 1];
        }
        if query[i] == query[matched] {
            matched += 1;
        }
        prefix[i] = matched;
    }
    matched = 0;
    for (i, &unit) in text.iter().enumerate() {
        while matched > 0 && unit != query[matched] {
            matched = prefix[matched - 1];
        }
        if unit == query[matched] {
            matched += 1;
            if matched == query.len() {
                hits.push((i + 1 - matched) as i32);
                matched = 0;
            }
        }
    }
    hits
}

fn read(env: &JNIEnv, array: JCharArray) -> Option<Vec<u16>> {
    let len = env.get_array_length(&array).ok()? as usize;
    if len > LIMIT {
        return None;
    }
    let mut data = vec![0; len];
    env.get_char_array_region(array, 0, &mut data).ok()?;
    Some(data)
}

fn search(env: &JNIEnv, text: JCharArray, query: JCharArray, exact: bool) -> Option<jintArray> {
    let mut text = read(env, text)?;
    let mut query = read(env, query)?;
    if !exact && (!fold_ascii(&mut query) || !fold_ascii(&mut text)) {
        // Kotlin owns Unicode case folding, including surrogate handling.
        return None;
    }
    let hits = offsets(&text, &query);
    let result = env.new_int_array(hits.len() as i32).ok()?;
    env.set_int_array_region(&result, 0, &hits).ok()?;
    Some(result.into_raw())
}

// The exported symbol must match the single static method in NativeSearch.kt.
#[allow(unsafe_code)]
#[no_mangle]
pub extern "system" fn Java_uz_droidxscript_ui_NativeSearch_offsets(
    env: JNIEnv,
    _class: JClass,
    text: JCharArray,
    query: JCharArray,
    exact: jboolean,
) -> jintArray {
    std::panic::catch_unwind(|| search(&env, text, query, exact != 0))
        .ok()
        .flatten()
        .unwrap_or(std::ptr::null_mut())
}

#[cfg(test)]
mod tests {
    use super::*;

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
        let mut query = vec![65; LIMIT / 2];
        query.push(66);
        assert!(offsets(&vec![65; LIMIT], &query).is_empty());
    }
}
