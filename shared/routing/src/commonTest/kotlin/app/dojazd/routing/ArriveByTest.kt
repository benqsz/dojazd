package app.dojazd.routing

import app.dojazd.model.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ArriveByTest {
    private val city = TestCity()

    // Far enough apart that nothing can be walked unless a test places stops closer.
    private val a = city.stop("A", 0.0)
    private val b = city.stop("B", 5_000.0)
    private val c = city.stop("C", 10_000.0)

    @Test
    fun listsTheLastJourneysThatArriveInTime() {
        // given
        for (hour in 6..12) city.trip("1", a at at(hour), b at at(hour, 10))

        // when: the 09:00 run would be five minutes late
        val plan =
            city
                .planner(JourneyPlanner.Options(minDepartureTimes = 1, minArrivingBy = 2))
                .planArrivingBy(endpoint(a), endpoint(b), at(9, 5))

        // then
        assertEquals(listOf("[1 A 07:00-07:10 B]", "[1 A 08:00-08:10 B]"), plan.journeys.map { it.describe() })
        assertEquals(at(7), plan.searchedFrom)
        assertNull(plan.searchedUntil)
    }

    @Test
    fun takesAJourneyThatArrivesOnTheMinute() {
        // given
        city.trip("1", a at at(8), b at at(8, 10))

        // when
        val journeys = city.planner().planArrivingBy(endpoint(a), endpoint(b), at(8, 10)).journeys

        // then
        assertEquals(listOf("[1 A 08:00-08:10 B]"), journeys.map { it.describe() })
    }

    @Test
    fun leavesAsLateAsTheChangeAllows() {
        // given: two runs to B catch the same run on to C
        city.trip("1", a at at(7, 30), b at at(7, 40))
        city.trip("1", a at at(7, 45), b at at(7, 55))
        city.trip("2", b at at(8), c at at(8, 10))

        // when
        val journeys = city.planner().planArrivingBy(endpoint(a), endpoint(c), at(8, 30)).journeys

        // then
        assertEquals(listOf("[1 A 07:45-07:55 B, 2 B 08:00-08:10 C]"), journeys.map { it.describe() })
    }

    @Test
    fun findsNothingWhenEveryRunIsTooLate() {
        // given
        city.trip("1", a at at(8), b at at(8, 10))

        // when
        val plan = city.planner().planArrivingBy(endpoint(a), endpoint(b), at(8, 5))

        // then: searched as far back as it goes
        assertEquals(emptyList(), plan.journeys)
        assertEquals(at(2, 5), plan.searchedFrom)
    }

    @Test
    fun aShortWalkEndsAtTheTimeAskedFor() {
        // given: 200 m apart, with a bus between them all the same
        val near = city.stop("Near", 200.0)
        city.trip("1", a at at(8), near at at(8, 1))

        // when
        val journeys =
            city
                .planner()
                .planArrivingBy(Endpoint(a.location), Endpoint(GeoPoint(near.location.lat, near.location.lon)), at(8, 30))
                .journeys

        // then
        val walk = journeys.single()
        assertEquals(0, walk.rides)
        assertEquals(at(8, 30), walk.arrival)
    }
}
