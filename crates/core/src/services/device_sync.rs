//! Device sync: keeps the library and reading progress the same on paired devices, over
//! a Wi-Fi or hotspot they share. Nothing goes through a server.
//!
//! **Pairing.** One device makes a code and shows it (as text and as a QR code). The
//! other one uses it to connect, gets a key made for just the two of them, and the code
//! stops working.
//!
//! **Syncing.** The device that looks for the other one connects, and sends a digest of
//! each series. The other device asks for the series that differ, merges them, and sends
//! back the ones that still differ. How two versions merge is in `db/sync.rs`.
//!
//! Logins, cookies, tracker accounts and settings are never sent.

use super::App;
use crate::db::{Merged, REMOVED, SyncSeries, now, now_ms};
use crate::error::{CoreError, Result};
use crate::model::{PairingCode, SyncReport, SyncResult, SyncStatus, SyncedDevice};
use crate::sync::channel::{Channel, read_header};
use crate::sync::discovery::{self, Wanted};
use crate::sync::{Header, Key, Network, Purpose, SyncNetwork, random};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, SocketAddrV4};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};
use tokio::net::{TcpListener, TcpStream, UdpSocket};
use tokio::sync::Semaphore;

const FILE: &str = "device_sync.json";
const CODE_VALID: Duration = Duration::from_secs(10 * 60);
/// No letters that look like digits. 16 of these are 80 bits: too many to guess.
const CODE_ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const CODE_CHARS: usize = 16;
const QR_PREFIX: &str = "noctra-sync:1:";
/// Names a device by its part in pairing, before the two know each other.
const HOST: &str = "host";
const GUEST: &str = "guest";
const SERIES_PER_BATCH: usize = 20;
/// Connections handled at once.
const MAX_CONNECTIONS: usize = 4;

type Index = BTreeMap<String, (String, String, String)>;

/// The app's side of device sync. Called from background threads only.
#[uniffi::export(with_foreign)]
pub trait SyncHost: Send + Sync {
    /// The Wi-Fi networks and hotspots this device is on right now.
    fn networks(&self) -> Vec<SyncNetwork>;
    /// A sync finished, started by either device.
    fn on_synced(&self, report: SyncReport);
    /// A device used this one's pairing code.
    fn on_paired(&self, device_name: String);
}

#[derive(Default)]
pub struct DeviceSync {
    state: Mutex<State>,
    /// One sync at a time from this side.
    busy: tokio::sync::Mutex<()>,
    /// The index and the change counter it was made at.
    index: Mutex<Option<(u64, Arc<Index>)>>,
}

#[derive(Default)]
struct State {
    file: PathBuf,
    saved: Saved,
    host: Option<Arc<dyn SyncHost>>,
    server: Option<Server>,
    offer: Option<Offer>,
    /// The app is on screen.
    active: bool,
}

#[derive(Clone, Default, Serialize, Deserialize)]
#[serde(default)]
struct Saved {
    enabled: bool,
    id: String,
    name: String,
    peers: Vec<Peer>,
}

#[derive(Clone, Serialize, Deserialize)]
struct Peer {
    id: String,
    name: String,
    key: Key,
    #[serde(default)]
    last_sync: Option<i64>,
    #[serde(default)]
    last_address: Option<Ipv4Addr>,
    /// Plugin lists and source names it has, for installing what is missing here.
    #[serde(default)]
    repos: Vec<String>,
    #[serde(default)]
    sources: BTreeMap<String, String>,
}

struct Offer {
    key: Key,
    until: Instant,
}

/// Stops listening when dropped.
struct Server {
    port: u16,
    tasks: Vec<tokio::task::JoinHandle<()>>,
}

impl Drop for Server {
    fn drop(&mut self) {
        self.tasks.iter().for_each(|t| t.abort());
    }
}

#[derive(Serialize, Deserialize)]
struct PairHello {
    id: String,
    name: String,
}

#[derive(Serialize, Deserialize)]
struct PairWelcome {
    id: String,
    name: String,
    key: Key,
}

#[derive(Serialize, Deserialize)]
struct Hello {
    about: About,
    /// This device's clock, in milliseconds.
    now: i64,
    /// Series id → digest.
    index: BTreeMap<String, String>,
}

#[derive(Serialize, Deserialize)]
struct HelloBack {
    about: About,
    /// Add this to the connecting device's times to get the answering one's.
    clock_offset: i64,
    first: bool,
    /// Ids of the series to send.
    want: Vec<String>,
}

/// What both sides tell each other first.
#[derive(Serialize, Deserialize)]
struct About {
    name: String,
    /// The two never finished a sync before, as far as this side knows.
    first: bool,
    repos: Vec<String>,
    sources: BTreeMap<String, String>,
}

#[derive(Serialize, Deserialize)]
struct Batch {
    series: Vec<SyncSeries>,
    last: bool,
}

#[derive(Serialize, Deserialize)]
struct Done {}

fn no_network() -> CoreError {
    CoreError::invalid("Connect both devices to the same Wi-Fi, or turn on one's hotspot and join it with the other.")
}

fn clean_name(name: &str) -> String {
    let name: String = name.chars().filter(|c| !c.is_control()).take(40).collect();
    let name = name.trim();
    if name.is_empty() { "Other device".into() } else { name.into() }
}

fn new_code() -> String {
    random::<CODE_CHARS>().iter().map(|b| char::from(CODE_ALPHABET[usize::from(b % 32)])).collect()
}

/// The code as it was made, whatever way it was typed.
fn normalize_code(typed: &str) -> Option<String> {
    let code: String = typed
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .map(|c| match c.to_ascii_uppercase() {
            'O' => '0',
            'I' | 'L' => '1',
            c => c,
        })
        .collect();
    (code.len() == CODE_CHARS && code.bytes().all(|b| CODE_ALPHABET.contains(&b))).then_some(code)
}

fn code_key(code: &str) -> Key {
    let mut hash = Sha256::new();
    hash.update(b"noctra pairing code");
    hash.update(code.as_bytes());
    hash.finalize().into()
}

/// The code, and the addresses to try first, which only the QR code has.
fn parse_code(text: &str) -> Option<(String, Vec<SocketAddrV4>)> {
    let Some(qr) = text.trim().strip_prefix(QR_PREFIX) else { return Some((normalize_code(text)?, Vec::new())) };
    let mut parts = qr.split(':');
    let code = normalize_code(parts.next()?)?;
    let port: u16 = parts.next()?.parse().ok()?;
    let ips = parts.next().unwrap_or_default().split(',');
    Some((code, ips.filter_map(|ip| Some(SocketAddrV4::new(ip.parse().ok()?, port))).collect()))
}

/// The difference between two clocks in whole minutes, so that a few seconds of lag never
/// make times drift from sync to sync.
fn clock_offset(ours: i64, theirs: i64) -> i64 {
    ((ours - theirs) as f64 / 60_000.0).round() as i64 * 60_000
}

impl DeviceSync {
    fn state(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|p| p.into_inner())
    }

    fn networks(&self) -> Vec<Network> {
        // Not while holding the lock: this calls into the app.
        let host = self.state().host.clone();
        host.map(|h| h.networks()).unwrap_or_default().iter().filter_map(Network::parse).collect()
    }
}

impl State {
    fn save(&self) -> Result<()> {
        let part = self.file.with_extension("part");
        std::fs::write(&part, serde_json::to_vec(&self.saved)?)?;
        std::fs::rename(part, &self.file)?;
        Ok(())
    }

    fn peer(&mut self, id: &str) -> Option<&mut Peer> {
        self.saved.peers.iter_mut().find(|p| p.id == id)
    }

    fn add_peer(&mut self, id: String, name: &str, key: Key) -> Result<()> {
        self.saved.peers.retain(|p| p.id != id);
        self.saved.peers.push(Peer {
            id,
            name: clean_name(name),
            key,
            last_sync: None,
            last_address: None,
            repos: Vec::new(),
            sources: BTreeMap::new(),
        });
        self.saved.enabled = true;
        self.save()
    }

    fn offer(&self) -> Option<Key> {
        self.offer.as_ref().filter(|o| o.until > Instant::now()).map(|o| o.key)
    }

    fn should_listen(&self) -> bool {
        self.offer.is_some() || (self.active && self.saved.enabled && !self.saved.peers.is_empty())
    }
}

impl App {
    pub fn sync_open(&self, dir: &Path, device_name: &str, host: Arc<dyn SyncHost>) -> Result<()> {
        std::fs::create_dir_all(dir)?;
        let mut state = self.device_sync.state();
        state.file = dir.join(FILE);
        state.saved = match std::fs::read(&state.file) {
            Ok(bytes) => serde_json::from_slice(&bytes).unwrap_or_else(|e| {
                log::warn!("device sync starts over: {e}");
                Saved::default()
            }),
            Err(_) => Saved::default(),
        };
        state.host = Some(host);
        state.saved.name = clean_name(device_name);
        if state.saved.id.is_empty() {
            state.saved.id = random::<16>().iter().map(|b| format!("{b:02x}")).collect();
            state.save()?;
        }
        Ok(())
    }

    pub fn sync_status(&self) -> Result<SyncStatus> {
        let missing = self.db.missing_source_ids()?;
        let state = self.device_sync.state();
        let saved = &state.saved;
        let name = |id: &String| saved.peers.iter().find_map(|p| p.sources.get(id)).unwrap_or(id).clone();
        Ok(SyncStatus {
            enabled: saved.enabled,
            devices: saved
                .peers
                .iter()
                .map(|p| SyncedDevice { id: p.id.clone(), name: p.name.clone(), last_sync: p.last_sync })
                .collect(),
            missing_sources: missing.iter().map(name).collect(),
        })
    }

    pub fn sync_set_enabled(self: &Arc<Self>, enabled: bool) -> Result<()> {
        {
            let mut state = self.device_sync.state();
            state.saved.enabled = enabled;
            state.save()?;
        }
        self.update_server();
        Ok(())
    }

    pub fn sync_start(self: &Arc<Self>) {
        self.device_sync.state().active = true;
        self.update_server();
    }

    pub fn sync_stop(self: &Arc<Self>) {
        self.device_sync.state().active = false;
        self.update_server();
    }

    pub fn sync_remove_device(self: &Arc<Self>, id: &str) -> Result<()> {
        {
            let mut state = self.device_sync.state();
            state.saved.peers.retain(|p| p.id != id);
            state.save()?;
        }
        self.update_server();
        Ok(())
    }

    pub fn sync_cancel_code(self: &Arc<Self>) {
        self.device_sync.state().offer = None;
        self.update_server();
    }

    /// Starts or stops listening, as the state asks for.
    fn update_server(self: &Arc<Self>) {
        let app = self.clone();
        self.rt.spawn(async move {
            if let Err(e) = app.ensure_server().await {
                log::warn!("device sync can't listen: {e}");
            }
        });
    }

    /// The port this device takes connections on, or `None` when it shouldn't.
    async fn ensure_server(self: &Arc<Self>) -> Result<Option<u16>> {
        {
            let mut state = self.device_sync.state();
            if !state.should_listen() {
                state.server = None;
                return Ok(None);
            }
            if let Some(server) = &state.server {
                return Ok(Some(server.port));
            }
        }
        let listener = TcpListener::bind((Ipv4Addr::UNSPECIFIED, 0)).await?;
        let port = listener.local_addr()?.port();
        let mut tasks = vec![self.rt.spawn(self.clone().accept_connections(listener))];
        // Without this the other device can still use the address in the QR code, or be
        // the one that is found.
        match discovery::listen().await {
            Ok(socket) => tasks.push(self.rt.spawn(self.clone().answer_searches(socket, port))),
            Err(e) => log::warn!("device sync can't be found: {e}"),
        }
        let server = Server { port, tasks };
        let mut state = self.device_sync.state();
        // Things may have changed meanwhile.
        if let Some(running) = &state.server {
            return Ok(Some(running.port));
        }
        if !state.should_listen() {
            return Ok(None);
        }
        state.server = Some(server);
        Ok(Some(port))
    }

    // ------------------------------------------------------------ answering

    async fn answer_searches(self: Arc<Self>, socket: UdpSocket, port: u16) {
        let mut buf = [0; 128];
        loop {
            let Ok((n, from)) = socket.recv_from(&mut buf).await else {
                tokio::time::sleep(Duration::from_millis(100)).await;
                continue;
            };
            let Some(search) = Header::parse(&buf[..n]) else { continue };
            let answer = {
                let state = self.device_sync.state();
                match search.purpose {
                    Purpose::FindPeer if state.saved.enabled => state
                        .saved
                        .peers
                        .iter()
                        .find(|p| search.is_from(&p.key, &p.id))
                        .map(|p| Header::new(Purpose::PeerHere, search.nonce, &p.key, &state.saved.id, port)),
                    Purpose::FindPairing => state
                        .offer()
                        .filter(|key| search.is_from(key, GUEST))
                        .map(|key| Header::new(Purpose::PairingHere, search.nonce, &key, HOST, port)),
                    _ => None,
                }
            };
            let (Some(answer), IpAddr::V4(ip)) = (answer, from.ip()) else { continue };
            for network in self.device_sync.networks().iter().filter(|n| n.contains(ip)) {
                if let Err(e) = discovery::answer(network, from, &answer).await {
                    log::warn!("device sync couldn't answer: {e}");
                }
            }
        }
    }

    async fn accept_connections(self: Arc<Self>, listener: TcpListener) {
        let slots = Arc::new(Semaphore::new(MAX_CONNECTIONS));
        loop {
            let Ok(slot) = slots.clone().acquire_owned().await else { return };
            let Ok((stream, from)) = listener.accept().await else {
                tokio::time::sleep(Duration::from_millis(100)).await;
                continue;
            };
            let app = self.clone();
            // On its own, so that a sync under way finishes when listening stops.
            self.rt.spawn(async move {
                if let Err(e) = app.serve(stream, from).await {
                    log::info!("device sync: a connection ended: {e}");
                }
                drop(slot);
            });
        }
    }

    async fn serve(self: &Arc<Self>, mut stream: TcpStream, from: SocketAddr) -> Result<()> {
        let IpAddr::V4(ip) = from.ip() else { return Ok(()) };
        if !self.device_sync.networks().iter().any(|n| n.contains(ip)) {
            return Ok(()); // Not from a network this device shares: mobile data, a VPN.
        }
        let header = read_header(&mut stream).await?;
        match header.purpose {
            Purpose::Sync => {
                let peer = {
                    let state = self.device_sync.state();
                    let found = state.saved.peers.iter().find(|p| header.is_from(&p.key, &p.id));
                    found.filter(|_| state.saved.enabled).cloned()
                };
                let Some(peer) = peer else { return Ok(()) };
                let channel = Channel::accept(stream, &header, &peer.key).await?;
                self.sync_as_server(channel, &peer, ip).await
            }
            Purpose::Pair => {
                let offer = self.device_sync.state().offer().filter(|key| header.is_from(key, GUEST));
                let Some(key) = offer else { return Ok(()) };
                let channel = Channel::accept(stream, &header, &key).await?;
                self.welcome(channel, key).await
            }
            _ => Ok(()),
        }
    }

    /// Pairs with the device that used this one's code.
    async fn welcome(self: &Arc<Self>, mut channel: Channel, offer: Key) -> Result<()> {
        let hello: PairHello = channel.receive().await?;
        let key: Key = random();
        let (host, name) = {
            let mut state = self.device_sync.state();
            // The code works once, even if two devices try it at the same moment.
            if state.offer() != Some(offer) {
                return Ok(());
            }
            state.offer = None;
            // Saved before answering: the other device syncs as soon as it has the key.
            state.add_peer(hello.id, &hello.name, key)?;
            (state.host.clone(), clean_name(&hello.name))
        };
        let welcome = {
            let state = self.device_sync.state();
            PairWelcome { id: state.saved.id.clone(), name: state.saved.name.clone(), key }
        };
        channel.send(&welcome).await?;
        let _: Done = channel.receive().await?;
        if let Some(host) = host {
            self.rt.spawn_blocking(move || host.on_paired(name)).await?;
        }
        Ok(())
    }

    // ------------------------------------------------------------ connecting

    pub async fn sync_create_code(self: &Arc<Self>) -> Result<PairingCode> {
        let networks = self.device_sync.networks();
        if networks.is_empty() {
            return Err(no_network());
        }
        let code = new_code();
        self.device_sync.state().offer = Some(Offer { key: code_key(&code), until: Instant::now() + CODE_VALID });
        let port = self.ensure_server().await?.unwrap_or_default();
        let ips: Vec<String> = networks.iter().map(|n| n.address.to_string()).collect();
        let groups: Vec<&str> = (0..CODE_CHARS).step_by(4).map(|i| &code[i..i + 4]).collect();
        Ok(PairingCode {
            qr: format!("{QR_PREFIX}{code}:{port}:{}", ips.join(",")),
            code: groups.join("-"),
            valid_for: CODE_VALID.as_secs() as u32,
        })
    }

    pub async fn sync_pair(self: &Arc<Self>, text: &str) -> Result<SyncReport> {
        let (code, addresses) = parse_code(text)
            .ok_or_else(|| CoreError::invalid("That isn't a Noctra pairing code. Codes have 16 letters and digits."))?;
        let networks = self.device_sync.networks();
        if networks.is_empty() {
            return Err(no_network());
        }
        let key = code_key(&code);
        let mut channel = self.reach_host(&networks, &addresses, &key).await.ok_or_else(|| {
            CoreError::invalid(
                "Couldn't find the other device. Check that it still shows this code and that both are on \
                 the same Wi-Fi or hotspot. Public Wi-Fi often keeps devices apart; a hotspot works there.",
            )
        })?;
        let hello = {
            let state = self.device_sync.state();
            PairHello { id: state.saved.id.clone(), name: state.saved.name.clone() }
        };
        channel.send(&hello).await?;
        let welcome: PairWelcome = channel.receive().await?;
        let id = welcome.id.clone();
        self.device_sync.state().add_peer(welcome.id, &welcome.name, welcome.key)?;
        channel.send(&Done {}).await?;
        self.update_server();

        let _busy = self.device_sync.busy.lock().await;
        let peer = self.device_sync.state().peer(&id).cloned();
        let peer = peer.ok_or_else(|| CoreError::not_found("the paired device"))?;
        self.sync_with(&networks, &peer).await?.ok_or_else(|| {
            CoreError::invalid(
                "Paired, but the other device didn't answer. Keep Noctra open on both, then tap Sync now.",
            )
        })
    }

    async fn reach_host(&self, networks: &[Network], addresses: &[SocketAddrV4], key: &Key) -> Option<Channel> {
        for to in addresses {
            for network in networks.iter().filter(|n| n.contains(*to.ip())) {
                if let Ok(channel) = Channel::connect(*to, Some(network), Purpose::Pair, key, GUEST).await {
                    return Some(channel);
                }
            }
        }
        let likely: Vec<Ipv4Addr> = addresses.iter().map(|a| *a.ip()).collect();
        let wanted = Wanted { purpose: Purpose::FindPairing, key, from: GUEST, to: HOST, likely: &likely };
        let (to, network) = discovery::find(networks, &wanted).await?;
        Channel::connect(to, Some(&network), Purpose::Pair, key, GUEST).await.ok()
    }

    pub async fn sync_now(self: &Arc<Self>) -> Result<SyncResult> {
        let _busy = self.device_sync.busy.lock().await;
        let mut result = SyncResult { synced: Vec::new(), not_found: Vec::new(), failed: Vec::new() };
        let peers = {
            let state = self.device_sync.state();
            if !state.saved.enabled {
                return Ok(result);
            }
            state.saved.peers.clone()
        };
        if peers.is_empty() {
            return Ok(result);
        }
        let networks = self.device_sync.networks();
        if networks.is_empty() {
            return Err(no_network());
        }
        for peer in peers {
            match self.sync_with(&networks, &peer).await {
                Ok(Some(report)) => result.synced.push(report),
                Ok(None) => result.not_found.push(peer.name),
                Err(e) => {
                    log::warn!("device sync failed: {e}");
                    result.failed.push(peer.name);
                }
            }
        }
        Ok(result)
    }

    /// Finds one device and syncs with it; `None` when it isn't around.
    async fn sync_with(self: &Arc<Self>, networks: &[Network], peer: &Peer) -> Result<Option<SyncReport>> {
        let id = self.device_sync.state().saved.id.clone();
        let likely: Vec<Ipv4Addr> = peer.last_address.into_iter().collect();
        let wanted = Wanted { purpose: Purpose::FindPeer, key: &peer.key, from: &id, to: &peer.id, likely: &likely };
        let Some((to, network)) = discovery::find(networks, &wanted).await else { return Ok(None) };
        let channel = Channel::connect(to, Some(&network), Purpose::Sync, &peer.key, &id).await?;
        self.sync_as_client(channel, peer, *to.ip()).await.map(Some)
    }

    // ------------------------------------------------------------ the sync itself

    async fn sync_as_client(self: &Arc<Self>, mut channel: Channel, peer: &Peer, ip: Ipv4Addr) -> Result<SyncReport> {
        let index = self.current_index().await?;
        channel
            .send(&Hello {
                about: self.about(peer)?,
                now: now_ms(),
                index: index.iter().map(|(id, (_, _, digest))| (id.clone(), digest.clone())).collect(),
            })
            .await?;
        let back: HelloBack = channel.receive().await?;
        let want = back.want.iter().filter_map(|id| index.get(id)).map(|(s, k, _)| (s.clone(), k.clone())).collect();
        self.send_series(&mut channel, want).await?;
        let merged = self.receive_series(&mut channel, -back.clock_offset, back.first).await?;
        channel.send(&Done {}).await?;
        self.finish_sync(peer, back.about, ip, merged).await
    }

    async fn sync_as_server(self: &Arc<Self>, mut channel: Channel, peer: &Peer, ip: Ipv4Addr) -> Result<()> {
        let hello: Hello = channel.receive().await?;
        let about = self.about(peer)?;
        let first = about.first || hello.about.first;
        // The first time, what either device removed earlier is left out of it.
        let counts = |digest: &str| !(first && digest == REMOVED);

        let index = self.current_index().await?;
        let want = hello
            .index
            .iter()
            .filter(|(id, digest)| counts(digest) && index.get(*id).is_none_or(|(_, _, ours)| ours != *digest));
        let want = want.map(|(id, _)| id.clone()).collect();
        let offset = clock_offset(now_ms(), hello.now);
        channel.send(&HelloBack { about, clock_offset: offset, first, want }).await?;
        let merged = self.receive_series(&mut channel, offset, first).await?;

        // After merging, so the other device gets the result and only what it lacks.
        let index = self.current_index().await?;
        let differ = index
            .iter()
            .filter(|(id, (_, _, ours))| counts(ours) && hello.index.get(*id) != Some(ours))
            .map(|(_, (source, key, _))| (source.clone(), key.clone()))
            .collect();
        self.send_series(&mut channel, differ).await?;
        let _: Done = channel.receive().await?;
        self.finish_sync(peer, hello.about, ip, merged).await?;
        Ok(())
    }

    fn about(&self, peer: &Peer) -> Result<About> {
        Ok(About {
            name: self.device_sync.state().saved.name.clone(),
            first: peer.last_sync.is_none(),
            repos: self.db.repos()?.into_iter().map(|r| r.url).collect(),
            sources: self.plugins.sources()?.into_iter().map(|s| (s.id, s.name)).collect(),
        })
    }

    async fn send_series(self: &Arc<Self>, channel: &mut Channel, series: Vec<(String, String)>) -> Result<()> {
        for keys in series.chunks(SERIES_PER_BATCH) {
            let (app, keys) = (self.clone(), keys.to_vec());
            let series = self
                .rt
                .spawn_blocking(move || keys.iter().map(|(s, k)| app.db.sync_series(s, k)).collect::<Result<Vec<_>>>())
                .await??;
            channel.send(&Batch { series, last: false }).await?;
        }
        channel.send(&Batch { series: Vec::new(), last: true }).await
    }

    async fn receive_series(self: &Arc<Self>, channel: &mut Channel, clock: i64, first: bool) -> Result<Merged> {
        let mut merged = Merged::default();
        loop {
            let batch: Batch = channel.receive().await?;
            if batch.last {
                return Ok(merged);
            }
            let app = self.clone();
            merged += self
                .rt
                .spawn_blocking(move || {
                    let mut merged = Merged::default();
                    for mut series in batch.series {
                        series.shift_clock(clock);
                        merged += app.db.merge_series(&series, first)?;
                    }
                    Ok::<_, CoreError>(merged)
                })
                .await??;
        }
    }

    async fn finish_sync(
        self: &Arc<Self>,
        peer: &Peer,
        about: About,
        ip: Ipv4Addr,
        merged: Merged,
    ) -> Result<SyncReport> {
        let name = clean_name(&about.name);
        let host = {
            let mut state = self.device_sync.state();
            // Not there any more if it was removed during the sync.
            if let Some(saved) = state.peer(&peer.id) {
                saved.name = name.clone();
                saved.last_sync = Some(now());
                saved.last_address = Some(ip);
                saved.repos = about.repos;
                saved.sources = about.sources;
                state.save()?;
            }
            state.host.clone()
        };
        let report = SyncReport {
            device_name: name,
            series_added: merged.added,
            series_removed: merged.removed,
            series_updated: merged.updated,
        };
        if merged.any() {
            log::info!("device sync: {merged:?}");
        }
        if let Some(host) = host {
            let report = report.clone();
            self.rt.spawn_blocking(move || host.on_synced(report)).await?;
        }
        Ok(report)
    }

    /// The index of the library, made again only after something changed.
    async fn current_index(self: &Arc<Self>) -> Result<Arc<Index>> {
        let app = self.clone();
        self.rt
            .spawn_blocking(move || {
                let counter = app.db.change_counter()?;
                let mut cached = app.device_sync.index.lock().unwrap_or_else(|p| p.into_inner());
                match &*cached {
                    Some((at, index)) if *at == counter => Ok(index.clone()),
                    _ => {
                        let index = Arc::new(app.db.sync_index()?);
                        *cached = Some((counter, index.clone()));
                        Ok(index)
                    }
                }
            })
            .await?
    }

    // ------------------------------------------------------------ sources

    pub async fn sync_install_sources(&self) -> Result<Vec<String>> {
        let peers = self.device_sync.state().saved.peers.clone();
        let mut missing = self.db.missing_source_ids()?;
        // Try the lists already here first, and add the other devices' only if needed.
        for add_lists in [false, true] {
            if missing.is_empty() {
                break;
            }
            if add_lists {
                let have: BTreeSet<String> = self.db.repos()?.into_iter().map(|r| r.url).collect();
                let theirs: BTreeSet<&String> = peers.iter().flat_map(|p| &p.repos).collect();
                for url in theirs.into_iter().filter(|url| !have.contains(*url)) {
                    if let Err(e) = self.plugins.add_repo(url).await {
                        log::warn!("couldn't add a plugin list from another device: {e}");
                    }
                }
            }
            let catalog = self.plugins.catalog().await.ok();
            for id in std::mem::take(&mut missing) {
                // Installing an extension installs all of its sources: one may be here already.
                let installed = self.db.installed_plugin(&id)?.is_some()
                    || self.plugins.install_by_id(&id, catalog.as_ref()).await.is_ok();
                if !installed {
                    missing.push(id);
                }
            }
        }
        let name = |id: String| peers.iter().find_map(|p| p.sources.get(&id).cloned()).unwrap_or(id);
        Ok(missing.into_iter().map(name).collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::CoreConfig;
    use noctra_plugin_api::{ChapterEntry, MangaEntry};
    use tokio::runtime::Runtime;

    /// A device on this computer's own network, which remembers what it was told.
    #[derive(Default)]
    struct Host {
        offline: bool,
        synced: Mutex<Vec<SyncReport>>,
        paired: Mutex<Vec<String>>,
    }

    impl SyncHost for Host {
        fn networks(&self) -> Vec<SyncNetwork> {
            if self.offline {
                return Vec::new();
            }
            vec![SyncNetwork {
                address: "127.0.0.1".into(),
                prefix_length: 8,
                broadcast: "127.255.255.255".into(),
                gateway: Some("127.0.0.1".into()),
                handle: 0,
            }]
        }
        fn on_synced(&self, report: SyncReport) {
            self.synced.lock().unwrap().push(report);
        }
        fn on_paired(&self, device_name: String) {
            self.paired.lock().unwrap().push(device_name);
        }
    }

    /// These tests listen on the same few ports, so they take turns.
    static PORTS: Mutex<()> = Mutex::new(());

    struct Device {
        app: Arc<App>,
        host: Arc<Host>,
        _dir: tempfile::TempDir,
    }

    fn device(rt: &Runtime, name: &str) -> Device {
        let dir = tempfile::tempdir().unwrap();
        let config = CoreConfig {
            data_dir: dir.path().join("data").display().to_string(),
            cache_dir: dir.path().join("cache").display().to_string(),
            app_version: "1.0.0".into(),
            update_repo: String::new(),
            default_plugin_repo: String::new(),
            default_theme_repo: String::new(),
            mal_client_id: String::new(),
            mal_redirect_uri: String::new(),
            anilist_client_id: String::new(),
            user_agent: "test".into(),
        };
        let app = App::new(config, rt.handle().clone()).unwrap();
        let host = Arc::new(Host::default());
        app.sync_open(&dir.path().join("sync"), name, host.clone()).unwrap();
        app.sync_start();
        Device { app, host, _dir: dir }
    }

    impl Device {
        /// A library series with chapters 1 and 2.
        fn add(&self, key: &str) -> i64 {
            let entry = MangaEntry { key: key.into(), title: key.into(), cover_url: None };
            let id = self.app.db.ensure_manga("src", &entry).unwrap();
            let chapters = ["2", "1"].map(|k| ChapterEntry { key: k.into(), ..Default::default() });
            self.app.db.sync_chapters(id, &chapters).unwrap();
            self.app.db.set_in_library(id, true).unwrap();
            id
        }

        fn last_page(&self, key: &str) -> Option<u32> {
            let id = self.app.db.find_manga("src", key).unwrap().filter(|m| m.in_library)?.id;
            Some(self.app.db.chapters(id).unwrap()[1].last_page)
        }

        fn read_to(&self, key: &str, page: u32) {
            let id = self.app.db.find_manga("src", key).unwrap().unwrap().id;
            self.app.db.set_progress(self.app.db.chapters(id).unwrap()[1].id, page).unwrap();
        }
    }

    #[test]
    fn devices_pair_once_and_then_keep_each_other_up_to_date() {
        let _turn = PORTS.lock().unwrap_or_else(|p| p.into_inner());
        let rt = Runtime::new().unwrap();
        let (phone, tablet) = (device(&rt, "Phone"), device(&rt, "Tablet"));
        phone.add("a");
        phone.read_to("a", 5);
        // More than one batch.
        (0..SERIES_PER_BATCH + 5).for_each(|i| {
            tablet.add(&format!("t{i}"));
        });
        rt.block_on(async {
            let code = phone.app.sync_create_code().await.unwrap();
            // Typed in by hand, so it is found by looking for it.
            let report = tablet.app.sync_pair(&code.code.to_lowercase().replace('-', " ")).await.unwrap();
            assert_eq!((report.device_name.as_str(), report.series_added), ("Phone", 1));
            assert_eq!(tablet.last_page("a"), Some(5));
            assert_eq!(phone.app.db.sync_index().unwrap(), tablet.app.db.sync_index().unwrap());
            assert_eq!(*phone.host.paired.lock().unwrap(), ["Tablet"]);

            let again = device(&rt, "Stranger");
            assert!(again.app.sync_pair(&code.qr).await.is_err(), "the code works once");

            // From the other side, with a change on each.
            tablet.read_to("a", 9);
            let removed = phone.app.db.find_manga("src", "t0").unwrap().unwrap().id;
            phone.app.db.set_in_library(removed, false).unwrap();
            let result = phone.app.sync_now().await.unwrap();
            assert_eq!(result.synced[0].series_updated, 1);
            assert_eq!((phone.last_page("a"), tablet.last_page("t0")), (Some(9), None));

            // Nothing new: nothing is reported.
            let result = tablet.app.sync_now().await.unwrap();
            let report = &result.synced[0];
            assert_eq!((report.series_added, report.series_removed, report.series_updated), (0, 0, 0));
            assert_eq!(phone.app.sync_status().unwrap().missing_sources, ["src"]);
        });
    }

    #[test]
    fn the_qr_code_has_the_address_and_a_removed_device_is_ignored() {
        let _turn = PORTS.lock().unwrap_or_else(|p| p.into_inner());
        let rt = Runtime::new().unwrap();
        let (phone, tablet) = (device(&rt, "Phone"), device(&rt, "Tablet"));
        phone.add("a");
        rt.block_on(async {
            let code = phone.app.sync_create_code().await.unwrap();
            assert_eq!(parse_code(&code.qr).unwrap().1.len(), 1);
            tablet.app.sync_pair(&code.qr).await.unwrap();
            assert_eq!(tablet.last_page("a"), Some(0));

            let id = phone.app.sync_status().unwrap().devices[0].id.clone();
            phone.app.sync_remove_device(&id).unwrap();
            assert_eq!(tablet.app.sync_now().await.unwrap().not_found, ["Phone"]);

            tablet.app.sync_set_enabled(false).unwrap();
            assert!(tablet.app.sync_now().await.unwrap().not_found.is_empty(), "off means off");
        });
        // Pairings are kept, off is kept, and the name is the current one.
        let dir = tablet.app.device_sync.state().file.parent().unwrap().to_owned();
        let id = tablet.app.device_sync.state().saved.id.clone();
        tablet.app.sync_open(&dir, "Renamed", tablet.host.clone()).unwrap();
        let state = tablet.app.device_sync.state();
        assert_eq!((state.saved.id.as_str(), state.saved.name.as_str()), (id.as_str(), "Renamed"));
        assert_eq!((state.saved.peers.len(), state.saved.enabled), (1, false));
    }

    #[test]
    fn a_code_that_was_cancelled_or_mistyped_does_not_pair() {
        let _turn = PORTS.lock().unwrap_or_else(|p| p.into_inner());
        let rt = Runtime::new().unwrap();
        let (phone, tablet) = (device(&rt, "Phone"), device(&rt, "Tablet"));
        rt.block_on(async {
            let code = phone.app.sync_create_code().await.unwrap();
            assert!(matches!(tablet.app.sync_pair("ABCD").await, Err(CoreError::Invalid { .. })));
            phone.app.sync_cancel_code();
            assert!(matches!(tablet.app.sync_pair(&code.qr).await, Err(CoreError::Invalid { .. })));
            let offline = Arc::new(Host { offline: true, ..Default::default() });
            phone.app.device_sync.state().host = Some(offline);
            assert!(matches!(phone.app.sync_create_code().await, Err(CoreError::Invalid { .. })));
        });
        assert!(phone.app.sync_status().unwrap().devices.is_empty());
    }

    #[test]
    fn codes_survive_typing() {
        let code = new_code();
        assert_eq!(normalize_code(&code).as_deref(), Some(code.as_str()));
        assert_eq!(normalize_code("oil0-abcd efgh-jkmn").as_deref(), Some("0110ABCDEFGHJKMN"));
        assert!(normalize_code("0110ABCDEFGHJKMU").is_none() && normalize_code("").is_none());
        assert!(parse_code("noctra-sync:1:short:1:127.0.0.1").is_none());
    }

    #[test]
    fn small_clock_differences_do_not_count() {
        assert_eq!(clock_offset(10_000, 0), 0);
        assert_eq!(clock_offset(0, 3_600_400), -3_600_000);
    }
}
