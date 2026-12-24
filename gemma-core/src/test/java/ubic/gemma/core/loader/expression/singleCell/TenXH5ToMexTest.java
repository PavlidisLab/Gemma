package ubic.gemma.core.loader.expression.singleCell;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 10x HDF5 matrices are converted to the MEX files the loader reads. The fixtures are 4 genes by 3 barcodes:
 * <pre>
 * 5 0 1
 * 0 2 0
 * 3 0 0
 * 0 0 7
 * </pre>
 */
public class TenXH5ToMexTest {

    @TempDir
    Path tmp;

    private static Path fixture( String name ) throws IOException {
        return new ClassPathResource( "data/loader/expression/singleCell/h5/" + name ).getFile().toPath();
    }

    private static List<String> lines( Path gz ) throws IOException {
        try ( BufferedReader r = new BufferedReader( new InputStreamReader( new GZIPInputStream( Files.newInputStream( gz ) ), StandardCharsets.UTF_8 ) ) ) {
            return r.lines().collect( Collectors.toList() );
        }
    }

    @Test
    public void version3_isConvertedToMex() throws IOException {
        TenXH5ToMex.convert( fixture( "tenx_v3.h5" ), tmp );
        assertThat( lines( tmp.resolve( "barcodes.tsv.gz" ) ) )
                .containsExactly( "AAACCCAAGAAACACT-1", "AAACCCAAGAAACCAT-1", "AAACCCAAGAAACCCA-1" );
        assertThat( lines( tmp.resolve( "features.tsv.gz" ) ) ).containsExactly(
                "ENSG1\tA\tGene Expression", "ENSG2\tB\tGene Expression", "ENSG3\tC\tGene Expression", "ENSG4\tD\tAntibody Capture" );
        assertThat( lines( tmp.resolve( "matrix.mtx.gz" ) ) ).containsExactly(
                "%%MatrixMarket matrix coordinate integer general",
                "4 3 5",
                "1 1 5", "3 1 3", "2 2 2", "1 3 1", "4 3 7" );
    }

    @Test
    public void olderLayout_isConvertedToMex() throws IOException {
        TenXH5ToMex.convert( fixture( "tenx_v2.h5" ), tmp );
        assertThat( lines( tmp.resolve( "barcodes.tsv.gz" ) ) ).hasSize( 3 ).first().isEqualTo( "AAACCTGAGAAACCAT-1" );
        assertThat( lines( tmp.resolve( "features.tsv.gz" ) ) )
                .containsExactly( "ENSG1\tA\tGene Expression", "ENSG2\tB\tGene Expression", "ENSG3\tC\tGene Expression", "ENSG4\tD\tGene Expression" );
        assertThat( lines( tmp.resolve( "matrix.mtx.gz" ) ) ).hasSize( 7 ).contains( "4 3 7" );
    }

    @Test
    public void notATenXFile_isRefused() throws IOException {
        // a h5ad file has no matrix group and no genome group with genes
        Path h5ad = new ClassPathResource( "data/loader/expression/singleCell/cellxgene-pooled-sample.h5ad" ).getFile().toPath();
        assertThatThrownBy( () -> TenXH5ToMex.convert( h5ad, tmp ) ).isInstanceOf( IOException.class ).hasMessageContaining( "not a 10x" );
    }

    @Test
    public void fileNames() {
        assertThat( TenXH5ToMex.isTenXH5( "ftp://x/GSM1_LC1a_filtered_feature_bc_matrix.h5" ) ).isTrue();
        assertThat( TenXH5ToMex.isTenXH5( "ftp://x/GSM1_raw_feature_bc_matrix.h5.gz" ) ).isTrue();
        assertThat( TenXH5ToMex.isTenXH5( "ftp://x/GSM1_counts.h5ad" ) ).isFalse();
        assertThat( TenXH5ToMex.isTenXH5( "ftp://x/GSM1_molecule_info.h5" ) ).isFalse();
    }
}
