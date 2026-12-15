# Workshop script review · 15 December 2026

The two packaged helpers at c195f20 retain the translated interface while incorporating checks from the workshop scripts. The previous source digests were reproduced by removing only the approved UI wrappers before reviewing each change. The old and new SHA-256 values are recorded under `source_contracts` in `src/main/resources/i18n/script-core.json`.

## Annotation QC

The report checks boundary complexity and partial overlaps between different classes. An absolute count above 5,000 vertices works without calibration. The density check requires more than 500 vertices, calibrated perimeter above 50 µm and density above 500 vertices/mm. Both pixel axes are used. Different Z or time planes, nested areas and unclassified pairs do not produce a class conflict. A cross-class pair also counts as a partial overlap, so the total counts findings and can exceed the number of annotations. Reports leave the annotation hierarchy unchanged.

## Metadata summary

Scanner, numeric magnification and ICC profile combinations are counted in the summary. Unknown values remain visible. They cannot alone establish heterogeneity. Magnification prefers the recorded apparent magnification, then objective, then estimated value. Equivalent numeric representations are grouped. Profile comparison uses the complete digest even when a short prefix is displayed. The exported metadata schema and source values remain unchanged.

## Multi-observer annotation agreement

The spatial analysis menu now includes the workshop's agreement helper. It combines each observer's regions before computing pairwise Dice and IoU and the intersection across observers. Results stay on the selected image plane. Mixed planes or invalid geometry stop calculation. Use `rapor=evet` for a read-only headless report. Without that option, a repeat requires an explicit choice. `mevcut=ekle` adds another copy and `mevcut=degistir` replaces only tagged results on the current plane. A matching name cannot authorize deletion.

## Classifier exercise

Use two columns, `truth` and `predicted`, with one reference/prediction pair per row. For a three-class reference with 90, 5 and 5 records and only the majority class predicted, the expected accuracy is 0.90, balanced accuracy 1/3, macro-F1 6/19 and MCC 0. This comparison assumes labels are paired already. Instance matching must be assessed separately. The warning cutoffs are workshop heuristics.

`ClassifierMetricsTest` compares the Groovy and Java calculations with independent synthetic examples generated with scikit-learn 1.7.2. Regenerate the reference check with `python tools/build-classifier-metrics-oracle.py --check`. Run `python tools/build-script-strings.py --check` and a clean Gradle build to verify both languages and the helper tests.
