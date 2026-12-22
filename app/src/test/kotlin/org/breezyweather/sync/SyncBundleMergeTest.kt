/*
 * This file is part of Breezy Weather.
 *
 * Breezy Weather is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, version 3 of the License.
 *
 * Breezy Weather is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Breezy Weather. If not, see <https://www.gnu.org/licenses/>.
 */

package org.breezyweather.sync

import breezyweather.domain.location.model.Location
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.runBlocking
import org.breezyweather.domain.compare.CompareModel
import org.breezyweather.domain.sync.SyncBundle
import org.breezyweather.domain.sync.SyncChanges
import org.breezyweather.domain.sync.SyncModelIds
import org.breezyweather.domain.sync.SyncSection
import org.breezyweather.domain.sync.SyncSectionState
import org.breezyweather.domain.sync.TailscaleAddressDetector
import org.breezyweather.sources.sync.SyncBundleMapper
import org.breezyweather.unit.precipitation.PrecipitationUnit
import org.breezyweather.unit.speed.SpeedUnit
import org.breezyweather.unit.temperature.TemperatureUnit
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.util.TimeZone

class SyncBundleMergeTest {

    private val lisbon = SyncBundle.City("Lisbon", "Portugal", 38.7167, -9.1333, "Europe/Lisbon", "openmeteo")
    private val madrid = SyncBundle.City("Madrid", "Spain", 40.4165, -3.7026, "Europe/Madrid", "aemet")
    private val oslo = SyncBundle.City("Oslo", "Norway", 59.9127, 10.7461, "Europe/Oslo", "metno")

    private fun bundle(
        cities: Long = 0L,
        compareModels: Long = 0L,
        units: Long = 0L,
        preferences: Long = 0L,
        apiKeys: Long = 0L,
        tag: String,
    ) = SyncBundle(
        cities = SyncBundle.Cities(cities, if (tag == "local") listOf(lisbon) else listOf(madrid, oslo)),
        compareModels = SyncBundle.CompareModels(
            compareModels,
            if (tag == "local") listOf("ecmwf_ifs", "gfs") else listOf("icon", "metno", "gem")
        ),
        units = SyncBundle.Units(
            units,
            temperature = if (tag == "local") "C" else "F",
            speed = if (tag == "local") "km/h" else "mph",
            precipitation = if (tag == "local") "mm" else "in",
            clock24h = tag == "local"
        ),
        preferences = SyncBundle.Preferences(
            preferences,
            outdoorPreset = if (tag == "local") "GENERAL" else "CYCLING",
            radarWindOverlay = tag == "local",
            radarSpeed = if (tag == "local") 1 else 2,
            divergenceAlerts = tag != "local",
            divergenceStrict = tag != "local"
        ),
        apiKeys = SyncBundle.ApiKeys(apiKeys, mapOf("aemet" to "key-of-$tag"))
    )

    @Test
    fun `newer sections of the other device are adopted, newer sections of this device are kept`() {
        val local = bundle(cities = 100L, compareModels = 500L, units = 300L, preferences = 50L, apiKeys = 9L, "local")
        val remote = bundle(cities = 200L, compareModels = 400L, units = 301L, preferences = 0L, apiKeys = 8L, "remote")

        val result = SyncBundle.merge(local, remote, acceptApiKeys = true)

        result.adopted shouldContainExactly setOf(SyncSection.CITIES, SyncSection.UNITS)
        result.bundle shouldBe SyncBundle(
            schemaVersion = 1,
            cities = remote.cities,
            compareModels = local.compareModels,
            units = remote.units,
            preferences = local.preferences,
            apiKeys = local.apiKeys
        )
        result.changes shouldBe SyncChanges(cities = 2, units = true)
    }

    @Test
    fun `each section is merged on its own`() {
        SyncSection.entries.forEach { section ->
            fun at(other: SyncSection) = if (other == section) 2L else 1L
            val local = bundle(1L, 1L, 1L, 1L, 1L, "local")
            val remote = bundle(
                at(SyncSection.CITIES),
                at(SyncSection.COMPARE_MODELS),
                at(SyncSection.UNITS),
                at(SyncSection.PREFERENCES),
                at(SyncSection.API_KEYS),
                "remote"
            )
            val result = SyncBundle.merge(local, remote, acceptApiKeys = true)
            result.adopted shouldContainExactly setOf(section)
            SyncSection.entries.forEach { result.bundle.updatedAt(it) shouldBe at(it) }
            // The other way round, nothing is taken
            SyncBundle.merge(remote, local, acceptApiKeys = true).adopted.shouldBeEmpty()
        }
    }

    @Test
    fun `sections that were changed at the same time are kept`() {
        val local = bundle(7L, 7L, 7L, 7L, 7L, "local")
        val remote = bundle(7L, 7L, 7L, 7L, 7L, "remote")
        val result = SyncBundle.merge(local, remote, acceptApiKeys = true)
        result.adopted.shouldBeEmpty()
        result.bundle shouldBe local
        result.changes.isEmpty shouldBe true
    }

    @Test
    fun `both devices end up with the same sections`() {
        val phone = bundle(cities = 100L, compareModels = 500L, units = 300L, preferences = 50L, apiKeys = 9L, "local")
        val mac = bundle(cities = 200L, compareModels = 400L, units = 301L, preferences = 10L, apiKeys = 8L, "remote")

        // The Mac answers with what it has once merged, which the phone merges with what it has
        val onMac = SyncBundle.merge(mac, phone, acceptApiKeys = true)
        val onPhone = SyncBundle.merge(phone, onMac.bundle, acceptApiKeys = true)

        onPhone.bundle shouldBe onMac.bundle
        onMac.adopted shouldContainExactly setOf(
            SyncSection.COMPARE_MODELS,
            SyncSection.PREFERENCES,
            SyncSection.API_KEYS
        )
        onPhone.adopted shouldContainExactly setOf(SyncSection.CITIES, SyncSection.UNITS)
        // Syncing again changes nothing
        SyncBundle.merge(onPhone.bundle, onMac.bundle, acceptApiKeys = true).adopted.shouldBeEmpty()
    }

    @Test
    fun `a device that was just installed takes everything and gives nothing`() {
        val fresh = SyncBundle()
        val configured = bundle(10L, 20L, 30L, 40L, 50L, "remote")

        val onFresh = SyncBundle.merge(fresh, configured, acceptApiKeys = true)
        onFresh.adopted shouldContainExactly SyncSection.entries.toSet()
        onFresh.bundle shouldBe configured

        val onConfigured = SyncBundle.merge(configured, fresh, acceptApiKeys = true)
        onConfigured.adopted.shouldBeEmpty()
        onConfigured.bundle shouldBe configured
    }

    @Test
    fun `keys of another device are only taken when the user asked for it`() {
        val local = bundle(1L, 1L, 1L, 1L, 0L, "local").withoutApiKeys()
        val remote = bundle(1L, 1L, 1L, 1L, 99L, "remote")

        val refused = SyncBundle.merge(local, remote, acceptApiKeys = false)
        refused.adopted.shouldBeEmpty()
        refused.bundle.apiKeys shouldBe null
        refused.changes.apiKeys.shouldBeEmpty()

        val accepted = SyncBundle.merge(local, remote, acceptApiKeys = true)
        accepted.adopted shouldContainExactly setOf(SyncSection.API_KEYS)
        accepted.bundle.apiKeys shouldBe SyncBundle.ApiKeys(99L, mapOf("aemet" to "key-of-remote"))
        accepted.changes shouldBe SyncChanges(apiKeys = setOf("aemet"))
    }

    @Test
    fun `keys of this device never leave it when the user didn't ask for it`() {
        // Even if a bundle with keys is given by mistake
        val local = bundle(1L, 1L, 1L, 1L, 99L, "local")
        val remote = bundle(1L, 1L, 1L, 1L, 5L, "remote")
        val result = SyncBundle.merge(local, remote, acceptApiKeys = false)
        result.adopted.shouldBeEmpty()
        result.bundle.apiKeys shouldBe null
        result.bundle.toJson() shouldNotContain "key-of"
        // Not even an empty section, which would say that this device has no key
        result.bundle.toJson() shouldNotContain "apiKeys"

        local.withoutApiKeys().apiKeys shouldBe null
        local.withoutApiKeys().toJson() shouldNotContain "apiKeys"
        local.withoutApiKeys().copy(apiKeys = local.apiKeys) shouldBe local
    }

    @Test
    fun `keys that changed are told by the name of their source`() {
        val local = SyncBundle(
            apiKeys = SyncBundle.ApiKeys(1L, mapOf("aemet" to "old", "accu" to "same", "metoffice" to "removed"))
        )
        val remote = SyncBundle(
            apiKeys = SyncBundle.ApiKeys(2L, mapOf("aemet" to "new", "accu" to "same", "openweather" to "added"))
        )
        SyncBundle.merge(local, remote, acceptApiKeys = true).changes.apiKeys shouldContainExactly
            setOf("aemet", "metoffice", "openweather")
    }

    @Test
    fun `a device without cities or keys doesn't remove the ones of this device`() {
        val local = bundle(1L, 1L, 1L, 1L, 1L, "local")
        val remote = SyncBundle(
            cities = SyncBundle.Cities(updatedAt = 9L),
            apiKeys = SyncBundle.ApiKeys(updatedAt = 9L)
        )
        val result = SyncBundle.merge(local, remote, acceptApiKeys = true)
        result.adopted.shouldBeEmpty()
        result.bundle.cities shouldBe local.cities
        result.bundle.apiKeys shouldBe local.apiKeys

        // Nothing is lost when this device has none either
        val empty = SyncBundle()
        SyncBundle.merge(empty, remote, acceptApiKeys = true).adopted shouldContainExactly
            setOf(SyncSection.CITIES, SyncSection.API_KEYS)
    }

    @Test
    fun `a device without cities or keys takes the ones of a device that never changed them`() {
        // A Mac that syncs for the first time says that what it has was never changed, as phones know better
        val mac = bundle(0L, 0L, 0L, 0L, 0L, "remote")
        val phone = SyncBundle(apiKeys = SyncBundle.ApiKeys())

        val onPhone = SyncBundle.merge(phone, mac, acceptApiKeys = true)
        // Models, units and preferences are a matter of taste: each device keeps its own until one is changed
        onPhone.adopted shouldContainExactly setOf(SyncSection.CITIES, SyncSection.API_KEYS)
        onPhone.bundle.cities shouldBe mac.cities
        onPhone.bundle.apiKeys shouldBe mac.apiKeys
        onPhone.bundle.units shouldBe phone.units
        onPhone.changes shouldBe SyncChanges(cities = 2, apiKeys = setOf("aemet"))

        // The Mac keeps what it has
        SyncBundle.merge(mac, phone, acceptApiKeys = true).adopted.shouldBeEmpty()
        // And it is the same the next time
        SyncBundle.merge(onPhone.bundle, mac, acceptApiKeys = true).adopted.shouldBeEmpty()
        // Keys are still only taken when the user asked for it
        SyncBundle.merge(phone, mac, acceptApiKeys = false).adopted shouldContainExactly setOf(SyncSection.CITIES)

        // What was removed on purpose doesn’t come back: it was changed after what the other device has
        val emptied = SyncBundle(cities = SyncBundle.Cities(updatedAt = 5L), apiKeys = SyncBundle.ApiKeys(5L))
        SyncBundle.merge(emptied, mac, acceptApiKeys = true).adopted.shouldBeEmpty()
    }

    @Test
    fun `changes of several devices are told together`() {
        val first = SyncChanges(cities = 3, apiKeys = setOf("aemet"))
        val second = SyncChanges(cities = 4, units = true, apiKeys = setOf("accu"))
        first + second shouldBe SyncChanges(cities = 4, apiKeys = setOf("aemet", "accu"), units = true)
        (first + SyncChanges()) shouldBe first
        SyncChanges().isEmpty shouldBe true
        first.isEmpty shouldBe false
    }

    @Test
    fun `bundle is written as in the specification`() {
        val bundle = SyncBundle(
            cities = SyncBundle.Cities(1734880000001L, listOf(lisbon)),
            compareModels = SyncBundle.CompareModels(1734880000002L, listOf("ecmwf_ifs", "gfs")),
            units = SyncBundle.Units(1734880000003L, "F", "kt", "in", clock24h = false),
            preferences = SyncBundle.Preferences(
                1734880000004L,
                outdoorPreset = "WATER_WIND",
                radarWindOverlay = false,
                radarSpeed = 2,
                divergenceAlerts = true,
                divergenceStrict = true
            ),
            apiKeys = SyncBundle.ApiKeys(1734880000005L, mapOf("aemet" to "secret"))
        )
        bundle.toJson() shouldBe "{\"schemaVersion\":1," +
            "\"cities\":{\"updatedAt\":1734880000001,\"items\":[{\"name\":\"Lisbon\",\"country\":\"Portugal\"," +
            "\"latitude\":38.7167,\"longitude\":-9.1333,\"timeZone\":\"Europe/Lisbon\"," +
            "\"forecastSource\":\"openmeteo\"}]}," +
            "\"compareModels\":{\"updatedAt\":1734880000002,\"selectedIds\":[\"ecmwf_ifs\",\"gfs\"]}," +
            "\"units\":{\"updatedAt\":1734880000003,\"temperature\":\"F\",\"speed\":\"kt\"," +
            "\"precipitation\":\"in\",\"clock24h\":false}," +
            "\"preferences\":{\"updatedAt\":1734880000004,\"outdoorPreset\":\"WATER_WIND\"," +
            "\"radarWindOverlay\":false,\"radarSpeed\":2,\"divergenceAlerts\":true,\"divergenceStrict\":true}," +
            "\"apiKeys\":{\"updatedAt\":1734880000005,\"keys\":{\"aemet\":\"secret\"}}}"
        SyncBundle.fromJson(bundle.toJson()) shouldBe bundle
    }

    @Test
    fun `all fields are written, even when nothing was chosen`() {
        SyncBundle().toJson() shouldBe "{\"schemaVersion\":1," +
            "\"cities\":{\"updatedAt\":0,\"items\":[]}," +
            "\"compareModels\":{\"updatedAt\":0,\"selectedIds\":[]}," +
            "\"units\":{\"updatedAt\":0,\"temperature\":\"C\",\"speed\":\"km/h\",\"precipitation\":\"mm\"," +
            "\"clock24h\":true}," +
            "\"preferences\":{\"updatedAt\":0,\"outdoorPreset\":\"GENERAL\",\"radarWindOverlay\":true," +
            "\"radarSpeed\":1,\"divergenceAlerts\":false,\"divergenceStrict\":false}}"
        // Keys that are shared are there even if there is none
        SyncBundle(apiKeys = SyncBundle.ApiKeys()).toJson() shouldEndWith ",\"apiKeys\":{\"updatedAt\":0,\"keys\":{}}}"
    }

    @Test
    fun `fields that are not known yet are ignored, fields that are missing have their default value`() {
        val bundle = SyncBundle.fromJson(
            """
            {
              "schemaVersion": 1,
              "futureSection": {"updatedAt": 5, "items": [1, 2, 3]},
              "cities": {
                "updatedAt": 12,
                "items": [{"name": "Oslo", "latitude": 59.9127, "longitude": 10.7461, "elevation": 23, "id": 3143244}]
              },
              "units": {"updatedAt": 13, "temperature": "F", "pressure": "hPa"},
              "preferences": null,
              "apiKeys": {"updatedAt": 14}
            }
            """.trimIndent()
        )
        bundle shouldBe SyncBundle(
            cities = SyncBundle.Cities(12L, listOf(SyncBundle.City("Oslo", "", 59.9127, 10.7461, "", ""))),
            units = SyncBundle.Units(13L, temperature = "F"),
            apiKeys = SyncBundle.ApiKeys(14L)
        )
        // A section that is missing was never changed, so it never replaces anything
        val local = bundle(1L, 1L, 1L, 1L, 1L, "local")
        SyncBundle.merge(local, bundle, acceptApiKeys = true).adopted shouldContainExactly
            setOf(SyncSection.CITIES, SyncSection.UNITS)
    }

    @Test
    fun `keys are not printed`() {
        val bundle = SyncBundle(apiKeys = SyncBundle.ApiKeys(1L, mapOf("aemet" to "very-secret")))
        bundle.toString() shouldNotContain "very-secret"
        bundle.apiKeys.toString() shouldBe "ApiKeys(updatedAt=1, keys=[aemet])"
        SyncBundle.merge(SyncBundle(), bundle, acceptApiKeys = true).toString() shouldNotContain "very-secret"
    }

    @Test
    fun `fingerprint only depends on what the user chose`() {
        val bundle = bundle(1L, 2L, 3L, 4L, 5L, "local")
        val later = bundle(10L, 20L, 30L, 40L, 50L, "local")
        val other = bundle(1L, 2L, 3L, 4L, 5L, "remote")
        SyncSection.entries.forEach { section ->
            bundle.fingerprint(section) shouldBe later.fingerprint(section)
            bundle.fingerprint(section) shouldNotBe other.fingerprint(section)
            bundle.fingerprint(section).length shouldBe 64
            bundle.fingerprint(section) shouldNotContain "key-of"
        }
        // Models are a set, cities are a list
        SyncBundle(compareModels = SyncBundle.CompareModels(selectedIds = listOf("gfs", "icon")))
            .fingerprint(SyncSection.COMPARE_MODELS) shouldBe
            SyncBundle(compareModels = SyncBundle.CompareModels(selectedIds = listOf("icon", "gfs")))
                .fingerprint(SyncSection.COMPARE_MODELS)
        SyncBundle(cities = SyncBundle.Cities(items = listOf(lisbon, oslo)))
            .fingerprint(SyncSection.CITIES) shouldNotBe
            SyncBundle(cities = SyncBundle.Cities(items = listOf(oslo, lisbon))).fingerprint(SyncSection.CITIES)
    }

    @Test
    fun `a section is changed when it is not what it was`() {
        // Never synced: what the user chose is as old as the first sync, what is by default was never changed
        SyncSectionState.resolve(null, "a", isDefault = false, now = 100L) shouldBe SyncSectionState("a", 100L)
        SyncSectionState.resolve(null, "a", isDefault = true, now = 100L) shouldBe SyncSectionState("a", 0L)

        val previous = SyncSectionState("a", 100L)
        SyncSectionState.resolve(previous, "a", isDefault = false, now = 500L) shouldBe previous
        SyncSectionState.resolve(previous, "b", isDefault = false, now = 500L) shouldBe SyncSectionState("b", 500L)
        // Back to what is by default is a change as well
        SyncSectionState.resolve(previous, "b", isDefault = true, now = 500L) shouldBe SyncSectionState("b", 500L)
        // What came from a device whose clock is ahead is still replaced by what the user changes here
        SyncSectionState.resolve(SyncSectionState("a", 900L), "b", isDefault = false, now = 500L) shouldBe
            SyncSectionState("b", 901L)
    }

    @Test
    fun `models have the same ids on all platforms`() {
        SyncBundleMapper.toCanonicalModelIds(CompareModel.catalog.mapTo(HashSet()) { it.id }) shouldContainExactly
            listOf("ecmwf_ifs", "gfs", "icon", "meteofrance", "metno", "gem")
        // All models of the catalog can be synced
        CompareModel.catalog.forEach { model ->
            SyncModelIds.toLocal(SyncModelIds.toCanonical(model.id)!!) shouldBe model.id
        }
        // In the order of the catalog, without the main source of the location
        SyncBundleMapper.toCanonicalModelIds(setOf("primary", "metno", "gfs_seamless")) shouldContainExactly
            listOf("gfs", "metno")
        SyncModelIds.toCanonical(CompareModel.PRIMARY_ID) shouldBe null
        SyncModelIds.toLocal("ecmwf_ifs") shouldBe "ecmwf_ifs025"
        // Ids of the API are understood as well
        SyncModelIds.toLocal("ecmwf_ifs025") shouldBe "ecmwf_ifs025"
        SyncModelIds.toLocal("ukmo") shouldBe null
    }

    @Test
    fun `units are the ones other platforms have`() {
        SyncBundleMapper.toSyncTemperature(TemperatureUnit.CELSIUS) shouldBe "C"
        SyncBundleMapper.toSyncTemperature(TemperatureUnit.FAHRENHEIT) shouldBe "F"
        SyncBundleMapper.toSyncTemperature(TemperatureUnit.KELVIN) shouldBe "C"
        SyncBundleMapper.toSyncSpeed(SpeedUnit.KILOMETER_PER_HOUR) shouldBe "km/h"
        SyncBundleMapper.toSyncSpeed(SpeedUnit.MILE_PER_HOUR) shouldBe "mph"
        SyncBundleMapper.toSyncSpeed(SpeedUnit.KNOT) shouldBe "kt"
        SyncBundleMapper.toSyncSpeed(SpeedUnit.METER_PER_SECOND) shouldBe "m/s"
        SyncBundleMapper.toSyncSpeed(SpeedUnit.BEAUFORT_SCALE) shouldBe "km/h"
        SyncBundleMapper.toSyncPrecipitation(PrecipitationUnit.MILLIMETER) shouldBe "mm"
        SyncBundleMapper.toSyncPrecipitation(PrecipitationUnit.INCH) shouldBe "in"
        SyncBundleMapper.toSyncPrecipitation(PrecipitationUnit.CENTIMETER) shouldBe "mm"
    }

    private fun location(city: SyncBundle.City, customName: String? = null) = Location(
        latitude = city.latitude,
        longitude = city.longitude,
        timeZone = TimeZone.getTimeZone(city.timeZone),
        country = city.country,
        city = city.name,
        customName = customName,
        forecastSource = city.forecastSource
    )

    private fun mergeLocations(existing: List<Location>, cities: List<SyncBundle.City>) = runBlocking {
        SyncBundleMapper.mergeLocations(
            existing = existing,
            cities = cities,
            isForecastSource = { it in setOf("openmeteo", "aemet", "metno") },
            create = { location(it).copy(forecastSource = "created") }
        )
    }

    @Test
    fun `locations become cities, without the current position`() {
        val here = Location(latitude = 1.0, longitude = 2.0, isCurrentPosition = true, city = "Here")
        val notFound = Location(isCurrentPosition = false, city = "Nowhere")
        SyncBundleMapper.toCities(
            listOf(here, location(lisbon), location(madrid, customName = "Home"), notFound)
        ) shouldContainExactly listOf(lisbon, madrid.copy(name = "Home"))
    }

    @Test
    fun `cities of another device replace locations, which keep what this device knows`() {
        val here = Location(latitude = 1.0, longitude = 2.0, isCurrentPosition = true, city = "Here")
        val lisbonHere = location(lisbon).copy(
            airQualitySource = "openmeteo",
            parameters = mapOf("accu" to mapOf("cityId" to "230"))
        )
        val osloHere = location(oslo)

        val merged = mergeLocations(
            existing = listOf(here, lisbonHere, osloHere),
            // Almost the same place, with fewer decimals
            cities = listOf(madrid, lisbon.copy(latitude = 38.71672, longitude = -9.13328))
        )

        merged.map { it.city } shouldContainExactly listOf("Here", "Madrid", "Lisbon")
        merged[0] shouldBe here
        merged[1].forecastSource shouldBe "created"
        // Not replaced by a new one, which would have lost its weather
        merged[2] shouldBe lisbonHere
        merged[2].formattedId shouldBe lisbonHere.formattedId
        merged[2].parameters shouldBe lisbonHere.parameters
    }

    @Test
    fun `name and source of a city are the ones of the other device`() {
        val merged = mergeLocations(
            existing = listOf(location(lisbon), location(madrid), location(oslo, customName = "Cabin")),
            cities = listOf(
                lisbon.copy(name = "Lisboa", forecastSource = "metno"),
                // A source that only exists on the other device, and no name
                madrid.copy(name = " ", forecastSource = "smhi2"),
                oslo.copy(name = "Cabin")
            )
        )
        merged.map { it.customName } shouldContainExactly listOf("Lisboa", null, "Cabin")
        merged.map { it.forecastSource } shouldContainExactly listOf("metno", "aemet", "metno")
        merged.map { it.city } shouldContainExactly listOf("Lisbon", "Madrid", "Oslo")
    }

    @Test
    fun `cities that can't be locations are ignored`() {
        val merged = mergeLocations(
            existing = listOf(location(oslo)),
            cities = listOf(
                lisbon,
                // Twice
                lisbon.copy(name = "Lisboa"),
                SyncBundle.City("Null Island", "", 0.0, 0.0, "", ""),
                SyncBundle.City("Too far north", "", 91.0, 10.0, "", ""),
                SyncBundle.City("Too far east", "", 10.0, 181.0, "", ""),
                SyncBundle.City("Not a number", "", Double.NaN, 10.0, "", "")
            )
        )
        merged.map { it.city } shouldContainExactly listOf("Lisbon")
    }

    @Test
    fun `current position stays where it is`() {
        val here = Location(latitude = 1.0, longitude = 2.0, isCurrentPosition = true, city = "Here")
        mergeLocations(listOf(location(oslo), here), listOf(lisbon)).map { it.city } shouldContainExactly
            listOf("Lisbon", "Here")
        mergeLocations(listOf(here), listOf(lisbon, oslo)).map { it.city } shouldContainExactly
            listOf("Here", "Lisbon", "Oslo")
    }

    @Test
    fun `only what can be a key is written where sources read theirs`() {
        SyncBundleMapper.isValidApiKey("aemet", "eyJhbGciOiJIUzI1NiJ9.abc-DEF_123") shouldBe true
        SyncBundleMapper.isValidApiKey("aemet", "") shouldBe true
        SyncBundleMapper.isValidApiKey("aemet", "two\nlines") shouldBe false
        SyncBundleMapper.isValidApiKey("aemet", "k".repeat(1025)) shouldBe false
        SyncBundleMapper.isValidApiKey("", "key") shouldBe false
        SyncBundleMapper.isValidApiKey("../other_file", "key") shouldBe false
        SyncBundleMapper.isValidApiKey("AEMET", "key") shouldBe false
    }

    @Test
    fun `Tailscale addresses are in 100-64-0-0 slash 10`() {
        fun address(value: String) = InetAddress.getByName(value)
        listOf("100.64.0.0", "100.96.171.48", "100.100.100.100", "100.127.255.255").forEach {
            TailscaleAddressDetector.isTailscaleAddress(address(it)) shouldBe true
        }
        listOf("100.63.255.255", "100.128.0.0", "10.0.0.1", "192.168.1.20", "127.0.0.1", "101.64.0.1", "fd7a:115c::1")
            .forEach { TailscaleAddressDetector.isTailscaleAddress(address(it)) shouldBe false }
        TailscaleAddressDetector.isTailscaleAddress(byteArrayOf(100, 64, 0)) shouldBe false

        TailscaleAddressDetector.find(
            listOf("127.0.0.1", "fe80::1", "192.168.1.20", "100.96.171.48", "100.64.0.9").map(::address)
        ) shouldBe "100.96.171.48"
        TailscaleAddressDetector.find(listOf("127.0.0.1", "192.168.1.20").map(::address)) shouldBe null
        TailscaleAddressDetector.find(emptyList()) shouldBe null
    }
}
