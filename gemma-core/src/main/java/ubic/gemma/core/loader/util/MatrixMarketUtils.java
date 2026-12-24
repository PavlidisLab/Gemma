package ubic.gemma.core.loader.util;

import no.uib.cipr.matrix.io.MatrixInfo;
import no.uib.cipr.matrix.io.MatrixSize;
import no.uib.cipr.matrix.io.MatrixVectorReader;
import ubic.gemma.core.util.FileUtils;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Utilities for reading <a href="https://math.nist.gov/MatrixMarket/">MatrixMarket</a> format.
 * @author poirigui
 */
public class MatrixMarketUtils {

    public static MatrixVectorReader readMatrixMarketFromPath( Path path ) throws IOException {
        if ( path.toString().endsWith( ".gz" ) ) {
            return newMatrixVectorReader( new InputStreamReader( FileUtils.openCompressedFile( path ), StandardCharsets.UTF_8 ) );
        } else {
            return newMatrixVectorReader( Files.newBufferedReader( path ) );
        }
    }

    private static final Pattern INFINITY = Pattern.compile( "(?i)(?<![a-z0-9.])(?<sign>[+-]?)inf(?:inity)?(?![a-z0-9.])" );

    /**
     * Wrap a reader in a {@link MatrixVectorReader} that can read infinite values.
     * <p>
     * mtj's reader tokenizes with a {@link java.io.StreamTokenizer} in lower-case mode and then calls
     * {@link Double#parseDouble(String)}, which only accepts the exact spelling {@code Infinity}, so
     * {@code -Infinity} (log-transformed zeroes) fails with a {@link NumberFormatException}. Infinite values are
     * rewritten to {@code 1e999}, which parses to infinity. {@code NaN} cannot be written as a number and is not
     * supported.
     */
    public static MatrixVectorReader newMatrixVectorReader( Reader reader ) {
        return new MatrixVectorReader( new InfinityRewritingReader( reader ) );
    }

    private static class InfinityRewritingReader extends Reader {
        private final BufferedReader in;
        private Reader current = new StringReader( "" );

        private InfinityRewritingReader( Reader in ) {
            this.in = in instanceof BufferedReader ? ( BufferedReader ) in : new BufferedReader( in );
        }

        @Override
        public int read( char[] buf, int off, int len ) throws IOException {
            int n;
            while ( ( n = current.read( buf, off, len ) ) == -1 ) {
                String line = in.readLine();
                if ( line == null ) {
                    return -1;
                }
                if ( !line.startsWith( "%" ) ) {
                    line = INFINITY.matcher( line ).replaceAll( "${sign}1e999" );
                }
                current = new StringReader( line + "\n" );
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }

    /**
     * Obtain the position of non-empty columns for a given matrix.
     */
    public static int[] getNonEmptyColumns( Path path ) throws IOException {
        try ( MatrixVectorReader reader = readMatrixMarketFromPath( path ) ) {
            MatrixInfo matrixInfo = reader.readMatrixInfo();
            MatrixSize size = reader.readMatrixSize( matrixInfo );
            int[] rows = new int[size.numEntries()];
            int[] columns = new int[size.numEntries()];
            double[] data = new double[size.numEntries()];
            reader.readCoordinate( rows, columns, data );
            return Arrays.stream( columns )
                    // mtx is 1-based
                    .map( c -> c - 1 )
                    .sorted()
                    .distinct()
                    .toArray();
        }
    }

    /**
     * Sum the values of every column of a coordinate matrix, i.e. the UMI total of every barcode of a MEX matrix.
     *
     * @return one total per column, zero for columns with no entries
     */
    public static double[] getColumnSums( Path path ) throws IOException {
        return getColumnSums( path, row -> true );
    }

    /**
     * Same as {@link #getColumnSums(Path)}, counting only the entries of rows accepted by the predicate.
     *
     * @param rowKept receives the 0-based row index
     */
    public static double[] getColumnSums( Path path, java.util.function.IntPredicate rowKept ) throws IOException {
        try ( MatrixVectorReader reader = readMatrixMarketFromPath( path ) ) {
            MatrixInfo matrixInfo = reader.readMatrixInfo();
            MatrixSize size = reader.readMatrixSize( matrixInfo );
            int[] rows = new int[size.numEntries()];
            int[] columns = new int[size.numEntries()];
            double[] data = new double[size.numEntries()];
            reader.readCoordinate( rows, columns, data );
            double[] sums = new double[size.numColumns()];
            for ( int k = 0; k < columns.length; k++ ) {
                // mtx is 1-based
                if ( rowKept.test( rows[k] - 1 ) ) {
                    sums[columns[k] - 1] += data[k];
                }
            }
            return sums;
        }
    }
}
