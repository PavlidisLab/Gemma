package ubic.gemma.core.loader.expression.geo;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ubic.gemma.core.loader.expression.geo.model.GeoSeries;
import ubic.gemma.core.loader.expression.geo.service.*;
import ubic.gemma.core.loader.util.ftp.FTPClientFactoryImpl;
import ubic.gemma.core.util.test.NetworkAvailable;
import ubic.gemma.core.util.test.NetworkAvailableExtension;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;

import java.io.InputStream;
import java.net.URL;
import java.util.Collection;
import java.util.zip.GZIPInputStream;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Series from GEO that hold bulk and single-cell RNA-seq samples converted into one experiment per assay type.
 */
@Tag("slow")
@Tag("geo")
@ExtendWith(NetworkAvailableExtension.class)
@NetworkAvailable
class GeoConverterAssaySplitNetworkTest {

    private GeoConverter gc;
    private final FTPClientFactoryImpl ftpClientFactory = new FTPClientFactoryImpl();

    @BeforeEach
    void setUp() {
        gc = new GeoConverterImpl();
        gc.setElementLimitForStrictness( 100000 );
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            // bulk RNA-seq next to single-cell RNA-seq, with ATAC-seq and ChIP-seq left out
            "GSE219232, 6, 2",
            // the bulk samples say so in their titles
            "GSE305141, 12, 3",
            "GSE230647, 16, 12",
            "GSE299481, 4, 2"
    })
    void testMixedSeriesIsSplitByAssayType( String accession, int bulk, int singleCell ) throws Exception {
        GeoSeries series = readSeriesFromGeo( accession );
        Collection<ExpressionExperiment> ees = gc.convert( series );
        assertThat( ees ).hasSize( 2 )
                .extracting( ee -> ee.getBioAssays().size() )
                .containsExactlyInAnyOrder( bulk, singleCell );
        assertThat( gc.getAssaySplitAccessions() ).containsExactlyInAnyOrder( accession + ".1", accession + ".2" );
        assertThat( ees ).extracting( ExpressionExperiment::getShortName )
                .containsExactlyInAnyOrder( accession + ".1", accession + ".2" );
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            // the 'transcriptomic' samples are single-cell too, by their titles and the design
            "GSE155850",
            "GSE156952"
    })
    void testSeriesWhereEverySampleIsSingleCellIsNotSplit( String accession ) throws Exception {
        assertThat( gc.convert( readSeriesFromGeo( accession ) ) ).hasSize( 1 );
        assertThat( gc.getAssaySplitAccessions() ).isEmpty();
    }

    @Test
    void testAmbiguousSeriesIsRefusedUnlessForced() throws Exception {
        GeoSeries series = readSeriesFromGeo( "GSE195655" );
        assertThatThrownBy( () -> gc.convert( series ) ).isInstanceOf( GeoAmbiguousAssayTypeException.class );
        gc.setAssaySplitMode( GeoAssaySplitMode.FORCE );
        assertThat( gc.convert( series ) ).hasSize( 2 );
    }

    private GeoSeries readSeriesFromGeo( String accession ) throws Exception {
        URL url = GeoUtils.getUrl( accession, GeoSource.FTP, GeoFormat.SOFT, GeoScope.FAMILY, GeoAmount.FULL );
        try ( InputStream is = new GZIPInputStream( ftpClientFactory.openStream( url ) ) ) {
            GeoFamilyParser parser = new GeoFamilyParser();
            parser.parse( is );
            GeoSeries geoSeries = requireNonNull( requireNonNull( parser.getUniqueResult() ).getSeriesMap().get( accession ) );
            geoSeries.setSampleCorrespondence( new DatasetCombiner().findGSECorrespondence( geoSeries ) );
            return geoSeries;
        }
    }
}
