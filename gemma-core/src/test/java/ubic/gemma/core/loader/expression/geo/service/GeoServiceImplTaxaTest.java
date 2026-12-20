package ubic.gemma.core.loader.expression.geo.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import ubic.gemma.core.loader.expression.geo.model.GeoSample;
import ubic.gemma.core.loader.expression.geo.model.GeoSeries;
import ubic.gemma.model.genome.Taxon;
import ubic.gemma.persistence.service.genome.taxon.TaxonService;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Only the default taxa are loaded from GEO unless others are named.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class GeoServiceImplTaxaTest {

    @Mock
    private TaxonService taxonService;

    @InjectMocks
    private GeoServiceImpl geoService;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField( geoService, "defaultTaxa", "Homo sapiens,Mus musculus,Rattus norvegicus" );
        ReflectionTestUtils.setField( geoService, "minimumSampleCountToLoad", 1 );
        // every species is in the database; the default list is what restricts the load
        when( taxonService.findByScientificName( org.mockito.ArgumentMatchers.anyString() ) ).thenReturn( new Taxon() );
    }

    private GeoSample sample( String accession, String organism ) {
        GeoSample s = mock( GeoSample.class );
        when( s.getGeoAccession() ).thenReturn( accession );
        when( s.getOrganism() ).thenReturn( organism );
        return s;
    }

    private void check( GeoSeries series, Collection<String> additional ) {
        ReflectionTestUtils.invokeMethod( geoService, "checkForSupportedTaxa", series, additional );
    }

    @Test
    void testASeriesOfAnotherPrimateIsRefused() {
        GeoSeries series = new GeoSeries();
        series.addSample( sample( "GSM1", "Macaca mulatta" ) );
        assertThatThrownBy( () -> check( series, Collections.emptySet() ) )
                .isInstanceOf( IllegalStateException.class )
                .hasMessageContaining( "unsupported taxa" )
                .hasMessageContaining( "Macaca mulatta" );
    }

    @Test
    void testSamplesOfOtherTaxaAreDroppedFromAMixedSeries() {
        GeoSeries series = new GeoSeries();
        GeoSample mouse = sample( "GSM1", "Mus musculus" );
        series.addSample( mouse );
        series.addSample( sample( "GSM2", "Macaca mulatta" ) );
        check( series, Collections.emptySet() );
        assertThat( series.getSamples() ).containsExactly( mouse );
    }

    @Test
    void testAnAddedTaxonIsLoaded() {
        GeoSeries series = new GeoSeries();
        series.addSample( sample( "GSM1", "Macaca mulatta" ) );
        check( series, Arrays.asList( "macaca mulatta" ) );
        assertThat( series.getSamples() ).hasSize( 1 );
    }
}
