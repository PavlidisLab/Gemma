/*
 * The Gemma project
 *
 * Copyright (c) 2011 University of British Columbia
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS,  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */
package ubic.gemma.core.analysis.preprocess.batcheffects;

import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ubic.gemma.core.loader.expression.geo.fetcher.RawDataFetcher;
import ubic.gemma.core.security.audit.AuditedOnError;
import ubic.gemma.model.common.auditAndSecurity.AuditEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.BatchInformationFetchingEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.BatchInformationMissingEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.FailedBatchInformationFetchingEvent;
import ubic.gemma.model.common.description.DatabaseEntry;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.experiment.*;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditEventService;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditTrailService;
import ubic.gemma.persistence.service.expression.bioAssay.BioAssayService;
import ubic.gemma.persistence.service.expression.experiment.ExperimentalFactorService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Retrieve batch information from the data source, if possible, and populate it into experiments.
 *
 * @author paul
 */
@Service
@Slf4j
public class BatchInfoPopulationServiceImpl implements BatchInfoPopulationService {

    /**
     * String to use to delimit FASTQ headers when there is more than one per sample.
     */
    static final String MULTIFASTQHEADER_DELIMITER = ";;;";
    /**
     * Delete unpacked raw microarray data files when done? The zipped/tarred archived will be left alone anyway.
     */
    private static final boolean CLEAN_UP = true;
    /**
     * we have files named like GSE1234.fastq-headers-table.txt; specified in our RNA-seq pipelineF
     */
    static final String FASTQHEADERSFILE_SUFFIX = ".fastq-headers-table.txt";

    @Autowired
    private AuditEventService auditEventService;
    @Autowired
    private AuditTrailService auditTrailService;
    @Autowired
    private BatchInfoPopulationHelperService batchInfoPopulationHelperService = null;
    @Autowired
    private BioAssayService bioAssayService;
    @Autowired
    private ExperimentalFactorService experimentalFactorService = null;
    @Autowired
    private ExpressionExperimentService expressionExperimentService = null;
    @Autowired
    private ExpressionExperimentBatchInformationService expressionExperimentBatchInformationService;

    @Setter
    @Value("${gemma.fastq.headers.dir}")
    private Path fastqHeadersDir;

    @Override
    @Transactional
    // Repeatable @AuditedOnError: dispatch by exception type. A
    // BatchInfoMissingException → BatchInformationMissingEvent (informational
    // "we tried but couldn't find batch data"); any other Throwable →
    // FailedBatchInformationFetchingEvent (actual failure). The aspect picks
    // the MOST-SPECIFIC matching declaration, so BatchInfoMissingException
    // (which extends BatchInfoPopulationException) routes correctly even
    // though the default Throwable.class declaration also matches.
    @AuditedOnError( value = BatchInformationMissingEvent.class, exception = BatchInfoMissingException.class )
    @AuditedOnError( value = FailedBatchInformationFetchingEvent.class )
    public boolean fillBatchInformation( ExpressionExperiment ee, boolean force ) throws BatchInfoPopulationException {

        ee = expressionExperimentService.thawLite( ee );

        boolean isRNASeq = expressionExperimentService.isRNASeq( ee );
        boolean needed = force || this.needToRun( ee, isRNASeq );

        if ( !needed ) {
            BatchInfoPopulationServiceImpl.log
                    .info( "Study already has batch information, or it is known to be unavailable; use 'force' to override" );
            return true;
        }

        Collection<File> files = null;
        try {
            if ( isRNASeq ) {
                return this.createBatchFactorFromFASTQHeaders( ee );
            } else {
                // microarray case
                files = this.fetchRawDataFiles( ee );
                if ( files == null || files.isEmpty() ) {
                    throw new BatchInfoMissingException( ee, "No file were found." );
                }
                this.getBatchDataFromRawFiles( ee, files );
                return true;
            }
        } catch ( BatchInfoPopulationException e ) {
            // Re-throw verbatim (covers BatchInfoMissingException too). The
            // @AuditedOnError aspect writes the appropriate Failed*/Missing
            // event row after the @AfterThrowing advice fires.
            throw e;
        } catch ( Exception e ) {
            // Unexpected runtime — wrap so the declared throws clause is
            // satisfied. The aspect will emit a FailedBatchInformationFetchingEvent
            // for the WRAPPED BatchInfoPopulationException (matches the default
            // Throwable.class declaration above).
            throw new BatchInfoPopulationException( ee, e );
        } finally {
            if ( BatchInfoPopulationServiceImpl.CLEAN_UP && files != null ) {
                for ( File file : files ) {
                    FileUtils.deleteQuietly( file );
                }
            }
        }
    }

    /**
     * Currently only supports GEO
     *
     * @param  ee ee
     * @return local file
     */
    private Collection<File> fetchRawDataFiles( ExpressionExperiment ee ) {
        RawDataFetcher fetcher = new RawDataFetcher();
        DatabaseEntry accession = ee.getAccession();
        if ( accession == null ) {
            BatchInfoPopulationServiceImpl.log.warn( "No accession for " + ee.getShortName() );
            return new HashSet<>();
        }
        return fetcher.fetch( accession.getAccession() );
    }

    /**
     * Look for batch information and create a Factor for batch if there is more than one batch.
     */
    private boolean createBatchFactorFromFASTQHeaders( ExpressionExperiment ee ) {
        // Read and store header data.
        // map of sample ID to raw headers
        Map<String, String> rawHeaders;
        try {
            rawHeaders = readFastqHeaders( ee );
        } catch ( IOException e ) {
            throw new BatchInfoMissingException( ee, "Failed to locate FASTQ header information", e );
        }

        if ( rawHeaders == null || rawHeaders.isEmpty() ) {
            throw new BatchInfoMissingException( ee, "FASTQ header file was empty." );
        }

        Map<BioMaterial, String> headers = assignRawHeadersToSamples( ee, rawHeaders );

        // Create batch factor. Build the replacement BEFORE removing what is there: if the build fails, the
        // experiment keeps the batch factor it already had rather than being left with none.
        List<ExperimentalFactor> existing = existingBatchFactors( ee );

        ExperimentalFactor bf;
        try {
            bf = batchInfoPopulationHelperService.createRnaSeqBatchFactor( ee, headers );
        } catch ( FASTQHeadersPresentButNotUsableException e ) {
            // Audit row written by @AuditedOnError on the helper (proxy
            // boundary, REQUIRES_NEW). Treat as "no batch factor" — do NOT
            // rethrow, otherwise the outer @AuditedOnError on
            // fillBatchInformation would also fire a Failed*Event.
            log.info( "Batches unable to be determined from headers: " + ee );
            return false;
        } catch ( SingletonBatchesException e ) {
            // Same as above: audit emitted by @AuditedOnError on the helper.
            log.info( "At least one singleton batch: " + ee + " " + e.getMessage() );
            return false;
        }

        removeBatchFactors( ee, existing );

        if ( bf != null ) {
            if ( bf.getId() == null ) { // hack to signal a single batch
                // Branch-extracted: dispatch through the helper bean so the @Audited
                // aspect can emit a single deterministic event class per call.
                batchInfoPopulationHelperService.recordSingleBatchDetermination( ee,
                        "Single batch experiment (RNA-seq experiment, most likely a single lane)" );
            } else {
                batchInfoPopulationHelperService.recordBatchInformationFetched( ee,
                        bf.getFactorValues().size() + " batches." );
            }
        }


        return true;
    }

    /**
     * For microarray case
     *
     * @param  files Local copies of raw data files obtained from the data provider (e.g. GEO), adds audit event.
     * @param  ee    ee
     */
    private void getBatchDataFromRawFiles( ExpressionExperiment ee, Collection<File> files ) throws BatchInfoPopulationException {
        BatchInfoParser batchInfoParser = new BatchInfoParser();
        ee = expressionExperimentService.thaw( ee );

        if ( ee.getAccession() == null ) {
            // in fact, currently it has to be from GEO.
            throw new IllegalArgumentException(
                    "The experiment does not seem to be from an external source that would have batch information available." );
        }
        Map<BioMaterial, Date> dates = batchInfoParser.getBatchInfo( ee, files );

        // as above: build first, so a failure leaves the existing batch factor in place
        List<ExperimentalFactor> existing = existingBatchFactors( ee );

        ExperimentalFactor factor = batchInfoPopulationHelperService.createBatchFactor( ee, dates );

        removeBatchFactors( ee, existing );

        // we don't make a batch factor if there is just one batch.
        int numberOfBatches = factor == null || factor.getFactorValues().isEmpty() ? 1 : factor.getFactorValues().size();

        List<Date> allDates = new ArrayList<>( dates.values() );
        Collections.sort( allDates );
        String datesString = StringUtils.join( allDates, MULTIFASTQHEADER_DELIMITER );

        BatchInfoPopulationServiceImpl.log
                .info( "Got batch information for: " + ee.getShortName() + ", with " + numberOfBatches
                        + " batches." );

        if ( numberOfBatches == 1 ) {
            // Branch-extracted: dispatch through the helper bean so the @Audited
            // aspect can emit a single deterministic event class per call. The
            // dates-of-runs detail string is folded into the note since the
            // typed @Audited path uses addUpdateEventWithPayload, which has no
            // separate detail column.
            batchInfoPopulationHelperService.recordSingleBatchDetermination( ee,
                    "Single batch experiment; dates of sample runs: " + datesString );
        } else {
            batchInfoPopulationHelperService.recordBatchInformationFetched( ee,
                    batchInfoParser.getScanDateExtractor().getClass().getSimpleName() + "; " + numberOfBatches
                            + " batches; dates of sample runs: " + datesString );
        }
    }

    /**
     * Assign raw FASTQ headers to individual samples.
     *
     * @param  ee          experiment
     * @return map of Biomaterial to header
     */
    private Map<BioMaterial, String> assignRawHeadersToSamples( ExpressionExperiment ee, Map<String, String> rawHeaders ) {
        Map<BioMaterial, String> headers = new HashMap<>();

        if ( rawHeaders == null || rawHeaders.isEmpty() ) return null;

        for ( BioAssay ba : ee.getBioAssays() ) {
            String key = findHeaderKey( ba, rawHeaders );

            if ( key == null ) {
                throw new IllegalStateException( "There was no header information for " + ba );
            }

            String h = rawHeaders.get( key );

            if ( StringUtils.isBlank( h ) ) {
                throw new IllegalStateException( "There was no header information for " + ba );
            }

            headers.put( ba.getSampleUsed(), h );

            ba.setFastqHeaders( h );

            //  TODO we could use this as an opportunity to update the "original platform" if it is not populated
            // if ( ba.getOriginalPlatform() == null ) {
            //
            // }

            // Note: for microarray processing dates, we persist in the Biomaterialservice.associateBatchFactor.
            // The difference for RNAseq is that we want to store the entire header, which includes parts that are not needed for the batch information.
            bioAssayService.update( ba );

        }

        return headers;
    }

    /**
     * Find the entry of the header table that belongs to a sample. A sample with an accession (e.g. GSM) is matched on
     * it; a sample without one (e.g. from a flat-file import) is matched on the name of its bioassay, then of its
     * biomaterial. No accession is made up.
     *
     * @return the key into rawHeaders, or null if the sample has no entry
     */
    static String findHeaderKey( BioAssay ba, Map<String, String> rawHeaders ) {
        if ( ba.getAccession() != null && rawHeaders.containsKey( ba.getAccession().getAccession() ) ) {
            return ba.getAccession().getAccession();
        }
        if ( ba.getName() != null && rawHeaders.containsKey( ba.getName() ) ) {
            return ba.getName();
        }
        if ( ba.getSampleUsed() != null && ba.getSampleUsed().getName() != null
                && rawHeaders.containsKey( ba.getSampleUsed().getName() ) ) {
            return ba.getSampleUsed().getName();
        }
        return null;
    }

    /**
     * @param  ee     ee
     * @param  rnaSeq if the data set is RNAseq
     * @return true if it needs processing and data is available
     */
    private boolean needToRun( ExpressionExperiment ee, boolean rnaSeq ) {

        if ( rnaSeq ) {
            return !expressionExperimentBatchInformationService.checkHasBatchInfo( ee );
        }

        if ( ee.getAccession() == null || StringUtils.isBlank( ee.getAccession().getAccession() ) ) {
            BatchInfoPopulationServiceImpl.log.info( ee
                    + " lacks an external accession to use for fetching, will not attempt to fetch raw data files." );
            return false;
        }

        AuditEvent e = auditEventService.getLastEvent( ee, BatchInformationFetchingEvent.class );
        if ( e == null )
            return true;

        if ( e.getEventType() instanceof FailedBatchInformationFetchingEvent )
            return true; // worth trying
        // again perhaps

        // on occasions the files appear or were missed the first time ...? GSE20842
        if ( e.getEventType() instanceof BatchInformationMissingEvent ) {
            RawDataFetcher fetcher = new RawDataFetcher();
            return fetcher.checkForFile( ee.getAccession().getAccession() );
        }

        return false; // already did it.

    }

    /**
     * Expects to find a file with the following 5 tab-delimited fields (and no header):
     *
     * <ol>
     * <li>GEO Sample ID
     * <li>SRA sample ID
     * <li>GEO platform ID
     * <li>SRA URL
     * <li>Header(s) delimited by MULTIFASTQHEADER_DELIMITER
     * </ol>
     *
     * Example
     *
     * <pre>
     * GSM2083854 SRR3212828 GPL17021 https://www.ncbi.nlm.nih.gov/sra?term=SRX1620346 @SRR3212828.1.1 1 length=101
     * </pre>
     *
     * @param  ee experiment
     * @return map of GEO id to headers, including the platform ID
     */
    private Map<String, String> readFastqHeaders( ExpressionExperiment ee ) throws IOException {
        // GSE1234.fastq-headers-table.txt, or <shortName>.fastq-headers-table.txt for an experiment without an accession
        Path headerFile = null;
        if ( ee.getAccession() != null ) {
            headerFile = fastqHeadersDir.resolve( ee.getAccession().getAccession() + FASTQHEADERSFILE_SUFFIX );
        }
        if ( headerFile == null || !Files.isReadable( headerFile ) ) {
            headerFile = fastqHeadersDir.resolve( ee.getShortName() + FASTQHEADERSFILE_SUFFIX );
        }

        if ( !Files.isReadable( headerFile ) ) {
            throw new IOException( "No header file for " + ee );
        }

        return readFastqHeaders( headerFile );
    }

    /**
     * Exposed for testing
     *
     * @param  headerFile path to the header file to parse
     * @return map of GEO id to headers, including the platform ID
     */
    static Map<String, String> readFastqHeaders( Path headerFile ) throws IOException {
        Map<String, String> result = new HashMap<>();
        try ( BufferedReader br = Files.newBufferedReader( headerFile ) ) {
            String line;
            while ( ( line = br.readLine() ) != null ) {

                String[] fields = StringUtils.split( line, "\t" );

                if ( fields.length < 5 ) {
                    continue;
                }

                String geoID = fields[0];
                String geoPlatformID = fields[2]; // we may use this if the headers are not usable.
                String headers = fields[4]; // this may be FAILURE (possibly more than once)

                result.put( geoID, geoPlatformID + MULTIFASTQHEADER_DELIMITER + headers );
            }

        }

        return result;
    }

    /**
     * Remove every existing batch factor, if any. This is really only relevant in a 'force' situation.
     * <p>
     * All of them are removed, not just the first: a design that already carries more than one batch
     * factor would otherwise keep the extras and end up with two after the fresh one is created. As of
     * 2026-08-22 prod holds 24 such designs (18 with two batch factors, 6 with three), so the
     * more-than-one case is real rather than defensive.
     *
     * @param ee ee
     */
    /**
     * The batch factors an experiment carries right now.
     * <p>
     * Snapshot these BEFORE building a replacement and hand the list to
     * {@link #removeBatchFactors(ExpressionExperiment, List)} afterwards. Removing by "is a batch factor" after the
     * build would take the new one out along with the old.
     */
    private List<ExperimentalFactor> existingBatchFactors( ExpressionExperiment ee ) {
        ExperimentalDesign ed = ee.getExperimentalDesign();

        if ( ed == null ) {
            log.warn( ee + " does not have an experimental design, cannot remove batch factor." );
            return Collections.emptyList();
        }

        // collect first, mutate after: remove() takes the factor out of ed.getExperimentalFactors(),
        // which is the collection being walked here.
        List<ExperimentalFactor> existing = new ArrayList<>();

        for ( ExperimentalFactor ef : ed.getExperimentalFactors() ) {

            if ( ExperimentFactorUtils.isBatchFactor( ef ) ) {
                existing.add( ef );
            }
        }

        if ( existing.size() > 1 ) {
            BatchInfoPopulationServiceImpl.log.warn( ee + " has " + existing.size()
                    + " batch factors; removing all of them." );
        }

        return existing;
    }

    private void removeBatchFactors( ExpressionExperiment ee, List<ExperimentalFactor> toRemove ) {
        if ( toRemove.isEmpty() ) {
            return;
        }
        BatchInfoPopulationServiceImpl.log.info( "Removing existing batch factor(s): " + toRemove );
        experimentalFactorService.remove( toRemove );
        ee.getExperimentalDesign().getExperimentalFactors().removeAll( toRemove );
        this.expressionExperimentService.update( ee );
    }

}
