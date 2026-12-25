package io.github.brunoalumn.skysplit.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WeatherModelsTest {

    @Test
    fun `canonical wire IDs match mac-companion protocol`() {
        assertEquals(
            listOf("ecmwf_ifs", "gfs", "icon", "meteofrance", "metno", "gem", "aemet"),
            WeatherModel.entries.map { it.wireId },
        )
        assertTrue(WeatherModel.AEMET in WeatherModel.defaultEnabled)
    }

    @Test
    fun `fromWireId resolves both canonical wire IDs and Open-Meteo IDs`() {
        assertEquals(WeatherModel.ECMWF, WeatherModel.fromWireId("ecmwf_ifs"))
        assertEquals(WeatherModel.ECMWF, WeatherModel.fromWireId("ecmwf_ifs025"))
        assertEquals(WeatherModel.GFS, WeatherModel.fromWireId("gfs"))
        assertEquals(WeatherModel.GFS, WeatherModel.fromWireId("gfs_seamless"))
        assertEquals(WeatherModel.ICON, WeatherModel.fromWireId("icon"))
        assertEquals(WeatherModel.METEO_FRANCE, WeatherModel.fromWireId("meteofrance"))
        assertEquals(WeatherModel.MET_NORWAY, WeatherModel.fromWireId("metno"))
        assertEquals(WeatherModel.GEM, WeatherModel.fromWireId("gem_seamless"))
        assertEquals(WeatherModel.AEMET, WeatherModel.fromWireId("aemet"))
        assertEquals(WeatherModel.AEMET, WeatherModel.fromWireId(" AEMET "))
        assertNull(WeatherModel.fromWireId("unknown_model"))
    }

    @Test
    fun `AemetCoverage detects Mainland Spain, Balearics, Ceuta-Melilla, and Canary Islands while excluding non-Spain`() {
        // Spanish cities (both with countryCode ES and with blank countryCode)
        assertTrue(AemetCoverage.isInSpain(40.4168, -3.7038, "ES")) // Madrid
        assertTrue(AemetCoverage.isInSpain(40.4168, -3.7038, "")) // Madrid without country code
        assertTrue(AemetCoverage.isInSpain(41.3874, 2.1686, "")) // Barcelona
        assertTrue(AemetCoverage.isInSpain(28.4636, -16.2518, "")) // Tenerife
        assertTrue(AemetCoverage.isInSpain(39.5696, 2.6502, "")) // Palma de Mallorca
        assertTrue(AemetCoverage.isInSpain(35.8894, -5.3213, "")) // Ceuta
        assertTrue(AemetCoverage.isInSpain(35.2923, -2.9381, "")) // Melilla
        assertTrue(AemetCoverage.isInSpain(42.2406, -8.7207, "")) // Vigo (Galicia)

        // Non-Spanish cities (both with countryCode and without)
        assertFalse(AemetCoverage.isInSpain(51.5074, -0.1278, "GB")) // London
        assertFalse(AemetCoverage.isInSpain(51.5074, -0.1278, "")) // London without country code
        assertFalse(AemetCoverage.isInSpain(48.8566, 2.3522, "FR")) // Paris
        assertFalse(AemetCoverage.isInSpain(48.8566, 2.3522, "")) // Paris without country code
        assertFalse(AemetCoverage.isInSpain(38.7223, -9.1393, "PT")) // Lisbon
        assertFalse(AemetCoverage.isInSpain(38.7223, -9.1393, "")) // Lisbon without country code
        assertFalse(AemetCoverage.isInSpain(40.7128, -74.0060, "US")) // New York
        assertFalse(AemetCoverage.isInSpain(40.7128, -74.0060, "")) // New York without country code

        // Time zone selection for Spain regions
        assertEquals("Europe/Madrid", AemetCoverage.timeZoneIdFor(40.4168, -3.7038))
        assertEquals("Europe/Madrid", AemetCoverage.timeZoneIdFor(39.5696, 2.6502))
        assertEquals("Atlantic/Canary", AemetCoverage.timeZoneIdFor(28.4636, -16.2518))
    }

    @Test
    fun `AppSettings defaults Tailscale Sync and API key sharing to ON`() {
        val defaults = AppSettings()
        assertTrue(defaults.syncEnabled)
        assertTrue(defaults.syncApiKeys)
        assertTrue(WeatherModel.AEMET in defaults.enabledModels)
    }

    @Test
    fun `city subtitle omits duplicate city name`() {
        val city = City(
            id = "1",
            name = "Berlin",
            region = "Berlin",
            country = "Germany",
            latitude = 52.52,
            longitude = 13.405,
            timeZoneId = "Europe/Berlin",
        )
        assertEquals("Germany", city.subtitle)
    }
}
