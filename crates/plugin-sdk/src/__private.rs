//! Implementation details of [`export_source!`](crate::export_source). Not public API.

use crate::Source;
use noctra_plugin_api::{CallResult, PluginError, Request};
use serde::Serialize;

pub fn alloc(len: u32) -> u32 {
    let mut buf = Vec::<u8>::with_capacity(len as usize);
    let ptr = buf.as_mut_ptr();
    std::mem::forget(buf);
    ptr as u32
}

/// # Safety
/// `ptr`/`len` must come from [`alloc`] (or from a buffer this module leaked).
pub unsafe fn dealloc(ptr: u32, len: u32) {
    if len > 0 {
        drop(unsafe { Vec::from_raw_parts(ptr as *mut u8, 0, len as usize) });
    }
}

/// # Safety
/// `ptr`/`len` must describe a buffer obtained from [`alloc`] and fully written by the host.
pub unsafe fn call<S: Source>(ptr: u32, len: u32) -> u64 {
    let input = unsafe { Vec::from_raw_parts(ptr as *mut u8, len as usize, len as usize) };
    let output = dispatch::<S>(&input);
    leak(output)
}

fn leak(mut bytes: Vec<u8>) -> u64 {
    bytes.shrink_to_fit();
    let len = bytes.len() as u64;
    let ptr = bytes.as_mut_ptr() as u64;
    std::mem::forget(bytes);
    (ptr << 32) | len
}

/// Decodes a request, runs it and encodes the [`CallResult`]. Public for tests.
pub fn dispatch<S: Source>(input: &[u8]) -> Vec<u8> {
    let request: Request = match serde_json::from_slice(input) {
        Ok(r) => r,
        Err(e) => return encode::<()>(Err(PluginError::other(format!("bad request: {e}")))),
    };
    if let Request::Info = request {
        return encode(Ok(S::info()));
    }
    let source = S::new();
    match request {
        Request::Info => unreachable!(),
        Request::Popular { page } => encode(source.popular(page)),
        Request::Latest { page } => encode(source.latest(page)),
        Request::Search { query, page, filters } => encode(source.filtered_search(&query, page, &filters)),
        Request::Filters => encode(source.filters()),
        Request::Details { key } => encode(source.details(&key)),
        Request::Chapters { key } => encode(source.chapters(&key)),
        Request::Pages { chapter_key } => encode(source.pages(&chapter_key)),
    }
}

fn encode<T: Serialize>(result: Result<T, PluginError>) -> Vec<u8> {
    serde_json::to_vec(&CallResult::from(result)).unwrap_or_else(|e| {
        let fallback: CallResult<()> = CallResult::Err(PluginError::other(format!("encode: {e}")));
        serde_json::to_vec(&fallback).expect("fallback encodes")
    })
}

#[cfg(test)]
mod tests {
    use super::dispatch;
    use crate::{Filter, FilterOption, Filters, MangaEntry, MangaPage, Result, Source, SourceInfo};

    struct Plain;
    impl Source for Plain {
        fn info() -> SourceInfo {
            SourceInfo {
                id: "plain".into(),
                name: "Plain".into(),
                version: "1".into(),
                base_url: String::new(),
                lang: "en".into(),
                nsfw: false,
                supports_latest: false,
            }
        }
        fn new() -> Self {
            Self
        }
        fn popular(&self, _: u32) -> Result<MangaPage> {
            Ok(page("popular"))
        }
        fn search(&self, query: &str, _: u32) -> Result<MangaPage> {
            Ok(page(query))
        }
    }

    struct Filtered;
    impl Source for Filtered {
        fn info() -> SourceInfo {
            Plain::info()
        }
        fn new() -> Self {
            Self
        }
        fn filters(&self) -> Result<Vec<Filter>> {
            Ok(vec![Filter::Select {
                id: "status".into(),
                name: "Status".into(),
                options: vec![FilterOption::new("ongoing", "Ongoing")],
                default: None,
            }])
        }
        fn filtered_search(&self, query: &str, _: u32, filters: &Filters) -> Result<MangaPage> {
            Ok(page(&format!("{query}|{}", filters.get("status").unwrap_or("-"))))
        }
    }

    fn page(key: &str) -> MangaPage {
        MangaPage { items: vec![MangaEntry { key: key.into(), ..Default::default() }], has_next: false }
    }

    fn call<S: Source>(request: &str) -> String {
        String::from_utf8(dispatch::<S>(request.as_bytes())).unwrap()
    }

    #[test]
    fn sources_without_filters_keep_working() {
        assert_eq!(call::<Plain>(r#"{"method":"filters"}"#), r#"{"ok":[]}"#);
        let filtered =
            r#"{"method":"search","params":{"query":"solo","page":1,"filters":{"status":{"values":["x"]}}}}"#;
        assert!(call::<Plain>(filtered).contains(r#""key":"solo""#));
        let browse = r#"{"method":"search","params":{"query":"","page":1,"filters":{"status":{"values":["x"]}}}}"#;
        assert!(call::<Plain>(browse).contains(r#""key":"popular""#));
    }

    #[test]
    fn filters_reach_the_source() {
        assert!(call::<Filtered>(r#"{"method":"filters"}"#).contains(r#""type":"select","id":"status""#));
        let req = r#"{"method":"search","params":{"query":"","page":1,"filters":{"status":{"values":["ongoing"]}}}}"#;
        assert!(call::<Filtered>(req).contains(r#""key":"|ongoing""#));
        assert!(call::<Filtered>(r#"{"method":"search","params":{"query":"a","page":1}}"#).contains(r#""key":"a|-""#));
    }
}
