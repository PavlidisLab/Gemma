package ubic.gemma.core.loader.expression.singleCell;

import ubic.gemma.core.loader.util.hdf5.H5Dataset;
import ubic.gemma.core.loader.util.hdf5.H5File;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPOutputStream;

/**
 * Convert a 10x HDF5 feature-barcode matrix ({@code filtered_feature_bc_matrix.h5} or
 * {@code raw_feature_bc_matrix.h5}) to the MEX files the loader reads: {@code barcodes.tsv.gz},
 * {@code features.tsv.gz} and {@code matrix.mtx.gz}.
 * <p>
 * Both layouts Cell Ranger writes are read: version 3 (a {@code matrix} group with a {@code features} group) and the
 * older one (a group named after the genome, with {@code genes} and {@code gene_names}). The matrix is stored by
 * barcode (CSC), so it is written one barcode at a time in batches and never held whole.
 *
 * @author GEM
 */
public class TenXH5ToMex {

    /**
     * Number of non-zero entries read from the file at once.
     */
    private static final long BATCH_ENTRIES = 4_000_000;

    private static final String GENE_EXPRESSION = "Gene Expression";

    /**
     * Whether the given supplementary file name is a 10x HDF5 matrix.
     */
    public static boolean isTenXH5( String name ) {
        String lower = name.toLowerCase();
        return lower.endsWith( "feature_bc_matrix.h5" ) || lower.endsWith( "feature_bc_matrix.h5.gz" );
    }

    /**
     * Write the MEX files of a 10x HDF5 matrix into the given directory, which must exist.
     *
     * @throws IOException if the file is not a readable 10x matrix
     */
    public static void convert( Path h5Path, Path outDir ) throws IOException {
        try {
            doConvert( h5Path, outDir );
        } catch ( RuntimeException e ) {
            throw new IOException( h5Path + " is not a readable 10x HDF5 matrix: " + e.getMessage(), e );
        }
    }

    private static void doConvert( Path h5Path, Path outDir ) throws IOException {
        try ( H5File file = H5File.open( h5Path ) ) {
            String group;
            String[] ids;
            String[] names;
            String[] types;
            if ( has( file, "matrix" ) ) {
                group = "matrix";
                ids = readStrings( file, "matrix/features/id" );
                names = file.exists( "matrix/features/name" ) ? readStrings( file, "matrix/features/name" ) : ids;
                if ( file.exists( "matrix/features/feature_type" ) ) {
                    types = readStrings( file, "matrix/features/feature_type" );
                } else {
                    types = filled( ids.length );
                }
            } else {
                group = null;
                for ( String child : file.getChildren() ) {
                    if ( has( file, child + "/genes" ) && has( file, child + "/barcodes" ) ) {
                        group = child;
                        break;
                    }
                }
                if ( group == null ) {
                    throw new IOException( h5Path + " is not a 10x HDF5 matrix: no 'matrix' group and no genome group with genes and barcodes." );
                }
                ids = readStrings( file, group + "/genes" );
                names = file.exists( group + "/gene_names" ) ? readStrings( file, group + "/gene_names" ) : ids;
                types = filled( ids.length );
            }
            String[] barcodes = readStrings( file, group + "/barcodes" );
            long[] shape = file.getDataset( group + "/shape" ).toLongVector();
            long[] indptr = file.getDataset( group + "/indptr" ).toLongVector();
            if ( shape.length != 2 || shape[0] != ids.length || shape[1] != barcodes.length || indptr.length != barcodes.length + 1 ) {
                throw new IOException( String.format( "%s is not a consistent 10x matrix: shape %s, %d features, %d barcodes, indptr of length %d.",
                        h5Path, java.util.Arrays.toString( shape ), ids.length, barcodes.length, indptr.length ) );
            }

            try ( Writer w = gz( outDir.resolve( "barcodes.tsv.gz" ) ) ) {
                for ( String barcode : barcodes ) {
                    w.write( barcode );
                    w.write( '\n' );
                }
            }
            try ( Writer w = gz( outDir.resolve( "features.tsv.gz" ) ) ) {
                for ( int i = 0; i < ids.length; i++ ) {
                    w.write( ids[i] + "\t" + names[i] + "\t" + types[i] + "\n" );
                }
            }
            try ( Writer w = gz( outDir.resolve( "matrix.mtx.gz" ) ) ) {
                w.write( "%%MatrixMarket matrix coordinate integer general\n" );
                w.write( ids.length + " " + barcodes.length + " " + indptr[barcodes.length] + "\n" );
                int column = 0;
                while ( column < barcodes.length ) {
                    int end = column;
                    while ( end < barcodes.length && ( end == column || indptr[end + 1] - indptr[column] <= BATCH_ENTRIES ) ) {
                        end++;
                    }
                    long start = indptr[column];
                    long stop = indptr[end];
                    if ( stop > start ) {
                        int[] data;
                        int[] indices;
                        try ( H5Dataset d = file.getDataset( group + "/data" ) ) {
                            data = d.slice( start, stop ).toIntegerVector();
                        }
                        try ( H5Dataset d = file.getDataset( group + "/indices" ) ) {
                            indices = d.slice( start, stop ).toIntegerVector();
                        }
                        for ( int c = column; c < end; c++ ) {
                            for ( long k = indptr[c]; k < indptr[c + 1]; k++ ) {
                                int offset = ( int ) ( k - start );
                                w.write( ( indices[offset] + 1 ) + " " + ( c + 1 ) + " " + data[offset] + "\n" );
                            }
                        }
                    }
                    column = end;
                }
            }
        }
    }

    /**
     * Like {@link H5File#exists(String)} but false when an intermediate path component is not a group.
     */
    private static boolean has( H5File file, String path ) {
        try {
            return file.exists( path );
        } catch ( RuntimeException e ) {
            return false;
        }
    }

    private static String[] readStrings( H5File file, String path ) {
        return file.getDataset( path ).toStringVector();
    }

    private static String[] filled( int n ) {
        String[] result = new String[n];
        java.util.Arrays.fill( result, GENE_EXPRESSION );
        return result;
    }

    private static Writer gz( Path path ) throws IOException {
        return new BufferedWriter( new OutputStreamWriter( new GZIPOutputStream( Files.newOutputStream( path ) ), StandardCharsets.UTF_8 ) );
    }

    private TenXH5ToMex() {
    }
}
