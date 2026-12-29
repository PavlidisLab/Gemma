package ubic.gemma.core.loader.expression.geo.singleCell;

import lombok.Setter;
import org.apache.commons.compress.archivers.ArchiveEntry;
import org.apache.commons.compress.archivers.ArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.file.PathUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.springframework.util.Assert;
import ubic.gemma.core.loader.expression.geo.model.GeoSample;
import ubic.gemma.core.loader.expression.geo.model.GeoSeries;
import ubic.gemma.core.loader.expression.singleCell.MexSingleCellDataLoader;
import ubic.gemma.core.loader.expression.singleCell.SingleCellDataLoader;
import ubic.gemma.core.loader.expression.singleCell.SingleCellDataLoaderConfig;
import ubic.gemma.core.loader.expression.singleCell.TenXCellRangerUtils;
import ubic.gemma.core.loader.expression.singleCell.TenXH5ToMex;
import ubic.gemma.core.loader.expression.singleCell.transform.SingleCellDataTransformationFactory;
import ubic.gemma.core.util.ProgressInputStream;

import org.springframework.lang.Nullable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import static org.apache.commons.io.FileUtils.byteCountToDisplaySize;
import static ubic.gemma.core.util.NetUtils.bytePerSecondToDisplaySize;

/**
 * Detects MEX data from GEO series and samples.
 * <p>
 * This detector is not specific to 10x MEX data since MEX itself is a widely used format in single-cell studies. Logic
 * specific to 10x are stored in {@link TenXCellRangerUtils}.
 * <p>
 * Older 10x MEX datasets use the {@code genes.tsv.gz} instead of {@code features.tsv.gz}. Those are copied using the new
 * naming scheme into the download directory.
 * <p>
 * Glob patterns may be used in the suffixes for matching files as per {@link java.nio.file.FileSystem#getPathMatcher}.
 * The {@code .gz} extension is optional.
 * optional.
 * <p>
 * MEX data is only supported at the sample-level. However, we do support detecting its presence at the series-level,
 * but not downloading.
 *
 * @author poirigui
 */
@Setter
public class MexDetector extends AbstractSingleCellDetector implements ArchiveBasedSingleCellDetector, SeriesAwareSingleCellDetector {

    public static final String
            DEFAULT_BARCODES_FILE_SUFFIX = "barcodes.tsv",
            DEFAULT_BARCODE_METADATA_FILE_SUFFIX = "barcode_metadata.tsv",
            DEFAULT_FEATURES_FILE_SUFFIX = "features.tsv",
            DEFAULT_GENES_FILE_SUFFIX = "genes.tsv",
            DEFAULT_MATRIX_FILE_SUFFIX = "matrix.mtx";

    private String barcodesFileSuffix = DEFAULT_BARCODES_FILE_SUFFIX;
    @Nullable
    private String barcodeMetadataFileSuffix = DEFAULT_BARCODE_METADATA_FILE_SUFFIX;
    private String featuresFileSuffix = DEFAULT_FEATURES_FILE_SUFFIX;
    @Nullable
    private String genesFileSuffix = DEFAULT_GENES_FILE_SUFFIX;
    private String matrixFileSuffix = DEFAULT_MATRIX_FILE_SUFFIX;

    // for the 10x filter (if needed)
    @Nullable
    private SingleCellDataTransformationFactory singleCellDataTransformationFactory;

    private long maxEntrySizeInArchiveToSkip = DEFAULT_MAX_ENTRY_SIZE_IN_ARCHIVE_TO_SKIP;
    private long maxNumberOfEntriesToSkip = DEFAULT_MAX_NUMBER_OF_ENTRIES_TO_SKIP;

    /**
     * A cache of previously skipped archives.
     */
    private final Set<String> skippedArchives = new HashSet<>();

    @Override
    public void setMaxEntrySizeInArchiveToSkip( long maxEntrySizeInArchiveToSkip ) {
        if ( maxEntrySizeInArchiveToSkip < this.maxEntrySizeInArchiveToSkip ) {
            skippedArchives.clear();
        }
        this.maxEntrySizeInArchiveToSkip = maxEntrySizeInArchiveToSkip;
    }

    @Override
    public void setMaxNumberOfEntriesToSkip( long maxNumberOfEntriesToSkip ) {
        if ( maxNumberOfEntriesToSkip < this.maxNumberOfEntriesToSkip ) {
            skippedArchives.clear();
        }
        this.maxNumberOfEntriesToSkip = maxNumberOfEntriesToSkip;
    }

    /**
     * {@inheritDoc}
     * <p>
     * MEX data detection is not supported at the series level, so while this method can return true if barcodes/genes/matrices
     * are present in the series supplementary files, {@link #downloadSingleCellData(GeoSeries)} will subsequently fail.
     */
    @Override
    public boolean hasSingleCellData( GeoSeries series ) {
        Assert.notNull( series.getGeoAccession() , "must not be null");
        // don't bother looking up MEX files in archives at the series-level, it's just wasteful since we cannot
        // download them
        return hasSingleCellData( series.getGeoAccession(), series.getSupplementaryFiles(), false );
    }

    /**
     * Check if a sample contains single-cell data in the context of its series.
     */
    public boolean hasSingleCellData( GeoSeries series, GeoSample sample ) {
        Assert.notNull( sample.getGeoAccession() , "must not be null");
        return hasSingleCellData( sample.getGeoAccession(), mergeSupplementaryFiles( series, sample ), true );
    }

    @Override
    public boolean hasSingleCellData( GeoSample sample ) {
        return hasSingleCellData( sample, true );
    }

    /**
     * Check if a GEO sample contains single-cell data.
     *
     * @param allowArchiveLookup allow looking into archives for MEX files
     */
    public boolean hasSingleCellData( GeoSample sample, boolean allowArchiveLookup ) {
        Assert.notNull( sample.getGeoAccession() , "must not be null");
        return hasSingleCellData( sample.getGeoAccession(), sample.getSupplementaryFiles(), allowArchiveLookup );
    }

    /**
     * Check if a sample or series has single-cell data.
     *
     * @param geoAccession       GEO accession of the sample or series
     * @param supplementaryFiles list of supplementary file
     * @param allowArchiveLookup allow looking up archives for MEX data, use this with parsimony because it requires
     *                           partially downloading the archive
     */
    private boolean hasSingleCellData( String geoAccession, Collection<String> supplementaryFiles, boolean allowArchiveLookup ) {
        // detect MEX (3 files per GEO sample)
        String barcodes = null, features = null, matrix = null;
        for ( String file : supplementaryFiles ) {
            if ( isMexFile( file, MexFileType.BARCODES ) ) {
                barcodes = file;
            } else if ( isMexFile( file, MexFileType.FEATURES ) ) {
                if ( genesFileSuffix != null && endsWith( file, genesFileSuffix ) ) {
                    log.info( geoAccession + ": Found an old-style MEX file " + file + ", treating it as features.tsv." );
                }
                features = file;
            } else if ( isMexFile( file, MexFileType.MATRIX ) ) {
                matrix = file;
            }
        }

        if ( barcodes != null && features != null && matrix != null ) {
            log.info( String.format( "%s: Found MEX files in supplementary materials:%n\t%s%n\t%s%n\t%s",
                    geoAccession, barcodes, features, matrix ) );
            return true;
        } else if ( barcodes != null || features != null || matrix != null ) {
            log.warn( String.format( "%s: Found incomplete MEX files in supplementary materials:%n\t%s",
                    geoAccession,
                    Stream.of( barcodes, features, matrix ).filter( Objects::nonNull ).collect( Collectors.joining( "\n\t" ) ) ) );
        }

        // detect a 10x HDF5 matrix (1 file per GEO sample), converted to MEX when downloaded
        // (not looked for at the series level, where MEX data cannot be downloaded: allowArchiveLookup is only true
        // for samples)
        String tenXH5 = allowArchiveLookup ? selectTenXH5( geoAccession, supplementaryFiles ) : null;
        if ( tenXH5 != null ) {
            log.info( geoAccession + ": Found a 10x HDF5 matrix in supplementary materials: " + tenXH5 );
            return true;
        }

        // detect MEX (1 archive per GEO sample)
        for ( String file : supplementaryFiles ) {
            if ( allowArchiveLookup && isSupportedArchive( file ) ) {
                if ( skippedArchives.contains( file ) ) {
                    log.debug( geoAccession + ": " + file + " was previously skipped, ignoring..." );
                    continue;
                }
                log.info( "Looking up the content of " + file + " for MEX data..." );
                try {
                    Boolean done = retry( ( ctx ) -> {
                        String barcodesT = null;
                        String featuresT = null;
                        String matrixT = null;
                        // we just have to read the header of the archive and not its content
                        try ( ArchiveInputStream<?> tis = openSupplementaryFileAsArchiveStream( file, ctx.getAttempt() ) ) {
                            int skipped = 0;
                            ArchiveEntry te;
                            while ( ( te = tis.getNextEntry() ) != null ) {
                                if ( te.isDirectory() ) {
                                    continue;
                                }
                                if ( isMexFile( te.getName(), MexFileType.BARCODES ) ) {
                                    barcodesT = te.getName();
                                    if ( featuresT != null && matrixT != null ) {
                                        // Archive entries are generally sorted, so features.tsv and barcodes.tsv appear before
                                        // matrix.mtx, if we were not to skip at this point, the whole matrix would have to be
                                        // read, which would be inefficient. The downside is that we cannot detect cases
                                        // where an archive contains two matrices
                                        break;
                                    }
                                } else if ( isMexFile( te.getName(), MexFileType.FEATURES ) ) {
                                    if ( genesFileSuffix != null && endsWith( te.getName(), genesFileSuffix ) ) {
                                        log.info( geoAccession + ": Found an old-style MEX file " + te.getName() + " in an archive, treating it as features.tsv." );
                                    }
                                    featuresT = te.getName();
                                    if ( barcodesT != null && matrixT != null ) {
                                        // Archive entries are generally sorted, so features.tsv and barcodes.tsv appear before
                                        // matrix.mtx, if we were not to skip at this point, the whole matrix would have to be
                                        // read, which would be inefficient. The downside is that we cannot detect cases
                                        // where an archive contains two matrices
                                        break;
                                    }
                                } else if ( isMexFile( te.getName(), MexFileType.MATRIX ) ) {
                                    matrixT = te.getName();
                                    if ( featuresT != null && barcodesT != null ) {
                                        // Archive entries are generally sorted, so features.tsv and barcodes.tsv appear before
                                        // matrix.mtx, if we were not to skip at this point, the whole matrix would have to be
                                        // read, which would be inefficient. The downside is that we cannot detect cases
                                        // where an archive contains two matrices
                                        break;
                                    }
                                } else if ( skipForLargeArchiveEntry( geoAccession, file, te, barcodesT, featuresT, matrixT ) ) {
                                    skippedArchives.add( file );
                                    break;
                                } else if ( skipForTooManySkippedEntries( geoAccession, ++skipped, file, barcodesT, featuresT, matrixT ) ) {
                                    skippedArchives.add( file );
                                    break;
                                } else {
                                    log.debug( "Skipping " + file + "!" + te.getName() );
                                }
                            }
                            if ( barcodesT != null && featuresT != null && matrixT != null ) {
                                log.info( String.format( "%s: Found MEX files bundled in an archive %s:%n\t\t%s%n\t\t%s%n\t\t%s",
                                        geoAccession, file, barcodesT, featuresT, matrixT ) );
                                return true;
                            } else if ( barcodesT != null || featuresT != null || matrixT != null ) {
                                log.warn( String.format( "%s: Found incomplete MEX files bundled in an archive %s:%n\t%s",
                                        geoAccession, file,
                                        Stream.of( barcodesT, featuresT, matrixT ).filter( Objects::nonNull ).collect( Collectors.joining( "\n\t" ) ) ) );
                            }
                            return false;
                        }
                    }, "checking if " + file + " contains MEX data" );
                    if ( done ) {
                        return true;
                    }
                } catch ( IOException e ) {
                    log.error( String.format( "%s: Failed to read archive %s, will move on to the next supplementary material...",
                            geoAccession, file ), e );
                }
            }
        }

        return false;
    }

    @Override
    public Path downloadSingleCellData( GeoSeries series ) throws NoSingleCellDataFoundException {
        if ( !hasSingleCellData( series ) ) {
            throw new NoSingleCellDataFoundException( "No MEX single-cell data was found at the series-level." );
        }
        throw new UnsupportedOperationException( "MEX files were found, but single-cell data is not supported at the series level." );
    }

    /**
     * Download a GEO sample within the context of its series.
     * <p>
     * This will first download the sample with {@link #downloadSingleCellData(String, Collection)} with the merged
     * supplementary files from the series and the sample, then create a {@code series/sample} folder structure and
     * finally hard-link all the sample files in there. This ensures that if two series mention the same sample, they
     * can reuse the same files.
     */
    public Path downloadSingleCellData( GeoSeries series, GeoSample sample ) throws NoSingleCellDataFoundException, IOException {
        Assert.notNull( series.getGeoAccession() , "must not be null");
        Assert.notNull( sample.getGeoAccession() , "must not be null");
        try {
            // first try only with the sample-level files, ideally this is enough
            downloadSingleCellData( sample.getGeoAccession(), sample.getSupplementaryFiles() );
        } catch ( NoSingleCellDataFoundException e ) {
            Set<String> mergedSupplementaryFiles = mergeSupplementaryFiles( series, sample );
            if ( mergedSupplementaryFiles.size() > sample.getSupplementaryFiles().size() ) {
                // retry with the series-level files merged
                downloadSingleCellData( sample.getGeoAccession(), mergedSupplementaryFiles );
            } else {
                throw e;
            }
        }
        Path sampleDir = getDownloadDirectory().resolve( sample.getGeoAccession() );
        Path destDir = getDownloadDirectory()
                .resolve( series.getGeoAccession() )
                .resolve( sample.getGeoAccession() );
        Files.createDirectories( destDir );
        try {
            log.info( String.format( "%s: Linking MEX files from %s to %s...", sample.getGeoAccession(), sampleDir, destDir ) );
            String[] files = { "barcodes.tsv.gz", "features.tsv.gz", "matrix.mtx.gz" };
            for ( String file : files ) {
                if ( !Files.exists( destDir.resolve( file ) ) ) {
                    Files.createLink( destDir.resolve( file ), sampleDir.resolve( file ) );
                } else if ( !Files.isSameFile( destDir.resolve( file ), sampleDir.resolve( file ) ) ) {
                    log.info( String.format( "%s: Overwriting existing %s with %s since it's not the same file...",
                            sample.getGeoAccession(), destDir.resolve( file ), sampleDir.resolve( file ) ) );
                    Files.delete( destDir.resolve( file ) );
                    Files.createLink( destDir.resolve( file ), sampleDir.resolve( file ) );
                } else {
                    log.debug( String.format( "%s: Skipping link creation for %s, file already exist.",
                            series.getGeoAccession(), destDir.resolve( file ) ) );
                }
            }
            return destDir;
        } catch ( Exception e ) {
            log.warn( sample.getGeoAccession() + ": An error occurred, cleaning up " + destDir + "...", e );
            // note here that the series directory is kept since it might contain other samples
            PathUtils.deleteDirectory( destDir );
            throw e;
        }
    }

    /**
     * Retrieve single-cell data for the given GEO sample to disk.
     *
     * @throws NoSingleCellDataFoundException if no single-cell data is found in the given GEO sample
     */
    @Override
    public Path downloadSingleCellData( GeoSample sample ) throws NoSingleCellDataFoundException, IOException {
        Assert.notNull( sample.getGeoAccession() , "must not be null");
        return downloadSingleCellData( sample.getGeoAccession(), sample.getSupplementaryFiles() );
    }

    private Path downloadSingleCellData( String geoAccession, Collection<String> supplementaryFiles ) throws IOException, NoSingleCellDataFoundException {
        Assert.notNull( getDownloadDirectory(), "A download directory must be set." );

        if ( supplementaryFiles.isEmpty() ) {
            throw new NoSingleCellDataFoundException( geoAccession + " does not have any supplementary files." );
        }

        Path sampleDirectory = getDownloadDirectory().resolve( geoAccession );

        // detect MEX (3 files per GEO sample)
        String barcodes = null, features = null, matrix = null;
        for ( String file : supplementaryFiles ) {
            if ( isMexFile( file, MexFileType.BARCODES ) ) {
                if ( barcodes != null ) {
                    throw new UnsupportedOperationException( String.format( "%s: There is already an entry for barcodes: %s, %s cannot be downloaded.", geoAccession, barcodes, file ) );
                }
                if ( barcodeMetadataFileSuffix != null && endsWith( file, barcodeMetadataFileSuffix ) ) {
                    throw new UnsupportedOperationException( "Barcode metadata files are not supported." );
                }
                barcodes = file;
            } else if ( isMexFile( file, MexFileType.FEATURES ) ) {
                if ( features != null ) {
                    throw new UnsupportedOperationException( String.format( "%s: There is already an entry for features: %s, %s cannot be downloaded.", geoAccession, features, file ) );
                }
                features = file;
            } else if ( isMexFile( file, MexFileType.MATRIX ) ) {
                if ( matrix != null ) {
                    throw new UnsupportedOperationException( String.format( "%s: There is already an entry for matrix: %s, %s cannot be downloaded.", geoAccession, matrix, file ) );
                }
                matrix = file;
            }
        }

        if ( barcodes != null && features != null && matrix != null ) {
            log.info( String.format( "%s: Downloading MEX data from supplementary materials...", geoAccession ) );
            String[] files = { barcodes, features, matrix };
            String[] dests = { "barcodes.tsv.gz", "features.tsv.gz", "matrix.mtx.gz" };
            for ( int i = 0; i < files.length; i++ ) {
                String file = files[i];
                Path dest = sampleDirectory.resolve( dests[i] );
                long expectedContentLength = getSizeInBytes( file );
                if ( existsAndHasExpectedSize( dest, file, expectedContentLength, false, true ) ) {
                    log.info( String.format( "%s: Skipping download of %s to %s because it already exists and has expected size.",
                            geoAccession, file, dest ) );
                    continue;
                } else if ( Files.exists( dest ) ) {
                    log.info( String.format( "%s: Re-downloading %s to %s because its size is mismatched.",
                            geoAccession, file, dest ) );
                }
                try {
                    retry( ( ctx ) -> {
                        StopWatch timer = StopWatch.createStarted();
                        log.info( String.format( "%s: Downloading %s to %s...", geoAccession, file, dest ) );
                        PathUtils.createParentDirectories( dest );
                        try ( InputStream is = openSupplementaryFileAsStream( file, ctx.getAttempt(), false );
                                OutputStream os = openGzippedOutputStream( file, dest ) ) {
                            long downloadedBytes = IOUtils.copyLarge( is, os );
                            // make sure we're done with the file I/O before checking its size
                            os.close();
                            log.info( String.format( "%s: Done downloading %s (%s in %s @ %s).",
                                    geoAccession, file, byteCountToDisplaySize( downloadedBytes ), timer,
                                    bytePerSecondToDisplaySize( 1000.0 * downloadedBytes / timer.getTime() ) ) );
                            if ( !existsAndHasExpectedSize( dest, file, expectedContentLength, false, true ) ) {
                                throw new IOException( String.format( "Unexpected size for %s: %d B were expected but %d were copied.",
                                        dest, expectedContentLength, downloadedBytes ) );
                            }
                            return null;
                        } catch ( Exception e ) {
                            log.warn( String.format( "%s: MEX files could not be downloaded successfully, removing %s...", geoAccession, dest ), e );
                            if ( Files.exists( dest ) ) {
                                PathUtils.deleteFile( dest );
                            }
                            throw e;
                        }
                    }, "downloading " + file + " to " + dest + " for " + geoAccession );
                } catch ( Exception e ) {
                    log.warn( String.format( "%s: An error occurred, removing %s...", geoAccession, sampleDirectory ), e );
                    // not retrying, delete everything in the sample folder
                    PathUtils.deleteDirectory( sampleDirectory );
                    throw e;
                }
            }
            return sampleDirectory;
        }

        // a 10x HDF5 matrix (1 file per GEO sample): download it and write it as MEX
        String tenXH5 = selectTenXH5( geoAccession, supplementaryFiles );
        if ( tenXH5 != null ) {
            return downloadTenXH5( geoAccession, tenXH5, sampleDirectory );
        }

        // detect MEX (1 archive per GEO sample)
        for ( String file : supplementaryFiles ) {
            if ( !isSupportedArchive( file ) ) {
                continue;
            }
            if ( skippedArchives.contains( file ) ) {
                continue;
            }
            try {
                Boolean found = retry( ( ctx ) -> {
                    try ( ArchiveInputStream<?> tis = openSupplementaryFileAsArchiveStream( file, ctx.getAttempt() ) ) {
                        StopWatch timer = StopWatch.createStarted();
                        String barcodesT = null;
                        String featuresT = null;
                        String matrixT = null;
                        long copiedBytes = 0L;
                        int skipped = 0;
                        ArchiveEntry te;
                        while ( ( te = tis.getNextEntry() ) != null ) {
                            if ( te.isDirectory() ) {
                                continue;
                            }
                            // entry name, for display purposes
                            String fullEntryName = file + "!" + te.getName();
                            Path dest;
                            if ( isMexFile( te.getName(), MexFileType.BARCODES ) ) {
                                if ( barcodesT != null ) {
                                    throw new UnsupportedOperationException( String.format( "%s: There is already an entry for barcodes: %s, %s cannot be downloaded.", geoAccession, barcodesT, fullEntryName ) );
                                }
                                if ( barcodeMetadataFileSuffix != null && endsWith( te.getName(), barcodeMetadataFileSuffix ) ) {
                                    throw new UnsupportedOperationException( "Barcode metadata files are not supported." );
                                }
                                dest = sampleDirectory.resolve( "barcodes.tsv.gz" );
                                barcodesT = te.getName();
                            } else if ( isMexFile( te.getName(), MexFileType.FEATURES ) ) {
                                if ( featuresT != null ) {
                                    throw new UnsupportedOperationException( String.format( "%s: There is already an entry for features: %s, %s cannot be downloaded.", geoAccession, featuresT, fullEntryName ) );
                                }
                                featuresT = te.getName();
                                dest = sampleDirectory.resolve( "features.tsv.gz" );
                            } else if ( isMexFile( te.getName(), MexFileType.MATRIX ) ) {
                                if ( matrixT != null ) {
                                    throw new UnsupportedOperationException( String.format( "%s: There is already an entry for matrix: %s, %s cannot be downloaded.", geoAccession, matrixT, fullEntryName ) );
                                }
                                matrixT = te.getName();
                                dest = sampleDirectory.resolve( "matrix.mtx.gz" );
                            } else if ( skipForLargeArchiveEntry( geoAccession, file, te, barcodesT, featuresT, matrixT ) ) {
                                skippedArchives.add( file );
                                break;
                            } else if ( skipForTooManySkippedEntries( geoAccession, ++skipped, file, barcodesT, featuresT, matrixT ) ) {
                                skippedArchives.add( file );
                                break;
                            } else {
                                // skip to the next entry
                                log.debug( "Skipping " + fullEntryName + "." );
                                continue;
                            }
                            if ( existsAndHasExpectedSize( dest, fullEntryName, te.getSize(), false, true ) ) {
                                log.info( String.format( "%s: Skipping copy of %s to %s because it already exists and has expected size of %s.",
                                        geoAccession, fullEntryName, dest, byteCountToDisplaySize( te.getSize() ) ) );
                                if ( isMexFile( te.getName(), MexFileType.MATRIX ) && barcodesT != null && featuresT != null ) {
                                    // same kind of reasoning here that we use in hasSingleCellData(): if we have barcodes,
                                    // features and matrix is already on-disk, we can avoid reading the matrix
                                    break;
                                } else {
                                    continue;
                                }
                            } else if ( Files.exists( dest ) ) {
                                log.info( String.format( "%s: Re-downloading %s to %s because its size is mismatched, was expecting a file of %s.",
                                        geoAccession, fullEntryName, dest, byteCountToDisplaySize( te.getSize() ) ) );
                            }
                            log.info( String.format( "%s: Copying %s to %s...", geoAccession, fullEntryName, dest ) );
                            PathUtils.createParentDirectories( dest );
                            try ( OutputStream os = openGzippedOutputStream( te.getName(), dest ) ) {
                                String what = fullEntryName;
                                if ( ctx.getAttempt() > 0 ) {
                                    what += " (attempt #" + ( ctx.getAttempt() + 1 ) + ")";
                                }
                                long c = IOUtils.copyLarge( new ProgressInputStream( tis, getProgressReporterFactory().createProgressReporter( what, MexDetector.class.getName() ), te.getSize() ), os );
                                os.close();
                                log.info( String.format( "%s: Done copying %s to %s.", geoAccession, fullEntryName, dest ) );
                                if ( !existsAndHasExpectedSize( dest, fullEntryName, te.getSize(), false, true ) ) {
                                    throw new IOException( String.format( "Unexpected size for %s: it should be %d B but %d B were copied.", dest, te.getSize(), c ) );
                                }
                                copiedBytes += c;
                            } catch ( Exception e ) {
                                // only remove the affected file since we might be retrying, if not the whole directory will be removed
                                log.warn( String.format( "%s: MEX file %s could not be downloaded successfully, removing %s...", geoAccession, file, dest ), e );
                                if ( Files.exists( dest ) ) {
                                    PathUtils.deleteFile( dest );
                                }
                                throw e;
                            }
                        }
                        if ( barcodesT != null && featuresT != null && matrixT != null ) {
                            if ( copiedBytes > 0 ) {
                                log.info( String.format( "%s: Done copying MEX files from archive (%s in %s @ %s).",
                                        geoAccession,
                                        byteCountToDisplaySize( copiedBytes ), timer,
                                        bytePerSecondToDisplaySize( 1000.0 * copiedBytes / timer.getTime() ) ) );
                            }
                            return true;
                        } else if ( sampleDirectory.toFile().exists() ) {
                            log.warn( String.format( "%s: MEX files are incomplete, removing %s...", geoAccession, sampleDirectory ) );
                            PathUtils.deleteDirectory( sampleDirectory );
                        }
                        return false;
                    }
                }, "extracting MEX files from " + file );
                if ( found ) {
                    return sampleDirectory;
                }
            } catch ( Exception e ) {
                // Because we copied file as we traversed the archive, it's possible that not all expected
                // files were encountered, or maybe some of them were encountered twice, thus we need to clean
                // up the directory if that occurs.
                // If we are retrying, do not remove downloaded files to save some time: missing files might be
                // downloaded in the next attempt
                if ( sampleDirectory.toFile().exists() ) {
                    log.warn( String.format( "%s: An error occurred, removing %s...", geoAccession, sampleDirectory ), e );
                    PathUtils.deleteDirectory( sampleDirectory );
                }
                throw e;
            }
        }

        throw new NoSingleCellDataFoundException( "No single-cell data was downloaded for " + geoAccession + "." );
    }

    @Override
    public List<String> getAdditionalSupplementaryFiles( GeoSeries series ) {
        Assert.notNull( series.getGeoAccession() , "must not be null");
        return getAdditionalSupplementaryFiles( series.getGeoAccession(), series.getSupplementaryFiles().stream().filter( f -> !f.endsWith( "_RAW.tar" ) ) );
    }

    @Override
    public List<String> getAdditionalSupplementaryFiles( GeoSample sample ) {
        Assert.notNull( sample.getGeoAccession() , "must not be null");
        return getAdditionalSupplementaryFiles( sample.getGeoAccession(), sample.getSupplementaryFiles().stream() );
    }

    @Override
    public List<String> getAdditionalSupplementaryFiles( GeoSeries series, GeoSample sample ) {
        Assert.notNull( sample.getGeoAccession() , "must not be null");
        return getAdditionalSupplementaryFiles( sample.getGeoAccession(), mergeSupplementaryFiles( series, sample ).stream() );
    }

    private List<String> getAdditionalSupplementaryFiles( String geoAccession, Stream<String> supplementaryFiles ) {
        return supplementaryFiles
                .flatMap( file -> {
                    if ( !isSupportedArchive( file ) ) {
                        return Stream.of( file );
                    }
                    //extract files in tar
                    try {
                        return retry( ( ctx ) -> {
                            try ( ArchiveInputStream<?> tis = openSupplementaryFileAsArchiveStream( file, ctx.getAttempt() ) ) {
                                List<String> files = new ArrayList<>();
                                ArchiveEntry entry;
                                while ( ( entry = tis.getNextEntry() ) != null ) {
                                    if ( entry.isDirectory() ) {
                                        continue;
                                    }
                                    if ( skipForLargeArchiveEntry( geoAccession, file, entry, null, null, null ) ) {
                                        break;
                                    }
                                    // check for common mistakes from submitters
                                    if ( FilenameUtils.getName( entry.getName() ).equals( ".DS_Store" )
                                            || FilenameUtils.getName( entry.getName() ).startsWith( "._" )
                                            || FilenameUtils.getName( entry.getName() ).equals( "index.html" ) ) {
                                        continue;
                                    }
                                    // add a {file}! prefix to make it clear it was found inside an archive, this
                                    // syntax is similar to how Java refers to files within JAR.
                                    // TODO: check if file are URL-encoded in GEO metadata, in which case a '!'
                                    //       could never appear
                                    files.add( file + "!/" + entry.getName() );
                                }
                                return files.stream();
                            }
                        }, "looking for additional supplementary files in " + file );
                    } catch ( IOException e ) {
                        log.error( String.format( "%s: Failed to read archive %s, will move on to the next supplementary material...",
                                geoAccession, file ), e );
                        return Stream.of( file );
                    }
                } )
                .filter( this::isAdditionalSupplementaryFile )
                .collect( Collectors.toList() );
    }

    private boolean isAdditionalSupplementaryFile( String f ) {
        return !isMexFile( f, MexFileType.FEATURES )
                && !isMexFile( f, MexFileType.BARCODES )
                && !isMexFile( f, MexFileType.MATRIX );
    }

    @Override
    public SingleCellDataLoader getSingleCellDataLoader( GeoSeries series, SingleCellDataLoaderConfig config ) throws NoSingleCellDataFoundException {
        Assert.notNull( series.getGeoAccession() , "must not be null");
        Assert.notNull( getDownloadDirectory(), "A download directory must be set." );
        MexSingleCellDataLoader loader = new GeoMexSingleCellDataLoaderConfigurer( getDownloadDirectory(), series, singleCellDataTransformationFactory )
                .configureLoader( config );
        if ( loader.getSampleNames().isEmpty() ) {
            NoSingleCellDataFoundException ex = new NoSingleCellDataFoundException( "No single-cell data was found for " + series.getGeoAccession() );
            try {
                loader.close();
            } catch ( Exception e ) {
                ex.addSuppressed( e );
            }
            throw ex;
        }
        return loader;
    }

    private enum MexFileType {
        BARCODES,
        FEATURES,
        MATRIX
    }

    private boolean isMexFile( String name, MexFileType type ) {
        switch ( type ) {
            case BARCODES:
                return endsWith( name, barcodesFileSuffix )
                        // this is used for combined references
                        || ( barcodeMetadataFileSuffix != null && ( endsWith( name, barcodeMetadataFileSuffix ) ) );
            case FEATURES:
                return endsWith( name, featuresFileSuffix )
                        // older version of 10X pipeline uses genes.tsv, we import it as features.tsv
                        || ( genesFileSuffix != null && endsWith( name, genesFileSuffix ) );
            case MATRIX:
                return endsWith( name, matrixFileSuffix );
            default:
                return false;
        }
    }

    private boolean endsWith( String filename, String suffix ) {
        return FileSystems.getDefault()
                .getPathMatcher( "glob:*" + suffix + "{,.gz}" )
                .matches( Paths.get( filename ).getFileName() );
    }

    /**
     * Check if a supplementary file should be skipped given an archive entry that has to be consumed.
     */
    private boolean skipForLargeArchiveEntry( String geoAccession, String file, ArchiveEntry te, @Nullable String barcodesT, @Nullable String featuresT, @Nullable String matrixT ) {
        if ( maxEntrySizeInArchiveToSkip == -1 || te.getSize() <= maxEntrySizeInArchiveToSkip )
            return false;
        String m = String.format( "%s: %s has an entry %s of %s exceeding %s",
                geoAccession, file, te.getName(), byteCountToDisplaySize( te.getSize() ), byteCountToDisplaySize( maxEntrySizeInArchiveToSkip ) );
        if ( barcodesT == null && featuresT == null && matrixT == null ) {
            log.warn( m + ", the rest of the archive will be ignored." );
            return true;
        } else {
            log.warn( m + ", but a MEX file was already found, the rest of the archive will be read." );
            return false;
        }
    }

    /**
     * Check if enough entries have been skipped to ignore the whole archive.
     */
    private boolean skipForTooManySkippedEntries( String geoAccession, int skipped, String file, @Nullable String barcodesT, @Nullable String featuresT, @Nullable String matrixT ) {
        if ( maxNumberOfEntriesToSkip == -1 || skipped < maxNumberOfEntriesToSkip ) {
            return false;
        }
        String m = String.format( "%s: %d entries have been skipped from %s", geoAccession, skipped, file );
        if ( barcodesT == null && featuresT == null && matrixT == null ) {
            log.warn( m + ", the rest of the archive will be ignored." );
            return true;
        } else if ( skipped == maxNumberOfEntriesToSkip ) {
            log.warn( m + ", but a MEX file was already found, the rest of the archive will be read." );
            return false;
        } else {
            return false; // already warned
        }
    }

    /**
     * Check if a given file is a supported archive format.
     */
    private boolean isSupportedArchive( String file ) {
        return file.endsWith( ".tar" ) || file.endsWith( ".tar.gz" ) || file.endsWith( ".zip" );
    }

    /**
     * Open a given file as an archive stream.
     */
    private ArchiveInputStream<?> openSupplementaryFileAsArchiveStream( String file, int attempt ) throws IOException {
        if ( file.endsWith( ".zip" ) ) {
            return new ZipArchiveInputStream( openSupplementaryFileAsStream( file, attempt, false ) );
        } else if ( file.endsWith( ".tar" ) ) {
            return new TarArchiveInputStream( openSupplementaryFileAsStream( file, attempt, false ) );
        } else if ( file.endsWith( ".tar.gz" ) ) {
            return new TarArchiveInputStream( openSupplementaryFileAsStream( file, attempt, true ) );
        } else {
            throw new IllegalArgumentException( "No idea how to open " + file );
        }
    }

    private OutputStream openGzippedOutputStream( String name, Path dest ) throws IOException {
        if ( name.endsWith( ".gz" ) ) {
            return Files.newOutputStream( dest );
        } else {
            return new GZIPOutputStream( Files.newOutputStream( dest ) );
        }
    }

    /**
     * Pick the 10x HDF5 matrix of a sample, if it has one. When there is both a filtered and a raw one, the filtered one
     * is used.
     *
     * @throws UnsupportedOperationException if the sample has several 10x HDF5 matrices and the choice is ambiguous
     */
    @Nullable
    private String selectTenXH5( String geoAccession, Collection<String> supplementaryFiles ) {
        List<String> h5 = supplementaryFiles.stream().filter( TenXH5ToMex::isTenXH5 ).sorted().collect( Collectors.toList() );
        if ( h5.size() <= 1 ) {
            return h5.isEmpty() ? null : h5.get( 0 );
        }
        List<String> filtered = h5.stream().filter( f -> f.toLowerCase().contains( "filtered_feature_bc_matrix" ) ).collect( Collectors.toList() );
        if ( filtered.size() == 1 ) {
            log.info( geoAccession + ": Several 10x HDF5 matrices found (" + String.join( ", ", h5 ) + "), using the filtered one." );
            return filtered.get( 0 );
        }
        throw new UnsupportedOperationException( geoAccession + ": There are several 10x HDF5 matrices and none can be picked: " + String.join( ", ", h5 ) );
    }

    /**
     * Download a 10x HDF5 matrix and write it as the three MEX files of the sample directory.
     * <p>
     * The source URL is recorded next to the files so that a later download of the same file is skipped, and a
     * different one (or files left by an earlier download of something else) is replaced.
     */
    private Path downloadTenXH5( String geoAccession, String file, Path sampleDirectory ) throws IOException {
        Path marker = sampleDirectory.resolve( "source-10x-h5.txt" );
        if ( Files.exists( marker ) && file.equals( Files.readString( marker ).trim() )
                && Files.exists( sampleDirectory.resolve( "barcodes.tsv.gz" ) )
                && Files.exists( sampleDirectory.resolve( "features.tsv.gz" ) )
                && Files.exists( sampleDirectory.resolve( "matrix.mtx.gz" ) ) ) {
            log.info( String.format( "%s: Skipping download of %s because it was already converted to MEX in %s.", geoAccession, file, sampleDirectory ) );
            return sampleDirectory;
        }
        log.info( String.format( "%s: Downloading the 10x HDF5 matrix %s and converting it to MEX...", geoAccession, file ) );
        if ( Files.exists( sampleDirectory ) ) {
            // whatever is there was not made from this file
            PathUtils.deleteDirectory( sampleDirectory );
        }
        Files.createDirectories( sampleDirectory );
        Path h5 = sampleDirectory.resolve( "matrix.h5" );
        try {
            long expectedContentLength = file.endsWith( ".gz" ) ? -1 : getSizeInBytes( file );
            retry( ( ctx ) -> {
                StopWatch timer = StopWatch.createStarted();
                try ( InputStream is = openSupplementaryFileAsStream( file, ctx.getAttempt(), true );
                        OutputStream os = Files.newOutputStream( h5 ) ) {
                    long downloadedBytes = IOUtils.copyLarge( is, os );
                    log.info( String.format( "%s: Done downloading %s (%s in %s).", geoAccession, file, byteCountToDisplaySize( downloadedBytes ), timer ) );
                    if ( expectedContentLength != -1 && downloadedBytes != expectedContentLength ) {
                        throw new IOException( String.format( "Unexpected size for %s: %d B were expected but %d were copied.", h5, expectedContentLength, downloadedBytes ) );
                    }
                    return null;
                }
            }, "downloading " + file + " to " + h5 + " for " + geoAccession );
            TenXH5ToMex.convert( h5, sampleDirectory );
            Files.delete( h5 );
            Files.writeString( marker, file + "\n" );
            return sampleDirectory;
        } catch ( Exception e ) {
            log.warn( String.format( "%s: An error occurred, removing %s...", geoAccession, sampleDirectory ), e );
            PathUtils.deleteDirectory( sampleDirectory );
            throw e;
        }
    }

    /**
     * Merge the series-level supplementary files into a sample's.
     * <p>
     * A series-level file is shared by every sample, so only what samples can legitimately share is merged: a features
     * file, or anything at all when the series has a single sample. Series-level barcodes, matrices and archives are
     * left out, otherwise each sample that has no MEX files of its own is given the same matrix (as in GSE224955, whose
     * samples only have per-sample .h5 files next to a series-level counts archive).
     */
    Set<String> mergeSupplementaryFiles( GeoSeries series, GeoSample sample ) {
        Set<String> mergedSupplementaryFiles = new HashSet<>( sample.getSupplementaryFiles() );
        boolean singleSample = series.getSamples().size() <= 1;
        List<String> left = new ArrayList<>();
        series.getSupplementaryFiles().stream()
                // omit this, otherwise it might get looked up, and it's redundant since it contains the supplementary
                // materials from all the samples
                .filter( f -> !f.endsWith( "_RAW.tar" ) )
                .forEach( f -> {
                    if ( singleSample || isMexFile( f, MexFileType.FEATURES ) ) {
                        mergedSupplementaryFiles.add( f );
                    } else if ( isMexFile( f, MexFileType.BARCODES ) || isMexFile( f, MexFileType.MATRIX ) || isSupportedArchive( f ) ) {
                        left.add( f );
                    }
                } );
        if ( !left.isEmpty() ) {
            log.warn( sample.getGeoAccession() + ": Not using the series-level files " + String.join( ", ", left )
                    + " for this sample, they are shared by all " + series.getSamples().size() + " samples of "
                    + series.getGeoAccession() + "." );
        }
        return mergedSupplementaryFiles;
    }
}
