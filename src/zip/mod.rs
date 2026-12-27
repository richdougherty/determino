//! What the native methods of `java.util.zip` do. Simple: each call is one step, that reads all of its input; what it
//! made is then stored byte by byte.

pub mod deflate;
pub mod inflate;
