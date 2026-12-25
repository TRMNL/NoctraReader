//! An encrypted connection between two devices that share a key.
//!
//! Noise `NNpsk0`: only someone with the key can finish the handshake, and each
//! connection gets fresh keys, so a recording can't be read later even if the shared key
//! leaks.

use super::{HEADER, Header, Key, Network, Purpose, random};
use crate::error::{CoreError, Result};
use serde::{Serialize, de::DeserializeOwned};
use snow::{Builder, HandshakeState, TransportState};
use std::future::Future;
use std::net::SocketAddrV4;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpSocket, TcpStream};

const PATTERN: &str = "Noise_NNpsk0_25519_ChaChaPoly_SHA256";
const CONNECT_TIMEOUT: Duration = Duration::from_secs(4);
const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(8);
/// The other device may be saving a big library before it answers.
const MESSAGE_TIMEOUT: Duration = Duration::from_secs(90);
/// The largest message Noise allows, and what fits in it next to its 16-byte seal.
const FRAME: usize = 65_535;
const CHUNK: usize = FRAME - 16;
/// Far more than a batch of series needs.
const MAX_MESSAGE: usize = 128 * 1024 * 1024;

pub struct Channel {
    stream: TcpStream,
    noise: TransportState,
}

fn broken(e: impl std::fmt::Display) -> CoreError {
    CoreError::Network { reason: format!("the connection to the other device failed: {e}") }
}

async fn within<T>(limit: Duration, f: impl Future<Output = Result<T>>) -> Result<T> {
    tokio::time::timeout(limit, f).await.map_err(|_| broken("it took too long"))?
}

fn builder<'a>(key: &'a Key, prologue: &'a [u8]) -> Result<Builder<'a>> {
    let pattern = PATTERN.parse().map_err(broken)?;
    Builder::new(pattern).psk(0, key).and_then(|b| b.prologue(prologue)).map_err(broken)
}

/// Reads the header a connection starts with, before knowing which key it uses.
pub async fn read_header(stream: &mut TcpStream) -> Result<Header> {
    within(HANDSHAKE_TIMEOUT, async {
        let mut bytes = [0; HEADER];
        stream.read_exact(&mut bytes).await.map_err(broken)?;
        Header::parse(&bytes).ok_or_else(|| broken("it isn't Noctra"))
    })
    .await
}

impl Channel {
    /// Connects to `to` through `network`, as the device `sender`.
    pub async fn connect(
        to: SocketAddrV4,
        network: Option<&Network>,
        purpose: Purpose,
        key: &Key,
        sender: &str,
    ) -> Result<Self> {
        let socket = TcpSocket::new_v4()?;
        if let Some(network) = network {
            network.bind(&socket)?;
        }
        let mut stream = within(CONNECT_TIMEOUT, async { socket.connect(to.into()).await.map_err(broken) }).await?;
        let _ = stream.set_nodelay(true);
        within(HANDSHAKE_TIMEOUT, async {
            let header = Header::new(purpose, random(), key, sender, 0).to_bytes();
            stream.write_all(&header).await.map_err(broken)?;
            let mut noise = builder(key, &header)?.build_initiator().map_err(broken)?;
            write_handshake(&mut stream, &mut noise).await?;
            read_handshake(&mut stream, &mut noise).await?;
            Ok(Self { stream, noise: noise.into_transport_mode().map_err(broken)? })
        })
        .await
    }

    /// Answers a connection that started with `header`, which was sent with `key`.
    pub async fn accept(mut stream: TcpStream, header: &Header, key: &Key) -> Result<Self> {
        let _ = stream.set_nodelay(true);
        within(HANDSHAKE_TIMEOUT, async {
            let prologue = header.to_bytes();
            let mut noise = builder(key, &prologue)?.build_responder().map_err(broken)?;
            read_handshake(&mut stream, &mut noise).await?;
            write_handshake(&mut stream, &mut noise).await?;
            Ok(Self { stream, noise: noise.into_transport_mode().map_err(broken)? })
        })
        .await
    }

    pub async fn send(&mut self, message: &impl Serialize) -> Result<()> {
        let json = serde_json::to_vec(message)?;
        let len = u32::try_from(json.len()).ok().filter(|n| *n as usize <= MAX_MESSAGE);
        let len = len.ok_or_else(|| broken("too much to send at once"))?;
        within(MESSAGE_TIMEOUT, async {
            self.write_frame(&len.to_be_bytes()).await?;
            for chunk in json.chunks(CHUNK) {
                self.write_frame(chunk).await?;
            }
            self.stream.flush().await.map_err(broken)
        })
        .await
    }

    pub async fn receive<T: DeserializeOwned>(&mut self) -> Result<T> {
        within(MESSAGE_TIMEOUT, async {
            let len: [u8; 4] = self.read_frame().await?.try_into().map_err(|_| broken("unexpected data"))?;
            let len = u32::from_be_bytes(len) as usize;
            if len > MAX_MESSAGE {
                return Err(broken("too much data at once"));
            }
            let mut json = Vec::new();
            while json.len() < len {
                let chunk = self.read_frame().await?;
                if chunk.is_empty() {
                    return Err(broken("unexpected data"));
                }
                json.extend(chunk);
            }
            serde_json::from_slice(&json).map_err(broken)
        })
        .await
    }

    async fn write_frame(&mut self, plain: &[u8]) -> Result<()> {
        let mut sealed = vec![0; plain.len() + 16];
        let n = self.noise.write_message(plain, &mut sealed).map_err(broken)?;
        write_packet(&mut self.stream, &sealed[..n]).await
    }

    async fn read_frame(&mut self) -> Result<Vec<u8>> {
        let sealed = read_packet(&mut self.stream).await?;
        let mut plain = vec![0; sealed.len()];
        let n = self.noise.read_message(&sealed, &mut plain).map_err(broken)?;
        plain.truncate(n);
        Ok(plain)
    }
}

async fn write_handshake(stream: &mut TcpStream, noise: &mut HandshakeState) -> Result<()> {
    let mut out = [0; 256];
    let n = noise.write_message(&[], &mut out).map_err(broken)?;
    write_packet(stream, &out[..n]).await
}

async fn read_handshake(stream: &mut TcpStream, noise: &mut HandshakeState) -> Result<()> {
    let message = read_packet(stream).await?;
    noise.read_message(&message, &mut [0; 256]).map_err(broken)?;
    Ok(())
}

async fn write_packet(stream: &mut TcpStream, bytes: &[u8]) -> Result<()> {
    let mut packet = Vec::with_capacity(bytes.len() + 2);
    packet.extend_from_slice(&(bytes.len() as u16).to_be_bytes());
    packet.extend_from_slice(bytes);
    stream.write_all(&packet).await.map_err(broken)
}

async fn read_packet(stream: &mut TcpStream) -> Result<Vec<u8>> {
    let len = stream.read_u16().await.map_err(broken)?;
    let mut bytes = vec![0; usize::from(len)];
    stream.read_exact(&mut bytes).await.map_err(broken)?;
    Ok(bytes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{Ipv4Addr, SocketAddr};
    use tokio::net::TcpListener;

    /// Connects with `key` to a device that expects `expected`.
    async fn connect(key: Key, expected: Key) -> (Result<Channel>, Result<Channel>) {
        let listener = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).await.unwrap();
        let SocketAddr::V4(to) = listener.local_addr().unwrap() else { unreachable!() };
        tokio::join!(Channel::connect(to, None, Purpose::Sync, &key, "a"), async {
            let (mut stream, _) = listener.accept().await.unwrap();
            let header = read_header(&mut stream).await?;
            Channel::accept(stream, &header, &expected).await
        })
    }

    #[tokio::test]
    async fn messages_of_any_size_arrive() {
        let key = random();
        let (a, b) = connect(key, key).await;
        let (mut a, mut b) = (a.unwrap(), b.unwrap());
        let big = "x".repeat(CHUNK * 3 + 5);
        let (sent, got) = tokio::join!(a.send(&big), b.receive::<String>());
        sent.unwrap();
        assert_eq!(got.unwrap(), big);
        b.send(&"").await.unwrap();
        assert_eq!(a.receive::<String>().await.unwrap(), "");
    }

    #[tokio::test]
    async fn another_key_gets_nowhere() {
        let (a, b) = connect(random(), random()).await;
        assert!(a.is_err() && b.is_err());
    }
}
