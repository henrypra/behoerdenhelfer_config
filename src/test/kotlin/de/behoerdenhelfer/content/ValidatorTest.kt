package de.behoerdenhelfer.content

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ValidatorTest {
    private val sut = Validator()

    private fun edit(
        file: Path,
        transform: (String) -> String,
    ) {
        Files.writeString(file, transform(Files.readString(file)))
    }

    @Test
    fun `validate - when content is valid then returns no violations`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `validate - when a switch of the app is set then returns no violations`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        Files.writeString(layout.featuresFile, """{ "codeScan": false }""")

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `validate - when a switch is misspelt or not a boolean then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)

        listOf("""{ "codeScn": false }""", """{ "codeScan": "no" }""", """{ "codeScan": }""").forEach { switches ->
            Files.writeString(layout.featuresFile, switches)

            // When
            val violations = sut.validate(layout)

            // Then
            assertEquals(listOf("features"), violations.map { it.scope }, switches)
        }
    }

    private fun withAnnex(
        contentDir: Path,
        annex: String,
    ): ContentLayout = withBlock(contentDir, "\"annexes\": [$annex]")

    private fun withBlock(
        contentDir: Path,
        block: String,
    ): ContentLayout {
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) {
                it.replace("\"pdfAssetPath\": \"test.pdf\"", "\"pdfAssetPath\": \"test.pdf\", $block")
            }
        }
        return layout
    }

    @Test
    fun `validate - when a person slot names a field that holds no text then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = withBlock(contentDir, """"people": [{ "who": ["child"], "firstName": "rbtnJaNein", "lastName": "nope" }]""")

        // When
        val messages = sut.validate(layout).map { it.message }

        // Then
        assertEquals(2, messages.size)
        assertContains(messages[0], "'rbtnJaNein' is a YESNO")
        assertContains(messages[1], "unknown field 'nope'")
    }

    @Test
    fun `validate - when a person stands on something else than an option then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        val person = "\"person\": { \"who\": [\"child\"], \"ageBelow\": 15 }"
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) {
                it
                    .replace("\"name\": \"chkbA\",", "\"name\": \"chkbA\", $person,")
                    .replace("\"name\": \"multi_auswahl\",", "\"name\": \"multi_auswahl\", $person,")
            }
        }

        // When
        val messages = sut.validate(layout).map { it.message }

        // Then
        assertEquals(1, messages.size, messages.toString())
        assertContains(messages[0], "'multi_auswahl' has a person")
    }

    @Test
    fun `validate - when an annex is a PDF and depends on a possible answer then returns no violations`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout =
            withAnnex(
                contentDir,
                """{ "name": "Anlage X", "url": "https://example.org/x.pdf", "per": "child",
                    "when": [{ "field": "rbtnJaNein", "value": "yes" }, { "field": "chkbA", "not": "true" }] }""",
            )

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `validate - when an annex depends on an impossible answer then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given: "ja" is what the PDF calls it, the app stores "yes"
        val layout =
            withAnnex(
                contentDir,
                """{ "name": "Anlage X", "url": "https://example.org/x.pdf", "when": [{ "field": "rbtnJaNein", "value": "ja" }] }""",
            )

        // When
        val violations = sut.validate(layout)

        // Then
        assertContains(violations.single().message, "not one of its answers")
    }

    @Test
    fun `validate - when an annex names an unknown form or field then reports both`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = withAnnex(contentDir, """{ "formId": "NOPE", "when": [{ "field": "nope", "value": "yes" }] }""")

        // When
        val messages = sut.validate(layout).map { it.message }

        // Then
        assertEquals(2, messages.size)
        assertContains(messages[0], "not another form")
        assertContains(messages[1], "unknown field 'nope'")
    }

    @Test
    fun `validate - when an en hints file has no de counterpart then reports the orphan`(
        @TempDir contentDir: Path,
    ) {
        // Given: an -en catalog alone is undiscoverable and would silently never publish
        val layout = TestContent.writeValid(contentDir)
        Files.writeString(contentDir.resolve("hints/hints_orphan-en.json"), TestContent.HINTS_EN)

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "hints_orphan-en.json")
    }

    @Test
    fun `validate - when the en form file is missing then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        Files.delete(contentDir.resolve("forms/testform/form_testform-en.json"))

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "form_testform-en.json")
    }

    @Test
    fun `validate - when the PDF is a flattened print copy then rejects it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        TestContent.writePdf(contentDir.resolve("forms/testform/test.pdf"))

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "flattened")
    }

    @Test
    fun `validate - when a JSON field name is not in the PDF then reports the field`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) { it.replace("txtName", "txtNmae") }
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "txtNmae")
    }

    @Test
    fun `validate - when ui_ fields and synthetic parents are absent from the PDF then accepts them`(
        @TempDir contentDir: Path,
    ) {
        // Given: fixture PDF contains neither ui_helper nor multi_auswahl nor section_header_test
        val layout = TestContent.writeValid(contentDir)

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `validate - when an input_row group name is absent from the PDF then accepts it`(
        @TempDir contentDir: Path,
    ) {
        // Given: the group name is synthetic, only the child targets the PDF
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name"), TestContent::withInputRow)
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `validate - when an input_row child is not an input then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) {
                TestContent.withInputRow(it).replace(
                    "\"type\": \"input\", \"title\": \"Teil 1\"",
                    "\"type\": \"date\", \"title\": \"Teil 1\"",
                )
            }
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "non-input child 'txtName'")
    }

    @Test
    fun `validate - when an input_row has one segment length per child then accepts it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name"), TestContent::withSegmentedInputRow)
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `validate - when segment_lengths does not match the child count then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) {
                TestContent.withSegmentedInputRow(it).replace("\"segment_lengths\": [2, 3]", "\"segment_lengths\": [2, 3, 3]")
            }
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "3 segment_lengths but 2 children")
    }

    @Test
    fun `validate - when a segment length is below 1 then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) {
                TestContent.withSegmentedInputRow(it).replace("\"segment_lengths\": [2, 3]", "\"segment_lengths\": [0, 5]")
            }
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "segment length below 1")
    }

    @Test
    fun `validate - when segment_lengths is set on a plain input then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) {
                it.replace(
                    "\"type\": \"input\", \"title\": \"Name\"",
                    "\"type\": \"input\", \"segment_lengths\": [4], \"title\": \"Name\"",
                )
            }
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "'txtName' has segment_lengths but is not an input_row")
    }

    @Test
    fun `validate - when pdfAssetPath names a missing file then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) { it.replace("test.pdf", "missing.pdf") }
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "missing.pdf")
    }

    @Test
    fun `validate - when show_when references an unknown field then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) {
                it.replace("\"field\": \"rbtnJaNein\"", "\"field\": \"rbtnGibtEsNicht\"")
            }
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "rbtnGibtEsNicht")
    }

    @Test
    fun `validate - when a field references an unknown hint number then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        listOf("form_testform.json", "form_testform-en.json").forEach { name ->
            edit(contentDir.resolve("forms/testform/$name")) { it.replace("\"hints\": [1]", "\"hints\": [99]") }
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "unknown hint 99")
    }

    @Test
    fun `validate - when de and en drift structurally then reports the drift`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        edit(contentDir.resolve("forms/testform/form_testform-en.json")) {
            it.replace("\"name\": \"txtName\", \"type\": \"input\"", "\"name\": \"txtName\", \"type\": \"date\"")
        }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "structural drift")
    }

    @Test
    fun `validate - when hints catalogs list different numbers then reports it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        edit(contentDir.resolve("hints/hints_testhints-en.json")) { it.replace("\"number\": 1", "\"number\": 2") }

        // When
        val violations = sut.validate(layout)

        // Then
        assertTrue(violations.any { "different hint numbers" in it.message })
    }

    @Test
    fun `validate - when a form folder is missing its bundle files then reports each missing file`(
        @TempDir contentDir: Path,
    ) {
        // Given: every folder under forms/ is a bundle — an empty one is broken, not ignored
        val layout = TestContent.writeValid(contentDir)
        Files.createDirectories(contentDir.resolve("forms/elterngeld"))

        // When
        val violations = sut.validate(layout)

        // Then: de and en form files are both reported missing
        assertEquals(2, violations.size)
        assertTrue(violations.all { "elterngeld" in it.message && "missing" in it.message })
    }

    @Test
    fun `validate - when a form JSON does not parse then reports it instead of crashing`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        Files.writeString(contentDir.resolve("forms/testform/form_testform.json"), "{ not json")

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size)
        assertContains(violations.single().message, "cannot parse")
    }

    private fun withGuideBoth(
        contentDir: Path,
        transform: (String) -> String = { it },
    ) {
        edit(contentDir.resolve("forms/testform/form_testform.json")) { transform(TestContent.withGuide(it, "de")) }
        edit(contentDir.resolve("forms/testform/form_testform-en.json")) { transform(TestContent.withGuide(it, "en")) }
    }

    @Test
    fun `validate - when both language files carry a matching guide block then accepts it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        withGuideBoth(contentDir)

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `validate - when a guide references an unknown authority then reports both files`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        withGuideBoth(contentDir) { it.replace("\"authorityId\": \"testamt\"", "\"authorityId\": \"rathaus\"") }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(2, violations.size, violations.toString())
        violations.forEach { assertContains(it.message, "unknown authority 'rathaus'") }
    }

    @Test
    fun `validate - when a guide document is outside the closed set then rejects it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        withGuideBoth(contentDir) { it.replace("\"id\": \"TAX_ID\"", "\"id\": \"PASSPORT\"") }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(2, violations.size, violations.toString())
        violations.forEach { assertContains(it.message, "unknown document 'PASSPORT'") }
    }

    @Test
    fun `validate - when processingWeeks max is below min then rejects it`(
        @TempDir contentDir: Path,
    ) {
        // Given
        val layout = TestContent.writeValid(contentDir)
        withGuideBoth(contentDir) { it.replace("\"min\": 4, \"max\": 8", "\"min\": 9, \"max\": 8") }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(2, violations.size, violations.toString())
        violations.forEach { assertContains(it.message, "not a valid range") }
    }

    @Test
    fun `validate - when only the en guide lists a different document id then reports structural drift`(
        @TempDir contentDir: Path,
    ) {
        // Given: labels may differ, document ids may not
        val layout = TestContent.writeValid(contentDir)
        withGuideBoth(contentDir)
        edit(contentDir.resolve("forms/testform/form_testform-en.json")) { it.replace("\"id\": \"TAX_ID\"", "\"id\": \"ID_CARD\"") }

        // When
        val violations = sut.validate(layout)

        // Then
        assertEquals(1, violations.size, violations.toString())
        assertContains(violations.single().message, "guide differs structurally")
    }

    @Test
    fun `validate - when a form has no guide block then nothing changes`(
        @TempDir contentDir: Path,
    ) {
        // Given: the block is optional — the fixture form has none
        val layout = TestContent.writeValid(contentDir)

        // When / Then
        assertEquals(emptyList(), sut.validate(layout))
    }
}
