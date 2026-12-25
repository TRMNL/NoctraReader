//! How two devices talk to each other for device sync, directly over a shared Wi-Fi or
//! hotspot. What they say is in `services/device_sync.rs`; this is how they
//!
//! - find each other: [`discovery`], small UDP packets only a paired device can recognise;
//! - talk in private: [`channel`], TCP encrypted with the Noise protocol.
//!
//! Both are built on a 32-byte key the two devices share: from the pairing code while
//! pairing, and one made for the pair after that. Someone else on the network sees that
//! a device uses Noctra, but not whose it is, what it is paired with or what is sent.

pub mod channel;
pub mod discovery;

use sha2::{Digest, Sha256};
use std::net::Ipv4Addr;

/// A key shared by two devices.
pub type Key = [u8; 32];

/// A Wi-Fi or hotspot this device is on.
#[derive(Debug, Clone, uniffi::Record)]
pub struct SyncNetwork {
    /// This device's IPv4 address there.
    pub address: String,
    pub prefix_length: u8,
    pub broadcast: String,
    /// The router: the other device, when that one shares its hotspot.
    pub gateway: Option<String>,
    /// Android's handle for the network, or 0. Traffic has to be tied to it when mobile
    /// data is on as well, or Android sends it there.
    pub handle: i64,
}

/// [`SyncNetwork`] with its addresses parsed.
#[derive(Debug, Clone)]
pub struct Network {
    pub address: Ipv4Addr,
    prefix: u8,
    pub broadcast: Ipv4Addr,
    pub gateway: Option<Ipv4Addr>,
    handle: i64,
}

impl Network {
    pub fn parse(n: &SyncNetwork) -> Option<Self> {
        Some(Self {
            address: n.address.parse().ok()?,
            prefix: n.prefix_length.min(32),
            broadcast: n.broadcast.parse().ok()?,
            gateway: n.gateway.as_deref().and_then(|g| g.parse().ok()),
            handle: n.handle,
        })
    }

    pub fn contains(&self, ip: Ipv4Addr) -> bool {
        let mask = u32::MAX.checked_shl(32 - u32::from(self.prefix)).unwrap_or(0);
        u32::from(ip) & mask == u32::from(self.address) & mask
    }

    /// Ties a socket to this network.
    #[cfg(target_os = "android")]
    fn bind(&self, socket: &impl std::os::fd::AsRawFd) -> std::io::Result<()> {
        #[link(name = "android")]
        unsafe extern "C" {
            fn android_setsocknetwork(network: u64, fd: std::ffi::c_int) -> std::ffi::c_int;
        }
        if self.handle == 0 {
            return Ok(());
        }
        // SAFETY: the descriptor is open for as long as `socket` is borrowed.
        match unsafe { android_setsocknetwork(self.handle as u64, socket.as_raw_fd()) } {
            0 => Ok(()),
            _ => Err(std::io::Error::last_os_error()),
        }
    }

    #[cfg(not(target_os = "android"))]
    fn bind<S>(&self, _socket: &S) -> std::io::Result<()> {
        debug_assert_eq!(self.handle, 0, "network handles only exist on Android");
        Ok(())
    }
}

/// What a packet or connection is for. Part of its [`tag`], so one can't pass for another.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum Purpose {
    FindPeer = 1,
    PeerHere = 2,
    FindPairing = 3,
    PairingHere = 4,
    Sync = 5,
    Pair = 6,
}

impl Purpose {
    fn from_byte(b: u8) -> Option<Self> {
        use Purpose::*;
        [FindPeer, PeerHere, FindPairing, PairingHere, Sync, Pair].into_iter().find(|p| *p as u8 == b)
    }
}

const MAGIC: &[u8; 4] = b"NCTR";
/// Raise it when an older app could not make sense of the messages any more.
const VERSION: u8 = 1;
const NONCE: usize = 16;
const TAG: usize = 16;
/// Magic, version, purpose, nonce, tag, port.
const HEADER: usize = 4 + 1 + 1 + NONCE + TAG + 2;

/// Opens every packet and connection: says what it is for and proves the sender knows
/// the key, without giving away which key or who is sending.
#[derive(Debug, Clone)]
pub struct Header {
    pub purpose: Purpose,
    pub nonce: [u8; NONCE],
    tag: [u8; TAG],
    /// Where the sender listens for connections, in answers; 0 otherwise.
    pub port: u16,
}

impl Header {
    /// `sender` is the device's id. It keeps a device from answering itself.
    pub fn new(purpose: Purpose, nonce: [u8; NONCE], key: &Key, sender: &str, port: u16) -> Self {
        Self { purpose, nonce, tag: tag(purpose, &nonce, key, sender, port), port }
    }

    pub fn is_from(&self, key: &Key, sender: &str) -> bool {
        let expected = tag(self.purpose, &self.nonce, key, sender, self.port);
        self.tag.iter().zip(expected).fold(0, |diff, (a, b)| diff | (a ^ b)) == 0
    }

    pub fn to_bytes(&self) -> [u8; HEADER] {
        let mut out = Vec::with_capacity(HEADER);
        out.extend_from_slice(MAGIC);
        out.extend([VERSION, self.purpose as u8]);
        out.extend_from_slice(&self.nonce);
        out.extend_from_slice(&self.tag);
        out.extend_from_slice(&self.port.to_be_bytes());
        out.try_into().expect("the parts add up to HEADER")
    }

    pub fn parse(bytes: &[u8]) -> Option<Self> {
        let bytes: &[u8; HEADER] = bytes.try_into().ok()?;
        if &bytes[..4] != MAGIC || bytes[4] != VERSION {
            return None;
        }
        Some(Self {
            purpose: Purpose::from_byte(bytes[5])?,
            nonce: bytes[6..6 + NONCE].try_into().ok()?,
            tag: bytes[6 + NONCE..6 + NONCE + TAG].try_into().ok()?,
            port: u16::from_be_bytes(bytes[HEADER - 2..].try_into().ok()?),
        })
    }
}

/// A keyed hash of fixed-length parts, `sender` last, cut to half its length.
fn tag(purpose: Purpose, nonce: &[u8; NONCE], key: &Key, sender: &str, port: u16) -> [u8; TAG] {
    let mut hash = Sha256::new();
    hash.update(b"noctra sync tag");
    hash.update(key);
    hash.update([VERSION, purpose as u8]);
    hash.update(nonce);
    hash.update(port.to_be_bytes());
    hash.update(sender.as_bytes());
    let mut out = [0; TAG];
    out.copy_from_slice(&hash.finalize()[..TAG]);
    out
}

pub fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).expect("the system has randomness");
    bytes
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn headers_prove_the_key_and_the_sender() {
        let (key, other) = (random(), random());
        let header = Header::new(Purpose::PeerHere, random(), &key, "a", 4000);
        let bytes = header.to_bytes();
        let read = Header::parse(&bytes).unwrap();
        assert!(read.is_from(&key, "a") && read.port == 4000);
        assert!(!read.is_from(&other, "a") && !read.is_from(&key, "b"));
        // Neither the port nor the purpose can be changed on the way.
        for i in [5, HEADER - 1] {
            let mut changed = bytes;
            changed[i] ^= 1;
            assert!(Header::parse(&changed).is_none_or(|h| !h.is_from(&key, "a")));
        }
        assert!(Header::parse(&bytes[1..]).is_none());
    }

    #[test]
    fn networks_know_their_addresses() {
        let network = |prefix_length| {
            Network::parse(&SyncNetwork {
                address: "192.168.43.7".into(),
                prefix_length,
                broadcast: "192.168.43.255".into(),
                gateway: None,
                handle: 0,
            })
            .unwrap()
        };
        assert!(network(24).contains("192.168.43.200".parse().unwrap()));
        assert!(!network(24).contains("192.168.44.1".parse().unwrap()));
        assert!(network(0).contains("8.8.8.8".parse().unwrap()));
    }
}
