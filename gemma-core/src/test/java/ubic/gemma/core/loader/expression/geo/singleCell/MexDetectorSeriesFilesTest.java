package ubic.gemma.core.loader.expression.geo.singleCell;

import org.junit.jupiter.api.Test;
import ubic.gemma.core.loader.expression.geo.model.GeoSample;
import ubic.gemma.core.loader.expression.geo.model.GeoSeries;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Series-level files are shared by every sample, so a sample must not be given a series-level matrix as its own.
 * See Gemma #1705.
 */
public class MexDetectorSeriesFilesTest {

    private static final String BASE = "ftp://ftp.ncbi.nlm.nih.gov/geo/series/GSE1nnn/GSE1/suppl/";

    private static GeoSample sample( String accession, String... files ) {
        GeoSample s = new GeoSample();
        s.setGeoAccession( accession );
        for ( String f : files ) {
            s.addToSupplementaryFiles( f );
        }
        return s;
    }

    private static GeoSeries series( int samples, String... files ) {
        GeoSeries s = new GeoSeries();
        s.setGeoAccession( "GSE1" );
        for ( int i = 0; i < samples; i++ ) {
            s.addSample( sample( "GSM" + i ) );
        }
        for ( String f : files ) {
            s.addToSupplementaryFiles( f );
        }
        return s;
    }

    @Test
    public void seriesLevelArchiveAndMatrixAreNotGivenToEverySample() {
        GeoSeries series = series( 9, BASE + "GSE1_counts.zip", BASE + "GSE1_matrix.mtx.gz", BASE + "GSE1_barcodes.tsv.gz",
                BASE + "GSE1_RAW.tar", BASE + "GSE1_annotated_metadata.csv.gz" );
        GeoSample sample = sample( "GSM1", "ftp://x/GSM1_filtered_feature_bc_matrix.h5" );
        assertThat( new MexDetector().mergeSupplementaryFiles( series, sample ) )
                .containsExactly( "ftp://x/GSM1_filtered_feature_bc_matrix.h5" );
    }

    @Test
    public void seriesLevelFeaturesFileIsShared() {
        GeoSeries series = series( 9, BASE + "GSE1_features.tsv.gz", BASE + "GSE1_matrix.mtx.gz" );
        GeoSample sample = sample( "GSM1", "ftp://x/GSM1_matrix.mtx.gz", "ftp://x/GSM1_barcodes.tsv.gz" );
        assertThat( new MexDetector().mergeSupplementaryFiles( series, sample ) )
                .contains( BASE + "GSE1_features.tsv.gz" )
                .doesNotContain( BASE + "GSE1_matrix.mtx.gz" );
    }

    @Test
    public void aSingleSampleSeriesUsesItsSeriesLevelFiles() {
        GeoSeries series = series( 1, BASE + "GSE1_matrix.mtx.gz", BASE + "GSE1_barcodes.tsv.gz", BASE + "GSE1_features.tsv.gz" );
        GeoSample sample = sample( "GSM0" );
        assertThat( new MexDetector().mergeSupplementaryFiles( series, sample ) ).hasSize( 3 );
    }

    @Test
    public void aSampleWithA10xH5IsRecognisedWithoutLookingInTheSeriesArchive() {
        // GSE224955: per-sample h5 files, and a series-level counts archive that must not be opened
        GeoSeries series = series( 9, BASE + "GSE1_counts.zip" );
        GeoSample sample = sample( "GSM1", "ftp://x/GSM1_LC1a_filtered_feature_bc_matrix.h5" );
        assertThat( new MexDetector().hasSingleCellData( series, sample ) ).isTrue();
    }

    @Test
    public void filteredH5IsPreferredToRaw() {
        GeoSeries series = series( 2 );
        GeoSample sample = sample( "GSM1", "ftp://x/GSM1_raw_feature_bc_matrix.h5", "ftp://x/GSM1_filtered_feature_bc_matrix.h5" );
        assertThat( new MexDetector().hasSingleCellData( series, sample ) ).isTrue();
    }

    @Test
    public void severalH5sThatCannotBeToldApartAreRefused() {
        GeoSeries series = series( 2 );
        GeoSample sample = sample( "GSM1", "ftp://x/GSM1_a_filtered_feature_bc_matrix.h5", "ftp://x/GSM1_b_filtered_feature_bc_matrix.h5" );
        org.assertj.core.api.Assertions.assertThatThrownBy( () -> new MexDetector().hasSingleCellData( series, sample ) )
                .isInstanceOf( UnsupportedOperationException.class ).hasMessageContaining( "GSM1" );
    }

    @Test
    public void aSeriesLevelH5IsNotTakenForSingleCellDataOfTheSeries() {
        GeoSeries series = series( 2, BASE + "GSE1_filtered_feature_bc_matrix.h5" );
        assertThat( new MexDetector().hasSingleCellData( series ) ).isFalse();
    }
}
