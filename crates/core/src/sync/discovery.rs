//! Finding the other device on a shared network.
//!
//! A device looking for another sends a small packet to everyone on the network, and
//! straight to the addresses it is likely at: hotspots and some routers drop packets for
//! everyone. Only a device with the same key can tell it is meant, and it answers with
//! the port it takes connections on.

use super::{Header, Key, Network, Purpose, random};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use std::time::Duration;
use tokio::net::UdpSocket;
use tokio::time::Instant;

/// Tried in order, in case another copy of the app (a debug build) has the first.
pub const PORTS: [u16; 4] = [47_653, 47_654, 47_655, 47_656];

/// Packets get lost, so each one is sent a few times.
const SENDS: u32 = 3;
const SEND_EVERY: Duration = Duration::from_millis(500);

/// Who to look for.
pub struct Wanted<'a> {
    pub purpose: Purpose,
    pub key: &'a Key,
    /// This device's name in the packets, and the other one's.
    pub from: &'a str,
    pub to: &'a str,
    /// Addresses it may be at.
    pub likely: &'a [Ipv4Addr],
}

/// Listens for devices looking for this one.
pub async fn listen() -> std::io::Result<UdpSocket> {
    let mut last = None;
    for port in PORTS {
        match UdpSocket::bind((Ipv4Addr::UNSPECIFIED, port)).await {
            Ok(socket) => return Ok(socket),
            Err(e) => last = Some(e),
        }
    }
    Err(last.unwrap_or_else(|| std::io::ErrorKind::AddrInUse.into()))
}

/// Answers a device at `to`, through the network it is on.
pub async fn answer(network: &Network, to: SocketAddr, header: &Header) -> std::io::Result<()> {
    open(network)?.send_to(&header.to_bytes(), to).await?;
    Ok(())
}

/// Looks for the other device on every network. `None` when it doesn't answer.
pub async fn find(networks: &[Network], wanted: &Wanted<'_>) -> Option<(SocketAddrV4, Network)> {
    let mut searches = tokio::task::JoinSet::new();
    let expected = match wanted.purpose {
        Purpose::FindPairing => Purpose::PairingHere,
        _ => Purpose::PeerHere,
    };
    for network in networks {
        let Ok(socket) = open(network) else { continue };
        let probe = Header::new(wanted.purpose, random(), wanted.key, wanted.from, 0);
        let mut targets: Vec<Ipv4Addr> = vec![network.broadcast];
        targets.extend(network.gateway);
        targets.extend(wanted.likely.iter().filter(|ip| network.contains(**ip)));
        targets.sort();
        targets.dedup();
        let (network, key, to) = (network.clone(), *wanted.key, wanted.to.to_owned());
        searches.spawn(async move {
            let bytes = probe.to_bytes();
            let mut buf = [0; 128];
            for _ in 0..SENDS {
                for ip in &targets {
                    for port in PORTS {
                        // Some networks refuse some targets; the others may still work.
                        let _ = socket.send_to(&bytes, (*ip, port)).await;
                    }
                }
                let until = Instant::now() + SEND_EVERY;
                while let Ok(received) = tokio::time::timeout_at(until, socket.recv_from(&mut buf)).await {
                    let Ok((n, SocketAddr::V4(from))) = received else {
                        // A target refused an earlier packet. The pause keeps a dead network from spinning here.
                        tokio::time::sleep(Duration::from_millis(5)).await;
                        continue;
                    };
                    let Some(answer) = Header::parse(&buf[..n]) else { continue };
                    if answer.purpose == expected && answer.nonce == probe.nonce && answer.is_from(&key, &to) {
                        return Some((SocketAddrV4::new(*from.ip(), answer.port), network));
                    }
                }
            }
            None
        });
    }
    while let Some(found) = searches.join_next().await {
        if let Ok(Some(found)) = found {
            return Some(found);
        }
    }
    None
}

fn open(network: &Network) -> std::io::Result<UdpSocket> {
    let socket = std::net::UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0))?;
    network.bind(&socket)?;
    socket.set_broadcast(true)?;
    socket.set_nonblocking(true)?;
    UdpSocket::from_std(socket)
}
