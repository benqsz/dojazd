package app.dojazd.routing

import app.dojazd.model.GeoPoint
import app.dojazd.model.Line
import app.dojazd.model.Stop
import app.dojazd.model.TripRef
import app.dojazd.model.VehicleType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class JourneySerializationTest {
    private val first =
        Stop(id = 1, code = "A1", name = "Brama Portowa", platform = "1", location = GeoPoint(53.4253, 14.5491), gtfsId = "101")
    private val passed = Stop(id = 2, code = "B", name = "Plac Kościuszki", platform = "", location = GeoPoint(53.4301, 14.5378))
    private val last = Stop(id = 3, code = "C2", name = "Pomorzany", platform = "2", location = GeoPoint(53.4012, 14.5190))
    private val line =
        Line(
            id = 7,
            name = "75",
            longName = "Pomorzany – Dworzec",
            category = "",
            type = VehicleType.BUS,
            color = 0xE30613,
            textColor = null,
        )

    private val journey =
        Journey(
            listOf(
                Leg.Walk(from = null, to = first, departure = at(8, 2), arrival = at(8, 7)),
                Leg.Ride(
                    line = line,
                    headsign = "Pomorzany",
                    calls = listOf(Call(first, at(8, 10)), Call(passed, at(8, 13), onRequest = true), Call(last, at(8, 21))),
                    boardOnRequest = false,
                    alightOnRequest = true,
                    shapeId = 42,
                    trip = TripRef(gtfsId = "75_1_0810", serviceDate = 20261203, stopSequence = 4, stopGtfsId = "101"),
                ),
                Leg.Walk(from = last, to = null, departure = at(8, 21), arrival = at(8, 25)),
            ),
        )

    @Test
    fun journeyComesBackTheSame() {
        // when
        val text = Json.encodeToString(Journey.serializer(), journey)

        // then
        assertEquals(journey, Json.decodeFromString(Journey.serializer(), text))
    }

    @Test
    fun legsAreWrittenUnderStableNames() {
        // when
        val legs =
            Json
                .parseToJsonElement(Json.encodeToString(Journey.serializer(), journey))
                .jsonObject
                .getValue("legs")
                .jsonArray

        // then
        assertEquals(
            listOf("walk", "ride", "walk"),
            legs.map {
                it.jsonObject
                    .getValue("type")
                    .jsonPrimitive.content
            },
        )
    }

    @Test
    fun rideWithoutOptionalFieldsComesBackTheSame() {
        // given
        val ride =
            Journey(
                listOf(
                    Leg.Ride(
                        line,
                        "Pomorzany",
                        listOf(Call(first, at(9)), Call(last, at(9, 10))),
                        boardOnRequest = true,
                        alightOnRequest = false,
                    ),
                ),
            )

        // when
        val text = Json.encodeToString(Journey.serializer(), ride)

        // then
        assertEquals(ride, Json.decodeFromString(Journey.serializer(), text))
    }
}
