package maestro.orchestra

/*
 * The artifact manifest types live in `maestro-utils`, in `maestro.utils.artifacts`. These aliases
 * keep the old names working for most Kotlin code.
 *
 * What still compiles through the old names: imports of the types (and `import
 * maestro.orchestra.ArtifactKind.*`), constructors, `copy`, enum constants, `values()`, `entries`,
 * `valueOf`, `when`, `::class`, companion constants written as `ArtifactManifest.SCHEMA_URL`, and
 * reading or writing the types with Jackson.
 *
 * What does not, and has to use `maestro.utils.artifacts` instead:
 * - an import of one enum constant or companion member, such as
 *   `import maestro.orchestra.ArtifactKind.SCREENSHOT`
 * - `Companion` written out, as in `ArtifactManifest.Companion.SCHEMA_URL` or an extension on
 *   `ArtifactManifest.Companion`
 * - Java code, which can't see a Kotlin type alias
 *
 * The classes' runtime names are now `maestro.utils.artifacts.*`, so a jar compiled against the old
 * names has to be recompiled.
 */

typealias ArtifactKind = maestro.utils.artifacts.ArtifactKind

typealias ArtifactFormat = maestro.utils.artifacts.ArtifactFormat

typealias ArtifactEntry = maestro.utils.artifacts.ArtifactEntry

typealias ArtifactManifest = maestro.utils.artifacts.ArtifactManifest
