package de.behoerdenhelfer.content.model

import kotlinx.serialization.Serializable

/**
 * `dist/latest.json` — the only mutable file on the host. Points at the current
 * immutable config snapshot.
 */
@Serializable
data class LatestPointer(
    val config: Int,
    val configPath: String,
)

/** An immutable config snapshot (the manifest), published as `dist/config/<config>.json`. */
@Serializable
data class Manifest(
    val schemaVersion: Int = 1,
    val config: Int,
    val generatedAt: String,
    val forms: List<ManifestFormEntry>,
    val hints: List<ManifestHintsEntry>,
    /**
     * The singular office-type bundle (`docs/android-content-contract.md` §1.1). Optional:
     * the key is omitted entirely when the repo has no authorities content, so manifests
     * stay byte-compatible with clients that predate it.
     */
    val authorities: ManifestBundleEntry? = null,
    /** The situation → result content (contract §2), optional like [authorities]. */
    val wegweiser: ManifestBundleEntry? = null,
    /** What is switched on in the app. Without the key, and in older clients, everything is on. */
    val features: Features? = null,
) {
    /** Every published file the manifest references, for path uniqueness and immutability checks. */
    fun fileEntries(): List<FileEntry> =
        forms.flatMap { listOf(it.jsonDe, it.jsonEn, it.pdf) + it.translations.files() } +
            hints.flatMap { listOf(it.jsonDe, it.jsonEn) + it.translations.files() } +
            listOfNotNull(authorities, wegweiser).flatMap { listOf(it.jsonDe, it.jsonEn) + it.translations.files() }

    private fun Map<String, FileEntry>?.files(): List<FileEntry> = this?.values?.toList().orEmpty()
}

@Serializable
data class ManifestFormEntry(
    val formId: String,
    val version: Int,
    val minContentSchema: Int,
    val jsonDe: FileEntry,
    val jsonEn: FileEntry,
    val pdf: FileEntry,
    /**
     * Further languages by language code. Omitted when there are none, and ignored by clients
     * that only know German and English.
     */
    val translations: Map<String, FileEntry>? = null,
)

@Serializable
data class ManifestHintsEntry(
    val hintsId: String,
    val version: Int,
    val minContentSchema: Int,
    val jsonDe: FileEntry,
    val jsonEn: FileEntry,
    val translations: Map<String, FileEntry>? = null,
)

/** A singular de + en JSON bundle without an id of its own (`authorities`, `wegweiser`). */
@Serializable
data class ManifestBundleEntry(
    val version: Int,
    val minContentSchema: Int,
    val jsonDe: FileEntry,
    val jsonEn: FileEntry,
    val translations: Map<String, FileEntry>? = null,
)

@Serializable
data class FileEntry(
    val path: String,
    val sha256: String,
    val bytes: Long,
)
