//! Pure editor operations. Offsets are UTF-16 code units, as in Android and Compose.
#![forbid(unsafe_code)]

mod search;
mod tokens;

pub use search::find;
pub use tokens::highlight;

pub const SEARCH_LIMIT: usize = 512 * 1024;
pub const HIGHLIGHT_LIMIT: usize = 50_000;
