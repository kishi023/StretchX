# Gyro Recording Background Validation

## Automated checks

- [x] Unit test preserves the existing CSV header and column ordering.
- [x] Unit test confirms output timestamps are the supplied `SensorEvent.timestamp` values, increasing, with no generated rows.
- [x] Unit test recovers complete rows from an interrupted CSV and truncates an invalid tail.
- [ ] Service lifecycle and Android notification action on API 34–36 emulator/device.
- [ ] MediaProjection Live Capture regression on device (separate service remains declared and unchanged).

## RedMagic Nova / Android 16 manual checks (not run in this environment)

1. Start Gyro Lab recording and leave Activity open for 60 seconds.
2. Press Home; keep StretchX in background for 60 seconds.
3. Open another app for 60 seconds, return to StretchX, and confirm duration/sample count increased.
4. Turn screen off for 60 seconds, wake the device, and inspect duration, count, and sensor gap count.
5. Press Stop; wait for finalization and export the CSV.
6. Verify the existing header, strictly increasing `timestamp_ns`, and that every CSV row corresponds to a delivered sensor sample (no interpolated rows).
7. Confirm only one `GyroRecordingService` session/listener exists and that a second Start does not create/overwrite a session.
8. Force-stop/kill the process while recording; reopen the app and confirm the last flushed rows are labeled interrupted and remain exportable.
9. Start and stop Live Capture independently; confirm Gyro recording service state does not start or stop MediaProjection.
10. Repeat with notification permission denied and with RedMagic battery management enabled; record actual platform behavior.

Hardware-specific checks above require the RedMagic Nova and cannot be inferred from a successful Gradle build or local unit tests.
