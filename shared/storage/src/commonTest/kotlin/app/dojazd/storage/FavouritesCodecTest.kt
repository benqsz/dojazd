package app.dojazd.storage

import app.dojazd.model.GeoPoint
import app.dojazd.model.VehicleType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FavouritesCodecTest {
    @Test
    fun documentSurvivesEncodeAndDecode() {
        // given
        val document =
            FavouritesDocument(
                places =
                    listOf(
                        Place(id = "1", name = "Dom", icon = "home", address = "Polna 3, Szczecin", location = GeoPoint(53.43, 14.55)),
                        Place(id = "2", name = "Basen", location = GeoPoint(53.44, 14.50)),
                    ),
            )

        // when
        val decoded = FavouritesCodec.decode(FavouritesCodec.encode(document))

        // then
        assertEquals(document, decoded)
    }

    @Test
    fun encodedDocumentCarriesSchemaVersion() {
        // when
        val text = FavouritesCodec.encode(FavouritesDocument())

        // then
        assertTrue("\"schemaVersion\": 3" in text, text)
    }

    @Test
    fun journeysAndLinesSurviveEncodeAndDecode() {
        // given
        val document =
            FavouritesDocument(
                journeys =
                    listOf(
                        FavouriteJourney(
                            cityId = "szczecin",
                            from = JourneyEnd("", kind = JourneyEnd.Kind.LOCATION),
                            to = JourneyEnd("Plac Rodła", 53.43, 14.55, JourneyEnd.Kind.STOP),
                        ),
                    ),
                lines = listOf(FavouriteLine("szczecin", "75", VehicleType.BUS)),
            )

        // when
        val decoded = FavouritesCodec.decode(FavouritesCodec.encode(document))

        // then
        assertEquals(document, decoded)
    }

    @Test
    fun aFileOfPlacesAloneStillReads() {
        // given: written before journeys and lines could be favourites
        val text = """{"schemaVersion": 2, "places": [{"id": "1", "name": "Dom", "location": {"lat": 53.4, "lon": 14.5}}]}"""

        // when
        val decoded = FavouritesCodec.decode(text)

        // then
        assertEquals(listOf("Dom"), decoded.places.map { it.name })
        assertEquals(emptyList(), decoded.journeys)
        assertEquals(emptyList(), decoded.lines)
    }

    @Test
    fun kindsFromALaterVersionReadAsThePlainOnes() {
        // given
        val text =
            """
            {
              "journeys": [
                {"cityId": "szczecin", "from": {"name": "A", "lat": 53.4, "lon": 14.5, "kind": "DOCK"}, "to": {"name": "B", "kind": "STOP"}},
                {"cityId": "szczecin", "from": {"name": "Nowhere", "kind": "DOCK"}, "to": {"name": "B", "kind": "STOP"}}
              ],
              "lines": [{"cityId": "szczecin", "name": "H1", "type": "HOVERCRAFT"}]
            }
            """.trimIndent()

        // when
        val decoded = FavouritesCodec.decode(text)

        // then
        assertEquals(
            JourneyEnd.Kind.POINT,
            decoded.journeys
                .single()
                .from.kind,
        )
        assertEquals(VehicleType.OTHER, decoded.lines.single().type)
    }

    @Test
    fun decodeToleratesFieldsFromOtherVersions() {
        // given: "kind" is from the first version of the format, the rest from an imagined later one
        val text =
            """
            {
              "schemaVersion": 3,
              "syncedAt": "2027-01-01",
              "places": [
                {"id": "1", "name": "Praca", "kind": "work", "colour": "blue", "location": {"lat": 53.4, "lon": 14.5}}
              ]
            }
            """.trimIndent()

        // when
        val decoded = FavouritesCodec.decode(text)

        // then: what is not known is skipped, what is missing is empty
        assertEquals(3, decoded.schemaVersion)
        assertEquals(Place(id = "1", name = "Praca", location = GeoPoint(53.4, 14.5)), decoded.places.single())
    }
}
