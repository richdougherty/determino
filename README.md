# Probe: publication of Scala objects

jcstress tests for the Java memory model: one thread makes an object and stores it in a plain field, another reads it there. Which values can the reader see, on x86 and on 64-bit ARM, for a constructor parameter behind a `def` and behind a `lazy val`?

`mvn -q package && sh run.sh`, with `-Pscala3` for Scala 3.
