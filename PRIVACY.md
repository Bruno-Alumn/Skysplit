Skysplit doesn’t collect any personal data.

Optionally, it can access your approximate or precise location to find weather data for your position. This data is shared with weather sources. If you don’t want to share your location, you can deny permissions and choose a city manually.

In the standard flavor, if you allow notifications, the app connects to GitHub every 24 hours at most to get the latest version of Skysplit. You can disable it from Settings > Notifications. If you tap “Update”, the new version is downloaded from GitHub. The version you currently have installed is not shared with GitHub (it is compared on device). The `freenet` flavor never checks for updates. [GitHub Privacy Policy](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement)

The icon packs feature (which allows you to customize weather icons) requires to list packages installed on your device. It will ignore all packages that don’t match one of these packs: Breezy Weather icon pack, Geometric Weather icon pack, Chronus icon pack. No data is collected, it is only processed at the moment it is needed.

Skysplit relies on third-party APIs to get various data such as your current location (if you decide to not use native GPS), location search or weather, please review their privacy policy (from Settings > Info icon > Privacy policy) and only use the ones you agree with.

The model comparison (Compare screen and “Model consensus” card) requests forecasts from [Open-Meteo](https://open-meteo.com/en/terms) (or the instance you configured) and, in the standard flavor, from [MET Norway](https://www.met.no/en/About-us/privacy). Only the coordinates of the location you’re looking at, rounded to about 10 meters, are sent. These requests are only made for the models you selected, when the Compare screen or the card is displayed. They are also made in the background for your first location if you enabled divergence alerts, or if you use the “Model consensus” widget. If you don’t want them, hide the “Model consensus” card in Settings > Main screen, disable these alerts, remove this widget and don’t open the Compare screen.

To find out which models are the most accurate, forecasts of the places where you compared models are saved on your device for up to 30 days, with coordinates rounded to about 10 kilometers. They never leave it. A few hours later, including in the background, the weather of the last hours is requested from Open-Meteo for the same place.

The Radar tab of the Compare screen (which is not in the `freenet` flavor) downloads images of the area you’re looking at from [OpenStreetMap](https://osmfoundation.org/wiki/Privacy_Policy) and [RainViewer](https://www.rainviewer.com/privacy.html). Nothing is requested from them unless you open this tab.

Optional Tailscale sync (off by default) exchanges your saved cities, model selection, units, preferences and (enabled by default when sync is turned on; toggleable) your configured source API keys directly with peers you add over TCP port 47835 using PBKDF2-HMAC-SHA256 and AES-256-GCM encryption. Leave the passphrase blank to sync across your own tailnet with the built-in default key (API keys are restricted to Tailscale addresses unless you set a custom passphrase), or set a shared passphrase for use over local Wi-Fi. No third-party sync server is used.

Skysplit can optionally share your location and weather data with other apps. Please review their privacy policy before you decide to grant them permission.

This privacy policy may be updated any time, for example to clarify a use case or in case a feature gets added. In that case, it will be mentioned in the changelog. You can always access the latest version of the privacy policy from Settings > Info icon > Privacy policy.

Skysplit is a fork of [Breezy Weather](https://github.com/breezy-weather/breezy-weather), and is neither affiliated with nor endorsed by its developers.
