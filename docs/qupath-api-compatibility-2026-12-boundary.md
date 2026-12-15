# QuPath image-region boundary compatibility — December 2026

## Scope

Seven standalone stain-vector readers use the same validation before sampling a selected area.

- `er-pr-hscore.groovy`
- `membran-boya.groovy`
- `nukleer-boya.groovy`
- `sitoplazmik-boya.groovy`
- `tumor-ici-ki67.groovy`
- `yardimci-immun-yogunluk.groovy`
- `yardimci-mitoz-phh3.groovy`

The integrated OD reader, `yardimci-entegre-od.groovy`, validates the selected scope before inspecting detection geometries. It includes only detections on the same z slice and time point as the scope. The separate tile exporter already constrains tile origins and dimensions.

## Compatibility rule

Check finite coordinates, positive dimensions, original floating-point bounds and the z/t plane before calling `ImageRegion.createInstance(roi)`. QuPath 0.6 and 0.7 can convert a fractional origin such as −0.25 to integer zero. Reject an invalid selection before reading pixels. Clipping would change the sample while leaving the original area denominator in place.

A valid request can end exactly at the right or bottom edge. Preserve the original downsample and plane. The scripts use the QuPath 0.6 API and require no extension-specific helper when run as loose scripts. The Turkish fallback and English translation both explain that no pixels were read.

## Regression checks

Run the tests with `./gradlew test --tests '*ImageRegionBoundarySafetyTest'`. The shared test loader reads the working tree by default. Set `WORKSHOP_SCRIPT_JAR` to an absolute JAR path and use `--rerun-tasks` to exercise the packaged scripts.

The tests execute the production blocks that build requests and call a recording `ImageServer`. They exercise 14 invalid samples for each of the eight readers, including nonfinite values, fractional overruns, empty dimensions and invalid planes. They require zero reads for invalid samples and exactly one read on a valid lower-right edge at z=1, t=2. The OD test also checks that overlapping detections on different planes cannot trigger a read or contribute a class.

## Local compatibility check · 15 December 2026

The same packaged test blocks passed against QuPath core 0.6.0, 0.7.0 and the isolated 0.8.0-20261120.095356-11 snapshot. The snapshot used 0.7.0 host dependencies including its OpenSlide extension. Each run checked the loaded QuPath core JAR and parsed all eight complete Groovy scripts.

A separate read-only probe used the [workshop's public OSF teaching slide](https://doi.org/10.17605/OSF.IO/V7MJQ) `images/Ki-67.svs` through `OpenslideImageServer`. The probe passed actual read requests through a recording proxy to that server. For each script and core version it exercised two rectangles on the default plane, starting 64 pixels from the right and bottom edges.

| Requested width × height | Observed result |
| --- | --- |
| 64.25 × 64 | No server reads |
| 64 × 64 | One read per script. The stain readers returned 64 × 64 pixels and integrated OD returned 32 × 32 pixels at downsample 2. |

This check covered image reads. It did not exercise GUI interactions, clinical scoring or a full QuPath 0.8 application. Supported versions and release metadata are unchanged.
