# HGL for JetBrains IDEs

Review HGL code in CLion and RustRover with one plugin. The plugin provides
highlighting, folding, documentation, a structure view, completion and
navigation for `.hgl` files. Run a named test or application from its gutter icon.
The editor highlights and completes all five service interface kinds, including
`publish`. Compiler 2026.12.18 checks all five and runs them on hgraph.
The editor also completes `dispatch` and `mesh` declarations, `x as S` casts
and `with key { ... }` clauses. Compiler 2026.12.18 checks `dispatch` with
an atomic abstract struct as selector, but the hgraph target cannot emit
the call yet. The compiler rejects `mesh`, expression casts and key clauses.
Use **Go to Declaration** on fields such as `quotes[-1].bid` and **Rename**
on the bounds of a slice such as `x[a:b:c]`. Compiler 2026.12.18 supports
slices of tuples, positional packs and fixed lists. You can now also slice
live strings, bytes and lists on hgraph. In `prices[::step]`, a new `step`
selects from the latest list even when `prices` hasn't changed.
Completion offers `is_contiguous` on byte buffers and, with the Core source
in the project, `used_bytes` and
`kept_bytes` after `inject buffer_pool`.
Click **Implemented by** beside an operator to browse overloads by signature,
including those added by other modules that import it. Click **Implements**
beside an HGL or native implementation to jump back to its operator.
**Go to Implementation** on an operator or a call lists the same candidates visible there;
**Go to Super** inside an implementation goes to its operator.
Choose **Navigate → Symbol** to find a module-level function, operator, type or
constant by name in any `.hgl` file of the project.
Inside the parentheses of a call or struct constructor, choose **View → Parameter Info** to see
each candidate's signature with the current parameter highlighted.
When calling a callback, complete a named argument or use Go to Declaration
on its label to jump to the parameter in the callback type. Inside a configured
compound assignment such as `x +={ }`, complete options from the compound
identity's candidates and use Go to Declaration on a label to jump to its declaration.
The options of an operator in a `requires`, such as `eq_{abs: f64}(T, T)`, complete and navigate too.
Choose **Code → Reformat Code** to indent a file or selection, and press Enter to indent the
new line. Formatting changes only leading indentation, trailing spaces and blank lines, so text
blocks, documentation comments and line breaks keep their meaning.
Typing `"` inserts its closing quote, and typing `"""` closes a text block. The IDE's
quote insertion setting turns both off.
Press **Ctrl+Shift+Up/Down** (Move Statement) to move a statement, struct field or declaration,
with its documentation comment, past its neighbour in the same block.

Type an abbreviation on a line of its own where a declaration may start, then press Tab:

| Abbreviation | Declaration |
| --- | --- |
| `fn` | `fn` |
| `cfn` | `const fn` |
| `struct` | `struct` |
| `operator` | `operator` and an `impl const fn` |
| `test` | named `test` |

## Language sources

[hgl_spec](https://github.com/hhenson/hgl_spec) owns the language rules.
[hgl_core](https://github.com/hhenson/hgl_core) owns core declarations and
conformance fixtures. Their merged revisions are pinned under `spec/`. CI pins the compiler separately for diagnostics and execution tests.

| Pin | Revision |
| --- | --- |
| hgl_spec | `5f14367558c582418bae39235a6864af74f18e56` |
| hgl_core | `3a89eaca2e4d0144519ee09e9b4742615a435665` |
| hgl-compiler (`tools/test-compiler.pin`) | `16160e181a092fa4a8fb3921a13e54fc422b2924`, release 2026.12.18 |
| hgraph SDK (the compiler's `HGRAPH_TAG`) | 0.9.41 |

Build, Run and Test pass `--target hgraph`, so use compiler 2026.12.2 or later.
Compiler 2026.12.18 uses hgl_spec `ab30b024` and bundles hgl_core `7dbfd453`.
The IDE reports **Core skew** because the editor still uses the revisions above.
Build probes the compiler first and stops before launching one older than
2026.12.2, naming the version to install. Run and Test probe while the compiler
runs and report a version problem only if the run fails. A failure under any
other release names the tested release.

Run `tools/refresh_test_data.sh` after changing the pins. The parser corpus
includes complete modules and applications from both specifications, language
declaration examples, core mapping declarations and every core HGL file.
[Fixture sources](src/test/testData/parser/SOURCES.md) records their revisions.

## Build and install

Use JDK 25 and clone with `--recurse-submodules`. The build downloads CLion
2026.3.0.1 and tests the same plugin in RustRover 2026.3.1. To use an installed IDE, pass `-PplatformLocalPath=/path/to/IDE`.

```sh
./gradlew test testRustRover buildPlugin
./gradlew verifyPlugin
```

Install `build/distributions/hgl-jetbrains-plugin-2026.12.13.zip` through
Settings → Plugins → Install Plugin from Disk in either IDE. The plugin
supports the 2026.3 platform from build 263.7307.257 through 263.*.

## Create an HGL project

Choose **New Project → HGL**, select a directory, and click **Create**.
Run `application hello.main` from the gutter in `src/main.hgl` to publish
`"Hello, world!"` once. Run the named test `says_hello` beside `greeting`
in `src/hello.hgl`.

**Settings → Build, Execution, Deployment → HGL** edits the `build` section
of `hgl.json`. Commit this file to share the compiler command, source and test roots,
and output paths. Paths are relative to the project or absolute. A workspace
compiler override is private to your IDE. Existing projects retain their
runner settings until they save shared build settings.

| Directory | Purpose |
| --- | --- |
| `src/` | Application, module, and inline tests |
| `build/` | Compiler workspace for Build, Run and Test |
| `bin/` | Destination reserved for standalone binaries |
| `docs/` | Generated HTML site and IDE documentation model |

Choose **Build → Build HGL Project → Release** or **Debug**. Both modes are
also on the Build HGL toolbar button. Release writes to the configured build
directory. Debug writes to its `debug/` subdirectory and includes native
debug symbols. Both require a
compiler with `hgl build --compile-commands`. CLion loads the generated C++
and its compiler flags into the open project. Build again after changing the
HGL sources to refresh the C++ model. RustRover reports the location of
`compile_commands.json` in the configured build directory.

The Build tool window shows the compiler's output as it arrives. The compiler
prints nothing while it compiles C++, so the IDE reports the elapsed time and
the build tools running; the first build can take several minutes. Stop or
Cancel ends the compiler and its build tools. When a build, run or test fails
and the compiler is not the release this plugin was tested with, the message
names both versions, the hgl_core revisions and what to update. `hgl --version`
does not report a compiler's hgl_core, so the IDE names the plugin's pin and the
tested compiler build's, and the build log notes when they differ.

Choose **Clean and Rebuild Release** or **Clean and Rebuild Debug** in the same
menu to remove stale generated files and rebuild that profile. Build and these
actions require compiler 2026.12.2 or later.

Click **Generate HGL Documentation** on the main toolbar or in **Build**.
Choose **Open documentation** in the completion notification to read the site.
For an older, unmarked site, set **Documentation directory** to a fresh
directory before generating. Subsequent runs update that site in place.
The equivalent compiler commands for the starter are:

```sh
hgl doc src --out docs
hgl doc src --format json --out docs
```

## Code documentation

Documentation comments start folded. Expand `/**...*/` to edit the comment.
Hover over a declaration or a resolved name to see its written signature and
the summary from its `/** ... */` comment. **View → Quick Documentation**
shows the full comment, including HGL sections such as `Args:`, `Returns:`
and `Examples:`. Hover over a parameter, a named call argument, or a generic
to see its own entry from `Args:` or `Type Args:`. The IDE renders CommonMark
and tables. Quick Documentation labels HGL fences under `Examples:` as
**Runnable example**. It labels `hgl no-run` fences and HGL fences elsewhere
as **Shown example**. Fenced formulas and diagrams display their source.

Hover over a capability property such as `clock.now` to read its documentation.
With Core source in the project, completion lists the properties and Go to
Declaration opens the selected one.

To run one documentation example, paste its printed name, such as
`demo::Box.value#example-1`, into an **HGL Test** run configuration with
the project’s source roots.

For modules outside the project, use a version 1, 2 or 3 `documentation.json` export.
New projects read it from the configured documentation directory. Use **Documentation model override** in the HGL build settings for another file. Generate it with the compiler’s JSON format:

```sh
hgl doc path/to/library --format json --out .
```

Hover reads the export for selectively imported names, module aliases and the
core prelude. Project source takes precedence, including unsaved edits.

## Compiler diagnostics on save

Save an HGL file to see compiler errors and warnings in the editor. Hover
over an underline for its code, message and related locations. In
**Settings → Build, Execution, Deployment → HGL**, you can override
the compiler path. Set source roots for multi-file programs.
**Check HGL sources on save** is enabled by default in trusted
projects.

## Run an HGL application or test

Open the **Run/Debug** dropdown. **HGL Applications** lists each application by
name. **HGL Tests** offers these selections for both Run and Debug.

| Selection | Cases |
| --- | --- |
| `prices — Tests` | Ordinary tests in every part of module `prices` |
| `prices — Integration Tests` | Integration tests in every part of `prices` |
| **All HGL Tests** | Ordinary tests across the configured test roots (source roots by default) |
| **All HGL Integration Tests** | Integration tests across the same roots |

Right-click an HGL file or folder in the **Project** window, or right-click an
HGL editor tab. Choose **Run HGL Tests** for ordinary tests or **Run HGL
Integration Tests** for integration tests. A folder includes its subfolders.
Both actions open **Test Results**. Rerun keeps the selected path and test kind.

To include a library when running a test folder, right-click the folder and choose
**Configure HGL Test Roots… → Add to tests**. Use **Browse…** under **Source roots**
to add the library. You can also paste one path per line. For an `hgl-project` checkout:

| Setting | Path |
| --- | --- |
| **Source roots** | `hgl_core/hgl` |
| **Test roots** | `hgl_core/tests` |

Running **Run HGL Tests** on `hgl_core/tests` then uses
`hgl test --target hgraph --test-path hgl_core/tests -- hgl_core/hgl hgl_core/tests`
with the configured build directory. A file or subfolder narrows the selection.
Leave **Test roots** empty for projects with inline tests.

You can reopen **Configure HGL Test Roots…** from the Test Results options menu
or from **Run → Edit Configurations…** in any HGL test configuration. The
dialog updates `hgl.json` for everyone who uses the project. If compilation fails
before any test runs and source roots are empty, the result points to this menu.

Right-click a folder and choose **Mark Directory as → HGL Source Root** to add it to
the source roots in `hgl.json`; **Unmark HGL Source Root** removes it. Marked folders show
their own teal icon in the **Project** window.

Run from the gutter or a run configuration on a file outside the source roots passes
the folder its module path is relative to for that run, together with the roots, and
a notification asks whether to add it to the roots. The configuration records the folder
as **Extra source root**, so a rerun behaves the same. With no such folder the run is
refused, with a message.

A selection within a source root requires `hgl test --test-path`.
Integration-only runs require `hgl test --integration-only`.

Click the gutter triangle beside an `application` header, a named `test`,
or an `integration_test`. For `application demo.backtest`, the IDE runs
`hgl run --application demo.backtest` with the configured roots. The Run
window shows the output and exit status. Tests open the JetBrains test results
tree. Select a failed or skipped case for the compiler's reason. The root
retains the full output. Rerun repeats the same selection.

To debug, set a line breakpoint on an executable HGL statement and choose
**Debug** from the application gutter. The Debug window opens the HGL source
at the breakpoint. Resume to see timestamped publications in its console.
Application debugging requires `hgl run --debug-build`. Test debugging requires
`hgl test --debug-build`. Use **Debug** on a named test or on a suite
configuration. A selection spanning modules opens one LLDB session per module,
in order. Continue after a breakpoint to proceed. Stop cancels the remaining
modules. Integration test timeouts are suspended while debugging. A failed
compiler-checked rejection appears with its diagnostic. Other executable tests
still run.

Step Over follows HGL assertions. Step Into can open bundled Core HGL from the
debug build. The IDE highlights its `*.hgl.source` files. Breakpoints in those
copies apply to that debug session. Function ends map to their HGL closing lines.

On macOS the plugin
uses Apple's LLDB adapter from the active developer tools. Run
`xcrun --find lldb-dap` to check its location. On Linux it uses the IDE's
bundled LLDB adapter.

On Apple Silicon, install the compiler with `brew install hhenson/hgraph/hgl`.
Both IDEs look for `hgl` on their console `PATH`, then in `/opt/homebrew/bin`
on macOS. This also lets the C++ runner find Homebrew’s CMake and Ninja.
The formula bundles the native SDK. With no roots configured, a file or folder
run uses the selected location as its only input.

## Marketplace releases

Add `PUBLISH_TOKEN` as a repository Actions secret using a token from
[Marketplace → My Tokens](https://plugins.jetbrains.com/author/me/tokens).
The initial Marketplace listing must already exist.

1. On the commit of `main` to release, run `tools/next_release.py` (add the next version to
   start a new month) and land its change **before** publishing. It records the version in
   `tools/integration/released-versions.txt`, moves `pluginVersion` and the README to the next
   one and starts its notes. It prints the commit to release; name it in the pull request.
2. Publish a GitHub release whose unprefixed YEAR.MONTH.COUNT tag matches the version, for example
   `2026.12.1`. Choose the printed commit as its target, not the tip of `main`, and paste in
   `docs/release-notes/VERSION.md`. The workflow publishes nothing until `main` on GitHub records
   the version; if it stops there, land step 1 and run it again. Never reuse a released or
   recorded version. The release guards fail when `pluginVersion` is
   recorded or tagged on another commit, and when a release is missing from the record.
   The forge gate checks the record against the Marketplace's published versions, and CI checks
   it against the release tags, which the forge checkout does not carry.
3. The workflow tests both IDEs, verifies the ZIP, uploads it to Marketplace,
   and attaches the installable ZIP directly to the GitHub release.

Write Markdown in the GitHub release description before publishing. The build
converts headings, lists, emphasis, links and code to HTML change notes for
Marketplace and the IDE. Later edits to the release description do not change
an uploaded ZIP. Local builds can supply Markdown through `RELEASE_NOTES`;
unset or blank notes are omitted.

Drafts and prereleases are not published to Marketplace. Each upload needs a
new version; `0.2.0` was uploaded manually. JetBrains reviews updates before
making them available.

For a dry run, use **Actions → Marketplace release → Run workflow** with an
existing version tag on `main`. This runs the checks and produces the ZIP
without publishing. Locally, run `./gradlew prepareMarketplaceRelease`.
The resulting ZIP is under `build/marketplace/`; CI stores reports separately.

Author signing is optional. To enable it, add both `CERTIFICATE_CHAIN` and
`PRIVATE_KEY` as Actions secrets, plus `PRIVATE_KEY_PASSWORD` if the key is
encrypted. A partial signing configuration fails the build. The signed ZIP
is signature-checked and compatibility-checked before publication.
See [JetBrains signing](https://plugins.jetbrains.com/docs/intellij/plugin-signing.html).

[Design](docs/design.md) describes the editor/compiler boundary.
[Project rules](AGENTS.md) apply to development. Licensed under [MIT](LICENSE).
