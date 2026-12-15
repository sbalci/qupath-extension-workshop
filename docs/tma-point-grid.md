# TMA wizard: point grids and donor maps

Use this procedure when the slide needs manually placed points rather than QuPath's automatic TMA dearrayer.

1. Take the expected row and column labels and label order from the physical block map, not from the number of pieces visible on the slide. In **Grid**, enter those labels (for example `A-B` and `1-3`) and select **From points**. A range uses exactly two endpoints (`01-03`); for nonconsecutive positions, enter space-separated labels (`01 03 05`), not `01-03-05`. In a shell, quote the whole argument if it contains spaces (for example, `-a "sutun=01 03 05"`).
2. With the Points tool, mark each visible core's center. In a **separate point annotation named `TMA missing`**, mark the expected centers of missing cores, including empty cells at the edge. Use one point per expected position. The name is the same in Turkish and English. Do not leave unrelated point annotations on the working image: the wizard reads all point annotations.
3. Build the grid. If the number of rows or the number of points in any row does not match the requested layout, the wizard stops without replacing the grid. The wizard checks counts, not the block's orientation or the correctness of your marks. Compare names and missing flags against the physical map before importing case IDs. For a layout the row grouping cannot handle, use a separately verified grid rather than forcing a match.

Headless point mode now requires explicit labels:
`-a adim=izgara -a yontem=nokta -a cap=0.08 -a satir=A-B -a sutun=1-3 -a sira=satir`.
The same missing annotation is required. Correcting the grid does not repair previously imported IDs or exports. If an older point grid may have shifted, preserve it for comparison, verify it against the source map, and regenerate affected exports only after the mapping is checked.

Use each parameter once. Option values such as `sira=SATIR` and `izgara=KORU` now have the same effect as their lowercase forms. Row and column labels, paths and donor identifiers keep their case. For a previously released rc13 installation, use lowercase options and check the physical map before importing identifiers.

## Synthetic review case

Use a 1 µm/px image and 0.08 mm cores. Row A: centers at (100,100) and (300,100); row B: (100,300), (200,300), (300,300). Without the missing marker, grid creation must fail. With a `TMA missing` point at (200,100), verify A-2 is missing and A-3 is centered at (300,100). A fixture map with distinct fictional IDs for A-2 and A-3 must leave the tissue at x=300 attached to A-3's ID.

For the label regression, place three cores in row A at x=100, 200 and 300. With `01-03-05`, verify the wizard refuses to create or replace the grid. With `01 03 05`, import a CSV mapping `A-01`, `A-03` and `A-05` to distinct fictional IDs and verify that the rightmost core receives the ID for `A-05`.
