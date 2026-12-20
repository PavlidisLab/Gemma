package ubic.gemma.core.util.math.linearmodels;

import cern.colt.matrix.DoubleMatrix1D;
import cern.colt.matrix.impl.DenseDoubleMatrix1D;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GSE272296 has 55% of its probes constant across all samples, so more than half of the residual variances are
 * exactly zero. The median is then zero and the variance floor must not be zero too.
 */
class ModeratedTstatZeroVarianceTest {

    @Test
    void priorDfIsFiniteWhenMoreThanHalfTheVariancesAreZero() {
        int n = 1000;
        double[] v = new double[n];
        double[] df = new double[n];
        java.util.Random r = new java.util.Random( 1 );
        for ( int i = 0; i < n; i++ ) {
            df[i] = 9;
            v[i] = i < 550 ? 0.0 : Math.exp( r.nextGaussian() * 0.6 - 2 );
        }
        DoubleMatrix1D vars = new DenseDoubleMatrix1D( v );
        double[] fit = ModeratedTstat.fitFDist( vars, new DenseDoubleMatrix1D( df ) );
        assertThat( fit[0] ).isFinite().isPositive();
        assertThat( fit[1] ).isFinite().isPositive();
    }
}
