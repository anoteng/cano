package no.noteng.cano.format

/** Instructions (FORMAT.md) followed by the current trip, for an AI to read. */
fun aiDocument(instructions: String, doc: CanoDocument): String = buildString {
    append(instructions.trimEnd())
    append("\n\n---\n\n# The current trip\n\n")
    append("This is the user's current trip, exported from Cano. Keep its ids and answer with only ")
    append("the changes, as described in \"Updating an existing trip\". If the user asks for a ")
    append("completely new trip instead, answer with a normal document.\n\n")
    append("```json\n")
    append(FormatParser.json.encodeToString(CanoDocument.serializer(), doc))
    append("\n```\n")
}
