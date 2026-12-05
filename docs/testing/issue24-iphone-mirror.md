# Issue #24: iPhone 17 Pro Max mirror black screen candidate

Target report: iPhone 17 Pro Max / iOS 27.2.1, Sony K-85XR51Z.
The reporter sees a connected mirror with a black TV screen on v1.2.18;
in-app AirPlay video works and v1.2.11 mirrors successfully.

## Changes

- Negotiate HEVC only when the selected decoder supports the advertised size
  and frame rate. Keep AVC available on receivers without suitable HEVC support.
- Read MediaCodec output on a separate worker, including after the sender stops
  sending updates to a static screen. Serialize dequeue and release so an old
  worker cannot touch a released/replacement decoder.
- Render decoded frames immediately, avoiding dependence on sender timestamp
  spacing for initial display. Keep the existing display buffer sizing unchanged.
- Report codec from the received bitstream instead of always labeling it AVC;
  feed received video bytes/frames to the existing information panel.

Upstream reference: <https://github.com/FDH2/UxPlay/issues/535> includes a report
where enabling HEVC resolves an iOS 27 mirror startup failure. This is evidence
for testing this path, not confirmation that #24 has the same cause.

## Automated checks

Run from `MiracastReceiver/` with JDK 21 and Android SDK 36:

```bat
gradlew.bat :app:testDebugUnitTest :app:assembleRelease :app:lintDebug -PuseUxPlay --offline
```

`MirrorOutputDrainTest` covers delayed first-frame output without another input
packet, stopping reads after release, and terminating on decoder failure.
These tests do not exercise a physical MediaCodec or verify the reporter's phone.

2026-12-05 candidate validation: built ARM32, ARM64 and universal release APKs
from HEAD `70f2b6f` plus only this mirror patch. All 155 unit tests passed.
The packages use the existing release certificate (SHA-256
`ea7f4568203d294bd37acac966d6d707f79147549d24c2244f58a6fbc27a6291`).
Full debug lint remains blocked by 118 existing errors in unchanged
`PlayerActivity.kt`, `AirPlayHlsPlayer.kt`, `custom_player_control.xml` and
`strings.xml`; no lint errors were reported in the changed mirror files.
The installed Android 37.0 platform also breaks this lint version's platform
parser, so the isolated build uses an Android 36-only SDK directory view.
No ADB device was available. The affected iPhone/TV result remains unverified.

## Required device verification

1. Install the signed universal candidate over the official v1.2.18, reopen the
   receiver, then start Control Center screen mirroring from the affected iPhone.
2. Leave the phone's home screen still for ten seconds; verify the first frame
   appears without scrolling. Then scroll and check picture and sound.
3. Check the actual codec and resolution in the information panel. Repeat in
   portrait and landscape, disconnect/reconnect three times, and after Cast+ use.
4. Verify in-app AirPlay video still plays. On an AVC-only receiver, verify that
   mirror negotiation remains AVC and the picture appears.
5. If black persists, collect the complete session log (including receiver start)
   rather than only a screenshot of the connected state:

```bat
adb logcat -c
adb logcat -v threadtime > issue24-iphone-mirror.log
```

Look for `UxPlay mirror capabilities`, `video_set_codec`, `UxPlay mirror bitstream`,
`Mirror input`, `Video codec started`, `First mirror frame decoded`, codec errors,
and EGL errors. A size callback alone is not proof that video frames were decoded.

The candidate requires device verification before calling this issue fixed.
It does not include the separate proposed high-resolution Surface buffer change.
