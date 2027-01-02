use super::*;

/// How many writes of a length went in before there was no room, on Linux 6.18 (212,992 bytes).
#[test]
fn as_many_writes_fit_into_a_socket_with_a_path_as_into_a_real_one() {
    for (bytes, count) in [
        (1, 278),
        (192, 278),
        (193, 167),
        (705, 93),
        (1_729, 49),
        (3_777, 44),
        (5_000, 34),
        (7_872, 26),
        (7_873, 24),
        (10_000, 17),
        (14_000, 15),
        (17_000, 13),
        (28_000, 8),
        (36_000, 6),
    ] {
        assert_eq!(212_992_usize.div_ceil((rules(System::Linux).cost_by_path)(bytes)), count, "{bytes}");
    }
}

#[test]
fn a_macs_pipe_takes_a_small_write_whole_or_not_at_all_and_a_part_of_a_large_one() {
    let mut s = Sockets { system: System::Mac, ..Sockets::default() };
    s.pipes.insert(1, Pipe { readers: 1, writers: 1, ..Pipe::default() });
    assert_eq!(s.pipe_writes(1, &[0; 65_000], false), Ok(Ok(65_000)));
    assert_eq!(s.pipe_events(1, true), events::OUT);
    assert_eq!(s.pipe_writes(1, &[0; 100], false), Ok(Ok(100)));
    // 436 bytes of room are left.
    assert_eq!(s.pipe_events(1, true), 0);
    assert_eq!(s.pipe_writes(1, &[0; 500], false), Ok(Err(Waits(0))));
    assert_eq!(s.pipe_writes(1, &[0; 600], false), Ok(Err(Waits(436))));
}

/// As many as real ones kept of a length: macOS 15 on Apple silicon, Windows 11
/// and Server 2025.
#[test]
fn as_many_datagrams_wait_for_a_reader_as_on_a_real_mac_and_a_real_windows() {
    let kept = |system, room: Option<i32>, bytes: usize| {
        let mut s = Sockets { system, ..Sockets::default() };
        let n = s.socket(Kind::Datagram);
        if let Some(room) = room {
            s.at(n).options.insert(options::RECEIVES, room);
        }
        for _ in 0..10_000 {
            s.keeps_datagram(n, Address { ip: Ip::Four(1), port: 1 }, vec![0; bytes]);
        }
        s.sockets[&n].datagrams.len()
    };
    for (bytes, count) in [(50, 4_099), (1_000, 750), (9_000, 86)] {
        assert_eq!(kept(System::Mac, None, bytes), count, "{bytes}");
    }
    assert_eq!(kept(System::Mac, Some(8_192), 9_000), 0);
    assert_eq!(kept(System::Windows, Some(131_072), 0), 1_261);
    assert_eq!(kept(System::Windows, Some(8_192), 0), 79);
    assert_eq!(kept(System::Windows, Some(8_192), 9_000), 1);
}

#[test]
fn on_a_mac_a_low_port_is_for_all_addresses_only() {
    let binds = |system, ip| {
        let mut s = Sockets { system, ip: 0x0a00_0001, ..Sockets::default() };
        let n = s.socket(Kind::Stream);
        s.bind(n, Address { ip: Ip::Four(ip), port: 80 }, 0)
    };
    assert_eq!(binds(System::Mac, 0x7f00_0001), Err("EACCES"));
    assert_eq!(binds(System::Mac, 0x0a00_0001), Err("EACCES"));
    assert_eq!(binds(System::Mac, 0), Ok(()));
    assert_eq!(binds(System::Linux, 0x7f00_0001), Ok(()));
}

#[test]
fn on_linux_a_socket_outside_of_a_group_hears_it_only_if_it_asks_for_all_groups_of_the_machine() {
    use crate::guest::calls::Change;
    let mut s = Sockets::default();
    let at = |ip| Address { ip: Ip::Four(ip), port: 9 };
    let (inside, outside) = (s.socket(Kind::Datagram), s.socket(Kind::Datagram));
    for n in [inside, outside] {
        s.at(n).local = at(0);
    }
    let group = 0xe600_0001;
    s.change_membership(inside, Change::Join, Ip::Four(group), 0, Ip::default()).unwrap();
    let hears = |s: &Sockets, group| s.receivers_in_group(at(s.ip), at(group), true);
    assert_eq!(hears(&s, group), [inside]);
    s.at(outside).set_option(options::GROUPS_ALL, 1, System::Linux).unwrap();
    assert_eq!(hears(&s, group), [inside, outside]);
    assert_eq!(hears(&s, group + 1), [] as [u32; 0]);
}

#[test]
fn linux_tells_what_a_socket_is() {
    let mut s = Sockets::default();
    let all = [Kind::Stream, Kind::Datagram, Kind::Path].map(|k| s.socket(k));
    let [kind, listens, protocol, domain] = [3, 30, 38, 39].map(|o| 1 << 16 | o);
    let told = |s: &mut Sockets, n| [kind, protocol, domain, listens].map(|o| s.at(n).option(o, System::Linux));
    assert_eq!(all.map(|n| told(&mut s, n).map(|o| o.unwrap())), [[1, 6, 2, 0], [2, 17, 2, 0], [1, 0, 1, 0]]);
    assert_eq!(s.at(all[0]).option(domain, System::Mac), None);
}

/// As seen on Linux 6.8, and those of IPv4 on 6.18 too.
#[test]
fn linux_makes_of_an_options_value_what_it_keeps_or_refuses_it() {
    let mut s = Sockets { ipv6: true, ..Sockets::default() };
    let (stream, datagram) = (s.socket_of_ipv6(Kind::Stream).unwrap(), s.socket_of_ipv6(Kind::Datagram).unwrap());
    let mut sets = |n, level: u32, name, value| {
        let (option, s) = (level << 16 | name, s.at(n));
        s.set_option(option, value, System::Linux).map(|_| s.option(option, System::Linux).unwrap())
    };
    for (level, name, value, kept) in [
        (1, 9, 5, Ok(1)),
        (1, 18, 0, Ok(1)),
        (1, 19, 1, Err("ENOPROTOOPT")),
        (6, 1, 3, Ok(1)),
        (6, 18, -1, Err("EINVAL")),
        (0, 2, 0, Err("EINVAL")),
        (0, 2, -1, Ok(64)),
        (0, 33, 3, Err("EINVAL")),
        (41, 18, 1, Err("ENOPROTOOPT")),
        (41, 67, 1, Ok(0)),
        (41, 67, 300, Err("EINVAL")),
        (0, 1, -1, Ok(252)),
    ] {
        assert_eq!(sets(stream, level, name, value), kept, "{level} {name} {value}");
    }
    for (level, name, value, kept) in [
        (0, 33, 3, Ok(3)),
        (0, 33, 256, Err("EINVAL")),
        (0, 49, 2, Err("EINVAL")),
        (41, 16, 0, Ok(0)),
        (41, 18, 300, Err("EINVAL")),
        (41, 19, 2, Err("EINVAL")),
        (41, 29, 2, Ok(1)),
        (41, 67, -1, Ok(0)),
    ] {
        assert_eq!(sets(datagram, level, name, value), kept, "{level} {name} {value}");
    }
}

/// On Linux, as Linux 6.18 does it.
#[test]
fn a_socket_whose_connection_failed_asks_for_another() {
    let there = Address { ip: Ip::Four(127 << 24 | 1), port: 80 };
    let mut s = Sockets::default();
    let n = s.socket(Kind::Stream);
    assert_eq!(s.connect(n, Some(there), 0), Ok(Err(Waits(0))));
    s.at(n).ends_with("ECONNREFUSED");
    assert_eq!(s.connected(n), Err("ECONNREFUSED"));
    assert_eq!((s.at(n).local.port, s.connect(n, Some(there), 0)), (0, Ok(Err(Waits(0)))));
    // Who asked for the error before hears of something else once.
    s.at(n).ends_with("ECONNREFUSED");
    s.at(n).take_error().unwrap_err();
    assert_eq!(s.connect(n, Some(there), 0), Err("ECONNABORTED"));
    assert_eq!(s.connect(n, Some(there), 0), Ok(Err(Waits(0))));
    // One that was connected isn't new again.
    (s.at(n).state, s.at(n).peer) = (State::Connected, Some((0, 9)));
    s.at(n).ends_with("ECONNRESET");
    assert_eq!(s.connect(n, Some(there), 0), Err("EISCONN"));
}

#[test]
fn a_shutdown_ends_the_request_for_a_connection() {
    let there = Address { ip: Ip::Four(127 << 24 | 1), port: 80 };
    for (receiving, sending) in [(true, false), (false, true), (true, true)] {
        let mut s = Sockets::default();
        let n = s.socket(Kind::Stream);
        s.connect(n, Some(there), 0).unwrap().unwrap_err();
        assert_eq!(s.shutdown(n, receiving, sending), Ok(()));
        assert_eq!(s.shutdown(n, receiving, sending), Err("ENOTCONN"));
        assert_eq!(s.connected(n), Err("ECONNRESET"));
        assert_eq!(s.connect(n, Some(there), 0), Ok(Err(Waits(0))));
    }
}

/// As a Linux 6.18 does: the shutdown fails, a receive then finds the end, a send fails, and what comes later is still taken.
#[test]
fn on_linux_a_shutdown_of_a_datagram_socket_without_a_peer_fails_and_is_done() {
    let at = Address { ip: Ip::Four(127 << 24 | 1), port: 5_000 };
    let mut s = Sockets::default();
    let n = s.socket(Kind::Datagram);
    s.bind(n, at, 0).unwrap();
    assert_eq!(s.receive(n, 10), Ok(Err(Waits(0))));
    assert_eq!(s.shutdown(n, true, true), Err("ENOTCONN"));
    assert_eq!(s.receive(n, 10), Ok(Ok((None, vec![]))));
    assert_eq!(s.send(n, Some(at), 1, 0).unwrap_err(), "EPIPE");
    s.keeps_datagram(n, at, vec![7]);
    assert_eq!(s.receive(n, 10), Ok(Ok((Some(at), vec![7]))));
    for system in [System::Mac, System::Windows] {
        let mut s = Sockets { system, ..Sockets::default() };
        let n = s.socket(Kind::Datagram);
        assert_eq!(s.shutdown(n, true, true), Err("ENOTCONN"));
        assert_eq!(s.receive(n, 10), Ok(Err(Waits(0))));
    }
}

#[test]
fn of_two_datagram_sockets_at_a_port_the_one_bound_last_gets_what_comes() {
    let at = Address { ip: Ip::Four(127 << 24 | 1), port: 5_000 };
    let mut s = Sockets::default();
    let all = [s.socket(Kind::Datagram), s.socket(Kind::Datagram)];
    for n in all {
        s.at(n).options.insert(options::REUSE, 1);
    }
    for n in [all[1], all[0]] {
        s.bind(n, at, 0).unwrap();
    }
    assert_eq!(s.receiver(Address { port: 6_000, ..at }, at), Some(all[0]));
}

#[test]
fn of_what_was_sent_before_a_reset_only_what_the_reader_had_room_for_is_on_its_way() {
    let at = |port| Address { ip: Ip::Four(127 << 24 | 1), port };
    let mut s = Sockets::default();
    let (one, other) = (s.socket(Kind::Stream), s.socket(Kind::Stream));
    for (n, port, peer) in [(one, 1, other), (other, 2, one)] {
        let end = s.at(n);
        (end.state, end.local, end.remote, end.peer) =
            (State::Connected, at(port), Some(at(3 - port)), Some((0, peer)));
    }
    s.at(one).way.bytes = vec![0; 120_000].into();
    s.at(one).options.insert(options::LINGER, 0);
    s.at(other).arrived = vec![0; 100_000].into();
    s.close(one, 0, false);
    assert_eq!(s.at(one).way.bytes.len(), 28_000);
}

/// As Linux 6.18 does it: an address that it had is gone, and the port's number still told.
#[test]
fn after_a_failed_connection_the_port_is_only_a_name_and_nothing_listens_there() {
    let there = Address { ip: Ip::Four(127 << 24 | 1), port: 80 };
    let mut s = Sockets::default();
    let n = s.socket(Kind::Stream);
    s.connect(n, Some(there), 0).unwrap().unwrap_err();
    let had = s.at(n).name();
    s.at(n).ends_with("ECONNREFUSED");
    s.connected(n).unwrap_err();
    assert_eq!((had.ip, s.at(n).name()), (there.ip, Address { ip: Ip::default(), ..had }));
    assert_eq!(s.listen(n, 1, 0), Err("EINVAL"));
    s.connect(n, Some(there), 0).unwrap().unwrap_err();
    assert_ne!(s.at(n).name().port, had.port);
}

#[test]
fn a_socket_of_ipv4_has_no_address_of_ipv6() {
    let to = Address { ip: Ip::Six(0, 1), port: 80 };
    let mut s = Sockets { ipv6: true, ..Sockets::default() };
    let [stream, datagram] = [Kind::Stream, Kind::Datagram].map(|k| s.socket(k));
    for n in [stream, datagram] {
        assert_eq!(s.bind(n, to, 0), Err("EAFNOSUPPORT"));
        assert_eq!(s.connect(n, Some(to), 0), Err("EAFNOSUPPORT"));
    }
    // A port it has all the same, if it is for datagrams.
    assert!(s.at(stream).local.port == 0 && s.at(datagram).local.port != 0);
}

/// As seen on Linux 6.8, whose own interface has no way to any group of IPv6.
#[test]
fn a_group_of_ipv6_is_heard_by_who_joined_it_and_never_goes_out_by_the_machines_own_interface() {
    use crate::guest::calls::Change;
    let mut s = Sockets { ipv6: true, ip: 0x0a00_0001, ..Sockets::default() };
    let group = Ip::Six(0xff02 << 48, 5);
    let to = Address { ip: group, port: 0 };
    let all = [(); 2].map(|()| s.socket_of_ipv6(Kind::Datagram).unwrap());
    for n in all {
        s.at(n).options.insert(options::REUSE, 1);
        s.bind(n, Address { ip: Ip::ANY_SIX, port: 9 }, 0).unwrap();
    }
    let none = Ip::default();
    assert_eq!(s.change_membership(all[0], Change::Leave, group, 0, none), Err("EADDRNOTAVAIL"));
    assert_eq!(s.change_membership(all[0], Change::Join, group, 0, none), Ok(()));
    assert_eq!(s.change_membership(all[0], Change::Join, group, 0, none), Err("EADDRINUSE"));
    let to = Address { port: 9, ..to };
    let (from, _) = s.send(all[1], Some(to), 3, 0).unwrap();
    assert_eq!((Some(from.ip), s.reaches(all[1], from, group)), (s.six(), (true, true)));
    assert_eq!(s.receivers_in_group(from, to, true), [all[0]]);
    // One that is for an interface alone stays there, and so does any without a hop to go.
    assert_eq!(s.reaches(all[1], from, Ip::Six(0xff01 << 48, 5)), (true, false));
    s.at(all[1]).options.insert(options::GROUPS_HOPS_SIX, 0);
    assert_eq!(s.reaches(all[1], from, group), (true, false));
    s.at(all[1]).options.insert(options::GROUPS_BY_SIX, 1);
    assert_eq!(s.send(all[1], Some(to), 3, 0), Err("ENETUNREACH"));
}

/// Or a program that connects for hours would have a list of all its ports.
#[test]
fn a_port_that_no_longer_rests_is_forgotten_when_another_begins_to() {
    let at = |port| Address { ip: Ip::Four(127 << 24 | 1), port };
    let mut s = Sockets::default();
    let mut closes = |port, now| {
        let n = s.socket(Kind::Stream);
        let own = s.at(n);
        (own.state, own.local, own.remote, own.first) = (State::Connected, at(port), Some(at(80)), true);
        s.close(n, now, false);
        s.resting.keys().copied().collect::<Vec<_>>()
    };
    assert_eq!(closes(5_000, 0), [5_000]);
    assert_eq!(closes(5_001, 1_000_000_000), [5_000, 5_001]);
    assert_eq!(closes(5_002, 60_500_000_000), [5_001, 5_002]);
}

/// As on Linux 6.18: it goes out by the machine's own interface, to whoever joined the group there.
#[test]
fn on_linux_a_socket_bound_to_the_machine_itself_can_send_to_a_group() {
    use crate::guest::calls::Change;
    let mut s = Sockets { system: System::Linux, ip: 0x0a00_0001, ..Sockets::default() };
    let (sender, by_own, by_other) = (s.socket(Kind::Datagram), s.socket(Kind::Datagram), s.socket(Kind::Datagram));
    let (own, group) = (0x7f00_0001, Ip::Four(0xefff_0001));
    s.at(sender).local = Address { ip: Ip::Four(own), port: 7 };
    for (n, by) in [(by_own, own), (by_other, 0)] {
        s.at(n).local.port = 9;
        s.change_membership(n, Change::Join, group, by, Ip::default()).unwrap();
        s.at(n).options.insert(options::GROUPS_ALL, 0);
    }
    let to = Address { ip: group, port: 9 };
    let from = Address { ip: Ip::Four(own), port: 7 };
    assert_eq!(s.send(sender, Some(to), 1, 0), Ok((from, to)));
    assert_eq!(s.receivers_in_group(from, to, true), [by_own]);
}

/// As Linux 6.18 does with its usual settings (`tcp_tw_reuse` is 2), seen there with a range of 8 ports: a program that
/// connects again and again runs out of ports only if it has that many connections to one place at a time.
#[test]
fn on_linux_connections_to_other_places_share_a_port_and_a_resting_one_is_taken_again_after_a_second() {
    const SECOND: i64 = 1_000_000_000;
    let at = |port| Address { ip: Ip::Four(127 << 24 | 1), port };
    let mut s = Sockets::default();
    let (first, last) = s.system.ports();
    let connects = |s: &mut Sockets, to: u16, now: i64| {
        let n = s.socket(Kind::Stream);
        s.connect(n, Some(at(to)), now)?.unwrap_err();
        let own = s.at(n);
        (own.state, own.first) = (State::Connected, true);
        Ok::<_, Error>((n, own.local.port))
    };
    // All but eight of the ports rest from a connection to that place, so that the test has few sockets to go through.
    let local = Ip::Four(127 << 24 | 1);
    for port in first + 8..=last {
        let rest = Rest { until: 60 * SECOND, since: 0, reuse: false, local, remote: Some(at(80)) };
        s.resting.entry(port).or_default().push_back(rest);
    }
    let all: Vec<_> = (0..8).map(|_| connects(&mut s, 80, 0).unwrap()).collect();
    let ports: Vec<u16> = all.iter().map(|c| c.1).collect();
    assert_eq!(ports, (first..first + 8).collect::<Vec<_>>());
    assert_eq!(connects(&mut s, 80, 0), Err("EADDRNOTAVAIL"));
    // To another place each of them is free, and a port that a call asked for is as taken as before.
    s.next_port = first;
    let (other, port) = connects(&mut s, 81, 0).unwrap();
    assert_eq!(port, first);
    let asks = s.socket(Kind::Stream);
    assert_eq!(s.bind(asks, at(0), 0), Err("EADDRINUSE"));
    // Once they are closed the ports rest: for a second from the same place, and not at all from another.
    for (n, _) in all {
        s.close(n, 0, false);
    }
    s.close(other, 0, false);
    // The other side has answered each end.
    s.sockets.retain(|_, s| !s.orphan);
    assert_eq!(connects(&mut s, 80, SECOND - 1), Err("EADDRNOTAVAIL"));
    assert!(connects(&mut s, 82, SECOND - 1).is_ok());
    assert!(connects(&mut s, 80, SECOND).is_ok());
    // Between two machines it rests for its whole time.
    let away = Address { ip: Ip::Four(10 << 24 | 2), port: 80 };
    let mut s = Sockets { ip: 10 << 24 | 1, ..Sockets::default() };
    let n = s.socket(Kind::Stream);
    s.connect(n, Some(away), 0).unwrap().unwrap_err();
    let port = s.at(n).local.port;
    (s.at(n).state, s.at(n).first) = (State::Connected, true);
    s.close(n, 0, false);
    s.sockets.retain(|_, s| !s.orphan);
    s.next_port = port;
    let again = s.socket(Kind::Stream);
    s.connect(again, Some(away), 59 * SECOND).unwrap().unwrap_err();
    assert_ne!(s.at(again).local.port, port);
    s.next_port = port;
    let later = s.socket(Kind::Stream);
    s.connect(later, Some(away), 60 * SECOND).unwrap().unwrap_err();
    assert_eq!(s.at(later).local.port, port);
}
