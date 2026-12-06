package app.dojazd.data

import kotlin.test.Test
import kotlin.test.assertEquals

class SeenAlertsRepositoryTest {
    @Test
    fun keepsAlertsThatLeftTheFeed() {
        // given
        val seen = listOf("1", "2")

        // when
        val remembered = SeenAlertsRepository.remembered(seen, listOf("2", "3"))

        // then
        assertEquals(listOf("1", "2", "3"), remembered)
    }

    @Test
    fun keepsEverythingWhenTheFeedComesEmpty() {
        // given
        val seen = listOf("1", "2")

        // when
        val remembered = SeenAlertsRepository.remembered(seen, emptyList())

        // then
        assertEquals(seen, remembered)
    }

    @Test
    fun forgetsTheOldestFirstAndCurrentOnesLast() {
        // given
        val seen = (1..SeenAlertsRepository.MAX_REMEMBERED).map { it.toString() }

        // when
        val remembered = SeenAlertsRepository.remembered(seen, listOf("1", "new"))

        // then
        assertEquals(SeenAlertsRepository.MAX_REMEMBERED, remembered.size)
        assertEquals(listOf("1", "new"), remembered.takeLast(2))
        assertEquals("3", remembered.first())
    }
}
