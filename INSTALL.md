# Installing Skysplit

## Which APK should I download?

Download the matching APK from [Skysplit Releases](https://github.com/Bruno-Alumn/Skysplit/releases/latest):

| File | Device type |
|:--|:--|
| `skysplit-arm64-v8a-v<version>.apk` | Most modern Android phones and tablets (64-bit ARM) |
| `skysplit-armeabi-v7a-v<version>.apk` | Older 32-bit ARM Android devices |
| `skysplit-x86_64-v<version>.apk` | 64-bit Intel/AMD Android devices and emulators |
| `skysplit-x86-v<version>.apk` | 32-bit Intel/AMD Android devices |
| `skysplit-universal-v<version>.apk` | Any supported Android 7.0+ device (larger file) |

## Package and side-by-side install

Skysplit uses application ID `io.github.brunoalumn.skysplit`, so it can be installed alongside Breezy Weather without conflict.

## Automatic updates

In the standard flavor, Skysplit checks [Bruno-Alumn/Skysplit Releases](https://github.com/Bruno-Alumn/Skysplit/releases) in the background (configurable in **Settings › Notifications**) or on demand in **Settings › About**. When a newer version is available, tapping **Update** downloads the matching ABI APK and opens Android's package installer.

## Verifying the APK signature

Official releases are signed with APK signature schemes v2 and v3 using this SHA-256 certificate digest:

```text
6020a5b7c31133565ee08b5bf246d9c9b6aad217dbe576a6054170c482ba9c25
```

You can verify a downloaded APK with Android's `apksigner`:

```sh
apksigner verify --print-certs skysplit-arm64-v8a-v1.1.0.apk
```
