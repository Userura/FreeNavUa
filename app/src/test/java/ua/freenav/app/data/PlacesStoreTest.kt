package ua.freenav.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ua.freenav.app.route.PlaceResult

class PlacesStoreTest {

    @Test
    fun coordinatesAreParsed() {
        val a = PlacesStore.parseCoordinates("50.45, 30.52")
        assertEquals(50.45, a!!.lat, 1e-9)
        assertEquals(30.52, a.lon, 1e-9)
        val b = PlacesStore.parseCoordinates(" 50,45;30,52 ")
        assertEquals(50.45, b!!.lat, 1e-9)
        assertEquals(30.52, b.lon, 1e-9)
        assertNull(PlacesStore.parseCoordinates("Київ Хрещатик 22"))
        assertNull(PlacesStore.parseCoordinates("95.0, 30.5"))
        assertNull(PlacesStore.parseCoordinates("50.45"))
    }

    @Test
    fun placesRoundTrip() {
        val list = listOf(
            SavedPlace(1L, "Дім", 50.45, 30.52),
            SavedPlace(2L, "Робота", 50.46, 30.53)
        )
        assertEquals(list, PlacesStore.decodePlaces(PlacesStore.encodePlaces(list)))
    }

    @Test
    fun historyRoundTrip() {
        val list = listOf(PlaceResult("Київ, Хрещатик, 22", 50.44, 30.52))
        assertEquals(list, PlacesStore.decodeHistory(PlacesStore.encodeHistory(list)))
    }
}
