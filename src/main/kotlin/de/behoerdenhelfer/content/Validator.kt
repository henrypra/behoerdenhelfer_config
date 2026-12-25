package de.behoerdenhelfer.content

import de.behoerdenhelfer.content.model.Features
import de.behoerdenhelfer.content.model.FieldDto
import de.behoerdenhelfer.content.model.FieldType
import de.behoerdenhelfer.content.model.FormDto
import de.behoerdenhelfer.content.model.HintsCatalogDto
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.streams.asSequence

data class Violation(
    val scope: String,
    val message: String,
) {
    override fun toString(): String = "[$scope] $message"
}

/**
 * Refuses to publish broken content — the same checks the app enforces in its
 * integration tests. Runs via `./gradlew validate` and as the first step of
 * `generate`.
 */
class Validator(
    private val pdfFieldNames: (Path) -> Set<String> = PdfFieldReader::fieldNames,
    private val pdfRadioStates: (Path) -> Map<String, Set<String>> = PdfFieldReader::radioStates,
    private val authoritiesValidator: AuthoritiesValidator = AuthoritiesValidator(),
    private val wegweiserValidator: WegweiserValidator = WegweiserValidator(),
) {
    private val json = Json

    fun validate(layout: ContentLayout): List<Violation> {
        val violations = mutableListOf<Violation>()
        val hintNumbers = validateHints(layout, violations)
        val forms = layout.discoverForms()
        forms.forEach { bundle ->
            validateForm(bundle, hintNumbers, violations)
        }
        val formIds = forms.map { it.formId }.toSet()
        val authorityIds = authoritiesValidator.validate(layout, formIds, violations)
        forms.forEach { bundle -> validateGuide(bundle, authorityIds, violations) }
        forms.forEach { bundle -> validateAnnexes(bundle, formIds, violations) }
        forms.forEach { bundle -> validatePeople(bundle, violations) }
        wegweiserValidator.validate(layout, formIds, authorityIds, violations)
        TranslationValidator.validate(layout, violations)
        validateFeatures(layout, violations)
        validateNoOrphanFiles(layout, violations)
        return violations
    }

    /** A misspelt switch would silently do nothing, so only known names and true or false pass. */
    private fun validateFeatures(
        layout: ContentLayout,
        violations: MutableList<Violation>,
    ) {
        if (!Files.isRegularFile(layout.featuresFile)) return
        try {
            json.decodeFromString<Features>(Files.readString(layout.featuresFile))
        } catch (e: Exception) {
            violations += Violation("features", "cannot read ${layout.featuresFile.name}: ${e.message}")
        }
    }

    /** Validates all hints catalogs and returns the set of valid hint numbers. */
    private fun validateHints(
        layout: ContentLayout,
        violations: MutableList<Violation>,
    ): Set<Int> {
        val numbers = mutableSetOf<Int>()
        layout.discoverHints().forEach { bundle ->
            val hintsId = bundle.hintsId
            val de = parseHints(bundle.jsonDe, hintsId, violations)
            val en = parseHints(bundle.jsonEn, hintsId, violations)
            if (de == null || en == null) return@forEach
            val deNumbers = de.hints.map { it.number }
            val enNumbers = en.hints.map { it.number }
            if (deNumbers.size != deNumbers.toSet().size) {
                violations += Violation(hintsId, "duplicate hint numbers in ${bundle.jsonDe.name}")
            }
            if (deNumbers != enNumbers) {
                violations += Violation(hintsId, "de and en hints catalogs list different hint numbers")
            }
            numbers += deNumbers
        }
        return numbers
    }

    private fun parseHints(
        file: Path,
        hintsId: String,
        violations: MutableList<Violation>,
    ): HintsCatalogDto? {
        if (!Files.isRegularFile(file)) {
            violations += Violation(hintsId, "missing hints file $file")
            return null
        }
        return try {
            json.decodeFromString<HintsCatalogDto>(Files.readString(file))
        } catch (e: Exception) {
            violations += Violation(hintsId, "cannot parse ${file.name}: ${e.message}")
            null
        }
    }

    private fun validateForm(
        bundle: FormBundle,
        hintNumbers: Set<Int>,
        violations: MutableList<Violation>,
    ) {
        val de = parseForm(bundle.jsonDe, bundle.formId, violations)
        val en = parseForm(bundle.jsonEn, bundle.formId, violations)
        if (de == null || en == null) return

        StructureComparator.firstDifference(de, en)?.let {
            violations += Violation(bundle.formId, "de/en structural drift: $it")
        }
        if (de.pdfAssetPath.isBlank()) {
            violations += Violation(bundle.formId, "pdfAssetPath is blank")
            return
        }
        val pdf = bundle.pdf(de.pdfAssetPath)
        if (!Files.isRegularFile(pdf)) {
            violations += Violation(bundle.formId, "pdfAssetPath '${de.pdfAssetPath}' does not exist in ${bundle.dir}")
            return
        }

        val namesInPdf =
            try {
                pdfFieldNames(pdf)
            } catch (e: Exception) {
                violations += Violation(bundle.formId, "cannot read PDF '${de.pdfAssetPath}': ${e.message}")
                return
            }
        if (namesInPdf.isEmpty()) {
            violations +=
                Violation(
                    bundle.formId,
                    "'${de.pdfAssetPath}' has no AcroForm fields — flattened print copy, use the fillable original",
                )
        } else {
            pdfTargetingNames(de).forEach { name ->
                if (name !in namesInPdf) {
                    violations += Violation(bundle.formId, "field '$name' not found in PDF '${de.pdfAssetPath}'")
                }
            }
            validateYesNoStates(bundle, de, pdf, violations)
        }

        val allNames = mutableSetOf<String>()
        walkFields(de) { allNames += it.name }
        walkFields(de) { field ->
            field.showWhen?.let { showWhen ->
                if (showWhen.field !in allNames) {
                    violations +=
                        Violation(
                            bundle.formId,
                            "field '${field.name}' has show_when on unknown field '${showWhen.field}'",
                        )
                }
            }
        }

        walkFields(de) { field ->
            field.hints.forEach { number ->
                if (number !in hintNumbers) {
                    violations += Violation(bundle.formId, "field '${field.name}' references unknown hint $number")
                }
            }
        }

        walkFields(de) { field ->
            if (field.type == FieldType.INPUT_ROW) {
                if (field.children.isEmpty()) {
                    violations += Violation(bundle.formId, "input_row '${field.name}' has no children")
                }
                field.children.filter { it.type != FieldType.INPUT }.forEach { child ->
                    violations +=
                        Violation(
                            bundle.formId,
                            "input_row '${field.name}' has non-input child '${child.name}' (${child.type})",
                        )
                }
                field.segmentLengths?.let { lengths ->
                    if (lengths.size != field.children.size) {
                        violations +=
                            Violation(
                                bundle.formId,
                                "input_row '${field.name}' has ${lengths.size} segment_lengths " +
                                    "but ${field.children.size} children",
                            )
                    }
                    if (lengths.any { it < 1 }) {
                        violations +=
                            Violation(bundle.formId, "input_row '${field.name}' has a segment length below 1")
                    }
                }
            } else if (field.segmentLengths != null) {
                violations +=
                    Violation(bundle.formId, "field '${field.name}' has segment_lengths but is not an input_row")
            }
        }
    }

    /**
     * Both answers of a yes/no question must name a different state of the PDF's radio group. An
     * id the group doesn't know ticks no box: the question stays empty on the official form
     * although the person answered it.
     */
    private fun validateYesNoStates(
        bundle: FormBundle,
        form: FormDto,
        pdf: Path,
        violations: MutableList<Violation>,
    ) {
        val statesByName = pdfRadioStates(pdf)
        walkFields(form) { field ->
            if (field.type != FieldType.YESNO) return@walkFields
            val states = statesByName[field.name] ?: return@walkFields
            val yes = field.yesOptionId
            val no = field.noOptionId
            listOf(yes, no).filter { it == null || it !in states }.forEach {
                violations +=
                    Violation(bundle.formId, "field '${field.name}': option id '$it' ticks no box, the PDF knows ${states.sorted()}")
            }
            if (yes != null &&
                yes == no
            ) {
                violations += Violation(bundle.formId, "field '${field.name}': yes and no have the same option id")
            }
        }
    }

    /**
     * The optional `guide` block of both language files: office id from the authorities
     * bundle, document ids from the closed set, sane processing time, plain text.
     * Structural de/en parity is part of [StructureComparator].
     */
    private fun validateGuide(
        bundle: FormBundle,
        authorityIds: Set<String>,
        violations: MutableList<Violation>,
    ) {
        listOf(bundle.jsonDe, bundle.jsonEn).forEach { file ->
            val guide = parseForm(file, bundle.formId, mutableListOf())?.guide ?: return@forEach

            fun violation(message: String) {
                violations += Violation(bundle.formId, "${file.name}: guide $message")
            }
            if (guide.authorityId !in authorityIds) violation("references unknown authority '${guide.authorityId}'")
            guide.processingWeeks?.let { weeks ->
                if (weeks.min < 0 || weeks.max < weeks.min) violation("processingWeeks ${weeks.min}–${weeks.max} is not a valid range")
            }
            guide.documents
                .groupBy { it.id }
                .filterValues { it.size > 1 }
                .keys
                .forEach { violation("lists document '$it' twice") }
            val texts =
                guide.documents.flatMap { doc ->
                    if (doc.id !in WegweiserValidator.DOCUMENTS) violation("uses unknown document '${doc.id}' (closed set)")
                    listOf("document '${doc.id}' label" to doc.label, "document '${doc.id}' whereToGet" to doc.whereToGet)
                } + guide.steps.map { "step" to it } + guide.tips.map { "tip" to it }
            texts.forEach { (where, text) ->
                if (text.isBlank()) violation("$where is blank")
                if (WegweiserValidator.HTML_PATTERN.containsMatchIn(text)) violation("$where contains HTML")
                if (WegweiserValidator.MARKDOWN_PATTERN.containsMatchIn(text)) violation("$where contains Markdown")
            }
        }
    }

    /**
     * The `annexes` of a form: each names a form of this repo or an official PDF, and every condition points at an answer
     * that can really be given. A typo would otherwise mean that nobody is told about a missing annex. English is covered
     * by [StructureComparator].
     */
    private fun validateAnnexes(
        bundle: FormBundle,
        formIds: Set<String>,
        violations: MutableList<Violation>,
    ) {
        val form = parseForm(bundle.jsonDe, bundle.formId, mutableListOf()) ?: return
        val fields = mutableMapOf<String, FieldDto>()
        walkFields(form) { fields[it.name] = it }
        form.annexes.forEach { annex ->
            val where = "annex '${annex.formId ?: annex.name}'"

            fun violation(message: String) {
                violations += Violation(bundle.formId, "$where $message")
            }
            val isForm = annex.formId != null && annex.name == null && annex.url == null
            val isPdf = annex.formId == null && !annex.name.isNullOrBlank() && annex.url != null
            if (!isForm && !isPdf) violation("needs either a formId or a name and a url")
            annex.formId?.let { if (it !in formIds || it == bundle.formId) violation("is not another form of this repo") }
            annex.url?.let { if (!it.startsWith("https://")) violation("url '$it' is not https") }
            annex.conditions.forEach { condition ->
                val field = fields[condition.field]
                val checks = listOfNotNull(condition.value, condition.not, condition.ageBelow, condition.ageFrom)
                if (checks.size != 1) violation("condition on '${condition.field}' needs exactly one check")
                if (field == null) {
                    violation("depends on unknown field '${condition.field}'")
                } else {
                    val answer = condition.value ?: condition.not
                    if (answer != null && answer !in field.possibleAnswers()) {
                        violation("depends on '${condition.field}' being '$answer', which is not one of its answers")
                    }
                    if (answer == null && field.type != FieldType.DATE) violation("needs a date for the age, not '${condition.field}'")
                }
            }
        }
    }

    /** A person slot names fields of this form that hold text or a date, and the slots of a group ask for the same people. */
    private fun validatePeople(
        bundle: FormBundle,
        violations: MutableList<Violation>,
    ) {
        val form = parseForm(bundle.jsonDe, bundle.formId, mutableListOf()) ?: return
        val fields = mutableMapOf<String, FieldDto>()
        walkFields(form) { fields[it.name] = it }

        fun violation(message: String) {
            violations += Violation(bundle.formId, "people: $message")
        }
        walkFields(form) { field ->
            field.person?.let { person ->
                if (field.type != FieldType.OPTION) violation("'${field.name}' has a person, but only an option can stand for somebody")
                if (person.who.isEmpty()) violation("'${field.name}' says nobody it is for")
            }
        }
        form.people.forEach { slot ->
            if (slot.who.isEmpty()) violation("a slot says nobody it is for")
            if (slot.fields.isEmpty()) violation("a slot has no fields")
            slot.fields.forEach { name ->
                val expected = if (name == slot.birthDate) FieldType.DATE else FieldType.INPUT
                val field = fields[name]
                if (field == null) {
                    violation("unknown field '$name'")
                } else if (field.type != expected) {
                    violation("'$name' is a ${field.type}, not a $expected")
                }
            }
        }
        form.people
            .flatMap { it.fields }
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
            .forEach { violation("'$it' is used twice") }
        form.people.filter { it.group != null }.groupBy { it.group }.forEach { (group, slots) ->
            if (slots.map { it.who.toSet() }.distinct().size > 1) violation("group '$group' is for different people")
        }
    }

    private fun FieldDto.possibleAnswers(): Set<String> =
        when (type) {
            FieldType.YESNO -> setOf("yes", "no")
            FieldType.RADIO -> children.map { it.name }.toSet()
            FieldType.CHECKBOX, FieldType.OPTION -> setOf("true")
            else -> emptySet()
        }

    private fun parseForm(
        file: Path,
        formId: String,
        violations: MutableList<Violation>,
    ): FormDto? {
        if (!Files.isRegularFile(file)) {
            violations += Violation(formId, "missing form file $file")
            return null
        }
        return try {
            json.decodeFromString<FormDto>(Files.readString(file))
        } catch (e: Exception) {
            violations += Violation(formId, "cannot parse ${file.name}: ${e.message}")
            null
        }
    }

    /**
     * Names that must exist as AcroForm fields: `ui_`-prefixed names are app-only
     * helpers, `radio`/`multiselect`/`input_row` parents are synthetic,
     * `section_header`s are presentational — everything else targets the PDF.
     */
    private fun pdfTargetingNames(form: FormDto): List<String> {
        val names = mutableListOf<String>()
        walkFields(form) { field ->
            val appOnly = field.name.startsWith("ui_") || field.type in SYNTHETIC_TYPES
            if (!appOnly) names += field.name
        }
        return names
    }

    private fun walkFields(
        form: FormDto,
        action: (FieldDto) -> Unit,
    ) {
        fun recurse(field: FieldDto) {
            action(field)
            field.children.forEach(::recurse)
        }
        form.pages.forEach { page -> page.fields.forEach(::recurse) }
    }

    /**
     * Every file under content/ must belong to a discovered bundle — a stray file
     * (e.g. an `-en` hints catalog without its de counterpart) would silently never
     * be published, so it is a violation instead.
     */
    private fun validateNoOrphanFiles(
        layout: ContentLayout,
        violations: MutableList<Violation>,
    ) {
        if (Files.isDirectory(layout.formsDir)) {
            layout.formsDir.listDirectoryEntries().filter { Files.isRegularFile(it) }.forEach { file ->
                violations += Violation("forms", "unexpected file '${file.name}' — forms live in per-form folders")
            }
        }
        val knownHintsFiles =
            layout
                .discoverHints()
                .flatMap { listOf(it.jsonDe.name, it.jsonEn.name) }
                .toSet()
        if (Files.isDirectory(layout.hintsDir)) {
            Files.list(layout.hintsDir).use { entries ->
                entries.asSequence().filter { Files.isRegularFile(it) }.forEach { file ->
                    if (file.name !in knownHintsFiles) {
                        violations +=
                            Violation(
                                "hints",
                                "orphan file '${file.name}' does not belong to any hints catalog " +
                                    "(missing its 'hints_<id>.json' de counterpart?)",
                            )
                    }
                }
            }
        }
    }

    private companion object {
        val SYNTHETIC_TYPES =
            setOf(FieldType.SECTION_HEADER, FieldType.RADIO, FieldType.MULTISELECT, FieldType.INPUT_ROW)
    }
}
