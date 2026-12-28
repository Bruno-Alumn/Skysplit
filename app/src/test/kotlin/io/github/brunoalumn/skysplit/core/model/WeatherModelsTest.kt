package io.github.brunoalumn.skysplit.core.model

import androidx.compose.ui.graphics.toArgb
import io.github.brunoalumn.skysplit.ui.theme.DarkSkysplitColors
import io.github.brunoalumn.skysplit.ui.theme.LightSkysplitColors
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
    fun `AemetCoverage detects Mainland Spain, Balearics, Ceuta-Melilla, and Canary Islands while excluding border towns and neighbors`() {
        // Spanish cities (both with countryCode ES and with blank countryCode)
        assertTrue(AemetCoverage.isInSpain(40.4168, -3.7038, "ES")) // Madrid
        assertTrue(AemetCoverage.isInSpain(40.4168, -3.7038, "")) // Madrid without country code
        assertTrue(AemetCoverage.isInSpain(41.3874, 2.1686, "")) // Barcelona
        assertTrue(AemetCoverage.isInSpain(39.4699, -0.3763, "")) // Valencia
        assertTrue(AemetCoverage.isInSpain(37.3891, -5.9845, "")) // Seville
        assertTrue(AemetCoverage.isInSpain(36.7213, -4.4214, "")) // Málaga
        assertTrue(AemetCoverage.isInSpain(43.2630, -2.9350, "")) // Bilbao
        assertTrue(AemetCoverage.isInSpain(43.3183, -1.9812, "")) // San Sebastián
        assertTrue(AemetCoverage.isInSpain(42.2406, -8.7207, "")) // Vigo (Galicia)
        assertTrue(AemetCoverage.isInSpain(43.3623, -8.4115, "")) // A Coruña
        assertTrue(AemetCoverage.isInSpain(38.8794, -6.9707, "")) // Badajoz (border ES)
        assertTrue(AemetCoverage.isInSpain(37.2130, -7.4050, "")) // Ayamonte (border ES)
        assertTrue(AemetCoverage.isInSpain(36.0143, -5.6044, "")) // Tarifa
        assertTrue(AemetCoverage.isInSpain(36.1317, -5.4500, "")) // Algeciras
        assertTrue(AemetCoverage.isInSpain(36.1681, -5.3478, "")) // La Línea de la Concepción
        assertTrue(AemetCoverage.isInSpain(42.4317, 1.9281, "")) // Puigcerdà
        assertTrue(AemetCoverage.isInSpain(42.7024, 0.7950, "")) // Viella (Val d'Aran)
        assertTrue(AemetCoverage.isInSpain(39.5696, 2.6502, "")) // Palma de Mallorca
        assertTrue(AemetCoverage.isInSpain(38.9067, 1.4206, "")) // Ibiza
        assertTrue(AemetCoverage.isInSpain(39.8885, 4.2658, "")) // Mahón (Menorca)
        assertTrue(AemetCoverage.isInSpain(35.8894, -5.3213, "")) // Ceuta
        assertTrue(AemetCoverage.isInSpain(35.2923, -2.9381, "")) // Melilla

        // Canary Islands: El Hierro through Lanzarote + La Graciosa
        assertTrue(AemetCoverage.isInSpain(27.7406, -18.0204, "")) // El Hierro
        assertTrue(AemetCoverage.isInSpain(28.6835, -17.7642, "")) // La Palma
        assertTrue(AemetCoverage.isInSpain(28.0916, -17.1133, "")) // La Gomera
        assertTrue(AemetCoverage.isInSpain(28.4636, -16.2518, "")) // Tenerife
        assertTrue(AemetCoverage.isInSpain(28.1235, -15.4363, "")) // Gran Canaria
        assertTrue(AemetCoverage.isInSpain(28.5004, -13.8627, "")) // Fuerteventura
        assertTrue(AemetCoverage.isInSpain(28.9630, -13.5477, "")) // Lanzarote
        assertTrue(AemetCoverage.isInSpain(29.2314, -13.5034, "")) // La Graciosa

        // Portugal border towns MUST be excluded even with blank countryCode
        assertFalse(AemetCoverage.isInSpain(38.7223, -9.1393, "")) // Lisbon
        assertFalse(AemetCoverage.isInSpain(41.1579, -8.6291, "")) // Porto
        assertFalse(AemetCoverage.isInSpain(37.0194, -7.9304, "")) // Faro
        assertFalse(AemetCoverage.isInSpain(37.1940, -7.4150, "")) // Vila Real de Santo António
        assertFalse(AemetCoverage.isInSpain(38.8810, -7.1630, "")) // Elvas
        assertFalse(AemetCoverage.isInSpain(39.2967, -7.4312, "")) // Portalegre
        assertFalse(AemetCoverage.isInSpain(40.5373, -7.2676, "")) // Guarda
        assertFalse(AemetCoverage.isInSpain(41.4969, -6.2731, "")) // Miranda do Douro
        assertFalse(AemetCoverage.isInSpain(41.8058, -6.7572, "")) // Bragança
        assertFalse(AemetCoverage.isInSpain(41.7406, -7.4708, "")) // Chaves
        assertFalse(AemetCoverage.isInSpain(42.0282, -8.6440, "")) // Valença

        // Andorra & Gibraltar MUST be excluded
        assertFalse(AemetCoverage.isInSpain(42.5063, 1.5218, "")) // Andorra la Vella
        assertFalse(AemetCoverage.isInSpain(36.1408, -5.3536, "")) // Gibraltar

        // French Pyrenees & southern France MUST be excluded
        assertFalse(AemetCoverage.isInSpain(43.4832, -1.5586, "")) // Biarritz
        assertFalse(AemetCoverage.isInSpain(43.2951, -0.3708, "")) // Pau
        assertFalse(AemetCoverage.isInSpain(43.0915, -0.0457, "")) // Lourdes
        assertFalse(AemetCoverage.isInSpain(43.6047, 1.4442, "")) // Toulouse
        assertFalse(AemetCoverage.isInSpain(42.6887, 2.8948, "")) // Perpignan
        assertFalse(AemetCoverage.isInSpain(43.6108, 3.8767, "")) // Montpellier

        // Northern Morocco & Western Sahara MUST be excluded (only Ceuta/Melilla enclaves included)
        assertFalse(AemetCoverage.isInSpain(35.7595, -5.8340, "")) // Tangier
        assertFalse(AemetCoverage.isInSpain(35.5785, -5.3684, "")) // Tétouan
        assertFalse(AemetCoverage.isInSpain(35.2446, -3.9317, "")) // Al Hoceima
        assertFalse(AemetCoverage.isInSpain(35.1681, -2.9335, "")) // Nador
        assertFalse(AemetCoverage.isInSpain(27.9396, -12.9260, "")) // Tarfaya
        assertFalse(AemetCoverage.isInSpain(32.6669, -16.9241, "")) // Madeira

        // Other countries & invalid coordinates
        assertFalse(AemetCoverage.isInSpain(51.5074, -0.1278, "GB")) // London
        assertFalse(AemetCoverage.isInSpain(51.5074, -0.1278, ""))
        assertFalse(AemetCoverage.isInSpain(48.8566, 2.3522, "FR")) // Paris
        assertFalse(AemetCoverage.isInSpain(40.7128, -74.0060, "US")) // New York
        assertFalse(AemetCoverage.isInSpain(Double.NaN, -3.7038, ""))
        assertFalse(AemetCoverage.isInSpain(40.4168, Double.POSITIVE_INFINITY, ""))

        // Synced cities without countryCode use country name fallback cleanly
        val syncedAndorra = City("sync:1", "Andorra la Vella", country = "Andorra", countryCode = "", latitude = 42.5063, longitude = 1.5218)
        assertFalse(AemetCoverage.isInSpain(syncedAndorra))
        val syncedPortugal = City("sync:2", "Elvas", country = "Portugal", countryCode = "", latitude = 38.881, longitude = -7.163)
        assertFalse(AemetCoverage.isInSpain(syncedPortugal))
        val syncedSpain = City("sync:3", "Madrid", country = "España", countryCode = "", latitude = 40.4168, longitude = -3.7038)
        assertTrue(AemetCoverage.isInSpain(syncedSpain))

        // Time zone selection for Spain regions
        assertEquals("Europe/Madrid", AemetCoverage.timeZoneIdFor(40.4168, -3.7038))
        assertEquals("Europe/Madrid", AemetCoverage.timeZoneIdFor(39.5696, 2.6502))
        assertEquals("Atlantic/Canary", AemetCoverage.timeZoneIdFor(28.4636, -16.2518))
    }

    @Test
    fun `SyncState toString redacts passphrase and API key preview`() {
        val state = SyncState(
            passphrase = "super-secret-passphrase",
            hasAemetKey = true,
            aemetApiKeyPreview = "eyJhbG••••1234",
        )
        val rendered = state.toString()
        assertFalse(rendered.contains("super-secret-passphrase"))
        assertFalse(rendered.contains("eyJhbG"))
        assertTrue(rendered.contains("hasPassphrase=true"))
    }

    @Test
    fun `AppSettings defaults Tailscale Sync and API key sharing to ON`() {
        val defaults = AppSettings()
        assertTrue(defaults.syncEnabled)
        assertTrue(defaults.syncApiKeys)
        assertTrue(WeatherModel.AEMET in defaults.enabledModels)
    }

    @Test
    fun `model and agreement color tokens match canonical cross-platform hex table`() {
        val expectedModels = mapOf(
            WeatherModel.ECMWF to (0xFF2A78D6L to 0xFF4DA3FFL),
            WeatherModel.GFS to (0xFFE05A2BL to 0xFFF27449L),
            WeatherModel.ICON to (0xFF16A394L to 0xFF26C4B3L),
            WeatherModel.METEO_FRANCE to (0xFFD49B00L to 0xFFF0B829L),
            WeatherModel.MET_NORWAY to (0xFFD95D8BL to 0xFFF078A8L),
            WeatherModel.GEM to (0xFF5C8A3CL to 0xFF82B85EL),
            WeatherModel.AEMET to (0xFF7C4DFFL to 0xFFA47CFFL),
        )
        assertEquals(WeatherModel.entries.toSet(), expectedModels.keys)
        expectedModels.forEach { (model, expected) ->
            val (lightArgb, darkArgb) = expected
            assertEquals(lightArgb, model.lightColorArgb, "Light ARGB mismatch for $model")
            assertEquals(darkArgb, model.darkColorArgb, "Dark ARGB mismatch for $model")
            assertEquals(lightArgb.toInt(), LightSkysplitColors.modelColor(model).toArgb(), "Light theme color mismatch for $model")
            assertEquals(darkArgb.toInt(), DarkSkysplitColors.modelColor(model).toArgb(), "Dark theme color mismatch for $model")
        }

        val expectedAgreement = mapOf(
            AgreementLevel.HIGH to (0xFF0B7A34L to 0xFF3DBE6CL),
            AgreementLevel.MEDIUM to (0xFF9A6200L to 0xFFF2B33DL),
            AgreementLevel.LOW to (0xFFC62828L to 0xFFFF7B72L),
        )
        assertEquals(AgreementLevel.entries.toSet(), expectedAgreement.keys)
        expectedAgreement.forEach { (level, expected) ->
            val (lightArgb, darkArgb) = expected
            assertEquals(lightArgb.toInt(), LightSkysplitColors.agreementColor(level).toArgb(), "Light agreement mismatch for $level")
            assertEquals(darkArgb.toInt(), DarkSkysplitColors.agreementColor(level).toArgb(), "Dark agreement mismatch for $level")
        }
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
