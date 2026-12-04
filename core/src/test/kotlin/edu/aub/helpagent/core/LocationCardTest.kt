package edu.aub.helpagent.core

import edu.aub.helpagent.core.location.AccuracyGrade
import edu.aub.helpagent.core.location.LocationCards
import edu.aub.helpagent.core.location.MapFeature
import edu.aub.helpagent.core.location.MapFeature.Kind.LANDMARK
import edu.aub.helpagent.core.location.MapFeature.Kind.PLACE
import edu.aub.helpagent.core.location.MapFeature.Kind.STREET
import edu.aub.helpagent.core.location.NearbyDescriber
import edu.aub.helpagent.core.location.PlaceLookup
import edu.aub.helpagent.core.location.PlusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocationCardTest {
    @Test
    fun `plus codes match the reference test vectors`() {
        // From the Open Location Code test data (encoding.csv).
        assertEquals("8FVC2222+22", PlusCode.encode(47.0000625, 8.0000625))
        assertEquals("7FG49QCJ+2V", PlusCode.encode(20.3700625, 2.7821875))
        assertTrue(PlusCode.encode(90.0, 180.0).startsWith("C"), "the north pole and the date line stay in range")
    }

    @Test
    fun `a code decodes back to within one cell of the position`() {
        val code = PlusCode.encode(33.89960, 35.47990)
        val (lat, lng) = PlusCode.center(code)
        assertTrue(kotlin.math.abs(lat - 33.89960) <= 0.000125 && kotlin.math.abs(lng - 35.47990) <= 0.000125, code)
        assertTrue(code.startsWith("8G5Q"), "Beirut is in the 8G5Q square: $code")
    }

    @Test
    fun `the code is shortened only near the reference city`() {
        val code = PlusCode.encode(33.89960, 35.47990)
        assertEquals(code.substring(4), PlusCode.shorten(code, 33.8938, 35.5018)) // Beirut centre
        assertEquals(code, PlusCode.shorten(code, 34.4367, 35.8497)) // Tripoli: too far to drop digits
    }

    @Test
    fun `accuracy grades`() {
        assertEquals(AccuracyGrade.EXACT, AccuracyGrade.of(12.0))
        assertEquals(AccuracyGrade.STREET, AccuracyGrade.of(45.0))
        assertEquals(AccuracyGrade.AREA, AccuracyGrade.of(120.0))
        assertEquals(AccuracyGrade.ROUGH, AccuracyGrade.of(400.0))
    }

    // Around the AUB Main Gate, as the offline Lebanon map has it (names in English).
    private val bliss = listOf(
        MapFeature("Beirut", PLACE, "city", 33.8959, 35.4842),
        MapFeature("Ras Beirut", PLACE, "suburb", 33.8992, 35.4712),
        MapFeature("Clémenceau", PLACE, "locality", 33.8955, 35.4880),
        MapFeature("Bliss Street", STREET, "tertiary", 33.90012, 35.47995),
        MapFeature("Rue Bekhaazi", STREET, "residential", 33.90010, 35.48020),
        MapFeature("Chemistry Stairs", STREET, "steps", 33.8992, 35.4795),
        MapFeature("Rue Khalidy", STREET, "residential", 33.9004, 35.4807),
        MapFeature("Fisk Hall", LANDMARK, "university", 33.89970, 35.47990),
        MapFeature("KFC", LANDMARK, "fast_food", 33.90020, 35.48060),
        MapFeature("Domino's", LANDMARK, "fast_food", 33.90030, 35.48080),
        MapFeature("", LANDMARK, "atm", 33.90050, 35.48060),
        MapFeature("Blom Bank", LANDMARK, "bank", 33.90120, 35.48140),
        MapFeature("Daouk Mosque", LANDMARK, "mosque", 33.90110, 35.48100),
        MapFeature("Medco", LANDMARK, "fuel", 33.90100, 35.48150),
    )

    @Test
    fun `at Bliss Street the card names the street, area, city and close landmarks`() {
        val card = NearbyDescriber.describe(33.89960, 35.47990, 15.0, bliss)
        assertEquals("Bliss Street", card.street)
        assertEquals("Ras Beirut", card.area)
        assertEquals("Beirut", card.city)
        assertEquals("Fisk Hall", card.landmarks.first().name)
        assertTrue(card.landmarks.none { it.name.isBlank() }, "unnamed things are useless to a caller")
        assertTrue(card.shortCode.endsWith(" Beirut") && card.shortCode.length < card.plusCode.length + 8, card.shortCode)
        val text = card.text()
        assertTrue(text.startsWith("Bliss Street, Ras Beirut, Beirut. Near Fisk Hall"), text)
        assertTrue("this exact spot" in text && "Plus Code" in text, text)
        assertTrue("Could also be" !in text, "a precise fix names one street: $text")
    }

    @Test
    fun `in Tariq el Jdideh the city is Beirut, not the nearer town of Ghobeiry`() {
        val tj = listOf(
            MapFeature("Mazraa", PLACE, "suburb", 33.8762, 35.4985),
            MapFeature("Ghobeiry", PLACE, "town", 33.8628, 35.5050),
            MapFeature("Beirut", PLACE, "city", 33.8959, 35.4842),
            MapFeature("Rue Rawas", STREET, "residential", 33.8733, 35.5008),
            MapFeature("Bassem", LANDMARK, "pharmacy", 33.8731, 35.5006),
            MapFeature("Omar Ibn Al-Khattab School", LANDMARK, "school", 33.8735, 35.5010),
            MapFeature("Tariq El Jdideh Police Station", LANDMARK, "police", 33.8750, 35.5005),
        )
        val card = NearbyDescriber.describe(33.87300, 35.50050, 20.0, tj)
        assertEquals("Beirut", card.city)
        assertEquals("Mazraa", card.area)
        assertEquals("Rue Rawas", card.street)
        assertEquals("Bassem", card.landmarks.first().name)
    }

    @Test
    fun `the same shop listed in two languages is named once`() {
        val features = listOf(
            MapFeature("Omar Bin Abdul Aziz Mosque", LANDMARK, "mosque", 33.8735, 35.5010),
            MapFeature("Mhaidly", LANDMARK, "pharmacy", 33.8738, 35.5012),
            MapFeature("محيدلة", LANDMARK, "pharmacy", 33.8739, 35.5011),
            MapFeature("Jalloul", LANDMARK, "fuel", 33.8737, 35.4998),
        )
        val card = NearbyDescriber.describe(33.87300, 35.50050, 10.0, features)
        assertEquals(setOf("Omar Bin Abdul Aziz Mosque", "Mhaidly", "Jalloul"), card.landmarks.map { it.name }.toSet())
        assertTrue("about 10 m" in card.text(), "never claims better than 10 m: ${card.text()}")
    }

    @Test
    fun `steps and footpaths are not given as the street`() {
        val card = NearbyDescriber.describe(33.8992, 35.4795, 10.0, bliss)
        assertTrue(card.street != "Chemistry Stairs", card.street)
    }

    @Test
    fun `a loose fix lists the other streets it could be`() {
        val card = NearbyDescriber.describe(33.89960, 35.47990, 120.0, bliss)
        assertTrue(card.otherStreets.isNotEmpty(), card.toString())
        assertTrue("Could also be" in card.text(), card.text())
        assertTrue("this area only" in card.text())
    }

    @Test
    fun `with no map the card still has the plus code and accuracy`() {
        val card = LocationCards.make(null, 33.87300, 35.50050, 30.0)
        assertNull(card.address())
        assertTrue(card.text().startsWith("Plus Code 8G5Q"), card.text())
        val failing = PlaceLookup { _, _, _ -> error("map file missing") }
        assertEquals(card, LocationCards.make(failing, 33.87300, 35.50050, 30.0))
    }

    @Test
    fun `nothing nearby in the map still gives a usable card`() {
        val card = NearbyDescriber.describe(34.2, 36.1, 25.0, emptyList())
        assertNull(card.street); assertNull(card.area); assertTrue(card.landmarks.isEmpty())
        assertEquals(card.plusCode, card.shortCode)
    }
}
