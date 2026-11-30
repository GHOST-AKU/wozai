//! DNS-SD uses the system Bonjour daemon on macOS and a bounded worker on Linux/Windows.
//! Discovery only produces untrusted addresses; peer possession is checked by the handshake.
use anyhow::{Result, bail};
#[cfg(target_os = "macos")]
use std::sync::{
    Arc,
    atomic::{AtomicBool, Ordering},
};
#[cfg(not(target_os = "macos"))]
use std::{
    io::{BufRead, BufReader, Read},
    process::{Child, Command, Stdio},
};
use std::{
    net::SocketAddr,
    sync::mpsc::{self, Receiver},
    thread,
};

#[cfg(target_os = "macos")]
pub mod bonjour;

pub const WORKER_COMMAND: &str = "discovery-worker";

pub struct Discovery {
    #[cfg(not(target_os = "macos"))]
    child: Child,
    #[cfg(target_os = "macos")]
    worker: Option<thread::JoinHandle<()>>,
    #[cfg(target_os = "macos")]
    stop: Arc<AtomicBool>,
    events: Receiver<SocketAddr>,
}
impl Discovery {
    #[cfg(target_os = "macos")]
    pub fn start(port: u16) -> Result<Self> {
        let (output, events) = mpsc::sync_channel(16);
        let stop = Arc::new(AtomicBool::new(false));
        let worker_stop = stop.clone();
        let worker = thread::Builder::new()
            .name("mesh-bonjour".into())
            .spawn(move || {
                let _ = bonjour::discover(port, &worker_stop, |address| {
                    let _ = output.try_send(address);
                });
            })?;
        Ok(Self {
            worker: Some(worker),
            stop,
            events,
        })
    }
    #[cfg(not(target_os = "macos"))]
    pub fn start(port: u16) -> Result<Self> {
        if !cfg!(any(target_os = "linux", windows)) {
            bail!("bounded discovery requires Linux, Windows or macOS");
        }
        let mut child = Command::new(std::env::current_exe()?)
            .arg(WORKER_COMMAND)
            .arg(port.to_string())
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()?;
        let output = child
            .stdout
            .take()
            .ok_or_else(|| anyhow::anyhow!("discovery stdout"))?;
        let (sender, events) = mpsc::sync_channel(16);
        thread::spawn(move || {
            let mut reader = BufReader::new(output);
            loop {
                let mut bytes = Vec::new();
                match std::io::Read::by_ref(&mut reader)
                    .take(129)
                    .read_until(b'\n', &mut bytes)
                {
                    Ok(0) => break,
                    Ok(_) if bytes.len() <= 128 => {
                        if let Ok(s) = std::str::from_utf8(&bytes) {
                            if let Ok(address) = s.trim().parse() {
                                if sender.send(address).is_err() {
                                    break;
                                }
                            }
                        }
                    }
                    _ => break,
                }
            }
        });
        Ok(Self { child, events })
    }
    pub fn poll(&self) -> Vec<SocketAddr> {
        self.events.try_iter().take(16).collect()
    }
    pub fn ended(&mut self) -> bool {
        #[cfg(not(target_os = "macos"))]
        {
            self.child.try_wait().ok().flatten().is_some()
        }
        #[cfg(target_os = "macos")]
        {
            self.worker
                .as_ref()
                .is_none_or(thread::JoinHandle::is_finished)
        }
    }
}
impl Drop for Discovery {
    fn drop(&mut self) {
        #[cfg(not(target_os = "macos"))]
        {
            let _ = self.child.kill();
            let _ = self.child.wait();
        }
        #[cfg(target_os = "macos")]
        {
            self.stop.store(true, Ordering::Release);
            if let Some(worker) = self.worker.take() {
                let _ = worker.join();
            }
        }
    }
}

pub fn worker(port: u16) -> Result<()> {
    if port == 0 {
        bail!("discovery_port");
    }
    #[cfg(not(any(target_os = "linux", windows)))]
    bail!("bounded discovery requires Linux or Windows");
    #[cfg(any(target_os = "linux", windows))]
    {
        let _limit = limit_worker_memory()?;
        // The only writer belongs to the parent; close promptly on parent exit.
        thread::spawn(|| {
            let mut sentinel = [0];
            let _ = std::io::stdin().read(&mut sentinel);
            std::process::exit(0);
        });
        advertise(port)
    }
}

#[cfg(target_os = "linux")]
fn limit_worker_memory() -> Result<()> {
    let limit = libc::rlimit {
        rlim_cur: 96 * 1024 * 1024,
        rlim_max: 96 * 1024 * 1024,
    };
    if unsafe { libc::setrlimit(libc::RLIMIT_AS, &limit) } != 0 {
        bail!("discovery memory limit unavailable");
    }
    Ok(())
}

#[cfg(windows)]
fn limit_worker_memory() -> Result<std::os::windows::io::OwnedHandle> {
    use std::{mem, os::windows::io::FromRawHandle, ptr};
    use windows_sys::Win32::System::{JobObjects::*, Threading::GetCurrentProcess};
    // Fail closed if the host forbids nested jobs. The UI and transport are independent.
    unsafe {
        let job = CreateJobObjectW(ptr::null(), ptr::null());
        if job.is_null() {
            return Err(std::io::Error::last_os_error().into());
        }
        let owner = std::os::windows::io::OwnedHandle::from_raw_handle(job);
        let mut limit = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
        limit.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_PROCESS_MEMORY;
        limit.ProcessMemoryLimit = 96 * 1024 * 1024;
        if SetInformationJobObject(
            job,
            JobObjectExtendedLimitInformation,
            (&limit as *const JOBOBJECT_EXTENDED_LIMIT_INFORMATION).cast(),
            mem::size_of_val(&limit) as u32,
        ) == 0
            || AssignProcessToJobObject(job, GetCurrentProcess()) == 0
        {
            return Err(std::io::Error::last_os_error().into());
        }
        Ok(owner)
    }
}

#[cfg(any(target_os = "linux", windows))]
fn advertise(port: u16) -> Result<()> {
    use std::time::{Duration, Instant};
    let daemon = mdns_sd::ServiceDaemon::new()?;
    let instance = format!("mesh-{}", crate::protocol::nonce());
    let service_type = "_nearby-mesh._tcp.local.";
    let service = mdns_sd::ServiceInfo::new(
        service_type,
        &instance,
        &format!("{instance}.local."),
        "",
        port,
        &[("v", "1")][..],
    )?
    .enable_addr_auto();
    let own = service.get_fullname().to_string();
    daemon.register(service)?;
    let events = daemon.browse(service_type)?;
    let start = Instant::now();
    let mut seen = std::collections::BTreeSet::new();
    let interfaces = if_addrs::get_if_addrs()?;
    while start.elapsed() < Duration::from_secs(60) {
        if let Ok(mdns_sd::ServiceEvent::ServiceResolved(info)) =
            events.recv_timeout(Duration::from_millis(200))
        {
            if info.get_fullname() == own || info.get_property_val_str("v") != Some("1") {
                continue;
            }
            for ip in info.get_addresses_v4() {
                let address = SocketAddr::new(ip.into(), info.get_port());
                if interfaces.iter().any(|interface| match &interface.addr {
                    if_addrs::IfAddr::V4(v4) => on_link(ip, v4.ip, v4.netmask),
                    _ => false,
                }) && info.get_port() != 0
                    && seen.len() < 16
                    && seen.insert(address)
                {
                    println!("{address}");
                }
            }
        }
    }
    let _ = daemon.unregister(&own);
    let _ = daemon.shutdown();
    Ok(())
}

/// Only accept IPv4 peers on a directly attached subnet in discovery mode.
pub fn local_peer(ip: std::net::IpAddr, interfaces: &[if_addrs::Interface]) -> bool {
    let std::net::IpAddr::V4(ip) = ip else {
        return false;
    };
    ip.is_loopback()
        || interfaces.iter().any(|interface| match &interface.addr {
            if_addrs::IfAddr::V4(v4) => on_link(ip, v4.ip, v4.netmask),
            _ => false,
        })
}

pub fn on_link(
    candidate: std::net::Ipv4Addr,
    local: std::net::Ipv4Addr,
    mask: std::net::Ipv4Addr,
) -> bool {
    let ip = u32::from(candidate);
    let host = u32::from(local);
    let mask = u32::from(mask);
    if candidate.is_loopback()
        || candidate.is_unspecified()
        || candidate.is_multicast()
        || candidate == local
        || mask == 0
    {
        return false;
    }
    let subnet = host & mask;
    ip & mask == subnet && ip != subnet && ip != (subnet | !mask)
}
