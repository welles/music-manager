package dev.welles.musicmanager.feature.admin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingFieldsTest {
    private val settings = Json.parseToJsonElement(
        """{"aacBitrateKbps":256,"acoustIdMinScore":0.7,"audioExtensions":[".m4a",".mp3"],"genreMap":["A = B"],
           "weights":{"match":30.0,"status":{"official":5}},"future":{"x":1}}""",
    ).jsonObject

    @Test
    fun valuesAreShownAsTheWebPageShowsThem() {
        val bitrate = SettingField.Whole("aacBitrateKbps", "", 64, 512)
        assertEquals("256", bitrate.text(settings))
        assertEquals("0,7", SettingField.Decimal("acoustIdMinScore", "").text(settings))
        assertEquals("30", SettingField.Decimal("weights.match", "").text(settings))
        assertEquals(".m4a, .mp3", SettingField.Items("audioExtensions", "").text(settings))
        assertEquals("A = B", SettingField.Lines("genreMap", "").text(settings))
    }

    @Test
    fun typedValuesAreCheckedAndConverted() {
        val bitrate = SettingField.Whole("aacBitrateKbps", "", 64, 512)
        assertEquals(JsonPrimitive(128), bitrate.parse(" 128 ").getOrThrow())
        assertEquals("Zwischen 64 und 512", bitrate.parse("20").exceptionOrNull()?.message)
        assertTrue(bitrate.parse("viel").isFailure)
        val score = SettingField.Decimal("acoustIdMinScore", "", 0.0, 1.0)
        assertEquals(JsonPrimitive(0.85), score.parse("0,85").getOrThrow())
        assertEquals("Mindestens 0", SettingField.Decimal("x", "", min = 0.0).parse("-1").exceptionOrNull()?.message)
        assertEquals(
            listOf(".flac", ".m4a"),
            (SettingField.Items("audioExtensions", "").parse(".flac, ,.m4a").getOrThrow() as kotlinx.serialization.json.JsonArray).map { it.toString().trim('"') },
        )
    }

    @Test
    fun onlyChangesAreSentAndEqualNumbersAreNoChange() {
        assertEquals(JsonObject(emptyMap()), changes(settings, settings.with("weights.match", JsonPrimitive(30))))
        val changed = settings.with("weights.match", JsonPrimitive(31.5)).with("aacBitrateKbps", JsonPrimitive(128))
        assertEquals(
            Json.parseToJsonElement("""{"aacBitrateKbps":128,"weights":{"match":31.5}}"""),
            changes(settings, changed),
        )
    }

    @Test
    fun aNestedValueIsSetWithoutLosingItsNeighbours() {
        val changed = settings.with("weights.match", JsonPrimitive(42.5))
        assertEquals(JsonPrimitive(42.5), changed.at("weights.match"))
        // The rest of "weights" and fields the app does not know stay.
        assertEquals(settings.at("weights.status"), changed.at("weights.status"))
        assertEquals(settings["future"], changed["future"])
        assertEquals(JsonPrimitive(1), JsonObject(emptyMap()).with("a.b", JsonPrimitive(1)).at("a.b"))
    }
}
