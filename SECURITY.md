# Security

A program on an emulated machine has no way to the computer it runs on: no file, socket or process of it. This hasn't been reviewed as a security boundary, though, so don't rely on it for hostile code.

Random numbers in a world are the same in each run, `SecureRandom`'s too. Never keep a key or a password that was made there.

## Reporting a vulnerability in determino

Please don't open a public issue. Use "Report a vulnerability" on the repository's Security tab, which only the maintainers can read. Fixes go into the latest version.

## Vulnerabilities that you find in other software

Report them to that project privately, by its own security policy, before you publish the test or its script.
