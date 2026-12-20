package ubic.gemma.core.loader.util;

import no.uib.cipr.matrix.io.MatrixInfo;
import no.uib.cipr.matrix.io.MatrixSize;
import no.uib.cipr.matrix.io.MatrixVectorReader;
import org.junit.jupiter.api.Test;

import java.io.StringReader;

import static org.assertj.core.api.Assertions.assertThat;

class MatrixMarketUtilsTest {

    @Test
    void infiniteValuesAreRead() throws Exception {
        String mtx = "%%MatrixMarket matrix coordinate real general\n"
                + "% a comment mentioning -Infinity is left alone\n"
                + "3 2 4\n"
                + "1 1 -Infinity\n"
                + "2 1 Infinity\n"
                + "3 2 1.5\n"
                + "1 2 +inf\n";
        try ( MatrixVectorReader reader = MatrixMarketUtils.newMatrixVectorReader( new StringReader( mtx ) ) ) {
            MatrixInfo info = reader.readMatrixInfo();
            MatrixSize size = reader.readMatrixSize( info );
            int[] r = new int[size.numEntries()];
            int[] c = new int[size.numEntries()];
            double[] d = new double[size.numEntries()];
            reader.readCoordinate( r, c, d );
            assertThat( d ).containsExactly( Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, 1.5, Double.POSITIVE_INFINITY );
        }
    }
}
