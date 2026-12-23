package de.behoerdenhelfer.content.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class FormDto(
    val pages: List<PageDto>,
    val pdfAssetPath: String,
    val date: String? = null,
    /**
     * The form guide (documents, steps, tips, processing time, office), moved out of the
     * app per `docs/backend-reply-2026-09-20.md` step 3. Optional and ignored by older
     * clients, so it does not raise `minContentSchema`.
     */
    val guide: GuideDto? = null,
    /**
     * The further official forms ("Anlagen") that belong to this one, some always, some only after certain answers.
     * Ignored by older clients, so it does not raise `minContentSchema`.
     */
    val annexes: List<AnnexDto> = emptyList(),
    /**
     * Which fields ask for a member of the family, so the app can offer the people the user has saved.
     * Ignored by older clients, so it does not raise `minContentSchema`.
     */
    val people: List<PersonSlotDto> = emptyList(),
)

/** The fields for one person. The rows of a table are several slots of the same [group], in the order of the rows. */
@Serializable
data class PersonSlotDto(
    /** Who can be meant. `self` alone means always the applicant; the app then fills it in with the rest of the profile. */
    val who: List<PersonKind>,
    val group: String? = null,
    val firstName: String? = null,
    val lastName: String? = null,
    val birthDate: String? = null,
    /** One field for "Familienname, Vorname". */
    val fullName: String? = null,
    /** One field for the whole address. */
    val address: String? = null,
    /** How the person is related to the applicant, as free text. */
    val relation: String? = null,
    val ageFrom: Int? = null,
    val ageBelow: Int? = null,
) {
    val fields: List<String> get() = listOfNotNull(firstName, lastName, birthDate, fullName, address, relation)
}

@Serializable
enum class PersonKind {
    @SerialName("self")
    SELF,

    @SerialName("partner")
    PARTNER,

    @SerialName("child")
    CHILD,
}

/** One annex: either a form of this repo ([formId]) or an official PDF the app cannot fill in yet ([name] and [url]). */
@Serializable
data class AnnexDto(
    val formId: String? = null,
    /** The official short name, e.g. "Anlage UF". Printed on the form, so it is the same in every language. */
    val name: String? = null,
    val url: String? = null,
    /** All of them must hold. Without a condition the annex is always needed. */
    @SerialName("when") val conditions: List<AnnexConditionDto> = emptyList(),
    /** Set when one annex is needed for each child or person, not one for the whole application. */
    val per: AnnexPer? = null,
)

/** [field] plus exactly one of the four checks. */
@Serializable
data class AnnexConditionDto(
    val field: String,
    /** The same values as in `show_when`. */
    val value: String? = null,
    /** Holds when the question has any other answer than this one. */
    val not: String? = null,
    /** For a date of birth: the person is younger than this many years. */
    val ageBelow: Int? = null,
    val ageFrom: Int? = null,
)

@Serializable
enum class AnnexPer {
    @SerialName("child")
    CHILD,

    @SerialName("person")
    PERSON,

    /** Everyone in the household community from the age of 15. */
    @SerialName("person15")
    PERSON_15,
}

@Serializable
data class GuideDto(
    /** An id of the authorities bundle. */
    val authorityId: String,
    val processingWeeks: ProcessingWeeksDto? = null,
    val documents: List<GuideDocumentDto> = emptyList(),
    val steps: List<String> = emptyList(),
    val tips: List<String> = emptyList(),
)

@Serializable
data class ProcessingWeeksDto(
    val min: Int,
    val max: Int,
)

@Serializable
data class GuideDocumentDto(
    /** A name from the closed document set shared with the Wegweiser ([WegweiserValidator.DOCUMENTS]). */
    val id: String,
    val label: String,
    val whereToGet: String,
)

@Serializable
data class PageDto(
    val pageNumber: Int,
    val title: String,
    val fields: List<FieldDto>,
)

@Serializable
data class FieldDto(
    val name: String,
    val type: FieldType,
    val title: String,
    val children: List<FieldDto> = emptyList(),
    @SerialName("input_type") val inputType: InputType? = null,
    @SerialName("segment_lengths") val segmentLengths: List<Int>? = null,
    @SerialName("yes_option_id") val yesOptionId: String? = null,
    @SerialName("no_option_id") val noOptionId: String? = null,
    @SerialName("yes_no_option_hint") val yesNoOptionHint: String? = null,
    @SerialName("yes_no_option_selected") val yesNoOptionSelected: String? = null,
    @SerialName("profile_key") val profileKey: ProfileKey? = null,
    @SerialName("show_when") val showWhen: ShowWhenDto? = null,
    val hints: List<Int> = emptyList(),
    val exclusive: Boolean? = null,
    /** How the app checks what was typed. Older clients ignore it. */
    val validation: ValidationRule? = null,
    /** On an option of a "who lives with you" question: the members of the family it stands for. Older clients ignore it. */
    val person: PersonMatchDto? = null,
)

/** Members of the family by their relation and age: from [ageFrom] on, younger than [ageBelow]. */
@Serializable
data class PersonMatchDto(
    val who: List<PersonKind>,
    val ageFrom: Int? = null,
    val ageBelow: Int? = null,
)

/**
 * Every field type carries the content-schema level it was introduced in. When the
 * app gains a new field type, add it here with the *next* schema level — the
 * generator then computes each form's `minContentSchema` from the types it actually
 * uses, so old app versions know to skip content they cannot render.
 */
@Serializable
enum class FieldType(
    val sinceContentSchema: Int,
) {
    @SerialName("input")
    INPUT(1),

    /**
     * Segmented input group: several short `input` children rendered side by side
     * under one shared title. The group name is a synthetic UI id (never a PDF
     * field); the children carry the real PDF field names.
     *
     * With `segment_lengths` (one character count per child) the group is one
     * value split across PDF blocks, e.g. an 11-digit Steuer-ID as `[2, 3, 3, 3]`:
     * clients that know the key render a single input and distribute the value
     * over the children in order; older clients ignore it and keep the segmented
     * row, so it stays a level-2 feature.
     */
    @SerialName("input_row")
    INPUT_ROW(2),

    @SerialName("date")
    DATE(1),

    @SerialName("radio")
    RADIO(1),

    @SerialName("checkbox")
    CHECKBOX(1),

    @SerialName("yesno")
    YESNO(1),

    @SerialName("multiselect")
    MULTISELECT(1),

    @SerialName("option")
    OPTION(1),

    @SerialName("section_header")
    SECTION_HEADER(1),
}

/**
 * Keyboard hint for `input` fields. Purely presentational: clients parse leniently
 * and fall back to the text keyboard, so using it does not raise `minContentSchema`.
 */
@Serializable
enum class InputType {
    @SerialName("number")
    NUMBER,

    @SerialName("phone")
    PHONE,
}

@Serializable
enum class ValidationRule {
    @SerialName("steuer_id")
    STEUER_ID,

    @SerialName("iban")
    IBAN,

    @SerialName("plz")
    PLZ,

    /** A date up to today, such as a date of birth. */
    @SerialName("date_past")
    DATE_PAST,

    @SerialName("date_any")
    DATE_ANY,

    @SerialName("email")
    EMAIL,
}

@Serializable
enum class ProfileKey {
    FIRST_NAME,
    LAST_NAME,
    BIRTH_DATE,
    BIRTH_PLACE,
    STREET,
    HOUSE_NUMBER,
    POSTAL_CODE,
    CITY,
}

@Serializable
data class ShowWhenDto(
    val field: String,
    val value: String,
)
