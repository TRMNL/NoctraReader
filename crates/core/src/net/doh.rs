//! DNS over HTTPS (RFC 8484), for networks whose DNS blocks or breaks sites.
//!
//! Names are looked up with a binary DNS query sent over HTTPS to one of a few
//! well-known public resolvers. The resolver's own host name is pinned to its
//! published IP addresses, so the lookup never touches the network's DNS. If
//! the resolver can't be reached, the system resolver is used instead, so a
//! bad network never leaves the app with no DNS at all.

use reqwest::dns::{Addrs, Name, Resolve, Resolving};
use std::collections::HashMap;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// Public DoH resolvers the user can pick. The id is what settings store.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DohProvider {
    Cloudflare,
    Google,
    AdGuard,
    Quad9,
}

impl DohProvider {
    pub fn from_id(id: &str) -> Option<Self> {
        match id {
            "cloudflare" => Some(Self::Cloudflare),
            "google" => Some(Self::Google),
            "adguard" => Some(Self::AdGuard),
            "quad9" => Some(Self::Quad9),
            _ => None,
        }
    }

    fn host(self) -> &'static str {
        match self {
            Self::Cloudflare => "cloudflare-dns.com",
            Self::Google => "dns.google",
            // The unfiltered service: no ad blocking, answers as the site intends.
            Self::AdGuard => "unfiltered.adguard-dns.com",
            Self::Quad9 => "dns.quad9.net",
        }
    }

    fn bootstrap(self) -> &'static [[u8; 4]] {
        match self {
            Self::Cloudflare => &[[1, 1, 1, 1], [1, 0, 0, 1]],
            Self::Google => &[[8, 8, 8, 8], [8, 8, 4, 4]],
            Self::AdGuard => &[[94, 140, 14, 140], [94, 140, 14, 141]],
            Self::Quad9 => &[[9, 9, 9, 9], [149, 112, 112, 112]],
        }
    }
}

/// Answers are reused this long at most, whatever their TTL says.
const MAX_TTL: Duration = Duration::from_secs(30 * 60);
const MIN_TTL: Duration = Duration::from_secs(60);

/// A reqwest resolver. Cheap to clone; clones share the answer cache.
#[derive(Clone)]
pub struct DohResolver(Arc<Inner>);

struct Inner {
    provider: DohProvider,
    client: reqwest::Client,
    cache: Mutex<HashMap<String, (Instant, Vec<IpAddr>)>>,
}

impl DohResolver {
    pub fn new(provider: DohProvider, tls: rustls::ClientConfig) -> Result<Self, reqwest::Error> {
        let addrs: Vec<SocketAddr> =
            provider.bootstrap().iter().map(|ip| SocketAddr::new(IpAddr::V4(Ipv4Addr::from(*ip)), 443)).collect();
        let client = reqwest::Client::builder()
            .tls_backend_preconfigured(tls)
            .resolve_to_addrs(provider.host(), &addrs)
            .connect_timeout(Duration::from_secs(5))
            .timeout(Duration::from_secs(10))
            .build()?;
        Ok(Self(Arc::new(Inner { provider, client, cache: Mutex::new(HashMap::new()) })))
    }

    /// Addresses for `host`, from the DoH server, or from the system if it fails.
    async fn addresses(&self, host: &str) -> std::io::Result<Vec<IpAddr>> {
        match self.lookup(host).await {
            Ok(ips) => Ok(ips),
            Err(e) => {
                log::warn!("DNS over HTTPS failed for {host}: {e}; using the system resolver");
                Ok(tokio::net::lookup_host((host, 0)).await?.map(|a| a.ip()).collect())
            }
        }
    }

    async fn lookup(&self, host: &str) -> Result<Vec<IpAddr>, String> {
        if let Ok(ip) = host.trim_matches(['[', ']']).parse::<IpAddr>() {
            return Ok(vec![ip]);
        }
        if let Some((until, ips)) = self.0.cache.lock().unwrap_or_else(|e| e.into_inner()).get(host)
            && *until > Instant::now()
        {
            return Ok(ips.clone());
        }
        let (v4, v6) = tokio::join!(self.query(host, TYPE_A), self.query(host, TYPE_AAAA));
        let mut ips = Vec::new();
        let mut ttl = MAX_TTL;
        let mut error = None;
        for answer in [v4, v6] {
            match answer {
                Ok((found, t)) => {
                    if !found.is_empty() {
                        ttl = ttl.min(t);
                    }
                    ips.extend(found);
                }
                Err(e) => error = Some(e),
            }
        }
        if ips.is_empty() {
            return Err(error.unwrap_or_else(|| format!("{host} has no address")));
        }
        // IPv4 first: many mobile networks have broken IPv6.
        ips.sort_by_key(|ip| ip.is_ipv6());
        let until = Instant::now() + ttl.max(MIN_TTL);
        self.0.cache.lock().unwrap_or_else(|e| e.into_inner()).insert(host.to_owned(), (until, ips.clone()));
        Ok(ips)
    }

    async fn query(&self, host: &str, qtype: u16) -> Result<(Vec<IpAddr>, Duration), String> {
        let url = format!("https://{}/dns-query", self.0.provider.host());
        let res = self
            .0
            .client
            .post(url)
            .header("content-type", "application/dns-message")
            .header("accept", "application/dns-message")
            .body(encode_query(host, qtype)?)
            .send()
            .await
            .map_err(|e| e.to_string())?;
        if !res.status().is_success() {
            return Err(format!("DNS server answered {}", res.status()));
        }
        let bytes = res.bytes().await.map_err(|e| e.to_string())?;
        parse_answer(&bytes, qtype)
    }
}

impl Resolve for DohResolver {
    fn resolve(&self, name: Name) -> Resolving {
        let this = self.clone();
        let host = name.as_str().to_owned();
        Box::pin(async move {
            let ips = this.addresses(&host).await?;
            let addrs: Addrs = Box::new(ips.into_iter().map(|ip| SocketAddr::new(ip, 0)));
            Ok(addrs)
        })
    }
}

// ------------------------------------------------------------------ DNS wire format

const TYPE_A: u16 = 1;
const TYPE_AAAA: u16 = 28;
const CLASS_IN: u16 = 1;

/// A recursive query for one name. The id is 0, as RFC 8484 recommends for caching.
fn encode_query(host: &str, qtype: u16) -> Result<Vec<u8>, String> {
    let mut out = vec![0, 0, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0];
    for label in host.trim_end_matches('.').split('.') {
        if label.is_empty() || label.len() > 63 {
            return Err(format!("bad host name {host}"));
        }
        out.push(label.len() as u8);
        out.extend_from_slice(label.as_bytes());
    }
    out.push(0);
    out.extend_from_slice(&qtype.to_be_bytes());
    out.extend_from_slice(&CLASS_IN.to_be_bytes());
    Ok(out)
}

/// The addresses of type `qtype` in a response, and the smallest TTL among them.
/// CNAME records are skipped: the server already follows them and includes the
/// final addresses in the same answer section.
fn parse_answer(msg: &[u8], qtype: u16) -> Result<(Vec<IpAddr>, Duration), String> {
    let bad = || "malformed DNS answer".to_owned();
    let u16_at = |i: usize| msg.get(i..i + 2).map(|b| u16::from_be_bytes([b[0], b[1]])).ok_or_else(bad);
    let rcode = msg.get(3).ok_or_else(bad)? & 0x0f;
    match rcode {
        0 => {}
        3 => return Ok((Vec::new(), MAX_TTL)), // no such name
        code => return Err(format!("DNS error code {code}")),
    }
    let questions = u16_at(4)?;
    let answers = u16_at(6)?;
    let mut i = 12;
    for _ in 0..questions {
        i = skip_name(msg, i).ok_or_else(bad)? + 4;
    }
    let mut ips = Vec::new();
    let mut ttl = MAX_TTL;
    for _ in 0..answers {
        i = skip_name(msg, i).ok_or_else(bad)?;
        let rtype = u16_at(i)?;
        let rttl = msg.get(i + 4..i + 8).map(|b| u32::from_be_bytes([b[0], b[1], b[2], b[3]])).ok_or_else(bad)?;
        let len = u16_at(i + 8)? as usize;
        let data = msg.get(i + 10..i + 10 + len).ok_or_else(bad)?;
        i += 10 + len;
        let ip = match (rtype, data.len()) {
            (TYPE_A, 4) if qtype == TYPE_A => IpAddr::V4(Ipv4Addr::new(data[0], data[1], data[2], data[3])),
            (TYPE_AAAA, 16) if qtype == TYPE_AAAA => {
                IpAddr::V6(Ipv6Addr::from(<[u8; 16]>::try_from(data).map_err(|_| bad())?))
            }
            _ => continue,
        };
        ips.push(ip);
        ttl = ttl.min(Duration::from_secs(rttl.into()));
    }
    Ok((ips, ttl))
}

/// The index just past the (possibly compressed) name that starts at `i`.
fn skip_name(msg: &[u8], mut i: usize) -> Option<usize> {
    loop {
        let len = *msg.get(i)?;
        match len {
            0 => return Some(i + 1),
            l if l & 0xc0 == 0xc0 => return Some(i + 2),
            l => i += 1 + l as usize,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn encodes_a_query() {
        let q = encode_query("example.com", TYPE_A).unwrap();
        assert_eq!(&q[..12], &[0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0]);
        assert_eq!(&q[12..], b"\x07example\x03com\x00\x00\x01\x00\x01");
        assert!(encode_query("a..b", TYPE_A).is_err());
    }

    #[test]
    fn parses_an_answer_with_cname_and_compression() {
        let mut msg = vec![0, 0, 0x81, 0x80, 0, 1, 0, 2, 0, 0, 0, 0];
        msg.extend_from_slice(b"\x03www\x07example\x03com\x00\x00\x01\x00\x01");
        // www.example.com CNAME example.com (pointer to offset 16)
        msg.extend_from_slice(&[0xc0, 12, 0, 5, 0, 1, 0, 0, 0x0e, 0x10, 0, 2, 0xc0, 16]);
        // example.com A 93.184.216.34, TTL 300
        msg.extend_from_slice(&[0xc0, 16, 0, 1, 0, 1, 0, 0, 0x01, 0x2c, 0, 4, 93, 184, 216, 34]);
        let (ips, ttl) = parse_answer(&msg, TYPE_A).unwrap();
        assert_eq!(ips, vec![IpAddr::V4(Ipv4Addr::new(93, 184, 216, 34))]);
        assert_eq!(ttl, Duration::from_secs(300));
    }

    #[test]
    fn no_such_name_is_empty_and_server_failure_is_an_error() {
        let nx = [0, 0, 0x81, 0x83, 0, 0, 0, 0, 0, 0, 0, 0];
        assert!(parse_answer(&nx, TYPE_A).unwrap().0.is_empty());
        let fail = [0, 0, 0x81, 0x82, 0, 0, 0, 0, 0, 0, 0, 0];
        assert!(parse_answer(&fail, TYPE_A).is_err());
        assert!(parse_answer(&[0, 0, 0x81], TYPE_A).is_err());
    }

    #[test]
    fn providers_round_trip() {
        for id in ["cloudflare", "google", "adguard", "quad9"] {
            assert!(DohProvider::from_id(id).is_some());
        }
        assert!(DohProvider::from_id("").is_none());
    }
}
