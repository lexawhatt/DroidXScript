//! Copy primitive arrays at the JNI boundary. No Java or native references outlive a call.
#![deny(unsafe_code)]

use droidx_core::{HIGHLIGHT_LIMIT, SEARCH_LIMIT};
use jni::{
    objects::{JCharArray, JClass},
    sys::{jboolean, jint, jintArray},
    JNIEnv,
};

fn read(env: &JNIEnv, input: JCharArray, max: usize) -> Option<Vec<u16>> {
    let len = env.get_array_length(&input).ok()? as usize;
    if len > max {
        return None;
    }
    let mut data = vec![0; len];
    if len != 0 {
        env.get_char_array_region(input, 0, &mut data).ok()?;
    }
    Some(data)
}

fn output(
    env: &JNIEnv,
    compute: impl FnOnce() -> Option<Vec<i32>> + std::panic::UnwindSafe,
) -> jintArray {
    std::panic::catch_unwind(|| {
        let values = compute()?;
        let array = env.new_int_array(values.len().try_into().ok()?).ok()?;
        if !values.is_empty() {
            env.set_int_array_region(&array, 0, &values).ok()?;
        }
        Some(array.into_raw())
    })
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

// The versioned symbols must match the two static methods on NativeCore.
#[allow(unsafe_code)]
#[no_mangle]
pub extern "system" fn Java_uz_droidxscript_ui_NativeCore_searchV1(
    env: JNIEnv,
    _class: JClass,
    text: JCharArray,
    query: JCharArray,
    exact: jboolean,
    limit: jint,
) -> jintArray {
    output(&env, || {
        let mut text = read(&env, text, SEARCH_LIMIT)?;
        let mut query = read(&env, query, SEARCH_LIMIT)?;
        droidx_core::find(&mut text, &mut query, exact != 0, limit.try_into().ok()?)
    })
}

#[allow(unsafe_code)]
#[no_mangle]
pub extern "system" fn Java_uz_droidxscript_ui_NativeCore_tokensV1(
    env: JNIEnv,
    _class: JClass,
    text: JCharArray,
) -> jintArray {
    output(&env, || {
        droidx_core::highlight(&read(&env, text, HIGHLIGHT_LIMIT)?)
    })
}
