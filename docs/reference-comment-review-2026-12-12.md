# Reference comment review — 12 December 2026

`membran-boya.groovy` gained one line in its header `KAYNAKLAR` comment block
(commit `a3c5fe68`): a citation of Grillini et al., *Histopathology* 2026
(doi:10.1111/his.70326), a QuPath whole-slide FRα scoring study in
tubo-ovarian high-grade serous carcinoma.

Before changing the recorded source fingerprint, the `main` script was restored
through the unchanged localization checker and its SHA-256 was verified against
the existing contract (`eac1f830…`). The full script diff was then read: it is
that single comment line. No command, parameter, state key, option identifier,
output column or callback changed. The new fingerprint, the previous digest and
the commit are recorded in the script's `baseline_reviews` entry. The checker and
its restoration rules were not changed.
