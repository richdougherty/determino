# Test key stores

`ec.p12` and `ed25519.p12` are throwaway key stores for tests. Each holds one self-signed certificate for
`CN=localhost`, and the store password is `changeit`. `SecureRandomTest` uses them for TLS handshakes. Nothing in them
is secret.
