use super::*;

/// This is how a macOS 26.6 listed them.
#[test]
fn a_macs_directory_is_listed_by_a_sum_over_each_name() {
    let real = ["apple", "two 2", "kiwi", "1one", "zebra", "e\u{301}", "_under", "Mango", "caf\u{e9}", "Banana"];
    let mut names = real;
    names.sort();
    names.sort_by_key(|n| apfs_order(n));
    assert_eq!(names, real);
}

/// As on ext4, where each disk has an order of its own.
#[test]
fn a_seed_gives_a_directory_of_linuxs_another_order() {
    let mut d = Disk::default();
    "abcdefgh".chars().for_each(|c| d.put(&format!("/{c}"), vec![]).unwrap());
    let root = Place::Node(ROOT);
    let sorted = d.listed(&root).unwrap();
    assert!(sorted.is_sorted());
    d.salt = 3;
    let mut other = d.listed(&root).unwrap();
    assert_ne!(other, sorted);
    other.sort();
    assert_eq!(other, sorted);
}

const PAGE: usize = 4;

/// The disk with these files, all safe.
fn disk(files: &[(&str, &[u8])]) -> Disk {
    let mut d = Disk::default();
    for (n, b) in files {
        d.put(n, b.to_vec()).unwrap();
    }
    d.with_ext4(PAGE);
    d
}

fn at(d: &Disk, path: &str) -> Option<Node> {
    match d.find(path) {
        Ok(Place::Node(n)) => Some(n),
        _ => None,
    }
}

fn shown(d: &Disk, paths: &[&str]) -> String {
    let one = |p: &&str| match at(d, p) {
        None => "-".to_string(),
        Some(n) => {
            let b = d.bytes(&Place::Node(n)).unwrap();
            format!("[{}]", b.iter().map(|b| b.to_string()).collect::<String>())
        }
    };
    paths.iter().map(one).collect::<Vec<_>>().join(" ")
}

/// Every way that the disk's own doings can come between a program's calls, and the power fail after any: what
/// these files are then. Each state is gone on from once.
fn after_power(start: Disk, calls: &[&dyn Fn(&mut Disk)], paths: &[&str]) -> BTreeSet<String> {
    let (mut out, mut seen) = (BTreeSet::new(), BTreeSet::new());
    let mut to_do = vec![(start, 0)];
    while let Some((d, done)) = to_do.pop() {
        if !seen.insert(serde_json::to_string(&(&d, done)).unwrap()) {
            continue;
        }
        let mut dark = d.clone();
        dark.power_fail();
        out.insert(shown(&dark, paths));
        if let Some(call) = calls.get(done) {
            let mut next = d.clone();
            call(&mut next);
            to_do.push((next, done + 1));
        }
        for o in d.pending_actions() {
            let mut next = d.clone();
            assert!(next.step_action(o));
            to_do.push((next, done));
        }
    }
    out
}

fn are(got: BTreeSet<String>, expected: &[&str]) {
    assert_eq!(got.iter().map(|s| s.as_str()).collect::<Vec<_>>(), {
        let mut e = expected.to_vec();
        e.sort();
        e
    });
}

fn new(path: &'static str) -> impl Fn(&mut Disk) {
    move |d| {
        d.make((ROOT, &path[1..]), false, 0o644, 0);
    }
}
fn write(path: &'static str, from: usize, bytes: &'static [u8]) -> impl Fn(&mut Disk) {
    move |d| d.write(at(d, path).unwrap(), from, bytes, 0)
}
fn resize(path: &'static str, size: usize) -> impl Fn(&mut Disk) {
    move |d| d.resize(at(d, path).unwrap(), size, 0)
}
fn sync(path: &'static str) -> impl Fn(&mut Disk) {
    move |d| d.sync(at(d, path).unwrap(), false)
}
fn rename(from: &'static str, to: &'static str) -> impl Fn(&mut Disk) {
    move |d| {
        d.rename((ROOT, &from[1..]), (ROOT, &to[1..]), 0).unwrap();
    }
}

/// The disk with these files, all safe, on btrfs.
fn on_btrfs(files: &[(&str, &[u8])]) -> Disk {
    let mut d = disk(files);
    d.ext4 = None;
    d.with_btrfs(PAGE);
    d
}

/// The same on APFS, with a drive that has a memory.
fn on_apfs(files: &[(&str, &[u8])]) -> Disk {
    let mut d = disk(files);
    d.ext4 = None;
    d.with_apfs(PAGE);
    d
}

fn folder(path: &'static str) -> impl Fn(&mut Disk) {
    move |d| {
        d.make((ROOT, &path[1..]), true, 0o755, 0);
    }
}

// The outcomes are those that failures of a real ext4's disk gave.

#[test]
fn a_page_that_the_drive_was_writing_is_old_and_new_by_sectors_after_a_failure() {
    let mut d = Disk::default();
    d.with_ext4(4096);
    let a = d.make((ROOT, "a"), false, 0o644, 0);
    d.write(a, 0, &[1; 5000], 0);
    assert!(!d.tear(a, 0, 0, 512), "a new page is there whole or not at all");
    d.full_sync(a);
    d.write(a, 0, &[2; 6000], 0);
    assert!(!d.tear(a, 0, 0, 100) && !d.tear(a, 0, 4096, 4608) && !d.tear(a, 2, 0, 512));
    assert!(d.tear(a, 0, 512, 1024) && d.tear(a, 1, 0, 1024));
    let after = |d: &Disk| {
        let mut dark = d.clone();
        dark.power_fail();
        let FileKind::File(b) = &dark.nodes[&at(&dark, "/a").unwrap()].what else { panic!() };
        b.to_vec()
    };
    // The new size isn't safe yet.
    let torn = [vec![1; 512], vec![2; 512], vec![1; 3072], vec![2; 904]].concat();
    assert_eq!(after(&d), torn);
    // It was in the middle of it, and goes on.
    assert!(d.step_action(BackgroundOp::Page(a, 0)));
    assert_eq!(after(&d)[..4096], [2; 4096]);
    assert!(!d.tear(a, 0, 0, 512));
}

#[test]
fn a_bit_that_rots_on_the_drive_is_read_so_and_outlasts_the_power() {
    let old: [(&str, &[u8]); 1] = [("/a", &[1, 2, 3, 4, 5])];
    let bytes = |d: &Disk| d.bytes(&d.find("/a").unwrap()).unwrap().to_vec();
    let mut sure = disk(&old);
    sure.ext4 = None;
    for mut d in [disk(&old), sure] {
        let a = at(&d, "/a").unwrap();
        assert!(!d.rot(a, 5, 0) && !d.rot(a, 0, 8) && !d.rot(ROOT, 0, 0) && !d.rot(99, 0, 0));
        assert!(d.rot(a, 4, 7) && d.rot(a, 1, 0));
        assert_eq!(bytes(&d), [1, 3, 3, 4, 0x85]);
        d.power_fail();
        assert_eq!(bytes(&d), [1, 3, 3, 4, 0x85]);
        // Twice is as it was.
        assert!(d.rot(a, 4, 7));
        assert_eq!(bytes(&d), [1, 3, 3, 4, 5]);
    }
    // A page that waits to be written isn't on the drive as programs read it.
    let mut d = disk(&old);
    let a = at(&d, "/a").unwrap();
    d.write(a, 0, &[9], 0);
    assert!(!d.rot(a, 0, 0) && d.rot(a, 4, 0));
    for mut other in [on_btrfs(&old), on_apfs(&old)] {
        assert!(!other.rot(a, 0, 0));
    }
}

#[test]
fn an_attribute_after_a_failure_is_as_safe_as_a_mode_and_goes_along_with_a_copy() {
    let old: [(&str, &[u8]); 1] = [("/a", &[1])];
    for mut d in [disk(&old), on_btrfs(&old), on_apfs(&old)] {
        let a = at(&d, "/a").unwrap();
        let has = |d: &Disk, name| d.nodes[&at(d, "/a").unwrap()].attribute(name).cloned();
        let after_power = |d: &Disk| {
            let mut dark = d.clone();
            dark.power_fail();
            has(&dark, "user.x")
        };
        d.set_attribute(a, "user.x", Some(vec![1])).unwrap();
        assert_eq!((has(&d, "user.x"), after_power(&d)), (Some(vec![1]), None));
        d.full_sync(a);
        assert_eq!(after_power(&d), Some(vec![1]));
        d.set_attribute(a, "user.x", None).unwrap();
        assert_eq!((has(&d, "user.x"), after_power(&d)), (None, Some(vec![1])));
        while let Some(o) = d.pending_actions().first() {
            d.step_action(*o);
        }
        assert_eq!(after_power(&d), None);
        d.set_attribute(a, "user.x", Some(vec![2])).unwrap();
        d.copy(a, (ROOT, "b"), 0);
        assert_eq!(d.nodes[&at(&d, "/b").unwrap()].attributes, [("user.x".to_string(), vec![2])]);
    }
}

#[test]
fn a_new_owner_can_be_lost_in_a_failure_and_a_new_file_has_its_own_from_the_first() {
    let (one, two) = (Owner { user: 1, group: 10 }, Owner { user: 2, group: 20 });
    let old: [(&str, &[u8]); 1] = [("/a", &[1])];
    for mut d in [disk(&old), on_btrfs(&old), on_apfs(&old)] {
        assert!(!serde_json::to_string(&d).unwrap().contains("owner"), "root's files say nothing of it");
        let a = at(&d, "/a").unwrap();
        let after_power = |d: &Disk, path: &str| {
            let mut dark = d.clone();
            dark.power_fail();
            at(&dark, path).map(|n| dark.nodes[&n].owner)
        };
        d.set_owner(a, one);
        assert_eq!((d.nodes[&a].owner, after_power(&d, "/a")), (one, Some(Owner::ROOT)));
        d.full_sync(a);
        assert_eq!(after_power(&d, "/a"), Some(one));
        d.user = two;
        d.make((ROOT, "b"), false, 0o644, 0);
        d.copy(a, (ROOT, "c"), 0);
        d.user = Owner::ROOT;
        d.copy(a, (ROOT, "d"), 0);
        let mut seen = BTreeSet::new();
        loop {
            seen.extend(["/b", "/c", "/d"].map(|p| (p, after_power(&d, p).map(|o| (o.user, o.group)))));
            let Some(o) = d.pending_actions().first().copied() else { break };
            d.step_action(o);
        }
        let all = [("/b", (2, 20)), ("/c", (2, 20)), ("/d", (1, 10))];
        let expected = all.iter().flat_map(|(p, o)| [(*p, None), (*p, Some(*o))]).collect();
        assert_eq!(seen, expected);
    }
}

/// The first that fits counts, though the next would let them: as in Linux's `acl_permission_check`.
#[test]
fn the_bits_are_the_owners_or_the_groups_or_those_of_others() {
    let mut d = Disk { user: Owner::first(System::Linux), ..Disk::default() };
    let n = d.make((ROOT, "a"), false, 0, 0);
    for (owner, group, mode, may) in
        [(1000, 0, 0o400, 4), (1000, 1000, 0o077, 0), (0, 1000, 0o640, 4), (0, 1000, 0o707, 0), (0, 0, 0o771, 1)]
    {
        d.set_owner(n, Owner { user: owner, group });
        d.set_mode(n, mode);
        assert_eq!([4, 2, 1].into_iter().filter(|w| d.lets(n, *w)).sum::<u32>(), may, "{owner}, {group}, {mode:o}");
    }
    // Root runs what anybody may, and reads and writes all.
    d.user = Owner::ROOT;
    d.set_mode(n, 0o001);
    assert!(d.lets(n, 7));
    d.set_mode(n, 0);
    assert!(d.lets(n, 6) && !d.lets(n, 1));
}

#[test]
fn a_new_file_on_a_mac_is_of_its_directorys_group() {
    let mut d = on_apfs(&[]);
    d.system = System::Mac;
    d.set_owner(ROOT, Owner { user: 0, group: 80 });
    d.user = Owner { user: 501, group: 20 };
    let n = d.make((ROOT, "b"), false, 0o644, 0);
    assert_eq!(d.nodes[&n].owner, Owner { user: 501, group: 80 });
}

/// As measured on a real ext4 with inodes of 256 bytes and blocks of 4096.
#[test]
fn ext4_has_room_for_so_many_bytes_of_attributes() {
    let most = |before: usize, name: &str| {
        let fits = |n: &usize| {
            let mut d = disk(&[("/a", &[])]);
            let a = at(&d, "/a").unwrap();
            if before > 0 {
                d.set_attribute(a, "user.one", Some(vec![1; before])).unwrap();
            }
            d.set_attribute(a, name, Some(vec![1; *n])).is_ok()
        };
        (1..5000).take_while(fits).last().unwrap()
    };
    let all =
        [(0, "user.big"), (0, "user.b"), (0, "user.biggerer"), (50, "user.big"), (200, "user.big"), (2000, "user.big")];
    assert_eq!(all.map(|(before, name)| most(before, name)), [4040, 4040, 4036, 4040, 3820, 2020]);
}

#[test]
fn a_new_file_after_a_failure_is_absent_or_empty_or_noughts_or_whole() {
    let got = after_power(disk(&[]), &[&new("/a"), &write("/a", 0, &[1, 2, 3])], &["/a"]);
    are(got, &["-", "[]", "[000]", "[123]"]);
}

#[test]
fn a_write_in_place_after_a_failure_is_old_or_new_page_by_page() {
    let got = after_power(disk(&[("/a", &[1; 8])]), &[&write("/a", 0, &[2; 8])], &["/a"]);
    are(got, &["[11111111]", "[11112222]", "[22221111]", "[22222222]"]);
}

#[test]
fn a_file_replaced_by_a_rename_after_a_failure_is_old_or_new_or_noughts_and_never_empty() {
    let calls: [&dyn Fn(&mut Disk); 3] = [&new("/b"), &write("/b", 0, &[2, 2, 2]), &rename("/b", "/a")];
    let got = after_power(disk(&[("/a", &[1, 1])]), &calls, &["/a"]);
    are(got, &["[000]", "[11]", "[222]"]);
    // Synced first, as careful programs do: old or new.
    let calls: [&dyn Fn(&mut Disk); 4] = [calls[0], calls[1], &sync("/b"), calls[2]];
    let got = after_power(disk(&[("/a", &[1, 1])]), &calls, &["/a"]);
    are(got, &["[11]", "[222]"]);
    // Onto a name that wasn't there it can be empty.
    let calls: [&dyn Fn(&mut Disk); 3] = [&new("/b"), &write("/b", 0, &[2, 2, 2]), &rename("/b", "/c")];
    let got = after_power(disk(&[]), &calls, &["/b", "/c"]);
    are(got, &["- -", "- []", "- [000]", "- [222]", "[000] -", "[222] -", "[] -"]);
}

#[test]
fn an_append_after_a_failure_can_end_with_its_first_page_or_in_noughts() {
    let got = after_power(disk(&[("/a", &[1, 1])]), &[&write("/a", 2, &[2, 2, 2])], &["/a"]);
    are(got, &["[11]", "[1122]", "[1100]", "[11222]", "[11002]", "[11220]", "[11000]"]);
}

#[test]
fn a_cut_after_a_failure_shows_no_old_bytes_past_its_new_end() {
    let calls: [&dyn Fn(&mut Disk); 2] = [&resize("/a", 1), &resize("/a", 7)];
    let got = after_power(disk(&[("/a", &[1; 7])]), &calls, &["/a"]);
    // The fourth never was cut by the journal, and the cleared end of its page had arrived already.
    are(got, &["[1111111]", "[1]", "[1000000]", "[1000111]"]);
}

#[test]
fn names_after_a_failure_are_those_of_one_moment_and_contents_are_not() {
    let got = after_power(disk(&[]), &[&new("/a"), &new("/b")], &["/a", "/b"]);
    are(got, &["- -", "[] -", "[] []"]);
    let got = after_power(disk(&[("/a", &[1])]), &[&write("/a", 0, &[2]), &new("/b")], &["/a", "/b"]);
    are(got, &["[1] -", "[2] -", "[1] []", "[2] []"]);
}

#[test]
fn what_is_written_into_a_hole_shows_only_with_the_names_made_before_it() {
    // Over what was there it needs no journal, and can be there without the name.
    let mut d = disk(&[("/a", &[])]);
    resize("/a", 4)(&mut d);
    d.sync(at(&d, "/a").unwrap(), false);
    let got = after_power(d, &[&new("/b"), &write("/a", 0, &[2; 4])], &["/a", "/b"]);
    are(got, &["[0000] -", "[0000] []", "[2222] []"]);
}

#[test]
fn what_was_synced_is_there_after_a_failure_and_takes_earlier_names_along() {
    let mut d = disk(&[]);
    for call in [&new("/x") as &dyn Fn(&mut Disk), &new("/a"), &write("/a", 0, &[1; 6]), &sync("/a")] {
        call(&mut d);
    }
    are(after_power(d, &[], &["/x", "/a"]), &["[] [111111]"]);
    // Written over in place: no name or size changes, and it is there all the same.
    let mut d = disk(&[("/a", &[1; 6])]);
    write("/a", 0, &[2; 6])(&mut d);
    sync("/a")(&mut d);
    are(after_power(d, &[], &["/a"]), &["[222222]"]);
    // fdatasync doesn't make safe that a name was taken away.
    let mut d = disk(&[("/a", &[1])]);
    let n = d.unlink((ROOT, "a"), false, 0).unwrap();
    d.write(n, 0, &[2], 0);
    d.sync(n, true);
    are(after_power(d, &[], &["/a"]), &["[2]", "-"]);
}

#[test]
fn all_that_a_power_cut_can_leave_now_is_told_at_once() {
    let calls: [&dyn Fn(&mut Disk); 7] = [
        &new("/a"),
        &write("/a", 0, &[1; 6]),
        &write("/b", 0, &[2; 6]),
        &resize("/b", 1),
        &write("/b", 3, &[3; 3]),
        &rename("/a", "/b"),
        &sync("/b"),
    ];
    let start: [(&str, &[u8]); 1] = [("/b", &[9; 6])];
    let steps = [disk(&start), on_btrfs(&start), on_apfs(&start)].map(|d| {
        calls.iter().scan(d, |d, call| {
            call(d);
            Some(d.clone())
        })
    });
    for (i, d) in steps.into_iter().flatten().enumerate() {
        let told = d.after_power_cuts("/", 10_000).unwrap();
        // As often as they are different, and the first is that where the disk did nothing more.
        let mut now = d.clone();
        now.power_fail();
        let one = |c: &Contents, p: &str| match c.get(p) {
            Some(Some(b)) => format!("[{}]", b.iter().map(|b| b.to_string()).collect::<String>()),
            _ => "-".to_string(),
        };
        let told: Vec<String> = told.iter().map(|c| format!("{} {}", one(c, "/a"), one(c, "/b"))).collect();
        assert_eq!(told[0], shown(&now, &["/a", "/b"]), "after call {i}");
        let set: BTreeSet<String> = told.iter().cloned().collect();
        assert_eq!((set.len(), set), (told.len(), after_power(d.clone(), &[], &["/a", "/b"])), "after call {i}");
        // Some of them are among them all, each once, and begin with the same.
        let (some, all) = (d.after_representative_power_cuts("/"), d.after_power_cuts("/", 10_000).unwrap());
        assert_eq!(some[0], all[0], "after call {i}");
        assert!(some.iter().enumerate().all(|(i, c)| all.contains(c) && !some[..i].contains(c)), "after call {i}");
    }
    // A file that is idle isn't copied with each state, unless it is asked for or can come back to the directory.
    let start: [(&str, &[u8]); 3] = [("/d/a", &[1; 6]), ("/e/b", &[2; 6]), ("/e/c", &[3; 6])];
    for mut d in [disk(&start), on_btrfs(&start)] {
        let (from, to) = (at(&d, "/d").unwrap(), at(&d, "/e").unwrap());
        d.rename((from, "a"), (to, "a"), 0).unwrap();
        let slim = d.without_idle_files("/d/");
        assert_eq!(shown(&slim, &["/e/a", "/e/b", "/e/c"]), "[111111] [] []");
        let back = Contents::from([("/d/a".to_string(), Some(vec![1; 6]))]);
        assert_eq!(d.after_power_cuts("/d", 10), Some(vec![back, Contents::new()]));
    }
    // Five new files of a page each: 3 to the fifth ways of being empty, noughts or whole, and not 5 orders of them all.
    let mut d = disk(&[]);
    for path in ["/1", "/2", "/3", "/4", "/5"] {
        new(path)(&mut d);
        write(path, 0, &[1])(&mut d);
    }
    assert_eq!(d.after_power_cuts("/", 1500).unwrap().iter().filter(|c| c.contains_key("/5")).count(), 243);
    let mut d = disk(&[("/b", &[9; 6])]);
    // It says so if it is too much.
    write("/b", 0, &[4; 6])(&mut d);
    assert_eq!(d.after_power_cuts("/", 1), None);
}

#[test]
fn of_a_large_write_some_of_the_states_after_a_power_cut_are_told() {
    // 40 pages of 4 bytes in the tests, written over: any of them can be old or new.
    let old: [(&str, &[u8]); 1] = [("/a", &[1; 160])];
    for (name, mut d) in [("ext4", disk(&old)), ("btrfs", on_btrfs(&old)), ("apfs", on_apfs(&old))] {
        write("/a", 0, &[2; 160])(&mut d);
        let some = d.after_representative_power_cuts("/");
        let new = |c: &Contents| c["/a"].as_ref().unwrap().chunks(4).filter(|page| *page == [2; 4]).count();
        let mut counts: Vec<usize> = some.iter().map(new).collect();
        assert_eq!(counts[0], 0, "{name}");
        assert_eq!(d.after_power_cuts("/", 1000), None, "{name}");
        counts.sort_unstable();
        // None and all; up to each page; only each; all but each. The first alone and all but the last are up to a page too.
        let mut expected: Vec<usize> = (0..=40).chain([1; 39]).chain([39; 39]).collect();
        expected.sort_unstable();
        assert_eq!(counts, expected, "{name}");
    }
    // A new file that is longer than what arrived: names and sizes without contents.
    let mut d = disk(&[]);
    new("/n")(&mut d);
    write("/n", 0, &[3; 40])(&mut d);
    let some = d.after_representative_power_cuts("/");
    let has = |b: Option<&[u8]>| some.iter().any(|c| c.get("/n").map(|f| f.as_deref().unwrap()) == b);
    assert!(has(None) && has(Some(&[])) && has(Some(&[0; 40])) && has(Some(&[3; 40])));
    let mut but_one = [3; 40];
    but_one[8..12].fill(0);
    assert!(has(Some(&but_one)));
}

#[test]
fn a_cut_file_is_sent_off_by_its_last_close() {
    let mut d = disk(&[("/a", &[1])]);
    resize("/a", 0)(&mut d);
    write("/a", 0, &[2])(&mut d);
    assert!(d.pending_actions().iter().any(|o| matches!(o, BackgroundOp::Send(_))));
    d.sends_if_cut(at(&d, "/a").unwrap());
    assert!(!d.pending_actions().iter().any(|o| matches!(o, BackgroundOp::Send(_))));
}

/// The kernel marks a file that is opened anew, also if it was empty already.
#[test]
fn an_empty_file_that_is_cut_again_is_sent_off_by_a_close() {
    let mut d = disk(&[("/a", &[])]);
    resize("/a", 0)(&mut d);
    write("/a", 0, &[2])(&mut d);
    d.sends_if_cut(at(&d, "/a").unwrap());
    assert!(!d.pending_actions().iter().any(|o| matches!(o, BackgroundOp::Send(_))));
}

/// What was read back after a failed sync is no sign that it's on the drive.
#[test]
fn a_page_that_was_refused_is_the_drives_again_once_it_is_evicted() {
    let mut d = Disk::default();
    d.put("/f", vec![b'o'; 5000]).unwrap();
    d.with_ext4(4096);
    let n = at(&d, "/f").unwrap();
    assert_eq!(d.evict(n, 0), None);
    d.write(n, 0, &[b'n'; 3], 1);
    d.write(n, 4096, &[b'n'; 3], 1);
    assert_eq!(d.evict(n, 0), None, "it still waits");
    assert!(d.fail_next_write(n, 0));
    for p in [0, 1] {
        assert!(d.step_action(BackgroundOp::Page(n, p)));
    }
    assert_eq!(&d.bytes(&Place::Node(n)).unwrap()[..4], b"nnno");
    assert_eq!(d.evict(n, 1), None, "the drive has it");
    assert_eq!(d.evict(n, 0), Some((0, vec![b'o'; 4096])));
    assert_eq!(&d.bytes(&Place::Node(n)).unwrap()[..4], b"oooo");
    assert_eq!(d.evict(n, 0), None);
}

/// A program may go by the time after it starts again.
#[test]
fn a_sync_makes_a_files_time_safe_with_its_contents() {
    let old: [(&str, &[u8]); 1] = [("/a", &[1])];
    for (mut d, contents_only, is_safe) in [
        (disk(&old), false, true),
        (disk(&old), true, false),
        (on_btrfs(&old), false, true),
        (on_apfs(&old), false, true),
    ] {
        let n = at(&d, "/a").unwrap();
        d.write(n, 0, &[2], 7);
        d.set_time(n, 9);
        match contents_only {
            true => d.sync(n, true),
            false => d.full_sync(n),
        }
        d.power_fail();
        assert_eq!(shown(&d, &["/a"]), "[2]");
        assert_eq!(d.nodes[&n].changed == 9, is_safe);
    }
}

/// Else a program that makes files and deletes them would need more and more.
#[test]
fn what_is_safe_of_a_deleted_file_goes_with_its_last_name() {
    let mut d = disk(&[("/a", &[1]), ("/b", &[2])]);
    let a = at(&d, "/a").unwrap();
    d.unlink((ROOT, "a"), false, 0).unwrap();
    d.release_inode(a);
    let has = |d: &Disk, n| d.ext4.as_ref().unwrap().files.contains_key(&n);
    assert!(has(&d, a));
    while d.step_action(BackgroundOp::Commit) {}
    assert!(!has(&d, a) && !d.ext4.as_ref().unwrap().blocks.contains_key(&a));
    // So does what a rename takes the name of.
    let b = at(&d, "/b").unwrap();
    d.put("/c", vec![3]).unwrap();
    d.rename((ROOT, "c"), (ROOT, "b"), 0).unwrap();
    d.release_inode(b);
    while d.step_action(BackgroundOp::Commit) {}
    assert!(!has(&d, b));
    d.power_fail();
    assert_eq!(shown(&d, &["/a", "/b", "/c"]), "- [3] -");
}

#[test]
fn a_file_that_is_put_there_is_safe_and_makes_no_other_so() {
    let old: [(&str, &[u8]); 1] = [("/a", &[1])];
    for mut d in [disk(&old), on_btrfs(&old), on_apfs(&old)] {
        write("/a", 0, &[2])(&mut d);
        d.put("/d/b", vec![3]).unwrap();
        d.power_fail();
        assert_eq!(shown(&d, &["/a", "/d/b"]), "[1] [3]");
    }
}

#[test]
fn paths_and_names_go_wrong_as_posix_says() {
    let mut d = disk(&[("/d/f", &[1]), ("/e/g/h", &[2])]);
    assert_eq!(d.find("/d/../d/./f"), d.find("//d/f"));
    assert_eq!(d.canonicalize("/d/../e//g/."), Ok("/e/g".into()));
    assert_eq!(d.find("/nope/f"), Err("ENOENT"));
    assert_eq!(d.find("/d/f/x"), Err("ENOTDIR"));
    assert_eq!(d.find("/d/f/"), Err("ENOTDIR"));
    let (dir, e) = (at(&d, "/d").unwrap(), at(&d, "/e").unwrap());
    assert_eq!(d.unlink((ROOT, "d"), false, 0), Err("EISDIR"));
    assert_eq!(d.unlink((ROOT, "d"), true, 0), Err("ENOTEMPTY"));
    assert_eq!(d.unlink((dir, "f"), true, 0), Err("ENOTDIR"));
    assert_eq!(d.rename((ROOT, "e"), (at(&d, "/e/g").unwrap(), "e"), 0), Err("EINVAL"));
    assert_eq!(d.rename((ROOT, "d"), (e, "g"), 0), Err("ENOTEMPTY"));
    assert_eq!(d.rename((dir, "f"), (ROOT, "e"), 0), Err("EISDIR"));
}

/// 24 programs of a few calls, and what a failure right after left on a real btrfs, Linux 6.18, that had written nothing
/// by itself. Pages here have 4 bytes, not 4096.
#[test]
fn what_fsync_makes_safe_on_btrfs_is_what_a_real_one_did() {
    type Call = Box<dyn Fn(&mut Disk)>;
    const OLD: &[u8] = &[1; 10];
    const NEW: &[u8] = &[2; 10];
    fn is(path: &'static str, bytes: &'static [u8]) -> Vec<Call> {
        vec![Box::new(new(path)), Box::new(write(path, 0, bytes))]
    }
    fn synced(path: &'static str, bytes: &'static [u8]) -> Vec<Call> {
        let mut all = is(path, bytes);
        all.push(Box::new(sync(path)));
        all
    }
    fn one(call: impl Fn(&mut Disk) + 'static) -> Vec<Call> {
        vec![Box::new(call)]
    }
    let all = || one(|d: &mut Disk| while d.pending_actions().first().is_some_and(|o| d.step_action(*o)) {});
    let within = |d: &Disk, folder: &str| at(d, folder).unwrap();
    let root = || one(|d: &mut Disk| d.sync(ROOT, false));
    let other = || synced("/other", &[9]);
    let rm = || one(|d: &mut Disk| assert!(d.unlink((ROOT, "old"), false, 0).is_ok()));
    let mv = |a, b| one(rename(a, b));
    let cut = |n| one(resize("/old", n));
    let in_folder = move |d: &mut Disk| {
        let f = within(d, "/folder");
        d.make((f, "new"), false, 0o644, 0);
        d.write(at(d, "/folder/new").unwrap(), 0, NEW, 0);
    };
    let a_and_b = move |d: &mut Disk| {
        let (a, b) = (within(d, "/a"), within(d, "/b"));
        d.rename((ROOT, "old"), (a, "new"), 0).unwrap();
        let x = d.make((b, "x"), false, 0o644, 0);
        d.write(x, 0, &[8], 0);
        d.sync(x, false);
        d.sync(b, false);
    };
    let cases: Vec<(&str, Vec<Vec<Call>>, &str)> = vec![
        ("cut, other synced", vec![cut(1), other()], "old:1111111111"),
        ("cut, synced", vec![cut(1), one(sync("/old"))], "old:1"),
        ("cut, unchanged synced", vec![is("/kept", &[8]), all(), cut(1), one(sync("/kept"))], "kept:8 old:1111111111"),
        ("changed, cut, changed synced", vec![is("/kept", &[8]), cut(1), one(sync("/kept"))], "kept:8 old:1111111111"),
        ("cut twice, synced between", vec![cut(5), one(sync("/old")), cut(1), other()], "old:11111"),
        ("new, folder synced", vec![is("/new", NEW), root()], "new: old:1111111111"),
        ("moved aside, new synced", vec![mv("/old", "/aside"), synced("/old", NEW)], "aside:1111111111 old:2222222222"),
        (
            "linked, synced",
            vec![one(|d: &mut Disk| d.link(at(d, "/old").unwrap(), (ROOT, "link"), 0).unwrap()), one(sync("/old"))],
            "link:1111111111 old:1111111111",
        ),
        ("new, other synced", vec![is("/new", NEW), other()], "old:1111111111"),
        ("new, synced", vec![synced("/new", NEW)], "new:2222222222 old:1111111111"),
        (
            "new in new folder, synced",
            vec![one(folder("/folder")), one(in_folder), one(sync("/folder/new"))],
            "folder/ folder/new:2222222222 old:1111111111",
        ),
        ("longer, other synced", vec![one(write("/old", 10, NEW)), other()], "old:1111111111"),
        ("longer, synced", vec![one(write("/old", 10, NEW)), one(sync("/old"))], "old:11111111112222222222"),
        ("over, other synced", vec![one(write("/old", 0, NEW)), other()], "old:1111111111"),
        ("synced, renamed", vec![synced("/part", NEW), mv("/part", "/old")], "old:1111111111 part:2222222222"),
        ("synced, renamed, other synced", vec![synced("/part", NEW), mv("/part", "/old"), other()], "old:2222222222"),
        ("synced, renamed, folder synced", vec![synced("/part", NEW), mv("/part", "/old"), root()], "old:2222222222"),
        ("renamed, other synced", vec![is("/part", NEW), mv("/part", "/old"), other()], "old:1111111111"),
        ("renamed, folder synced", vec![is("/part", NEW), mv("/part", "/old"), root()], "old:"),
        ("renamed away, other synced", vec![mv("/old", "/new"), other()], "old:1111111111"),
        ("deleted, other synced", vec![rm(), other()], "old:1111111111"),
        ("deleted, folder synced", vec![rm(), root()], ""),
        (
            "two renames, folder of the second synced",
            vec![one(folder("/a")), one(folder("/b")), all(), one(a_and_b)],
            "a/ b/ b/x:8 old:1111111111",
        ),
    ];
    for (name, calls, expected) in cases {
        let mut d = on_btrfs(&[("/old", OLD)]);
        calls.iter().flatten().for_each(|c| c(&mut d));
        d.power_fail();
        let one = |(path, _, f): (String, Node, &File)| match &f.what {
            FileKind::File(b) => format!("{}:{}", &path[1..], b.iter().map(|b| b.to_string()).collect::<String>()),
            FileKind::Directory(_) => format!("{}/", &path[1..]),
        };
        let there = d.all().into_iter().filter(|f| !["/", "/other", "/tmp"].contains(&&*f.0)).map(one);
        assert_eq!(there.collect::<Vec<_>>().join(" "), expected, "{name}");
    }
}

/// By the source, not seen: whatever arrives brings the size that the file has by then, so what lies between may be
/// missing.
#[test]
fn a_file_on_btrfs_after_a_failure_can_have_noughts_where_a_page_had_not_arrived() {
    let got = after_power(on_btrfs(&[]), &[&new("/a"), &write("/a", 0, &[1, 2, 3])], &["/a"]);
    are(got, &["-", "[]", "[123]"]);
    let got = after_power(on_btrfs(&[]), &[&new("/a"), &write("/a", 0, &[1, 1, 1, 1, 2])], &["/a"]);
    are(got, &["-", "[]", "[11110]", "[00002]", "[11112]"]);
}

/// Seen on a real one: a commit tells of the new length, and the page with its cleared end arrives later. ext4 has it arrive first.
#[test]
fn what_was_cut_off_within_a_page_on_btrfs_can_be_there_after_a_failure_if_the_file_grew_again() {
    let calls: [&dyn Fn(&mut Disk); 2] = [&resize("/a", 1), &resize("/a", 7)];
    let got = after_power(on_btrfs(&[("/a", &[1; 7])]), &calls, &["/a"]);
    are(got, &["[1111111]", "[1]", "[1111000]", "[1000000]"]);
}

#[test]
fn on_a_mac_fsync_between_two_writes_doesnt_keep_them_in_order_and_a_full_sync_does() {
    let old: [(&str, &[u8]); 2] = [("/a", &[1]), ("/b", &[1])];
    let full = |d: &mut Disk| d.full_sync(at(d, "/a").unwrap());
    let calls: [&dyn Fn(&mut Disk); 3] = [&write("/a", 0, &[2]), &sync("/a"), &write("/b", 0, &[2])];
    let got = after_power(on_apfs(&old), &calls, &["/a", "/b"]);
    are(got, &["[1] [1]", "[1] [2]", "[2] [1]", "[2] [2]"]);
    let got = after_power(on_apfs(&old), &[calls[0], &full, calls[2]], &["/a", "/b"]);
    are(got, &["[1] [1]", "[2] [1]", "[2] [2]"]);
    // The drive writes all that it has, of any file.
    let mut d = on_apfs(&old);
    [calls[0], calls[1]].iter().for_each(|c| c(&mut d));
    d.full_sync(at(&d, "/b").unwrap());
    d.power_fail();
    assert_eq!(shown(&d, &["/a"]), "[2]");
}

/// Seen when a macOS 26 was killed: with a sync after each record files had an older size, or none.
#[test]
fn on_a_mac_what_was_added_to_a_file_and_synced_is_lost_until_the_disk_saves_its_size() {
    let mut d = on_apfs(&[("/a", &[1])]);
    write("/a", 1, &[2])(&mut d);
    sync("/a")(&mut d);
    let drive = |d: &mut Disk| {
        while let Some(o) = d.pending_actions().into_iter().find(|o| matches!(o, BackgroundOp::Written(_))) {
            d.step_action(o);
        }
    };
    drive(&mut d);
    let mut dark = d.clone();
    dark.power_fail();
    assert_eq!(shown(&dark, &["/a"]), "[1]");
    assert!(d.step_action(BackgroundOp::Commit));
    drive(&mut d);
    d.power_fail();
    assert_eq!(shown(&d, &["/a"]), "[12]");
}

#[test]
fn on_a_mac_names_after_a_failure_are_those_of_one_moment_and_pages_come_one_by_one() {
    let calls: [&dyn Fn(&mut Disk); 4] = [&new("/b"), &write("/b", 0, &[2, 2]), &sync("/b"), &rename("/b", "/a")];
    let got = after_power(on_apfs(&[("/a", &[1])]), &calls, &["/a", "/b"]);
    // The last: the drive has the new name, and not yet what it was given before it.
    are(got, &["[1] -", "[1] []", "[1] [00]", "[1] [22]", "[22] -", "[00] -"]);
    let got = after_power(on_apfs(&[("/a", &[1; 8])]), &[&write("/a", 0, &[2; 8])], &["/a"]);
    are(got, &["[11111111]", "[11112222]", "[22221111]", "[22222222]"]);
}

#[test]
fn on_a_mac_what_was_cut_off_doesnt_come_back_and_a_copy_is_as_safe_as_what_it_was_made_of() {
    let calls: [&dyn Fn(&mut Disk); 2] = [&resize("/a", 2), &resize("/a", 6)];
    let got = after_power(on_apfs(&[("/a", &[1; 6])]), &calls, &["/a"]);
    are(got, &["[111111]", "[11]", "[00]", "[110000]", "[000000]"]);
    let copy = |d: &mut Disk| d.copy(at(d, "/a").unwrap(), (ROOT, "b"), 0);
    let got = after_power(on_apfs(&[("/a", &[1])]), &[&copy, &write("/a", 0, &[2])], &["/a", "/b"]);
    are(got, &["[1] -", "[1] [1]", "[2] [1]", "[0] [1]"]);
}

#[test]
fn on_a_mac_a_name_in_other_letters_is_the_same_and_the_first_stays() {
    let mut d = Disk { system: System::Mac, ..Disk::default() };
    d.put("/Abc", vec![1]).unwrap();
    d.put("/aBC", vec![2]).unwrap();
    assert_eq!(
        (d.names(&Place::Node(ROOT)).unwrap(), d.canonicalize("/ABC/").is_err()),
        (vec!["Abc".into(), "tmp".into()], true)
    );
    assert_eq!((shown(&d, &["/abc"]), d.canonicalize("/abc").unwrap()), ("[2]".into(), "/Abc".into()));
    // Only another way to write it: the file gets it.
    d.rename((ROOT, "abc"), (ROOT, "abC"), 0).unwrap();
    assert_eq!(d.canonicalize("/ABC").unwrap(), "/abC");
    let n = at(&d, "/abc").unwrap();
    assert_eq!(d.unlink((ROOT, "ABC"), false, 0), Ok(n));
    assert_eq!(d.find("/abC"), Err("ENOENT"));
}

/// 128 that take two units each are one too many. The limit on Linux is one of bytes.
#[test]
fn a_mac_counts_a_names_units_of_utf_16() {
    let finds = |system, name: String| Disk { system, ..Disk::default() }.find(&format!("/{name}")).unwrap_err();
    for (letters, answer) in
        [("😀".repeat(127), "ENOENT"), ("😀".repeat(128), "ENAMETOOLONG"), ("é".repeat(255), "ENOENT")]
    {
        assert_eq!(finds(System::Mac, letters), answer);
    }
    assert_eq!(finds(System::Linux, "é".repeat(128)), "ENAMETOOLONG");
}

/// Unlike a file's contents, which can be missing where its name is safe.
#[test]
fn after_a_power_cut_a_link_is_whole_or_not_there() {
    for with in [Disk::with_ext4, Disk::with_btrfs, Disk::with_apfs] {
        let mut d = Disk::default();
        d.put("/d/f", vec![1]).unwrap();
        with(&mut d, PAGE);
        let folder = at(&d, "/d").unwrap();
        // More than a page.
        d.make_link((folder, "link"), "/d/../d/f", 0);
        let is_there = |left: &Contents| left.get("/d/link").cloned();
        let mut left: Vec<_> = d.after_power_cuts("/d", 1000).unwrap().iter().map(is_there).collect();
        left.sort();
        left.dedup();
        assert_eq!(left, [None, Some(Some(b"/d/../d/f".to_vec()))]);
        d.full_sync(folder);
        d.power_fail();
        assert_eq!(
            is_there(&d.after_power_cuts("/d", 1).unwrap()[0]),
            left[1],
            "{:?} {:?}",
            d.ext4.is_some(),
            d.btrfs.is_some()
        );
        assert_eq!(shown(&d, &["/d/link"]), "[1]");
        assert!(matches!(d.find_nofollow("/d/link"), Ok(Place::Node(n)) if d.is_link(n)));
    }
}

#[test]
fn a_sockets_name_stays_one_when_its_mode_is_changed() {
    let mut d = Disk::default();
    let n = d.make((ROOT, "s"), false, 0o140755, 0);
    d.set_mode(n, 0o600);
    assert_eq!(d.nodes[&n].mode, 0o140600);
}

/// A Windows Server 2025 gave these names, and opened files by them. That a file goes by it too is by Microsoft's pages.
#[test]
fn a_file_on_windows_has_a_short_name_too() {
    let mut d = Disk { system: System::Windows, ..Disk::default() };
    d.put("/longer-name.html", vec![1]).unwrap();
    d.put("/longer-name2.html", vec![2]).unwrap();
    assert_eq!(shown(&d, &["/longer~1.htm", "/LONGER~2.HTM", "/LONGER~3.HTM"]), "[1] [2] -");
    assert_eq!(d.stored_name(ROOT, "LONGER~2.HTM"), "longer-name2.html");
    d.unlink((ROOT, "LONGER~2.HTM"), false, 0).unwrap();
    assert_eq!(d.find("/longer-name2.html"), Err("ENOENT"));
    // Nobody else has them.
    d.system = System::Mac;
    assert_eq!(d.find("/LONGER~1.HTM"), Err("ENOENT"));
}
