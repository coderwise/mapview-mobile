# Working on mapview-mobile

Notes for maintainers and contributors. For what the libraries do, see the [README](README.md).

`:map-view-controls` is gone after 0.3.0: copy the controls from the
[sample](sample/common/src/commonMain/kotlin/com/coderwise/libs/sample/controls) instead of
depending on them.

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

The same workflow also accepts a manual `workflow_dispatch` (module + version inputs).
It needs these repo secrets (same values as the other coderwise repos —
`com.coderwise` namespace is already verified): `MAVEN_CENTRAL_USERNAME`,
`MAVEN_CENTRAL_PASSWORD`, `SIGNING_KEY_ID`, `SIGNING_PASSWORD`, `GPG_KEY_CONTENTS`.

Local, keyless (publishes as `0.0.0-LOCAL` unless `-PlibVersion` is given):

```bash
./gradlew :map-view:publishToMavenLocal
```
