# Guests for Android's runtime

Each `X.java` was compiled with `javac --release 11` and D8 (`--min-api 36`) to `X.jar`. `X.expected` is what it prints on a
real Android 17; that of `Channels` is determino's own, as its comment says. `tests/art.rs` runs them with the class library of an Android system, whose root is in `ART_HOME`.
