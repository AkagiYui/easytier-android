use easytier::instance::factory::NativeCoreInstance;
use easytier_core::peers::peer_manager::PeerSnapshot;
use easytier_proto::core_peer::peer::Route;
use serde_json::{Value, json};
use std::collections::HashMap;

fn bounded(raw: &str, n: usize) -> String {
    raw.chars().filter(|c| !c.is_control()).take(n).collect()
}

fn endpoint(url: &str) -> String {
    // Only host:port; never pass URL userinfo, tokens, paths or query strings to the UI.
    let authority = url
        .split_once("://")
        .map(|(_, v)| v)
        .unwrap_or(url)
        .split(['/', '?', '#'])
        .next()
        .unwrap_or("")
        .rsplit('@')
        .next()
        .unwrap_or("");
    bounded(authority, 128)
}

fn item(route: &Route, peer: Option<&PeerSnapshot>) -> Value {
    let mut links = Vec::new();
    let mut rx = 0u64;
    let mut tx = 0u64;
    let mut best = None;
    if let Some(p) = peer {
        let preferred = p.default_conn_id.map(|id| id.to_string());
        for conn in p.conns.iter().filter(|c| !c.is_closed) {
            let primary = Some(&conn.conn_id) == preferred.as_ref();
            if let Some(t) = &conn.tunnel
                && links.len() < 8
            {
                let remote = t
                    .resolved_remote_addr
                    .as_ref()
                    .filter(|a| !a.url.is_empty())
                    .or(t.remote_addr.as_ref());
                let proto = t.display_tunnel_type();
                links.push(json!({
                  "protocol": bounded(proto.split("://").next().unwrap_or(""),16),
                  "remote": remote.map(|a| endpoint(&a.url)),
                  "local": t.local_addr.as_ref().map(|a|endpoint(&a.url)),
                  "preferred": primary,
                }));
            }
            if let Some(stat) = &conn.stats {
                rx = rx.saturating_add(stat.rx_bytes);
                tx = tx.saturating_add(stat.tx_bytes);
                if stat.latency_us > 0 {
                    let rank = (!primary, stat.latency_us);
                    if best.as_ref().is_none_or(|(prev, _)| rank < *prev) {
                        best = Some((rank, conn.loss_rate));
                    }
                }
            }
        }
    }
    let direct = route.cost == 1;
    let latency = if direct {
        best.map(|((_, us), _)| us as f64 / 1000.)
    } else {
        let ms = route
            .path_latency_latency_first
            .unwrap_or(route.path_latency);
        (ms > 0).then_some(ms as f64)
    };
    let loss = best
        .map(|(_, loss)| loss)
        .filter(|loss| direct && (0.0..=1.0).contains(loss))
        .map(|loss| f64::from(loss) * 100.);
    let v4 = route
        .ipv4_addr
        .as_ref()
        .and_then(|ip| ip.address.as_ref())
        .filter(|ip| ip.addr != 0)
        .map(ToString::to_string);
    let v6 = route
        .ipv6_addr
        .as_ref()
        .and_then(|ip| ip.address.as_ref())
        .map(ToString::to_string);
    json!({
        "id":route.peer_id.to_string(),"hostname":bounded(&route.hostname,96),
        "ip":v4,"ipv6":v6,"cost":route.cost,"nextHop":route.next_hop_peer_id.to_string(),
        "links":links,"latency":latency,"loss":loss,"rx":rx,"tx":tx,
        "nat":route.stun_info.as_ref().map(|s|format!("{:?}",s.udp_nat_type())),
        "version":bounded(&route.version,64),
        "subnets":route.proxy_cidrs.iter().take(32).map(|s| bounded(s,48)).collect::<Vec<_>>()
    })
}

pub async fn list(instance: &NativeCoreInstance) -> Value {
    let local = instance.peer_id();
    let mut routes = instance.route_snapshots().await;
    routes.retain(|r| r.peer_id != local);
    routes.sort_unstable_by_key(|r| (r.ipv4_addr.is_none(), r.peer_id));
    let peers: HashMap<_, _> = instance
        .peer_snapshots()
        .await
        .into_iter()
        .map(|p| (p.peer_id, p))
        .collect();
    let rows = routes
        .iter()
        .take(512)
        .map(|r| item(r, peers.get(&r.peer_id)))
        .collect::<Vec<_>>();
    json!({"items":rows,"count":routes.len()})
}
