//! SLH-DSA-SHA2-128s (FIPS 205): signatures that rest on nothing but SHA-256.

use crate::crypto::digests::{hmac, Kind, Sum};

const N: usize = 16;
/// Trees above each other, and how high each is.
const LAYERS: usize = 7;
const HEIGHT: usize = 9;
/// The trees for what is signed, and how high they are.
const TREES: usize = 14;
const LOW: usize = 12;
/// The chains of a one-time key, and their steps.
const CHAINS: usize = 35;
const STEPS: u32 = 15;

pub const PUBLIC: usize = 2 * N;
pub const SECRET: usize = 4 * N;
pub const SIGNATURE: usize = N * (1 + TREES * (LOW + 1) + LAYERS * (CHAINS + HEIGHT));

type Node = [u8; N];

/// Where in all of it a sum is made: the layer, the tree, what for, and three numbers more.
#[derive(Clone, Copy)]
struct Place {
    layer: usize,
    tree: u64,
    what: u8,
    of: [u32; 3],
}

const CHAIN: u8 = 0;
const KEY: u8 = 1;
const TREE: u8 = 2;
const FOREST: u8 = 3;
const ROOTS: u8 = 4;
const SECRETS: u8 = 5;
const LEAVES: u8 = 6;

/// Sums that all begin with the public seed.
struct Sums(Sum);

impl Sums {
    fn new(seed: &[u8]) -> Sums {
        let mut sum = Sum::new(Kind::Sha256);
        sum.adds(seed);
        sum.adds(&[0; 64 - N]);
        Sums(sum)
    }

    fn of(&self, at: Place, parts: &[&[u8]]) -> Node {
        let mut sum = self.0.clone();
        let numbers: Vec<u8> = at.of.iter().flat_map(|n| n.to_be_bytes()).collect();
        sum.adds(&[&[at.layer as u8][..], &at.tree.to_be_bytes(), &[at.what], &numbers].concat());
        parts.iter().for_each(|p| sum.adds(p));
        sum.ends()[..N].try_into().expect("more than that")
    }

    /// A chain from one step to another.
    fn chain(&self, at: Place, chain: usize, mut node: Node, steps: std::ops::Range<u32>) -> Node {
        for step in steps {
            node = self.of(Place { what: CHAIN, of: [at.of[0], chain as u32, step], ..at }, &[&node]);
        }
        node
    }

    fn secret(&self, secret: &[u8], at: Place, chain: usize) -> Node {
        self.of(Place { what: SECRETS, of: [at.of[0], chain as u32, 0], ..at }, &[secret])
    }

    fn key(&self, at: Place, ends: &[Node]) -> Node {
        self.of(Place { what: KEY, of: [at.of[0], 0, 0], ..at }, &[&ends.concat()])
    }

    /// All nodes of a tree, from its leaves on. `from`: how many leaves of other trees are before.
    fn tree(&self, at: Place, from: u32, leaves: Vec<Node>) -> Vec<Vec<Node>> {
        let mut all = vec![leaves];
        while let Some(two) = all.last().filter(|l| l.len() > 1) {
            let high = all.len() as u32;
            let next = two.chunks_exact(2).zip(from >> high..).map(|(two, n)| {
                self.of(Place { of: [if at.what == TREE { 0 } else { at.of[0] }, high, n], ..at }, &[&two[0], &two[1]])
            });
            all.push(next.collect());
        }
        all
    }

    /// From a leaf and what stands beside its way up, the root.
    fn root(&self, at: Place, mut n: u32, mut node: Node, beside: &[u8]) -> Node {
        for (high, other) in (1..).zip(beside.chunks_exact(N)) {
            let (one, two) = if n & 1 == 0 { (&node[..], other) } else { (other, &node[..]) };
            n >>= 1;
            node = self.of(Place { of: [if at.what == TREE { 0 } else { at.of[0] }, high, n], ..at }, &[one, two]);
        }
        node
    }

    /// A whole tree of one-time keys.
    fn keys(&self, secret: &[u8], layer: usize, tree: u64) -> Vec<Vec<Node>> {
        let leaf = |n: u32| {
            let at = Place { layer, tree, what: KEY, of: [n, 0, 0] };
            let end = |i| self.chain(at, i, self.secret(secret, at, i), 0..STEPS);
            self.key(at, &(0..CHAINS).map(end).collect::<Vec<_>>())
        };
        let at = Place { layer, tree, what: TREE, of: [0; 3] };
        self.tree(at, 0, (0..1 << HEIGHT).map(leaf).collect())
    }
}

/// How far each chain goes for this.
fn steps(text: &Node) -> Vec<u32> {
    let mut all: Vec<u32> = text.iter().flat_map(|b| [(b >> 4) as u32, (b & 15) as u32]).collect();
    let left: u32 = all.iter().map(|n| STEPS - n).sum();
    all.extend([left >> 8 & 15, left >> 4 & 15, left & 15]);
    all
}

/// What of the text says which keys are used: a number for each low tree, which tree, and which leaf of that.
fn chosen(parts: [&[u8]; 3], text: &[&[u8]]) -> (Vec<u32>, u64, u32) {
    let [once, seed, root] = parts;
    let inner = Kind::Sha256.of(&[&[once, seed, root], text].concat().concat());
    let all = Kind::Sha256.of(&[once, seed, &inner, &[0; 4]].concat());
    let bit = |n: usize| (all[n / 8] >> (7 - n % 8) & 1) as u32;
    let low = (0..TREES).map(|t| (0..LOW).fold(0, |all, b| all << 1 | bit(t * LOW + b))).collect();
    let tree = all[21..28].iter().fold(0, |all, b| all << 8 | *b as u64) & ((1 << 54) - 1);
    let leaf = (all[28] as u32) << 8 | all[29] as u32;
    (low, tree, leaf & ((1 << HEIGHT) - 1))
}

fn of_forest(tree: u64, leaf: u32, what: u8) -> Place {
    Place { layer: 0, tree, what, of: [leaf, 0, 0] }
}

/// From 48 bytes by chance: the key that is kept, of which the last half is the public one.
pub fn key(seed: &[u8]) -> Vec<u8> {
    let tree = Sums::new(&seed[2 * N..3 * N]).keys(&seed[..N], LAYERS - 1, 0);
    [&seed[..3 * N], &tree[HEIGHT][0]].concat()
}

/// The text goes with what stands before it. `by_chance`: 16 bytes.
pub fn signs(key: &[u8], text: &[&[u8]], by_chance: &[u8]) -> Vec<u8> {
    let [secret, other, seed, root] = [0, 1, 2, 3].map(|i| &key[i * N..][..N]);
    let sums = Sums::new(seed);
    let once = &hmac(Kind::Sha256, other, &[&[by_chance], text].concat())[..N];
    let (low, mut tree, mut leaf) = chosen([once, seed, root], text);
    let mut out = once.to_vec();
    let at = of_forest(tree, leaf, FOREST);
    let mut roots = vec![];
    for (i, n) in (0..).zip(low) {
        let from = i << LOW;
        let kept = |n: u32| sums.of(Place { what: LEAVES, of: [leaf, 0, from + n], ..at }, &[secret]);
        let leaves = (0..1 << LOW).map(|n| sums.of(Place { of: [leaf, 0, from + n], ..at }, &[&kept(n)])).collect();
        let all = sums.tree(at, from, leaves);
        out.extend(kept(n));
        (0..LOW).for_each(|high| out.extend(all[high][(n >> high ^ 1) as usize]));
        roots.extend(all[LOW][0]);
    }
    let mut node = sums.of(Place { what: ROOTS, ..at }, &[&roots]);
    for layer in 0..LAYERS {
        let at = Place { layer, tree, what: KEY, of: [leaf, 0, 0] };
        for (i, n) in steps(&node).into_iter().enumerate() {
            out.extend(sums.chain(at, i, sums.secret(secret, at, i), 0..n));
        }
        let all = sums.keys(secret, layer, tree);
        (0..HEIGHT).for_each(|high| out.extend(all[high][(leaf >> high ^ 1) as usize]));
        node = all[HEIGHT][0];
        (leaf, tree) = (tree as u32 & ((1 << HEIGHT) - 1), tree >> HEIGHT);
    }
    out
}

pub fn verifies(public: &[u8], text: &[&[u8]], signature: &[u8]) -> bool {
    if signature.len() != SIGNATURE || public.len() != PUBLIC {
        return false;
    }
    let (seed, root) = public.split_at(N);
    let (once, mut rest) = signature.split_at(N);
    let sums = Sums::new(seed);
    let (low, mut tree, mut leaf) = chosen([once, seed, root], text);
    let at = of_forest(tree, leaf, FOREST);
    let mut roots = vec![];
    for (i, n) in (0..).zip(low) {
        let (one, others) = rest.split_at(N * (LOW + 1));
        rest = others;
        let n = (i << LOW) + n;
        let node = sums.of(Place { of: [leaf, 0, n], ..at }, &[&one[..N]]);
        roots.extend(sums.root(at, n, node, &one[N..]));
    }
    let mut node = sums.of(Place { what: ROOTS, ..at }, &[&roots]);
    for (layer, one) in rest.chunks_exact(N * (CHAINS + HEIGHT)).enumerate() {
        let at = Place { layer, tree, what: KEY, of: [leaf, 0, 0] };
        let (chains, beside) = one.split_at(N * CHAINS);
        let begins = steps(&node).into_iter().zip(chains.chunks_exact(N)).enumerate();
        let ends = begins.map(|(i, (n, c))| sums.chain(at, i, c.try_into().expect("as many"), n..STEPS));
        let key = sums.key(at, &ends.collect::<Vec<_>>());
        node = sums.root(Place { what: TREE, ..at }, leaf, key, beside);
        (leaf, tree) = (tree as u32 & ((1 << HEIGHT) - 1), tree >> HEIGHT);
    }
    node == root
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_signature_fits_its_text_and_key() {
        let seed: Vec<u8> = (0..48).collect();
        let key = key(&seed);
        let text: [&[u8]; 2] = [&[0, 0], b"text"];
        let made = signs(&key, &text, &[7; 16]);
        assert_eq!(made.len(), SIGNATURE);
        assert!(verifies(&key[32..], &text, &made));
        assert!(!verifies(&key[32..], &[&[0, 0], b"test"], &made));
        for at in [0, 100, 4000, SIGNATURE - 1] {
            let mut other = made.clone();
            other[at] ^= 1;
            assert!(!verifies(&key[32..], &text, &other), "{at}");
        }
    }

    /// A key and what BoringSSL signed with it: "a text", and the digest 0, 1, 2… of SHA-384 in place of a text.
    #[test]
    fn what_another_library_signed_is_right() {
        let bytes = |h: &str| -> Vec<u8> {
            (0..h.len() / 2).map(|i| u8::from_str_radix(&h[2 * i..2 * i + 2], 16).expect("hex")).collect()
        };
        let all: Vec<_> = include_str!("slhdsa.txt").split_whitespace().map(bytes).collect();
        let (public, digest) = (&all[0][32..], (0..48).collect::<Vec<u8>>());
        assert_eq!(key(&all[0][..48]), all[0]);
        assert!(verifies(public, &[&[0, 0], b"a text"], &all[1]));
        let name = [6, 9, 0x60, 0x86, 0x48, 1, 0x65, 3, 4, 2, 2];
        assert!(verifies(public, &[&[1, 0], &name, &digest], &all[2]));
    }
}
