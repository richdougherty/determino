# What there is to do in this repository. `make` alone says so.
# JAVA_HOME is a JDK 21 with its latest update; JDK25 and JDK17, if set, one of 25 and of 17. Their classes are read and never run.

# Builds in a third of the time of `release`, for programs that run some percent slower.
PROFILE ?= quick
export PROFILE

help:              ## this list
	@sed -n 's/^\([a-z-]*\): *[a-z ]*## /  make \1	/p' Makefile | expand -t 20

# Each binding's macros have cargo compile the library anew, unless all are always built together.
test: export PACKAGES = --workspace
test: world python java    ## all tests

world:             ## the tests of the machine itself (Rust)
	cargo test --profile $(PROFILE) --locked $(PACKAGES)

python:            ## the Python binding, built in place, and its tests
	sh python/build.sh
	cd python && python3 -m unittest discover tests

java:              ## the Java binding as a jar, and its tests
	sh java/build.sh

js:                ## the JavaScript binding as WebAssembly, and its tests under Node
	sh js/build.sh
	node --test js/test/test.mjs

check:             ## formatting, lints, the documentation's links, and which part uses which
	python3 scripts/layers.py
	cargo fmt --all --check
	cargo clippy --workspace --all-targets --locked -- -D warnings
	RUSTDOCFLAGS='-D warnings' cargo doc --no-deps --locked

programs:          ## the test programs' class files and what a real JVM prints of them, made anew
	sh tests/guests/build.sh

.PHONY: help test world python java js check programs
