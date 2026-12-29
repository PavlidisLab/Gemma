package ubic.gemma.core.loader.expression;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Plausibility checks on RNA-seq counts, run before new counts replace anything in the database.
 * <p>
 * The reference for a load is the number of uniquely mapped reads from the MultiQC report. It is not
 * {@link ubic.gemma.model.expression.bioAssay.BioAssay#getSequenceReadCount()}: that value is derived from the counts
 * when no read count is supplied, so it cannot expose counts that are too low.
 * <p>
 * Every method returns the list of problems found; an empty list means the data passed.
 */
public final class QuantificationGate {

    /**
     * Refuse a load when the median over samples of (count total / uniquely mapped reads) is below this.
     */
    public static final double MIN_MEDIAN_COUNTS_TO_UNIQUE_READS = 0.4;
    /**
     * Refuse a load when a sample's count total is below this fraction of the median count total.
     */
    public static final double MIN_LIBRARY_FRACTION_OF_MEDIAN = 0.05;
    /**
     * Refuse a replace when the median over samples of (new total / old total) is below this.
     */
    public static final double MIN_MEDIAN_NEW_TO_OLD_TOTAL = 0.5;
    /**
     * Refuse a replace when the median over samples of the correlation of log2(count + 1) with the existing counts is
     * below this.
     */
    public static final double MIN_MEDIAN_LOG_COUNT_CORRELATION = 0.9;

    private QuantificationGate() {
    }

    /**
     * Check count totals of a load against the reads the aligner reported.
     *
     * @param countTotals    count total by sample
     * @param uniquelyMapped uniquely mapped reads by sample; samples that are absent or not positive are not compared
     *                       with a reference. Pass null when there is no report
     */
    public static List<String> checkLoad( Map<String, Double> countTotals, @Nullable Map<String, Double> uniquelyMapped ) {
        List<String> problems = new ArrayList<>();
        double medianTotal = median( countTotals.values().stream().mapToDouble( Double::doubleValue ).toArray() );
        for ( Map.Entry<String, Double> e : countTotals.entrySet() ) {
            if ( e.getValue() < MIN_LIBRARY_FRACTION_OF_MEDIAN * medianTotal ) {
                problems.add( String.format( "%s has %.0f counts, under %.0f%% of the median sample (%.0f).",
                        e.getKey(), e.getValue(), 100 * MIN_LIBRARY_FRACTION_OF_MEDIAN, medianTotal ) );
            }
        }
        if ( uniquelyMapped != null ) {
            double[] ratios = countTotals.entrySet().stream()
                    .filter( e -> isPositive( uniquelyMapped.get( e.getKey() ) ) )
                    .mapToDouble( e -> e.getValue() / uniquelyMapped.get( e.getKey() ) )
                    .toArray();
            if ( ratios.length > 0 ) {
                double medianRatio = median( ratios );
                if ( medianRatio < MIN_MEDIAN_COUNTS_TO_UNIQUE_READS ) {
                    problems.add( String.format( "The median ratio of counts to uniquely mapped reads is %.2f over %d samples, below %.2f.",
                            medianRatio, ratios.length, MIN_MEDIAN_COUNTS_TO_UNIQUE_READS ) );
                }
            }
        }
        return problems;
    }

    /**
     * Check new counts against the counts they would replace.
     *
     * @param newTotals    count total by sample in the new data
     * @param oldTotals    count total by sample in the existing data; samples missing from either side are skipped
     * @param correlations by sample, the correlation of log2(count + 1) between new and existing counts over the genes
     *                     they share, see {@link #logCountCorrelation(double[], double[])}
     */
    public static List<String> checkReplace( Map<String, Double> newTotals, Map<String, Double> oldTotals,
            Map<String, Double> correlations ) {
        List<String> problems = new ArrayList<>();
        double[] ratios = newTotals.entrySet().stream()
                .filter( e -> isPositive( oldTotals.get( e.getKey() ) ) )
                .mapToDouble( e -> e.getValue() / oldTotals.get( e.getKey() ) )
                .toArray();
        if ( ratios.length > 0 ) {
            double medianRatio = median( ratios );
            if ( medianRatio < MIN_MEDIAN_NEW_TO_OLD_TOTAL ) {
                problems.add( String.format( "The median ratio of new to existing count totals is %.2f over %d samples, below %.2f.",
                        medianRatio, ratios.length, MIN_MEDIAN_NEW_TO_OLD_TOTAL ) );
            }
        }
        double[] cors = correlations.values().stream().filter( c -> c != null && !c.isNaN() ).mapToDouble( Double::doubleValue ).toArray();
        if ( cors.length > 0 ) {
            double medianCor = median( cors );
            if ( medianCor < MIN_MEDIAN_LOG_COUNT_CORRELATION ) {
                problems.add( String.format( "The median correlation of log2 counts with the existing data is %.2f over %d samples, below %.2f.",
                        medianCor, cors.length, MIN_MEDIAN_LOG_COUNT_CORRELATION ) );
            }
        }
        return problems;
    }

    /**
     * Pearson correlation of log2(x + 1) between two equally long vectors, NaN when it is undefined.
     */
    public static double logCountCorrelation( double[] a, double[] b ) {
        if ( a.length != b.length ) {
            throw new IllegalArgumentException( "Vectors must have the same length." );
        }
        int n = a.length;
        if ( n < 2 ) {
            return Double.NaN;
        }
        double[] x = new double[n], y = new double[n];
        double mx = 0, my = 0;
        for ( int i = 0; i < n; i++ ) {
            x[i] = Math.log( Math.max( a[i], 0 ) + 1 ) / Math.log( 2 );
            y[i] = Math.log( Math.max( b[i], 0 ) + 1 ) / Math.log( 2 );
            mx += x[i];
            my += y[i];
        }
        mx /= n;
        my /= n;
        double sxy = 0, sxx = 0, syy = 0;
        for ( int i = 0; i < n; i++ ) {
            sxy += ( x[i] - mx ) * ( y[i] - my );
            sxx += ( x[i] - mx ) * ( x[i] - mx );
            syy += ( y[i] - my ) * ( y[i] - my );
        }
        return sxx == 0 || syy == 0 ? Double.NaN : sxy / Math.sqrt( sxx * syy );
    }

    private static boolean isPositive( @Nullable Double d ) {
        return d != null && d > 0 && !d.isInfinite();
    }

    private static double median( double[] values ) {
        double[] sorted = values.clone();
        Arrays.sort( sorted );
        int n = sorted.length;
        if ( n == 0 ) {
            return Double.NaN;
        }
        return n % 2 == 1 ? sorted[n / 2] : ( sorted[n / 2 - 1] + sorted[n / 2] ) / 2;
    }
}
