//! Optional simultaneous Android VPN and loopback SOCKS client.
//! There is only one system TUN. Each datagram represents one IP packet.
use super::route_table::Routes;
use anyhow::{Result, anyhow, ensure};
use serde_json::{Value, json};
use std::{
    io,
    os::{
        fd::{AsFd, AsRawFd, BorrowedFd, OwnedFd, RawFd},
        unix::net::UnixDatagram,
    },
    sync::Mutex,
    thread::{self, JoinHandle},
};

unsafe extern "C" {
    fn hev_socks5_tunnel_main_from_str(conf: *const u8, len: u32, fd: i32) -> i32;
    fn hev_socks5_tunnel_quit();
}

struct Bridge {
    core: UnixDatagram,
    stop: UnixDatagram,
    pump: JoinHandle<()>,
    external: JoinHandle<i32>,
}

static BRIDGE: Mutex<Option<Bridge>> = Mutex::new(None);

pub fn active() -> bool {
    BRIDGE.lock().unwrap().is_some()
}

pub fn healthy() -> bool {
    BRIDGE
        .lock()
        .unwrap()
        .as_ref()
        .is_none_or(|b| !b.pump.is_finished() && !b.external.is_finished())
}

// Stop only after EasyTier has released its borrowed endpoint.
pub fn close() {
    if let Some(b) = BRIDGE.lock().unwrap().take() {
        let _ = b.stop.send(&[1]);
        let _ = b.pump.join();
        if !b.external.is_finished() {
            // The Hev C API synchronizes stop with initialization.
            unsafe { hev_socks5_tunnel_quit() };
        }
        let _ = b.external.join();
    }
}

pub fn open(tun_fd: RawFd, options: &Value) -> Result<RawFd> {
    let routes = Routes::parse(
        options["routes"]
            .as_array()
            .ok_or_else(|| anyhow!("路由缺失"))?
            .iter()
            .filter_map(|v| v.as_str()),
    )
    .ok_or_else(|| anyhow!("请检查网段，外部代理模式下不能使用出口节点"))?;
    let port = options["port"].as_u64().unwrap_or(0);
    let mtu = options["mtu"].as_u64().unwrap_or(0);
    ensure!(
        (1024..=65535).contains(&port) && (1280..=9000).contains(&mtu),
        "代理端口或 MTU 无效"
    );
    let mut cfg = json!({
        "tunnel":{"mtu":mtu,"ipv4":"198.18.0.1","ipv6":"fd00::1","multi-queue":false},
        "socks5":{"address":"127.0.0.1","port":port,"udp":"udp","udp-address":"127.0.0.1"},
        "misc":{"max-session-count":512,"log-level":"error","log-file":"/dev/null"}
    });
    let user = options["user"].as_str().unwrap_or("");
    let pass = options["password"].as_str().unwrap_or("");
    if !user.is_empty() || !pass.is_empty() {
        ensure!(
            (1..=255).contains(&user.len()) && (1..=255).contains(&pass.len()),
            "请完整填写外部代理凭据"
        );
        cfg["socks5"]["username"] = json!(user);
        cfg["socks5"]["password"] = json!(pass);
    }
    // JSON is a YAML subset. User strings can never add configuration keys.
    let config = serde_json::to_vec(&cfg)?;
    let (stop, cancel) = UnixDatagram::pair()?;
    let (core, overlay) = UnixDatagram::pair()?;
    let (hev, proxy) = UnixDatagram::pair()?;
    for socket in [&overlay, &core, &hev, &proxy] {
        socket.set_nonblocking(true)?;
    }
    // Android owns the original ParcelFileDescriptor for the entire call.
    let tun = unsafe { BorrowedFd::borrow_raw(tun_fd) }.try_clone_to_owned()?;
    let pump = thread::Builder::new()
        .name("et-split".into())
        .spawn(move || {
            let _ = route_loop(routes, tun, cancel, overlay, proxy);
        })?;
    let external = match thread::Builder::new()
        .name("et-uplink".into())
        .spawn(move || {
            // The tunnel borrows the buffer and fd until this synchronous call returns.
            unsafe {
                hev_socks5_tunnel_main_from_str(
                    config.as_ptr(),
                    config.len() as u32,
                    hev.as_raw_fd(),
                )
            }
        }) {
        Ok(t) => t,
        Err(e) => {
            let _ = stop.send(&[1]);
            let _ = pump.join();
            return Err(e.into());
        }
    };
    let bridge = Bridge {
        core,
        stop,
        pump,
        external,
    };
    let fd = bridge.core.as_raw_fd();
    *BRIDGE.lock().unwrap() = Some(bridge);
    Ok(fd)
}

fn route_loop(
    routes: Routes,
    tun: OwnedFd,
    cancel: UnixDatagram,
    overlay: UnixDatagram,
    proxy: UnixDatagram,
) -> io::Result<()> {
    let mut fds =
        [tun.as_fd(), overlay.as_fd(), proxy.as_fd(), cancel.as_fd()].map(|fd| libc::pollfd {
            fd: fd.as_raw_fd(),
            events: libc::POLLIN,
            revents: 0,
        });
    let mut packet = [0u8; 65536];
    loop {
        // All descriptors remain owned for this entire scope. No periodic wakeups.
        let count = unsafe { libc::poll(fds.as_mut_ptr(), fds.len() as libc::nfds_t, -1) };
        if count < 0 {
            let e = io::Error::last_os_error();
            if e.kind() == io::ErrorKind::Interrupted {
                continue;
            }
            return Err(e);
        }
        if fds[3].revents != 0 {
            return Ok(());
        }
        for i in 0..3 {
            if fds[i].revents & (libc::POLLERR | libc::POLLNVAL | libc::POLLHUP) != 0 {
                return Ok(());
            }
            if fds[i].revents & libc::POLLIN == 0 {
                continue;
            }
            let n = unsafe { libc::read(fds[i].fd, packet.as_mut_ptr().cast(), packet.len()) };
            if n <= 0 {
                continue;
            }
            let output = if i == 0 {
                match routes.overlay(&packet[..n as usize]) {
                    Some(true) => 1,
                    Some(false) => 2,
                    None => continue,
                }
            } else {
                0
            };
            // Drop a datagram on backpressure. Never fall back to the other path.
            unsafe { libc::write(fds[output].fd, packet.as_ptr().cast(), n as usize) };
        }
    }
}
