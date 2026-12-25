package de.behoerdenhelfer.content.model

import kotlinx.serialization.Serializable

/**
 * `content/features.json`: the parts of the app that can be switched off without an app update. The same block goes into the
 * manifest. A new switch gets a default here, so the file stays valid until someone sets it.
 */
@Serializable
data class Features(
    /** "Code scannen": the QR code of an advice centre. Off hides every way there. */
    val codeScan: Boolean = true,
)
