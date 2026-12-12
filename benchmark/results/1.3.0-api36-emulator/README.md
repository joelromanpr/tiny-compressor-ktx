# Tiny Compressor KTX 1.3.0 measurements

[Compression results](summary.md) · [Raw samples](results.json) · [Instrumentation output](instrumentation.txt) · [Dependency footprint](dependency-footprint.json) · [Source hashes](source-hashes.json)

On December 12, 2026, the [v1.3.0 release commit](https://github.com/joelromanpr/tiny-compressor-ktx/commit/fa61cbc4ebe02d2c4b9122e7f04b61b689eb8ca5) ran on a Google `sdk_gphone64_arm64` emulator with Android API 36. Each of the 18 cases had two warmups and five timed runs.

All six capped cases fit within 100,000 bytes. The largest was the rotated JPEG at 92,122 bytes. Across all 18 cases, input hashes, output byte counts, dimensions and MIME types matched the [1.2.0 baseline](../1.2.0-api36-emulator/results.json). Matching size and dimensions alone cannot establish pixel equality.

The library cases exercise single-image compression with EXIF copying disabled. They cover the default size search. Batch concurrency, minimum quality and EXIF handling are covered separately by the tests. Host load, caches and thermal conditions can affect emulator timings. Use the [methodology](../../README.md) and [image sources](../../SOURCES.md) to reproduce the run.

## Dependency footprint

| Measurement | Bytes |
| --- | ---: |
| Minimal baseline APK | 2,036,413 |
| Same app with Tiny Compressor | 3,271,957 |
| Unshrunk APK increase including transitive dependencies | 1,235,544 |
| Library AAR excluding transitive dependencies | 99,103 |

Both release builds used the same Activity, application ID and SDK settings with shrinking disabled. Only one declared the library dependency. The AAR contains no native libraries. Existing shared dependencies and shrinking will affect the cost in an app. The APK increase does not predict installed size or Play download size.
