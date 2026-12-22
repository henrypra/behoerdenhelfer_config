package de.behoerdenhelfer.content

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TranslationTest {
    @Test
    fun `translate - when a title has a field number then the number stays in front`() {
        // Given
        val sut = Translation("ar", mapOf("Geschlecht" to "الجنس"))

        // When / Then
        assertEquals("8 – الجنس", sut.translate("8 – Geschlecht"))
        assertEquals("3. الجنس", sut.translate("3. Geschlecht"))
        assertEquals("الجنس", sut.translate("Geschlecht"))
    }

    @Test
    fun `apply - when a form is translated then only texts change`() {
        // Given
        val german = Json.parseToJsonElement("""{"name":"Name","type":"input","title":"Name","children":[{"name":"x","title":"Ort"}]}""")
        val sut = Translation("ar", mapOf("Name" to "الاسم", "Ort" to "المكان"))

        // When
        val result = sut.apply(german, TextKeys.FORM)

        // Then
        val expected = """{"name":"Name","type":"input","title":"الاسم","children":[{"name":"x","title":"المكان"}]}"""
        assertEquals(Json.parseToJsonElement(expected), result)
    }

    @Test
    fun `validate - when a German text has no translation then it is a violation`(
        @TempDir tempDir: Path,
    ) {
        // Given
        val layout = withLanguage(tempDir) { it - it.keys.first() }

        // When
        val violations = Validator().validate(layout)

        // Then
        assertContains(violations.single().message, "no translation for")
    }

    @Test
    fun `validate - when a translation is not used any more then it is a violation`(
        @TempDir tempDir: Path,
    ) {
        // Given
        val layout = withLanguage(tempDir) { it + ("Gibt es nicht mehr" to "لم يعد موجودا") }

        // When
        val violations = Validator().validate(layout)

        // Then
        assertContains(violations.single().message, "unused translation")
    }

    @Test
    fun `generate - when a language is complete then its files are published and listed in the manifest`(
        @TempDir tempDir: Path,
    ) {
        // Given
        val layout = withLanguage(tempDir) { it }
        val dist = tempDir.resolve("dist")

        // When
        val manifest = assertIs<GenerateResult.Success>(Generator().generate(layout, dist)).manifest

        // Then
        val entry =
            assertNotNull(
                manifest.forms
                    .single()
                    .translations
                    ?.get("ar"),
            )
        assertEquals("forms/testform/1/ar/form.json", entry.path)
        assertEquals(entry.sha256, Sha256.of(dist.resolve(entry.path)))
        assertEquals(entry.bytes, Files.size(dist.resolve(entry.path)))
        assertEquals(
            listOf("ar"),
            manifest.wegweiser
                ?.translations
                ?.keys
                ?.toList(),
        )
        assertEquals(
            listOf("ar"),
            manifest.hints
                .single()
                .translations
                ?.keys
                ?.toList(),
        )
    }

    @Test
    fun `generate - when only a translation changed then the versions go up`(
        @TempDir tempDir: Path,
    ) {
        // Given
        val layout = withLanguage(tempDir) { it }
        Generator().generate(layout, tempDir.resolve("dist"))
        val published = tempDir.resolve("published-config.json")
        Files.copy(tempDir.resolve("dist/config/1.json"), published)
        val file = layout.i18nDir.resolve("ar.json")
        Files.writeString(file, Files.readString(file).replace("ar:Abschnitt", "ar:Teil"))

        // When
        val manifest = assertIs<GenerateResult.Success>(Generator().generate(layout, tempDir.resolve("dist"), published)).manifest

        // Then
        assertEquals(2, manifest.config)
        assertEquals(2, manifest.forms.single().version)
        assertEquals(1, manifest.hints.single().version)
    }

    @Test
    fun `validate - when a yes no question has an id the PDF does not know then it is a violation`(
        @TempDir tempDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(tempDir.resolve("content").also(Files::createDirectories))
        val sut = Validator(pdfRadioStates = { mapOf("rbtnJaNein" to setOf("ja", "nein")) })

        // When
        val violations = sut.validate(layout)

        // Then: both "0" and "1" are unknown to this PDF
        assertEquals(2, violations.size)
        assertTrue(violations.all { "ticks no box" in it.message })
    }

    /** The test content plus an Arabic file that covers every German text, changed by [edit]. */
    private fun withLanguage(
        tempDir: Path,
        edit: (Map<String, String>) -> Map<String, String>,
    ): ContentLayout {
        val layout = TestContent.writeValid(tempDir.resolve("content").also(Files::createDirectories))
        val texts =
            layout
                .translatableFiles()
                .flatMap { (file, kind) -> Translation.texts(Json.parseToJsonElement(Files.readString(file)), kind) }
                .map(Translation::key)
                .distinct()
                .associateWith { "ar:$it" }
        Files.createDirectories(layout.i18nDir)
        Files.writeString(layout.i18nDir.resolve("ar.json"), Json.encodeToString(edit(texts)))
        return layout
    }
}
