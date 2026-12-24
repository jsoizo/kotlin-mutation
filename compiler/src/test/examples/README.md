# Examples

Each `<name>.kt` here is a small program that shows what one or more [mutation operators](../../../../docs/mutations.md) do. `<name>.mutants.txt` lists its mutants and is generated.

`ExamplesTest` replaces the source text of each mutant with its replacement, compiles the result without the plugin, and checks that the active mutant prints the same. The baseline run must also reach every mutant except those marked `[no effect: …]`. The test also compares the mutants with the list. `./gradlew :compiler:check` does this with Kotlin 2.3, 2.4, and 2.5.

## Add or change an example

1. Write `<name>.kt`. The first line names the operators to list, such as `// operators: elvis, safe-call`. `main()` prints the results. Name the file after the operator if there is only one.
2. Run `./gradlew :compiler:updateExamples`.
3. Read every changed line of `<name>.mutants.txt`. The comparison cannot find an operator that is wrong in both the text and the behavior, such as `a + b` replaced with `a * b`.

A mutant can still evaluate code that its replacement leaves out, such as the condition in `if (next())`. Avoid such side effects here, and test them in a separate test instead.

## Skipped changes

An operator skips a change if later code needs the original, for example because of a smart cast. `<name>.skipped.txt` lists these changes. `SkippedMutantsTest` embeds them anyway and marks each one that still runs with `[could be kept: …]`. To list the skipped changes of another example, create an empty `<name>.skipped.txt` and run `updateExamples`.

## Marks in the list

| Mark | Meaning |
| --- | --- |
| `[no effect: …]` | The mutant prints the same as the original, so the example does not show what it changes. Use other inputs if they can make a difference. |
| `[not compared: …]` | The replacement does not compile, so the test skips the output comparison. It still checks the list and that the baseline reaches the mutant. Make sure that the reason is the example and not a broken replacement text. If the mark also names an exception that does not come from a `!!` or a cast in the example, a smart cast needs the original, and the operator should skip the change. |
