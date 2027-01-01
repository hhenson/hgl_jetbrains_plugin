# Editor design

The plugin uses the shared IntelliJ Platform language APIs. One ZIP provides
HGL support in CLion and RustRover. JFlex produces the lexer; Grammar-Kit
produces the parser and PSI. Kotlin implements editor features over that PSI.

## Authority and updates

The submodules under `spec/` pin the reviewed hgl_spec and hgl_core revisions. The specification owns syntax and meaning. The plugin
implements editor behavior and tolerates incomplete source during editing.

`tools/refresh_test_data.sh` extracts complete fenced HGL modules and applications from the
language and core specifications, includes language declaration fragments and core’s mapping contract, and copies core HGL sources. Parser tests use
that corpus. Golden tests cover tree structure and recovery. Platform tests
exercise navigation, documentation, completion and the structure view.

Update the pins, refresh the corpus, adjust the lexer/grammar, and run the
checks together. Changes to the pinned sources must expose editor drift in CI.

## Compiler boundary

The editor supplies lexical and syntax highlighting. Semantic diagnostics,
phase checking, overload resolution and runtime conformance belong to the
compiler. The editor reads its structured diagnostics on save. Current
navigation uses the plugin's syntax
scopes and module index. Module parts share declarations and test helpers.
Each named test owns its declared names. Within test code, navigation to an
operator includes candidates contributed by any test in that module (TST-1).
The compiler selects the overload, including inside functions called by a test.
Imports stay file-local. Other modules see exported declarations, including exported operators,
and the public `core` prelude. Applications have their own file scope.

Navigation, name completion and documentation use the nearest binding (UNIT-10/12).
A local hides an outer name after its initializer. Switch cases share the enclosing
block. In `alias::name`, the qualifier references the visible file-local import alias
and the final identifier references its exported declarations. Completion after `alias::`
offers the exports of every part of that module, and nothing when the alias is unknown
or hidden. At an unqualified name, completion also offers other indexed modules' exports,
one item per module and name, with the module in the tail. With an empty prefix they wait
for the second invocation. It skips the prelude, the current module, and names already bound
at the caret or by the module's test scope, whose import would be hidden or ambiguous.
Choosing one adds the name to the file's selective `use` of that module, or adds
`use module::{name}` after the file's last `use` or its header, in the same undoable command.
Find Usages and Rename follow each segment independently.
Rename checks the new alias at its declaration,
including against exported `core` prelude names even for an unused alias. It also
reports uses where another binding would hide the renamed alias or make it ambiguous.
Signature types and ordinary defaults see the declaration's generics and enclosing
scope. A reflected pack and a generic law default can name their callback (FN-8, GEN-18).

Operator gutters link a declaration to its HGL and native candidates in both
directions (GEN-4). A name index narrows the search to files with an `impl`
header. Any module can contribute overloads by selectively importing the operator
in the file that declares them. Candidates also bind to operators in their own
module or the core prelude. The chooser shows typed signatures and file paths.
Go to Implementation and Go to Super use the gutter's lookup. At a call, the
action starts from the operator the call names and keeps the candidates visible
there; a test-local candidate is visible only from its module's test code.
Go to Declaration at the call still lists the operator and its candidates.
Find Usages and Rename at such a call start from the operator.

Go to Symbol lists the module-level functions, operators, types and constants of
every `.hgl` module part and application. Tests, test helpers, members, locals,
parameters and imports are not listed. A name index selects the files to read.
Each declaration is its own entry showing its module and written signature,
with parameter types so that overloads can be told apart.

New > HGL File creates a module or test file. Its `module` line is the directory path under
the nearest source or test root plus the file name, joined with dots, as in the project starter.
Every segment must be an HGL identifier; otherwise the action refuses the name.

## Code documentation

Editor offsets and PSI elements share one documentation target. Hover reads
the written signature and summary. Quick Documentation groups SDOC-3 sections
and renders CommonMark with tables (SDOC-7). Raw HTML is displayed as text.
An `hgl` fence under `Examples:` is labeled as runnable (SDOC-9). An
`hgl no-run` fence or an HGL fence outside that section is labeled as shown.
The same Markdown renderer handles source and exported documentation.
Math and Mermaid fences display their source. A code span with a unique
declaration in the comment’s scope links to it (SDOC-8). Parameter help reads the
matching entry from the owner's `Args:` or `Type Args:` section. Quick
Documentation on a configuration parameter also shows its defining declaration’s
`Options:` list. Pack names appear in signatures. A caller-supplied named pack
entry has no parameter documentation of its own (FN-8).

Completion and Go to Declaration on `Side.buy` use the enum named by the
receiver, including `alias::Side.buy` (TYPE-7). For an implied member in a
call's brace options, such as `order: (.little)`, they use the enum when all
matching declarations, including value generics, name the same one.
Module parts identify a top-level enum by its original file and name.
An explicitly declared struct receiver offers its own and inherited fields
once and navigates to the nearest field declaration.
Quick Documentation shows the member’s source comment or
its compiler export when source is unavailable.
For native properties, the receiver’s declared type supplies the owner.
An injected capability denotes its Core type even if a local type has the same
name, including `BufferPool` for `inject buffer_pool` (TIME-13).
Property completion and navigation use indexed source. Quick Documentation
also reads native property records in the compiler export.

Source comments can link to a public declaration or member through a visible
file import (for example, `prices::Quote.bid`). A parameter that hides the
alias leaves that span as plain code. Exported comments lack import metadata.

A call to an operator shows the public declaration. An implementation shows
its own documentation at its declaration. Other source overloads remain
separate targets. The IDE handles unsaved edits directly. A future tooltip
with inferred types or the selected overload would need a compiler query
mapping a source position to its resolved declaration and instantiated type.

An optional compiler export supplies documentation for modules without indexed
source. The plugin accepts schema versions 1, 2 and 3 and rejects other versions.
It ignores the module-level `errorCodes` field of version 2 and the
declaration-level `expects` lines of version 3.
The plugin caches the model against its JSON file.
Canonical names group overloads. Kind and source location distinguish them.
A bundled `<core>/` location is a display name. Exported comments use their
own module for links. The model does not record imports or call-site bindings.

CI regenerates the JSON fixture from the pinned compiler’s documentation and
test-local declarations and runnable examples. A private export qualifies a test-local name
with its owning test. An operator’s candidate list includes implementations
declared at module scope, including those in importing modules. Named
constructor arguments select the struct's field record. The editor recognizes `Options:`, `Rules:` and `Status:` in
both source comments and exported documentation. Parameter descriptions keep
their Markdown after the common continuation indent is removed. A heading beside
the opening comment delimiter is prose. Source documentation keeps that line in
the summary and removes the four-space indent from any contents below a
colon-ended one, so their Markdown blocks render. Compiler 2026.12.6 exports the
line and its contents as the `summary`, and the editor applies the same rule to
it (`summaryLines`); earlier exports recorded it as a section whose `recognized`
field is false, which the editor still reads as a section.

## Compiler diagnostics on save

Saving a local HGL file in a trusted project starts `hgl check --json` on
the configured source roots or the saved file. Saves for the same roots
supersede each other and cancel the previous process. Checks run in the
background. Before launching the compiler, the check records the VFS identity
and modification stamp of sources under its roots, including unindexed directories.
It accepts a reported file only if it resolves to an observed version. VFS events
track edits, replacements and moves through publication and retire findings already
published for the affected files. Opening an unchanged
closed file shows its findings. The annotator checks saved document and file
stamps for files open at launch and hides findings on unsaved edits. A clean
report clears previous findings for those roots.

Version 1 uses zero-based UTF-16 positions and half-open ranges. Tooltips
include the code, rule, notes and related locations. Bundled-core locations
such as `<core>/core/core.hgl` appear as plain text. Exit 2 reports an
invocation failure via stderr, which the IDE shows in a project notification.
Only exits 0 and 1 carry JSON reports. An unsupported report version also
raises a project notification.

## New projects

CLion and RustRover use the same directory project generator. It copies the
bundled module and application into `src/`, creates `build/`, `bin/` and
`docs/`, and opens the application. Tests live alongside the code they
exercise. The project tracks `hgl.json`. Its `build` object holds
`compiler`, `sourceRoots`, `testRoots`, `buildDir`, `binDir` and `docsDir`. The IDE
edits this file and preserves unrelated JSON fields. The private workspace
keeps compiler and documentation overrides and the check-on-save switch.

Run and Test pass `buildDir` to the compiler's `--keep` option. The current
compiler places executables in that workspace. `binDir` records the intended
standalone binary destination. Generate HGL Documentation invokes `hgl doc`
for HTML first, then JSON under `docsDir`. The compiler claims an empty
directory for the site and manages subsequent HTML updates, including sites
created with its original marker. If HTML generation
fails, the action stops before writing the IDE’s JSON model.

## Building and indexing generated C++

Build runs `hgl build --target hgraph --compile-commands --out <buildDir> -- <roots>` in
the project directory for Release. Debug adds `--debug` and writes to
`<buildDir>/debug`. On success the plugin refreshes the generated files under `buildDir`.
Clean and Rebuild passes `--clean` on the same compiler invocation for the
selected profile. The compiler owns cleanup and the workspace lock. Both
actions reuse the standard compilation database refresh on success.

Each build is a Build tool window entry that streams the compiler's stdout and
stderr as they arrive. The compiler is silent while Ninja and the C++ compiler run,
so every second the IDE polls the compiler's process tree. After 10 quiet seconds,
then every 30, it reports the elapsed time and the tools running. A compiler that
has written nothing, run no tool and used no CPU for the last 60 seconds is
reported as possibly waiting for another build's lock. Where the OS gives no CPU
time, no stall is reported. Cancel and the view's Stop kill the compiler's whole
process tree, so no orphaned tool keeps the lock. A failure's summary names the
exit code and what to update; the output it streamed is not repeated. Run and
Test write the same reports to their console as system text, from the time the
process starts. Their Stop interrupts the compiler, then kills what is left of
its process tree after 5 seconds. The kill reads the tree again, from the
compiler and every process saved when Stop began, so tools started meanwhile end
too. `HglProcessWatchTest` checks these rules on a scripted clock.
`HglCompilerProcessTest` drives fake compilers through FIFOs and waits for their
output, progress and exit events. They run until killed, so it runs only in the
compiler-backed tier (`integrationTest`). `HglTestConsoleTest` checks a gutter run's
selected case, result and exit code on a scripted process, with no deadline;
`HglCompilerRunTest` runs the same cases with the compiler in that tier.

The IDE resolves the configured compiler once, to the first executable file on
`PATH`, and runs that file for both `hgl --version` and the build, run or test.
On Windows the lookup reads `Path` in any case and tries `PATHEXT`. A missing
executable names the `PATH` searched. Before a build the IDE runs
`hgl --version` and logs the path and version. A version that was read is kept
for each compiler file; a timeout or failure is asked again. Cancel kills the
probe, and no compiler starts after it. Run and Test start the probe with the
process and Stop kills it. A failure waits at most 0.5 s for the probe; a later
answer, or a probe that cannot run, becomes an "HGL compiler version"
notification. `gradle.properties` records the minimum and tested compiler
releases and the hgl_core revisions of `spec/hgl_core` and of the tested
compiler. `tools/test_readme_release.py` keeps the releases equal to the README
and the revisions equal to the submodule pins. A compiler below the minimum
fails the build before it starts. A build, run or test that fails with another
release appends a note naming the plugin, both compiler and hgraph versions,
the hgl_core revisions, and what to update. `hgl --version` names a release
only, and builds of one release can bundle different hgl_core revisions, so the
IDE names the plugin's pin and the tested compiler build's (release, commit from
`tools/test-compiler.pin`, hgl_core) and says the configured compiler's is not
reported. When the pins differ and the release does not mismatch, a Core skew
note, about the tested build, is the only note; a release mismatch already
carries both revisions. The Build view shows the note once, as
text before the compiler runs; a failure's summary holds the exit code and any
new guidance, and the notification holds the compiler's output and the note.
The optional CLion Compilation Database integration links that file to the current
project and refreshes the model when the database changes. Moving the build directory
repoints the database link created by HGL. RustRover reports the generated file path.

## Application and test execution

The gutter marks the `application` keyword or the name of a test.
Each context producer records its declaration's selector and source file
in an IDE Run configuration.

| Declaration | Compiler invocation |
| --- | --- |
| `application demo.backtest` | `hgl run --application demo.backtest --target hgraph` |
| `test prices` or `integration_test prices` in module `demo.feed` | `hgl test --test demo.feed::prices --target hgraph` |

The HGL Test configuration accepts the CLI’s documentation example identities,
including module and part headers, members and numbered overloads. Each
selector is passed to `--test` as one argument. With configured roots, the
gutter also passes the declaration file to `--test-path`. That file belongs to
the selector it was taken with: under another selector, with roots configured,
the run ignores it and the name alone selects the test, with no `--test-path`.
With no roots the file is the program and stays. The extra source root found for
the file leaves with it: the editor clears the field when the selector changes,
and keeps a root the user wrote. The editor reads no build settings, so an edit
made while they are unreadable counts once they are repaired. A named test
that ends with exit 0 and no case (TST-15), as after its test moved to another
file, is reported as a runner error.

The Project and editor-tab menus offer separate ordinary and integration test
actions. Each saves the selected file or recursive folder and its test kind
in a rerunnable configuration. The compiler reads all configured roots for
imports. `build.sourceRoots` supplies application and library inputs. Tests and
check-on-save also load `build.testRoots`. When present, these roots select
cases for project and module suites. `--test-path` selects cases by source location when the selection
covers part of the program. A folder above multiple roots selects the roots
it contains. `--integration-only` selects integration tests and their rejection
cases. The IDE displays the compiler's outcomes in the same test tree as a gutter run.

The Project and editor-tab menus open the roots dialog with their selection.
Test Results options and test configuration editors open it without a selection.
The dialog shares its fields and project file with the HGL build settings.

A module part contributes to its enclosing module. Naming an integration
test opts into that case. The compiler still checks declaration and import
rejection cases in the selected paths.

A run reaches its file through the roots it passes: source roots for an application,
source and test roots for a test. When none of the roots reaches the declaration's file,
the run adds the folder its module path is relative to, found by the layout New >
HGL File writes: the directories under the root, then the file name, joined with dots. A
part file (`module core part calendar`) sits in its module's directory under any name. An
application path `demo.main` may also name its module `demo`, so the folder is the nearest
ancestor of the file that holds it, as in the project starter. The compiler itself finds
modules by their `module` lines and ignores layout (hgl_compiler `hgl_driver::source`), so
this folder is the plugin's convention for which tree to load, not a compiler rule. The folder
must lie in the project. Without one the run is refused by the configuration check, before
the compiler starts. A folder selection, a module or project suite, and a project with no
configured roots (the file itself is the program) skip the check. The configuration records
the folder as `extraRoot`, which a rerun uses while it still holds the file; settings that
come to reach the file make it unnecessary. A user may also write `extraRoot` for a run that names
no file, such as a discovered application or a folder suite; it is passed unless a root already
holds it, and a configuration with one is the user's, not discovery's. It must be a folder in the
project. Only the folders under the project are matched against the module path. A notification, "examples/ added to this run. Add
it to the project's HGL source roots?", offers to add it. The HGL Test, HGL Application and
HGL Test Suite (a single file) configurations and the debug runner behave the same way.

Diagnostics and both run configurations share one compiler command builder.
It uses the project’s executable setting and the IDE console environment.
On macOS it appends `/opt/homebrew/bin` to the child’s `PATH` when absent,
so the compiler and its build tools are visible to desktop-launched IDEs.
Empty roots select the declaration's file. The IDE owns the Run console,
stop and rerun actions. The compiler
owns selection and outcomes.

HGL tests use the platform test results tree. The converter reads the
compiler's stdout case headers and indented details. Executable and rejection
cases retain their compiler identities. A “not run” outcome appears as
skipped. Compiler invocation failures appear as runner errors. When the
compiler's stderr renders an error before any case runs, the runner error takes
the primary `┌─ path:line:column` location of the first rendered error and
opens it like a case failure. The scan reads stderr line by line, so output
before or after the error cannot hide it, and it stops at that error's end: an
error without a location, or one followed by another diagnostic, leaves the
runner error without a source action. A failed case's
positioned assertion or unexpected-rejection diagnostic supplies the IDE source
action; an unmet expectation supplies its line when no positioned diagnostic
exists. The details are read as the console links read them, taking the first
place that names an existing file, inside the project or not. Navigation preserves the written path through linked source roots and
translates the compiler's Unicode-scalar column to a UTF-16 document offset.
Applications keep their ordinary Run console.

## Source roots in the Project view

Project view > Mark Directory as offers HGL Source Root and, for a marked folder, Unmark
HGL Source Root. Both edit `build.sourceRoots` in `hgl.json`, the list Run, Build and the
check on save read, through the shared settings file (so other fields survive, and a project
with no `hgl.json` gets one). The platform's Sources Root is a module content-entry type of the JVM
plugins. CLion's Mark Directory as is its C++ model (`Cidr.MarkRootGroup`), and a custom root
type would be a second list that the compiler invocations never read, so HGL keeps one list
and adds its actions to the platform's `MarkRootGroup`. A project view decorator gives a folder equal to a configured root its own icon,
and a file listener on `hgl.json` redraws the view when any editor creates, changes, renames or moves it. Marking or unmarking several folders is one edit. The folder search reads an open file's unsaved text, since a run starts before the save.

## Console links

`HglConsoleFilterProvider` gives the Run, Test and Build consoles one filter. It
links the location the compiler's renderer writes for each file of a diagnostic,
`<gutter>┌─ <path>:<line>:<column>` (codespan-reporting 0.13, as in hgl 2026.12.6).
The gutter is leading space whatever its width, and the path runs to the last two
numbers on a line that ends there. A label in the primary file has no location of its
own in this text, so it has no link; one in another file starts its own `┌─` line and
links. `hgl test` details link too: `reported … at <path>:<line>:<column>, not
expected`, `expected … on line N of <path>: not reported` and the four-space
`<path>:<line>:<column>: <message>` of a runtime failure. A path or message there may hold a
`:1:2` of its own, so each place a position could end the path is tried, left to right, until one names a file. The case header's
`path:line` is not linked: the path and the case name are separated by a space.

Paths resolve against the project directory, where every HGL command runs, then
against the source and test roots. A file outside both stays plain text, as does
a line the patterns do not fit. The link opens the line, with the compiler's
Unicode-scalar column translated to a UTF-16 offset, and stays inside a file that
has since shrunk. The heading `error[category/code]` or `warning[code]`, followed by a colon, takes the
console's error or warning colour; `HglConsoleLinksTest` builds the real Run, Test and Build
consoles to show each attaches the filter. Generate HGL Documentation reports in a
notification and has no console to link.

## Grammar and PSI

The parser distinguishes brace literals from statement blocks by a comma or
colon after the first entry (EXPR-9). Nested delimiters and generic arguments
keep their own separators. A keyed literal can represent a dictionary or a
struct. The compiler owns contextual typing and GEN-5’s
`operator.sequence_reading` warning.

An index and a slice share the first expression, when present. A
`slice_tail` starts at the first separator (EXPR-35). At bracket depth
zero a value binding leaves `::` for that separator, so both operands
have ordinary references. An alias keeps its qualified name. Loop names
bind only in the body. Constants use the same declaration headers and
reparse checks as generic names. For a bare generic the parser shares
the descriptor's kind rules (GEN-13a). It checks generic and ordinary
defaults and follows constraints and forwarded arguments through detached
declarations, including imports. Constraint sets distinguish types from
constants and explicit value parameters. Each lookup reuses
completed parameter kinds across branches and tracks the active path
separately to break cycles. A changed kind triggers the same reparse checks.
Only a qualified name limits completion after `::` to module members.
Assignment through a slice reports a syntax error at its separator,
including across a continued field selection.

Field navigation and compound assignment lookup use written row types
(EXPR-7), including fields, function results and the success type of
`result`. A dot after an index also reads through a result, except
for the result's own `.value` and `.error` even inside `atomic` (GEN-19e). A slice keeps
the row kind, with windows yielding lists.
List slices preserve the element type and whether a fixed extent is
possible. Constant tuple walks distinguish null ends from unknown bounds.
Completion offers `is_contiguous` on `bytes` values and slices, including
through `atomic` and the success type of `result` (TYPE-9/24, GEN-19e).
Calls use the written result of a function or callback, including calls
with explicit generic arguments. For an operator, the public signature
supplies the result even when implementations are in scope (GEN-4/6d).
The built-in property has no source declaration.
The compiler decides contextual list sizes, generic instances and user
overloads.

Newlines are explicit tokens. Whitespace and comments stay in the PSI.
Line breaks inside block and documentation comments also separate file headers,
declarations, test-context members, test-local declarations, struct fields,
native properties, and statements where a newline would (LEX-21). Recovery at
declaration, struct-field, test-context, and statement boundaries honors those breaks.
An unclosed function body stops before a following declaration instead of consuming
it as a statement, preserving test-local and file ownership. When recognizing the
next declaration’s prefix, recovery skips comments between tokens as the declaration grammar does.
Contextual names are remapped only where the grammar consumes their spelling.
A switch label can end a statement in the current arm on the same line.
The return rule checks for a complete label before reading an optional value.
Nested blocks use the ordinary statement boundary.
Generic-call look-ahead preserves an application-shaped tree for editor use;
semantic disambiguation belongs to the compiler.
Look-ahead counts a nested `<` when it touches a name that can take generic
arguments (LEX-27): a bare or `::`-qualified name, never a dot-selected member,
so `row.value<3` compares however it is spaced. A type alternative must reach a comma or `>` before the
parser commits to it. Look-ahead skips a balanced bracket group as a
unit. Slice bounds can contain blocks, commas and comparisons (GEN-14c).
Inside the list a line break follows the grouped layout (LEX-5). After a name
resolved to a generic declaration (`fn`, `struct`, `operator` or interface with generic
parameters) and no enclosing scope binds as a value, GEN-14 opens the list at
`<` and every break in it continues it; a malformed list keeps its
generic-argument PSI and reports its errors. A list that never closes, such as
`count<3` before `return true`, is parsed as an unclosed application with its
generic arguments and no parse error: GEN-14's `generic.invalid_application` is
a type-phase rejection (corpus `expect-error(type, ...)`), which the compiler
reports on save. Bindings come from the parse itself: each declaration (also
each member of an unnamed test context), anonymous function (FN-14), block and
look-ahead probe opens a scope, and the grammar records each parameter
(generic, configuration and ordinary), local, loop variable and injected name as
it parses it. A local becomes visible after its initializer. Ordinary and
configuration parameters become visible after the signature, so defaults
see the enclosing scope and the declaration’s generics (UNIT-7/10/12). A constant binds for its named test's body (TST-1), else for the
file, so a test's constant never reaches a later test. It binds only when its
declaration is kept and reports no syntax error from the name on (Grammar-Kit
passes a kept rule's errors up to its parent; the parser's own errors, such as a
missing unary operand, go through `HglParserUtil.reportError`, which records them
the same way): an incomplete `const f`, a type recovered from an error
(`list<i64 = [1]`), an initializer `[!]`, or a constant a named test's
declaration loop rolls back at trailing junk binds nothing. A scope
closes on every outcome of the rule that opened it, so a rejected member or a
failed anonymous function leaves no frame behind. A binding of that name in scope
shadows the generic there; a call's labels and a default's contents bind
nothing, and a declaration's parameters end with it.

GEN-14 lookup uses declaration headers from a detached grammar pass over the
current buffer. The module index locates other parts and imports. Each part
caches its headers against its own PSI revision. Header collection never resolves
imports, so circular imports need no recursive PSI construction. Private
declarations are shared across parts. Selective imports, aliases and the Core
prelude expose exports. Test helpers retain their test scope. On a parse with
no project index or a missing or ambiguous target, the editor uses its
unknown-name recovery. After HGL edits or indexing, the IDE rechecks the decisions that
affected retained PSI and reparses a caller if a declaration changed the answer.
A multiline block or documentation comment supplies the same logical break as
a newline in this look-ahead (LEX-21). One logical break on either side of
`::` continues a qualified name outside a group. Inside an angle list, qualified
types continue across any number of logical breaks (LEX-5). For an unknown name, look-ahead admits a break after `<`, `,`, prefix `!` or a
binary operator, or before `>`, `,`, `.`, `with key {` or a binary operator, and never between
two operands. A name spelled `in` admits a break on either side only between an
operand (a keyword after `.` is a member name) and a collection's start
(EXPR-21); elsewhere it is an operand. A line starting `in(` or `in[` can also
begin a statement calling or indexing a name `in` (LEX-5, LEX-27). Look-ahead
continues the list there only when it is certain: an enclosing group, a comma
of the angle list's own level (no statement holds one; a comma inside nested
generic arguments belongs to them), or an `in[...]` that one
clean expression or slice does not fill (`[1, 2]`, `[2,]`; a comma belongs to the
production that owns it, so `[idx<1, 2>()]` is an index; contextual remaps made
by that rolled-back parse roll back with it). Otherwise the editor
falls back to the statement boundary: `lib::flagged<1` + `in[2]>()` reads as two
statements, as `x<y` + `in[z]>(y)` does.
A value generic argument is a constant expression; at the list's own level
`>` closes it, and parentheses, brackets and braces lift that (GEN-14c). A
call or callable reference with a braced argument uses the same speculative
list parse as a type test. What follows the list distinguishes a call,
a function reference and a configured interface reference. A brace there is
configuration where it starts with a label and a `(` touches its `}`, or, for an
interface reference, the argument ends after it. Otherwise ordinary expression
parsing applies: `x<{ 1 }> { 2 }` compares with a block (EXPR-10, LEX-27). A
tuple member or generic argument may be a type pack's expansion, `...Ts`,
whose name resolves to the pack (GEN-10). `x in c` is a comparison. Outside a
group, a logical break before `in`, including one inside a comment, ends
the expression (EXPR-21, LEX-5/21). A `requires`
operand may be an additive expression of constants (GEN-2).
The corpus test expects a parse error exactly on each line a
`# expect-error(parse, ...)` annotation applies to (TST-12), and nowhere else.

An operand of a constraint is a type, a set or an additive expression. The parser takes a type,
a call or a parenthesized constraint only where no index, member or arithmetic goes on from
it, and reads the whole as an expression otherwise: `Ps[0]`, `(types(Ts))`, `(n + 1) * 2`.
Only a name, a call and a parenthesized constraint stand without a relation; another operand
alone stays in the tree with an error after it. Line breaks do not count inside a constraint's
delimiters (LEX-5).
A brace after a name in a constraint holds the options of that operator (GEN-16h) where a `(`
directly follows its `}`; any other brace opens the body. The labels resolve and complete to
the options that the operator and its candidates declare, and resolve only to candidates whose
mandatory options are all written. A generic value is mandatory unless a type given binds it, or an
equality or `any` that stands as a positive conjunct of the candidate's `requires` (GEN-2, GEN-3c).
The result type counts when the call's own term has an arrow, as in `(leaf(T) -> str)` (GEN-16a).
The test `x is S` and nullable cast `x as S` share comparison precedence and a type
operand (EXPR-34). A `use` alias keeps its own PSI. Only `is` admits a type on the
left. Trying a whole argument list where a `>` stands before an `is` tells
`Grid<if a { 1 } else { 2 }> is S` from a comparison. The editor does not follow what the
test proves: members of `x` stay those of its declared type.
In blocks and arrow bodies, completion offers `is` and `as` after an operand
on the same logical line.
Constraint membership admits `abstract struct` as well as `struct` and `enum`.
One break may follow `in` before a category or operand. Inside a grouped
constraint, breaks on either side of `in` are ignored (LEX-5).
Constraint-call operands may carry `var` or `const`. Compound assignments may
carry operator configuration after the compound token; plain `=` may not.
`error(...)` is the only scalar-keyword expression constructor: `bytes` and
`any` remain type spellings, not expression starters. `strip_null(T)` is a
contextual type in constraints, including nested generic arguments; elsewhere
it remains an ordinary identifier and the compiler diagnoses misuse.
`errors { ... }` is a top-level declaration in modules and applications (ERR-16);
`errors` is contextual only before `{` there, its codes appear as structure-view
children without becoming named symbols, and documentation comments before codes
fold and highlight like enum-member comments. Functions and `impl` candidates
admit `expect` clauses after `requires` (FN-20); `expect` is contextual only at
the head of a clause. After a break in `T in\nstruct expect`, the parser checks
for a guard through `raises` before treating `expect` as a declaration name.
A clause attaches, and its condition follows `expect`,
across one logical break, a multiline comment counting as one (LEX-5); two
separate. A `requires` clause and its constraint follow the same rule.
After a bare `expect` and its break, a line that begins a declaration
or the next guard (`expect x`, `expect (x)`) is no condition, so recovery keeps
it whole; `expect > 0`, an adjacent call `expect(x)` and a qualified
`expect::f(x)` are still conditions (LEX-27). After that break, `expect -x`
continues a subtraction when `expect` binds a value. Type parameters and
type packs leave it as a new guard. If the scope lookup finds no binding,
the parser uses an isolated grammar pass and caches the module constants
and selective imports it finds (UNIT-2, UNIT-6). The compiler resolves what
an import names. Hover keeps `expect` lines with the signature (SDOC-4).

At hgl_spec `2b742c9`, `dispatch` and `mesh` start declarations before a name
at file scope or in a named test (LEX-10). Both use operator PSI for their
signatures and `impl fn` candidates, with an optional default body (GEN-39/40).
A block or arrow attaches across at most one logical break. Completion shares
the file and named-test declaration checks with live templates.
A mesh shares the single key parameter of a `subscribe`. Key parts belong to
the type in key positions and generic arguments (TYPE-25). Their braces keep
field paths and commas together during generic call lookahead.

Service interfaces (`feed`, `subscribe`, `request`, `channel`, `publish`), adaptors
(`adaptor`, `native adaptor`) and `bind` statements use contextual words
remapped only where their declarations or bindings begin (LEX-10, SVC-2/10/11/30).
`interface_reference` (`quotes{path: "venue.b"}`, `latest<f64>{path: "venue.b"}`)
is parsed in call arguments when options end the argument without a call suffix (SVC-3a).
Interfaces and adaptors participate in scope, Go to Declaration, Go to Symbol,
structure view, breadcrumbs, folding, documentation comments (SDOC-1) and hover;
`bind` appears in the structure view and resolves its target, options and path,
and `wire.send` resolves to the served channel's parameter (SVC-32). `publish` takes one
parameter, no result and no options (SVC-50); a client's call `audit(event)` is a statement
that resolves like a `request`'s, and `audit.event` resolves to the parameter, which is the
only completion after `audit.` (SVC-52).
`burst` and `conflate` take contextual-keyword highlighting only as the unqualified
callee of a call directly inside an adaptor's body (SVC-16); elsewhere they remain
ordinary names.

Named declarations implement HglNamedElement. Typed PSI views support folding,
structure, documentation and references. Generated sources live under
`src/main/gen` and are rebuilt from the grammar.

Breadcrumbs show the declarations, `test` and `integration_test` blocks and
test contexts enclosing the caret, including local functions in tests, with
the structure view's names and icons. A crumb navigates to its declaration's
name. The platform's sticky lines use the same provider.

Completion offers expression starters at operands and statement keywords at the
start of a block statement. Text conversion uses the Core operator
`convert<str>(value)`. Type slots offer `str`, `bytes` and `any`, including a bare generic
argument whose declaration is unavailable (`convert<bytes>(value)` matches `convert<str>(value)`).
`bytes(x)` and `any(x)` in expression position carry no call-specific highlighting or completion.
In a `requires` clause, completion offers `struct`, `abstract struct` and `enum` after `in`
(GEN-3), `var` and `const` at the start of an operator requirement's argument but not inside
constraint predicates such as `associative(f)` (GEN-16), and `field_types` only after `in`
of `each` or `any` (GEN-10). `abstract`, `var`, `const` and `field_types` take keyword or
contextual-keyword highlighting in those positions and remain ordinary names elsewhere.
Test bodies also admit `eval`,
and integration tests admit `run`.
Names in scope are supplied independently by reference completion.
Calls to the core endpoint predicates `modified`, `valid` and `all_valid` use the
contextual keyword colour. Temporal handlers offer all three in completion even
when core sources are absent. A local binding keeps its own colour and completion.

At a delta constructor, completion offers its unused TYPE-16 property names,
including `value` for nullable and nullable atomic deltas. A nested constructor
uses its own type.

Named argument completion and Go to Declaration use the public signature of an
unambiguous function or operator. At a callback call only names written in the
parameter's function type are visible (FN-17). Completion omits slots already
filled by positional or named arguments.
An operator candidate may add options (GEN-6). Completion shows each label once,
including a required option that would select its candidate. Go to Declaration
offers candidates compatible with the supplied arguments and omits one whose
required option is absent. An option is required when it has no default of its
own, takes none from the operator (GEN-6g), and its type is not written `T?`,
which defaults to null (UNIT-8). An operator's `null` default, grouped or not,
reaches only a `T?` or `signal` option (TYPE-12, TYPE-14). Shared labels navigate to the public signature.
Candidate lookup uses the gutter’s implementation index and the caller’s test
scope. The compiler selects candidates by type.
Fixed parameters precede packs (FN-8). Named calls offer declared configuration
parameters in braces, including Core’s `join{separator: "/"}("a", "b")`.
Brace labels navigate to the public declaration. Configured compound assignments
(`+={ }`, `-={ }`, `*={ }`, `/={ }`, `//={ }`, `%={ }`) complete and navigate option
labels against the corresponding Core compound identity (`iadd_`, `isub_`, `imul_`, `idiv_`,
`ifloordiv_`, `imod_`) and the candidates bound to it, even when lexical scope has a same-spelled
operator (EXPR-18/19). Explicitly named calls keep lexical lookup. In a temporal `fn` outside its
hooks and `yield` statements, the place may be a connection rebound through the
symbol's Core identity (`add_` for `+=`). The editor has no types, so it offers both
identities' options there, as in the call an `eval` or `run` takes. An anonymous
function's body follows the function type that accepts it (FN-17). Accepted only as
`const fn(...)`, by the declaration or by every candidate, it is value code.
Accepted as `fn(...)`, by candidates that disagree, by a candidate whose type is
generic or absent, or by no known type, it may be composed even in value code, and it keeps
both identities. A written option keeps only the identities that take it.
Value code, hooks, sources and tests use the compound identity.
Go to Declaration and Quick Documentation omit candidates missing a mandatory
option (GEN-6f). The check covers inputs past the two operands, configuration
parameters and generic values, including bare generics used as list sizes
(GEN-13a). A written value, a supplied input's type, a plain `requires`
equality or a default can bind a generic value (GEN-1c/2, GEN-3c). The editor
evaluates integer arithmetic in equalities from known operands and checks the
result against other bindings. Candidates share completed constant evaluations
within one lookup. Omission and `null` leave the size of `list<T, N>?` unresolved.
The editor checks known list extents at matching positions, including
inside generic type arguments, against the candidate's pattern and known
bindings (TYPE-10). Unknown expression types remain possible sources.
Completion offers labels that can supply a missing binding and adds the candidate's
other labels once the binding is available. A candidate
uses its own default, an admissible default from its identity or the implicit
null of `T?` (GEN-6g, UNIT-8). An inherited `null`, grouped or not, reaches only
`T?` and `signal`. A `var` input is always mandatory (FN-15).
After a compound token with a right operand on the same logical line, empty braces
offer only options and use the operand from the original source. If recovery
discarded an expression, completion reparses a copy with the braces blanked
out so fields and calls retain their types through a slice. An empty option
list keeps completion in that context. Without a following operand, adjacent and
spaced braces also offer names in scope. A line break inside a comment ends the line (LEX-21), and an
explicit continuation keeps it open (LEX-26). Empty braces before `-x` are
configuration. A written block before subtraction is an operand (EXPR-9/10).
TYPE-18’s `type(e)` is an expression and accepts one operand. The descriptor
spelling `Type` is contextual in annotations. A bare angle argument follows the
declared parameter kind.
When the call supplies the kind, a visible value takes precedence (GEN-14).
The compiler diagnoses reserved type declarations and candidate result guarantees (GEN-6).
In a control header, a symbol operator can carry its brace options directly.
The parser applies CTRL-9 to named calls, key parts and options on `eval` and `run`.

### Source checks

The parser also makes the rejections the compiler's lexer and tree builder
make from the source text (`HglSourceChecks`). Grammar-Kit's builder checks
each token as the grammar consumes it. The rules follow the compiler 2026.12.6
(`hgl_lexer` `literal.rs`, the lexer's string reading, and the tree builder's
documentation attachment):

- A literal's value (`HglLiteralValues`). Escapes, a string's closing quote
  and a text block's layout (LEX-2, LEX-15, LEX-24, LEX-25). The i64 and f64
  domains (LEX-7, LEX-20, LEX-23). Duration units, order and exact
  microseconds (LEX-13), and tenor counts (LEX-28). Calendar, clock and offset
  fields (LEX-11, LEX-19), the UTC instant that a written offset gives
  (LEX-19), and the form of a zone name (LEX-12). A literal the lexer rejects
  as malformed has that error only.
- 2^63 is an integer only as the direct operand of a unary minus without
  configuration (LEX-7): `-9223372036854775808` is accepted, while
  `-(9223372036854775808)`, `-9223372036854775808.abs()` and
  `-{mode: 1} 9223372036854775808` are rejected.
- A text block skips an escape whole, as a string does, so `\"""` is text and
  does not close it (LEX-25); `\\"""` closes it. A block comment that runs to the end of
  the file (`/*` or `/**` with no `*/`) is an error at its opening
  (LEX-2, `comment.unclosed`), also when it is inside a declaration that it
  leaves open: that declaration's missing closer is a second error, as in the
  compiler. The lexer still reads it as comment trivia.
- A `"""` that nothing closes is a text block to the end of the file (LEX-25):
  one string token in the tree, with its error on the opening line. The
  whitespace and comments at the end are its text, so none of them documents
  anything. The lexer still reads an empty string and an unclosed one, so
  highlighting and the quote handler (see Quotes) do not read the rest of the
  file as a string.
- A documentation comment documents the declaration that starts at the first
  source after it, with only spaces, tabs and line breaks between (SDOC-1). A
  line continuation (LEX-26), which the lexer reads as whitespace, is not one
  of them.
  `HglSourceChecks.DOCUMENTABLE` lists those declarations as the compiler's
  tree builder takes them, and the `application` line. Quick
  Documentation attaches by the same list. A comment that documents nothing
  takes its error at the first source after it: a statement, a closing brace,
  another comment or line continuation (a repeated documentation comment's
  error stands at the second), or the end of the file. A declaration or block
  item read after such a comment places the error before the item's node, once
  the item has read a token, so it stays outside that node and goes with the
  item when the parse goes back. Elsewhere, in a declaration's header, the
  error goes into the node that is open. An error at a statement or brace is
  decided only on reaching it, and cannot be placed back before the line
  breaks already read. The compiler reports at
  the comment itself, one line earlier for a one-line comment. The corpus test
  applies an annotation before any documentation comment to the line after it
  (`expectedParseCodes`), the editor's line. A documentation comment still
  counts as a line break (LEX-21).

These errors leave the declaration's form whole: they do not go through
Grammar-Kit's frames, so a constant still binds (`HglParserUtil.reportError`).
The detached parses that read declarations for generic names (GEN-14,
`HglGenericDeclarations`) make none, so such a constant also shadows a generic
name for the lines above it, a sibling part and an import.
Each error is an empty error element. Whether a zone exists in the selected
provider's catalog, and whether an offset agrees with the zone, is a run-time
provider check (LEX-12) that the editor does not make.

### Parse rejections left to the compiler

`HglExamplesParsingTest` reads every fixture under `src/test/testData/parser`,
which includes Core's conformance cases. A `# expect-error(parse, "code")`
annotation requires a parse error on its line, and no other line may have one.
`COMPILER_OWNED_PARSE_CODES` names any code the editor leaves to the compiler's
save-time diagnostics. It is empty: the editor makes every parse rejection of
the corpus (the compiler's `hgl test --rejections-only` over Core's `hgl/` and
`tests/conformance/language/rejected` passed all 625 rejection cases when the
list was emptied at `hgl_core` `2189c22`). A code is listed only while a case
needs it and the reason names what the text cannot show.

`PENDING_FIXTURE_LINES` names fixture lines by their text, where the pinned
Core text causes an error: `spec_mapping-0.hgl`, the listing in hgl_core's
`spec/mapping.md`, writes the `impl fn map` candidates for a `T?` parameter
without the bodies it describes in prose (the compiler's own corpus lists the
block as pending). An entry that tolerates no error fails the test.

Recovery after an error continues across a line break that the next line's
leading binary operator continues (LEX-5). A blank line after a binary operator
ends the statement, and the right operand is not a bare anonymous function
(FN-10). A bare anonymous function under a prefix operator is one error at the
`fn`, and the function is still read whole. A `{` that stands for a condition
after `if`, or for a function body after a blank line, or a cardinality written
apart from its pack's type or from a generic pack's name, is one error group, so what follows is read as it would be after a correct form. The
`<` of a container type touches its name (LEX-27). A byte order mark at the
start of a file is ignored (LEX-16). A configuration parameter may carry `ref`
or `var`; the compiler rejects the mark (FN-18).

## Parameter Info

The popup lists the declared signature, generic parameters and `requires`
included, of each candidate the callee name
reaches: same-scope functions, an operator with its visible implementations
(GEN-4), a callback’s function type, or a concrete struct’s fields, parents’
included (TYPE-3/5). A named argument uses the operator’s parameter name, so
it highlights that position in each candidate. A popup stays on its own call
while the caret is in a nested one. Selecting an overload and inferring types
need a compiler query. `{...}` options have no popup.

## Quotes

The platform's quote handler pairs `"` over the lexer's string tokens, and
applies the IDE's quote insertion setting. A quote gets a partner only when it
begins a string and what follows can follow one. The third quote of `"""` adds a
content line and a closing line, one step in (LEX-25), unless another unpaired
`"""` in the file is its partner. The handler reads the lexer, which takes an
unpaired `"""` as an empty string and an unclosed one; the parser reads the
block to the end of the file (Source checks).

## Expected error annotations

`# expect-error(category, "code")` (TST-12) lexes as its own `EXPECT_ERROR` token, a
comment to the parser and formatter, but the TODO index and spell checker skip it: it is a pragma, not prose. It takes any category
word and a string, with spaces or tabs around the parts, and nothing after the `)`; the
longer `LINE_COMMENT` match keeps every other `#` line a comment. The syntax highlighter
colours the whole token with `HGL_EXPECT_ERROR`, which falls back to the platform's
metadata colour. `HglExpectErrorAnnotator` colours the keyword, category and code string
(`HGL_EXPECT_ERROR_KEYWORD`, `_CATEGORY`, `_CODE`), and warns on a line comment that
begins `expect-error` without the form, an annotation after code on its line, an unknown
category, a code string with an escape LEX-2 or LEX-24 rejects, and a code the category
does not list. The code is decoded as the compiler decodes it (`\"`, `\\`, `\n`, `\r`, `\t`,
`\u{...}`) before it is looked up. Settings > Editor > Color Scheme > HGL
has them under Expected error annotation; `colorSchemes/HglDefault.xml` and
`HglDarcula.xml` set defaults that differ from the comment grey.

The category and code sets are `diagnostic-catalogue.tsv`, which
`tools/refresh_test_data.py` extracts from the pinned hgl_spec diagnostic catalog, and
CI fails when a refresh changes it; the Gradle test tasks declare the chapter as an input,
so a pin bump cannot be served from the cache. The `constraint` category may also name an accepted
code of the module (ERR-16), which a file cannot check, so its codes are not warned on.
The plugin does not compare an annotation with the compiler's diagnostics: the
`hgl check` report on save already carries category and code, but no mismatch mark is
drawn.

## TODO items and spell checking

An `IndexPatternBuilder` runs the HGL lexer over the comment tokens (line, block and
documentation), so `TODO` and `FIXME` feed the TODO tool window and the editor
highlight. A string token is not a comment, so a `TODO` in a string is not found.

A `SpellcheckingStrategy` checks comments, string literals (escapes skipped) and the
names of declarations. Keywords, `use` paths, imported names and references are
not tokenized. The strategy lives in the optional `io.github.hhenson.hgl.spelling`
content module, which depends on the platform's `intellij.spellchecker` module, so
an IDE without it still loads the plugin.

## Live templates

`liveTemplates/HGL.xml` holds the declaration templates. Three contexts follow the grammar:
the top level after imports and before application statements (UNIT-2, UNIT-14), an unnamed
test context, and the declarations that begin a named test (TST-1). Each template names the
contexts that admit its declaration. A context needs a line of its own and rejects a line
inside an unfinished declaration. The HGL formatter lays out the inserted text.

## Surround With

Code > Surround With offers `if`, `if`/`else`, `for` and `while` for one or more
complete statements of a single body, with the comments between and around them.
A selection that cuts a statement, includes a declaration or spans two bodies
offers nothing. The new header goes in as `if condition {`, `for item in items {`
or `while condition {`; the formatter indents the result and the placeholder is
selected. A statement sharing its line with other code is moved to its own line.

## Formatting

Reformat Code and Enter share one layout over the PSI (SDOC-5). A
`FormattingService` formats files and selections; a `LineIndentProvider` and an
Enter-between-braces delegate indent new lines. The platform formatter model is
not used: NEWLINE is a parser token, not whitespace.

The layout changes only leading indentation, trailing spaces and blank lines.
Spaces between tokens stay as written because they carry meaning (LEX-27). Line
breaks between tokens are never removed, and one is added only between top-level
definitions, so each declaration, statement and generic application ends where it did.
A line takes one step (four spaces) per enclosing brace, parenthesis, bracket or
generic list opened on an earlier line, counted once per opening line. In a block
or at top level, a line inside a node that began on an earlier line continues it
(LEX-5) and takes one more step: `requires`, `expect`, `=>`, `->` and continued
operators. A `case` or `default` arm is such a node, so Enter after one of its
statements takes the same step. `else` and a body's brace on their own line keep the header's indent.
A continuation aligned under a token of the line above, such as a table of
expected values or a trailing comment, moves with that line instead, unless a
tab after either line's indent makes the columns move unevenly.
An empty line from Enter takes one more step after a token that cannot end the line.

A multi-line comment or text block moves with its first line only when every
other line can move by the same columns; its text is otherwise left as written.
A text block's value is therefore unchanged (LEX-25), as is a documentation
comment's once its common indent is removed (SDOC-2). A selection that touches
any line of such a token, its line break included, formats the token and its first
line whole; a selection's end is exclusive. Runs of blank lines collapse to one,
and a selection touching a run formats it whole. Top-level definitions are
separated by one blank line, placed before any comments above the next one;
consecutive imports, an application's consecutive statements (`bind`, `inject`,
store calls and run statements) and the file header are left as written. An added line
break copies the source's first line break (LEX-15). Two breaks never join into
one CRLF: after a lone CR a run keeps a blank line whose break starts with CR,
or else its first line's spaces, and an added LF goes before a lone CR. Tests
check that the corpus parses to the same tree after formatting and that a
second pass changes nothing.

## Move Statement

Move Statement Up/Down swaps whole units of one container: the file's declarations
after the header, a block's statements, a struct's fields, a test context's or native
body's members, or a switch arm's statements. A unit is one construct with its
annotations, its documentation comment (as Quick Documentation attaches it) and any
comment on its lines; a construct sharing a line with another moves with it. The
selection widens to whole units of the innermost container whose units start and end on
lines of their own. A unit swaps with the next unit or blank line of its container; at the
container's brace, header or edge the move is refused. A blank line between units moves the
same way; a blank line inside a construct (a text block, a comment, a continued expression)
selects that construct's unit. The platform's line mover never runs on HGL. Lines keep their indent.

## Toolbar targets

The IDE discovers applications in the source roots and test modules in the
test roots (source roots by default). With no configured roots it uses indexed
HGL sources under the project directory. Saving a source file updates its header. A path or source-root
change rebuilds the catalog. A module suite run before the catalog catches up reads current headers
from disk within the same roots or project scope, so excluded parts stay out. A Run builds its
command on the UI thread, so that walk runs on a background thread under a cancellable progress dialog.
An `hgl.json` that cannot be read counts as invalid settings; discovery keeps the rescan for the next change. Generated Run/Debug configurations live in the
IDE workspace. Removing a declaration retires its generated entry.

A module selection passes one `--test-path` per module part. A project
selection passes one filter per configured test root, or includes inline
tests across the source roots when test roots are empty. Both use the same
runner as file and folder selections, preserving dependency roots and test kind.

## Application and test debugging

The application gutter uses the same configuration and source roots for Run
and Debug. The Debug runner asks `hgl run --debug-build DIR` for its version 1
launch description. The IDE launches that executable under LLDB via
the platform’s experimental Debug Adapter Protocol API, checked against
both IDE versions. The optional HGL debug module declares its platform DAP,
debugger and native debugging dependencies. Its class loader owns the runner,
breakpoints and adapter provider. macOS launches the active Apple toolchain adapter with
`/usr/bin/xcrun lldb-dap`. Linux uses the adapter bundled with the IDE.
The supported build range is limited to the verified
platform branch. Before widening it, run Plugin Verifier and the native
breakpoint-and-resume test in both IDEs. Native line tables map breakpoints and stack
frames to the HGL file. The compiler writes bundled Core sources under
`debug-sources/`. Their `*.hgl.source` file type shares the HGL language
and line breakpoints. Module indexing, test discovery and on-save checks
use the primary `.hgl` file type.

A test configuration passes its Run selectors to `hgl test --debug-build DIR`.
Exit 0 returns the module launches in execution order and lists skipped cases.
A failed compiler-checked rejection returns exit 1 with a plan. The IDE reports
each failed rejection and its diagnostic, then runs the executable cases.
Source or native build errors return empty stdout and diagnostics on stderr.
The build error ends the debug request.

When the compiler supplies `sourceMap`, the IDE passes its build and installed
source roots to LLDB as path pairs for that launch. With the matching
`hgl-debug` package installed, native hgraph stack frames open their C++ source.

Compiler 2026.12.3 writes an HGL name into C++ with an `_hgl` suffix, or
`_1hgl` with each `_` escaped as `_1`. An older compiler writes `price_hgl`
for the HGL name `price_hgl`, so the spelling cannot select the scheme. The
runner reads the launching compiler's `--version` and gives each debug session
its scheme. Releases from 2026.12.3 are decoded; older releases and
unrecognized output keep native names.

Names are translated in one place, the protocol between the IDE and
`lldb-dap`, through the adapter's stream handle. Frame titles, variables,
types, values, suggestions and errors arrive with HGL names, so watch labels,
inline values and Set Value use them too. String and character literals are
not rewritten. An expression is sent with each name in its generated
spelling. Names LLDB rejects, such as C++ types and runtime members, are put
back and it is sent again, which keeps `price` and `price_hgl` distinct.

A hover only reads, and C++ cannot be proven free of effects from its text, so
`lldb-dap` is sent nothing but variable paths for it, which it follows without
running code. `HglHover` computes HGL's built-in operators over the values of
those paths, with the runtime's `i64` and `f64` rules. It reads a node's
endpoints from their summaries, and references and constant parameters through
further paths. Watches and Evaluate Expression stay C++.

Set Value in `lldb-dap` only reads literals. The plugin evaluates any other
text as a watch in the variable's frame and writes the resulting literal, and
writes an enum by the ordinal of the enumerator. The debugger console and
adapter output are LLDB's own and pass unchanged.

For each debug launch the plugin imports the scalar endpoint formatter from the hgraph SDK named by the compiler. The SDK supplies the runtime-specific layouts. Older SDKs retain the native debugger display.

The **Graph** debug tab follows predecessor and successor ports in the paused
graph instance. Selecting a link or Back keeps the breakpoint and evaluation
time. The SDK’s LLDB command indexes wiring and reads the selected node’s
endpoint values. The IDE passes the snapshot token with each navigation
request and clears its navigation history when execution resumes or the
frame changes. The view discards superseded replies and checks the snapshot
before displaying a linked node. Its reply and navigation tests run without
LLDB. Older SDKs show an availability message in the tab.

For a usable plan, LLDB starts each executable with the supplied arguments and
environment. Debug launches omit integration test deadlines. The IDE reads the
module’s results file at exit. It ignores a last line without a newline,
records that are not valid UTF-8 and records whose test number is not an
unsigned decimal. Once every test has an outcome, the next module runs even
after a failure. A trace `difference` counts as a failure. An unknown outcome
for a valid test number reports the original line as a failure. A missing
outcome stops the group. Neither `start` nor run records (`eval`, `cell`,
`ended`, `broke`) count as outcomes.
The temporary build lives until the group finishes.

## Validation

CI reruns `generateLexer` with `-PhglLexerMaxHeap=128m` and the build cache
disabled. This caps the forked JFlex JVM. Malformed clock recovery relies on
rule priority because complementing the complete clock prefixes exhausted a
4 GiB heap during NFA construction.

Run the lexer, parser, formatter, catalogue and product-independent checks
once in `test` (CLion). The restart check scans each example once. It restarts
at the first and last token of each file and at the first occurrence across
the corpus of each lexer state and adjacent token type pair. It compares
the token and its successor, including EOF. `gradle/ide-tests.gradle.kts` lists what runs once
and what needs the compiler. `HglTestTiersTest` checks that each listed test exists
and that no lexer or parser class runs twice. Run editor tests, including typing, reformat
actions and highlighting, in both `test` and `testRustRover`. Build the
distribution once, then pass that ZIP to Plugin Verifier for both products.
Each checkout gives the verifier a home under `build/pluginVerifier/home`, independent
of the configured Gradle build directory, so concurrent checkouts cannot delete one
another's extracted plugin. Simultaneous invocations in one checkout share that home
and must not run together. IDE artifacts still use the Gradle cache.
The checkout-boundary probe is a path-gated, real-process integration test; run it
with `python3 -m unittest discover -s tools/integration -p 'test_*.py'`. Ordinary
tool unit discovery does not include it.
These checks validate editor integration. Execution conformance runs through
the compiler and runtime.

`HglDebugSequenceTest` runs the debug runner across two modules in both IDEs
with a scripted compiler and debug adapter. It needs no compiler or LLDB, so
it is in the two normal tasks.

A separate JVM loads the packaged plugin using each IDE’s boot classpath and
resolves its debugger extensions with their installed plugin class loaders.

CI pins the compiler independently and exercises both IDEs with the native hgraph SDK.
The pin lives in `tools/test-compiler.pin`; `tools/build_test_compiler.sh` checks
out that revision, provisions the SDK named by its `HGRAPH_TAG` and builds
`hgl`, printing the `HGL_TEST_CLI` path. Set `HGL_TEST_CLI`,
`HGL_HGRAPH_SDK` and `HGL_HGRAPH_DEPS` and run `./gradlew integrationTest`
for the two compiler suites. The `compiler-integration` step unpacks the
compiler and SDK once. Both IDEs point `HGL_NATIVE_CACHE` at
`build/integration/native`. Before either integration suite starts, Gradle
builds the starter once per profile in separate output directories. Release
and Debug each need their own runtime and precompiled header in that cache.
Console tests watch JSON phase progress and report bounded output after 150 seconds
without progress or exit. The integration task timeout bounds the whole suite.

The tester uses `--configuration-cache --parallel -PhglTestMemoryGiB=28`
to run both IDEs in a pair together. Smaller or unspecified budgets order
the IDEs. The verifier runs separately from the test JVMs.
CI runs the Python release guards after the compiler build and requires
`tools/test_readme_release.py` to check the README pins against the pinned
compiler (`HGL_REQUIRE_PINNED_COMPILER`). Both IDEs build the starter and verify that its compilation database
includes the module and application. CLion also imports both generated C++ units.
In both IDEs the pinned compiler runs ordinary and integration tests separately
for a single file and a recursive folder with dependencies in another root.
A rejection owned by an integration test appears only in the integration run.
The same pinned compiler supplies the version 1 test launch plan.
Both IDEs check LLDB stops on the HGL assertion line for named, module
and project selections of each test kind. They check Step Over between HGL
assertions, the reported source line after a failed rejection or assertion,
and Continue and Stop across module boundaries.

## Performance baseline

Use a recursive checkout of hgl-project at `9d6b592` and run:

```sh
./gradlew --max-workers=1 -PhglBenchmarkWorkspace=/path/to/hgl-project \
    test --tests '*HglPerformanceBaselineTest' \
    testRustRover --tests '*HglPerformanceBaselineTest'
```

Each IDE imports the wrapper's 104 tracked HGL files into a fresh headless
project, including the compiler's copy of core. The CLion fixture disables
its background C++ backend, which can outlive a temporary project. Cold import measures VFS
insertion through HGL index readiness. First highlight includes opening
`collection_ticks.hgl`. The warm measurements use the forwarding `add_` call
in `core.hgl`, with overloads in `scalar_operators.hgl`. Completion opens
the IDE lookup. Navigation gathers Go to Declaration candidates before the
chooser opens. Both use 3 warmups and 20 samples (nearest-rank p95).

| Linux, JDK 25 | Cold import | First highlight | Completion p95 | Navigation p95 | After unrelated edit p95 | Indexed file visits per navigation |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| CLion 262.8665.262 | 619 ms | 1,015 ms | 16.64 ms | 0.31 ms | 0.27 ms | 14 |
| RustRover 262.8665.323 | 540 ms | 989 ms | 24.37 ms | 0.23 ms | 0.20 ms | 14 |

Both IDEs found 46 declarations across the two copies of core and visited
14 indexed files before and after an unrelated edit. Renaming one overload
removed it from navigation and exposed its new name in completion.
With 263 builds, listing every other module's exports at that empty prefix measured
23 to 30 ms completion p95 in CLion and 29 to 35 ms in RustRover, against 22 to 27 ms
without them. The first invocation at an empty prefix therefore lists none. Each run
writes its measurements to the test report as `HGL_BASELINE`. Times are
observations from one run per IDE.

## Releases

A published stable GitHub release triggers Marketplace publishing. Its
unprefixed YEAR.MONTH.COUNT tag must match `pluginVersion`, the checkout, and a
commit on `main`. A later commit of `main` must already record the version in
`tools/integration/released-versions.txt`; `tools/next_release.py` makes that
change, which also starts the next version. So `main` lists each version before
the Marketplace does, and the record check does not fail after a release. Manual
workflow runs validate an existing tag without publishing.

The GitHub release body supplies `RELEASE_NOTES`. JetBrains' Gradle Changelog
renderer converts its Markdown to HTML in the packaged `plugin.xml` change
notes. CI checks formatting and omitted notes by inspecting built ZIPs.

`prepareMarketplaceRelease` runs both IDE suites and verifies the chosen ZIP,
including its signature when author signing is configured. `publishPlugin`
depends on that task and uploads the same bytes. GitHub release assets expose
the installable ZIP directly; CI reports are separate artifacts. Credentials
come from Actions secrets and are not needed by normal builds.
