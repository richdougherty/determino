# Security

**The sandbox isn't a security boundary.** It exists so that a run is controlled and repeatable, and it stops a program that would touch the real machine by accident. It isn't made to hold a program that tries to get out. Run only code that you would run as an ordinary test on the same machine.

A run's `SecureRandom` is deterministic by design. Never keep a key, a token or a password that was made in a run.

## Reporting a vulnerability in determino

Please don't open a public issue. Use "Report a vulnerability" on the repository's Security tab, which only the maintainers can read. Fixes go into the latest version.

## Vulnerabilities that determino finds in other software

If a test of yours shows a vulnerability in another project, report it to that project privately, by its own security policy, before you publish the test or its schedule.
