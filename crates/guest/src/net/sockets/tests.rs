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
