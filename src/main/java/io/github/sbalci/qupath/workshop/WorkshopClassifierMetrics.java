package io.github.sbalci.qupath.workshop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Sınıf dağılımı dengesiz veri kümelerinde sınıflandırıcı başarım ölçütleri; JavaFX veya QuPath oturumu gerektirmez.
 *
 * <p>Ham doğruluğun yanına iki taban çizgisi koyar: çoğunluk (her kayda en sık gerçek sınıfı vermek) ve
 * rastgele (1/K). Dengeli doğruluk ve makro-F1, gerçek etiketlerde bulunan K sınıf üzerinden ortalanır;
 * yalnızca tahminlerde görülen bir sınıf ortalamaya girmez, ama ona düşen her kayıt hata sayılır.
 * Çok sınıflı MCC, Gorodkin (2004) tanımıdır.
 *
 * <p>Aynı hesap {@code yardimci-siniflandirici-olcutleri.groovy} içinde de vardır; betik eklenti olmadan da
 * çalışabilsin diye. İkisini {@code ClassifierMetricsTest} alan alan eşitler: birini değiştiren diğerini de değiştirir.
 */
public final class WorkshopClassifierMetrics {

    /** Tek sınıfa çökme taraması: en çok tahmin edilen sınıfın payı en az bu kadar olmalı. Sezgisel eşik. */
    public static final double COLLAPSE_SHARE = 0.95d;

    /** Dengeli doğruluk 1/K'yi en çok bu kadar aşıyorsa "şans düzeyi" sayılır. Sezgisel eşik. */
    public static final double CHANCE_MARGIN = 0.02d;

    /** Bir sınıfın satırı. Sınıf gerçek etiketlerde yoksa duyarlılık, tahminlerde yoksa kesinlik NaN'dır. */
    public record ClassStat(String name, long truthCount, long predictedCount, long truePositives,
                            double recall, double precision, double f1) {}

    /**
     * Özet. {@code numClasses} gerçek etiketlerdeki sınıf sayısıdır (K). {@code nearChance}: K &gt; 1 ve dengeli
     * doğruluk 1/K'nin en çok {@link #CHANCE_MARGIN} üstünde. {@code collapsedToSingleClass}: buna ek olarak
     * tahminlerin en az {@link #COLLAPSE_SHARE} kadarı tek sınıfta.
     */
    public record Summary(int total, int numClasses, double accuracy, double majorityBaseline, String majorityClass,
                          double balancedAccuracy, double randomBaseline, double macroF1, double mcc,
                          String dominantPredictedClass, double dominantPredictedShare,
                          boolean collapsedToSingleClass, boolean nearChance,
                          List<ClassStat> perClass, List<String> predictedOnlyClasses) {}

    private WorkshopClassifierMetrics() {}

    /** Eşit uzunlukta, boş olmayan ve null içermeyen iki etiket listesini değerlendirir. */
    public static Summary evaluate(List<String> truth, List<String> predicted) {
        if (truth == null || predicted == null || truth.isEmpty() || truth.size() != predicted.size())
            throw new IllegalArgumentException("truth and predicted must be non-empty lists of equal length");
        int n = truth.size();
        TreeSet<String> truthClasses = new TreeSet<>();
        TreeSet<String> allClasses = new TreeSet<>();
        for (int i = 0; i < n; i++) {
            String t = truth.get(i);
            String p = predicted.get(i);
            if (t == null || p == null)
                throw new IllegalArgumentException("labels must not be null (row " + (i + 1) + ")");
            truthClasses.add(t);
            allClasses.add(t);
            allClasses.add(p);
        }
        String[] names = allClasses.toArray(new String[0]);
        int m = names.length;
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < m; i++) index.put(names[i], i);
        long[] truthCount = new long[m];
        long[] predictedCount = new long[m];
        long[] truePositives = new long[m];
        for (int i = 0; i < n; i++) {
            int a = index.get(truth.get(i));
            int b = index.get(predicted.get(i));
            truthCount[a]++;
            predictedCount[b]++;
            if (a == b) truePositives[a]++;
        }

        long correct = 0L;
        long sumTT = 0L;
        long sumPP = 0L;
        long sumTP = 0L;
        long maxTruth = -1L;
        long maxPredicted = -1L;
        String majorityClass = null;
        String dominantClass = null;
        double recallSum = 0d;
        double f1Sum = 0d;
        List<ClassStat> perClass = new ArrayList<>(m);
        List<String> predictedOnly = new ArrayList<>();
        for (int i = 0; i < m; i++) {
            long t = truthCount[i];
            long p = predictedCount[i];
            long tp = truePositives[i];
            correct += tp;
            sumTT += t * t;
            sumPP += p * p;
            sumTP += t * p;
            if (t > maxTruth) { maxTruth = t; majorityClass = names[i]; }
            if (p > maxPredicted) { maxPredicted = p; dominantClass = names[i]; }
            double recall = t > 0L ? ((double) tp) / ((double) t) : Double.NaN;
            double precision = p > 0L ? ((double) tp) / ((double) p) : Double.NaN;
            // 2·TP / (2·TP + FP + FN); the denominator equals t + p and is positive for every listed class.
            double f1 = (2.0d * tp) / ((double) (t + p));
            if (t > 0L) { recallSum += recall; f1Sum += f1; } else predictedOnly.add(names[i]);
            perClass.add(new ClassStat(names[i], t, p, tp, recall, precision, f1));
        }

        int k = truthClasses.size();
        double total = (double) n;
        double accuracy = ((double) correct) / total;
        double majorityBaseline = ((double) maxTruth) / total;
        double balancedAccuracy = recallSum / ((double) k);
        double randomBaseline = 1.0d / ((double) k);
        double macroF1 = f1Sum / ((double) k);
        // Gorodkin (2004): (c·n − Σ t·p) / sqrt((n² − Σ p²)(n² − Σ t²)); zero when either variance is zero.
        long nn = ((long) n) * ((long) n);
        long covariance = correct * ((long) n) - sumTP;
        long varPredicted = nn - sumPP;
        long varTruth = nn - sumTT;
        double mcc = (varPredicted > 0L && varTruth > 0L)
                ? ((double) covariance) / (Math.sqrt((double) varPredicted) * Math.sqrt((double) varTruth)) : 0d;
        double dominantShare = ((double) maxPredicted) / total;
        boolean nearChance = k > 1 && (balancedAccuracy - randomBaseline) <= CHANCE_MARGIN;
        boolean collapsed = nearChance && dominantShare >= COLLAPSE_SHARE;
        return new Summary(n, k, accuracy, majorityBaseline, majorityClass, balancedAccuracy, randomBaseline,
                macroF1, mcc, dominantClass, dominantShare, collapsed, nearChance,
                List.copyOf(perClass), List.copyOf(predictedOnly));
    }
}
