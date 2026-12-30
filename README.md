# GameOverlay Manager

Android utility for inspecting and managing per-game GameManager interventions through Shizuku.

## Features

- Detect installed applications and inspect their GameManager records.
- Apply Performance, Standard, or Battery game modes to a selected package.
- Configure supported render downscale values from 30% to 90%.
- Set an optional FPS target where the ROM and game support it.
- Reset a package to its native/default GameManager configuration.
- Save and reapply configurations.
- View command output and verification status in the built-in console.

## Native scale and reset

100% is treated as **Reset to native**, not as an active downscale value. Applying 100% clears the package override and restores the default configuration. Values from 30% to 90% apply downscaling.

## Requirements

- Android 12 (API 31) or newer.
- Shizuku installed, running, and permission granted.
- GameManager support may vary by Android version and device manufacturer.

## Build

The GitHub Actions workflow builds Debug and Release APKs. The Release APK produced by CI is signed with the repository's configured debug signing key; it is installable for testing but is not a Play Store production signing build.
