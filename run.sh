#!/bin/sh
# The memory-model tests, then the fields of the classes as the compiler made them.
javap -p -cp "target/classes:target/dependency/*" litmus.WithDef litmus.WithLazyVal litmus.ComputedLazyVal litmus.ByName | grep -v '(\|static'
exec java -cp "target/classes:target/dependency/*" org.openjdk.jcstress.Main -r target/results "$@"
