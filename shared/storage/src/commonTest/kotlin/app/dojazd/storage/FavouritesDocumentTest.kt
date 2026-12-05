package app.dojazd.storage

import app.dojazd.model.GeoPoint
import app.dojazd.model.VehicleType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FavouritesDocumentTest {
    private fun place(
        id: String,
        name: String,
        icon: String = "",
    ) = Place(id = id, name = name, icon = icon, address = "Polna 3, Szczecin", location = GeoPoint(53.4, 14.5))

    private val document = FavouritesDocument(places = listOf(place("1", "Dom", "home"), place("2", "Basen"), place("3", "Biuro", "work")))

    private fun FavouritesDocument.summary() = places.map { "${it.id} ${it.name} ${it.icon}".trim() }

    @Test
    fun addsANewPlaceAtTheEnd() {
        // when
        val changed = document.with(place("4", "Siłownia"))

        // then
        assertEquals(listOf("1", "2", "3", "4"), changed.places.map { it.id })
    }

    @Test
    fun anEditedPlaceKeepsItsPosition() {
        // when
        val changed = document.with(place("2", "Pływalnia", "pool"))

        // then
        assertEquals(listOf("1 Dom home", "2 Pływalnia pool", "3 Biuro work"), changed.summary())
    }

    @Test
    fun anyNumberOfPlacesMayShareAnIcon() {
        // when
        val changed = document.with(place("4", "Dom rodziców", "home"))

        // then
        assertEquals(listOf("1 Dom home", "2 Basen", "3 Biuro work", "4 Dom rodziców home"), changed.summary())
    }

    @Test
    fun removesAPlaceById() {
        assertEquals(listOf("1", "3"), document.without("2").places.map { it.id })
        assertEquals(document, document.without("unknown"))
    }

    @Test
    fun importKeepsWhatIsSavedAndTakesImportedValuesForTheSameId() {
        // given
        val imported = FavouritesDocument(places = listOf(place("2", "Basen Floating Arena", "pool"), place("9", "Mieszkanie", "home")))

        // when
        val merged = document.merge(imported)

        // then
        assertEquals(listOf("1 Dom home", "2 Basen Floating Arena pool", "3 Biuro work", "9 Mieszkanie home"), merged.summary())
    }

    private fun stop(name: String) = JourneyEnd(name, 53.4, 14.5, JourneyEnd.Kind.STOP)

    private val here = JourneyEnd("My location", kind = JourneyEnd.Kind.LOCATION)

    @Test
    fun aJourneyIsAFavouriteOnlyOnce() {
        // given: the user's location is the same end whatever it was called when saved
        val saved = FavouritesDocument().with(FavouriteJourney("szczecin", here, stop("Plac Rodła")))

        // when
        val again = saved.with(FavouriteJourney("szczecin", here.copy(name = "Moja lokalizacja"), stop("Plac Rodła")))
        val back = saved.with(FavouriteJourney("szczecin", stop("Plac Rodła"), here))
        val elsewhere = saved.with(FavouriteJourney("poznan", here, stop("Plac Rodła")))

        // then
        assertEquals(1, again.journeys.size)
        assertEquals(2, back.journeys.size)
        assertEquals(2, elsewhere.journeys.size)
    }

    @Test
    fun removesAJourneyAndALine() {
        // given
        val journey = FavouriteJourney("szczecin", stop("Brama Portowa"), stop("Plac Rodła"))
        val line = FavouriteLine("szczecin", "75", VehicleType.BUS)
        val saved = FavouritesDocument().with(journey).with(line).with(line)

        // then
        assertEquals(listOf(line), saved.lines)
        assertTrue(saved.without(journey).journeys.isEmpty())
        assertTrue(saved.without(line).lines.isEmpty())
        assertTrue(saved.without(journey).without(line).isEmpty)
    }

    @Test
    fun importAddsJourneysAndLinesNotSavedYet() {
        // given
        val journey = FavouriteJourney("szczecin", stop("Brama Portowa"), stop("Plac Rodła"))
        val other = FavouriteJourney("szczecin", stop("Plac Rodła"), stop("Brama Portowa"))
        val line = FavouriteLine("szczecin", "75", VehicleType.BUS)
        val saved = document.with(journey).with(line)

        // when
        val merged = saved.merge(FavouritesDocument(journeys = listOf(journey, other), lines = listOf(line, line.copy(name = "3"))))

        // then
        assertEquals(listOf(journey, other), merged.journeys)
        assertEquals(listOf("75", "3"), merged.lines.map { it.name })
        assertEquals(document.places, merged.places)
    }
}
