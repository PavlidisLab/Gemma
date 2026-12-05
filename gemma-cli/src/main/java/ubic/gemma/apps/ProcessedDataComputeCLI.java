/*
 * The Gemma project
 *
 * Copyright (c) 2007 University of British Columbia
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package ubic.gemma.apps;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.springframework.beans.factory.annotation.Autowired;
import ubic.gemma.core.analysis.preprocess.PreprocessorService;
import ubic.gemma.core.analysis.preprocess.QuantitationTypeDetectionRelatedPreprocessingException;
import ubic.gemma.core.analysis.preprocess.detect.InferredQuantitationMismatchException;
import ubic.gemma.core.analysis.preprocess.detect.SuspiciousValuesForQuantitationException;
import ubic.gemma.model.common.quantitationtype.ScaleType;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditTrailService;
import ubic.gemma.persistence.service.common.quantitationtype.QuantitationTypeService;
import ubic.gemma.model.common.auditAndSecurity.eventType.ProcessedVectorComputationEvent;
import ubic.gemma.model.common.quantitationtype.QuantitationType;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.expression.bioAssayData.ProcessedExpressionDataVectorService;
import ubic.gemma.persistence.service.expression.bioAssayData.ProcessedExpressionDataVectorServiceImpl;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import java.util.stream.Collectors;

/**
 * Prepare the "processed" expression data vectors, and can also do batch correction.
 *
 * @author xwan, paul
 * @see    ProcessedExpressionDataVectorServiceImpl
 */
public class ProcessedDataComputeCLI extends ExpressionExperimentManipulatingCLI {

    private static final String
            UPDATE_DIAGNOSTICS_OPTION = "diagupdate",
            UPDATE_RANKS_OPTION = "rankupdate",
            IGNORE_QUANTITATION_MISMATCH_OPTION = "ignoreqm",
            FIX_SCALE_OPTION = "fixscale",
            PCA_COMPONENTS_OPTION = "k";

    @Autowired
    private PreprocessorService preprocessorService;
    @Autowired
    private ProcessedExpressionDataVectorService processedVectorService;
    @Autowired
    private ExpressionExperimentService expressionExperimentService;
    @Autowired
    private QuantitationTypeService quantitationTypeService;

    //   private boolean batchCorrect = false;
    private boolean updateRanks = false;
    private boolean updateDiagnostics = false;
    private boolean ignoreQuantitationMismatch = false;
    private boolean fixScale = false;
    /**
     * Leading components for the PCA diagnostic; 0 computes the full decomposition.
     */
    private int numPcaComponents = 0;

    @Override
    protected void buildExperimentOptions( Options options ) {
        addForceOption( options );
        addLimitingDateOption( options );
        options.addOption( UPDATE_DIAGNOSTICS_OPTION, false,
                "Only update the diagnostics without recomputing data (PCA, M-V, sample correlation, GEEQ; may be combined with other options)" );
        options.addOption( UPDATE_RANKS_OPTION, false, "Only update the expression intensity rank information (may be combined with other options)" );
        options.addOption( IGNORE_QUANTITATION_MISMATCH_OPTION, false, "Ignore mismatch between raw quantitations and that inferred from data" );
        options.addOption( FIX_SCALE_OPTION, false, "When the only problem is that the recorded scale (LINEAR, LOG2 or LOGBASEUNKNOWN) of the raw "
                + "quantitation type differs from the one inferred from the data, store the inferred scale on the quantitation type "
                + "and process again. Unlike -" + IGNORE_QUANTITATION_MISMATCH_OPTION + ", which transforms the data according to the "
                + "recorded scale, this changes the record, not the data." );
        options.addOption( Option.builder( PCA_COMPONENTS_OPTION ).longOpt( "pca-components" )
                .hasArg().type( Number.class )
                .desc( "Compute only this many leading components for the PCA diagnostic instead of the full "
                        + "decomposition, as 'pca -k' does, for datasets too large for it (e.g. single-cell pseudo-bulks "
                        + "with thousands of samples). By default the full decomposition is computed." )
                .get() );
        //  options.addOption( outputFileOption );
    }

    @Override
    protected void processExperimentOptions( CommandLine commandLine ) throws ParseException {
        this.updateDiagnostics = commandLine.hasOption( UPDATE_DIAGNOSTICS_OPTION );
        this.updateRanks = commandLine.hasOption( UPDATE_RANKS_OPTION );
        this.ignoreQuantitationMismatch = commandLine.hasOption( IGNORE_QUANTITATION_MISMATCH_OPTION );
        this.fixScale = commandLine.hasOption( FIX_SCALE_OPTION );
        if ( this.fixScale && this.ignoreQuantitationMismatch ) {
            throw new ParseException( "-" + FIX_SCALE_OPTION + " and -" + IGNORE_QUANTITATION_MISMATCH_OPTION + " cannot be combined." );
        }
        if ( commandLine.hasOption( PCA_COMPONENTS_OPTION ) ) {
            this.numPcaComponents = ( ( Number ) commandLine.getParsedOptionValue( PCA_COMPONENTS_OPTION ) ).intValue();
            if ( this.numPcaComponents < 1 ) {
                throw new ParseException( "-" + PCA_COMPONENTS_OPTION + " must be at least 1." );
            }
        }
    }

    @Override
    public String getCommandName() {
        return "makeProcessedData";
    }

    @Override
    public String getShortDesc() {
        return "Performs preprocessing. Optionally can do only selected processing steps including batch correction, rank computation and diagnostic computation";
    }

    @Override
    protected void processExpressionExperiment( ExpressionExperiment ee ) {
        getPipelineJobReporter().stage( "processed-data:" + ee.getShortName() );
        if ( expressionExperimentService.isTroubled( ee ) && !isForce() ) {
            addWarningObject( ee, "Skipping troubled experiment " + ee.getShortName() + ", use -" + FORCE_OPTION + " to process." );
            return;
        }

        // -mdate: skip datasets whose processed data was computed after the limiting date; noNeedToRun records why
        if ( getLimitingDate() != null && noNeedToRun( ee, ProcessedVectorComputationEvent.class ) ) {
            return;
        }

        ee = this.eeService.thaw( ee );

        if ( this.updateDiagnostics || this.updateRanks ) {
            log.info( "Skipping processed data vector creation; only doing selected postprocessing steps" );

            if ( this.updateRanks ) {
                log.info( "Updating ranks: " + ee );
                this.processedVectorService.updateRanks( ee );
                // Note the auditing is done by the service.
                addSuccessObject( ee, "Updated ranks on processed vectors." );
            }

            if ( this.updateDiagnostics ) {
                log.info( "Updating diagnostics: " + ee );
                this.preprocessorService.processDiagnostics( ee, numPcaComponents );
                // Note the auditing is done by the service.
                addSuccessObject( ee, "Updated diagnostics." );
            }
        } else {
            try {
                // this does all of the steps including batch correction
                try {
                    this.preprocessorService.process( ee, ignoreQuantitationMismatch, false, numPcaComponents );
                } catch ( QuantitationTypeDetectionRelatedPreprocessingException e ) {
                    if ( fixScale && fixRecordedScale( ee, e ) ) {
                        this.preprocessorService.process( ee, false, false, numPcaComponents );
                    } else {
                        throw e;
                    }
                }
                // Note the auditing is done by the service.
                addSuccessObject( ee, "Post-processed." );
            } catch ( QuantitationTypeDetectionRelatedPreprocessingException e ) {
                if ( e.getCause() instanceof SuspiciousValuesForQuantitationException ) {
                    SuspiciousValuesForQuantitationException actual = ( SuspiciousValuesForQuantitationException ) e.getCause();
                    QuantitationType qt = actual.getQuantitationType();
                    addErrorObject( String.format( "%s:\n%s", ee, qt ), String.format( "The following issues were found in expression data:\n\n - %s\n\nYou may ignore this by setting the -%s option.",
                            actual
                                    .getSuspiciousValues().stream()
                                    .map( SuspiciousValuesForQuantitationException.SuspiciousValueResult::toString )
                                    .collect( Collectors.joining( "\n - " ) ), IGNORE_QUANTITATION_MISMATCH_OPTION ) );
                } else {
                    throw e;
                }
            }
        }

        try {
            refreshExpressionExperimentFromGemmaWeb( ee, true, false );
        } catch ( Exception e ) {
            addWarningObject( ee, "Failed to refresh experiment from Gemma Web.", e );
        }
    }

    /**
     * The scales that {@code -fixscale} may store. A base the data cannot name (LOGBASEUNKNOWN) is never written.
     */
    private static boolean isLinearOrLog2( ScaleType scale ) {
        return scale == ScaleType.LINEAR || scale == ScaleType.LOG2;
    }

    private static boolean isLogOrLinear( ScaleType scale ) {
        return scale == ScaleType.LINEAR || scale == ScaleType.LOG2 || scale == ScaleType.LOGBASEUNKNOWN;
    }

    /**
     * Store the inferred scale on the quantitation type if that is the only disagreement: the recorded and the
     * recorded scale is LINEAR, LOG2 or LOGBASEUNKNOWN, the inferred scale is LINEAR or LOG2, and the type and ratiometric flag agree.
     *
     * @return true if the quantitation type was updated
     */
    private boolean fixRecordedScale( ExpressionExperiment ee, QuantitationTypeDetectionRelatedPreprocessingException e ) {
        if ( !( e.getCause() instanceof InferredQuantitationMismatchException ) ) {
            return false;
        }
        InferredQuantitationMismatchException m = ( InferredQuantitationMismatchException ) e.getCause();
        QuantitationType qt = m.getQuantitationType();
        QuantitationType inferred = m.getInferredQuantitationType();
        if ( qt == null || qt.getId() == null || inferred == null || qt.getScale() == inferred.getScale()
                || !isLogOrLinear( qt.getScale() ) || !isLinearOrLog2( inferred.getScale() )
                || qt.getType() != inferred.getType() || qt.getIsRatio() != inferred.getIsRatio() ) {
            return false;
        }
        QuantitationType persistent = quantitationTypeService.loadOrFail( qt.getId() );
        ScaleType recorded = persistent.getScale();
        persistent.setScale( inferred.getScale() );
        quantitationTypeService.update( persistent );
        String note = String.format( "Changed the scale of the quantitation type %s [ID=%d] from %s to %s, the scale inferred from the data.",
                persistent.getName(), persistent.getId(), recorded, inferred.getScale() );
        log.info( ee.getShortName() + ": " + note );
        auditTrailService.addUpdateEvent( ee, note );
        return true;
    }
}
