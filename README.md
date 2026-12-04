# Spot Measure

Spot Measure uses the rear camera and AR tracking to measure the straight-line distance between two points. Aim the centre crosshair at a point and tap **Mark A**, then aim at the other point and tap **Mark B**. You can move or rotate the phone between marks. The app keeps the five most recent readings and removes the oldest when you add another. **Photo** captures the camera image with its measurements for saving or sharing. **Clear** resets the scene in one tap.

## Packages

| Platform | File | Installation |
| --- | --- | --- |
| Android | [Spot-Measure.apk](packages/Spot-Measure.apk) | Signed prototype APK for an ARCore-compatible phone running Android 7.0 or later. Grant camera access and install or update Google Play Services for AR if prompted. |
| iPhone | [Spot-Measure-unsigned.ipa](packages/Spot-Measure-unsigned.ipa) | Unsigned arm64 device build for an ARKit-compatible iPhone with iOS 15 or later. It needs Apple signing and provisioning before it can be installed. |

The camera and measurements stay on the device. Photos are saved or shared when you choose those actions.

## Run the iPhone app from Xcode

1. Open `ios/SpotMeasure.xcodeproj` on a Mac with Xcode.
2. In the **SpotMeasure** target, open **Signing & Capabilities**. Enable automatic signing and select your Apple development team. Set a unique bundle identifier if Xcode asks for one.
3. Connect an ARKit-compatible iPhone, select it as the run destination, and press **Run**. Enable Developer Mode on the iPhone if prompted.

For TestFlight, archive from Xcode and distribute with an Apple Developer Program team through App Store Connect. The included unsigned IPA cannot be installed directly or uploaded to TestFlight.

## Build Android from source

Open `android/` in Android Studio, or use JDK 17 and Android SDK Platform 35 to run `./gradlew :app:assembleDebug` from that directory. The debug APK is written to `android/app/build/outputs/apk/debug/`. Android Studio uses a local debug key. The APK included under `packages/` uses the prototype's existing signing key.

## GitHub Actions

The [Build mobile packages](.github/workflows/packages.yml) workflow runs on macOS. It builds a fresh unsigned iPhone IPA with Xcode and uploads it alongside the included signed Android APK. Select **Actions → Build mobile packages → Run workflow** to run it manually. Open the completed run and download **Spot-Measure-mobile-packages** under Artifacts.

The included IPA was cross-compiled for iPhone and is unsigned. Camera tracking, saving, and sharing still need a physical iPhone test.
