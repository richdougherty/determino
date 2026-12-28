//! A machine's address, of either kind.

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Debug, Serialize, Deserialize)]
pub enum Ip {
    Four(u32),
    /// The first half and the second. One that stands for an address of IPv4 is `Four` here, as the kernels treat it.
    Six(u64, u64),
}

pub const LOOPBACK: u32 = 127 << 24 | 1;

/// The first half of the address of IPv6 that a machine has.
pub const NEAR: u64 = 0xfd00 << 48;

impl Default for Ip {
    fn default() -> Ip {
        Ip::Four(0)
    }
}

impl From<u32> for Ip {
    fn from(ip: u32) -> Ip {
        Ip::Four(ip)
    }
}

impl std::fmt::Display for Ip {
    /// As Java writes them: no noughts are left out.
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        match self {
            Ip::Four(ip) => write!(f, "{}", std::net::Ipv4Addr::from(*ip)),
            Ip::Six(a, b) => {
                let all: Vec<_> =
                    (0..8).map(|i| format!("{:x}", [a, b][i / 4] >> (48 - i % 4 * 16) & 0xffff)).collect();
                f.write_str(&all.join(":"))
            }
        }
    }
}

impl Ip {
    pub const ANY_SIX: Ip = Ip::Six(0, 0);

    /// From the bytes as they go over the network, 4 or 16.
    pub fn of_bytes(bytes: &[u8]) -> Option<Ip> {
        if let Ok(four) = bytes.try_into() {
            return Some(Ip::Four(u32::from_be_bytes(four)));
        }
        let all = u128::from_be_bytes(bytes.try_into().ok()?);
        Some(match all >> 32 {
            0xffff => Ip::Four(all as u32),
            _ => Ip::Six((all >> 64) as u64, all as u64),
        })
    }

    /// The same in 16 bytes.
    pub fn bytes(self) -> [u8; 16] {
        match self {
            Ip::Four(ip) => 0xffff << 32 | ip as u128,
            Ip::Six(a, b) => (a as u128) << 64 | b as u128,
        }
        .to_be_bytes()
    }

    /// And in four numbers.
    pub fn numbers(self) -> [i64; 4] {
        let bytes = self.bytes();
        [0, 4, 8, 12].map(|i| i32::from_be_bytes(bytes[i..i + 4].try_into().expect("four")) as i64)
    }

    pub fn of_numbers(numbers: &[i64]) -> Option<Ip> {
        Ip::of_bytes(&numbers.iter().flat_map(|n| (*n as i32).to_be_bytes()).collect::<Vec<_>>())
    }

    pub fn is_four(self) -> bool {
        matches!(self, Ip::Four(_))
    }

    /// The number of one of IPv4.
    pub fn four(self) -> Option<u32> {
        match self {
            Ip::Four(ip) => Some(ip),
            Ip::Six(..) => None,
        }
    }

    /// The loopback address of the same kind.
    pub fn loopback(self) -> Ip {
        match self {
            Ip::Four(_) => Ip::Four(LOOPBACK),
            Ip::Six(..) => Ip::Six(0, 1),
        }
    }

    /// One of IPv6 that means nothing without the interface that it is of.
    pub fn needs_scope(self) -> bool {
        matches!(self, Ip::Six(a, _) if a >> 54 == 0xfe80 >> 6 || matches!(a >> 48 & 0xff0f, 0xff01 | 0xff02))
    }

    /// It stands for all of the machine's.
    pub fn is_any(self) -> bool {
        matches!(self, Ip::Four(0) | Ip::Six(0, 0))
    }

    pub fn is_loopback(self) -> bool {
        match self {
            Ip::Four(ip) => ip >> 24 == 127,
            Ip::Six(a, b) => (a, b) == (0, 1),
        }
    }

    /// As others write them: `fd00::1`.
    pub fn short(self) -> String {
        match self {
            Ip::Four(_) => self.to_string(),
            Ip::Six(a, b) => std::net::Ipv6Addr::from((a as u128) << 64 | b as u128).to_string(),
        }
    }

    /// It is in the network that all machines of a world with IPv6 are in, `fd00::/64`. There is no way to any other.
    pub fn is_near(self) -> bool {
        matches!(self, Ip::Six(NEAR, _))
    }

    pub fn is_group(self) -> bool {
        match self {
            Ip::Four(ip) => ip >> 28 == 14,
            Ip::Six(a, _) => a >> 56 == 0xff,
        }
    }

    /// Whether who is bound to this gets what goes to that. All of IPv6 are all of IPv4 too: the JDK asks for that.
    pub fn covers(self, to: Ip) -> bool {
        self == to || self == Ip::ANY_SIX || (self == Ip::Four(0) && to.is_four())
    }

    /// Whether something goes to both.
    pub fn meets(self, other: Ip) -> bool {
        self.covers(other) || other.covers(self)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_address_of_ipv4_in_sixteen_bytes_is_one_of_ipv4() {
        let mapped = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 255, 255, 1, 2, 3, 4];
        assert_eq!(Ip::of_bytes(&mapped), Some(Ip::Four(0x0102_0304)));
        assert_eq!(Ip::Four(0x0102_0304).bytes(), mapped);
        // Without the two bytes before it, it isn't.
        let own = Ip::of_bytes(&[0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3, 4]).unwrap();
        assert_eq!(own.to_string(), "0:0:0:0:0:0:102:304");
        assert_eq!(Ip::of_bytes(&own.bytes()), Some(own));
        assert_eq!(Ip::of_numbers(&own.numbers()), Some(own));
    }

    #[test]
    fn all_addresses_of_ipv6_are_those_of_ipv4_too() {
        let (all, all_four, one, one_six) = (Ip::ANY_SIX, Ip::Four(0), Ip::Four(LOOPBACK), Ip::Six(0, 1));
        assert!(all.covers(one) && all.covers(one_six) && all_four.covers(one) && !all_four.covers(one_six));
        assert!(all_four.meets(all) && one.meets(all) && !one.meets(one_six) && !one_six.meets(all_four));
    }
}
