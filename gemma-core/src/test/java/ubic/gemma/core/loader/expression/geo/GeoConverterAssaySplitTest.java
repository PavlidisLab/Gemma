package ubic.gemma.core.loader.expression.geo;

import org.junit.jupiter.api.Test;
import ubic.gemma.core.loader.expression.geo.GeoConverterImpl.AssayType;
import ubic.gemma.core.loader.expression.geo.model.GeoSample;
import ubic.gemma.core.loader.expression.geo.model.GeoLibraryStrategy;
import ubic.gemma.core.loader.expression.geo.model.GeoSeries;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Splitting a series by assay type; the cases follow series that were imported with both types in one experiment.
 */
class GeoConverterAssaySplitTest {

    private static int n = 0;

    private final GeoConverterImpl gc = new GeoConverterImpl();

    private static GeoSample sample( GeoLibrarySource source, GeoLibraryStrategy strategy, String title ) {
        GeoSample s = new GeoSample();
        s.setGeoAccession( "GSM" + ( ++n ) );
        s.setType( GeoSampleType.SRA );
        s.setLibSource( source );
        s.setLibStrategy( strategy );
        s.setTitle( title );
        s.setDescription( "" );
        return s;
    }

    private static GeoSample bulk( String title ) {
        return sample( GeoLibrarySource.TRANSCRIPTOMIC, GeoLibraryStrategy.RNA_SEQ, title );
    }

    private static GeoSample singleCell( String title ) {
        return sample( GeoLibrarySource.SINGLE_CELL_TRANSCRIPTOMIC, GeoLibraryStrategy.RNA_SEQ, title );
    }

    private static GeoSeries series( GeoSample... samples ) {
        GeoSeries series = new GeoSeries();
        series.setGeoAccession( "GSE1" );
        series.setTitle( "A series" );
        for ( GeoSample s : samples ) {
            series.addSample( s );
        }
        return series;
    }

    @Test
    void testBulkAndSingleCellAreSplitWhateverTheirNumber() {
        // GSE156952: 7 bulk and 1 single-cell
        GeoSeries series = series( bulk( "liver 1" ), bulk( "liver 2" ), bulk( "liver 3" ), bulk( "liver 4" ),
                bulk( "liver 5" ), bulk( "liver 6" ), bulk( "liver 7" ), singleCell( "liver cells" ) );
        Map<AssayType, List<GeoSample>> parts = gc.splitSamplesByAssay( series );
        assertThat( parts ).containsOnlyKeys( AssayType.BULK, AssayType.SINGLE_CELL );
        assertThat( parts.get( AssayType.BULK ) ).hasSize( 7 );
        assertThat( parts.get( AssayType.SINGLE_CELL ) ).hasSize( 1 );
    }

    @Test
    void testSeriesWithOneAssayTypeIsNotSplit() {
        assertThat( gc.splitSamplesByAssay( series( bulk( "a" ), bulk( "b" ) ) ) ).isNull();
        assertThat( gc.splitSamplesByAssay( series( singleCell( "a" ), singleCell( "b" ) ) ) ).isNull();
    }

    @Test
    void testSamplesThatAreNotImportedDoNotMakeTheSeriesMixed() {
        // GSE231587: single-cell RNA with ATAC-seq samples that are left out
        GeoSeries series = series( singleCell( "rna 1" ), singleCell( "rna 2" ),
                sample( GeoLibrarySource.GENOMIC, GeoLibraryStrategy.ATAC_SEQ, "atac 1" ),
                sample( GeoLibrarySource.GENOMIC, GeoLibraryStrategy.ATAC_SEQ, "atac 2" ) );
        assertThat( gc.splitSamplesByAssay( series ) ).isNull();
    }

    @Test
    void testSingleNucleiLabelledAsBulkInASeriesWithoutSingleCellSamplesIsNotSplit() {
        // GSE155114: every sample is 'transcriptomic' and single-nucleus by its text
        GeoSeries series = series( bulk( "snRNA-seq 1" ), bulk( "snRNA-seq 2" ) );
        assertThat( gc.splitSamplesByAssay( series ) ).isNull();
    }

    @Test
    void testKeywordsAloneDoNotMakeTheSeriesMixed() {
        // GSE233408: sorted nuclei sequenced in bulk, some samples say nuclei and some do not
        GeoSeries series = series( bulk( "L6a neurons" ), bulk( "sorted nuclei 1" ), bulk( "sorted nuclei 2" ) );
        assertThat( gc.splitSamplesByAssay( series ) ).isNull();
    }

    @Test
    void testKeywordMatchMakesTheSplitAmbiguous() {
        // like GSE233408: sorted nuclei sequenced in bulk match the nuclei keyword
        GeoSeries series = series( bulk( "liver" ), bulk( "sorted nuclei 1" ), bulk( "sorted nuclei 2" ), singleCell( "cells" ) );
        assertThatThrownBy( () -> gc.splitSamplesByAssay( series ) )
                .isInstanceOf( GeoAmbiguousAssayTypeException.class )
                .hasMessageContaining( "GSE1" )
                .hasMessageContaining( "sorted nuclei 1" );
    }

    @Test
    void testSampleThatSaysBulkIsBulkWhateverTheSharedProcessingText() {
        // GSE230334, GSE310923: the data processing text is shared by the series and names cellranger
        GeoSample bulkSample = bulk( "lung, bulk RNA-seq" );
        bulkSample.setDataProcessing( "For bulk RNA-seq, reads were aligned. For scRNA-seq, cellranger was used." );
        GeoSeries series = series( bulkSample, singleCell( "cells" ) );
        Map<AssayType, List<GeoSample>> parts = gc.splitSamplesByAssay( series );
        assertThat( parts.get( AssayType.BULK ) ).containsExactly( bulkSample );
    }

    @Test
    void testSharedProtocolTextAloneMakesTheSplitAmbiguous() {
        // GSE181342: 10x samples labelled transcriptomic, with nothing but the shared protocol text to say so
        GeoSample unclear = bulk( "lung 1" );
        unclear.setDataProcessing( "Reads were processed with cellranger." );
        GeoSeries series = series( unclear, singleCell( "cells" ) );
        assertThatThrownBy( () -> gc.splitSamplesByAssay( series ) )
                .isInstanceOf( GeoAmbiguousAssayTypeException.class )
                .hasMessageContaining( "lung 1" );
        // forced, the library source is trusted
        gc.setAssaySplitMode( GeoAssaySplitMode.FORCE );
        assertThat( gc.splitSamplesByAssay( series ).get( AssayType.BULK ) ).containsExactly( unclear );
    }

    @Test
    void testSpatialSampleMakesTheSplitAmbiguous() {
        GeoSample visium = bulk( "section 1 Visium" );
        visium.setDataProcessing( "Space Ranger" );
        GeoSeries series = series( visium, singleCell( "cells" ) );
        assertThatThrownBy( () -> gc.splitSamplesByAssay( series ) )
                .isInstanceOf( GeoAmbiguousAssayTypeException.class )
                .hasMessageContaining( "section 1 Visium" );
    }

    @Test
    void testLibraryThatIsNotRnaSeqMakesTheSplitAmbiguous() {
        // GSE200557, GSE209647: VDJ and antibody tag libraries next to bulk and single-cell RNA-seq
        GeoSample vdj = sample( GeoLibrarySource.GENOMIC, GeoLibraryStrategy.OTHER, "patient 1 scVDJ" );
        vdj.setDataProcessing( "Reads were processed with cellranger vdj." );
        GeoSeries series = series( bulk( "liver bulk" ), vdj, singleCell( "cells" ) );
        assertThatThrownBy( () -> gc.splitSamplesByAssay( series ) )
                .isInstanceOf( GeoAmbiguousAssayTypeException.class )
                .hasMessageContaining( "patient 1 scVDJ" );
    }

    @Test
    void testSampleWithNothingSuggestingSingleCellIsBulk() {
        // GSE227794
        GeoSample plain = bulk( "liver 1" );
        Map<AssayType, List<GeoSample>> parts = gc.splitSamplesByAssay( series( plain, singleCell( "cells" ) ) );
        assertThat( parts.get( AssayType.BULK ) ).containsExactly( plain );
    }

    @Test
    void testForcedSplitAcceptsKeywordMatches() {
        gc.setAssaySplitMode( GeoAssaySplitMode.FORCE );
        GeoSeries series = series( bulk( "liver" ), bulk( "sorted nuclei" ), singleCell( "cells" ) );
        Map<AssayType, List<GeoSample>> parts = gc.splitSamplesByAssay( series );
        assertThat( parts.get( AssayType.BULK ) ).hasSize( 1 );
        assertThat( parts.get( AssayType.SINGLE_CELL ) ).hasSize( 2 );
    }

    @Test
    void testSplitCanBeTurnedOff() {
        gc.setAssaySplitMode( GeoAssaySplitMode.OFF );
        assertThat( gc.splitSamplesByAssay( series( bulk( "a" ), singleCell( "b" ) ) ) ).isNull();
    }
}
