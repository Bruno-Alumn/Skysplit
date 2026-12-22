// SPDX-License-Identifier: LGPL-3.0-only
import Foundation

/// Position of the sun, good to a fraction of a degree. Enough to tell day from night without another request.
enum Solar {
    /// Angle of the sun above the horizon, in degrees.
    static func elevation(at date: Date, latitude: Double, longitude: Double) -> Double {
        let radians = Double.pi / 180
        // Days since 1 January 2000 at noon UTC.
        let days = date.timeIntervalSince1970 / 86_400 - 10_957.5

        let meanLongitude = positiveRemainder(280.460 + 0.9856474 * days, 360)
        let meanAnomaly = positiveRemainder(357.528 + 0.9856003 * days, 360) * radians
        let eclipticLongitude = (meanLongitude + 1.915 * sin(meanAnomaly) + 0.020 * sin(2 * meanAnomaly)) * radians
        let obliquity = (23.439 - 0.0000004 * days) * radians

        let rightAscension = atan2(cos(obliquity) * sin(eclipticLongitude), cos(eclipticLongitude))
        let declination = asin(sin(obliquity) * sin(eclipticLongitude))

        let siderealHours = positiveRemainder(18.697374558 + 24.06570982441908 * days, 24)
        let hourAngle = siderealHours * 15 * radians + longitude * radians - rightAscension

        let phi = latitude * radians
        return asin(sin(phi) * sin(declination) + cos(phi) * cos(declination) * cos(hourAngle)) / radians
    }

    /// The sun is up when its upper edge is above the horizon, refraction included.
    static func isDaylight(at date: Date, latitude: Double, longitude: Double) -> Bool {
        elevation(at: date, latitude: latitude, longitude: longitude) > -0.833
    }
}
