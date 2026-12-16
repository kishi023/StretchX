# Response Lab synchronization

## Timestamp clocks

Gyroscope CSV `timestamp_ns` values are copied from `SensorEvent.timestamp`; Android defines these as monotonic elapsed-realtime nanoseconds since boot. `elapsed_ms` is only a CSV convenience value relative to the first recorded sensor sample.

Video timestamps come from the selected video track's MP4 presentation timestamps read through `MediaExtractor.sampleTime` in microseconds. They are stream-relative, not boot-time timestamps. The selected PTS is preserved in `CameraPoint.videoTimestampNs`; the aligned `CameraPoint.timestampNs` is derived only after synchronization is accepted.

Live Capture metadata now records both timebase descriptions and its elapsed-realtime capture anchor for provenance. The anchor is not treated as a frame marker: recorder and sensor startup are not assumed simultaneous. The former one-point `(capture start, video zero)` metadata pair was not a valid synchronization measurement and is no longer written.

## Automatic alignment

Response Lab decodes frames at actual track PTS values, estimates normalized visual motion, and correlates horizontal/vertical visual motion against gyroscope axes over the full feasible offset range. Offset convention is `gyro elapsed-realtime timestamp - video track PTS`. A motion offset is accepted only when motion is adequate, sensor/video timestamps are monotonic, sensor gaps are bounded, the best correlation is strong, its competing peak is sufficiently weaker, and measured uncertainty is at most 20 ms.

Uncertainty combines the width of the matching peak with video-frame interval, sensor-sample interval, and correlation grid resolution. The report includes peak correlation, competing peak, matched sample count, timestamp intervals/gaps, peak width, and rejection reason. Ambiguous and low-motion recordings have no accepted offset. Manual alignment remains available when the user supplies both an offset and its uncertainty; uncertainty above 20 ms remains invalid.

The video decoder and feature tracker may reject frames. Long or irregular frame intervals increase uncertainty or cause rejection. Automatic matching cannot resolve footage with insufficient shared motion, repeated/periodic gestures, incompatible sensor axes, or sensor/video drops; those sessions require a manually measured alignment or another recording.
