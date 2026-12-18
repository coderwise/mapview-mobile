# Working on mapview-mobile

Notes for maintainers and contributors. For what the libraries do, see the [README](README.md).

`:map-view-controls` is gone after 0.3.0: copy the controls from the
[sample](sample/common/src/commonMain/kotlin/com/coderwise/libs/sample/controls) instead of
depending on them.

## Contributing

Issues and pull requests are welcome. For a bigger change, open an issue first so the approach can be
agreed before you write it.

**Build and test.** JDK 21 and the Gradle wrapper are enough for the desktop and Android host tests:

```bash
./gradlew desktopTest testAndroidHostTest
```

The iOS tests need a Mac (`./gradlew iosSimulatorArm64Test`), and the browser tests need Chrome
(`./gradlew :map-view:jsBrowserTest :map-view:wasmJsBrowserTest`, and the same for the other modules).
CI runs these on every pull request: [`ci.yml`](.github/workflows/ci.yml). The sample apps live under
[`sample/`](sample); the web one is published at <https://coderwise.com/mapview-mobile/>.

**Pull requests.**
- Keep one change per pull request, and say what it does and why in the description.
- A bug fix comes with a test that fails without it, where the code can be tested at all.
- The libraries stay pure Kotlin on Compose: no `expect`/`actual` in the modules, and no dependencies
  beyond Compose and kotlinx.coroutines. A change that needs one is worth an issue first.
- Public API is still `0.x` and can change, but a change to it should say so in the description.
- Measurements help for performance changes: say what you ran, on which target, and the frame times
  before and after.

## Publishing

Modules are released via the
[vanniktech maven-publish](https://vanniktech.github.io/gradle-maven-publish-plugin/)
plugin (Central Portal upload, GPG signing, sources/javadoc jars).

**The release tag is the single source of truth for the version.** Tag a module
release as `<module>-v<version>`; the [`publish`](.github/workflows/publish.yml)
workflow parses it, passes `-PlibVersion`, and publishes **only that module**.

**Release the modules in lockstep**, at one version, `:map-view-core` and then `:map-view` first.
`:map-view-tiles` and the modules after it record the version they were built against in their
POMs, so a mixed release would have one asking for a `:map-view` that does not exist:

```bash
for m in map-view-core map-view map-view-tiles map-view-tiles-raster map-view-tiles-vector map-view-geojson; do
  git tag $m-v0.1.0 && git push origin $m-v0.1.0
done
```

> **Note:** the publish workflow runs on a **macOS** runner (required for the iOS
> Kotlin/Native targets), which bills GitHub Actions minutes at **10×**. Validate
> locally with `publishToMavenLocal` first; publish deliberately.

### Maven Central limits: no release until they are sorted

**Status, 2026-12-18: map-view cannot be released.** Sonatype caps the `coderwise` namespace's
publishing per month, across every coderwise repo (this one and libs.mobile share it). As of
mid-December 2026:

- **Files:** 1,000 a month. December usage was 1,216, over the limit.
- **Releases:** 7 a month. 6 were used, all by map-view `0.5.0` (one per module).
- **Reset:** 2027-01-01. A publish before then fails at the Central upload; re-running it does not
  help.
- **Lifting it:** only from Sonatype's side, through the limit-increase request in the Usage Center
  banner at <https://central.sonatype.com/publishing/usage?org=coderwise>.

What this costs a release: six of the month's seven releases, one per module, and the files. The
modules publish in Kotlin 2.5's archive format (`kotlin.publicationFormat=KOTLIN_ARCHIVE` in
`gradle.properties`, experimental): the iOS, macOS, JS and Wasm targets go in one `.kar.xz` per
module, and only the root, Android and desktop artifacts are separate. Locally that is 17 files a
module and 102 for all six, against about 300 with an artifact per target; Central adds checksums
and signatures, so its count is higher. Apps consuming them need Kotlin 2.5 for those targets, which
the klibs already required.

Until a release goes out, apps that need what is on `main` (MapsOn, for one) build against
`publishToMavenLocal` at `0.6.0-LOCAL`, and their commits that depend on it cannot be pushed:
their CI would not find the version. Update this section when the limit is lifted.

### Manual publish

The same workflow also accepts a manual `workflow_dispatch` (module + version inputs).
It needs these repo secrets (same values as the other coderwise repos —
`com.coderwise` namespace is already verified): `MAVEN_CENTRAL_USERNAME`,
`MAVEN_CENTRAL_PASSWORD`, `SIGNING_KEY_ID`, `SIGNING_PASSWORD`, `GPG_KEY_CONTENTS`.

Local, keyless (publishes as `0.0.0-LOCAL` unless `-PlibVersion` is given):

```bash
./gradlew :map-view:publishToMavenLocal
```
