// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// A weather model that can be compared to others.
struct WeatherModel: Identifiable, Hashable, Sendable {
    enum Source: Sendable {
        case openMeteo
        case metNorway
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
        stepHours: 3, lightColor: 0x2A78D6, darkColor: 0x3987E5
    )
    static let gfs = WeatherModel(
        id: "gfs_seamless", name: "NOAA GFS", shortName: "GFS", source: .openMeteo,
        stepHours: 1, lightColor: 0xEB6834, darkColor: 0xD95926
    )
    static let icon = WeatherModel(
        id: "icon_seamless", name: "DWD ICON", shortName: "ICON", source: .openMeteo,
        stepHours: 1, lightColor: 0x1BAF7A, darkColor: 0x199E70
    )
    static let meteoFrance = WeatherModel(
        id: "meteofrance_seamless", name: "Météo-France ARPEGE/AROME", shortName: "M-France", source: .openMeteo,
        stepHours: 1, lightColor: 0xEDA100, darkColor: 0xC98500
    )
    static let metNorway = WeatherModel(
        id: "metno", name: "MET Norway", shortName: "MET No", source: .metNorway,
        stepHours: 1, lightColor: 0xE87BA4, darkColor: 0xD55181
    )
    static let gem = WeatherModel(
        id: "gem_seamless", name: "ECCC GEM", shortName: "GEM", source: .openMeteo,
        stepHours: 1, lightColor: 0x008300, darkColor: 0x008300
    )

    /// Every model that is fetched, in display order. Same order and ids as Skysplit for Android.
    static let catalog: [WeatherModel] = [ecmwf, gfs, icon, meteoFrance, metNorway, gem]

    static func named(_ id: String) -> WeatherModel? {
        catalog.first { $0.id == id }
    }
}
