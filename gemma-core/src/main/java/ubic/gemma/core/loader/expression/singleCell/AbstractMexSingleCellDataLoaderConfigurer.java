package ubic.gemma.core.loader.expression.singleCell;

import no.uib.cipr.matrix.io.MatrixInfo;
import no.uib.cipr.matrix.io.MatrixSize;
import no.uib.cipr.matrix.io.MatrixVectorReader;
import org.apache.commons.io.file.PathUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.util.Assert;
import ubic.gemma.core.loader.expression.singleCell.transform.SingleCell10xMexFilter;
import ubic.gemma.core.loader.expression.singleCell.transform.SingleCellDataTransformationFactory;

import org.springframework.lang.Nullable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static ubic.gemma.core.loader.util.MatrixMarketUtils.getColumnSums;
import static ubic.gemma.core.loader.util.MatrixMarketUtils.readMatrixMarketFromPath;
import static ubic.gemma.core.util.concurrent.FutureUtils.parallelMapRange;

public abstract class AbstractMexSingleCellDataLoaderConfigurer implements SingleCellDataLoaderConfigurer<MexSingleCellDataLoader> {

    protected final Log log = LogFactory.getLog( getClass() );

    @Nullable
    private final SingleCellDataTransformationFactory singleCellDataTransformationFactory;

    protected AbstractMexSingleCellDataLoaderConfigurer( @Nullable SingleCellDataTransformationFactory singleCellDataTransformationFactory ) {
        this.singleCellDataTransformationFactory = singleCellDataTransformationFactory;
    }

    @Override
    public MexSingleCellDataLoader configureLoader( SingleCellDataLoaderConfig config ) {
        List<String> sampleNames = getSampleNames();
        List<Path> sampleDirs = getSampleDirs();

        // not all samples might be used, so these arrays keep track of the used ones
        List<String> usedSampleNames = new ArrayList<>();
        List<Path> usedSampleDirs = new ArrayList<>();
        List<Path> barcodeFiles = new ArrayList<>();
        List<Path> genesFiles = new ArrayList<>();
        List<Path> matrixFiles = new ArrayList<>();

        for ( int i = 0; i < sampleDirs.size(); i++ ) {
            String sampleName = sampleNames.get( i );
            Path sampleDir = sampleDirs.get( i );
            if ( !Files.exists( sampleDir ) ) {
                String m2 = "Sample directory " + sampleDir + " for " + sampleName + " does not exist.";
                if ( config.isIgnoreSamplesLackingData() ) {
                    log.warn( m2 );
                    continue;
                } else {
                    throw new IllegalStateException( m2 + " You can set ignoreSamplesLackingData to ignore this error." );
                }
            }
            Path mexDir = resolveMexDir( sampleDir );
            if ( mexDir != null ) {
                if ( !mexDir.equals( sampleDir ) ) {
                    log.info( sampleName + ": found MEX files under the " + sampleDir.relativize( mexDir ) + " subdirectory of " + sampleDir + "." );
                }
                usedSampleNames.add( sampleName );
                usedSampleDirs.add( mexDir );
                barcodeFiles.add( mexDir.resolve( "barcodes.tsv.gz" ) );
                genesFiles.add( mexDir.resolve( "features.tsv.gz" ) );
                matrixFiles.add( mexDir.resolve( "matrix.mtx.gz" ) );
            } else {
                String m2 = "Expected MEX files are missing in " + sampleDir + ".";
                if ( config.isIgnoreSamplesLackingData() ) {
                    log.warn( m2 );
                } else {
                    throw new IllegalStateException( m2 + " You can set ignoreSamplesLackingData to ignore this error." );
                }
            }
        }

        MexSingleCellDataLoader loader;
        boolean apply10xFilter;
        if ( config.isIgnoreDataVectors() ) {
            log.warn( "The ignoreDataVectors flag is set in the configuration, will not check if filtering 10x MEX data is necessary." );
            apply10xFilter = false;
        } else {
            if ( config instanceof MexSingleCellDataLoaderConfig ) {
                MexSingleCellDataLoaderConfig mexConfig = ( ( MexSingleCellDataLoaderConfig ) config );
                if ( mexConfig.getApply10xFilter() != null ) {
                    apply10xFilter = mexConfig.getApply10xFilter();
                } else {
                    apply10xFilter = detectUnfiltered10xData( usedSampleNames, usedSampleDirs );
                }
            } else {
                apply10xFilter = detectUnfiltered10xData( usedSampleNames, usedSampleDirs );
            }
        }
        if ( apply10xFilter ) {
            loader = createFiltered10xMexLoader( usedSampleNames, usedSampleDirs, config );
        } else {
            loader = new MexSingleCellDataLoader( usedSampleNames, barcodeFiles, genesFiles, matrixFiles );
        }

        if ( config.isIgnoreDataVectors() ) {
            loader.setIgnoreDataVectors( true );
        }

        if ( config.getDiscardEmptyCells() != null ) {
            loader.setDiscardEmptyCells( config.getDiscardEmptyCells() );
        }

        if ( config instanceof MexSingleCellDataLoaderConfig ) {
            MexSingleCellDataLoaderConfig mexConfig = ( MexSingleCellDataLoaderConfig ) config;
            loader.setAllowMappingDesignElementsToGeneSymbols( mexConfig.isAllowMappingDesignElementsToGeneSymbols() );
            loader.setUseDoublePrecision( ( mexConfig.isUseDoublePrecision() ) );
        }

        return loader;
    }

    protected abstract List<String> getSampleNames();

    protected abstract List<Path> getSampleDirs();

    /**
     * Subdirectories, relative to a sample directory, where the MEX triplet may live.
     * <p>
     * The first entry is the sample directory itself, which is the layout Gemma produces when it downloads MEX
     * files from GEO (and thus the layout the automatic processing pipeline relies on). The remaining entries
     * cover raw 10x Cell Ranger output, where the triplet is nested under {@code outs/filtered_feature_bc_matrix}
     * (or the raw / un-wrapped variants). Candidates are probed in order, so the pre-existing flat layout always
     * wins and filtered output is preferred over raw.
     */
    private static final String[] MEX_SUBDIRECTORIES = {
            "",
            "outs/filtered_feature_bc_matrix",
            "filtered_feature_bc_matrix",
            "outs/raw_feature_bc_matrix",
            "raw_feature_bc_matrix"
    };

    /**
     * Locate the directory that actually holds the MEX triplet ({@code barcodes.tsv.gz}, {@code features.tsv.gz}
     * and {@code matrix.mtx.gz}) for a sample.
     * <p>
     * The triplet has historically been expected directly under {@code sampleDir}, which holds for MEX data that
     * Gemma lays out itself. Raw 10x Cell Ranger output instead nests the triplet under
     * {@code outs/filtered_feature_bc_matrix}, so the known Cell Ranger conventions are probed as a fallback.
     *
     * @return the directory containing the triplet, or {@code null} if none of the candidates has all three files
     */
    @Nullable
    private Path resolveMexDir( Path sampleDir ) {
        for ( String subdirectory : MEX_SUBDIRECTORIES ) {
            Path candidate = subdirectory.isEmpty() ? sampleDir : sampleDir.resolve( subdirectory );
            if ( Files.exists( candidate.resolve( "barcodes.tsv.gz" ) )
                    && Files.exists( candidate.resolve( "features.tsv.gz" ) )
                    && Files.exists( candidate.resolve( "matrix.mtx.gz" ) ) ) {
                return candidate;
            }
        }
        return null;
    }

    private boolean detectUnfiltered10xData( List<String> sampleNames, List<Path> sampleDirs ) {
        for ( int i = 0; i < sampleNames.size(); i++ ) {
            String sampleName = sampleNames.get( i );
            if ( detectUnfiltered10xData( sampleName, sampleDirs.get( i ) ) ) {
                return true;
            }
        }
        return false;
    }

    /**
     * Detect if the data is unfiltered 10x MEX data.
     */
    private boolean detectUnfiltered10xData( String sampleName, Path sampleDir ) {
        return detect10x( sampleName, sampleDir ) && detectUnfiltered( sampleName, sampleDir );
    }

    /**
     * Detect if a MEX dataset is using the 10x Chromium Sequencing platform.
     */
    protected boolean detect10x( String sampleName, Path sampleDir ) {
        Path mexFile = sampleDir.resolve( "matrix.mtx.gz" );
        if ( !Files.exists( mexFile ) ) {
            log.warn( sampleName + ": " + mexFile + " does not exist, cannot use it to check if the data is from a 10x Chromium Sequencing platform." );
            return false;
        }
        return TenXCellRangerUtils.detect10xFromMexFile( mexFile );
    }

    /**
     * UMI total below which a barcode is treated as an empty droplet, the floor EmptyDrops starts from.
     */
    static final double EMPTY_DROPLET_UMI_FLOOR = 500;

    /**
     * Share of barcodes under {@link #EMPTY_DROPLET_UMI_FLOOR} at or above which a sample counts as unfiltered.
     * <p>
     * Provisional. GSE247339 (unfiltered, 41 samples) ranges from 0.44 to 0.85 (median 0.67); the other GEO MEX
     * studies checked so far are at most 0.005. Filtered low-depth data (e.g. snRNA) has not been measured.
     */
    static final double UNFILTERED_UMI_SHARE_CUTOFF = 0.2;

    /**
     * A sample is only unfiltered if its lowest barcode has fewer UMIs than this. A raw matrix keeps barcodes with
     * almost no UMIs; a cell-called one has a floor, even when its cells are shallow (filtered low-depth samples in
     * Gemma have a minimum of 54 or more, raw ones 0 to 49 apart from two at 63 and 89).
     */
    static final double UNFILTERED_MINIMUM_UMI_CEILING = 50;

    /**
     * Detect if a MEX dataset is unfiltered, from its matrix alone.
     */
    protected boolean detectUnfiltered( String sampleName, Path sampleDir ) {
        return decideUnfiltered( sampleName, sampleDir, null );
    }

    /**
     * Decide whether a sample is unfiltered.
     * <p>
     * The matrix decides: the share of barcodes under {@link #EMPTY_DROPLET_UMI_FLOOR} UMIs is compared with
     * {@link #UNFILTERED_UMI_SHARE_CUTOFF}. The description is a secondary hint, used only when the matrix cannot
     * be read, and when the two disagree both are logged and the matrix wins. The decision, the signal that made it
     * and the UMI share are logged for every sample so a later audit does not have to infer them.
     *
     * @param descriptionSaysUnfiltered what the sample's description says (true unfiltered, false filtered), or null
     *                                  when it says neither or there is no description
     */
    protected final boolean decideUnfiltered( String sampleName, Path sampleDir, @Nullable Boolean descriptionSaysUnfiltered ) {
        if ( !hasTenXBarcodes( sampleDir ) ) {
            log.info( sampleName + ": 10x filter decision unfiltered=false signal=barcode-format, the barcodes do not look like 10x"
                    + " (14 to 16 bases, optional -N suffix); not applying the 10x filter automatically. -mex10xFilter still forces it." );
            return false;
        }
        Path matrixFile = sampleDir.resolve( "matrix.mtx.gz" );
        Double share = null;
        double minimumUmi = Double.NaN;
        if ( Files.exists( matrixFile ) ) {
            try {
                double[] totals = getColumnSums( matrixFile, geneExpressionRows( sampleDir ) );
                share = shareBelowUmiFloor( totals );
                minimumUmi = totals.length == 0 ? 0 : Arrays.stream( totals ).min().getAsDouble();
            } catch ( IOException e ) {
                if ( descriptionSaysUnfiltered == null ) {
                    throw new RuntimeException( "Failed to read " + matrixFile + ": " + ExceptionUtils.getRootCauseMessage( e ), e );
                }
                log.warn( sampleName + ": failed to read " + matrixFile + ", will rely on the description: " + ExceptionUtils.getRootCauseMessage( e ) );
            }
        } else if ( descriptionSaysUnfiltered == null ) {
            throw new RuntimeException( "Failed to read " + matrixFile + ": no such file." );
        }
        if ( share == null ) {
            log.info( sampleName + ": 10x filter decision unfiltered=" + descriptionSaysUnfiltered + " signal=description umiShareBelow" + ( int ) EMPTY_DROPLET_UMI_FLOOR + "=unavailable" );
            return descriptionSaysUnfiltered;
        }
        boolean unfiltered = share >= UNFILTERED_UMI_SHARE_CUTOFF && minimumUmi < UNFILTERED_MINIMUM_UMI_CEILING;
        if ( descriptionSaysUnfiltered != null && descriptionSaysUnfiltered != unfiltered ) {
            log.warn( String.format( "%s: the description says %s but %.1f%% of barcodes have under %d UMIs; following the matrix.",
                    sampleName, descriptionSaysUnfiltered ? "unfiltered" : "filtered", share * 100, ( int ) EMPTY_DROPLET_UMI_FLOOR ) );
        }
        log.info( String.format( "%s: 10x filter decision unfiltered=%s signal=umi-distribution description=%s umiShareBelow%d=%.4f cutoff=%.2f minimumUmi=%.0f ceiling=%.0f",
                sampleName, unfiltered, descriptionSaysUnfiltered == null ? "silent" : descriptionSaysUnfiltered ? "unfiltered" : "filtered",
                ( int ) EMPTY_DROPLET_UMI_FLOOR, share, UNFILTERED_UMI_SHARE_CUTOFF, minimumUmi, UNFILTERED_MINIMUM_UMI_CEILING ) );
        return unfiltered;
    }

    /**
     * A barcode as 10x writes it: 14 (v1) or 16 bases with an optional gem-group suffix, possibly after a sample
     * prefix separated by a non-base character.
     */
    private static final java.util.regex.Pattern TENX_BARCODE = java.util.regex.Pattern.compile( "(?:^|[^ACGTN])[ACGTN]{14,16}(?:-\\d+)?$" );

    /**
     * Whether the first barcodes of a sample look like 10x barcodes. When there is no barcodes file to read, this is
     * true: the sample is then judged as it was before this check.
     */
    static boolean hasTenXBarcodes( Path sampleDir ) {
        Path file = sampleDir.resolve( "barcodes.tsv.gz" );
        if ( !Files.exists( file ) ) {
            file = sampleDir.resolve( "barcodes.tsv" );
        }
        if ( !Files.exists( file ) ) {
            return true;
        }
        try ( java.io.BufferedReader reader = new java.io.BufferedReader( new java.io.InputStreamReader(
                file.toString().endsWith( ".gz" ) ? new java.util.zip.GZIPInputStream( Files.newInputStream( file ) ) : Files.newInputStream( file ),
                java.nio.charset.StandardCharsets.UTF_8 ) ) ) {
            int seen = 0;
            String line;
            while ( seen < 1000 && ( line = reader.readLine() ) != null ) {
                String barcode = line.split( "\\t", 2 )[0].trim().toUpperCase();
                if ( barcode.isEmpty() ) {
                    continue;
                }
                if ( !TENX_BARCODE.matcher( barcode ).find() ) {
                    return false;
                }
                seen++;
            }
            return true;
        } catch ( IOException e ) {
            return true;
        }
    }

    /**
     * Rows of the matrix that count towards a barcode's UMI total: those whose features file names the type
     * "Gene Expression", or all rows when there is no type column (version 2 files) or the file cannot be read.
     * Guide, antibody, TCR and other feature-barcode rows are left out.
     */
    static java.util.function.IntPredicate geneExpressionRows( Path sampleDir ) {
        Path file = sampleDir.resolve( "features.tsv.gz" );
        if ( !Files.exists( file ) ) {
            file = sampleDir.resolve( "features.tsv" );
        }
        if ( !Files.exists( file ) ) {
            return row -> true;
        }
        java.util.BitSet excluded = new java.util.BitSet();
        try ( java.io.BufferedReader reader = new java.io.BufferedReader( new java.io.InputStreamReader(
                file.toString().endsWith( ".gz" ) ? new java.util.zip.GZIPInputStream( Files.newInputStream( file ) ) : Files.newInputStream( file ),
                java.nio.charset.StandardCharsets.UTF_8 ) ) ) {
            String line;
            int row = 0;
            while ( ( line = reader.readLine() ) != null ) {
                String[] f = line.split( "\\t" );
                if ( f.length >= 3 && !f[2].trim().isEmpty() && !f[2].trim().equalsIgnoreCase( "Gene Expression" ) ) {
                    excluded.set( row );
                }
                row++;
            }
        } catch ( IOException e ) {
            return row -> true;
        }
        return row -> !excluded.get( row );
    }

    /**
     * Share of the matrix's barcodes (columns) whose UMI total is under {@link #EMPTY_DROPLET_UMI_FLOOR}, counting
     * barcodes with no entries.
     */
    static double fractionOfBarcodesBelowUmiFloor( Path matrixFile ) throws IOException {
        return shareBelowUmiFloor( getColumnSums( matrixFile, geneExpressionRows( matrixFile.getParent() ) ) );
    }

    private static double shareBelowUmiFloor( double[] totals ) {
        if ( totals.length == 0 ) {
            return 0;
        }
        int below = 0;
        for ( double t : totals ) {
            if ( t < EMPTY_DROPLET_UMI_FLOOR ) {
                below++;
            }
        }
        return ( double ) below / totals.length;
    }

    /**
     * Detect the genome used by a 10x dataset.
     */
    protected abstract String detect10xGenome( String sampleName, Path sampleDir );

    /**
     * Detect the chemistry used by a 10x dataset.
     */
    @Nullable
    protected abstract String detect10xChemistry( String sampleName, Path sampleDir );

    /**
     * Create a MEX loader with filtered data.
     */
    private MexSingleCellDataLoader createFiltered10xMexLoader( List<String> usedSampleNames, List<Path> sampleDirs, SingleCellDataLoaderConfig config ) {
        Assert.notNull( singleCellDataTransformationFactory, "A single-cell data transformation factory must be set to apply the 10x filter." );
        List<Path> filteredBarcodeFiles = new ArrayList<>( usedSampleNames.size() );
        List<Path> filteredGenesFiles = new ArrayList<>( usedSampleNames.size() );
        List<Path> filteredMatrixFiles = new ArrayList<>( usedSampleNames.size() );
        List<Path> sampleDirsToCleanup = Collections.synchronizedList( new ArrayList<>( usedSampleNames.size() ) );

        try {
            if ( config.getTransformExecutor() != null ) {
                List<Path> filteredSampleDirs = parallelMapRange( i -> {
                    String sampleName = usedSampleNames.get( i );
                    Path sampleDir = sampleDirs.get( i );
                    try {
                        return filter10xSample( singleCellDataTransformationFactory, sampleName, sampleDir,
                                sampleDirsToCleanup, config );
                    } catch ( IOException e ) {
                        throw new RuntimeException( e );
                    }
                }, 0, usedSampleNames.size(), config.getTransformExecutor(), true );
                for ( Path filteredSampleDir : filteredSampleDirs ) {
                    filteredBarcodeFiles.add( filteredSampleDir.resolve( "barcodes.tsv.gz" ) );
                    filteredGenesFiles.add( filteredSampleDir.resolve( "features.tsv.gz" ) );
                    filteredMatrixFiles.add( filteredSampleDir.resolve( "matrix.mtx.gz" ) );
                }
            } else {
                log.warn( "Transforming 10x single-cell data serially, you should specify executor to speed up the process (i.e. by passing -transformThreads/--transform-threads from the CLI)." );
                for ( int i = 0; i < sampleDirs.size(); i++ ) {
                    String sampleName = usedSampleNames.get( i );
                    Path sampleDir = sampleDirs.get( i );
                    Path filteredSampleDir = filter10xSample( singleCellDataTransformationFactory, sampleName, sampleDir,
                            sampleDirsToCleanup, config );
                    filteredBarcodeFiles.add( filteredSampleDir.resolve( "barcodes.tsv.gz" ) );
                    filteredGenesFiles.add( filteredSampleDir.resolve( "features.tsv.gz" ) );
                    filteredMatrixFiles.add( filteredSampleDir.resolve( "matrix.mtx.gz" ) );
                }
            }
        } catch ( Exception e ) {
            try {
                cleanupFiltered10xMexData( sampleDirsToCleanup );
            } catch ( IOException ex ) {
                e.addSuppressed( ex );
            }
            throw new RuntimeException( e );
        }

        return new MexSingleCellDataLoader( usedSampleNames, filteredBarcodeFiles, filteredGenesFiles, filteredMatrixFiles ) {
            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    cleanupFiltered10xMexData( sampleDirsToCleanup );
                }
            }
        };
    }

    private Path filter10xSample( SingleCellDataTransformationFactory singleCellDataTransformationFactory, String sampleName, Path sampleDir, List<Path> sampleDirsToCleanup, SingleCellDataLoaderConfig config ) throws IOException {
        Path filteredSampleDir;
        if ( ( config instanceof MexSingleCellDataLoaderConfig && Boolean.TRUE.equals( ( ( MexSingleCellDataLoaderConfig ) config ).getApply10xFilter() ) )
                || detectUnfiltered10xData( sampleName, sampleDir ) ) {
            SingleCell10xMexFilter filter = singleCellDataTransformationFactory.getTransformation( SingleCell10xMexFilter.class );
            filter.setInputFile( sampleDir, SingleCellDataType.MEX );
            filteredSampleDir = Files.createTempDirectory( sampleDir.getFileName().toString() );
            try {
                filter.setOutputFile( filteredSampleDir, SingleCellDataType.MEX );
            } finally {
                sampleDirsToCleanup.add( filteredSampleDir );
            }
            filter.setGenome( detect10xGenome( sampleName, sampleDir ) );
            String chemistry;
            if ( config instanceof MexSingleCellDataLoaderConfig ) {
                if ( ( ( MexSingleCellDataLoaderConfig ) config ).getUse10xChemistry() != null ) {
                    chemistry = ( ( MexSingleCellDataLoaderConfig ) config ).getUse10xChemistry();
                } else {
                    chemistry = detect10xChemistry( sampleName, sampleDir );
                }
            } else {
                chemistry = detect10xChemistry( sampleName, sampleDir );
            }
            filter.setChemistry( chemistry );
            filter.perform();
        } else {
            log.info( sampleDir + " does not appear to be unfiltered 10x data, using as-is." );
            filteredSampleDir = sampleDir;
        }
        return filteredSampleDir;
    }

    /**
     * Remove filtered MEX data.
     * <p>
     * The {@code filteredSampleDirs} list may be a {@link Collections#synchronizedList synchronized list} that is still
     * being mutated by parallel worker threads when this method is called from the catch handler in
     * {@link #createFiltered10xMexLoader(List, List, SingleCellDataLoaderConfig)}. Snapshot it under explicit
     * synchronization (per {@link Collections#synchronizedList} javadoc) before iterating to avoid
     * {@link java.util.ConcurrentModificationException}.
     */
    private void cleanupFiltered10xMexData( List<Path> filteredSampleDirs ) throws IOException {
        List<Path> snapshot;
        synchronized ( filteredSampleDirs ) {
            snapshot = new ArrayList<>( filteredSampleDirs );
        }
        IOException firstException = null;
        for ( Path filteredSampleDir : snapshot ) {
            try {
                PathUtils.delete( filteredSampleDir );
            } catch ( IOException e ) {
                if ( firstException == null ) {
                    firstException = e;
                } else {
                    firstException.addSuppressed( e );
                }
            }
        }
        if ( firstException != null ) {
            throw firstException;
        }
    }
}
