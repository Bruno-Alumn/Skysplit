// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// A weather model that can be compared to others.
struct WeatherModel: Identifiable, Hashable, Sendable {
    enum Source: Sendable {
        case openMeteo
        case metNorway
        case aemet
    }

    let id: String
    let name: String
    /// Short enough to be used as a legend in the chart and the matrix.
    let shortName: String
    let source: Source
    /// Time between two forecasts of the model itself. Open-Meteo always serves hourly values.
    let stepHours: Int
    /// Colors identify the model, so they never depend on which other models are selected.
    let lightColor: UInt32
    let darkColor: UInt32

    static let ecmwf = WeatherModel(
        id: "ecmwf_ifs025", name: "ECMWF IFS", shortName: "ECMWF", source: .openMeteo,
        stepHours: 3, lightColor: 0x2A78D6, darkColor: 0x4DA3FF
    )
    static let gfs = WeatherModel(
        id: "gfs_seamless", name: "NOAA GFS", shortName: "GFS", source: .openMeteo,
        stepHours: 1, lightColor: 0xEB6834, darkColor: 0xF07846
    )
    static let icon = WeatherModel(
        id: "icon_seamless", name: "DWD ICON", shortName: "ICON", source: .openMeteo,
        stepHours: 1, lightColor: 0x1BAF7A, darkColor: 0x28C48B
    )
    static let meteoFrance = WeatherModel(
        id: "meteofrance_seamless", name: "Météo-France ARPEGE/AROME", shortName: "M-France", source: .openMeteo,
        stepHours: 1, lightColor: 0xD99000, darkColor: 0xE8A825
    )
    static let metNorway = WeatherModel(
        id: "metno", name: "MET Norway", shortName: "MET No", source: .metNorway,
        stepHours: 1, lightColor: 0xD95D8B, darkColor: 0xF078A8
    )
    static let gem = WeatherModel(
        id: "gem_seamless", name: "ECCC GEM", shortName: "GEM", source: .openMeteo,
        stepHours: 1, lightColor: 0x1A8F3C, darkColor: 0x49C96E
    )
    static let aemet = WeatherModel(
        id: "aemet", name: "AEMET", shortName: "AEMET", source: .aemet,
        stepHours: 1, lightColor: 0x7C4DFF, darkColor: 0xA47CFF
    )

    /// Every model that is fetched, in display order. Same order and ids as Skysplit for Android.
    static let catalog: [WeatherModel] = [ecmwf, gfs, icon, meteoFrance, metNorway, gem, aemet]

    /// Global models applicable worldwide (all non-regional models).
    static let globalModels: [WeatherModel] = catalog.filter { $0.source != .aemet }

    static func named(_ id: String) -> WeatherModel? {
        catalog.first { $0.id == id }
    }

    /// Returns `disabled` unchanged if at least one global (non-AEMET) model remains enabled,
    /// otherwise keeps the first global model enabled so non-Spanish cities never lock into zero models.
    static func sanitizedDisabledModelIDs(_ disabled: Set<String>) -> Set<String> {
        let globalIDs = Set(globalModels.map(\.id))
        guard globalIDs.isSubset(of: disabled) else { return disabled }
        var repaired = disabled
        repaired.remove(ecmwf.id)
        return repaired
    }
}
