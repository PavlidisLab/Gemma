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
package ubic.gemma.core.analysis.expression.diff;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import ubic.gemma.core.analysis.service.ExpressionDataMatrixService;
import ubic.gemma.core.datastructure.matrix.ExpressionDataDoubleMatrix;
import ubic.gemma.model.analysis.expression.diff.DifferentialExpressionAnalysis;
import ubic.gemma.model.common.quantitationtype.QuantitationType;
import ubic.gemma.model.common.quantitationtype.QuantitationTypeUtils;
import ubic.gemma.model.common.quantitationtype.ScaleType;
import ubic.gemma.model.expression.bioAssayData.RawExpressionDataVector;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.expression.experiment.ExpressionExperimentSubSet;
import ubic.gemma.model.expression.experiment.FactorValue;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static ubic.gemma.core.analysis.expression.diff.DiffExAnalyzerUtils.determineAnalysisType;

/**
 * A differential expression analysis tool that executes the appropriate analysis based on the number of experimental
 * factors and factor values, as well as the block design.
 * <p>
 * Implementations of the selected analyses; t-test, one way anova, and two-way anova with and without interactions are
 * based on the details of the paper written by P. Pavlidis, Methods 31 (2003) 282-289.
 * <p>
 * See http://www.bioinformatics.ubc.ca/pavlidis/lab/docs/reprints/anova-methods.pdf.
 *
 * @author keshav
 */
@Component
class AnalysisSelectionAndExecutionService {

    private static final Log log = LogFactory.getLog( AnalysisSelectionAndExecutionService.class );

    @Autowired
    private ExpressionExperimentService expressionExperimentService;
    @Autowired
    private DiffExAnalyzer diffExAnalyzer;
    @Autowired
    private ExpressionDataMatrixService expressionDataMatrixService;

    public Collection<DifferentialExpressionAnalysis> analyze( ExpressionExperiment expressionExperiment,
            DifferentialExpressionAnalysisConfig config ) {
        config.setRawCounts( loadRawCounts( expressionExperiment ) );
        // the samples that are not analyzed have to go before anything is decided from the sample set: the analysis
        // type, the baselines, whether a factor is complete and the degrees of freedom are all computed from it
        ExpressionDataDoubleMatrix dmatrix = DiffExAnalyzerUtils.dropSamplesNotAnalyzed( expressionDataMatrixService
                .getProcessedExpressionDataMatrix( expressionExperiment, true ) );

        AnalysisType analyzer = DiffExAnalyzerUtils.determineAnalysisType( expressionExperiment, config, dmatrix.getBioMaterials() );

        if ( analyzer == null ) {
            throw new RuntimeException( "Could not locate an appropriate analyzer" );
        }

        // if this is a subset analysis, see if we can reuse an existing set of subsets
        if ( config.getSubsetFactor() != null ) {
            Map<FactorValue, ExpressionExperimentSubSet> subsets = expressionExperimentService.getSubSetsByFactorValue( expressionExperiment, config.getSubsetFactor(), dmatrix.getBioAssayDimension() );
            if ( subsets != null ) {
                log.info( String.format( "%s already has subsets for %s, reusing them:%n\t%s", expressionExperiment,
                        config.getSubsetFactor(),
                        subsets.entrySet().stream().map( e -> e.getKey() + " -> " + e.getValue() ).collect( Collectors.joining( "\n\t" ) ) ) );
                return diffExAnalyzer.run( expressionExperiment, subsets, dmatrix, config );
            } else {
                log.debug( expressionExperiment + " does not have subsets for " + config.getSubsetFactor() + " they will be created by the analyzer." );
            }
        }

        return diffExAnalyzer.run( expressionExperiment, dmatrix, config );
    }

    public DifferentialExpressionAnalysis analyze( ExpressionExperimentSubSet subset,
            DifferentialExpressionAnalysisConfig config ) {
        config.setRawCounts( loadRawCounts( subset.getSourceExperiment() ) );
        ExpressionDataDoubleMatrix dmatrix = DiffExAnalyzerUtils.dropSamplesNotAnalyzed( expressionDataMatrixService
                .getProcessedExpressionDataMatrix( subset.getSourceExperiment(), true ) );

        AnalysisType analyzer = DiffExAnalyzerUtils.determineAnalysisType( subset, config, dmatrix.getBioMaterials() );

        if ( analyzer == null ) {
            throw new RuntimeException( "Could not locate an appropriate analyzer" );
        }

        return diffExAnalyzer.run( subset, dmatrix, config );
    }

    /**
     * Load the raw counts of an experiment, used to decide which design elements are exempt from the minimum variance
     * filter.
     * <p>
     * When there are several sets of linear-scale counts, the one named {@code Counts} is used.
     *
     * @return the counts, or {@code null} if there are none, or if it is unclear which set to use
     */
    @Nullable
    private ExpressionDataDoubleMatrix loadRawCounts( ExpressionExperiment ee ) {
        List<QuantitationType> countQts = expressionExperimentService.getQuantitationTypesByVectorType( ee )
                .getOrDefault( RawExpressionDataVector.class, Collections.emptySet() ).stream()
                .filter( qt -> QuantitationTypeUtils.isCount( qt ) && qt.getScale() == ScaleType.COUNT )
                .collect( Collectors.toList() );
        if ( countQts.size() > 1 ) {
            countQts.removeIf( qt -> !"Counts".equalsIgnoreCase( qt.getName() ) );
        }
        if ( countQts.size() != 1 ) {
            log.info( "No single set of raw counts for " + ee + "; the minimum variance filter applies to all design elements." );
            return null;
        }
        QuantitationType countQt = countQts.iterator().next();
        // a data matrix cannot be built from vectors on several dimensions, as for experiments on several platforms
        if ( expressionExperimentService.getBioAssayDimensionsWithAssays( ee, countQt ).size() != 1 ) {
            log.warn( "The raw counts of " + ee + " are not on a single set of samples; the minimum variance filter applies to all design elements." );
            return null;
        }
        return expressionDataMatrixService.getRawExpressionDataMatrix( ee, countQt );
    }
}
