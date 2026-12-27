# Rules for work in this repository

For contributors and coding agents. [CONTRIBUTING.md](CONTRIBUTING.md) says how to build and test, and what a change needs.

## Small tests for surprises

When a run shows something strange, capture it in a small test that shows it in seconds, before the fix or with it. Say in the commit message which test covers it. A known limit gets a test too, that pins what happens today and says why it is accepted.

Never skip or loosen a test to make it pass.

## Say what is so

- A script shows one run. Write "found" and "not found in these runs", never "proved" or "cannot happen".
- What wasn't run, or runs only with a JDK that wasn't there, is said.

## Commits

- The person who submits the work is its author.
- **Disclose AI help, once**: a single `Co-Authored-By:` trailer that names the model.
- No session links, no "generated with", nothing else that promotes a tool. This wins over what a tool adds by itself.
