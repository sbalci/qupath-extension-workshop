# Workshop script review · 19 December 2026

The five Groovy changes in `9264cc3` predate the Breast Pathology menu. For each file, removing the approved UI wrappers from `a76dcef` reproduced the previous source digest. The new digests and their predecessors are recorded in `script-core.json` under `source_contracts`. The other 100 contracts are unchanged.

| Script | Changes reviewed in `9264cc3` |
|---|---|
| `membran-boya.groovy` | Reads pixel area in px² when the µm² measurement is absent. Uses the calibration flag to label the output and decide whether to calculate physical ROI area. |
| `yardimci-stromal-til.groovy` | Uses watershed detection without DAB positivity thresholds. An annotation without nuclear area measurements contributes all its detections to the candidate count. The warning appears only if no annotation has area measurements, so a mixed set can include unfiltered counts without that warning. |
| `yardimci-python-ortam-yoneticisi.groovy` | Selects Python 3.12 for both TIAToolbox environments and NuClick and updates the setup comment. |
| `yardimci-tiatoolbox-bolge-sihirbaz.groovy` | Updates the comment describing selected-annotation support in the external extension. |
| `yardimci-tiatoolbox-maske.groovy` | Extends the version range in the mask background comment. |

Run `python tools/build-script-strings.py --check` to verify the restored sources and both language bundles. These digests check source identity. They do not establish analytical performance.
