package ubic.gemma.core.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TsvUtilsPvalueTest {

    @Test
    void pvaluesKeepSixSignificantDigits() {
        assertThat( TsvUtils.formatPvalue( 0.123456789 ) ).isEqualTo( "0.123457" );
        assertThat( TsvUtils.formatPvalue( 0.05 ) ).isEqualTo( "0.05" );
        assertThat( TsvUtils.formatPvalue( 1.0 ) ).isEqualTo( "1.0" );
        assertThat( TsvUtils.formatPvalue( 0.0 ) ).isEqualTo( "0.0" );
        assertThat( TsvUtils.formatPvalue( 0.00123456789 ) ).isEqualTo( "0.00123457" );
    }

    @Test
    void smallPvaluesAreScientificAndDistinct() {
        assertThat( TsvUtils.formatPvalue( 1.23456789e-4 ) ).isEqualTo( "1.23457E-4" );
        assertThat( TsvUtils.formatPvalue( 2e-10 ) ).isEqualTo( "2E-10" );
        // these two tied as "1.2E-4"/"1.2E-4"-like short strings or "0.0001" under the four-decimal format
        assertThat( TsvUtils.formatPvalue( 1.21e-4 ) ).isNotEqualTo( TsvUtils.formatPvalue( 1.24e-4 ) );
        assertThat( TsvUtils.format( 5.01e-4 ) ).isEqualTo( TsvUtils.format( 5.04e-4 ) );
    }

    @Test
    void missingAndNonFinite() {
        assertThat( TsvUtils.formatPvalue( ( Double ) null ) ).isEqualTo( "" );
        assertThat( TsvUtils.formatPvalue( Double.NaN ) ).isEqualTo( "" );
    }
}
