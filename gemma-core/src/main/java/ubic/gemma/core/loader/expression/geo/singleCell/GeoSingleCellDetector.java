package ubic.gemma.core.loader.expression.geo.singleCell;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.Strings;
import org.springframework.util.Assert;
import ubic.gemma.core.loader.entrez.EntrezException;
import ubic.gemma.core.loader.expression.cellxgene.CellXGeneFetcher;
import ubic.gemma.core.loader.expression.cellxgene.CellXGeneUtils;
import ubic.gemma.core.loader.expression.cellxgene.FileType;
import ubic.gemma.core.loader.expression.cellxgene.model.CollectionMetadata;
import ubic.gemma.core.loader.expression.cellxgene.model.DatasetAsset;
import ubic.gemma.core.loader.expression.cellxgene.model.DatasetMetadata;
import ubic.gemma.core.loader.expression.cellxgene.model.OntologyTerm;
import ubic.gemma.core.loader.expression.geo.GeoLibrarySource;
import ubic.gemma.core.loader.expression.geo.model.GeoData;
import ubic.gemma.core.loader.expression.geo.model.GeoLibraryStrategy;
import ubic.gemma.core.loader.expression.geo.model.GeoSample;
import ubic.gemma.core.loader.expression.geo.model.GeoSeries;
import ubic.gemma.core.loader.expression.singleCell.SingleCellDataLoader;
import ubic.gemma.core.loader.expression.singleCell.SingleCellDataLoaderConfig;
import ubic.gemma.core.loader.expression.singleCell.SingleCellDataType;
import ubic.gemma.core.loader.expression.singleCell.transform.SingleCellDataTransformationFactory;
import ubic.gemma.core.loader.expression.singleCell.transform.SingleCellDataTransformationFactoryImpl;
import ubic.gemma.core.loader.expression.sra.SraFetcher;
import ubic.gemma.core.loader.expression.sra.model.SraExperiment;
import ubic.gemma.core.loader.expression.sra.model.SraExperimentPackage;
import ubic.gemma.core.loader.expression.sra.model.SraExperimentPackageSet;
import ubic.gemma.core.loader.util.ftp.FTPClientFactory;
import ubic.gemma.core.loader.util.mapper.BioAssayMapper;
import ubic.gemma.core.util.ProgressReporterFactory;
import ubic.gemma.core.util.SimpleRetryPolicy;
import ubic.gemma.core.util.concurrent.Executors;

import org.springframework.lang.Nullable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

import static ubic.gemma.core.loader.expression.geo.singleCell.MexDetector.*;

/**
 * This is the main single-cell data detector that delegates to other more specific detectors.
 * <p>
 * Samples can be loaded in parallel when retrieving a GEO series with {@link #downloadSingleCellData(GeoSeries)}. The
 * number of threads used is controlled by {@link #setNumberOfFetchThreads(int)} and defaults to 4.
 *
 * @author poirigui
 */
@Slf4j
public class GeoSingleCellDetector implements SingleCellDetector, ArchiveBasedSingleCellDetector, SeriesAwareSingleCellDetector, AutoCloseable {


    /**
     * Default number of threads to use for fetching data.
     */
    public static final int DEFAULT_NUMBER_OF_FETCH_THREADS = 4;

    /**
     * Keywords to look for to determine if a sample is single-nuclei.
     */
    private static final String[] SINGLE_NUCLEI_KEYWORDS = { "nuclei", "snRNA" };

    /**
     * Keywords in the extraction protocol that suggests the sample is single-nuclei.
     */
    private static final String[] SINGLE_NUCLEI_EXTRACTION_KEYWORD = new String[] { "nuclei", "frozen", "thaw" };

    /**
     * Keywords to look for to determine if a sample is single-cell.
     * <p>
     * In Gemma, we consider single-nuclei to be a subset of single-cell, but in practice those two things are
     * different.
     */
    private static final String[] SINGLE_CELL_KEYWORDS = ArrayUtils.addAll( SINGLE_NUCLEI_KEYWORDS, "single-cell", "single cell", "scRNA" );

    private static final String[] SINGLE_CELL_DATA_PROCESSING_KEYWORDS = { "cellranger", "cell ranger", "scanpy", "seurat" };

    private static final BioAssayMapper GEO_BIO_ASSAY_TO_SAMPLE_NAME_MATCHER = new GeoBioAssayMapper();

    private final AnnDataDetector annDataDetector = new AnnDataDetector();
    private final SeuratDiskDetector seuratDiskDetector = new SeuratDiskDetector();
    private final LoomSingleCellDetector loomDetector = new LoomSingleCellDetector();
    private final MexDetector mexDetector = new MexDetector();
    private final SingleCellDetector[] detectors = new SingleCellDetector[] { annDataDetector, seuratDiskDetector, mexDetector, loomDetector };

    @Nullable
    private ExecutorService executor;

    @Nullable
    private SraFetcher sraFetcher;

    @Nullable
    private CellXGeneFetcher cellXGeneFetcher;
    @Nullable
    private Set<String> cellXGeneAssays;

    private int numberOfFetchThreads = DEFAULT_NUMBER_OF_FETCH_THREADS;
    private Path downloadDirectory;

    @Override
    public void close() {
        if ( executor != null ) {
            executor.shutdown();
        }
    }

    /**
     * Number of threads to use for downloading single-cell data.
     */
    public void setNumberOfFetchThreads( int numberOfFetchThreads ) {
        Assert.isNull( executor, "The fetch thread pool is already initialized, it's too late to change the number of threads." );
        this.numberOfFetchThreads = numberOfFetchThreads;
    }

    /**
     * Set the {@link org.apache.commons.net.ftp.FTPClient} factory used to create FTP connection to retrieve
     * supplementary materials.
     */
    public void setFTPClientFactory( FTPClientFactory factory ) {
        for ( SingleCellDetector detector : detectors ) {
            if ( detector instanceof AbstractSingleCellDetector ) {
                ( ( AbstractSingleCellDetector ) detector ).setFTPClientFactory( factory );
            }
        }
    }

    /**
     * Directory where single-cell data is downloaded.
     * <p>
     * Data are organized by GEO series or GEO series accessions.
     * <p>
     * For AnnData, Seurat Disk and Loom:
     * <ul>
     * <li>{downloadDir}/{geoSeriesAccession}.h5ad</li>
     * <li>{downloadDir}/{geoSeriesAccession}.h5Seurat</li>
     * <li>{downloadDir}/{geoSeriesAccession}.loom</li>
     * </ul>
     * MEX data is organized in a subdirectory named after the GEO series accession:
     * <ul>
     * <li>{downloadDir}/{geoSampleAccession}/barcodes.tsv.gz</li>
     * <li>{downloadDir}/{geoSampleAccession}/features.tsv.gz</li>
     * <li>{downloadDir}/{geoSampleAccession}/matrix.mtx.gz</li>
     * </ul>
     * Downloading Loom at the sample-level is not supported yet.
     */
    @Override
    public void setDownloadDirectory( Path dir ) {
        this.downloadDirectory = dir;
        for ( SingleCellDetector detector : detectors ) {
            detector.setDownloadDirectory( dir );
        }
    }

    @Override
    public void setRetryPolicy( SimpleRetryPolicy retryPolicy ) {
        for ( SingleCellDetector detector : this.detectors ) {
            detector.setRetryPolicy( retryPolicy );
        }
    }

    @Override
    public void setProgressReporterFactory( ProgressReporterFactory progressReporterFactory ) {
        for ( SingleCellDetector detector : this.detectors ) {
            detector.setProgressReporterFactory( progressReporterFactory );
        }
    }

    /**
     * Set the suffixes to use to detect MEX metadata.
     */
    public void setMexFileSuffixes( String barcodes, String features, String matrix ) {
        mexDetector.setBarcodesFileSuffix( barcodes );
        if ( barcodes.equals( DEFAULT_BARCODES_FILE_SUFFIX ) ) {
            mexDetector.setBarcodeMetadataFileSuffix( DEFAULT_BARCODE_METADATA_FILE_SUFFIX );
        } else {
            log.warn( "Disabling detection of barcode_metadata.tsv since custom suffixes are used for detecting MEX barcodes files." );
            mexDetector.setBarcodeMetadataFileSuffix( null );
        }
        mexDetector.setFeaturesFileSuffix( features );
        if ( features.equals( DEFAULT_FEATURES_FILE_SUFFIX ) ) {
            mexDetector.setGenesFileSuffix( DEFAULT_GENES_FILE_SUFFIX );
        } else {
            log.warn( "Disabling detection of old-style genes.tsv since custom suffixes are used for detecting MEX features files." );
            mexDetector.setGenesFileSuffix( null );
        }
        mexDetector.setMatrixFileSuffix( matrix );
    }

    public void resetMexFileSuffixes() {
        mexDetector.setBarcodesFileSuffix( DEFAULT_BARCODES_FILE_SUFFIX );
        mexDetector.setBarcodeMetadataFileSuffix( DEFAULT_BARCODE_METADATA_FILE_SUFFIX );
        mexDetector.setFeaturesFileSuffix( DEFAULT_FEATURES_FILE_SUFFIX );
        mexDetector.setGenesFileSuffix( DEFAULT_GENES_FILE_SUFFIX );
        mexDetector.setMatrixFileSuffix( DEFAULT_MATRIX_FILE_SUFFIX );
    }

    @Override
    public void setMaxEntrySizeInArchiveToSkip( long maxNumberOfEntriesToSkip ) {
        for ( SingleCellDetector detector : detectors ) {
            if ( detector instanceof ArchiveBasedSingleCellDetector ) {
                ( ( ArchiveBasedSingleCellDetector ) detector ).setMaxEntrySizeInArchiveToSkip( maxNumberOfEntriesToSkip );
            }
        }
    }

    @Override
    public void setMaxNumberOfEntriesToSkip( long maxNumberOfEntriesToSkip ) {
        for ( SingleCellDetector detector : detectors ) {
            if ( detector instanceof ArchiveBasedSingleCellDetector ) {
                ( ( ArchiveBasedSingleCellDetector ) detector ).setMaxNumberOfEntriesToSkip( maxNumberOfEntriesToSkip );
            }
        }
    }

    /**
     * Set the {@link SraFetcher} used to fetch SRA metadata.
     */
    public void setSraFetcher( @Nullable SraFetcher sraFetcher ) {
        this.sraFetcher = sraFetcher;
    }

    public void setCellXGeneFetcher( @Nullable CellXGeneFetcher cellXGeneFetcher ) {
        this.cellXGeneFetcher = cellXGeneFetcher;
    }

    /**
     * Set the list of "supported" CELLxGENE gene expression assays.
     * <p>
     * If {@code null}, default to {@link CellXGeneUtils#isGeneExpressionAssay(OntologyTerm)}.
     */
    public void setCellXGeneAssays( @Nullable Set<String> cellXGeneAssays ) {
        this.cellXGeneAssays = cellXGeneAssays;
    }

    public void setSingleCellDataTransformationFactory( @Nullable SingleCellDataTransformationFactory singleCellDataTransformationFactory ) {
        mexDetector.setSingleCellDataTransformationFactory( singleCellDataTransformationFactory );
        annDataDetector.setSingleCellDataTransformationFactory( singleCellDataTransformationFactory );
    }

    /**
     * Detects if a GEO series has single-cell data either at the series-level or in individual samples.
     */
    @Override
    public boolean hasSingleCellData( GeoSeries series ) {
        boolean hasSingleCellDataInSeries = hasSingleCellDataInSeries( series );

        // don't bother checking if none of the sample is single-cell
        if ( series.getSamples().stream().noneMatch( s -> isSingleCell( s, hasSingleCellDataInSeries ) ) ) {
            Map<String, Long> samplesBreakdown = series.getSamples().stream()
                    .collect( Collectors.groupingBy( s -> s.getLibSource() + " " + s.getLibStrategy(), Collectors.counting() ) );
            log.warn( series.getGeoAccession() + ": None of the samples are single-cell transcriptomics: " + samplesBreakdown );
            return false;
        }

        // check for single-cell data at the series-level
        for ( SingleCellDetector detector : detectors ) {
            if ( detector.hasSingleCellData( series ) ) {
                return true;
            }
        }

        // check for single-cell data at sample-level
        Set<String> singleCellSamplesWithoutData = new HashSet<>();
        try {
            for ( GeoSample sample : series.getSamples() ) {
                if ( isSingleCell( sample, hasSingleCellDataInSeries ) ) {
                    if ( mexDetector.hasSingleCellData( series, sample ) || loomDetector.hasSingleCellData( sample ) ) {
                        return true;
                    } else {
                        singleCellSamplesWithoutData.add( sample.getGeoAccession() );
                    }
                }
            }
        } finally {
            if ( !singleCellSamplesWithoutData.isEmpty() ) {
                log.warn( String.format( "%s: The following samples are single-cell but do not have any supported single-cell data: %s",
                        series.getGeoAccession(), singleCellSamplesWithoutData.stream().sorted().collect( Collectors.joining( ", " ) ) ) );
            }
        }

        return false;
    }

    @Override
    public boolean hasSingleCellData( GeoSample sample ) {
        if ( !isSingleCell( sample, false ) )
            return false; // don't bother checking
        for ( SingleCellDetector detector : detectors ) {
            if ( detector.hasSingleCellData( sample ) ) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean hasSingleCellData( GeoSeries series, GeoSample sample ) {
        boolean hasSingleCellDataInSeries = hasSingleCellDataInSeries( series );
        if ( !isSingleCell( sample, hasSingleCellDataInSeries ) )
            return false; // don't bother checking
        for ( SingleCellDetector detector : detectors ) {
            if ( detector instanceof SeriesAwareSingleCellDetector ) {
                if ( ( ( SeriesAwareSingleCellDetector ) detector ).hasSingleCellData( series, sample ) ) {
                    return true;
                }
            } else {
                if ( detector.hasSingleCellData( sample ) ) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Determine the type of single-cell data a GEO series contains.
     */
    public SingleCellDataType getSingleCellDataType( GeoSeries series ) throws NoSingleCellDataFoundException {
        if ( annDataDetector.hasSingleCellData( series ) ) {
            return SingleCellDataType.ANNDATA;
        } else if ( seuratDiskDetector.hasSingleCellData( series ) ) {
            return SingleCellDataType.SEURAT_DISK;
        } else if ( loomDetector.hasSingleCellData( series ) ) {
            return SingleCellDataType.LOOM;
        } else if ( mexDetector.hasSingleCellData( series ) ) {
            return SingleCellDataType.MEX;
        } else {
            for ( GeoSample sample : series.getSamples() ) {
                // at this point, we already rejected the presence of single-cell data in the series
                if ( isSingleCell( sample, false ) ) {
                    if ( mexDetector.hasSingleCellData( series, sample ) ) {
                        return SingleCellDataType.MEX;
                    } else if ( loomDetector.hasSingleCellData( sample ) ) {
                        return SingleCellDataType.LOOM;
                    }
                }
            }
        }
        throw new NoSingleCellDataFoundException( "No single-cell data was found for " + series.getGeoAccession() + "." );
    }

    /**
     * Obtain all single-cell data types a GEO series contains.
     */
    public Set<SingleCellDataType> getAllSingleCellDataTypes( GeoSeries series ) {
        Set<SingleCellDataType> result = new HashSet<>();
        if ( annDataDetector.hasSingleCellData( series ) ) {
            result.add( SingleCellDataType.ANNDATA );
        }
        if ( seuratDiskDetector.hasSingleCellData( series ) ) {
            result.add( SingleCellDataType.SEURAT_DISK );
        }
        if ( loomDetector.hasSingleCellData( series ) ) {
            result.add( SingleCellDataType.LOOM );
        }
        if ( mexDetector.hasSingleCellData( series ) ) {
            result.add( SingleCellDataType.MEX );
        }
        boolean hasSingleCellDataInSeries = !result.isEmpty();
        for ( GeoSample sample : series.getSamples() ) {
            if ( isSingleCell( sample, hasSingleCellDataInSeries ) ) {
                if ( loomDetector.hasSingleCellData( sample ) ) {
                    result.add( SingleCellDataType.LOOM );
                }
                if ( mexDetector.hasSingleCellData( sample ) ) {
                    result.add( SingleCellDataType.MEX );
                }
                break;
            }
        }
        return result;
    }

    /**
     * Download single-cell data from a GEO series to disk.
     * <p>
     * This has to be done prior to {@link #getSingleCellDataLoader(GeoSeries, SingleCellDataLoaderConfig)}.
     *
     * @throws NoSingleCellDataFoundException if no single-cell data is found either at the series level or in individual samples
     * @throws UnsupportedOperationException  if single-cell data is found at the series level
     */
    @Override
    public Path downloadSingleCellData( GeoSeries series ) throws NoSingleCellDataFoundException, IOException {
        Assert.isTrue( series.getSamples().stream().anyMatch( s -> isSingleCell( s, hasSingleCellDataInSeries( series ) ) ),
                series.getGeoAccession() + " does not have any single-cell sample." );
        for ( SingleCellDetector detector : detectors ) {
            try {
                return detector.downloadSingleCellData( series );
            } catch ( NoSingleCellDataFoundException e ) {
                // ignored, we'll try the next detector
            }
        }

        // data is stored at the sample-level
        // TODO: include Loom files stored at sample-level
        return downloadSamplesInParallel( series, SingleCellDataType.MEX );
    }

    /**
     * Download a specific supplementary file for the given data type.
     * <p>
     * Because a specific file is named, the underlying detectors should never raise
     * {@link NoSingleCellDataFoundException}; if one does anyway it indicates a programming error
     * (the named file truly did not exist) and is surfaced as an {@link IllegalStateException}.
     */
    public void downloadSingleCellData( GeoSeries series, SingleCellDataType dataType, String supplementaryFile ) throws IOException {
        try {
            switch ( dataType ) {
                case ANNDATA:
                    download( () -> annDataDetector.downloadSingleCellData( series, supplementaryFile ) );
                    break;
                case SEURAT_DISK:
                    download( () -> seuratDiskDetector.downloadSingleCellData( series, supplementaryFile ) );
                    break;
                case LOOM:
                    download( () -> loomDetector.downloadSingleCellData( series, supplementaryFile ) );
                    break;
                case MEX:
                    throw new UnsupportedOperationException( "Downloading a specific supplementary file for " + dataType + " is not supported." );
                default:
                    throw new IllegalArgumentException( "Unknown single-cell data type " + dataType );
            }
        } catch ( NoSingleCellDataFoundException e ) {
            // Should not happen: a specific supplementary file was named.
            throw new IllegalStateException( "Named supplementary file was not found for " + dataType + ": " + supplementaryFile, e );
        }
    }

    public void downloadSingleCellData( GeoSeries series, SingleCellDataType dataType ) throws NoSingleCellDataFoundException, IOException {
        switch ( dataType ) {
            case ANNDATA:
                download( () -> annDataDetector.downloadSingleCellData( series ) );
                break;
            case SEURAT_DISK:
                download( () -> seuratDiskDetector.downloadSingleCellData( series ) );
                break;
            case LOOM:
                download( () -> loomDetector.downloadSingleCellData( series ) );
                break;
            case MEX:
                if ( mexDetector.hasSingleCellData( series ) ) {
                    mexDetector.downloadSingleCellData( series );
                } else {
                    downloadSamplesInParallel( series, dataType );
                }
                break;
            default:
                throw new IllegalArgumentException( "Unknown single-cell data type " + dataType );
        }
    }

    /**
     * Download a sample in the context of a series.
     * <p>
     * This is only applicable to MEX and Loom.
     */
    @Override
    public Path downloadSingleCellData( GeoSeries series, GeoSample sample ) throws NoSingleCellDataFoundException, IOException {
        if ( mexDetector.hasSingleCellData( series, sample ) ) {
            return downloadSingleCellData( series, sample, SingleCellDataType.MEX );
        } else if ( loomDetector.hasSingleCellData( sample ) ) {
            return downloadSingleCellData( series, sample, SingleCellDataType.LOOM );
        } else {
            throw new NoSingleCellDataFoundException( series.getGeoAccession() + ": No single-cell data found for " + sample.getGeoAccession() + " at the sample-level." );
        }
    }

    public Path downloadSingleCellData( GeoSeries series, GeoSample sample, SingleCellDataType dataType ) throws NoSingleCellDataFoundException, IOException {
        Assert.isTrue( dataType.equals( SingleCellDataType.MEX ) || dataType.equals( SingleCellDataType.LOOM ),
                "Only MEX and Loom data can be retrieved at the sample-level." );
        Assert.isTrue( isSingleCell( sample, hasSingleCellDataInSeries( series ) ), sample.getGeoAccession() + " is not a single-cell sample." );
        if ( dataType == SingleCellDataType.MEX ) {
            return download( () -> mexDetector.downloadSingleCellData( series, sample ) );
        } else {
            return downloadSingleCellData( sample, dataType );
        }
    }

    @Override
    public Path downloadSingleCellData( GeoSample sample ) throws NoSingleCellDataFoundException, IOException {
        if ( mexDetector.hasSingleCellData( sample ) ) {
            return downloadSingleCellData( sample, SingleCellDataType.MEX );
        } else if ( loomDetector.hasSingleCellData( sample ) ) {
            return downloadSingleCellData( sample, SingleCellDataType.LOOM );
        } else {
            throw new NoSingleCellDataFoundException( "No single-cell data found for " + sample.getGeoAccession() + " at the sample-level." );
        }
    }

    public Path downloadSingleCellData( GeoSample sample, SingleCellDataType dataType ) throws NoSingleCellDataFoundException, IOException {
        Assert.isTrue( dataType.equals( SingleCellDataType.MEX ) || dataType.equals( SingleCellDataType.LOOM ),
                "Only MEX or Loom data can be retrieved at the sample-level." );
        Assert.isTrue( isSingleCell( sample, false ), sample.getGeoAccession() + " is not a single-cell sample." );
        if ( dataType == SingleCellDataType.MEX ) {
            return download( () -> mexDetector.downloadSingleCellData( sample ) );
        } else {
            return download( () -> loomDetector.downloadSingleCellData( sample ) );
        }
    }

    private Path downloadSamplesInParallel( GeoSeries series, SingleCellDataType dataType ) throws NoSingleCellDataFoundException, IOException {
        Assert.notNull( series.getGeoAccession() , "must not be null");
        Assert.notNull( downloadDirectory, "A download directory must be set." );
        Assert.isTrue( dataType.equals( SingleCellDataType.MEX ), "Only MEX data can be downloaded at the sample-level." );
        ExecutorCompletionService<Boolean> completionService = new ExecutorCompletionService<>( getExecutor() );

        // directory where everything is downloaded for the series
        Path dest = downloadDirectory.resolve( series.getGeoAccession() );

        // attempt to fetch at series-level
        List<Future<Boolean>> futures = new ArrayList<>( series.getSamples().size() );
        for ( GeoSample sample : series.getSamples() ) {
            // we are downloading at the sample-level, so the hint that the series contains single-cell data is irrelevant
            // only MEX is supported at the sample-level
            if ( isSingleCell( sample, false ) ) {
                futures.add( completionService.submit( () -> {
                    try {
                        mexDetector.downloadSingleCellData( series, sample );
                        return true;
                    } catch ( UnsupportedOperationException e ) {
                        // downloading at sample-level is not supported
                        log.warn( series.getGeoAccession() + ": Downloading sample data for " + sample.getGeoAccession() + " is not supported, it will be ignored.", e );
                        return false;
                    } catch ( NoSingleCellDataFoundException ex ) {
                        // This is only problematic if the dataset has single-cell data, then we essentially failed to
                        // retrieve it. We could check if beforehand, but that would be inefficient.
                        if ( mexDetector.hasSingleCellData( sample ) ) {
                            throw new RuntimeException( ex );
                        }
                        return false;
                    } catch ( IOException ex ) {
                        throw new RuntimeException( ex );
                    }
                } ) );
            }
        }

        if ( futures.isEmpty() ) {
            throw new NoSingleCellDataFoundException( "No data was downloaded for " + series.getGeoAccession() );
        }

        boolean anySampleDownloaded = false;
        log.info( String.format( "%s: Waiting for single-cell data download to complete for %d samples...",
                series.getGeoAccession(), futures.size() ) );
        try {
            for ( Future<?> ignore : futures ) {
                anySampleDownloaded |= resolveDownloadFuture( completionService.take() );
            }
        } catch ( InterruptedException e ) {
            Thread.currentThread().interrupt();
            throw new RuntimeException( e );
        } finally {
            // cancel any remaining download jobs
            for ( Future<?> future : futures ) {
                if ( !future.isDone() ) {
                    future.cancel( true );
                }
            }
        }

        if ( !anySampleDownloaded ) {
            throw new NoSingleCellDataFoundException( "No data was downloaded for " + series.getGeoAccession() );
        }

        return dest;
    }

    @FunctionalInterface
    private interface DownloadFunction {
        Path download() throws NoSingleCellDataFoundException, IOException;
    }

    private Path download( DownloadFunction function ) throws NoSingleCellDataFoundException, IOException {
        return resolveDownloadFuture( getExecutor().submit( function::download ) );
    }

    private <T> T resolveDownloadFuture( Future<T> future ) throws NoSingleCellDataFoundException, IOException {
        try {
            return future.get();
        } catch ( InterruptedException ex ) {
            Thread.currentThread().interrupt();
            throw new RuntimeException( ex );
        } catch ( ExecutionException ex ) {
            // checked exceptions are wrapped in a RuntimeException
            if ( ex.getCause() instanceof NoSingleCellDataFoundException ) {
                throw ( NoSingleCellDataFoundException ) ex.getCause();
            } else if ( ex.getCause() instanceof IOException ) {
                throw ( IOException ) ex.getCause();
            } else if ( ex.getCause() instanceof RuntimeException ) {
                throw ( RuntimeException ) ex.getCause();
            } else {
                throw new RuntimeException( ex.getCause() );
            }
        }
    }

    private synchronized ExecutorService getExecutor() {
        if ( executor == null ) {
            log.info( "Created executor via VT-aware factory (numberOfFetchThreads=" + numberOfFetchThreads + " is no longer a hard cap; underlying HTTP/FTP client connection pool now governs concurrency)" );
            executor = Executors.newVirtualThreadPerTaskExecutorIfAvailable();
        }
        return executor;
    }

    /**
     * Obtain a single-cell data loader.
     * <p>
     * Only local files previously retrieved with {@link #downloadSingleCellData(GeoSeries)} are inspected.
     *
     * @throws NoSingleCellDataFoundException if no single-cell data was found on-disk
     * @throws UnsupportedOperationException  if single-cell data was found, but cannot be loaded
     */
    @Override
    public SingleCellDataLoader getSingleCellDataLoader( GeoSeries series, SingleCellDataLoaderConfig config ) throws NoSingleCellDataFoundException {
        UnsupportedOperationException firstUnsupported = null;
        for ( SingleCellDetector detector : detectors ) {
            try {
                SingleCellDataLoader loader = detector.getSingleCellDataLoader( series, config );
                loader.setBioAssayToSampleNameMapper( GEO_BIO_ASSAY_TO_SAMPLE_NAME_MATCHER );
                return loader;
            } catch ( UnsupportedOperationException e ) {
                if ( firstUnsupported == null ) {
                    firstUnsupported = e;
                }
            } catch ( NoSingleCellDataFoundException e ) {
                // ignored, we'll try the next detector
            }
        }

        // if there's at least one unsupported error at this point, raise it, it will be more informative than a
        // NoSingleCellDataFoundException
        if ( firstUnsupported != null ) {
            throw firstUnsupported;
        }

        throw new NoSingleCellDataFoundException( "No single-cell data was found for " + series.getGeoAccession() + "." );
    }

    @Override
    public List<String> getAdditionalSupplementaryFiles( GeoSeries series ) {
        for ( SingleCellDetector detector : detectors ) {
            if ( detector.hasSingleCellData( series ) ) {
                return detector.getAdditionalSupplementaryFiles( series );
            }
        }
        // if no detector can detect single-cell data, consider it all additional
        return series.getSupplementaryFiles()
                .stream()
                // this is just an aggregate of sample-level supplementary files
                .filter( f -> !f.endsWith( "_RAW.tar" ) )
                .collect( Collectors.toList() );
    }

    @Override
    public List<String> getAdditionalSupplementaryFiles( GeoSeries series, GeoSample sample ) {
        if ( !isSingleCell( sample, hasSingleCellDataInSeries( series ) ) ) {
            log.warn( sample.getGeoAccession() + " is not a single-cell sample, ignoring its supplementary materials." );
            return Collections.emptyList();
        }
        for ( SingleCellDetector detector : detectors ) {
            if ( detector instanceof SeriesAwareSingleCellDetector ) {
                if ( ( ( SeriesAwareSingleCellDetector ) detector ).hasSingleCellData( series, sample ) ) {
                    return ( ( SeriesAwareSingleCellDetector ) detector ).getAdditionalSupplementaryFiles( series, sample );
                }
            } else if ( detector.hasSingleCellData( sample ) ) {
                return detector.getAdditionalSupplementaryFiles( sample );
            }
        }
        // if no detector can detect single-cell data, consider it all additional
        return new ArrayList<>( sample.getSupplementaryFiles() );
    }

    @Override
    public List<String> getAdditionalSupplementaryFiles( GeoSample sample ) {
        if ( !isSingleCell( sample, false ) ) {
            log.warn( sample.getGeoAccession() + " is not a single-cell sample, ignoring its supplementary materials." );
            return Collections.emptyList();
        }
        for ( SingleCellDetector detector : detectors ) {
            if ( detector.hasSingleCellData( sample ) ) {
                return detector.getAdditionalSupplementaryFiles( sample );
            }
        }
        // if no detector can detect single-cell data, consider it all additional
        return new ArrayList<>( sample.getSupplementaryFiles() );
    }

    /**
     * Check if a GEO series has single-cell data at the series-level.
     */
    public boolean hasSingleCellDataInSeries( GeoSeries series ) {
        return Arrays.stream( detectors ).anyMatch( detector -> detector.hasSingleCellData( series ) );
    }

    /**
     * Check if a GEO series has single-cell data at the series-level.
     */
    public boolean hasSingleCellDataInSeries( GeoSeries series, SingleCellDataType dataType ) {
        switch ( dataType ) {
            case ANNDATA:
                return annDataDetector.hasSingleCellData( series );
            case SEURAT_DISK:
                return seuratDiskDetector.hasSingleCellData( series );
            case MEX:
                return mexDetector.hasSingleCellData( series );
            case LOOM:
                return loomDetector.hasSingleCellData( series );
            default:
                throw new IllegalArgumentException( "Unknown single-cell data type: " + dataType );
        }
    }

    /**
     * Check if a GEO series has single-cell data in SRA.
     */
    public boolean hasSingleCellDataInSra( GeoSeries series ) {
        return hasSingleCellDataInSra( ( GeoData ) series, null, null );
    }

    public boolean hasSingleCellDataInSra( GeoSeries series, Collection<String> sraAccessions, Collection<String> sraAccessionsWithOtherDataTypes ) {
        if ( hasSingleCellDataInSra( ( GeoData ) series, sraAccessions, sraAccessionsWithOtherDataTypes ) ) {
            return true;
        } else {
            log.warn( series.getGeoAccession() + ": No single-cell data found in SRA, checking individual samples..." );
            boolean anySampleWithDataInSra = false;
            for ( GeoSample sample : series.getSamples() ) {
                anySampleWithDataInSra |= hasSingleCellDataInSra( sample, sraAccessions, sraAccessionsWithOtherDataTypes );
            }
            return anySampleWithDataInSra;
        }
    }

    /**
     * Check if a GEO sample has single-cell data in SRA.
     */
    public boolean hasSingleCellDataInSra( GeoSample sample ) {
        return hasSingleCellDataInSra( sample, null, null );
    }

    private boolean hasSingleCellDataInSra( GeoData geoData,
            @Nullable Collection<String> sraAccessions, @Nullable Collection<String> sraAccessionsWithOtherDataTypes ) {
        SraFetcher fetcher = this.sraFetcher;
        Assert.notNull( fetcher, "An SraFetcher must be set to retrieve metadata from SRA." );
        try {
            SraExperimentPackageSet sraMeta;
            String accession;
            if ( ( accession = getSraAccession( geoData ) ) != null ) {
                sraMeta = fetcher.fetch( accession );
            } else if ( geoData.getGeoAccession() != null ) {
                accession = geoData.getGeoAccession();
                sraMeta = fetcher.fetchByGeoAccession( accession );
            } else {
                log.warn( geoData + " does not have a GEO accession, cannot check if it has single-cell data in SRA." );
                return false;
            }
            List<SraExperiment> e = new ArrayList<>();
            List<SraExperiment> ne = new ArrayList<>();
            for ( SraExperimentPackage experimentPackage : sraMeta.getExperimentPackages() ) {
                SraExperiment experiment = experimentPackage.getExperiment();
                if ( isSingleCell( experiment ) ) {
                    e.add( experiment );
                } else {
                    ne.add( experiment );
                }
            }
            if ( !e.isEmpty() ) {
                log.info( accession + ": " + "Found single-cell data in SRA: " + e.stream()
                        .map( SraExperiment::getAccession )
                        .collect( Collectors.joining( ", " ) ) );
                if ( sraAccessions != null ) {
                    e.stream()
                            .map( SraExperiment::getAccession )
                            .forEach( sraAccessions::add );
                }
            }
            if ( !ne.isEmpty() ) {
                log.info( accession + ": Found potentially non-single-cell data in SRA: " + ne.stream()
                        .map( SraExperiment::getAccession )
                        .collect( Collectors.joining( ", " ) ) );
                if ( sraAccessionsWithOtherDataTypes != null ) {
                    ne.stream()
                            .map( SraExperiment::getAccession )
                            .forEach( sraAccessionsWithOtherDataTypes::add );
                }
            }
            return !e.isEmpty();
        } catch ( EntrezException e ) {
            if ( e.getMessage().contains( "is not public" ) ) {
                log.warn( geoData + " appears to have private data in SRA, cannot determine if it is single-cell however." );
                // if this is a private SRA experiment, make sure we record its SRX accession
                String sraAccession;
                if ( sraAccessionsWithOtherDataTypes != null && ( sraAccession = getSraAccession( geoData ) ) != null && sraAccession.startsWith( "SRX" ) ) {
                    sraAccessionsWithOtherDataTypes.add( sraAccession );
                }
            }
            return false;
        } catch ( IOException e ) {
            log.warn( "", e );
            return false;
        }
    }

    private static final String SRA_URL_PREFIX = "https://www.ncbi.nlm.nih.gov/sra?term=";

    @Nullable
    private String getSraAccession( GeoData sample ) {
        if ( !sample.getRelations().containsKey( "SRA" ) ) {
            return null;
        }
        String sraUrl = sample.getRelations().get( "SRA" ).iterator().next();
        if ( sraUrl.startsWith( SRA_URL_PREFIX ) ) {
            return sraUrl.substring( SRA_URL_PREFIX.length() );
        } else {
            log.warn( "Failed to extract SRA accession from " + sraUrl + " for " + sample + "." );
            return null;
        }
    }

    /**
     * Check if an SRA experiment is single-cell.
     */
    private boolean isSingleCell( SraExperiment ep ) {
        if ( Objects.equals( ep.getDesign().getLibraryDescriptor().getSource(), "TRANSCRIPTOMIC SINGLE CELL" ) ) {
            return true;
        }
        if ( Strings.CI.containsAny( ep.getDesign().getLibraryDescriptor().getConstructionProtocol(), SINGLE_CELL_KEYWORDS ) ) {
            log.warn( ep.getAccession() + ": does not use the 'TRANSCRIPTOMIC SINGLE CELL' library source, but keywords in its construction protocol indicate it is single-cell." );
            return true;
        }
        return false;
    }

    /**
     * Check if a GEO series has single-cell data in CELLxGENE.
     */
    public boolean hasSingleCellDataInCellXGene( GeoSeries geoSeries ) throws IOException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        try {
            return cellXGeneFetcher.fetchAllCollectionMetadata().stream()
                    .map( cm1 -> {
                        try {
                            return fetchCollectionMetadata( cm1 );
                        } catch ( IOException e ) {
                            throw new RuntimeException( e );
                        }
                    } )
                    .filter( cm -> match( geoSeries, cm ) )
                    .anyMatch( this::hasSingleCellData );
        } catch ( RuntimeException e ) {
            if ( e.getCause() instanceof IOException ) {
                throw ( IOException ) e.getCause();
            } else {
                throw e;
            }
        }
    }

    /**
     * Check if a GEO series has single-cell data in CELLxGENE.
     *
     * @param collectionId a CELLxGENE collection identifier
     */
    public boolean hasSingleCellDataInCellXGene( GeoSeries geoSeries, String collectionId ) throws IOException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        CollectionMetadata cm;
        try {
            cm = fetchCollectionMetadata( collectionId );
        } catch ( RuntimeException e ) {
            if ( e.getCause() instanceof IOException ) {
                throw ( IOException ) e.getCause();
            } else {
                throw e;
            }
        }
        if ( !match( geoSeries, cm ) ) {
            throw new IllegalArgumentException( "CELLxGENE collection " + collectionId + " does not appear to be linked to " + geoSeries + "." );
        }
        return hasSingleCellData( cm );
    }

    public Path downloadSingleCellDataInCellXGene( GeoSeries geoSeries ) throws IOException, NoSingleCellDataFoundException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        DatasetMetadata datasetMetadata = getDatasetMetadataFromCellXGene( geoSeries );
        String datasetId = datasetMetadata.getId();
        DatasetAsset asset = selectDatasetAsset( geoSeries, datasetMetadata );
        return downloadSingleCellDataInCellXGeneInternal( geoSeries, datasetId, asset.getId(), true );
    }

    public Map<String, Path> downloadAllSingleCellDataInCellXGene( GeoSeries geoSeries ) throws IOException, NoSingleCellDataFoundException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        CollectionMetadata cm = getCollectionMetadata( geoSeries );
        assert cm.getDatasets() != null;
        Map<String, Path> result = new HashMap<>();
        for ( DatasetMetadata datasetMetadata : cm.getDatasets() ) {
            String datasetId = datasetMetadata.getId();
            DatasetAsset asset = selectDatasetAsset( geoSeries, datasetMetadata );
            result.put( datasetId, downloadSingleCellDataInCellXGeneInternal( geoSeries, datasetId, asset.getId(), false ) );
        }
        return result;
    }

    /**
     * Download single-cell data from CELLxGENE that is linked to a GEO series.
     *
     * @param collectionId a CELLxGENE collection identifier
     */
    public Path downloadSingleCellDataInCellXGene( GeoSeries geoSeries, String collectionId ) throws IOException, NoSingleCellDataFoundException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        DatasetMetadata datasetMetadata = getDatasetMetadataFromCellXGene( geoSeries, collectionId );
        String datasetId = datasetMetadata.getId();
        DatasetAsset asset = selectDatasetAsset( geoSeries, datasetMetadata );
        return downloadSingleCellDataInCellXGeneInternal( geoSeries, datasetId, asset.getId(), true );
    }

    public Map<String, Path> downloadAllSingleCellDataInCellXGene( GeoSeries geoSeries, String collectionId ) throws IOException, NoSingleCellDataFoundException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        CollectionMetadata cm = getCollectionMetadata( geoSeries, collectionId );
        assert cm.getDatasets() != null;
        Map<String, Path> result = new HashMap<>();
        for ( DatasetMetadata datasetMetadata : cm.getDatasets() ) {
            String datasetId = datasetMetadata.getId();
            DatasetAsset asset = selectDatasetAsset( geoSeries, datasetMetadata );
            result.put( datasetId, downloadSingleCellDataInCellXGeneInternal( geoSeries, datasetId, asset.getId(), false ) );
        }
        return result;
    }

    /**
     * Download a specific dataset from CELLxGENE that is linked to a GEO series.
     *
     * @param collectionId a CELLxGENE collection identifier
     * @param datasetId    a CELLxGENE permanent dataset ID, dataset version ID or dataset title
     */
    public Path downloadSingleCellDataInCellXGene( GeoSeries geoSeries, String collectionId, String datasetId ) throws IOException, NoSingleCellDataFoundException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        DatasetMetadata datasetMetadata = getDatasetMetadataFromCellXGene( geoSeries, collectionId, datasetId );
        DatasetAsset asset = selectDatasetAsset( geoSeries, datasetMetadata );
        // downloads are keyed on the version ID, not on the identifier the caller passed
        return downloadSingleCellDataInCellXGeneInternal( geoSeries, datasetMetadata.getId(), asset.getId(), true );
    }

    /**
     * Download a specific dataset from CELLxGENE that is linked to a GEO series.
     *
     * @param collectionId a CELLxGENE collection identifier
     * @param datasetId    a CELLxGENE permanent dataset ID, dataset version ID or dataset title
     */
    public Path downloadSingleCellDataInCellXGene( GeoSeries geoSeries, String collectionId, String datasetId, String assetId ) throws IOException, NoSingleCellDataFoundException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        CollectionMetadata cm;
        try {
            cm = fetchCollectionMetadata( collectionId );
        } catch ( RuntimeException e ) {
            if ( e.getCause() instanceof IOException ) {
                throw ( IOException ) e.getCause();
            } else {
                throw e;
            }
        }
        if ( !match( geoSeries, cm ) ) {
            throw new IllegalArgumentException( collectionId + " does not appear to be linked to " + geoSeries + "." );
        }
        assert cm.getDatasets() != null;
        DatasetMetadata datasetMetadata = getDatasetMetadataFromCellXGene( geoSeries, collectionId, datasetId );
        if ( datasetMetadata.getAssay().stream().noneMatch( this::isGeneExpressionAssay ) ) {
            throw new IllegalArgumentException( String.format( "Dataset %s in collection %s is not a single-cell dataset. Only the following assay types are supported: %s.",
                    datasetId, collectionId, CellXGeneUtils.GENE_EXPRESSION_ASSAYS.stream()
                            .map( ot -> ot.getLabel() + "(" + ot.getOntologyTermId() + ")" )
                            .collect( Collectors.joining( ", " ) ) ) );
        }
        DatasetAsset datasetAsset = datasetMetadata.getDatasetAssets().stream()
                .filter( a -> a.getId().equals( assetId ) )
                .findFirst()
                .orElseThrow( () -> new IllegalArgumentException( "No asset with ID " + assetId + " for CELLxGENE dataset " + datasetId + "." ) );
        if ( !CellXGeneUtils.isAnnData( datasetAsset ) ) {
            throw new IllegalArgumentException( "Dataset asset " + assetId + " is not AnnData." );
        }
        return downloadSingleCellDataInCellXGeneInternal( geoSeries, datasetMetadata.getId(), assetId, true );
    }

    private boolean isGeneExpressionAssay( OntologyTerm ontologyTerm ) {
        if ( cellXGeneAssays != null ) {
            return cellXGeneAssays.contains( ontologyTerm.getOntologyTermId() ) || cellXGeneAssays.contains( ontologyTerm.getLabel() );
        } else {
            return CellXGeneUtils.isGeneExpressionAssay( ontologyTerm );
        }
    }

    public DatasetMetadata getDatasetMetadataFromCellXGene( GeoSeries geoSeries ) throws NoSingleCellDataFoundException, IOException {
        return selectDataset( geoSeries, getCollectionMetadata( geoSeries ) );
    }

    public Collection<DatasetMetadata> getAllDatasetMetadataFromCellXGene( GeoSeries geoSeries ) throws NoSingleCellDataFoundException, IOException {
        CollectionMetadata cm = getCollectionMetadata( geoSeries );
        assert cm.getDatasets() != null;
        List<DatasetMetadata> matchedDatasets = cm.getDatasets().stream().filter( this::hasSingleCellData ).collect( Collectors.toList() );
        if ( !matchedDatasets.isEmpty() ) {
            return matchedDatasets;
        } else {
            throw new NoSingleCellDataFoundException( "No single-cell data found in CELLxGENE for " + geoSeries + "." );
        }
    }

    public Collection<DatasetMetadata> getAllDatasetMetadataFromCellXGene( GeoSeries geoSeries, String collectionId ) throws NoSingleCellDataFoundException, IOException {
        CollectionMetadata cm = getCollectionMetadata( geoSeries, collectionId );
        if ( !match( geoSeries, cm ) ) {
            throw new IllegalArgumentException( "CELLxGENE collection " + collectionId + " does not appear to be linked to " + geoSeries + "." );
        }
        assert cm.getDatasets() != null;
        List<DatasetMetadata> matchedDatasets = cm.getDatasets().stream().filter( this::hasSingleCellData ).collect( Collectors.toList() );
        if ( !matchedDatasets.isEmpty() ) {
            return matchedDatasets;
        } else {
            throw new NoSingleCellDataFoundException( "No single-cell data found in CELLxGENE for " + geoSeries + " in collection " + collectionId + "." );
        }
    }

    public DatasetMetadata getDatasetMetadataFromCellXGene( GeoSeries geoSeries, String collectionId ) throws NoSingleCellDataFoundException, IOException {
        CollectionMetadata cm = getCollectionMetadata( geoSeries, collectionId );
        if ( !match( geoSeries, cm ) ) {
            throw new IllegalArgumentException( "CELLxGENE collection " + collectionId + " does not appear to be linked to " + geoSeries + "." );
        }
        return selectDataset( geoSeries, cm );
    }

    public DatasetMetadata getDatasetMetadataFromCellXGene( GeoSeries geoSeries, String collectionId, String datasetId ) throws NoSingleCellDataFoundException, IOException {
        CollectionMetadata cm = getCollectionMetadata( geoSeries, collectionId );
        if ( !match( geoSeries, cm ) ) {
            throw new IllegalArgumentException( "CELLxGENE collection " + collectionId + " does not appear to be linked to " + geoSeries + "." );
        }
        assert cellXGeneFetcher != null;
        DatasetMetadata dm = CellXGeneUtils.getDatasetMetadata( cm, cellXGeneFetcher.resolveDataset( collectionId, datasetId ) );
        if ( !hasSingleCellData( dm ) ) {
            throw new IllegalArgumentException();
        }
        return dm;
    }

    private CollectionMetadata getCollectionMetadata( GeoSeries geoSeries ) throws IOException, NoSingleCellDataFoundException {
        Assert.notNull( cellXGeneFetcher , "must not be null");
        List<CollectionMetadata> matchingCollectionMetadata;
        try {
            matchingCollectionMetadata = cellXGeneFetcher.fetchAllCollectionMetadata().stream()
                    .map( cm1 -> {
                        try {
                            return fetchCollectionMetadata( cm1 );
                        } catch ( IOException e ) {
                            throw new RuntimeException( e );
                        }
                    } )
                    .filter( cm -> match( geoSeries, cm ) && hasSingleCellData( cm ) )
                    .collect( Collectors.toList() );
        } catch ( RuntimeException e ) {
            if ( e.getCause() instanceof IOException ) {
                throw ( IOException ) e.getCause();
            } else {
                throw e;
            }
        }
        if ( matchingCollectionMetadata.size() > 1 ) {
            throw new IllegalArgumentException( "More than one CELLxGENE collection found for " + geoSeries + ". Choose one among:\n\t" +
                    matchingCollectionMetadata.stream()
                            .map( cm2 -> cm2.getId() + ": " + cm2.getName() )
                            .collect( Collectors.joining( "\n\t" ) ) );
        } else if ( matchingCollectionMetadata.size() == 1 ) {
            CollectionMetadata cm = matchingCollectionMetadata.iterator().next();
            log.info( geoSeries + ": Resolved CELLxGENE collection " + cm.getId() + "." );
            return cm;
        } else {
            throw new NoSingleCellDataFoundException( "No single-cell data found in CELLxGENE for " + geoSeries + "." );
        }
    }

    private CollectionMetadata getCollectionMetadata( GeoSeries geoSeries, String collectionId ) throws IOException {
        CollectionMetadata cm = fetchCollectionMetadata( collectionId );
        if ( !match( geoSeries, cm ) ) {
            throw new IllegalArgumentException( "CELLxGENE collection " + collectionId + " does not appear to be linked to " + geoSeries + "." );
        }
        return cm;
    }

    private DatasetMetadata selectDataset( GeoSeries geoSeries, CollectionMetadata cm ) throws NoSingleCellDataFoundException {
        Assert.notNull( cm.getDatasets(), "Cannot select a dataset from a shallow collection metadata." );
        List<DatasetMetadata> matchedDatasets = cm.getDatasets().stream().filter( this::hasSingleCellData ).collect( Collectors.toList() );
        if ( matchedDatasets.size() > 1 ) {
            throw new IllegalArgumentException( String.format( "More than one single-cell dataset found %s in CELLxGENE collection %s. Choose one among:%n\t%s",
                    geoSeries, cm.getId(), matchedDatasets.stream()
                            .map( dm -> String.format( "%s: %s (%s)",
                                    dm.getId(), dm.getName(),
                                    dm.getAssay().stream()
                                            .map( OntologyTerm::getLabel )
                                            .collect( Collectors.joining( "; " ) ) ) )
                            .collect( Collectors.joining( "\n\t" ) ) ) );
        } else if ( matchedDatasets.size() == 1 ) {
            DatasetMetadata dm = matchedDatasets.iterator().next();
            log.info( String.format( "%s: Resolved dataset %s for CELLxGENE collection %s.", geoSeries, dm.getId(), cm.getId() ) );
            return dm;
        } else {
            throw new NoSingleCellDataFoundException( "No single-cell data found in CELLxGENE for " + geoSeries + " in collection " + cm.getId() + "." );
        }
    }

    private DatasetAsset selectDatasetAsset( GeoSeries geoSeries, DatasetMetadata datasetMetadata ) throws NoSingleCellDataFoundException {
        List<DatasetAsset> annDataAssets = datasetMetadata.getDatasetAssets().stream()
                .filter( CellXGeneUtils::isAnnData )
                .collect( Collectors.toList() );
        if ( annDataAssets.size() > 1 ) {
            throw new IllegalArgumentException( String.format( "More than one asset found for CELLxGENE dataset %s. Choose one among:\t%n%s",
                    datasetMetadata.getId(), annDataAssets.stream().map( DatasetAsset::getId ).collect( Collectors.joining( "\t\n" ) ) ) );
        } else if ( annDataAssets.size() == 1 ) {
            DatasetAsset asset = annDataAssets.iterator().next();
            log.info( geoSeries + ": Resolved dataset asset: " + asset.getId() + " for CELLxGENE dataset " + datasetMetadata.getId() + "." );
            return asset;
        } else {
            throw new NoSingleCellDataFoundException( String.format( "No single-cell data found in CELLxGENE for %s in collection %s with dataset ID %s.",
                    geoSeries, datasetMetadata.getCollectionId(), datasetMetadata.getId() ) );
        }
    }

    private boolean hasSingleCellData( CollectionMetadata cm ) {
        Assert.notNull( cm.getDatasets() , "must not be null");
        return cm.getDatasets().stream()
                .anyMatch( this::hasSingleCellData );
    }

    private boolean hasSingleCellData( DatasetMetadata dm ) {
        return dm.getAssay().stream().anyMatch( this::isGeneExpressionAssay ) &&
                dm.getDatasetAssets().stream().anyMatch( CellXGeneUtils::isAnnData );
    }

    private final ConcurrentHashMap<String, CollectionMetadata> cachedCollectionMetadata = new ConcurrentHashMap<>();

    private CollectionMetadata fetchCollectionMetadata( CollectionMetadata cm ) throws IOException {
        return fetchCollectionMetadata( cm.getId() );
    }

    private CollectionMetadata fetchCollectionMetadata( String collectionId ) throws IOException {
        Assert.notNull( cellXGeneFetcher , "must not be null");
        if ( cachedCollectionMetadata.isEmpty() ) {
            log.warn( "Caching CELLxGENE collection metadata, this might take a while..." );
        }
        try {
            return cachedCollectionMetadata.computeIfAbsent( collectionId, id -> {
                try {
                    return cellXGeneFetcher.fetchCollectionMetadata( id );
                } catch ( IOException e ) {
                    throw new RuntimeException( e );
                }
            } );
        } catch ( RuntimeException e ) {
            if ( e.getCause() instanceof IOException ) {
                throw ( IOException ) e.getCause();
            } else {
                throw e;
            }
        }
    }

    /**
     * Check if a GEO series is linked to a given CELLxGENE collection.
     */
    private boolean match( GeoSeries geoSeries, CollectionMetadata cm ) {
        return CellXGeneUtils.getGeoAccessions( cm ).contains( geoSeries.getGeoAccession() );
    }

    private Path downloadSingleCellDataInCellXGeneInternal( GeoSeries geoSeries, String datasetId, String assetId, boolean createSymlink ) throws
            IOException {
        Assert.notNull( cellXGeneFetcher, "A CELLxGENE fetcher must be configured." );
        Assert.notNull( geoSeries.getGeoAccession() , "must not be null");
        Path path = cellXGeneFetcher.downloadDatasetAsset( datasetId, assetId, FileType.H5AD );
        if ( createSymlink ) {
            Path linkPath = downloadDirectory.resolve( geoSeries.getGeoAccession() + ".h5ad" );
            // create a symlink
            if ( Files.exists( linkPath ) ) {
                Files.delete( linkPath );
            }
            log.info( "Linking " + path + " to " + linkPath + "..." );
            return Files.createSymbolicLink( linkPath, path );
        } else {
            return path;
        }
    }

    /**
     * Check if a GEO series is single-cell by looking up its metadata.
     */
    public boolean isSingleCell( GeoSeries series ) {
        boolean hasSingleCellDataInSeries = hasSingleCellDataInSeries( series );
        return series.getSamples().stream().anyMatch( s -> isSingleCell( s, hasSingleCellDataInSeries ) );
    }

    /**
     * Check if a GEO sample declares itself single-cell through its library source and strategy, as opposed to being
     * recognized from keywords or supplementary files by {@link #isSingleCell(GeoSample, boolean)}.
     */
    public boolean isSingleCellByLibrary( GeoSample sample ) {
        if ( Objects.equals( sample.getLibSource(), GeoLibrarySource.SINGLE_CELL_TRANSCRIPTOMIC )
                && ( Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.RNA_SEQ )
                || Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.SCRNA_SEQ )
                || Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.SNRNA_SEQ )
                || Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.OTHER ) ) ) {
            return true;
        }

        // older datasets do not use the 'single cell transcriptomic' library source

        // I'm not sure these library strategies are used, but they are mentioned in https://www.ncbi.nlm.nih.gov/geo/info/validation.html
        return Objects.equals( sample.getLibSource(), GeoLibrarySource.TRANSCRIPTOMIC ) &&
                ( Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.SCRNA_SEQ )
                        || Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.SNRNA_SEQ ) );
    }

    /**
     * What makes a sample look single-cell, strongest first.
     */
    public enum Evidence {
        /**
         * The sample's library source and strategy say so.
         */
        LIBRARY,
        /**
         * Keywords in the sample's own title or description.
         */
        TEXT,
        /**
         * Single-cell files in the sample's supplementary material.
         */
        FILES,
        /**
         * Keywords in the data processing or extraction protocol only. Those sections are often shared by every
         * sample of a series, so they say little about one sample.
         */
        WEAK,
        NONE
    }

    /**
     * Find what, if anything, makes a sample look single-cell, without the series-level fallback of
     * {@link #isSingleCell(GeoSample, boolean)}.
     */
    public Evidence getSingleCellEvidence( GeoSample sample ) {
        if ( isSingleCellByLibrary( sample ) ) {
            return Evidence.LIBRARY;
        }
        if ( !( Objects.equals( sample.getLibSource(), GeoLibrarySource.TRANSCRIPTOMIC )
                && ( Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.RNA_SEQ )
                || Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.OTHER ) ) ) ) {
            return Evidence.NONE;
        }
        if ( Strings.CI.containsAny( sample.getTitle(), SINGLE_CELL_KEYWORDS )
                || Strings.CI.containsAny( sample.getDescription(), SINGLE_CELL_KEYWORDS ) ) {
            return Evidence.TEXT;
        }
        if ( mexDetector.hasSingleCellData( sample, false ) || loomDetector.hasSingleCellData( sample ) ) {
            return Evidence.FILES;
        }
        if ( Strings.CI.containsAny( sample.getDataProcessing(), SINGLE_CELL_DATA_PROCESSING_KEYWORDS )
                || sample.getChannels().stream().anyMatch( channel -> Strings.CI.containsAny( channel.getExtractProtocol(), SINGLE_CELL_KEYWORDS ) ) ) {
            return Evidence.WEAK;
        }
        return Evidence.NONE;
    }

    /**
     * Check if a GEO sample is single-cell by looking up its metadata.
     *
     * @param hasSingleCellDataInSeries indicate if the series has single-cell data, this is used as a last resort to
     *                                  determine if a given sample is single-cell, use {@link #hasSingleCellDataInSeries(GeoSeries)}
     *                                  to compute and reuse this value.
     */
    public boolean isSingleCell( GeoSample sample, boolean hasSingleCellDataInSeries ) {
        if ( isSingleCellByLibrary( sample ) ) {
            return true;
        }

        // now we're down to heuristics
        if ( Objects.equals( sample.getLibSource(), GeoLibrarySource.TRANSCRIPTOMIC )
                && Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.RNA_SEQ )
                || Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.OTHER ) ) {
            if ( Strings.CI.containsAny( sample.getTitle(), SINGLE_CELL_KEYWORDS )
                    || Strings.CI.containsAny( sample.getDescription(), SINGLE_CELL_KEYWORDS ) ) {
                log.warn( sample.getGeoAccession() + ": does not use the 'single cell transcriptomics' library source, but keywords in its description indicate it is single-cell." );
                return true;
            }
            if ( Strings.CI.containsAny( sample.getDataProcessing(), SINGLE_CELL_DATA_PROCESSING_KEYWORDS ) ) {
                log.warn( sample.getGeoAccession() + ": does not use the 'single cell transcriptomics' library source, but keywords in its data processing section indicate it is single-cell." );
                return true;
            }
            if ( sample.getChannels().stream().anyMatch( channel -> Strings.CI.containsAny( channel.getExtractProtocol(), SINGLE_CELL_KEYWORDS ) ) ) {
                log.warn( sample.getGeoAccession() + ": does not use 'snRNA-Seq' library strategy, but keywords in its extraction protocol indicate it is single-cell." );
                return true;
            }
            // don't allow archive lookups because that would be too slow
            if ( mexDetector.hasSingleCellData( sample, false ) ) {
                log.warn( sample.getGeoAccession() + ": does not use the 'single cell transcriptomics' library source, but has MEX data in its supplementary material." );
                return true;
            }
            if ( loomDetector.hasSingleCellData( sample ) ) {
                log.warn( sample.getGeoAccession() + ": does not use the 'single cell transcriptomics' library source, but has Loom data in its supplementary material." );
                return true;
            }
            if ( hasSingleCellDataInSeries ) {
                // FIXME: there's no guarantee that this particular sample has data in the series supplementary material
                log.warn( sample.getGeoAccession() + ": does not use the 'single cell transcriptomics' library source, but has single-cell data in the supplementary files of its series." );
                return true;
            }
        }
        return false;
    }

    /**
     * Check if a GEO series is single-nuclei by looking up its metadata.
     */
    public boolean isSingleNuclei( GeoSeries series ) {
        boolean hasSingleCellDataInSeries = hasSingleCellDataInSeries( series );
        return series.getSamples().stream().anyMatch( s -> isSingleNuclei( s, hasSingleCellDataInSeries ) );
    }

    /**
     * Check if a GEO sample is single-nuclei by looking up its metadata.
     */
    public boolean isSingleNuclei( GeoSample sample, boolean hasSingleCellDataInSeries ) {
        if ( isSingleCell( sample, hasSingleCellDataInSeries ) ) {
            if ( Objects.equals( sample.getLibStrategy(), GeoLibraryStrategy.SNRNA_SEQ ) ) {
                return true;
            }
            if ( Strings.CI.containsAny( sample.getDescription(), SINGLE_NUCLEI_KEYWORDS ) ) {
                log.warn( sample.getGeoAccession() + ": does not use 'snRNA-Seq' library strategy, but keywords in its description indicate it is single-nuclei." );
                return true;
            }
            if ( sample.getChannels().stream().anyMatch( channel -> Strings.CI.containsAny( channel.getExtractProtocol(), SINGLE_NUCLEI_EXTRACTION_KEYWORD ) ) ) {
                log.warn( sample.getGeoAccession() + ": does not use 'snRNA-Seq' library strategy, but keywords in its extraction protocol indicate it is single-nuclei." );
                return true;
            }
        }
        return false;
    }
}
