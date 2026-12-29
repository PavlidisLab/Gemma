package ubic.gemma.core.loader.expression;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class QuantificationGateTest {

    private static Map<String, Double> m( double... v ) {
        Map<String, Double> r = new LinkedHashMap<>();
        for ( int i = 0; i < v.length; i++ ) {
            r.put( "s" + i, v[i] );
        }
        return r;
    }

    @Test
    public void loadWithCountsNearTheUniquelyMappedReadsPasses() {
        assertThat( QuantificationGate.checkLoad( m( 17e6, 18e6, 16e6 ), m( 19e6, 19e6, 18e6 ) ) ).isEmpty();
    }

    @Test
    public void loadWithCountsAFractionOfTheUniquelyMappedReadsIsRefused() {
        // GSE163214: 2-3 M counts against 17-19 M uniquely mapped reads
        assertThat( QuantificationGate.checkLoad( m( 2.5e6, 2.8e6, 2.2e6 ), m( 19e6, 18e6, 17e6 ) ) )
                .singleElement().asString().contains( "median ratio of counts to uniquely mapped reads" );
    }

    @Test
    public void loadWithoutAReportOnlyComparesSamplesWithEachOther() {
        assertThat( QuantificationGate.checkLoad( m( 2.5e6, 2.8e6, 2.2e6 ), null ) ).isEmpty();
    }

    @Test
    public void loadWithOneNearlyEmptySampleIsRefused() {
        assertThat( QuantificationGate.checkLoad( m( 20e6, 21e6, 19e6, 0.5e6 ), null ) )
                .singleElement().asString().contains( "s3" );
    }

    @Test
    public void referenceThatIsMissingOrNotPositiveIsNotCompared() {
        Map<String, Double> ref = m( 0, 0, 0 );
        assertThat( QuantificationGate.checkLoad( m( 1e6, 1e6, 1e6 ), ref ) ).isEmpty();
    }

    @Test
    public void replaceThatLosesMostOfTheCountsIsRefused() {
        assertThat( QuantificationGate.checkReplace( m( 2e6, 3e6 ), m( 20e6, 22e6 ), m( 0.95, 0.96 ) ) )
                .singleElement().asString().contains( "new to existing count totals" );
    }

    @Test
    public void replaceThatDisagreesWithTheExistingDataIsRefused() {
        assertThat( QuantificationGate.checkReplace( m( 20e6, 22e6 ), m( 20e6, 22e6 ), m( 0.5, 0.6 ) ) )
                .singleElement().asString().contains( "correlation" );
    }

    @Test
    public void similarReplacePasses() {
        assertThat( QuantificationGate.checkReplace( m( 19e6, 23e6 ), m( 20e6, 22e6 ), m( 0.98, 0.97 ) ) ).isEmpty();
    }

    @Test
    public void logCountCorrelation() {
        assertThat( QuantificationGate.logCountCorrelation( new double[] { 0, 10, 100, 1000 }, new double[] { 0, 20, 200, 2000 } ) )
                .isGreaterThan( 0.99 );
        assertThat( QuantificationGate.logCountCorrelation( new double[] { 1, 1, 1 }, new double[] { 1, 2, 3 } ) ).isNaN();
    }
}
