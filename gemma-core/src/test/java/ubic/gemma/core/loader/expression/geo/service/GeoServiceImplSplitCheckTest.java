package ubic.gemma.core.loader.expression.geo.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A part of a split series with too few samples is left out; the series fails only when no part is left.
 */
class GeoServiceImplSplitCheckTest {

    private final GeoServiceImpl geoService = new GeoServiceImpl();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField( geoService, "minimumSampleCountToLoad", 4 );
    }

    private ExpressionExperiment part( String shortName, int samples ) {
        ExpressionExperiment ee = mock( ExpressionExperiment.class );
        Set<BioAssay> bas = new HashSet<>();
        for ( int i = 0; i < samples; i++ ) {
            bas.add( mock( BioAssay.class ) );
        }
        when( ee.getBioAssays() ).thenReturn( bas );
        when( ee.getShortName() ).thenReturn( shortName );
        when( ee.getRawExpressionDataVectors() ).thenReturn( Collections.singleton( null ) );
        return ee;
    }

    @SuppressWarnings("unchecked")
    private Collection<ExpressionExperiment> check( Collection<ExpressionExperiment> parts ) {
        return ReflectionTestUtils.invokeMethod( geoService, "check", parts, Collections.emptySet() );
    }

    @Test
    void anUndersizedPartOfASplitIsLeftOut() {
        ExpressionExperiment big = part( "GSE1.1", 10 );
        ExpressionExperiment small = part( "GSE1.2", 3 );
        assertThat( check( Arrays.asList( big, small ) ) ).containsExactly( big );
    }

    @Test
    void aSplitFailsWhenEveryPartIsUndersized() {
        assertThatThrownBy( () -> check( Arrays.asList( part( "GSE1.1", 2 ), part( "GSE1.2", 3 ) ) ) )
                .hasMessageContaining( "too few bioassays" );
    }

    @Test
    void anUnsplitSeriesThatIsTooSmallStillFails() {
        assertThatThrownBy( () -> check( Collections.singletonList( part( "GSE1", 3 ) ) ) )
                .hasMessageContaining( "too few bioassays" );
    }
}
