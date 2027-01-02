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
    s.at(all[1]).options.insert(options::GROUPS_HOPS, 0);
    assert_eq!(s.reaches(all[1], from, group), (true, false));
    s.at(all[1]).options.insert(options::GROUPS_BY, 0x7f00_0001);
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
