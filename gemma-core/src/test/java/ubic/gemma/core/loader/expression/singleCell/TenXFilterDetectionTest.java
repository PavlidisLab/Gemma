package ubic.gemma.core.loader.expression.singleCell;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Detection of unfiltered 10x MEX data: the matrix's UMI distribution decides, the description is a secondary hint.
 */
public class TenXFilterDetectionTest {

    @TempDir
    Path tmp;

    private static class Configurer extends AbstractMexSingleCellDataLoaderConfigurer {

        Configurer() {
            super( null );
        }

        boolean decide( Path dir, @Nullable Boolean description ) {
            return decideUnfiltered( "GSM1", dir, description );
        }

        @Override
        protected List<String> getSampleNames() {
            return Collections.emptyList();
        }

        @Override
        protected List<Path> getSampleDirs() {
            return Collections.emptyList();
        }

        @Override
        protected String detect10xGenome( String sampleName, Path sampleDir ) {
            throw new UnsupportedOperationException();
        }

        @Nullable
        @Override
        protected String detect10xChemistry( String sampleName, Path sampleDir ) {
            throw new UnsupportedOperationException();
        }
    }

    /**
     * Write a matrix with {@code heavy} barcodes of 1,000 UMIs, {@code light} of 5 UMIs and {@code empty} with none.
     */
    private Path writeMatrix( String name, int heavy, int light, int empty ) throws IOException {
        Path dir = Files.createDirectory( tmp.resolve( name ) );
        int columns = heavy + light + empty;
        try ( Writer w = new OutputStreamWriter( new GZIPOutputStream( Files.newOutputStream( dir.resolve( "matrix.mtx.gz" ) ) ), StandardCharsets.UTF_8 ) ) {
            w.write( "%%MatrixMarket matrix coordinate integer general\n" );
            w.write( "2 " + columns + " " + ( 2 * ( heavy + light ) ) + "\n" );
            for ( int c = 1; c <= heavy + light; c++ ) {
                int umis = c <= heavy ? 500 : 3; // two genes per barcode: 1,000 and 6 UMIs in total
                w.write( "1 " + c + " " + umis + "\n" );
                w.write( "2 " + c + " " + ( c <= heavy ? 500 : 2 ) + "\n" );
            }
        }
        return dir;
    }

    /**
     * Write a matrix whose {@code light} barcodes have {@code lightUmis} UMIs each, in one gene, and whose
     * {@code heavy} barcodes have 1,000.
     */
    private Path writeShallowMatrix( String name, int heavy, int light, int lightUmis ) throws IOException {
        Path dir = Files.createDirectory( tmp.resolve( name ) );
        try ( Writer w = new OutputStreamWriter( new GZIPOutputStream( Files.newOutputStream( dir.resolve( "matrix.mtx.gz" ) ) ), StandardCharsets.UTF_8 ) ) {
            w.write( "%%MatrixMarket matrix coordinate integer general\n" );
            w.write( "1 " + ( heavy + light ) + " " + ( heavy + light ) + "\n" );
            for ( int c = 1; c <= heavy + light; c++ ) {
                w.write( "1 " + c + " " + ( c <= heavy ? 1000 : lightUmis ) + "\n" );
            }
        }
        return dir;
    }

    @Test
    public void minimumUmi_shallowButCellCalledMatrixIsNotUnfiltered() throws IOException {
        // 70% of barcodes are under 500 UMIs, but none under 100: a cell-called low-depth sample
        Path dir = writeShallowMatrix( "shallow", 30, 70, 150 );
        assertThat( new Configurer().decide( dir, null ) ).isFalse();
        assertThat( new Configurer().decide( dir, true ) ).isFalse();
    }

    @Test
    public void featureTypes_antibodyCountsDoNotHideAnUnfilteredSample() throws IOException {
        Path dir = Files.createDirectory( tmp.resolve( "adt" ) );
        try ( Writer w = new OutputStreamWriter( new GZIPOutputStream( Files.newOutputStream( dir.resolve( "matrix.mtx.gz" ) ) ), StandardCharsets.UTF_8 ) ) {
            w.write( "%%MatrixMarket matrix coordinate integer general\n" );
            w.write( "2 100 200\n" );
            for ( int c = 1; c <= 100; c++ ) {
                w.write( "1 " + c + " " + ( c <= 30 ? 1000 : 3 ) + "\n" );
                w.write( "2 " + c + " 500\n" );
            }
        }
        // without feature types the antibody row gives every barcode 500+ UMIs
        assertThat( new Configurer().decide( dir, null ) ).isFalse();
        try ( Writer w = new OutputStreamWriter( new GZIPOutputStream( Files.newOutputStream( dir.resolve( "features.tsv.gz" ) ) ), StandardCharsets.UTF_8 ) ) {
            w.write( "ENSG1\tGENE1\tGene Expression\nAB1\tCD3\tAntibody Capture\n" );
        }
        assertThat( new Configurer().decide( dir, null ) ).isTrue();
    }

    @Test
    public void featureTypes_versionTwoFeaturesWithoutTypeCountEveryRow() throws IOException {
        Path dir = writeShallowMatrix( "v2", 30, 70, 3 );
        try ( Writer w = new OutputStreamWriter( new GZIPOutputStream( Files.newOutputStream( dir.resolve( "features.tsv.gz" ) ) ), StandardCharsets.UTF_8 ) ) {
            w.write( "ENSG1\tGENE1\n" );
        }
        assertThat( new Configurer().decide( dir, null ) ).isTrue();
    }

    @Test
    public void minimumUmi_rawMatrixKeepsBarcodesWithAlmostNoUmis() throws IOException {
        Path dir = writeShallowMatrix( "raw", 30, 70, 3 );
        assertThat( new Configurer().decide( dir, null ) ).isTrue();
    }

    @Test
    public void share_countsLightAndEmptyBarcodes() throws IOException {
        Path dir = writeMatrix( "a", 30, 50, 20 );
        assertThat( AbstractMexSingleCellDataLoaderConfigurer.fractionOfBarcodesBelowUmiFloor( dir.resolve( "matrix.mtx.gz" ) ) )
                .isEqualTo( 0.7 );
    }

    @Test
    public void matrixDecides_rawTextSayingFiltered_isStillUnfiltered() throws IOException {
        // the GSE247339 shape: about 70% of barcodes under the floor, no text that says so
        Path dir = writeMatrix( "raw", 30, 70, 0 );
        Configurer c = new Configurer();
        assertThat( c.decide( dir, null ) ).isTrue();
        assertThat( c.decide( dir, false ) ).isTrue();
        assertThat( c.decide( dir, true ) ).isTrue();
    }

    @Test
    public void matrixDecides_filteredMatrixIsNotRefilteredWhateverTheTextSays() throws IOException {
        Path dir = writeMatrix( "filtered", 995, 5, 0 );
        Configurer c = new Configurer();
        assertThat( c.decide( dir, null ) ).isFalse();
        assertThat( c.decide( dir, true ) ).isFalse();
        assertThat( c.decide( dir, false ) ).isFalse();
    }

    @Test
    public void descriptionIsUsedWhenThereIsNoMatrix() throws IOException {
        Path dir = Files.createDirectory( tmp.resolve( "empty" ) );
        Configurer c = new Configurer();
        assertThat( c.decide( dir, true ) ).isTrue();
        assertThat( c.decide( dir, false ) ).isFalse();
        assertThatThrownBy( () -> c.decide( dir, null ) ).isInstanceOf( RuntimeException.class );
    }

    @Test
    public void text_rawReadsIsNotAnUnfilteredMatrix() {
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( "Raw reads were aligned with Cell Ranger." ) ).isFalse();
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( "Sequences were processed with the raw data pipeline" ) ).isFalse();
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( "withdrawn, strawberry" ) ).isFalse();
    }

    @Test
    public void text_specificPhrasesAreUnfiltered() {
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( "Files: raw_feature_bc_matrix.h5" ) ).isTrue();
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( "The raw matrix was used" ) ).isTrue();
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( "Raw feature-barcode matrices" ) ).isTrue();
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( "unfiltered counts" ) ).isTrue();
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( "Unfiltered_feature_bc_matrix" ) ).isTrue();
    }

    @Test
    public void text_filteredFeatureMatrixWins() {
        String both = "Used filtered_feature_bc_matrix, not the raw_feature_bc_matrix.";
        assertThat( TenXCellRangerUtils.detect10xUnfiltered( both ) ).isFalse();
        assertThat( TenXCellRangerUtils.detect10xUnfilteredFromDescription( both ) ).isFalse();
        assertThat( TenXCellRangerUtils.detect10xUnfilteredFromDescription( "raw_feature_bc_matrix" ) ).isTrue();
        assertThat( TenXCellRangerUtils.detect10xUnfilteredFromDescription( "aligned with STAR" ) ).isNull();
        assertThat( TenXCellRangerUtils.detect10xUnfilteredFromDescription( null ) ).isNull();
    }

    private void writeBarcodes( Path dir, String... barcodes ) throws IOException {
        try ( Writer w = new OutputStreamWriter( new GZIPOutputStream( Files.newOutputStream( dir.resolve( "barcodes.tsv.gz" ) ) ), StandardCharsets.UTF_8 ) ) {
            for ( String b : barcodes ) {
                w.write( b + "\n" );
            }
        }
    }

    @Test
    public void barcodes_dropSeqTwelveMersAreNeverAutomaticallyFiltered() throws IOException {
        // an unfiltered-looking matrix, but the barcodes are Drop-seq's
        Path dir = writeMatrix( "dropseq", 30, 70, 0 );
        writeBarcodes( dir, "GCAACGAAAGTC", "TTAGGACCATGA" );
        assertThat( new Configurer().decide( dir, null ) ).isFalse();
        assertThat( new Configurer().decide( dir, true ) ).isFalse();
    }

    @Test
    public void barcodes_tenXBarcodesStillGoThroughTheUmiDecision() throws IOException {
        Path dir = writeMatrix( "tenx", 30, 70, 0 );
        writeBarcodes( dir, "AAACCCAAGAAACACT-1", "AAACCCAAGAAACCAT-1" );
        assertThat( new Configurer().decide( dir, null ) ).isTrue();
        Path bare = writeMatrix( "tenxBare", 30, 70, 0 );
        writeBarcodes( bare, "AAACCCAAGAAACACT" );
        assertThat( new Configurer().decide( bare, null ) ).isTrue();
        Path prefixed = writeMatrix( "tenxPrefixed", 30, 70, 0 );
        writeBarcodes( prefixed, "Sample1_AAACCCAAGAAACACT-1" );
        assertThat( new Configurer().decide( prefixed, null ) ).isTrue();
        Path v1 = writeMatrix( "tenxV1", 30, 70, 0 );
        writeBarcodes( v1, "AAACATACAACCAC-1" );
        assertThat( new Configurer().decide( v1, null ) ).isTrue();
    }
}
