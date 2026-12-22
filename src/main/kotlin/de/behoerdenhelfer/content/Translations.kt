package de.behoerdenhelfer.content

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * Which keys of a content file hold text a person reads. Everything else (names, ids, conditions,
 * URLs) is copied unchanged, so a translated file always has the structure of the German one.
 */
enum class TextKeys(
    val keys: Set<String>,
) {
    FORM(setOf("title", "yes_no_option_hint", "label", "whereToGet", "steps", "tips")),
    HINTS(setOf("title", "text")),
    AUTHORITIES(setOf("name", "does", "doesNot", "bring", "rights", "howToFindLocal", "portalLabel")),
    WEGWEISER(WegweiserValidator.TEXT_FIELDS),
}

/**
 * One further language, `content/i18n/<language>.json`: a flat map from the German text to its
 * translation. German stays the only source, so a form is maintained once and every language
 * follows it; a changed German text without a new translation fails validation.
 *
 * Field numbers ("8 – Geschlecht", "3.3 Hat das Kind …") are printed on the official form and must
 * stay visible: the map holds the text without the number, [translate] puts the number back.
 */
class Translation(
    val language: String,
    private val texts: Map<String, String>,
) {
    fun translate(german: String): String? {
        val number = NUMBER_PREFIX.find(german)?.value.orEmpty()
        return texts[german.removePrefix(number)]?.let { number + it }
    }

    /** The translated copy of a German content file. Throws when a text has no translation; [missing] lists them. */
    fun apply(
        element: JsonElement,
        kind: TextKeys,
    ): JsonElement = mapTexts(element, kind) { translate(it) ?: error("No $language translation for \"$it\"") }

    fun missing(
        element: JsonElement,
        kind: TextKeys,
    ): List<String> = texts(element, kind).filter { translate(it) == null }

    val keys: Set<String> get() = texts.keys

    companion object {
        private val NUMBER_PREFIX = Regex("""^\d+[a-z]? – |^\d+[a-z]?\. |^\d+\.\d+ """)

        fun load(file: Path): Translation =
            Translation(
                language = file.name.removeSuffix(".json"),
                texts = Json.decodeFromString<Map<String, String>>(Files.readString(file)),
            )

        /** The text without its field number, the way the map stores it. */
        fun key(german: String): String = german.removePrefix(NUMBER_PREFIX.find(german)?.value.orEmpty())

        fun texts(
            element: JsonElement,
            kind: TextKeys,
        ): List<String> =
            buildList {
                mapTexts(element, kind) {
                    add(it)
                    it
                }
            }

        private fun mapTexts(
            element: JsonElement,
            kind: TextKeys,
            transform: (String) -> String,
        ): JsonElement =
            when (element) {
                is JsonObject ->
                    JsonObject(
                        element.mapValues { (key, value) ->
                            if (key in kind.keys) mapText(value, kind, transform) else mapTexts(value, kind, transform)
                        },
                    )
                is JsonArray -> JsonArray(element.map { mapTexts(it, kind, transform) })
                else -> element
            }

        private fun mapText(
            value: JsonElement,
            kind: TextKeys,
            transform: (String) -> String,
        ): JsonElement =
            when {
                value is JsonPrimitive && value.isString -> JsonPrimitive(transform(value.content))
                value is JsonArray -> JsonArray(value.map { mapText(it, kind, transform) })
                else -> mapTexts(value, kind, transform)
            }
    }
}

/** The German files of every bundle and which of their keys are text. */
fun ContentLayout.translatableFiles(): List<Pair<Path, TextKeys>> =
    discoverForms().map { it.jsonDe to TextKeys.FORM } +
        discoverHints().map { it.jsonDe to TextKeys.HINTS } +
        listOfNotNull(discoverAuthorities()?.let { it.jsonDe to TextKeys.AUTHORITIES }) +
        listOfNotNull(discoverWegweiser()?.let { it.jsonDe to TextKeys.WEGWEISER })

fun ContentLayout.discoverTranslationFiles(): List<Path> =
    if (Files.isDirectory(i18nDir)) i18nDir.listDirectoryEntries("*.json").sortedBy { it.name } else emptyList()

/** Every language must cover every German text, hold no leftovers, and keep numbers and search terms intact. */
object TranslationValidator {
    private val LANGUAGE = Regex("^[a-z]{2,3}$")

    fun validate(
        layout: ContentLayout,
        violations: MutableList<Violation>,
    ) {
        val files = layout.discoverTranslationFiles()
        if (files.isEmpty()) return
        val sources =
            layout.translatableFiles().filter { (file, _) -> Files.isRegularFile(file) }.mapNotNull { (file, kind) ->
                // A file that is not JSON is reported by the validator of its bundle.
                runCatching { Json.parseToJsonElement(Files.readString(file)) }.getOrNull()?.let { Triple(file, kind, it) }
            }
        val used = sources.flatMap { (_, kind, json) -> Translation.texts(json, kind).map(Translation::key) }.toSet()
        files.forEach { file ->
            val scope = "i18n/${file.name}"
            val translation =
                try {
                    Translation.load(file)
                } catch (e: Exception) {
                    violations += Violation(scope, "cannot parse: ${e.message}")
                    return@forEach
                }
            if (!LANGUAGE.matches(translation.language)) violations += Violation(scope, "file name must be a language code")
            sources.forEach { (source, kind, json) ->
                translation.missing(json, kind).distinct().forEach {
                    violations += Violation(scope, "no translation for \"${Translation.key(it)}\" (${source.name})")
                }
            }
            (translation.keys - used).forEach { violations += Violation(scope, "unused translation \"$it\"") }
            translation.keys.forEach { key ->
                val text = translation.translate(key).orEmpty()
                if (text.isBlank()) violations += Violation(scope, "blank translation for \"$key\"")
                if (WegweiserValidator.HTML_PATTERN.containsMatchIn(text)) violations += Violation(scope, "HTML in \"$key\"")
            }
        }
    }
}
