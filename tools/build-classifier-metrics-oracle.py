"""Build the scikit-learn oracle for ClassifierMetricsTest.

WorkshopClassifierMetrics (Java) and the classifierMetrics closure in
yardimci-siniflandirici-olcutleri.groovy must both reproduce these numbers.
The oracle is an independent implementation, so a shared mistake in the two
copies does not pass unnoticed.

    uv run --with scikit-learn==1.7.2 python tools/build-classifier-metrics-oracle.py
    uv run --with scikit-learn==1.7.2 python tools/build-classifier-metrics-oracle.py --check

How the four numbers are taken from scikit-learn:
  accuracy           accuracy_score
  balanced_accuracy  balanced_accuracy_score (mean recall over the classes in y_true)
  macro_f1           f1_score(labels=<classes in y_true>, average='macro', zero_division=0)
                     The label list is explicit: by default scikit-learn also averages over
                     classes that occur only in the predictions, which this tool does not.
  mcc                matthews_corrcoef (multiclass form, Gorodkin 2004)

The cases are random but seeded, and include skewed cohorts, all-one-class
predictions, classes that occur only in the predictions and single-class truth.
"""
import argparse
import json
import random
import warnings
from pathlib import Path

import sklearn
from sklearn.metrics import accuracy_score, balanced_accuracy_score, f1_score, matthews_corrcoef

ROOT = Path(__file__).resolve().parent.parent
TARGET = ROOT / 'src/test/resources/classifier-metrics-oracle.json'
SEED = 20261212
CASES = 60


def draw_case(rng, index):
    classes = rng.randint(1, 6)
    size = rng.randint(1, 250)
    labels = ['C%d' % i for i in range(classes)]
    skew = rng.random() * 3.0
    weights = [(1.0 / (i + 1)) ** skew for i in range(classes)]
    error_rate = rng.random()
    extra = index % 4 == 0          # some predictions use a class the truth never has
    constant = index % 10 == 3      # every prediction is the same class
    truth, predicted = [], []
    for _ in range(size):
        t = rng.choices(labels, weights)[0]
        if constant:
            p = labels[0]
        elif rng.random() < error_rate:
            p = 'ZZ' if extra and rng.random() < 0.2 else rng.choices(labels, weights)[0]
        else:
            p = t
        truth.append(t)
        predicted.append(p)
    return truth, predicted


def score(truth, predicted):
    with warnings.catch_warnings():
        # balanced_accuracy_score warns when y_pred holds classes that y_true lacks; that case is wanted here.
        warnings.simplefilter('ignore')
        return {
            'truth': truth,
            'predicted': predicted,
            'accuracy': float(accuracy_score(truth, predicted)),
            'balanced_accuracy': float(balanced_accuracy_score(truth, predicted)),
            'macro_f1': float(f1_score(truth, predicted, labels=sorted(set(truth)), average='macro', zero_division=0)),
            'mcc': float(matthews_corrcoef(truth, predicted)),
        }


def build():
    rng = random.Random(SEED)
    fixed = [
        (['IDC'] * 90 + ['ILC'] * 5 + ['Other'] * 5, ['IDC'] * 100),
        (list('AAAABBBB'), list('AAABABBB')),
        (['A'] * 96 + ['B'] * 4, ['A'] * 96 + ['B'] * 4),
        (['A', 'A', 'B', 'B'], ['A', 'C', 'B', 'B']),
        (['A', 'A', 'A'], ['A', 'B', 'A']),
    ]
    cases = [score(t, p) for t, p in fixed]
    cases += [score(*draw_case(rng, index)) for index in range(CASES)]
    return {
        'generator': 'tools/build-classifier-metrics-oracle.py',
        'scikit_learn': sklearn.__version__,
        'seed': SEED,
        'cases': cases,
    }


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--check', action='store_true', help='fail if the committed oracle differs')
    arguments = parser.parse_args()
    text = json.dumps(build(), indent=1, ensure_ascii=False) + '\n'
    if arguments.check:
        current = TARGET.read_text(encoding='utf-8').replace('\r\n', '\n')
        if current != text:
            raise SystemExit('Stale oracle: ' + str(TARGET))
        print('Oracle is current (scikit-learn ' + sklearn.__version__ + ').')
    else:
        TARGET.parent.mkdir(parents=True, exist_ok=True)
        TARGET.write_bytes(text.encode('utf-8'))
        print('Wrote ' + str(TARGET) + ' with scikit-learn ' + sklearn.__version__ + '.')
