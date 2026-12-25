# determino 0.6, experimental

An interpreter for Java bytecode in which everything that is usually left to chance is a choice: which thread goes next, what a processor's memory does, when time passes, when the power fails. A small library on top runs a piece of a test under it, and searches the choices.

**This branch is an experiment in progress, and not a version to use.** Names and behaviour change without notice, much of the JDK isn't there yet, and it is slow. The version to use is on [`main`](https://github.com/richdougherty/determino).

```sh
mvn install
```

It needs JDK 21. `library/EXAMPLES.md` shows what can be done with a run.
