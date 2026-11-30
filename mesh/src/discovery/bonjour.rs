//! Resolve only bounded IPv4 candidates via the system DNS-SD daemon.
//! The daemon owns multicast and caching. Callbacks run only inside process().
use anyhow::{Result, ensure};
use std::{
    collections::{BTreeSet, VecDeque},
    ffi::{CStr, CString, c_char, c_int, c_void},
    net::{Ipv4Addr, SocketAddr},
    ptr,
    sync::atomic::{AtomicBool, Ordering},
    time::{Duration, Instant},
};

type Service = *mut c_void;
type BrowseReply =
    extern "C" fn(Service, u32, u32, i32, *const c_char, *const c_char, *const c_char, *mut c_void);
type ResolveReply = extern "C" fn(
    Service,
    u32,
    u32,
    i32,
    *const c_char,
    *const c_char,
    u16,
    u16,
    *const u8,
    *mut c_void,
);
type AddressReply =
    extern "C" fn(Service, u32, u32, i32, *const c_char, *const libc::sockaddr, u32, *mut c_void);
type RegisterReply =
    extern "C" fn(Service, u32, i32, *const c_char, *const c_char, *const c_char, *mut c_void);

#[link(name = "System")]
unsafe extern "C" {
    fn DNSServiceRegister(
        sd_ref: *mut Service,
        flags: u32,
        interface: u32,
        name: *const c_char,
        service_type: *const c_char,
        domain: *const c_char,
        host: *const c_char,
        port: u16,
        txt_len: u16,
        txt: *const c_void,
        reply: Option<RegisterReply>,
        context: *mut c_void,
    ) -> i32;
    fn DNSServiceBrowse(
        sd_ref: *mut Service,
        flags: u32,
        interface: u32,
        service_type: *const c_char,
        domain: *const c_char,
        reply: BrowseReply,
        context: *mut c_void,
    ) -> i32;
    fn DNSServiceResolve(
        sd_ref: *mut Service,
        flags: u32,
        interface: u32,
        name: *const c_char,
        service_type: *const c_char,
        domain: *const c_char,
        reply: ResolveReply,
        context: *mut c_void,
    ) -> i32;
    fn DNSServiceGetAddrInfo(
        sd_ref: *mut Service,
        flags: u32,
        interface: u32,
        protocol: u32,
        host: *const c_char,
        reply: AddressReply,
        context: *mut c_void,
    ) -> i32;
    fn DNSServiceRefSockFD(sd_ref: Service) -> c_int;
    fn DNSServiceProcessResult(sd_ref: Service) -> i32;
    fn DNSServiceRefDeallocate(sd_ref: Service);
}

const SERVICE_TYPE: &CStr = c"_nearby-mesh._tcp";
const DOMAIN: &CStr = c"local.";
const ADD: u32 = 2;
const IPV4: u32 = 1;
const CAPACITY: usize = 16;
const POLL_MS: c_int = 100;

struct Query(Service);
impl Query {
    fn start(call: impl FnOnce(*mut Service) -> i32) -> Result<Self> {
        let mut raw = ptr::null_mut();
        let code = call(&mut raw);
        ensure!(code == 0 && !raw.is_null(), "Bonjour start failed: {code}");
        Ok(Self(raw))
    }
    fn pollfd(&self) -> Result<libc::pollfd> {
        let fd = unsafe { DNSServiceRefSockFD(self.0) };
        ensure!(fd >= 0, "Bonjour socket closed");
        Ok(libc::pollfd {
            fd,
            events: libc::POLLIN,
            revents: 0,
        })
    }
    fn process(&self, fd: &libc::pollfd) -> Result<()> {
        ensure!(
            fd.revents & (libc::POLLERR | libc::POLLHUP | libc::POLLNVAL) == 0,
            "Bonjour disconnected"
        );
        if fd.revents & libc::POLLIN != 0 {
            let code = unsafe { DNSServiceProcessResult(self.0) };
            ensure!(code == 0, "Bonjour result failed: {code}");
        }
        Ok(())
    }
}
impl Drop for Query {
    fn drop(&mut self) {
        unsafe { DNSServiceRefDeallocate(self.0) }
    }
}

fn poll(fds: &mut [libc::pollfd]) -> Result<()> {
    let ready = unsafe { libc::poll(fds.as_mut_ptr(), fds.len() as libc::nfds_t, POLL_MS) };
    if ready < 0 {
        let error = std::io::Error::last_os_error();
        if error.kind() != std::io::ErrorKind::Interrupted {
            return Err(error.into());
        }
        for fd in fds {
            fd.revents = 0;
        }
    }
    Ok(())
}

struct Candidate {
    interface: u32,
    name: CString,
    service_type: CString,
    domain: CString,
}
struct Browse {
    own: CString,
    pending: VecDeque<Candidate>,
}
extern "C" fn browse_reply(
    _: Service,
    flags: u32,
    interface: u32,
    code: i32,
    name: *const c_char,
    service_type: *const c_char,
    domain: *const c_char,
    context: *mut c_void,
) {
    if code != 0 || flags & ADD == 0 || name.is_null() || service_type.is_null() || domain.is_null()
    {
        return;
    }
    // DNS-SD owns the NUL-terminated callback strings until this call returns.
    let (name, service_type, domain) = unsafe {
        (
            CStr::from_ptr(name),
            CStr::from_ptr(service_type),
            CStr::from_ptr(domain),
        )
    };
    let state = unsafe { &mut *context.cast::<Browse>() };
    if name == state.own.as_c_str()
        || name.to_bytes().len() > 252
        || service_type.to_bytes().len() > 64
        || domain != DOMAIN
        || state.pending.len() >= CAPACITY
    {
        return;
    }
    state.pending.push_back(Candidate {
        interface,
        name: name.into(),
        service_type: service_type.into(),
        domain: domain.into(),
    });
}

fn protocol_v1(mut txt: &[u8]) -> bool {
    while let Some((&length, tail)) = txt.split_first() {
        let Some((field, rest)) = tail.split_at_checked(length.into()) else {
            return false;
        };
        if field == b"v=1" {
            return true;
        }
        txt = rest;
    }
    false
}

#[derive(Default)]
struct Resolved {
    endpoint: Option<(CString, u16, u32)>,
    finished: bool,
}
extern "C" fn resolve_reply(
    _: Service,
    _: u32,
    interface: u32,
    code: i32,
    _: *const c_char,
    hostname: *const c_char,
    network_port: u16,
    txt_len: u16,
    txt: *const u8,
    context: *mut c_void,
) {
    let state = unsafe { &mut *context.cast::<Resolved>() };
    state.finished = true;
    if code != 0
        || hostname.is_null()
        || network_port == 0
        || txt.is_null()
        || !(1..=2048).contains(&txt_len)
    {
        return;
    }
    let hostname = unsafe { CStr::from_ptr(hostname) };
    if hostname.to_bytes().len() > 1024
        || !protocol_v1(unsafe { std::slice::from_raw_parts(txt, txt_len.into()) })
    {
        return;
    }
    state.endpoint = Some((hostname.into(), u16::from_be(network_port), interface));
}

#[derive(Default)]
struct Addresses {
    results: Vec<Ipv4Addr>,
    finished: bool,
}
extern "C" fn address_reply(
    _: Service,
    flags: u32,
    _: u32,
    code: i32,
    _: *const c_char,
    address: *const libc::sockaddr,
    _: u32,
    context: *mut c_void,
) {
    let state = unsafe { &mut *context.cast::<Addresses>() };
    const MORE_COMING: u32 = 1;
    state.finished = code != 0 || flags & MORE_COMING == 0;
    if code != 0 || flags & ADD == 0 || address.is_null() || state.results.len() >= CAPACITY {
        return;
    }
    // GetAddrInfo was restricted to IPv4. Check the address header before reading sin_addr.
    if unsafe { i32::from((*address).sa_family) } != libc::AF_INET {
        return;
    }
    let ip = unsafe { (*address.cast::<libc::sockaddr_in>()).sin_addr.s_addr };
    state.results.push(Ipv4Addr::from(ip.to_ne_bytes()));
}

fn resolve(candidate: Candidate, stop: &AtomicBool) -> Result<Vec<SocketAddr>> {
    let mut resolved = Resolved::default();
    let deadline = Instant::now() + Duration::from_millis(900);
    {
        let query = Query::start(|handle| unsafe {
            DNSServiceResolve(
                handle,
                0,
                candidate.interface,
                candidate.name.as_ptr(),
                candidate.service_type.as_ptr(),
                candidate.domain.as_ptr(),
                resolve_reply,
                (&raw mut resolved).cast(),
            )
        })?;
        let mut fd = query.pollfd()?;
        while !resolved.finished && !stop.load(Ordering::Acquire) && Instant::now() < deadline {
            poll(std::slice::from_mut(&mut fd))?;
            query.process(&fd)?;
        }
    }
    let Some((name, port, interface)) = resolved.endpoint else {
        return Ok(Vec::new());
    };
    let mut addresses = Addresses::default();
    {
        let query = Query::start(|handle| unsafe {
            DNSServiceGetAddrInfo(
                handle,
                0,
                interface,
                IPV4,
                name.as_ptr(),
                address_reply,
                (&raw mut addresses).cast(),
            )
        })?;
        let mut fd = query.pollfd()?;
        while !addresses.finished && !stop.load(Ordering::Acquire) && Instant::now() < deadline {
            poll(std::slice::from_mut(&mut fd))?;
            query.process(&fd)?;
        }
    }
    Ok(addresses
        .results
        .into_iter()
        .map(|ip| SocketAddr::new(ip.into(), port))
        .collect())
}

pub(super) fn discover(
    port: u16,
    stop: &AtomicBool,
    mut emit: impl FnMut(SocketAddr),
) -> Result<()> {
    let instance = CString::new(format!("mesh-{}", crate::protocol::nonce()))?;
    let txt = [3, b'v', b'=', b'1'];
    let registration = Query::start(|handle| unsafe {
        DNSServiceRegister(
            handle,
            0,
            0,
            instance.as_ptr(),
            SERVICE_TYPE.as_ptr(),
            DOMAIN.as_ptr(),
            ptr::null(),
            port.to_be(),
            txt.len() as u16,
            txt.as_ptr().cast(),
            None,
            ptr::null_mut(),
        )
    })?;
    let mut discovered = Browse {
        own: instance,
        pending: VecDeque::new(),
    };
    let browser = Query::start(|handle| unsafe {
        DNSServiceBrowse(
            handle,
            0,
            0,
            SERVICE_TYPE.as_ptr(),
            DOMAIN.as_ptr(),
            browse_reply,
            (&raw mut discovered).cast(),
        )
    })?;
    let mut fds = [registration.pollfd()?, browser.pollfd()?];
    let started = Instant::now();
    let interfaces = if_addrs::get_if_addrs()?;
    let mut seen = BTreeSet::new();
    while !stop.load(Ordering::Acquire) && started.elapsed() < Duration::from_secs(60) {
        poll(&mut fds)?;
        registration.process(&fds[0])?;
        browser.process(&fds[1])?;
        if let Some(candidate) = discovered.pending.pop_front()
            && seen.len() < CAPACITY
            && let Ok(addresses) = resolve(candidate, stop)
        {
            for address in addresses {
                let std::net::IpAddr::V4(ip) = address.ip() else {
                    continue;
                };
                if seen.len() < CAPACITY
                    && interfaces.iter().any(|iface| match &iface.addr {
                        if_addrs::IfAddr::V4(v4) => super::on_link(ip, v4.ip, v4.netmask),
                        _ => false,
                    })
                    && seen.insert(address)
                {
                    emit(address);
                }
            }
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn matches_desktop_mesh_service_version() {
        assert!(protocol_v1(&[3, b'v', b'=', b'1']));
        assert!(!protocol_v1(&[7, b'v', b'=', b'1']));
        assert!(!protocol_v1(&[3, b'v', b'=', b'2']));
    }
}
