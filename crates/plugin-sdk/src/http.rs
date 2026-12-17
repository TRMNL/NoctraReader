//! HTTP through the host. Cookies, user agent, redirects and anti-bot
//! detection are handled by the host, so a 2xx [`Response`] is real content.

use crate::{Result, host};
use noctra_plugin_api::{CallResult, HttpRequest, HttpResponse, PluginError};
use scraper::Html;

pub struct RequestBuilder {
    inner: HttpRequest,
}

/// Starts a GET request.
pub fn get(url: impl Into<String>) -> RequestBuilder {
    RequestBuilder::new("GET", url)
}

/// Starts a POST request.
pub fn post(url: impl Into<String>, body: impl Into<String>) -> RequestBuilder {
    let mut b = RequestBuilder::new("POST", url);
    b.inner.body = Some(body.into());
    b
}

impl RequestBuilder {
    fn new(method: &str, url: impl Into<String>) -> Self {
        Self { inner: HttpRequest { method: method.to_owned(), url: url.into(), headers: Vec::new(), body: None } }
    }

    pub fn header(mut self, name: impl Into<String>, value: impl Into<String>) -> Self {
        self.inner.headers.push((name.into(), value.into()));
        self
    }

    /// Sends the request. Non-2xx statuses become [`PluginError::Http`].
    pub fn send(self) -> Result<Response> {
        let payload = serde_json::to_vec(&self.inner).map_err(|e| PluginError::other(e.to_string()))?;
        let raw = host::http(&payload);
        let result: CallResult<HttpResponse> =
            serde_json::from_slice(&raw).map_err(|e| PluginError::other(format!("host reply: {e}")))?;
        let response: HttpResponse = Result::from(result)?;
        if !(200..300).contains(&response.status) {
            return Err(PluginError::Http {
                status: Some(response.status),
                message: format!("{} returned {}", response.url, response.status),
            });
        }
        Ok(Response(response))
    }

    /// Sends the request and parses the body as HTML.
    pub fn html(self) -> Result<Html> {
        Ok(self.send()?.html())
    }

    /// Sends the request and parses the body as JSON.
    pub fn json<T: serde::de::DeserializeOwned>(self) -> Result<T> {
        self.send()?.json()
    }
}

pub struct Response(HttpResponse);

impl Response {
    pub fn status(&self) -> u16 {
        self.0.status
    }

    /// Final URL after redirects.
    pub fn url(&self) -> &str {
        &self.0.url
    }

    pub fn header(&self, name: &str) -> Option<&str> {
        self.0.headers.iter().find(|(k, _)| k.eq_ignore_ascii_case(name)).map(|(_, v)| v.as_str())
    }

    /// Every value of a header that can repeat, such as `Set-Cookie`.
    pub fn header_values<'a>(&'a self, name: &'a str) -> impl Iterator<Item = &'a str> + 'a {
        self.0.headers.iter().filter(move |(k, _)| k.eq_ignore_ascii_case(name)).map(|(_, v)| v.as_str())
    }

    pub fn text(&self) -> &str {
        &self.0.body
    }

    pub fn html(&self) -> Html {
        Html::parse_document(&self.0.body)
    }

    pub fn json<T: serde::de::DeserializeOwned>(&self) -> Result<T> {
        serde_json::from_str(&self.0.body).map_err(|e| PluginError::parse(format!("json: {e}")))
    }
}
