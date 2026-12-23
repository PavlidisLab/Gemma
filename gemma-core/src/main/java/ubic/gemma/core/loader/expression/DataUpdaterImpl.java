/*
 * The Gemma project
 *
 * Copyright (c) 2012 University of British Columbia
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */
package ubic.gemma.core.loader.expression;

import cern.colt.list.DoubleArrayList;
import cern.colt.matrix.DoubleMatrix1D;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ubic.gemma.core.util.matrix.DenseDoubleMatrix;
import ubic.gemma.core.util.matrix.DoubleMatrix;
import ubic.gemma.core.analysis.preprocess.convert.QuantitationTypeConversionException;
import ubic.gemma.core.analysis.preprocess.convert.QuantitationTypeConversionUtils;
import ubic.gemma.core.analysis.preprocess.detect.QuantitationTypeDetectionException;
import ubic.gemma.core.util.math.DescriptiveWithMissing;
import ubic.gemma.core.util.math.MatrixStats;
import ubic.gemma.core.analysis.preprocess.PreprocessorService;
import ubic.gemma.core.analysis.preprocess.VectorMergingService;
import ubic.gemma.core.security.audit.Audited;
import ubic.gemma.core.security.audit.AuditedOnError;
import ubic.gemma.core.datastructure.matrix.ExpressionDataDoubleMatrix;
import ubic.gemma.core.loader.expression.arrayDesign.AffyChipTypeExtractor;
import ubic.gemma.core.loader.expression.geo.fetcher.RawDataFetcher;
import ubic.gemma.core.loader.expression.geo.model.GeoPlatform;
import ubic.gemma.core.loader.expression.geo.service.GeoService;
import ubic.gemma.core.loader.expression.sequencing.SequencingMetadata;
import ubic.gemma.model.common.auditAndSecurity.AuditEvent;
import ubic.gemma.model.common.auditAndSecurity.Auditable;
import ubic.gemma.model.common.auditAndSecurity.eventType.*;
import ubic.gemma.model.common.quantitationtype.*;
import ubic.gemma.model.expression.arrayDesign.ArrayDesign;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.bioAssayData.BioAssayDimension;
import ubic.gemma.model.expression.bioAssayData.RawExpressionDataVector;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.designElement.CompositeSequence;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.analysis.expression.pca.PrincipalComponentAnalysisService;
import ubic.gemma.persistence.service.analysis.expression.sampleCoexpression.SampleCoexpressionAnalysisService;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditEventService;
import ubic.gemma.persistence.service.common.quantitationtype.QuantitationTypeService;
import ubic.gemma.persistence.service.expression.arrayDesign.ArrayDesignService;
import ubic.gemma.persistence.service.expression.bioAssay.BioAssayService;
import ubic.gemma.persistence.service.expression.bioAssayData.BioAssayDimensionService;
import ubic.gemma.persistence.service.expression.bioAssayData.RawAndProcessedExpressionDataVectorService;
import ubic.gemma.persistence.service.expression.bioAssayData.RawExpressionDataVectorService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;
import ubic.gemma.persistence.util.IdentifiableUtils;

import org.springframework.lang.Nullable;
import java.io.File;
import java.io.IOException;
import java.util.*;

/**
 * Update or fill in the data associated with an experiment. Cases include reprocessing data from CEL files (Affymetrix,
 * GEO only), inserting data for RNA-seq data sets but also generic cases where data didn't come from GEO and we need to
 * add or replace data.
 * For loading experiments from flat files, see SimpleExpressionDataLoaderService
 *
 * @author paul
 */
@Service
public class DataUpdaterImpl implements DataUpdater {

    private static final Log log = LogFactory.getLog( DataUpdaterImpl.class );
    private static final int POSTPROCESS_MAX_ATTEMPTS = 3;

    /**
     * This bean, through its proxy, so that calls from one of its methods to an audited one record the event.
     * {@code @Lazy} breaks the self-reference cycle at construction.
     */
    @Lazy
    @Autowired
    private DataUpdater self;

    @Autowired
    private ArrayDesignService arrayDesignService;

    @Autowired
    private BioAssayDimensionService assayDimensionService;

    @Autowired
    private AuditEventService auditEventService;

    @Autowired
    private BioAssayDimensionService bioAssayDimensionService;

    @Autowired
    private BioAssayService bioAssayService;

    @Autowired
    private ExpressionExperimentPlatformSwitchService experimentPlatformSwitchService;

    @Autowired
    private ExpressionExperimentService experimentService;

    @Autowired
    private GeoService geoService;

    @Autowired
    private PrincipalComponentAnalysisService pcaService;

    @Autowired
    private PreprocessorService preprocessorService;

    /** Base delay before retrying post-processing after a database lock failure; adjustable for tests. */
    long postprocessRetryDelayMillis = 5000;

    @Autowired
    private QuantitationTypeService qtService;

    @Autowired
    private RawExpressionDataVectorService rawExpressionDataVectorService;

    @Autowired
    private SampleCoexpressionAnalysisService sampleCorService;

    @Autowired
    private VectorMergingService vectorMergingService;

    @Autowired
    private RawAndProcessedExpressionDataVectorService rawAndProcessedExpressionDataVectorService;

    @Autowired
    private DataUpdaterAuditService dataUpdaterAuditService;

    /**
     * Affymetrix: Use to bypass the automated running of apt-probeset-summarize. For example if GEO doesn't have
     * them and we ran apt-probeset-summarize ourselves, or if some GEO files were corrupted (in which case the file
     * used here must have blank columns added with headers for the unused samples).
     * Must be single-platform. Will switch the data set to use the "right" platform when the one originally used was
     * an alt CDF or exon-level, so be sure never to use an alt CDF
     * for processing raw data.
     *
     * @param ee                  ee
     * @param pathToAptOutputFile file, presumed to be analyzed using the "right" platform (not an alt CDF or
     *                            exon-level)
     * @throws IOException when IO problems occur.
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void addAffyDataFromAPTOutput( ExpressionExperiment ee, String pathToAptOutputFile ) throws IOException {

        Collection<ArrayDesign> ads = experimentService.getArrayDesignsUsed( ee );
        if ( ads.size() > 1 ) {
            throw new IllegalArgumentException(
                    "Can't handle experiments with more than one platform when passing APT output file" );
        }

        ArrayDesign originalPlatform = ads.iterator().next();

        ee = experimentService.thaw( ee );

        ArrayDesign targetPlatform = this.getAffymetrixTargetPlatform( originalPlatform );
        AffyPowerToolsProbesetSummarize apt = new AffyPowerToolsProbesetSummarize();

        Collection<RawExpressionDataVector> vectors = apt
                .processData( ee, pathToAptOutputFile, targetPlatform, originalPlatform, ee.getBioAssays() );

        if ( vectors.isEmpty() ) {
            throw new IllegalStateException( "No vectors were returned for " + ee );
        }

        experimentService.replaceAllRawDataVectors( ee, vectors );

        if ( !targetPlatform.equals( originalPlatform ) ) {

            // Switch ALL bioassays to the target platform.
            int numSwitched = this.switchBioAssaysToTargetPlatform( ee, targetPlatform, null );

            // ExpressionExperimentPlatformSwitchEvent written by @Audited on
            // DataUpdaterAuditService.recordPlatformSwitch via AuditedAspect.
            dataUpdaterAuditService.recordPlatformSwitch( ee,
                    "Switched " + numSwitched + " bioassays in course of updating vectors using AffyPowerTools (from "
                            + originalPlatform.getShortName() + " to " + targetPlatform.getShortName() + ")" );
        }

        // DataReplacedEvent written by @Audited on DataUpdaterAuditService.recordDataReplaced
        // via AuditedAspect. The hoist was required because self-invocation (this.audit(...)
        // of a private helper) is invisible to Spring AOP -- see DataUpdaterAuditService.
        dataUpdaterAuditService.recordDataReplaced( ee,
                "Data vector input from APT output file " + pathToAptOutputFile + " on " + targetPlatform );

        this.postprocess( ee, "replaced" );
    }

    /**
     * RNA-seq: Replaces data. Starting with the count data, we compute the log2cpm, which is the preferred quantitation
     * type we use internally. Counts and FPKM (if provided) are stored in addition.
     * <p>
     * Rows (genes) that have all zero counts are ignored entirely.
     *
     * @param ee                  ee
     * @param targetArrayDesign   - this should be one of the "Generic" gene-based platforms. The data set will be
     *                            switched to use it.
     * @param countMatrix         Representing 'raw' counts (added after rpkm, if provided).
     * @param rpkmMatrix          Representing per-gene normalized data, optional (RPKM or FPKM)
     * @param sequencingMetadata  sequencing metadata
     *                                                                                  TODO: have per-assay sequencing metadata
     * @param allowMissingSamples if true, samples that are missing data will be deleted from the experiment.
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void addCountData( ExpressionExperiment ee, ArrayDesign targetArrayDesign, DoubleMatrix<String, String> countMatrix,
            DoubleMatrix<String, String> rpkmMatrix, Map<BioAssay, SequencingMetadata> sequencingMetadata, boolean allowMissingSamples ) {
        // the caller already went through the proxy, which refused a surrounding transaction
        this.addCountData( ee, targetArrayDesign, countMatrix, rpkmMatrix, sequencingMetadata, allowMissingSamples, false );
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void addCountData( ExpressionExperiment ee, ArrayDesign targetArrayDesign, DoubleMatrix<String, String> countMatrix,
            DoubleMatrix<String, String> rpkmMatrix, Map<BioAssay, SequencingMetadata> sequencingMetadata, boolean allowMissingSamples,
            boolean force ) {
        this.addCountData( ee, targetArrayDesign, countMatrix, rpkmMatrix, sequencingMetadata, allowMissingSamples, force, null );
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void addCountData( ExpressionExperiment ee, ArrayDesign targetArrayDesign, DoubleMatrix<String, String> countMatrix,
            DoubleMatrix<String, String> rpkmMatrix, Map<BioAssay, SequencingMetadata> sequencingMetadata, boolean allowMissingSamples,
            boolean force, @Nullable CountDataSource source ) {

        if ( countMatrix == null )
            throw new IllegalArgumentException( "You must provide count matrix (rpkm is optional)" );

        ee = experimentService.thaw( ee );
        targetArrayDesign = arrayDesignService.thaw( targetArrayDesign );

        Collection<ArrayDesign> ads = experimentService.getArrayDesignsUsed( ee );
        if ( ads.size() > 1 ) {
            /*
             * FIXME: gracefully handle the case of multiplatform RNA-seq. We can switch the data set to the merged
             * platform
             * so it can be run through replaceData() without issues, while recording the originalPlatform.
             * Then it will be switched to the 'generic' gene-level platform.
             */
        }

        // Match the rows to the platform before dealWithMissingSamples, which removes and commits the unmatched
        // samples: a matrix whose rows match no platform element must fail while the experiment is still intact.
        DoubleMatrix<CompositeSequence, BioMaterial> properCountMatrix = this
                .matchElementsToRowNames( targetArrayDesign, countMatrix );
        DoubleMatrix<CompositeSequence, BioMaterial> properRPKMMatrix = rpkmMatrix != null ? this
                .matchElementsToRowNames( targetArrayDesign, rpkmMatrix ) : null;

        // Before dealWithMissingSamples and replaceVectors: both commit, and the old data is gone once they have.
        this.checkLoadCanComplete( ee, countMatrix, properCountMatrix, rpkmMatrix, sequencingMetadata, ads );
        String overriddenProblems = this.checkQuantification( ee, countMatrix, properCountMatrix, sequencingMetadata, force );

        this.dealWithMissingSamples( ee, countMatrix, allowMissingSamples );

        this.matchBioMaterialsToColNames( ee, countMatrix, properCountMatrix );

        assert !properCountMatrix.getColNames().isEmpty();
        assert !properCountMatrix.getRowNames().isEmpty();

        Collection<QuantitationType> oldQts = ee.getQuantitationTypes();

        //    countEEMatrix = this.removeNoDataRows( countEEMatrix );

        QuantitationType log2cpmQt = withSource( this.makelog2cpmQt(), source );
        for ( QuantitationType oldqt : oldQts ) { // use old QT if possible
            if ( oldqt.getName().equals( log2cpmQt.getName() ) ) {
                log2cpmQt = oldqt;
                break;
            }
        }

        DoubleMatrix1D librarySize = MatrixStats.colSums( countMatrix );

        /* FIXME: filter out rows from the count matrix that have all zero counts */


        DoubleMatrix<CompositeSequence, BioMaterial> log2cpmMatrix = MatrixStats
                .convertToLog2Cpm( properCountMatrix, librarySize );

        ExpressionDataDoubleMatrix log2cpmEEMatrix = new ExpressionDataDoubleMatrix( ee, log2cpmMatrix, log2cpmQt );

        // important: replaceVectors takes care of the platform switch if necessary; call first. It also deletes old QTs, so from here we have to remake them.
        // Re-thaws: the caller's detached ee still carries the pre-replace QT snapshot, and the reuse loops below
        // would pin the new countqt/rpkmqt to deleted QTs, tripping the duplicate-name guard in addRawDataVectors.
        ee = this.replaceVectors( ee, targetArrayDesign, log2cpmEEMatrix );
        if ( overriddenProblems != null ) {
            dataUpdaterAuditService.recordDataReplaced( ee, "Counts added although they failed the plausibility checks, which were overridden: " + overriddenProblems );
        }
        oldQts = ee.getQuantitationTypes();

        QuantitationType countqt = withSource( this.makeCountQt(), source );
        for ( QuantitationType oldqt : oldQts ) { // use old QT if possible
            if ( oldqt.getName().equals( countqt.getName() ) ) {
                countqt = oldqt;
                break;
            }
        }
        ExpressionDataDoubleMatrix countEEMatrix = new ExpressionDataDoubleMatrix( ee, properCountMatrix, countqt );

        self.addData( ee, targetArrayDesign, countEEMatrix );

        // post-process only now: redoing the differential expression analyses reads the counts
        RawDataPostprocessingException postprocessingFailure = null;
        ee = experimentService.thaw( ee );
        try {
            this.postprocess( ee, "replaced" );
        } catch ( RawDataPostprocessingException e ) {
            // the data is stored; finish storing the library sizes and RPKM before reporting it
            postprocessingFailure = e;
        }

        this.addTotalCountInformation( ee, countEEMatrix, sequencingMetadata );

        if ( rpkmMatrix != null ) {
            assert properRPKMMatrix != null;
            this.matchBioMaterialsToColNames( ee, rpkmMatrix, properRPKMMatrix );

            assert !properRPKMMatrix.getColNames().isEmpty();
            assert !properRPKMMatrix.getRowNames().isEmpty();

            QuantitationType rpkmqt = withSource( this.makeRPKMQt(), source );
            for ( QuantitationType oldqt : oldQts ) { // use old QT if possible
                if ( oldqt.getName().equals( rpkmqt.getName() ) ) {
                    rpkmqt = oldqt;
                    break;
                }
            }

            ExpressionDataDoubleMatrix rpkmEEMatrix = new ExpressionDataDoubleMatrix( ee, properRPKMMatrix, rpkmqt );

            self.addData( ee, targetArrayDesign, rpkmEEMatrix );
        }

        if ( postprocessingFailure != null ) {
            throw postprocessingFailure;
        }
    }

    /**
     * RNA-seq: For back filling log2cpm when only counts are available. This wouldn't be used routinely, because new
     * experiments
     * get log2cpm computed when loaded.
     *
     * @param ee ee
     * @param qt qt
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void log2cpmFromCounts( ExpressionExperiment ee, QuantitationType qt ) {
        ee = experimentService.thawLite( ee );

        /*
         * Get the count data; Make sure it is currently preferred (so we don't do this twice by accident)
         * We need to do this from the Raw data, not the data that has been normalized etc.
         */
        Collection<RawExpressionDataVector> counts = rawExpressionDataVectorService.findAndThaw( qt );
        ExpressionDataDoubleMatrix countMatrix = new ExpressionDataDoubleMatrix( ee, counts );

        try {
            /*
             * Get the count data quantitation type and make it non-preferred
             */
            qt.setIsPreferred( false );
            qtService.update( qt );
            ee = experimentService.thawLite( ee ); // so updated QT is attached.

            QuantitationType log2cpmQt = this.makelog2cpmQt();
            DoubleMatrix1D librarySize = MatrixStats.colSums( countMatrix.getMatrix() );

            /* FIXME: filter out rows from the count matrix that have all zero counts */


            DoubleMatrix<CompositeSequence, BioMaterial> log2cpmMatrix = MatrixStats
                    .convertToLog2Cpm( countMatrix.getMatrix(), librarySize );

            ExpressionDataDoubleMatrix log2cpmEEMatrix = new ExpressionDataDoubleMatrix( ee, log2cpmMatrix, log2cpmQt );

            assert log2cpmEEMatrix.getQuantitationTypes().iterator().next().getIsPreferred();

            Collection<ArrayDesign> platforms = experimentService.getArrayDesignsUsed( ee );

            if ( platforms.size() > 1 )
                throw new IllegalArgumentException( "Cannot apply to multiplatform data sets" );

            self.addData( ee, platforms.iterator().next(), log2cpmEEMatrix );
        } catch ( RawDataPostprocessingException e ) {
            // the log2cpm data was stored and is now the preferred data; only its post-processing failed, so the
            // counts must stay non-preferred
            throw e;
        } catch ( Exception e ) {
            // try to recover.
            qt.setIsPreferred( true );
            qtService.update( qt );
            throw new RuntimeException( String.format( "Failed to compute log2cpm from %s for %s; %s is the preferred quantitation type again.",
                    qt, ee.getShortName(), qt.getName() ), e );
        }

    }

    /**
     * Replace the data associated with the experiment (or add it if there is none). These data become the 'preferred'
     * quantitation type. Note that this replaces the "raw" data. Similar to
     * AffyPowerToolsProbesetSummarize.convertDesignElementDataVectors and code in
     * SimpleExpressionDataLoaderService.
     * This method exists in addition to the other replaceData to allow more direct reading of data from files, allowing
     * sample- and element-matching to happen here.
     *
     * @param ee             ee
     * @param targetPlatform (this only works for a single-platform data set)
     * @param qt             qt
     * @param data           data
     */
    @Override
    @SuppressWarnings("UnusedReturnValue") // Possible external use
    @Transactional(propagation = Propagation.NEVER)
    public void replaceData( ExpressionExperiment ee, ArrayDesign targetPlatform, QuantitationType qt,
            DoubleMatrix<String, String> data ) {
        targetPlatform = this.arrayDesignService.thaw( targetPlatform );
        ee = this.experimentService.thaw( ee );

        DoubleMatrix<CompositeSequence, BioMaterial> rdata = this.matchElementsToRowNames( targetPlatform, data );
        this.matchBioMaterialsToColNames( ee, data, rdata );
        ExpressionDataDoubleMatrix eematrix = new ExpressionDataDoubleMatrix( ee, rdata, qt );

        this.replaceData( ee, targetPlatform, eematrix );
    }

    /**
     * Affymetrix only: Provide or replace data for an Affymetrix-based experiment, using CEL files. CEL files are
     * downloaded from GEO, apt-probeset-summarize is executed to get the data, and then the experiment is updated. One
     * side-effect is that the data set may end up being on a different platform than originally.
     * A complication is the CEL file type
     * may not match the platform we want the experiment to end up being one. A further complication is when this is
     * re-run on a data set, or if the data set is on a merged platform.
     * Therefore, some of the steps involve inspecting the CEL files to determine the chip type used so we can run
     * apt-probset-summarize correctly; replacing the vectors.
     * Exceptions will be thrown if CEL files can't be located, or the experiments is set up in a way we can't support.
     *
     * @param ee the experiment (already lightly thawed)
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    // @AuditedOnError replaces two imperative auditTrailService.addUpdateEvent(...)
    // calls that previously sat in front of guard-clause throws (multi-platform-
    // merged check and missing-CEL-files check). With this annotation the aspect
    // emits FailedDataReplacedEvent for ANY exception thrown by this method via the
    // 4-arg Throwable overload of AuditTrailService.addUpdateEvent (REQUIRES_NEW),
    // putting #exception.message in NOTE and the full stack trace in DETAIL. This
    // is a coverage improvement: previously failures past the two guards (apt
    // processing failure, vector replacement failure, etc.) wrote nothing to the
    // audit log; now every throw exits cleanly stamped. The two original guard
    // messages still surface verbatim because the IllegalArgumentException and
    // RuntimeException thrown below carry them and the default messageSpel
    // ("#exception.message") picks them up.
    @AuditedOnError( FailedDataReplacedEvent.class )
    public void reprocessAffyDataFromCel( ExpressionExperiment ee ) {
        DataUpdaterImpl.log.info( "------  Begin processing: " + ee + " -----" );
        Collection<ArrayDesign> associatedPlats = experimentService.getArrayDesignsUsed( ee );

        if ( ee.getAccession() == null || ee.getAccession().getAccession() == null ) {
            throw new UnsupportedOperationException(
                    "Can only process from CEL for data sets with an external accession" );
        }

        boolean isOnMergedPlatform = false;
        Map<Long, Boolean> merged = arrayDesignService.isMerged( IdentifiableUtils.getIds( associatedPlats ) );
        for ( ArrayDesign ad : associatedPlats ) {
            isOnMergedPlatform = merged.get( ad.getId() );
            if ( isOnMergedPlatform && associatedPlats.size() > 1 ) {
                // should be rare; normally after merge we have just one platform.
                // Failure audit row written by @AuditedOnError on this method.
                throw new IllegalArgumentException( "Cannot reprocess datasets that include a "
                        + "merged platform and is still on multiple platforms" );
            }
        }

        boolean vectorsWereMerged = isOnMergedPlatform && this.hasVectorMergeEvent( ee );

        RawDataFetcher f = new RawDataFetcher();

        Collection<File> files = f.fetch( ee.getAccession().getAccession() );

        if ( files == null || files.isEmpty() ) {
            // Failure audit row written by @AuditedOnError on this method.
            throw new RuntimeException( "Data was apparently not available" );
        }
        ee = experimentService.thawLite( ee );

        Map<ArrayDesign, Collection<BioAssay>> targetPlats2BioAssays = this.determinePlatformsFromCELs( ee, files );

        QuantitationType qt = AffyPowerToolsProbesetSummarize.makeAffyQuantitationType();
        qt = qtService.create( qt );
        Collection<RawExpressionDataVector> vectors = new HashSet<>();
        AffyPowerToolsProbesetSummarize apt = new AffyPowerToolsProbesetSummarize( qt );

        Collection<ArrayDesign> workingPlatforms;
        if ( isOnMergedPlatform ) {
            workingPlatforms = targetPlats2BioAssays.keySet();
        } else {
            workingPlatforms = associatedPlats;
        }

        /*
         * Collect these so we can clean up. TODO make this part of the bioassaydimension service, make more efficient
         * and complete
         */
        Collection<BioAssayDimension> allOldBioAssayDims = new HashSet<>();
        for ( BioAssay ba : ee.getBioAssays() ) {
            Collection<BioAssayDimension> oldBioAssayDims = bioAssayService.findBioAssayDimensions( ba );
            allOldBioAssayDims.addAll( oldBioAssayDims );
        }

        for ( ArrayDesign originalPlatform : workingPlatforms ) {

            ArrayDesign targetPlatform = this.getAffymetrixTargetPlatform( originalPlatform );
            Collection<BioAssay> bioAssays = targetPlats2BioAssays.get( targetPlatform );

            if ( bioAssays == null || bioAssays.isEmpty() )
                throw new IllegalStateException( "Something went wrong, no bioAssays matched expected target platform=" + targetPlatform
                        + " for original platform = " + originalPlatform );

            DataUpdaterImpl.log.info( "Processing " + bioAssays.size() + " samples for " + targetPlatform + "; "
                    + "BioAssays are currently recorded as platform=" + originalPlatform
                    + ( isOnMergedPlatform ? " (Via merged platform " + associatedPlats.iterator().next() + ")" : "" ) );

            Collection<RawExpressionDataVector> v = apt
                    .processData( ee, targetPlatform, originalPlatform, bioAssays, files );

            if ( v.isEmpty() ) {
                throw new IllegalStateException(
                        "No vectors were returned for " + ee + "; Original platform=" + originalPlatform
                                + "; target platform=" + targetPlatform );
            }

            vectors.addAll( v ); // not yet persistent

            /*
             * Switch the bioassays. We do this even when are using a merged platform, effectively de-merging them. We
             * just need to remerge. This is easier than trying to keep it merged, sinc
             */
            if ( !targetPlatform.equals( originalPlatform ) || isOnMergedPlatform ) {

                /*
                 * This is a little dangerous, since we're not in a transaction and replacing the vectors comes later.
                 * But if something goes wrong, it shouldn't actually
                 * matter that much - so long as we try again and succeed.
                 * If concerned we can make all of the updates to the EE separated into
                 * a single transaction, with some code complexity added.
                 */
                int numSwitched = this.switchBioAssaysToTargetPlatform( ee, targetPlatform, bioAssays );

                DataUpdaterImpl.log
                        .info( "Switched " + numSwitched + " bioassays from " + originalPlatform.getShortName() + " to "
                                + targetPlatform.getShortName() );

                // ExpressionExperimentPlatformSwitchEvent written by @Audited on
                // DataUpdaterAuditService.recordPlatformSwitch via AuditedAspect.
                dataUpdaterAuditService.recordPlatformSwitch( ee, "Switched " + numSwitched
                        + " bioassays in course of updating vectors using AffyPowerTools (from " + originalPlatform
                        .getShortName()
                        + " to " + targetPlatform.getShortName() + ")" );
            }
        }

        experimentService.replaceAllRawDataVectors( ee, vectors );
        // DataReplacedEvent written by @Audited on DataUpdaterAuditService.recordDataReplaced
        // via AuditedAspect (see comment in addAffyDataFromAPTOutput).
        dataUpdaterAuditService.recordDataReplaced( ee, "Data vector computation from CEL files using AffyPowerTools" );

        DataUpdaterImpl.log.info( "------  Done with reanalyzed data; cleaning up and postprocessing -----" );

        /*
         * Postprocessing, all of which is non-serious if it fails.
         */

        try {
            sampleCorService.removeForExperiment( ee );
            pcaService.removeForExperiment( ee );
        } catch ( Exception e ) {
            DataUpdaterImpl.log.warn( "Error during cleanup: " + e.getMessage() );
        }

        boolean needsPost = true;
        if ( isOnMergedPlatform ) {
            try {
                ArrayDesign mergedPlat = associatedPlats.iterator().next();
                DataUpdaterImpl.log.info( "------- Restoring platform/merge status: Switch to " + mergedPlat );
                mergedPlat = arrayDesignService.thaw( mergedPlat );
                experimentPlatformSwitchService.switchExperimentToArrayDesign( ee, mergedPlat );

                if ( vectorsWereMerged ) {
                    DataUpdaterImpl.log.info( "------ Restoring vector merge" );
                    vectorMergingService.mergeVectors( ee );
                    needsPost = false; // since that does it.
                }
            } catch ( Exception e ) {
                needsPost = false; // it would fail anyway.
                DataUpdaterImpl.log
                        .error( "Failed to restore merge status, please attempt to run separately and proceed with any postprocessing" );
            }
        }

        if ( needsPost )
            this.postprocess( ee, "replaced" );

        /*
         * Clean up the old bioassaydimensions. We always make new ones here, so nothing should be using these --
         * but only once the PROCESSED vectors have been rebuilt. Attempted before postprocess, every -force
         * re-run logged `Cannot delete or update a parent row ... PROCESSED_EXPRESSION_DATA_VECTOR ...
         * BIO_ASSAY_DIMENSION_FK` and swallowed it, because the old processed vectors were still pointing at the
         * old dimension; createProcessedDataVectors replaces them wholesale off the new raw vectors, so by here
         * nothing references it. 19 of 19 -force runs in FRB's custom-CDF campaign logged it (2026-09-22).
         *
         * It left nothing behind, which took a measurement to say: 0 orphaned dimensions are attributable to
         * those 19 experiments, and GSE167387's log shows why -- dimension 48118 failed here ("has 29129 other
         * vectors using it, it will not be deleted"), then was removed about a minute later in the same run,
         * once the processed-vector replace had swapped the vectors over and its own removeUnusedDimensions
         * found it free. So the error was noise and a later sweep collected the row. Running this one after
         * postprocess makes the first attempt the one that succeeds, rather than leaving a failed delete in
         * every -force run's log for a reader to work out.
         *
         * Still best-effort: a failure here leaves a stale dimension, which is not worth failing a completed
         * reprocess over.
         */
        for ( BioAssayDimension bad : allOldBioAssayDims ) {
            try {
                bioAssayDimensionService.remove( bad );
                DataUpdaterImpl.log.info( "Removed bioAssayDimension ID=" + bad.getId() );
            } catch ( Exception e ) {
                DataUpdaterImpl.log.warn( "Failed to clean up old bioassaydimension with ID=" + bad.getId() + ": " + e
                        .getMessage() );
            }
        }
    }

    /**
     * Generic but in practice used for RNA-seq. Add an additional data (with associated quantitation type) to the
     * selected experiment. Will do postprocessing if the data quantitationType is 'preferred', but if there is already
     * a preferred quantitation type, an error will be thrown.
     *
     * @param ee             ee
     * @param targetPlatform optional; if null, uses the platform already used (if there is just one; you can't use
     *                       this
     *                       for a multi-platform dataset)
     * @param data           to slot in
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    @Audited( value = DataAddedEvent.class,
            messageSpel = "'Data vectors added for ' + #targetPlatform + ', ' + #data.quantitationTypes.iterator().next()" )
    public void addData( ExpressionExperiment ee, ArrayDesign targetPlatform, ExpressionDataDoubleMatrix data ) {

        if ( data.rows() == 0 ) {
            throw new IllegalArgumentException( "Data had no rows" );
        }

        Collection<QuantitationType> qts = data.getQuantitationTypes();

        if ( qts.size() > 1 ) {
            throw new IllegalArgumentException( "Only support a single quantitation type" );
        }

        if ( qts.isEmpty() ) {
            throw new IllegalArgumentException( "Please supply a quantitation type with the data" );
        }

        QuantitationType qt = qts.iterator().next();

        if ( qt.getIsPreferred() ) {
            for ( QuantitationType existingQt : ee.getQuantitationTypes() ) {
                if ( existingQt.getIsPreferred() ) {
                    // this is okay if there is not actually any data associated with the QT.
                    if ( this.rawAndProcessedExpressionDataVectorService.find( existingQt ).size() > 0 ) {
                        throw new IllegalArgumentException(
                                "You cannot add 'preferred' data to an experiment that already has it. "
                                        + "You should first delete the existing data or make it non-preferred." );
                    }
                }
            }
        }

        Collection<RawExpressionDataVector> vectors = this.makeNewVectors( ee, targetPlatform, data, qt );

        if ( vectors.isEmpty() ) {
            throw new IllegalStateException( "no vectors!" );
        }

        experimentService.addRawDataVectors( ee, qt, vectors );

        // Audit event (DataAddedEvent) written by @Audited via AuditedAspect.

        // Re-thaw rather than merge: addRawDataVectors persists the new vectors through its own
        // transaction, so the detached ee handed in here carries stale collection snapshots
        // (especially the BioAssayDimensions whose many-to-many bioAssays may reference rows
        // already removed upstream by dealWithMissingSamples). A merge() walks those snapshots
        // and trips EntityNotFoundException: BioAssay#N — same residual the trailing call in
        // replaceData hit (see commit 6a946c7c17).
        ee = experimentService.thaw( ee );

        if ( qt.getIsPreferred() ) {
            DataUpdaterImpl.log.info( "Postprocessing preferred data" );
            this.postprocess( ee, "added" );
            assert ee.getNumberOfDataVectors() != null;
        }
    }

    /**
     * Replace the data associated with the experiment (or add it if there is none). These data become the 'preferred'
     * quantitation type. Note that this replaces the "raw" data.
     * Similar to AffyPowerToolsProbesetSummarize.convertDesignElementDataVectors and code in
     * SimpleExpressionDataLoaderService.
     *
     * @param ee             the experiment to be modified
     * @param targetPlatform the platform for the new data (this can only be used for single-platform data sets). The
     *                       experiment will be switched to it if necessary.
     * @param data           the data to be used
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public void replaceData( ExpressionExperiment ee, ArrayDesign targetPlatform,
            ExpressionDataDoubleMatrix data ) {
        ee = this.replaceVectors( ee, targetPlatform, data );
        this.postprocess( ee, "replaced" );

        assert ee.getNumberOfDataVectors() != null;
    }

    /**
     * Same as {@link #replaceData(ExpressionExperiment, ArrayDesign, ExpressionDataDoubleMatrix)}, without the
     * post-processing.
     *
     * @return the experiment, re-thawed
     */
    private ExpressionExperiment replaceVectors( ExpressionExperiment ee, ArrayDesign targetPlatform,
            ExpressionDataDoubleMatrix data ) {

        Collection<ArrayDesign> ads = experimentService.getArrayDesignsUsed( ee );
        if ( ads.size() > 1 ) {
            throw new IllegalArgumentException( "Can only replace data for an experiment that uses one platform; "
                    + "you must switch/merge first and then provide appropriate replacement data." );
        }

        if ( data.rows() == 0 ) {
            throw new IllegalArgumentException( "Data had no rows" );
        }

        ArrayDesign originalArrayDesign = ads.iterator().next();

        Collection<QuantitationType> qts = data.getQuantitationTypes();

        if ( qts.size() > 1 ) {
            throw new IllegalArgumentException( "Only supports a single quantitation type" );
        }

        if ( qts.isEmpty() ) {
            throw new IllegalArgumentException( "Please supply a quantitation type with the data" );
        }

        QuantitationType qt = qts.iterator().next();
        qt.setIsPreferred( true );

        // The processed data is rebuilt from the raw data straight after this, and that step refuses data whose
        // quantitation type disagrees with the values. Run the same check now: past replaceAllRawDataVectors the old
        // data is gone and a refusal there leaves the experiment without processed data.
        try {
            QuantitationTypeConversionUtils.ensureLog2Scale( data, false );
        } catch ( QuantitationTypeDetectionException | QuantitationTypeConversionException e ) {
            throw new ImplausibleQuantificationException( ee.getShortName(), Collections.singletonList( e.getMessage() ) );
        }

        Collection<RawExpressionDataVector> vectors = this.makeNewVectors( ee, targetPlatform, data, qt );
        if ( vectors.isEmpty() ) {
            throw new IllegalStateException( "no vectors!" );
        }

        experimentService.replaceAllRawDataVectors( ee, vectors );

        if ( !targetPlatform.equals( originalArrayDesign ) ) {

            this.switchBioAssaysToTargetPlatform( ee, targetPlatform, null );

            // ExpressionExperimentPlatformSwitchEvent written by @Audited on
            // DataUpdaterAuditService.recordPlatformSwitch via AuditedAspect.
            dataUpdaterAuditService.recordPlatformSwitch( ee,
                    "Switched in course of updating vectors using data input (from " + originalArrayDesign
                            .getShortName() + " to " + targetPlatform.getShortName() + ")" );
        }

        // DataReplacedEvent written by @Audited on DataUpdaterAuditService.recordDataReplaced
        // via AuditedAspect (see comment in addAffyDataFromAPTOutput).
        dataUpdaterAuditService.recordDataReplaced( ee, "Data vector replacement for " + targetPlatform );
        // Re-thaw rather than merge: replaceAllRawDataVectors and switchBioAssaysToTargetPlatform
        // already persisted their state through fresh sessions (ensureEeInSession + their own
        // transactions). The detached ee handed in here still carries stale collection snapshots
        // — chiefly the original rawExpressionDataVectors and their BioAssayDimensions, whose
        // many-to-many bioAssays lists may reference BioAssay rows just removed by an upstream
        // dealWithMissingSamples. A merge() would walk those snapshots and trip
        // EntityNotFoundException: BioAssay#N (see Phase 2 Step 7 commit 27d09617b5 which
        // identified this as the remaining residual after the per-call-site re-resolves).
        return experimentService.thaw( ee );
    }


    private static QuantitationType withSource( QuantitationType qt, @Nullable CountDataSource source ) {
        if ( source != null ) {
            qt.setName( qt.getName() + " (" + source.getLabel() + ")" );
            qt.setDescription( qt.getDescription() + ". Source: "
                    + ( source.getDescription() != null ? source.getDescription() : source.getLabel() ) );
        }
        return qt;
    }

    /**
     * The conditions that would stop {@code addCountData} part way through, checked while nothing has been removed or
     * replaced yet. These are not plausibility judgements and cannot be overridden.
     */
    private void checkLoadCanComplete( ExpressionExperiment ee, DoubleMatrix<String, String> countMatrix,
            DoubleMatrix<CompositeSequence, BioMaterial> properCountMatrix,
            @Nullable DoubleMatrix<String, String> rpkmMatrix, Map<BioAssay, SequencingMetadata> sequencingMetadata,
            Collection<ArrayDesign> platforms ) {
        if ( platforms.size() > 1 ) {
            throw new IllegalArgumentException( "Can only replace data for an experiment that uses one platform; "
                    + "you must switch/merge first. Nothing was changed." );
        }
        Map<String, BioMaterial> bmMap = this.makeBioMaterialNameMap( ee );
        Set<BioMaterial> counted = new HashSet<>();
        List<String> colNames = countMatrix.getColNames();
        for ( int j = 0; j < colNames.size(); j++ ) {
            String colName = colNames.get( j );
            BioMaterial bm = bmMap.get( colName );
            if ( bm == null ) {
                throw new IllegalStateException( "Could not match a column name to a biomaterial: " + colName
                        + ". Nothing was changed; available keys were:\n" + StringUtils.join( bmMap.keySet(), "\n" ) );
            }
            counted.add( bm );
            long librarySize = ( long ) Math.floor( DescriptiveWithMissing.sum( new DoubleArrayList( properCountMatrix.getColumn( j ) ) ) );
            if ( librarySize <= 0 ) {
                throw new IllegalStateException( colName + " had no reads. Nothing was changed." );
            }
            for ( BioAssay ba : bm.getBioAssaysUsedIn() ) {
                SequencingMetadata sm = sequencingMetadata.get( ba );
                if ( sm != null && sm.getReadCount() != null && librarySize > sm.getReadCount() ) {
                    throw new IllegalStateException( String.format( "%s has more reads (%d) than the provided library size (%d). Nothing was changed.",
                            ba, librarySize, sm.getReadCount() ) );
                }
            }
        }
        if ( rpkmMatrix != null ) {
            Set<BioMaterial> inRpkm = new HashSet<>();
            for ( String colName : rpkmMatrix.getColNames() ) {
                inRpkm.add( bmMap.get( colName ) );
            }
            if ( !inRpkm.equals( counted ) ) {
                throw new IllegalArgumentException( "The RPKM data does not cover the same samples as the count data. Nothing was changed." );
            }
        }
    }

    /**
     * Run {@link QuantificationGate} on new counts while the experiment still holds whatever they would replace.
     * The count totals are compared with the uniquely mapped reads in {@code sequencingMetadata} and, when the
     * experiment already has counts, with those.
     *
     * @return the problems found joined into one sentence when they were overridden with {@code force}, else null
     * @throws ImplausibleQuantificationException if the counts fail the gate and {@code force} is false
     */
    @Nullable
    private String checkQuantification( ExpressionExperiment ee, DoubleMatrix<String, String> countMatrix,
            DoubleMatrix<CompositeSequence, BioMaterial> properCountMatrix,
            Map<BioAssay, SequencingMetadata> sequencingMetadata, boolean force ) {
        Map<String, BioMaterial> bmMap = this.makeBioMaterialNameMap( ee );
        List<String> colNames = countMatrix.getColNames();
        Map<String, Double> newTotals = new LinkedHashMap<>();
        Map<String, Double> uniquelyMapped = new LinkedHashMap<>();
        for ( int j = 0; j < colNames.size(); j++ ) {
            String colName = colNames.get( j );
            newTotals.put( colName, DescriptiveWithMissing.sum( new DoubleArrayList( properCountMatrix.getColumn( j ) ) ) );
            BioMaterial bm = bmMap.get( colName );
            if ( bm == null ) {
                continue; // matchBioMaterialsToColNames reports it
            }
            long reads = 0;
            boolean known = true;
            for ( BioAssay ba : bm.getBioAssaysUsedIn() ) {
                SequencingMetadata sm = sequencingMetadata.get( ba );
                if ( sm == null || sm.getUniquelyMappedReads() == null ) {
                    known = false;
                    break;
                }
                reads += sm.getUniquelyMappedReads();
            }
            if ( known && reads > 0 ) {
                uniquelyMapped.put( colName, ( double ) reads );
            }
        }
        if ( uniquelyMapped.isEmpty() ) {
            log.info( ee.getShortName() + ": no uniquely mapped read counts to compare the count totals with." );
        }
        List<String> problems = new ArrayList<>( QuantificationGate.checkLoad( newTotals, uniquelyMapped.isEmpty() ? null : uniquelyMapped ) );

        // the counts that would be replaced, matched by sample and by element name
        QuantitationType oldCountQt = ee.getQuantitationTypes().stream()
                .filter( qt -> qt.getType() == StandardQuantitationType.COUNT && qt.getScale() == ScaleType.COUNT )
                .findFirst().orElse( null );
        if ( oldCountQt != null ) {
            ExpressionDataDoubleMatrix old = new ExpressionDataDoubleMatrix( ee, rawExpressionDataVectorService.findAndThaw( oldCountQt ) );
            Map<String, Integer> oldRows = new HashMap<>();
            for ( int i = 0; i < old.rows(); i++ ) {
                oldRows.put( old.getDesignElementForRow( i ).getName(), i );
            }
            List<CompositeSequence> newRows = properCountMatrix.getRowNames();
            Map<String, Double> oldTotals = new LinkedHashMap<>();
            Map<String, Double> correlations = new LinkedHashMap<>();
            for ( int j = 0; j < colNames.size(); j++ ) {
                BioMaterial bm = bmMap.get( colNames.get( j ) );
                if ( bm == null || !old.getMatrix().getColNames().contains( bm ) ) {
                    continue;
                }
                double[] oldCol = old.getMatrix().getColumnByName( bm );
                oldTotals.put( colNames.get( j ), DescriptiveWithMissing.sum( new DoubleArrayList( oldCol ) ) );
                double[] newCol = properCountMatrix.getColumn( j );
                List<double[]> pairs = new ArrayList<>();
                for ( int i = 0; i < newRows.size(); i++ ) {
                    Integer oi = oldRows.get( newRows.get( i ).getName() );
                    if ( oi != null ) {
                        pairs.add( new double[] { newCol[i], oldCol[oi] } );
                    }
                }
                if ( pairs.size() >= 1000 ) {
                    correlations.put( colNames.get( j ), QuantificationGate.logCountCorrelation(
                            pairs.stream().mapToDouble( p -> p[0] ).toArray(), pairs.stream().mapToDouble( p -> p[1] ).toArray() ) );
                }
            }
            problems.addAll( QuantificationGate.checkReplace( newTotals, oldTotals, correlations ) );
        }

        if ( problems.isEmpty() ) {
            return null;
        }
        if ( !force ) {
            throw new ImplausibleQuantificationException( ee.getShortName(), problems );
        }
        String note = String.join( "; ", problems );
        log.warn( ee.getShortName() + ": adding the counts anyway, the plausibility checks failed: " + note );
        return note;
    }

    /**
     * RNA-seq
     *
     * @param ee                 experiment
     * @param countEEMatrix      count ee matrix
     * @param sequencingMetadata sequencing metadata
     */
    private void addTotalCountInformation( ExpressionExperiment ee, ExpressionDataDoubleMatrix countEEMatrix,
            Map<BioAssay, SequencingMetadata> sequencingMetadata ) {
        for ( BioAssay ba : ee.getBioAssays() ) {
            double[] col = countEEMatrix.getColumnAsDoubles( ba );

            SequencingMetadata sm = sequencingMetadata.get( ba );
            if ( sm != null ) {
                ba.setSequenceReadLength( sm.getReadLength() );
                ba.setSequencePairedReads( sm.getIsPaired() );
            }

            // obtain the library size from the count matrix
            long librarySize = ( long ) Math.floor( DescriptiveWithMissing.sum( new DoubleArrayList( col ) ) );
            if ( librarySize <= 0 ) {
                // unlike readLength and isPairedReads, we might want to use this value! Sanity check, anyway.
                throw new IllegalStateException( ba + " had no reads" );
            }

            if ( sm != null && sm.getReadCount() != null ) {
                if ( librarySize > sm.getReadCount() ) {
                    throw new IllegalStateException( String.format( "%s has more reads (%d) than the provided library size (%d).",
                            ba, librarySize, sm.getReadCount() ) );
                }
                DataUpdaterImpl.log.info( ba + " total library size=" + sm.getReadCount() );
                ba.setSequenceReadCount( sm.getReadCount() );
            } else {
                DataUpdaterImpl.log.info( ba + " total library size=" + librarySize );
                ba.setSequenceReadCount( librarySize );
            }

            bioAssayService.update( ba );

        }
    }

    /**
     * RNA-seq
     *
     * @param ee                  experiment
     * @param countMatrix         count matrix
     * @param allowMissingSamples allow missing samples
     * @return experiment
     */
    private void dealWithMissingSamples( ExpressionExperiment ee,
            DoubleMatrix<String, String> countMatrix, boolean allowMissingSamples ) {
        if ( ee.getBioAssays().size() > countMatrix.columns() ) {
            if ( allowMissingSamples ) {

                Map<String, BioMaterial> bmMap = this.makeBioMaterialNameMap( ee );
                List<BioAssay> usedBioAssays = new ArrayList<>();
                for ( String colName : countMatrix.getColNames() ) {
                    BioMaterial bm = bmMap.get( colName );
                    if ( bm == null ) {
                        throw new IllegalStateException( "Could not match a column name to a biomaterial: " + colName );
                    }
                    usedBioAssays.addAll( bm.getBioAssaysUsedIn() );
                }

                assert usedBioAssays.size() == countMatrix.columns();

                Collection<BioAssay> toRemove = new HashSet<>();
                for ( BioAssay ba : ee.getBioAssays() ) {
                    if ( !usedBioAssays.contains( ba ) ) {
                        toRemove.add( ba );
                        DataUpdaterImpl.log.info( "Will remove unused bioassay from experiment: " + ba );
                    }
                }

                if ( !toRemove.isEmpty() ) {
                    ee.getBioAssays().removeAll( toRemove );
                    experimentService.update( ee );

                    if ( ee.getBioAssays().size() != countMatrix.columns() ) {
                        throw new IllegalStateException( "Something went wrong, could not remove unused samples" );
                    }

                    // this should already be done...
                    for ( BioAssay b : toRemove ) {
                        bioAssayService.remove( b );
                    }

                }

            } else {
                throw new IllegalArgumentException(
                        "Too little data provided: The experiment has " + ee.getBioAssays().size()
                                + " samples but the data has " + countMatrix.columns() + " columns." );
            }
        } else if ( ee.getBioAssays().size() < countMatrix.columns() ) {
            throw new IllegalArgumentException(
                    "Extra data provided: The experiment has " + ee.getBioAssays().size() + " samples but the data has "
                            + countMatrix.columns() + " columns." );
        }
    }

    /**
     * Affymetrix
     *
     * @param ee    (lightly thawed)
     * @param files CEL files
     * @return Map of the targetplatform to the bioassays that were run on it. Note that this is not necessarily
     * the
     * "original platform".
     */
    private Map<ArrayDesign, Collection<BioAssay>> determinePlatformsFromCELs( ExpressionExperiment ee,
            Collection<File> files ) {
        Map<BioAssay, String> bm2chips = AffyChipTypeExtractor.getChipTypes( ee, files );
        /*
         * Reverse the map (probably should just make this part of getChipTypes)
         */
        Map<String, Collection<BioAssay>> chip2bms = new HashMap<>();
        for ( Map.Entry<BioAssay, String> bcEntry : bm2chips.entrySet() ) {
            BioAssay ba = bcEntry.getKey();
            String c = bcEntry.getValue();
            if ( !chip2bms.containsKey( c ) ) {
                chip2bms.put( c, new HashSet<BioAssay>() );
            }
            chip2bms.get( c ).add( ba );
        }
        Map<String, String> chipNames2GPL = AffyPowerToolsProbesetSummarize
                .loadMapFromConfig( AffyPowerToolsProbesetSummarize.AFFY_CHIPNAME_PROPERTIES_FILE_NAME );
        Map<ArrayDesign, Collection<BioAssay>> targetPlatform2BioAssays = new HashMap<>();
        for ( Map.Entry<String, Collection<BioAssay>> cbEntry : chip2bms.entrySet() ) {
            String chipname = cbEntry.getKey();
            Collection<BioAssay> baForChip = cbEntry.getValue();

            /*
             * Original.
             */
            String originalPlatName = chipNames2GPL.get( chipname );
            if ( originalPlatName == null ) {
                throw new IllegalStateException( "Couldn't figure out the GPL for " + chipname );
            }

            ArrayDesign originalPlatform = arrayDesignService.findByShortName( originalPlatName );
            ArrayDesign targetPlatform = this.getAffymetrixTargetPlatform( originalPlatform );

            log.info( targetPlatform + " associated with " + baForChip.size() + " samples based on CEL files ('" + chipname + "')" );
            targetPlatform2BioAssays.put( targetPlatform, baForChip );
        }
        return targetPlatform2BioAssays;
    }

    /**
     * Affymetrix: Determine the target array design (the one we'll switch to). We use official CDFs and gene-level
     * versions of exon
     * arrays - no custom CDFs!
     *
     * @param ad array design we are starting with
     * @return platform we should actually use. It can be the same as the input (thawed)
     */
    private ArrayDesign getAffymetrixTargetPlatform( ArrayDesign ad ) {

        /*
         * See also GeoPlatform.useDataFromGeo
         */
        String targetPlatformAcc = GeoPlatform.alternativeToProperAffyPlatform( ad.getShortName() );
        if ( targetPlatformAcc == null ) {
            throw new IllegalArgumentException( "There was no target platform available for " + ad.getShortName() );
        }

        ArrayDesign targetPlatform = arrayDesignService.findByShortName( targetPlatformAcc );

        if ( targetPlatform != null ) {

            if ( arrayDesignService.countCompositeSequences( targetPlatform ) == 0 ) {
                DataUpdaterImpl.log.warn( "The target platform " + targetPlatformAcc
                        + " is incomplete in the system, getting from GEO ... " );
                /*
                 * Ok, we have to 'reload it' and add the compositeSequences. RARE
                 */
                geoService.addElements( targetPlatform );
            }
        } else {
            // RARE
            DataUpdaterImpl.log.warn( "The target platform " + targetPlatformAcc
                    + " could not be found in the system. Loading it from GEO ..." );

            Collection<?> r = geoService.fetchAndLoad( targetPlatformAcc, true, false, false );

            if ( r.isEmpty() )
                throw new IllegalStateException( "Loading target platform failed." );

            targetPlatform = ( ArrayDesign ) r.iterator().next();

        }

        // we need to thaw it at some point
        return arrayDesignService.thaw( targetPlatform );
    }

    /**
     * @param a auditable
     * @return true if auditable has vector merge event
     */
    private boolean hasVectorMergeEvent( Auditable a ) {

        for ( AuditEvent event : this.auditEventService.getEvents( a ) ) {
            if ( event == null )
                continue; // just in case; should not happen
            if ( event.getEventType() instanceof ExpressionExperimentVectorMergeEvent ) {
                return true;
            }
        }
        return false;

    }

    /**
     * Generic (non-Affymetrix)
     *
     * @param ee ee
     * @return map of strings to biomaterials, where the keys are likely column names used in the input files.
     */
    private Map<String, BioMaterial> makeBioMaterialNameMap( ExpressionExperiment ee ) {
        Map<String, BioMaterial> bmMap = new HashMap<>();

        Collection<BioAssay> bioAssays = ee.getBioAssays();
        for ( BioAssay bioAssay : bioAssays ) {

            BioMaterial bm = bioAssay.getSampleUsed();
            if ( bmMap.containsKey( bm.getName() ) ) {
                // this might not actually be an error (more than one bioassay per biomaterial is possible) - but just in case...
                throw new IllegalStateException(
                        "More than one biomaterial with the same name: '" + bm.getName() + "'\n" + bmMap.get( bm.getName() ) + "\n" + bm );
            }

            bmMap.put( bm.getName(), bm );
            bmMap.put( bioAssay.getName(), bm ); // this is okay, if we have only one platform, which should be the case.

            if ( bioAssay.getAccession() != null ) {
                // e.g. GSM123455
                String accession = bioAssay.getAccession().getAccession();
                if ( bmMap.containsKey( accession ) ) {
                    throw new IllegalStateException( "Two bioassays with the same accession: " + accession );
                }
                bmMap.put( accession, bm );
            }

            // I think it will always be null, if it is from GEO anyway.
            if ( bm.getExternalAccession() != null ) {
                String accession = bm.getExternalAccession().getAccession();
                if ( bmMap.containsKey( accession ) ) {
                    throw new IllegalStateException( "Two biomaterials with the same accession: " + accession );
                }
                bmMap.put( accession, bm );
            }

        }
        return bmMap;
    }

    /**
     * RNA-seq
     *
     * @return QT
     */
    private QuantitationType makeCountQt() {
        QuantitationType qt = QuantitationType.Factory.newInstance();
        qt.setName( "Counts" );
        qt.setDescription( "Read counts for gene model" );
        qt.setGeneralType( GeneralType.QUANTITATIVE );
        qt.setType( StandardQuantitationType.COUNT );
        qt.setScale( ScaleType.COUNT );
        qt.setRepresentation( PrimitiveType.DOUBLE );
        qt.setIsRecomputedFromRawData( true ); // assume this is true...
        return qt;
    }

    /**
     * RNA-seq
     *
     * @return QT
     */
    private QuantitationType makeRPKMQt() {
        QuantitationType qt = QuantitationType.Factory.newInstance();
        qt.setName( "RPKM" );
        qt.setDescription( "Reads (or fragments) per kb of gene model per million reads" );
        qt.setGeneralType( GeneralType.QUANTITATIVE );
        qt.setType( StandardQuantitationType.AMOUNT );
        qt.setRepresentation( PrimitiveType.DOUBLE );
        qt.setScale( ScaleType.LINEAR );
        qt.setIsRecomputedFromRawData( true ); // assume this is true...
        return qt;
    }

    /**
     * RNA-seq
     *
     * @return QT
     */
    private QuantitationType makelog2cpmQt() {
        QuantitationType qt = QuantitationType.Factory.newInstance();
        qt.setName( "log2cpm" );
        qt.setDescription( "log-2 transformed read counts per million" );
        qt.setGeneralType( GeneralType.QUANTITATIVE );
        qt.setType( StandardQuantitationType.AMOUNT );
        qt.setScale( ScaleType.LOG2 );
        qt.setRepresentation( PrimitiveType.DOUBLE );
        qt.setIsPreferred( true );
        qt.setIsRecomputedFromRawData( true ); // assume this is true...
        return qt;
    }

    /**
     * Non-Affymetrix
     *
     * @param ee             experiment
     * @param targetPlatform target platform
     * @param data           data
     * @param qt             QT
     * @return raw vectors
     */
    private Collection<RawExpressionDataVector> makeNewVectors( ExpressionExperiment ee, ArrayDesign targetPlatform,
            ExpressionDataDoubleMatrix data, QuantitationType qt ) {
        Collection<RawExpressionDataVector> vectors = new HashSet<>();

        BioAssayDimension bioAssayDimension = data.getBioAssayDimension();

        assert bioAssayDimension != null;
        assert !bioAssayDimension.getBioAssays().isEmpty();

        bioAssayDimension = assayDimensionService.findOrCreate( bioAssayDimension );

        assert !bioAssayDimension.getBioAssays().isEmpty();

        for ( int i = 0; i < data.rows(); i++ ) {
            CompositeSequence cs = data.getRowElement( i ).getDesignElement();
            if ( cs == null ) {
                continue;
            }
            if ( !cs.getArrayDesign().equals( targetPlatform ) ) {
                throw new IllegalArgumentException(
                        "Input data must use the target platform (was: " + cs.getArrayDesign() + ", expected: "
                                + targetPlatform );
            }
            RawExpressionDataVector vector = RawExpressionDataVector.Factory.newInstance();
            vector.setDesignElement( cs );
            vector.setQuantitationType( qt );
            vector.setExpressionExperiment( ee );
            vector.setBioAssayDimension( bioAssayDimension );
            vector.setDataAsDoubles( data.getRowAsDoubles( i ) );
            vectors.add( vector );
        }
        return vectors;
    }

    /**
     * Generic
     *
     * @param ee          experiment
     * @param rawMatrix   raw matrix
     * @param finalMatrix final matrix
     */
    private void matchBioMaterialsToColNames( ExpressionExperiment ee, DoubleMatrix<String, String> rawMatrix,
            DoubleMatrix<CompositeSequence, BioMaterial> finalMatrix ) {
        // match column names to the samples. can have any order so be careful.
        List<String> colNames = rawMatrix.getColNames();
        Map<String, BioMaterial> bmMap = this.makeBioMaterialNameMap( ee );

        List<BioMaterial> newColNames = new ArrayList<>();
        for ( String colName : colNames ) {
            BioMaterial bm = bmMap.get( colName );
            if ( bm == null ) {
                throw new IllegalStateException(
                        "Could not match a column name to a biomaterial: " + colName + "; Available keys were:\n"
                                + StringUtils.join( bmMap.keySet(), "\n" ) );
            }
            newColNames.add( bm );
        }

        finalMatrix.setColumnNames( newColNames );
    }

    /**
     * Generic
     *
     * @param rawMatrix         matrix
     * @param targetArrayDesign ad
     * @return matrix with row names fixed up. ColumnNames still need to be done.
     */
    private DoubleMatrix<CompositeSequence, BioMaterial> matchElementsToRowNames( ArrayDesign targetArrayDesign,
            DoubleMatrix<String, String> rawMatrix ) {

        Map<String, CompositeSequence> pnmap = new HashMap<>();

        for ( CompositeSequence cs : targetArrayDesign.getCompositeSequences() ) {
            pnmap.put( cs.getName(), cs );
        }
        int failedMatch = 0;
        int timesWarned = 0;
        List<CompositeSequence> newRowNames = new ArrayList<>();
        List<String> usableRowNames = new ArrayList<>();
        assert !rawMatrix.getRowNames().isEmpty();
        for ( String rowName : rawMatrix.getRowNames() ) {
            CompositeSequence cs = pnmap.get( rowName );
            if ( cs == null ) {
                /*
                 * This might be okay, but not too much
                 */
                failedMatch++;
                if ( timesWarned < 20 ) {
                    DataUpdaterImpl.log.warn( "No platform match to element named: " + rowName );
                }
                if ( timesWarned == 20 ) {
                    DataUpdaterImpl.log.warn( "Further warnings suppressed" );
                }
                timesWarned++;
                continue;
            }
            usableRowNames.add( rowName );
            newRowNames.add( cs );
        }

        if ( usableRowNames.isEmpty() || newRowNames.isEmpty() ) {
            throw new IllegalArgumentException( "None of the rows matched the given platform elements" );
        }
        DoubleMatrix<CompositeSequence, BioMaterial> finalMatrix;
        if ( failedMatch > 0 ) {
            DataUpdaterImpl.log.warn( failedMatch + "/" + rawMatrix.rows()
                    + " elements could not be matched to the platform. Lines that did not match will be ignored." );
            DoubleMatrix<String, String> useableData = rawMatrix.subsetRows( usableRowNames );
            finalMatrix = new DenseDoubleMatrix<>( useableData.getRawMatrix() );

        } else {
            finalMatrix = new DenseDoubleMatrix<>( rawMatrix.getRawMatrix() );

        }
        finalMatrix.setRowNames( newRowNames );
        if ( finalMatrix.getRowNames().isEmpty() ) {
            throw new IllegalStateException( "Failed to get row names" );
        }

        return finalMatrix; // not actually final.
    }

    /**
     * Generic
     *
     * @param ee            experiment
     * @param rawDataChange what was done to the raw data before this call ("replaced", "added"), for the error message
     * @throws RawDataPostprocessingException if post-processing fails; the raw data change is already committed
     */
    private void postprocess( ExpressionExperiment ee, String rawDataChange ) {
        // several transactions
        for ( int attempt = 1; ; attempt++ ) {
            try {
                preprocessorService.process( ee );
                return;
            } catch ( RuntimeException e ) {
                if ( attempt < POSTPROCESS_MAX_ATTEMPTS && isLockFailure( e ) ) {
                    long delay = postprocessRetryDelayMillis * attempt;
                    log.warn( "Post-processing of " + ee + " hit a database lock failure (attempt " + attempt + " of "
                            + POSTPROCESS_MAX_ATTEMPTS + "), retrying in " + delay + " ms: " + e.getMessage() );
                    try {
                        Thread.sleep( delay );
                    } catch ( InterruptedException ie ) {
                        Thread.currentThread().interrupt();
                        throw new RawDataPostprocessingException( ee, rawDataChange, e );
                    }
                    continue;
                }
                throw new RawDataPostprocessingException( ee, rawDataChange, e );
            }
        }
    }

    /**
     * True if the exception or one of its causes is a deadlock or lock-wait failure reported by the database.
     */
    static boolean isLockFailure( Throwable e ) {
        for ( Throwable t = e; t != null; t = t.getCause() ) {
            if ( t instanceof org.springframework.dao.PessimisticLockingFailureException
                    || t instanceof org.hibernate.exception.LockAcquisitionException ) {
                return true;
            }
            if ( t.getCause() == t ) {
                break;
            }
        }
        return false;
    }

    //    /**
    //     * For a RNA-seq count matrix, remove rows that have only zeros.
    //     *
    //     * @param  countEEMatrix
    //     * @return               filtered matrix
    //     */
    //    private ExpressionDataDoubleMatrix removeNoDataRows( ExpressionDataDoubleMatrix countEEMatrix ) {
    //        RowLevelFilter filter = new RowLevelFilter();
    //        filter.setMethod( Method.MAX );
    //        filter.setLowCut( 0.0 ); // rows whose maximum value is greater than zero will be kept.
    //        return filter.filter( countEEMatrix );
    //    }

    /**
     * Affymetrix: Switches bioassays on the original platform to the target platform (if they are the same, nothing
     * will be done)
     *
     * @param ee             presumed thawed
     * @param targetPlatform target platform
     * @param toBeSwitched   if necessary, specific which bioassays need to be switched (case: merged and re-run); or
     *                       null
     * @return how many were switched
     */
    private int switchBioAssaysToTargetPlatform( ExpressionExperiment ee, ArrayDesign targetPlatform, @Nullable Collection<BioAssay> toBeSwitched ) {
        int i = 0;
        for ( BioAssay ba : ee.getBioAssays() ) {
            if ( toBeSwitched != null && !toBeSwitched.contains( ba ) )
                continue;
            // don't clobber the original value if this is getting switched "again"
            if ( ba.getOriginalPlatform() == null ) {
                ba.setOriginalPlatform( ba.getArrayDesignUsed() );
            }
            ba.setArrayDesignUsed( targetPlatform );
            bioAssayService.update( ba );
            i++;
        }
        return i;
    }
}
