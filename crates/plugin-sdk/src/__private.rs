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
        Request::Search { query, page } => encode(source.search(&query, page)),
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
