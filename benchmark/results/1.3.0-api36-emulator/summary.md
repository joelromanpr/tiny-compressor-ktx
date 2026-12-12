Measured on Google sdk_gphone64_arm64, Android API 36.
Measured revision `fa61cbc4ebe02d2c4b9122e7f04b61b689eb8ca5`. Debug build, 2 warmups and 5 measured runs per row.

| Input | Engine | Output | Dimensions | Median ms | P90 ms | RGB PSNR dB¹ | Observed process PSS MiB² |
| --- | --- | ---: | --- | ---: | ---: | ---: | ---: |
| earth-photo | platform-fixed | 188,643 B | 1280 × 1280 | 63.59 | 65.82 | 36.79 | 66.2 |
| earth-photo | library-fixed | 188,643 B | 1280 × 1280 | 76.97 | 90.71 | 36.79 | 45.8 |
| earth-photo | library-100kb | 91,932 B | 1280 × 1280 | 94.39 | 136.02 | 32.47 | 47.2 |
| earth-webp | platform-fixed | 142,210 B | 1280 × 1280 | 146.02 | 193.24 | 37.46 | 49.8 |
| earth-webp | library-fixed | 142,210 B | 1280 × 1280 | 142.38 | 184.50 | 37.46 | 50.0 |
| earth-webp | library-100kb | 89,564 B | 1280 × 1280 | 363.63 | 390.22 | 34.48 | 53.8 |
| screenshot | platform-fixed | 23,906 B | 720 × 1280 | 55.06 | 64.64 | identical | 42.3 |
| screenshot | library-fixed | 23,906 B | 720 × 1280 | 56.53 | 61.23 | identical | 42.3 |
| screenshot | library-100kb | 23,906 B | 720 × 1280 | 56.27 | 99.54 | identical | 42.3 |
| transparent | platform-fixed | 74,608 B | 1280 × 853 | 58.46 | 71.40 | identical | 43.0 |
| transparent | library-fixed | 74,608 B | 1280 × 853 | 71.06 | 78.53 | identical | 43.1 |
| transparent | library-100kb | 74,608 B | 1280 × 853 | 60.86 | 64.16 | identical | 43.0 |
| panorama | platform-fixed | 14,971 B | 1280 × 128 | 4.33 | 4.53 | 34.78 | 39.7 |
| panorama | library-fixed | 14,971 B | 1280 × 128 | 5.04 | 5.21 | 34.78 | 39.7 |
| panorama | library-100kb | 14,971 B | 1280 × 128 | 4.91 | 5.38 | 34.78 | 39.7 |
| rotated-photo | platform-fixed | 188,808 B | 1280 × 1280 | 63.09 | 65.26 | 36.80 | 45.9 |
| rotated-photo | library-fixed | 188,808 B | 1280 × 1280 | 62.74 | 70.98 | 36.80 | 45.7 |
| rotated-photo | library-100kb | 92,122 B | 1280 × 1280 | 88.29 | 91.91 | 32.46 | 53.1 |

¹ Compared at each output's dimensions after compositing transparency over white. This does not measure detail lost by downscaling. See the [methodology](../../README.md) before comparing rows.

² Maximum observed whole-process PSS in a separate run, sampled about every 25 ms. This is neither per-operation allocation nor guaranteed peak memory.
