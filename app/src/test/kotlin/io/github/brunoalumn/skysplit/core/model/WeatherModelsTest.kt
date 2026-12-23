package io.github.brunoalumn.skysplit.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WeatherModelsTest {

    @Test
    fun `canonical wire IDs match mac-companion protocol`() {
        assertEquals(
            listOf("ecmwf_ifs", "gfs", "icon", "meteofrance", "metno", "gem"),
            WeatherModel.entries.map { it.wireId },
        )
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
        assertNull(WeatherModel.fromWireId("unknown_model"))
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
