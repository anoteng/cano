package no.noteng.cano.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FormatParserTest {

    private val sample = """
        Here is your list!

        ```json
        {
          "format": "cano/1",
          "trip": {
            "title": "Test island",
            "criteria": [{ "id": "walking", "label": "Walking", "levels": [{ "id": "ok" }, { "id": "avoid" }] }]
          },
          "items": [
            { "id": "a", "title": "Alpha", "category": "viewpoint",
              "location": { "lat": 28.0, "lon": -15.5, "precision": "exact" },
              "assessments": { "walking": { "level": "ok" } }, "related": ["b"] },
            { "id": "a", "title": "Alpha two", "category": "Something new", "location": { "lat": 28.1, "lon": -15.4 } },
            { "title": "Bravo Ñandú café", "category": "food", },
            { "category": "food" }
          ],
          "day_plans": [{ "id": "d1", "title": "Day one", "item_ids": ["a", "missing"] }],
          "unknown_field": true
        }
        ```
        Enjoy!
    """.trimIndent()

    @Test
    fun extractsFencedJson() {
        val json = FormatParser.extractJson(sample)!!
        assertTrue(json.startsWith("{") && json.endsWith("}"))
    }

    @Test
    fun extractsBareJson() {
        assertEquals("{\"a\":1}", FormatParser.extractJson("text {\"a\":1} more"))
        assertNull(FormatParser.extractJson("no json here"))
    }

    @Test
    fun parsesAndValidates() {
        val r = FormatParser.parse(sample) as ParseResult.Ok
        val items = r.document.items
        assertEquals(3, items.size) // the untitled item is skipped
        assertEquals(listOf("a", "a-2", "bravo-nandu-cafe"), items.map { it.id })
        assertEquals("other", items[1].category)
        assertTrue(r.warnings.any { "Duplicate id" in it })
        assertTrue(r.warnings.any { "no coordinates" in it })
        assertTrue(r.warnings.any { "unknown item \"missing\"" in it })
        assertTrue(r.warnings.any { "unknown item \"b\"" in it })
        assertTrue(r.warnings.any { "missing on 2 items" in it })
    }

    @Test
    fun rejectsEmpty() {
        assertTrue(FormatParser.parse("{\"items\": []}") is ParseResult.Error)
        assertTrue(FormatParser.parse("{ not json") is ParseResult.Error)
    }

    /** Every example in /examples must parse without warnings about broken references. */
    @Test
    fun examplesParse() {
        val dir = File("../../examples")
        val files = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        files.forEach { f ->
            val r = FormatParser.parse(f.readText())
            assertTrue("${f.name}: $r", r is ParseResult.Ok)
            val bad = (r as ParseResult.Ok).warnings.filter { "unknown item" in it || "Duplicate" in it }
            assertTrue("${f.name}: $bad", bad.isEmpty())
        }
    }

    @Test
    fun updateModeAllowsRemovalsAndOutsideReferences() {
        val r = FormatParser.parse("""
            {"format": "cano/1", "mode": "update",
             "items": [{ "id": "new", "title": "New place", "category": "food",
                         "location": { "lat": 1.0, "lon": 2.0 }, "related": ["already-there"],
                         "user": { "status": "want" } }],
             "remove": ["old"]}
        """.trimIndent())
        assertTrue(r is ParseResult.Ok)
        val doc = (r as ParseResult.Ok).document
        assertTrue(doc.isUpdate)
        assertEquals(listOf("old"), doc.remove)
        assertNull(doc.items.single().user)
        assertTrue(r.warnings.none { "unknown item" in it })
        assertNull(doc.trip.title)
    }

    @Test
    fun updateWithOnlyRemovalsParses() {
        val r = FormatParser.parse("""{"format": "cano/1", "mode": "update", "remove": ["a"]}""")
        assertTrue(r is ParseResult.Ok)
        assertTrue(FormatParser.parse("""{"format": "cano/1", "remove": ["a"]}""") is ParseResult.Error)
    }

    @Test
    fun aiDocumentRoundTrips() {
        val doc = (FormatParser.parse(sample) as ParseResult.Ok).document
        val withUser = doc.copy(items = doc.items.map { it.copy(user = UserDto(status = "want")) })
        val text = aiDocument("# Instructions", withUser)
        assertTrue(text.startsWith("# Instructions"))
        assertTrue("\"user\"" in text)
        val back = FormatParser.parse(text) as ParseResult.Ok
        assertEquals(doc.items.map { it.id }, back.document.items.map { it.id })
        assertNull(back.document.items.first().user)
    }

    @Test
    fun updateWithOnlyTransportParses() {
        val r = FormatParser.parse(
            """{ "format": "cano/1", "mode": "update",
                 "transport": { "legs": [ { "id": "out", "mode": "flight", "departs": "2027-02-10T07:15+01:00" } ] } }"""
        )
        assertTrue(r is ParseResult.Ok)
        assertEquals("out", (r as ParseResult.Ok).document.transport?.legs?.single()?.id)
    }

    @Test
    fun transportInsideTripMovesToTopLevel() {
        val r = FormatParser.parse(
            """{ "format": "cano/1", "mode": "update",
                 "trip": { "transport": { "legs": [ { "id": "back" } ] } } }"""
        ) as ParseResult.Ok
        assertEquals("back", r.document.transport?.legs?.single()?.id)
        assertNull(r.document.trip.transport)
    }
}
