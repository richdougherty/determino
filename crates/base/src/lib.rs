//! What the parts of determino's emulated world share, and what knows nothing of a world: no crate of determino's is below
//! this one. An inner part of [determino](https://github.com/richdougherty/determino), without promises about its interface.
#![forbid(unsafe_code)]

pub mod android;
pub mod clock;
pub mod converters;
pub mod crypto;
pub mod icu;
pub mod ip;
pub mod locales;
pub mod modules;
pub mod pieces;
pub mod places;
pub mod random;
pub mod shared;
pub mod sparse;
pub mod strict_math;
pub mod xml;
pub mod zip;
pub mod zones;
