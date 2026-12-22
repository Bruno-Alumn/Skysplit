/*
 * This file is part of Skysplit, a fork of Breezy Weather.
 *
 * Skysplit is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Skysplit is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Skysplit. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.compare

import breezyweather.domain.location.model.Location
import breezyweather.domain.weather.model.Base
import breezyweather.domain.weather.model.Hourly
import breezyweather.domain.weather.model.Precipitation
import breezyweather.domain.weather.model.Temperature
import breezyweather.domain.weather.model.Weather
import breezyweather.domain.weather.model.Wind
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.breezyweather.domain.compare.HOUR_IN_MILLIS
import org.breezyweather.domain.compare.hasDistinctPrimarySource
import org.breezyweather.domain.compare.toPrimaryForecast
import org.breezyweather.sources.compare.json.CompareMetNorwayResult
import org.breezyweather.sources.compare.json.CompareOpenMeteoResult
import org.breezyweather.sources.compare.toForecastPoints
import org.breezyweather.unit.precipitation.Precipitation.Companion.inches
import org.breezyweather.unit.precipitation.Precipitation.Companion.millimeters
import org.breezyweather.unit.speed.Speed.Companion.kilometersPerHour
import org.breezyweather.unit.temperature.Temperature.Companion.fahrenheit
import org.junit.jupiter.api.Test
import java.util.Date

class CompareConverterTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    @Test
    fun `Open-Meteo precipitation is moved to the hour during which it falls`() {
        val points = json.decodeFromString<CompareOpenMeteoResult>(
            """
            {"latitude":45.0,"hourly_units":{"time":"unixtime"},"hourly":{
                "time":[1781740800,1781744400,1781748000,1781751600],
                "temperature_2m":[10.5,11.0,12.0,null],
                "precipitation":[9.0,0.4,0.0,null],
                "precipitation_probability":[null,40,10,null],
                "wind_speed_10m":[1.0,2.0,3.0,null],
                "wind_direction_10m":[180,190,200,null]
            }}
            """.trimIndent()
        ).toForecastPoints()

        points.map { it.time } shouldContainExactly List(3) { START + it * HOUR_IN_MILLIS }
        points.map { it.temperature } shouldContainExactly listOf(10.5, 11.0, 12.0)
        points.map { it.precipitation } shouldContainExactly listOf(0.4, 0.0, null)
        points.map { it.precipitationProbability } shouldContainExactly listOf(40.0, 10.0, null)
        points[0].windDirection shouldBe 180.0
        points[0].cloudCover.shouldBeNull()
    }

    @Test
    fun `MET Norway switches from 1 to 6 hours`() {
        val points = json.decodeFromString<CompareMetNorwayResult>(
            """
            {"type":"Feature","properties":{"timeseries":[
                {"time":"2026-06-18T00:00:00Z","data":{
                    "instant":{"details":{"air_temperature":10.0,"wind_speed":3.0,"wind_speed_of_gust":7.0,
                        "wind_from_direction":270.0,"relative_humidity":80.0,"cloud_area_fraction":50.0}},
                    "next_1_hours":{"summary":{"symbol_code":"rain"},
                        "details":{"precipitation_amount":0.5,"probability_of_precipitation":60.0}},
                    "next_6_hours":{"details":{"precipitation_amount":3.0}}}},
                {"time":"2026-06-18T01:00:00Z","data":{
                    "instant":{"details":{"air_temperature":9.0}},
                    "next_6_hours":{"details":{"precipitation_amount":1.2}}}}
            ]}}
            """.trimIndent()
        ).toForecastPoints()

        points shouldHaveSize 2
        points[0].let {
            it.time shouldBe START
            it.temperature shouldBe 10.0
            it.windGusts shouldBe 7.0
            it.precipitation shouldBe 0.5
            it.precipitationHours shouldBe 1
            it.precipitationProbability shouldBe 60.0
        }
        points[1].precipitation shouldBe 1.2
        points[1].precipitationHours shouldBe 6
    }

    @Test
    fun `answers without data give no points`() {
        json.decodeFromString<CompareOpenMeteoResult>("{}").toForecastPoints().shouldBeEmpty()
        json.decodeFromString<CompareOpenMeteoResult>("""{"hourly":{"time":[0,3600],"temperature_2m":[null,null]}}""")
            .toForecastPoints().shouldBeEmpty()
        json.decodeFromString<CompareMetNorwayResult>("""{"properties":{}}""").toForecastPoints().shouldBeEmpty()
    }

    @Test
    fun `precipitation of the main source falls at the same time as in models`() {
        val weather = Weather(
            hourlyForecast = listOf(9.0, 2.0, 0.0).mapIndexed { i, total ->
                Hourly(
                    date = Date(START + i * HOUR_IN_MILLIS),
                    precipitation = Precipitation(total = total.millimeters)
                )
            }
        )
        weather.toPrimaryForecast("openmeteo").shouldNotBeNull().points.map { it.precipitation } shouldContainExactly
            listOf(2.0, 0.0, null)
        weather.toPrimaryForecast("openweather").shouldNotBeNull().points.map { it.precipitation } shouldContainExactly
            listOf(9.0, 2.0, 0.0)
    }

    @Test
    fun `main source is converted to common units`() {
        val forecast = Weather(
            base = Base(forecastUpdateTime = Date(START)),
            hourlyForecast = List(2) {
                Hourly(
                    date = Date(START + it * 3 * HOUR_IN_MILLIS),
                    temperature = Temperature(temperature = 50.0.fahrenheit),
                    precipitation = Precipitation(total = 1.0.inches),
                    wind = Wind(degree = -1.0, speed = 36.0.kilometersPerHour)
                )
            }
        ).toPrimaryForecast("openweather").shouldNotBeNull()

        forecast.fetchedAt shouldBe START
        forecast.points[0].let {
            it.temperature.shouldNotBeNull() shouldBe (10.0 plusOrMinus 0.1)
            it.precipitation.shouldNotBeNull() shouldBe (25.4 plusOrMinus 0.1)
            it.windSpeed.shouldNotBeNull() shouldBe (10.0 plusOrMinus 0.1)
            it.windDirection.shouldBeNull()
            it.precipitationHours shouldBe 3
        }
        // Not everything in a single hour
        forecast.points[1].precipitationHours shouldBe 3
        Weather().toPrimaryForecast("openweather").shouldBeNull()
    }

    @Test
    fun `main source is only distinct if it is not already in the catalog`() {
        fun location(source: String, model: String? = null) = Location(
            forecastSource = source,
            parameters = model?.let { mapOf(source to mapOf("weatherModels" to it)) } ?: emptyMap()
        )
        location("accu").hasDistinctPrimarySource shouldBe true
        location("openmeteo").hasDistinctPrimarySource shouldBe true
        location("openmeteo", "best_match").hasDistinctPrimarySource shouldBe true
        location("openmeteo", "dwd_icon_seamless").hasDistinctPrimarySource shouldBe false
        location("metno").hasDistinctPrimarySource shouldBe false
    }
}
