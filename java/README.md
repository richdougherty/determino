# determino for Java

Deterministic JVM for reproducible Java testing and debugging. This library is for tests in Java. [The guide](../docs/guides/java.md) shows a test and how each call relates to the Python one.

`sh build.sh` requires Rust and JDK 17 or later. It builds `target/determino.jar` with the native library for this computer inside, and tests the JAR. `sh maven.sh DIRECTORY` then puts it into a directory laid out as a Maven repository, with its sources and documentation, as `nz.rd.determino:determino`. [`example`](example) is a Maven project that uses it. `sh bundle.sh DIRECTORY KEY` signs these files with a GnuPG key and packs them as a deployment for Maven Central. It uploads nothing.
