use std::net::IpAddr;

#[derive(Debug)]
pub struct Routes(Vec<(bool, u128, u128)>);
impl Routes {
    pub fn parse<'a>(items: impl Iterator<Item = &'a str>) -> Option<Self> {
        let mut routes = vec![];
        for item in items {
            let (ip, len) = item.split_once('/')?;
            let addr = ip.parse::<IpAddr>().ok()?;
            let bits = len.parse::<u32>().ok()?;
            let (v6, width, x) = match addr {
                IpAddr::V4(v) => (false, 32, u32::from(v) as u128),
                IpAddr::V6(v) => (true, 128, u128::from(v)),
            };
            if bits == 0 || bits > width {
                return None;
            }
            let mask = u128::MAX << (width - bits);
            routes.push((v6, mask, x & mask))
        }
        if routes.is_empty() {
            None
        } else {
            Some(Self(routes))
        }
    }

    pub fn overlay(&self, packet: &[u8]) -> Option<bool> {
        let (v6, dst) = match packet.first()? >> 4 {
            4 if packet.len() >= 20 => (
                false,
                u32::from_be_bytes(packet[16..20].try_into().ok()?) as u128,
            ),
            6 if packet.len() >= 40 => (true, u128::from_be_bytes(packet[24..40].try_into().ok()?)),
            _ => return None,
        };
        Some(
            self.0
                .iter()
                .any(|&(ipv6, mask, network)| v6 == ipv6 && dst & mask == network),
        )
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn splits_only_exact_prefixes_and_families() {
        let routes = Routes::parse(["192.0.2.0/25", "fdab::/64"].into_iter()).unwrap();
        let mut packet = [0; 40];
        assert_eq!(routes.overlay(&packet), None);
        packet[0] = 0x45;
        packet[16..20].copy_from_slice(&[192, 0, 2, 100]);
        assert_eq!(routes.overlay(&packet), Some(true));
        packet[19] = 200;
        assert_eq!(routes.overlay(&packet), Some(false));
        packet[0] = 0x60;
        assert_eq!(routes.overlay(&packet), Some(false));
        packet[24..26].copy_from_slice(&[0xfd, 0xab]);
        assert_eq!(routes.overlay(&packet), Some(true));
        assert_eq!(routes.overlay(&packet[..20]), None);
        for bad in ["::/129", "0.0.0.0/0", "::/0", "anything"] {
            assert!(Routes::parse([bad].into_iter()).is_none());
        }
    }
}
