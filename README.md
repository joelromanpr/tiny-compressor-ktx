# Tiny Compressor KTX

Prepare Android images for upload with Kotlin coroutines. Set a file-size limit, omit source EXIF, and get the output file with its actual dimensions, format, and size. Supports **Android 9+ (API 28)**, JPEG, PNG, and WebP.

[![Maven Central](https://img.shields.io/maven-central/v/io.github.joelromanpr/tiny-compressor-ktx.svg?label=Maven%20Central)](https://central.sonatype.com/artifact/io.github.joelromanpr/tiny-compressor-ktx)
[![Build](https://github.com/joelromanpr/tiny-compressor-ktx/actions/workflows/build_test_publish.yml/badge.svg?branch=main)](https://github.com/joelromanpr/tiny-compressor-ktx/actions/workflows/build_test_publish.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Sponsor on GitHub](https://img.shields.io/badge/Sponsor-30363D?logo=githubsponsors&logoColor=EA4AAA)](https://github.com/sponsors/joelromanpr)

```kotlin
val result = ImageCompressor.compressWithResult(
    context,
    Source.Uri(pickedImage),
    Options.forUpload(maxBytes = 500_000),
)
// Pass result.file and result.mimeType to your upload client.
```

A successful call fits the complete output within 500,000 bytes. If the target cannot be met, it throws `IOException`.

<img src="docs/assets/demo.gif" alt="Demo compressing an image to a size target and comparing the result" width="320" />

Recorded from the real demo on an emulator. Sample photograph: NASA/Apollo 17 crew ([source and usage](benchmark/SOURCES.md)). Times shown belong to that emulator.

## Install

Add `google()` and `mavenCentral()` to your repositories and include the library in your app module.

```kotlin
// app/build.gradle.kts
dependencies {
    implementation("io.github.joelromanpr:tiny-compressor-ktx:1.3.0")
}
```

[Release notes](https://github.com/joelromanpr/tiny-compressor-ktx/releases/tag/v1.3.0) · [Try the demo APK](https://github.com/joelromanpr/tiny-compressor-ktx/releases/download/v1.3.0/tiny-compressor-demo.apk) · [Publication checks](artifacts/releases/1.3.0/verification.json)

## Prepare an image

Call suspending APIs from a coroutine. Inputs can be `Source.File`, `Source.Uri`, or `Source.Bytes`.

```kotlin
import android.content.Context
import android.net.Uri
import com.joelromanpr.tinycompressor.CompressionResult
import com.joelromanpr.tinycompressor.ImageCompressor
import com.joelromanpr.tinycompressor.Options
import com.joelromanpr.tinycompressor.Source

suspend fun prepareUpload(context: Context, image: Uri): CompressionResult =
    ImageCompressor.compressWithResult(
        context,
        Source.Uri(image),
        Options.forUpload(maxBytes = 500_000),
    )
```

`CompressionResult` reports `file`, `outputBytes`, `width`, `height`, `format`, `mimeType`, and `appliedQuality`. `inputBytes` can be null when a URI provider does not report its size. `savingsPercent` is null for unknown or empty inputs and can be negative when output grows. `appliedQuality` is null for PNG, which ignores encoder quality.

Output goes to app cache by default. Upload it, move it to durable storage, or delete it when finished. Use `options.copy(destination = Destination.File(file))` to write to an app-owned file. Existing destinations are replaced only after successful encoding and validation.

For complete Photo Picker and WorkManager examples, see the [compiled upload recipes](docs/uploads.md). Network calls and WorkManager stay in your app; the core has neither dependency. Keep URI access valid until compression finishes; for later work, persist an eligible grant or make an app-owned input copy.

## Choose an API

| Call | Returns |
| --- | --- |
| `compress(context, source, options)` | `File` |
| `compressWithResult(context, source, options)` | `CompressionResult` |
| `compressToByteArray(context, source, options)` | `ByteArray`; ignores `destination` |
| `compressAsFlow(context, source, options)` | `Flow<Progress>` with approximate stage/percent updates and a final `Step.Done` containing the file |
| `compressBatch(context, sources, options, concurrency)` | `List<BatchItemResult>` in input order |
| `compressBatchAsFlow(context, sources, options, concurrency)` | `Flow<BatchProgress>` in completion order |

Cancel work whose result is no longer needed. Coroutine cancellation propagates; let it pass through error handling.

## Set quality and size limits

`maxBytes` applies to the final encoded output, including any copied EXIF. It may require lower quality or smaller dimensions. Images keep their aspect ratio and are never enlarged.

Use the four-argument overload when you also need minimum acceptable dimensions or an encoder-quality floor:

```kotlin
import com.joelromanpr.tinycompressor.CompressionConstraints

val result = ImageCompressor.compressWithResult(
    context,
    Source.Uri(pickedImage),
    options = Options.forUpload(maxBytes = 300_000),
    constraints = CompressionConstraints(
        minQuality = 65,
        minWidth = 640,
        minHeight = 480,
    ),
)
```

These floors apply to the oriented output. The compressor never enlarges a small input to meet a floor. Quality values are encoder settings. PNG ignores quality. With constraints, the compressor searches the requested quality range before reducing dimensions. Calls without constraints keep their existing targeting strategy. See [size-target behavior and limits](docs/size-targets.md).

## Compress several images

Batch compression uses a fixed number of workers, with `concurrency = 1` by default. Each item yields a success or a recoverable failure. One failed image does not stop the others.

In this gallery example, each photo gets its own 500,000-byte budget. A thumbnail smaller than 480 pixels on either side returns a failure at its input index. Omit `constraints` to compress without minimum quality or dimensions.

```kotlin
import com.joelromanpr.tinycompressor.BatchItemResult
import com.joelromanpr.tinycompressor.CompressionConstraints

val items = ImageCompressor.compressBatch(
    context,
    sources = pickedImages.map { Source.Uri(it) },
    options = Options.forUpload(maxBytes = 500_000),
    constraints = CompressionConstraints(minWidth = 480, minHeight = 480, minQuality = 65),
    concurrency = 2,
)
for (item in items) {
    when (item) {
        is BatchItemResult.Success -> println(item.result.file)
        is BatchItemResult.Failure -> println("Image ${item.index}: ${item.error.message}")
    }
}
```

The returned list follows input order. For results as they finish, pass the same arguments to `compressBatchAsFlow`. Each `BatchProgress` contains `completed`, `total`, and the `item` with its zero-based input index. Counts include failures. An empty batch emits no events.

Keep sources valid and unchanged until work finishes. A single `Destination.File` is rejected for multiple inputs. Cancellation and fatal errors abort the batch rather than becoming item failures. Generated cache files not delivered to the caller are cleaned up; files already emitted by the flow remain the caller's responsibility. The suspending list call cleans generated outputs if it cannot return the complete list. Explicit caller-owned destination files are never deleted on cancellation.

## Defaults, metadata, and formats

| Setting | `Options()` | `Options.forUpload(maxBytes)` |
| --- | --- | --- |
| Maximum width/height | 1280 × 1280 | 1600 × 1600 |
| Quality | 80 | 82 |
| Byte limit | None | Required argument |
| Copy source EXIF | `true` | `false` |

Both use JPEG as the requested format, sRGB, and `Destination.Cache("default")`. Use `copy(...)` to adjust an upload preset. `ColorSpace.DISPLAY_P3` is also available.

The legacy `Options()` default retains selected JPEG EXIF, including camera details and GPS when present. It does not copy every metadata field. Use the upload preset or `keepExif = false` when those details are unnecessary. Decoding applies orientation to the pixels; copied JPEG orientation is normalized.

The decoder identifies input content rather than trusting a filename:

- PNG input stays PNG when JPEG or PNG is requested. Request WebP to convert it.
- PNG and WebP support transparency; JPEG does not. For other transparent inputs, explicitly choose PNG or WebP.
- [WebP at quality 100](https://developer.android.com/reference/android/graphics/Bitmap.CompressFormat#WEBP) is lossy on API 28 and lossless on API 29+. A byte limit can select a lower quality and switch to lossy encoding.

Cache extensions match the resolved format. For `Destination.File`, use a matching image extension or no extension. A known mismatched extension is rejected before writing. Read `result.mimeType` when preparing an HTTP request rather than assuming the requested format was used.

## Measurements and demo

[1.3.0 results](benchmark/results/1.3.0-api36-emulator/summary.md) · [Raw samples](benchmark/results/1.3.0-api36-emulator/results.json) · [Dependency footprint](benchmark/results/1.3.0-api36-emulator/dependency-footprint.json) · [Methodology](benchmark/README.md)

All six images in the size-limited run fit within 100,000 bytes. The rotated JPEG was the largest at 92,122 bytes. See the [run details](benchmark/results/1.3.0-api36-emulator/README.md) for the device, options and source revision.

These single-image runs used an API 36 emulator. Timings can vary on physical devices. PSNR compares images at the output dimensions and excludes detail lost by downscaling. Sampled process memory includes the whole app and can miss short-lived peaks. The footprint comparison includes transitive dependencies with shrinking disabled.

Earlier measurements are available for [1.2.0](benchmark/results/1.2.0-api36-emulator/README.md) and [1.1.0](benchmark/results/1.1.0-api36-emulator/README.md).

Open the repository in Android Studio and run `demo` on Android 9 or newer, or install the [debug-signed demo APK](https://github.com/joelromanpr/tiny-compressor-ktx/releases/download/v1.3.0/tiny-compressor-demo.apk). The demo includes a sample image, format/size controls, before/after comparison, and cancellation.

## Contribute

```bash
./scripts/prepare_for_pr.sh
```

CI checks builds, formatting, JVM tests, and Android device tests on API 28, 30, and 36. See [CONTRIBUTING.md](CONTRIBUTING.md), the [roadmap](ROADMAP.md), and [CHANGELOG.md](CHANGELOG.md). Reports with a reproducible image, options, Android version, and actual output help us fix image-specific bugs.

## Sponsorship

Your support helps me test how Tiny Compressor handles rotated photos, transparent images, and strict upload limits across Android versions.

**[Sponsor monthly](https://github.com/sponsors/joelromanpr)** · [Give once](https://github.com/sponsors/joelromanpr?frequency=one-time)

## License

[MIT](LICENSE). The sample photograph has its own [source and usage terms](benchmark/SOURCES.md).
