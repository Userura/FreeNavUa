package ua.freenav.app.alerts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import ua.freenav.app.location.GeoPoint
import java.io.File

class AlertTest {

    private val sample = """
# SITREP — UKRAINE AIR RAID WARNING STATUS

## 3. CURRENT WARNING STATUS

**Kyivska oblast (Київська область)** — air raid alert in effect since 12:35, ongoing for 9 h 40 min. 3 areas affected: Vyshhorodskyi (Вишгородський), Buchanskyi (Бучанський), Brovarskyi (Броварський) [yellow (drone level)]. The most recent to go under alert was Brovarskyi (Броварський) at 12:48.

**Dnipropetrovska oblast (Дніпропетровська область)** — air raid alert and artillery shelling threat in effect since 17:15. 5 areas affected: red (missile / mass-strike level): Synelnykivskyi (Синельниківський), m. Nikopol (м. Нікополь), Nikopolska (Нікопольська); yellow (drone level): Nikopolskyi (Нікопольський), Pavlohradskyi (Павлоградський). The most recent to go under alert was m. Nikopol (м. Нікополь) at 21:32.

**Kharkivska oblast (Харківська область)** — air raid alert in effect since 18:18. 2 areas affected: Iziumskyi (Ізюмський), Kupyanskyi (Куп'янський) [red (missile / mass-strike level)].

**Penzenska oblast (Пензенська область)** — air raid alert in effect since 21:46. Alert level: yellow (drone level).

**Nominal alerts in occupied territory** — Luhanska oblast (Луганська область) (1 area) and Avtonomna Respublika Krym (Автономна Республіка Крим) (1 area).

## 4. THREAT ACTIVITY

- nothing
    """.trimIndent()

    @Test
    fun parsesAreasAndLevels() {
        val alerts = SitrepParser.parse(sample)
        assertEquals(3, alerts.count { it.oblast == "Київська область" })
        assertTrue(alerts.filter { it.oblast == "Київська область" }.all { it.level == AlertLevel.AIR })
        val dnip = alerts.filter { it.oblast == "Дніпропетровська область" }
        assertEquals(5, dnip.size)
        fun levelOf(name: String) = dnip.first { it.area == name }.level
        assertEquals(AlertLevel.MISSILE, levelOf("Синельниківський"))
        assertEquals(AlertLevel.MISSILE, levelOf("м. Нікополь"))
        assertEquals(AlertLevel.MISSILE, levelOf("Нікопольська"))
        assertEquals(AlertLevel.AIR, levelOf("Нікопольський"))
        assertEquals(AlertLevel.AIR, levelOf("Павлоградський"))
        val kharkiv = alerts.filter { it.oblast == "Харківська область" }
        assertEquals(2, kharkiv.size)
        assertTrue(kharkiv.all { it.level == AlertLevel.MISSILE })
        val penza = alerts.first { it.oblast == "Пензенська область" }
        assertTrue(penza.wholeOblast)
        assertEquals(AlertLevel.AIR, penza.level)
        // Nominal occupied-territory alerts are not live warnings.
        assertTrue(alerts.none { it.oblast.contains("Крим") || it.oblast.contains("Луганська") })
    }

    @Test
    fun stemsAndMatching() {
        assertEquals("чернігів", AlertMatcher.stem("Чернігівський район"))
        assertEquals("чернігів", AlertMatcher.stem("Чернігівський"))
        assertEquals("нікополь", AlertMatcher.stem("Нікопольська"))
        assertEquals("нікополь", AlertMatcher.stem("Нікопольський район"))
        assertEquals("нікополь", AlertMatcher.stem("м. Нікополь"))
        assertEquals("камянець-поділь", AlertMatcher.stem("Кам'янець-Подільський район"))
        assertEquals("камянець-поділь", AlertMatcher.stem("м. Кам'янець-Подільський"))
        assertEquals("бровар", AlertMatcher.stem("Броварська"))
    }

    @Test
    fun findsDistrictsAlongKyivDniproRoute() {
        val file = File("src/main/assets/alerts/districts.fnuad")
        assumeTrue("districts asset not found", file.exists())
        val index = file.inputStream().use { DistrictIndex.load(it) }
        assertTrue("raions ${index.raions.size}", index.raions.size >= 140)
        // Search "Дніпро" picks the city; check a few points on the way.
        val route = listOf(
            GeoPoint(50.4501, 30.5234), // Kyiv
            GeoPoint(50.5110, 30.7900), // Brovary, Brovarskyi raion
            GeoPoint(50.3500, 30.9500), // Boryspil
            GeoPoint(49.5883, 34.5514), // Poltava
            GeoPoint(48.3200, 35.5100), // Synelnykove, Synelnykivskyi raion
            GeoPoint(48.4647, 35.0462)  // Dnipro
        )
        val raions = index.alongRoute(route)
        assertTrue("raions crossed: ${raions.map { it.name }}", raions.size >= 4)
        val match = AlertMatcher.match(raions, SitrepParser.parse(sample))
        // Brovarskyi raion is air-level on the route; Synelnykivskyi is missile-level near Dnipro.
        val names = match.map { it.raion }
        assertFalse("no alert districts matched", match.isEmpty())
        assertTrue("names: $names", names.any { it.startsWith("Броварськ") && match.first { m -> m.raion == it }.level == AlertLevel.AIR })
        assertTrue("names: $names", names.any { it.startsWith("Синельниківськ") && match.first { m -> m.raion == it }.level == AlertLevel.MISSILE })
        // The first item must be the most severe level.
        assertEquals(AlertLevel.MISSILE, match.first().level)
    }

    @Test
    fun realAssetPointLookup() {
        val file = File("src/main/assets/alerts/districts.fnuad")
        assumeTrue("districts asset not found", file.exists())
        val index = file.inputStream().use { DistrictIndex.load(it) }
        val kyiv = index.find(50.4501, 30.5234)
        assertEquals("Київ", kyiv?.name)
        val chernihiv = index.find(51.4982, 31.2893)
        assertEquals("Чернігівський район", chernihiv?.name)
        assertEquals("Чернігівська область", chernihiv?.oblast)
        val nikopol = index.find(47.5667, 34.4064)
        assertEquals("Нікопольський район", nikopol?.name)
        assertTrue(index.find(55.75, 37.61) == null) // Moscow is not in the index
    }
}
