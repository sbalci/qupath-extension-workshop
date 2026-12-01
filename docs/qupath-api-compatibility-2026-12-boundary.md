# QuPath image-region boundary compatibility — December 2026

This branch addresses the stricter image-region validation introduced on the QuPath development branch for 0.8 while preserving the extension's QuPath 0.6/0.7 API floor.

## Scope

The affected workshop reads are quantitative or calibration-sensitive:

- `er-pr-hscore.groovy`
- `nukleer-boya.groovy`
- `sitoplazmik-boya.groovy`
- `tumor-ici-ki67.groovy`
- `yardimci-entegre-od.groovy`

The November tile-export fixes already constrain tile origins and dimensions, so this change does not duplicate that exporter logic.

## Compatibility rule

Before calling `ImageServer.readRegion()`, each changed path checks the ROI's original floating-point bounds and z/t plane against the server dimensions. The check deliberately happens before `ImageRegion.createInstance(roi)`, because QuPath 0.6/0.7 convert a slightly negative fractional origin such as `-0.25` to integer `0`.

Out-of-bounds quantitative regions are **rejected, not clipped**. Silent clipping would change the sampled pixels while leaving the user's ROI, area denominator, and interpretation unchanged.

The implementation uses only APIs present in QuPath 0.6/0.7 (`ROI`, `ImageRegion`, `RegionRequest`, `ImageServer`) and does not call the new 0.8 `ServerTools.checkRegionWithinBounds*` helpers. This also avoids depending on the current development-branch `checkRegionWithinBounds` implementation while it is still unreleased.

## Validation

`ImageRegionBoundarySafetyTest` checks:

1. the fractional-negative-origin case that integer conversion can hide;
2. raw x/y/max bounds and z/t checks in all four stain-vector readers;
3. replacement of ROI-overload `RegionRequest` creation with a validated `ImageRegion`;
4. reject-not-clip behavior for integrated OD.

Runtime acceptance should still be performed on QuPath 0.6.0 and 0.7.0, plus an isolated 0.8 development build, before changing the supported-version declaration.
