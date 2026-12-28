/*
 * The Gemma project
 *
 * Copyright (c) 2010 University of British Columbia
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

import cern.colt.list.DoubleArrayList;
import cern.colt.matrix.DoubleMatrix1D;
import cern.colt.matrix.impl.DenseDoubleMatrix1D;
import cern.colt.matrix.impl.DenseDoubleMatrix2D;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import ubic.gemma.core.util.matrix.DoubleMatrix;
import ubic.gemma.core.util.matrix.ObjectMatrix;
import ubic.gemma.core.util.math.DescriptiveWithMissing;
import ubic.gemma.core.util.math.MultipleTestCorrection;
import ubic.gemma.core.util.math.Rank;
import ubic.gemma.core.util.math.MathUtil;
import ubic.gemma.core.util.math.linearmodels.*;
import ubic.gemma.core.analysis.preprocess.convert.QuantitationTypeConversionException;
import ubic.gemma.core.analysis.preprocess.convert.QuantitationTypeConversionUtils;
import ubic.gemma.core.analysis.preprocess.filter.FilteringException;
import ubic.gemma.core.datastructure.matrix.ExpressionDataDoubleMatrix;
import ubic.gemma.core.datastructure.matrix.io.MatrixWriter;
import ubic.gemma.core.util.BuildInfo;
import ubic.gemma.model.analysis.expression.diff.*;
import ubic.gemma.model.common.quantitationtype.QuantitationType;
import ubic.gemma.model.common.quantitationtype.ScaleType;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.bioAssayData.ProcessedExpressionDataVector;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.designElement.CompositeSequence;
import ubic.gemma.model.expression.experiment.*;
import ubic.gemma.model.genome.Gene;
import ubic.gemma.persistence.service.expression.designElement.CompositeSequenceService;
import ubic.gemma.persistence.util.EntityUrlBuilder;

import org.springframework.lang.NonNull;
import org.springframework.lang.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import static ubic.gemma.core.analysis.expression.diff.DiffExAnalyzerUtils.createBADMap;
import static ubic.gemma.core.analysis.expression.diff.DiffExAnalyzerUtils.makeDataMatrix;
import static ubic.gemma.core.datastructure.matrix.ExpressionDataMatrixColumnSort.orderByExperimentalDesign;

/**
 * Handles fitting linear models with continuous or fixed-level covariates. Data are always log-transformed.
 * <p>
 * Interactions can be included if a DifferentialExpressionAnalysisConfig is passed as an argument to 'run'. Currently
 * we only support interactions if there are two factors in the model (no more).
 * <p>
 * One factor can be constant (the same value for all samples); such a factor will be analyzed by looking at the
 * intercept in the fitted model. This is only appropriate for 'non-reference' designs on ratiometric arrays.
 * <p>
 * This also supports subsetting the data based on a factor. For example, a data set with "tissue" as a factor could be
 * analyzed per-tissue rather than with tissue as a covariate.
 * <p>
 * This only handles the analysis, not the persistence or output of the results.
 *
 * @author paul
 */
@Component
@Slf4j
@ParametersAreNonnullByDefault
public class LinearModelAnalyzer implements DiffExAnalyzer {

    /**
     * Preset levels for which we will store the HitListSizes.
     */
    private static final double[] qValueThresholdsForHitLists = new double[] { 0.001, 0.005, 0.01, 0.05, 0.1 };

    private static final String EXCLUDE_WARNING = "Found Factor Value with DE_Exclude characteristic. Skipping current subset.";

    /**
     * This keeps factor ordered the same way that they appear in the design matrix.
     */
    private static final Comparator<ExperimentalFactor> FACTOR_COMPARATOR =
            Comparator.comparing( DiffExAnalyzerUtils::nameForR, Comparator.naturalOrder() );

    private static final Comparator<BioMaterial> SAMPLE_COMPARATOR =
            Comparator.comparing( DiffExAnalyzerUtils::nameForR, Comparator.naturalOrder() );

    @Autowired
    private CompositeSequenceService compositeSequenceService;
    @Autowired
    private AsyncTaskExecutor taskExecutor;
    @Autowired
    private EntityUrlBuilder entityUrlBuilder;
    @Autowired
    private BuildInfo buildInfo;

    /**
     * Generate HitListSize entities that will be stored to count the number of diff. ex probes at various preset
     * thresholds, to avoid wasting time generating these counts on the fly later. This is done automatically during
     * analysis, so is just here to allow 'backfilling'.
     *
     * @param probeToGeneMap map
     * @param results        results
     * @return hit list sizes
     */
    private Set<HitListSize> computeHitListSizes( Collection<DifferentialExpressionAnalysisResult> results,
            Map<CompositeSequence, Collection<Gene>> probeToGeneMap ) {
        Set<HitListSize> hitListSizes = new HashSet<>();
        StopWatch timer = new StopWatch();
        timer.start();
        double maxThreshold = MathUtil.max( LinearModelAnalyzer.qValueThresholdsForHitLists );

        Collection<Gene> allGenes = new HashSet<>();
        for ( Collection<Gene> genes : probeToGeneMap.values() ) {
            allGenes.addAll( genes );
        }

        // maps from Doubles are a bit dodgy...
        Map<Double, Integer> upCounts = new HashMap<>();
        Map<Double, Integer> downCounts = new HashMap<>();
        Map<Double, Integer> eitherCounts = new HashMap<>();

        Map<Double, Integer> upCountGenes = new HashMap<>();
        Map<Double, Integer> downCountGenes = new HashMap<>();
        Map<Double, Integer> eitherCountGenes = new HashMap<>();

        Collection<Gene> seenGenes = new HashSet<>();
        for ( DifferentialExpressionAnalysisResult r : results ) {

            Double corrP = r.getCorrectedPvalue();
            if ( corrP == null || corrP > maxThreshold ) {
                continue;
            }

            CompositeSequence probe = r.getProbe();
            Collection<Gene> genesForProbe = probeToGeneMap.get( probe );
            int numGenes = 0;
            if ( genesForProbe != null ) {
                numGenes = this.countNumberOfGenesNotSeenAlready( genesForProbe, seenGenes );
            }

            // if ( numGenes == 0 ) // This is okay; it might mean we already counted it as differentially expressed.

            Collection<ContrastResult> crs = r.getContrasts();
            boolean up = false;
            boolean down = false;

            /*
             * We set up and down to be true (either or both) if at least on contrast is shown.
             */
            for ( ContrastResult cr : crs ) {
                Double lf = cr.getLogFoldChange();
                //noinspection StatementWithEmptyBody // Better readability
                if ( lf == null ) {
                    /*
                     * A contrast which is actually not valid, so it won't be counted in the hit list.
                     */
                } else if ( lf < 0 ) {
                    down = true;
                } else if ( lf > 0 ) {
                    up = true;
                }
            }

            for ( double thresh : LinearModelAnalyzer.qValueThresholdsForHitLists ) {

                if ( !upCounts.containsKey( thresh ) ) {
                    upCounts.put( thresh, 0 );
                    upCountGenes.put( thresh, 0 );
                }
                if ( !downCounts.containsKey( thresh ) ) {
                    downCounts.put( thresh, 0 );
                    downCountGenes.put( thresh, 0 );
                }
                if ( !eitherCounts.containsKey( thresh ) ) {
                    eitherCounts.put( thresh, 0 );
                    eitherCountGenes.put( thresh, 0 );
                }

                if ( corrP < thresh ) {
                    if ( up ) {
                        upCounts.put( thresh, upCounts.get( thresh ) + 1 );
                        upCountGenes.put( thresh, upCountGenes.get( thresh ) + numGenes );
                    }
                    if ( down ) {
                        downCounts.put( thresh, downCounts.get( thresh ) + 1 );
                        downCountGenes.put( thresh, downCountGenes.get( thresh ) + numGenes );
                    }

                    eitherCounts.put( thresh, eitherCounts.get( thresh ) + 1 );
                    eitherCountGenes.put( thresh, eitherCountGenes.get( thresh ) + numGenes );

                }
            }

        }

        for ( double thresh : LinearModelAnalyzer.qValueThresholdsForHitLists ) {
            // Ensure we don't set values to null.
            int up = upCounts.getOrDefault( thresh, 0 );
            int down = downCounts.getOrDefault( thresh, 0 );
            int either = eitherCounts.getOrDefault( thresh, 0 );

            int upGenes = upCountGenes.getOrDefault( thresh, 0 );
            int downGenes = downCountGenes.getOrDefault( thresh, 0 );
            int eitherGenes = eitherCountGenes.getOrDefault( thresh, 0 );

            assert !( allGenes.size() < upGenes || allGenes.size() < downGenes
                    || allGenes.size() < eitherGenes ) : "There were more genes differentially expressed than exist in the experiment";

            HitListSize upS = HitListSize.Factory.newInstance( thresh, up, Direction.UP, upGenes );
            HitListSize downS = HitListSize.Factory.newInstance( thresh, down, Direction.DOWN, downGenes );
            HitListSize eitherS = HitListSize.Factory.newInstance( thresh, either, Direction.EITHER, eitherGenes );

            hitListSizes.add( upS );
            hitListSizes.add( downS );
            hitListSizes.add( eitherS );

            assert upGenes <= eitherGenes : "More genes upregulated than upregulated+downregulated";
            assert downGenes <= eitherGenes : "More genes downregulated than upregulated+downregulated";

        }

        if ( timer.getTime() > 1000 ) {
            LinearModelAnalyzer.log.info( "Hitlist computation: " + timer.getTime() + " ms" );
        }
        return hitListSizes;
    }

    /**
     * Utility method
     *
     * @param probeToGeneMap map
     * @param resultList     result list
     * @return number of genes tested
     */
    private int getNumberOfGenesTested( Collection<DifferentialExpressionAnalysisResult> resultList,
            Map<CompositeSequence, Collection<Gene>> probeToGeneMap ) {

        Collection<Gene> gs = new HashSet<>();
        for ( DifferentialExpressionAnalysisResult d : resultList ) {
            CompositeSequence probe = d.getProbe();
            if ( probeToGeneMap.containsKey( probe ) ) {
                gs.addAll( probeToGeneMap.get( probe ) );
            }
        }
        return gs.size();
    }


    /**
     * I apologize for this being so complicated. Basically there are four phases:
     * <ol>
     * <li>Get the data matrix and factors</li>
     * <li>Determine baseline groups; build model and contrasts</li>
     * <li>Run the analysis</li>
     * <li>Postprocess the analysis</li>
     * </ol>
     * By far the most complex is #2 -- it depends on which factors and what kind they are.
     */
    @Override
    public Collection<DifferentialExpressionAnalysis> run( ExpressionExperiment expressionExperiment,
            ExpressionDataDoubleMatrix dmatrix, DifferentialExpressionAnalysisConfig config ) throws AnalysisException {

        /*
         * Initialize our matrix and factor lists...
         */
        List<ExperimentalFactor> factors = config.getFactorsToInclude().stream()
                .sorted( FACTOR_COMPARATOR )
                .collect( Collectors.toList() );

        // DE_Exclude and outlier samples are dropped from the matrix by
        // DiffExAnalyzerUtils.dropSamplesNotAnalyzed before it gets here, so samplesUsed is the analyzed set
        List<BioMaterial> samplesUsed = orderByExperimentalDesign( dmatrix, factors, null );

        dmatrix = dmatrix.sliceColumns( samplesUsed, createBADMap( samplesUsed ) ); // enforce ordering

        // Baselines come off the PRUNED list, the way the subset path derives them. dropIncompleteFactors
        // removes a factor some sample carries no value for, the design matrix is built from what survives, and
        // makeDesignMatrix calls setBaseline for every entry of this map -- so a baseline for a dropped factor
        // fails the whole analysis with "No factor known by name fact.2, choices are: fact.1". Deriving it
        // beforehand made that the normal case rather than an edge one: getBaselineConditions falls back to the
        // FIRST sample's factor values, so a factor missing on any later sample still gets an entry.
        dropIncompleteFactors( samplesUsed, factors );

        // A factor with two curator-marked baselines has no single reference level, so it cannot be run as one
        // contrast. That design is legitimate -- a dataset holding two experiments has a baseline per experiment --
        // and the way to analyze it is to subset. Refuse rather than proceed: getBaselineLevels takes whichever
        // marked value it reaches first, which would produce an ordinary-looking result answering the wrong
        // question. Checked after dropIncompleteFactors so a factor that is about to be dropped cannot object.
        if ( config.getSubsetFactor() == null ) {
            for ( ExperimentalFactor factor : factors ) {
                List<FactorValue> marked = BaselineSelection.getExplicitBaselines( factor, samplesUsed );
                if ( marked.size() > 1 ) {
                    throw new MultipleBaselinesRequireSubsetException( String.format(
                            "%s has %d factor values marked as baseline (%s); a factor with more than one baseline has"
                                    + " no single reference level and must be analyzed with a subset factor.",
                            factor, marked.size(),
                            marked.stream().map( String::valueOf ).collect( Collectors.joining( ", " ) ) ), config );
                }
            }
        }

        /*
         * Do the analysis, by subsets if requested
         */
        if ( config.getSubsetFactor() != null ) {
            return doSubSetAnalysis( expressionExperiment, samplesUsed, factors, config.getSubsetFactor(), dmatrix, config );
        } else {
            /*
             * Analyze the whole thing as one
             */
            // Derived here rather than above the branch: only this leg models the whole experiment. The subset
            // leg re-derives per arm, so computing it beforehand was a pass over every sample and factor whose
            // result that leg discards.
            Map<ExperimentalFactor, FactorValue> baselineConditions = BaselineSelection.getBaselineConditions( samplesUsed, factors );
            return Collections.singleton( doAnalysis( expressionExperiment, dmatrix, samplesUsed, factors, baselineConditions, null, config ) );
        }
    }

    @Override
    public Collection<DifferentialExpressionAnalysis> run( ExpressionExperiment ee, Map<FactorValue, ExpressionExperimentSubSet> subsets, ExpressionDataDoubleMatrix dmatrix, DifferentialExpressionAnalysisConfig config ) throws AnalysisException {
        Assert.notNull( config.getSubsetFactor(), "Subset factor must be provided" );
        Assert.isTrue( !subsets.isEmpty(), "No subsets provided" );
        Assert.isTrue( config.getSubsetFactor().getFactorValues().containsAll( subsets.keySet() ), "Subsets must use factor values from " + config.getSubsetFactor() + "." );
        Assert.isTrue( subsets.values().stream().allMatch( ss -> ss.getSourceExperiment().equals( ee ) ), "Subsets must use " + ee + " as source experiment." );
        List<ExperimentalFactor> factors = config.getFactorsToInclude().stream()
                .sorted( FACTOR_COMPARATOR )
                .collect( Collectors.toList() );
        List<BioMaterial> samplesUsed = orderByExperimentalDesign( dmatrix, factors, null );
        Map<FactorValue, ExpressionDataDoubleMatrix> dmatrixBySubSet = makeSubSetMatrices( dmatrix, samplesUsed, factors, config.getSubsetFactor() );
        // Same ordering as the entry point above: prune first, then describe what is left.
        dropIncompleteFactors( samplesUsed, factors );
        return doSubSetAnalysis( subsets, dmatrixBySubSet, factors, config );
    }

    /**
     * Perform an analysis by subset.
     */
    private Collection<DifferentialExpressionAnalysis> doSubSetAnalysis( ExpressionExperiment expressionExperiment, List<BioMaterial> samplesUsed, List<ExperimentalFactor> factors, ExperimentalFactor subsetFactor, ExpressionDataDoubleMatrix dmatrix, DifferentialExpressionAnalysisConfig config ) throws AnalysisException {
        Assert.isTrue( !factors.contains( subsetFactor ),
                "Subset factor cannot also be included in the analysis [ Factor was: " + subsetFactor + "]" );

        Map<FactorValue, ExpressionDataDoubleMatrix> dmatrixBySubset = makeSubSetMatrices( dmatrix, samplesUsed, factors, subsetFactor );

        /*
         * Now analyze each subset
         */
        Map<FactorValue, ExpressionExperimentSubSet> subsets = new HashMap<>();
        for ( Map.Entry<FactorValue, ExpressionDataDoubleMatrix> dbsEntry : dmatrixBySubset.entrySet() ) {
            FactorValue subsetFactorValue = dbsEntry.getKey();
            /*
             * Checking for DE_Exclude characteristics, which should not be included in the analysis.
             * As requested in issue #4458 (bugzilla)
             */
            if ( FactorValueUtils.isDeExcluded( subsetFactorValue ) ) {
                LinearModelAnalyzer.log.warn( LinearModelAnalyzer.EXCLUDE_WARNING );
                continue;
            }

            LinearModelAnalyzer.log.info( "Analyzing subset: " + subsetFactorValue );

            List<BioMaterial> bioMaterials = orderByExperimentalDesign( dbsEntry.getValue(), factors, null );

            /*
             * make a EESubSet
             */
            String subsetName = FactorValueUtils.getSummaryString( subsetFactorValue );
            ExpressionExperimentSubSet eeSubSet = ExpressionExperimentSubSet.Factory.newInstance( subsetName, expressionExperiment );
            Collection<BioAssay> bioAssays = new HashSet<>();
            for ( BioMaterial bm : bioMaterials ) {
                bioAssays.addAll( bm.getBioAssaysUsedIn() );
            }
            eeSubSet.getBioAssays().addAll( bioAssays );

            subsets.put( subsetFactorValue, eeSubSet );
        }

        LinearModelAnalyzer.log.info( "Total number of subsets: " + subsets.size() );

        return doSubSetAnalysis( subsets, dmatrixBySubset, factors, config );
    }

    /**
     * Takes no whole-experiment baselines: each arm re-derives its own below, over that subset's samples and
     * its own surviving factors. A whole-experiment map would name a baseline arm the subset need not contain.
     */
    private Collection<DifferentialExpressionAnalysis> doSubSetAnalysis( Map<FactorValue, ExpressionExperimentSubSet> subsets, Map<FactorValue, ExpressionDataDoubleMatrix> dmatrix, List<ExperimentalFactor> factors, DifferentialExpressionAnalysisConfig config ) throws AnalysisException {
        /*
         * Now analyze each subset
         */
        Collection<DifferentialExpressionAnalysis> results = new HashSet<>();
        Collection<AnalysisException> subsetExceptions = new HashSet<>();
        List<String> failureReasons = new ArrayList<>();
        int skippedSubsets = 0;
        for ( Map.Entry<FactorValue, ExpressionExperimentSubSet> sEntry : subsets.entrySet() ) {
            FactorValue subsetFactorValue = sEntry.getKey();
            ExpressionExperimentSubSet subSet = sEntry.getValue();
            if ( FactorValueUtils.isDeExcluded( subsetFactorValue ) ) {
                LinearModelAnalyzer.log.warn( LinearModelAnalyzer.EXCLUDE_WARNING );
                skippedSubsets++;
                continue;
            }

            // makeSubSetMatrices produces no matrix for a factor value no analyzed sample carries. The subsets
            // handed to this method can come from the database instead (the run(ee, subsets, ...) overload reuses
            // stored subsets), and those still list an arm whose samples were all filtered out, so the two maps
            // need not agree. Without this, such an arm reaches orderByExperimentalDesign as a null matrix.
            ExpressionDataDoubleMatrix subsetMatrix = dmatrix.get( subsetFactorValue );
            if ( subsetMatrix == null ) {
                LinearModelAnalyzer.log.warn( "No analyzed samples left in " + subSet + " (" + subsetFactorValue
                        + "); skipping it." );
                skippedSubsets++;
                continue;
            }

            LinearModelAnalyzer.log.info( "Analyzing subset: " + subsetFactorValue );

            List<BioMaterial> bioMaterials = orderByExperimentalDesign( subsetMatrix, factors, null );

            List<ExperimentalFactor> subsetFactors = this
                    .fixFactorsForSubset( bioMaterials, subsetMatrix, factors );

            if ( subsetFactors.isEmpty() ) {
                LinearModelAnalyzer.log
                        .warn( "Experimental design is not valid for subset: " + subsetFactorValue + "; skipping" );
                skippedSubsets++;
                continue;
            }

            // subsetFactors, not factors: fixConfigForSubset narrows the config to the list it is handed, so
            // handing it the full list narrows nothing and leaves factorsToInclude and interactionsToInclude
            // naming factors fixFactorsForSubset just dropped -- a config that disagrees with the model built
            // beside it from subsetFactors.
            DifferentialExpressionAnalysisConfig subsetConfig = this
                    .fixConfigForSubset( subsetFactors, subsetFactorValue, config );

            // 🛑 Re-derive the baselines over THIS SUBSET's samples. Restricting the keys of the
            // whole-experiment map is not enough: it fixes which factors are named, and leaves each surviving
            // factor holding the baseline chosen across the whole experiment. That value need not occur among
            // the subset's samples, and makeDesignMatrix then fails the subset with
            // "<fv> is not a level of the factor <fact>".
            //
            // frinkbro hit it on GSE33860 (eid 5905) subsetting by cell_type, and it held 16 subset jobs.
            // Paul, 2026-09-10: "if you subset on organism part, that's a constant and isn't a factor within
            // each subset. why is a baseline being sought?" -- sought for a MODEL factor whose baseline arm is
            // absent from some subsets -- and "the baselines may have to be 'reassigned' within each subset."
            //
            // analyzeSubset, the single-subset path, has always done exactly this. Deriving from
            // (bioMaterials, subsetFactors) makes the two agree instead of leaving one guarded and its twin
            // bare, and it subsumes the key problem: a map derived from subsetFactors cannot name a factor the
            // model dropped.
            Map<ExperimentalFactor, FactorValue> subsetBaselines =
                    BaselineSelection.getBaselineConditions( bioMaterials, subsetFactors );

            /*
             * Run analysis on the subset.
             */
            try {
                results.add( doAnalysis( subSet, subsetMatrix, bioMaterials,
                        subsetFactors, subsetBaselines, subsetFactorValue, subsetConfig ) );
            } catch ( AnalysisException e ) {
                if ( config.isIgnoreFailingSubsets() ) {
                    String reason = describeFailure( e );
                    log.warn( "Failed to analyze subset " + subsetFactorValue + ": " + reason );
                    log.debug( "Failure of subset " + subsetFactorValue + ".", e );
                    failureReasons.add( FactorValueUtils.getSummaryString( subsetFactorValue ) + ": " + reason );
                    subsetExceptions.add( e );
                } else {
                    throw e;
                }
            }
        }

        if ( results.isEmpty() ) {
            // Producing no analysis at all is a failure of the experiment, whether the subsets threw or were
            // skipped. A subset leaves this loop without an exception when it is DE_Exclude, when nothing is left
            // to analyze in it, or when fixFactorsForSubset finds nothing it can model -- and the old condition
            // (empty AND at least one exception) let every-subset-skipped return an empty collection. GSE74400
            // (eid 12822) did: both its subsets were skipped as "design is not valid", the CLI printed
            // "Performed 0 differential expression analyses." through addSuccessObject and exited 0, and a batch
            // runner testing the exit status treated it as done.
            //
            // This is a different question from -ignoreFailingSubsets, which is about carrying on when SOME
            // subsets succeeded. redoAnalyses already raises AllAnalysesFailedException on an empty result with
            // no exceptions collected; the subset level now agrees with it.
            throw new AllSubSetAnalysesFailedException( String.format(
                    "No differential expression analysis was produced for any subset of %s: %d failed, %d skipped.",
                    config.getSubsetFactor(), subsetExceptions.size(), skippedSubsets )
                    + formatFailures( failureReasons ), subsetExceptions, config );
        }

        if ( !failureReasons.isEmpty() ) {
            log.warn( String.format( "%d subsets of %s could not be analyzed:", failureReasons.size(),
                    config.getSubsetFactor() ) + formatFailures( failureReasons ) );
        }

        return results;
    }

    /**
     * Check if a factor value should be excluded from the analysis.
     */


    @Override
    @Nullable
    public DifferentialExpressionAnalysis run( ExpressionExperimentSubSet subset, ExpressionDataDoubleMatrix dmatrix, DifferentialExpressionAnalysisConfig config ) throws AnalysisException {
        Assert.notNull( config.getSubsetFactor(), "A subset factor must be set to analyze a subset." );

        /*
         * Start by setting it up like the full experiment.
         */

        ExperimentalFactor ef = config.getSubsetFactor();

        // The matrix reaching this method has already had DE_Exclude and outlier samples dropped
        // (AnalysisSelectionAndExecutionService, via DiffExAnalyzerUtils.dropSamplesNotAnalyzed), but the subset
        // still lists their assays -- flagging a sample as an outlier does not rewrite the subsets it belongs to.
        // Without the same predicate here the slice below asks for a column the matrix no longer has. On GSE46209
        // that was 21 assays against a 19-column matrix, two user-flagged outliers apart.
        List<BioMaterial> samplesInSubset = subset.getBioAssays().stream()
                .map( BioAssay::getSampleUsed )
                .filter( DiffExAnalyzerUtils::isAnalyzed )
                .sorted( SAMPLE_COMPARATOR )
                .collect( Collectors.toList() );
        if ( samplesInSubset.isEmpty() ) {
            throw new IllegalStateException( "Every sample of " + subset
                    + " is either marked DE_Exclude or an outlier, nothing left to analyze." );
        }

        FactorValue subsetFactorValue = config.getSubsetFactorValue();
        if ( subsetFactorValue == null ) {
            log.info( "No factor value set in the configuration, will determine it from the samples..." );
            subsetFactorValue = determineSubsetFactorValue( ef, subset );
            log.info( "The subset factor value appears to be " + subsetFactorValue + "." );
        }

        samplesInSubset = orderByExperimentalDesign( samplesInSubset, config.getFactorsToInclude(), null );

        // slice.
        ExpressionDataDoubleMatrix subsetMatrix = dmatrix.sliceColumns( samplesInSubset, createBADMap( samplesInSubset ) );

        // The sorted full-experiment list is consumed here instead of being held in a variable: every check
        // below has to be made against the factors this subset can model, and keeping a named copy of the
        // unfiltered list is what let dropIncompleteFactors prune a list the model never read.
        List<ExperimentalFactor> subsetFactors = fixFactorsForSubset( samplesInSubset, subsetMatrix,
                config.getFactorsToInclude().stream()
                        .sorted( FACTOR_COMPARATOR )
                        .collect( Collectors.toList() ) );

        if ( subsetFactors.isEmpty() ) {
            LinearModelAnalyzer.log
                    .warn( "Experimental design is not valid for subset: " + subsetFactorValue + "; skipping" );
            return null;
        }

        dropIncompleteFactors( samplesInSubset, subsetFactors );

        if ( subsetFactors.isEmpty() ) {
            throw new NoFactorLeftForAnalysisException( "All factors were removed due to incomplete values", config );
        }

        // Baselines come last, off the pruned list. subsetFactors is what the design matrix is built from, and
        // makeDesignMatrix calls setBaseline for every entry of this map -- so a map holding a factor the model
        // dropped fails the subset with "No factor known by name fact.2, choices are: fact.1". Deriving it after
        // both drops is what makes that impossible rather than merely unlikely. getBaselineConditions also throws
        // for a factor none of the samples carries: asking it for a baseline on a factor that was just excluded
        // from the model killed GSE198008.1, where `treatment` applies to Experiments 3 and 4 and to neither of
        // the other two subsets.
        Map<ExperimentalFactor, FactorValue> baselineConditions = BaselineSelection.getBaselineConditions( samplesInSubset, subsetFactors );

        return doAnalysis( subset, subsetMatrix, samplesInSubset, subsetFactors,
                baselineConditions, subsetFactorValue, fixConfigForSubset( subsetFactors, subsetFactorValue, config ) );
    }

    /**
     * Determine which factor value is used by a given subset.
     */
    private FactorValue determineSubsetFactorValue( ExperimentalFactor subsetFactor, ExpressionExperimentSubSet subset ) {
        FactorValue subsetFactorValue = null;
        for ( BioAssay ba : subset.getBioAssays() ) {
            BioMaterial bm = ba.getSampleUsed();
            Set<FactorValue> fvs = bm.getAllFactorValues();
            boolean found = false;
            for ( FactorValue fv : fvs ) {
                if ( fv.getExperimentalFactor().equals( subsetFactor ) ) {
                    if ( subsetFactorValue == null ) {
                        subsetFactorValue = fv;
                    }
                    if ( subsetFactorValue.equals( fv ) ) {
                        found = true;
                    } else {
                        throw new IllegalStateException( String.format( "%s has more than one factor value for %s.", bm, subsetFactor ) );
                    }
                }
            }
            if ( !found ) {
                throw new IllegalStateException( String.format( "%s does not have a factor value for %s.", bm, subsetFactor ) );
            }
        }
        if ( subsetFactorValue == null ) {
            throw new IllegalStateException( String.format( "Failed to determine subset factor value for %s: none of the sample have a factor value for %s.", subset, subsetFactor ) );
        }
        return subsetFactorValue;
    }

    private DoubleMatrix1D getLibrarySizes( DifferentialExpressionAnalysisConfig config,
            ExpressionDataDoubleMatrix dmatrix ) {

        DoubleMatrix1D librarySize = new DenseDoubleMatrix1D( dmatrix.columns() );
        if ( config.isUseWeights() ) {
            for ( int i = 0; i < dmatrix.columns(); i++ ) {
                BioAssay ba = dmatrix.getBioAssayForColumn( i );

                Long sequenceReadCount = ba.getSequenceReadCount();
                if ( !ba.getIsOutlier() && ( sequenceReadCount == null || sequenceReadCount == 0 ) ) {
                    // double check.
                    double[] col = dmatrix.getColumnAsDoubles( i );
                    double maxExpression = DescriptiveWithMissing.max( new DoubleArrayList( col ) );
                    if ( maxExpression <= 0 ) {
                        throw new IllegalStateException(
                                "Sample has a null or zero read-count, isn't marked as an outlier, and max expression level is " + maxExpression
                                        + ": " + ba );
                    }
                }

                if ( sequenceReadCount == null ) sequenceReadCount = 0L;

                librarySize.set( i, sequenceReadCount );
            }
        }
        return librarySize;
    }

    /**
     * @return boolean true if we need the intercept.
     */
    private boolean checkIfNeedToTreatAsIntercept( ExperimentalFactor experimentalFactor,
            QuantitationType quantitationType ) {
        if ( experimentalFactor.getFactorValues().size() == 1 ) {
            if ( quantitationType.getIsRatio() ) {
                return true;
            }
            throw new IllegalArgumentException(
                    "Cannot deal with constant factors unless the data are ratiometric non-reference design" );
        }
        return false;
    }

    /**
     * Create files that can be used in R to check the results.
     */
    private void outputForDebugging( ExpressionDataDoubleMatrix dmatrix,
            ObjectMatrix<String, String, Object> designMatrix ) {
        MatrixWriter mw = new MatrixWriter( entityUrlBuilder, buildInfo );
        try ( FileWriter writer = new FileWriter( File.createTempFile( "data.", ".txt" ), StandardCharsets.UTF_8 );
                FileWriter out = new FileWriter( File.createTempFile( "design.", ".txt" ), StandardCharsets.UTF_8 ) ) {

            mw.write( dmatrix, ProcessedExpressionDataVector.class, writer );

            ubic.gemma.core.util.matrix.MatrixWriter<String, String> dem = new ubic.gemma.core.util.matrix.MatrixWriter<>(
                    out );
            dem.writeMatrix( designMatrix, true );

        } catch ( IOException e ) {
            log.error( "An I/O error occurred when producing debugging output.", e );
        }
    }

    /**
     * Populate the interactionFactorLists and label2Factors
     *
     * @param interactionFactorLists gets populated
     */
    private void buildModelFormula( final DifferentialExpressionAnalysisConfig config,
            final Map<String, Collection<ExperimentalFactor>> label2Factors,
            final List<String[]> interactionFactorLists ) {

        /*
         * Add interaction terms
         */
        boolean hasInteractionTerms = config.getInteractionsToInclude() != null && !config.getInteractionsToInclude().isEmpty();

        if ( hasInteractionTerms ) {
            for ( Collection<ExperimentalFactor> interactionTerms : config.getInteractionsToInclude() ) {

                List<String> interactionFactorNames = new ArrayList<>();
                for ( ExperimentalFactor factor : interactionTerms ) {
                    interactionFactorNames.add( DiffExAnalyzerUtils.nameForR( factor ) );
                }
                // The design matrix names the interaction's columns from its factors in sorted order. A term label
                // in any other order matches none of them, and the interaction then has a p-value and no contrasts.
                // The order here came from a HashSet, so a redo could land on either.
                Collections.sort( interactionFactorNames );

                interactionFactorLists.add( interactionFactorNames.toArray( new String[] {} ) );

                // In the ANOVA table.
                String factTableLabel = StringUtils.join( interactionFactorNames, ":" );
                label2Factors.put( factTableLabel, new HashSet<>() );
                label2Factors.get( factTableLabel ).addAll( interactionTerms );
            }
        }
    }

    private int countNumberOfGenesNotSeenAlready( @Nullable Collection<Gene> genesForProbe, Collection<Gene> seenGenes ) {
        int numGenes = 0;
        if ( genesForProbe != null ) {
            for ( Gene g : genesForProbe ) {
                if ( seenGenes.contains( g ) ) {
                    continue;
                }
                numGenes++;
            }
            seenGenes.addAll( genesForProbe );
        }

        return numGenes;
    }

    /**
     * @param bioAssaySet        source data, could be a SubSet
     * @param expressionData     data (for the subset, if it's a subset)
     * @param samplesUsed        samples analyzed
     * @param factors            factors included in the model
     * @param baselineConditions for each categorical factor used in the model, the baseline condition
     * @param subsetFactorValue  null unless analyzing a subset (only used for book-keeping)
     */
    @NonNull
    private DifferentialExpressionAnalysis doAnalysis( BioAssaySet bioAssaySet,
            ExpressionDataDoubleMatrix expressionData, List<BioMaterial> samplesUsed,
            List<ExperimentalFactor> factors,
            Map<ExperimentalFactor, FactorValue> baselineConditions,
            @Nullable FactorValue subsetFactorValue,
            DifferentialExpressionAnalysisConfig config ) throws AnalysisException {

        if ( factors.isEmpty() ) {
            throw new IllegalArgumentException( "Must provide at least one factor" );
        }

        if ( samplesUsed.size() <= factors.size() ) {
            throw new IllegalArgumentException( "Must have more samples than factors" );
        }

        QuantitationType quantitationType = expressionData.getQuantitationType();

        if ( config.isUseWeights() ) {
            if ( quantitationType.getScale().equals( ScaleType.COUNT ) ) {
                // just making sure something funny isn't going on.
                throw new IllegalStateException( "We're expecting log-scaled data e.g. log2cpm when using voom, something is broken." );
            }
        }


        ExperimentalFactor interceptFactor = this.determineInterceptFactor( factors, quantitationType );

        /*
         * A blocking factor keeps its columns in the design (that is what makes the other factors' contrasts
         * within-subject comparisons) but is never reported: its subject-to-subject differences are nuisance.
         * Leaving it out of label2Factors is the whole suppression -- everything downstream (result sets,
         * contrasts, ANOVA rows) is driven off that map.
         *
         * With estimateBlockingCorrelation the blocking factor is not a design column at all: it lives in the
         * inter-block correlation (mixed model), so it is also dropped from the design.
         */
        Set<ExperimentalFactor> blockingFactors = new LinkedHashSet<>();
        for ( ExperimentalFactor bf : config.getBlockingFactors() ) {
            if ( !factors.contains( bf ) ) {
                if ( config.isEstimateBlockingCorrelation() ) {
                    throw new IllegalArgumentException(
                            "Blocking factor " + bf
                                    + " is missing an assigned value for at least one sample; a mixed model needs every sample in a block. "
                                    + "Either complete the design, drop the affected samples, or use the fixed-effect blocking fit instead." );
                }
                LinearModelAnalyzer.log.warn( bf + " is set as a blocking factor but is not in factorsToInclude; ignoring." );
                continue;
            }
            if ( config.isEstimateBlockingCorrelation() && bf.getType().equals( FactorType.CONTINUOUS ) ) {
                throw new IllegalArgumentException( "A continuous factor cannot be a blocking factor: " + bf );
            }
            blockingFactors.add( bf );
        }
        boolean mixedModel = config.isEstimateBlockingCorrelation();
        if ( mixedModel && blockingFactors.isEmpty() ) {
            throw new IllegalArgumentException(
                    "estimateBlockingCorrelation requires at least one blocking factor (setBlockingFactors)." );
        }
        if ( mixedModel && config.isUseWeights() ) {
            throw new UnsupportedOperationException(
                    "A mixed model (estimated blocking correlation) is not supported with voom weights yet: the "
                            + "per-observation gls.series branch is not ported. Run without weights, or use the "
                            + "fixed-effect blocking fit (estimateBlockingCorrelation = false)." );
        }

        if ( mixedModel && blockingFactors.size() > 1 ) {
            throw new UnsupportedOperationException(
                    "Only one blocking factor is supported per mixed model (got " + blockingFactors + "); "
                            + "a crossed random effects model is a different, larger animal." );
        }

        List<ExperimentalFactor> designFactors = new ArrayList<>( factors );
        if ( mixedModel ) {
            designFactors.removeIf( blockingFactors::contains );
        }
        if ( factors.stream().allMatch( blockingFactors::contains ) ) {
            throw new IllegalArgumentException(
                    "Nothing left to model: the blocking factor(s) " + blockingFactors
                            + " cannot be the only factors" + ( mixedModel ? " in a mixed model." : "." ) );
        }

        /*
         * Build our factor terms, with interactions handled specially
         */
        List<String[]> interactionFactorLists = new ArrayList<>();
        ObjectMatrix<String, String, Object> designMatrix = DiffExAnalyzerUtils
                .buildRDesignMatrix( designFactors, samplesUsed, baselineConditions, false );

        final Map<String, Collection<ExperimentalFactor>> label2Factors = this
                .getRNames( factors.stream().filter( f -> !blockingFactors.contains( f ) ).collect( Collectors.toList() ) );

        boolean oneSampleTTest = interceptFactor != null && factors.size() == 1;
        if ( !oneSampleTTest ) {
            this.buildModelFormula( config, label2Factors, interactionFactorLists );
        }

        /*
         * Interactions with a blocking factor are refused at the config level (see
         * DifferentialExpressionAnalysisConfig.addInteractionToInclude); belt and braces here, because a config
         * could also be assembled field-by-field.
         */
        for ( Set<ExperimentalFactor> interaction : config.getInteractionsToInclude() ) {
            if ( interaction.stream().anyMatch( blockingFactors::contains ) ) {
                throw new IllegalArgumentException(
                        "Blocking factor " + blockingFactors.stream().filter( interaction::contains )
                                .findFirst().orElse( null ) + " cannot also be in an interaction: subject-by-treatment "
                                + "terms need a mixed model, which is not supported. Model the treatment effect with "
                                + "the subject as a pure block." );
            }
        }

        DifferentialExpressionAnalysisFilter filter = new DifferentialExpressionAnalysisFilter( config );
        DifferentialExpressionAnalysisFilterResult filterResult = new DifferentialExpressionAnalysisFilterResult();
        String filterResultDescription;
        try {
            expressionData = filter.filter( QuantitationTypeConversionUtils.ensureLog2Scale( expressionData ), filterResult );
            filterResultDescription = filter.describeFilterResult( filterResult );
        } catch ( QuantitationTypeConversionException e ) {
            throw new InvalidQuantitationTypeConversionException( e, config );
        } catch ( FilteringException e ) {
            throw new FilteringRelatedAnalysisException( config, filterResult, e );
        }

        if ( interceptFactor == null ) {
            checkAFactorStillVaries( samplesUsed, filterResult.getFinalSamples(), factors, config );
        }

        DoubleMatrix<CompositeSequence, BioMaterial> bareFilteredDataMatrix = expressionData.getMatrix();

        DoubleMatrix1D librarySizes = getLibrarySizes( config, expressionData );

        if ( LinearModelAnalyzer.log.isDebugEnabled() )
            this.outputForDebugging( expressionData, designMatrix );

        /*
         * PREPARATION FOR 'NATIVE' FITTING
         */
        DoubleMatrix<String, String> finalDataMatrix = makeDataMatrix( designMatrix, bareFilteredDataMatrix );
        // a blocking factor fitted as a random intercept has no design columns, so no baseline to set on it
        Map<ExperimentalFactor, FactorValue> designBaselines = new LinkedHashMap<>( baselineConditions );
        designBaselines.keySet().retainAll( designFactors );
        DesignMatrix properDesignMatrix = makeDesignMatrix( designMatrix, interactionFactorLists, designBaselines, config );

        /*
         * Block assignment for a mixed model: the blocking factor's FactorValue per sample, in data-column
         * order. A sample carrying more than one value is ambiguous and refused; the earlier completeness
         * check (dropIncompleteFactors) already guarantees at least one.
         */
        String[] blockIds = null;
        if ( mixedModel ) {
            ExperimentalFactor bf = blockingFactors.iterator().next();
            blockIds = new String[samplesUsed.size()];
            for ( int i = 0; i < samplesUsed.size(); i++ ) {
                List<FactorValue> fvs = samplesUsed.get( i ).getAllFactorValues().stream()
                        .filter( fv -> fv.getExperimentalFactor().equals( bf ) )
                        .collect( Collectors.toList() );
                if ( fvs.isEmpty() ) {
                    throw new IllegalArgumentException(
                            samplesUsed.get( i ) + " has no value for blocking factor " + bf
                                    + "; a mixed model needs every sample in a block." );
                }
                if ( fvs.size() > 1 ) {
                    throw new IllegalArgumentException(
                            samplesUsed.get( i ) + " carries more than one value for blocking factor " + bf
                                    + "; the block assignment is ambiguous." );
                }
                blockIds[i] = DiffExAnalyzerUtils.nameForR( fvs.get( 0 ), false );
            }
        }

        /*
         * Run the analysis
         */
        final Map<String, LinearModelSummary> rawResults;
        try {
            rawResults = runAnalysisInBackground( finalDataMatrix, properDesignMatrix, librarySizes, config, blockIds );
        } catch ( AnalysisException e ) {
            e.setDataSummary( String.format( "samples with data %d of %d, design elements %d of %d after filtering",
                    filterResult.getFinalSamples().size(), filterResult.getStartingSamples().size(),
                    filterResult.getFinalDesignElements(), filterResult.getStartingDesignElements() ) );
            throw e;
        }

        assert rawResults.size() == bareFilteredDataMatrix.rows() : "expected " + bareFilteredDataMatrix.rows() + " results, got " + rawResults.size();

        if ( rawResults.isEmpty() ) {
            throw new IllegalStateException( "Got no results from the analysis" );
        }

        /*
         * Initialize data structures we need to hold results.
         */

        // this used to be a Set, but a List is much faster.
        Map<String, List<DifferentialExpressionAnalysisResult>> resultLists = HashMap.newHashMap( properDesignMatrix.getTerms().size() );
        Map<String, List<Double>> pvaluesForQvalue = HashMap.newHashMap( properDesignMatrix.getTerms().size() );

        // We use the design matrix to ensure that we only consider terms that actually ended up in the model. 
        for ( String factorName : properDesignMatrix.getTerms() ) {
            if ( !label2Factors.containsKey( factorName ) ) continue; // so we skip the intercept
            log.info( "Setting up results for " + factorName );
            resultLists.put( factorName, new ArrayList<>() );
            pvaluesForQvalue.put( factorName, new ArrayList<>() );
        }

        if ( pvaluesForQvalue.isEmpty() ) {
            throw new IllegalStateException( "No results were obtained for the current stage of analysis." );
        }

        /*
         * Create result objects for each model fit. Keeping things in order is important.
         */
        int warned = 0;
        int processed = 0;
        //  int notUsable = 0;
        for ( CompositeSequence el : bareFilteredDataMatrix.getRowNames() ) {
            LinearModelSummary lm = rawResults.get( DiffExAnalyzerUtils.nameForR( el ) );

            if ( LinearModelAnalyzer.log.isDebugEnabled() )
                LinearModelAnalyzer.log.debug( el.getName() + "\n" + lm );

            if ( lm == null ) {
                warnForElement( el, "No result, skipping.", warned++ );
                continue;
            }

            for ( Map.Entry<String, Collection<ExperimentalFactor>> l2fEntry : label2Factors.entrySet() ) {
                String factorName = l2fEntry.getKey();

                if ( !pvaluesForQvalue.containsKey( factorName ) ) {
                    // was dropped.
                    continue;
                }

                double overallPValue;
                DifferentialExpressionAnalysisResult probeAnalysisResult = DifferentialExpressionAnalysisResult.Factory
                        .newInstance();
                probeAnalysisResult.setProbe( el );

                if ( lm.getCoefficients() == null ) {
                    warnForElement( el, "Coefficients for " + factorName + " were null, skipping.", warned++ );
                    continue;
                }

                Collection<ExperimentalFactor> factorsForName = l2fEntry.getValue();

                if ( factorsForName.isEmpty() ) {
                    throw new IllegalStateException( "Expected at least one factor for " + el + " and " + factorName + "." );
                }

                if ( factorsForName.size() == 1 ) {
                    /*
                     * Main effect
                     */
                    ExperimentalFactor experimentalFactor = factorsForName.iterator().next();

                    if ( experimentalFactor.equals( interceptFactor ) ) {
                        overallPValue = lm.getInterceptPValue();
                    } else if ( lm.getAnova() != null ) {
                        overallPValue = lm.getAnova().getMainEffectPValue( factorName );
                    } else {
                        overallPValue = Double.NaN;
                    }

                    /*
                     * Add contrasts unless overall pvalue is NaN
                     */
                    if ( Double.isNaN( overallPValue ) ) {
                        warnForElement( el, "ANOVA could not be done for " + experimentalFactor + ", the overall P-value is NaN.", warned++ );
                        continue;
                    }

                    Map<String, Double> mainEffectContrastTStats = lm.getContrastTStats( factorName );
                    Map<String, Double> mainEffectContrastPvalues = lm.getContrastPValues( factorName );
                    Map<String, Double> mainEffectContrastCoeffs = lm.getContrastCoefficients( factorName );

                    for ( Map.Entry<String, Double> contrastEntry : mainEffectContrastPvalues.entrySet() ) {
                        String term = contrastEntry.getKey();
                        Double contrastPvalue = contrastEntry.getValue();

                        this.makeContrast( probeAnalysisResult, factorsForName, term, factorName, contrastPvalue,
                                mainEffectContrastTStats, mainEffectContrastCoeffs );

                    }
                } else if ( factorsForName.size() == 2 ) {
                    /*
                     * Interactions FIXME: only enter this if the interaction term was retained in the model.
                     */
                    assert factorName.contains( ":" );
                    String[] factorNames = StringUtils.split( factorName, ":" );
                    assert factorNames.length == factorsForName.size();
                    if ( lm.getAnova() != null ) {
                        overallPValue = lm.getAnova().getInteractionEffectPValue( factorNames );
                    } else {
                        overallPValue = Double.NaN;
                    }

                    if ( Double.isNaN( overallPValue ) ) {
                        warnForElement( el, "Overall P-value for " + factorName + " was NaN, skipping.", warned++ );
                        continue;
                    }

                    Map<String, Double> interactionContrastTStats = lm.getContrastTStats( factorName );
                    Map<String, Double> interactionContrastCoeffs = lm.getContrastCoefficients( factorName );
                    Map<String, Double> interactionContrastPValues = lm.getContrastPValues( factorName );

                    for ( Map.Entry<String, Double> contrastEntry : interactionContrastPValues.entrySet() ) {
                        String term = contrastEntry.getKey();
                        Double contrastPvalue = contrastEntry.getValue();

                        this.makeContrast( probeAnalysisResult, factorsForName, term, factorName, contrastPvalue,
                                interactionContrastTStats, interactionContrastCoeffs );

                    }
                } else {
                    throw new UnsupportedOperationException( "Handling more than two-way interactions is not implemented." );
                }

                probeAnalysisResult.setPvalue( this.nan2Null( overallPValue ) );
                pvaluesForQvalue.get( factorName ).add( overallPValue );
                resultLists.get( factorName ).add( probeAnalysisResult );
            } // over terms

            if ( ++processed % 1000 == 0 ) {
                LinearModelAnalyzer.log.info( "Processed results for " + processed + " elements..." );
            }
        } // over probes

        this.fillRanksAndQvalues( resultLists, pvaluesForQvalue );

        DifferentialExpressionAnalysis expressionAnalysis = this
                .makeAnalysisEntity( bioAssaySet, expressionData.getQuantitationType(), config, label2Factors,
                        baselineConditions, interceptFactor, interactionFactorLists, oneSampleTTest, resultLists,
                        subsetFactorValue, filterResultDescription );

        LinearModelAnalyzer.log.info( "Analysis processing phase done ..." );

        return expressionAnalysis;
    }

    private void warnForElement( CompositeSequence el, String s, int warned ) {
        if ( warned < 5 ) {
            log.warn( el.getName() + ": " + s );
        } else if ( warned == 5 ) {
            log.warn( el.getName() + ": " + s + "\nFurther warnings will be suppressed, enable debug logging for " + LinearModelAnalyzer.class.getName() + " for details." );
        } else {
            log.debug( el.getName() + ": " + s );
        }
    }

    private void dropIncompleteFactors( List<BioMaterial> samplesUsed, List<ExperimentalFactor> factors ) {
        factors.removeIf( f -> {
            if ( isComplete( f, samplesUsed ) ) {
                return false; // keep
            }
            String samplesWithMissingValues = getSampleToFactorValuesMap( f, samplesUsed )
                    .entrySet().stream().filter( e -> e.getValue().isEmpty() )
                    .map( Map.Entry::getKey )
                    .map( BioMaterial::getName )
                    .sorted()
                    .collect( Collectors.joining( ", " ) );
            LinearModelAnalyzer.log.warn( "Dropping " + f + " due to missing values for samples: " + samplesWithMissingValues + "." );
            return true;
        } );
    }

    /**
     * Check if a factor has missing values (samples that lack an assigned value)
     *
     * @param samplesUsed the samples used
     * @param factor      the factor
     * @return false if there are any missing values.
     */
    private boolean isComplete( ExperimentalFactor factor, List<BioMaterial> samplesUsed ) {
        Assert.isTrue( samplesUsed.size() > 1, "At least one sample must be supplied." );
        for ( BioMaterial samp : samplesUsed ) {
            if ( samp.getAllFactorValues().stream()
                    .noneMatch( fv -> fv.getExperimentalFactor().equals( factor ) ) ) {
                return false;
            }
        }
        return true;
    }

    /**
     * Create a sample to factor value mapping.
     * <p>
     * Under normal circumstances, there should be only one factor value per sample.
     */
    private Map<BioMaterial, Set<FactorValue>> getSampleToFactorValuesMap( ExperimentalFactor factor, Collection<BioMaterial> samplesUsed ) {
        return samplesUsed.stream()
                .collect( Collectors.toMap( bm -> bm, bm -> bm.getAllFactorValues().stream()
                        .filter( fv -> fv.getExperimentalFactor().equals( factor ) )
                        .collect( Collectors.toSet() ) ) );
    }

    /**
     * Remove all configurations that have to do with factors that aren't in the selected factors.
     *
     * @param factors the factors that will be included
     * @return an updated config; the baselines are cleared; subset is cleared; interactions are only kept if
     * they only
     * involve the given factors.
     */
    private DifferentialExpressionAnalysisConfig fixConfigForSubset( List<ExperimentalFactor> factors,
            FactorValue subsetFactorValue, DifferentialExpressionAnalysisConfig config ) {
        DifferentialExpressionAnalysisConfig newConfig = new DifferentialExpressionAnalysisConfig( config );
        newConfig.setSubsetFactor( null );
        newConfig.setSubsetFactorValue( subsetFactorValue );
        // remove any factors not in the given subset
        Set<ExperimentalFactor> factorsSet = new HashSet<>( factors );
        newConfig.getFactorsToInclude().removeIf( f -> !factorsSet.contains( f ) );
        newConfig.getInteractionsToInclude().removeIf( fv -> !factorsSet.containsAll( fv ) );
        return newConfig;
    }

    /**
     * Remove factors which are no longer usable, based on the subset.
     */
    /**
     * @param samples the samples that will be modelled for this subset -- NOT the subset's own bioAssays. A factor
     *                whose second level is carried only by an excluded or outlier sample counts as variable over the
     *                raw subset and would survive into the model as a constant column.
     */
    private List<ExperimentalFactor> fixFactorsForSubset( List<BioMaterial> samples, ExpressionDataDoubleMatrix dmatrix,
            List<ExperimentalFactor> factors ) {

        List<ExperimentalFactor> result = new ArrayList<>();

        QuantitationType quantitationType = dmatrix.getQuantitationType();
        ExperimentalFactor interceptFactor = this.determineInterceptFactor( factors, quantitationType );

        /*
         * Remove any constant factors, unless they are that intercept.
         */
        for ( ExperimentalFactor f : factors ) {

            if ( f.getType().equals( FactorType.CONTINUOUS ) ) {
                result.add( f );
            } else if ( interceptFactor != null && interceptFactor.equals( f ) ) {
                result.add( f );
            } else {

                Collection<FactorValue> levels = new HashSet<>();
                DiffExAnalyzerUtils.populateFactorValues( samples, f, levels );

                if ( levels.size() > 1 ) {
                    result.add( f );
                } else {
                    LinearModelAnalyzer.log.info( "Dropping " + f + " from subset" );
                }

            }

        }

        return result;
    }

    /**
     * Needed to compute the number of genes tested/detected.
     */
    private Map<CompositeSequence, Collection<Gene>> getProbeToGeneMap(
            Map<String, List<DifferentialExpressionAnalysisResult>> resultLists ) {
        Map<CompositeSequence, Collection<Gene>> result = new HashMap<>();

        for ( Collection<DifferentialExpressionAnalysisResult> resultList : resultLists.values() ) {
            for ( DifferentialExpressionAnalysisResult d : resultList ) {
                CompositeSequence probe = d.getProbe();
                result.put( probe, new HashSet<>() );
            }
        }

        // testing environment, etc.
        if ( result.isEmpty() ) {
            return new HashMap<>();
        }

        return compositeSequenceService.getGenes( result.keySet(), true );

    }

    /**
     * Fill in the ranks and qvalues in the results.
     *
     * @param pvaluesForQvalue Map of factorName to results.
     */
    private void fillRanksAndQvalues(
            Map<String, List<DifferentialExpressionAnalysisResult>> resultLists,
            Map<String, List<Double>> pvaluesForQvalue ) {
        /*
         * qvalues and ranks, requires second pass over the result objects.
         */
        for ( Map.Entry<String, List<Double>> pEntry : pvaluesForQvalue.entrySet() ) {
            String fName = pEntry.getKey();
            Collection<Double> pvals = pEntry.getValue();

            if ( pvals.isEmpty() ) {
                LinearModelAnalyzer.log.warn( "No pvalues for " + fName + ", ignoring." );
                continue;
            }
            LinearModelAnalyzer.log.info( pvals.size() + " pvalues for " + fName );

            Double[] pvalArray = pvals.toArray( new Double[] {} );
            for ( Double aPvalArray : pvalArray ) {

                assert aPvalArray != null;
                assert !Double.isNaN( aPvalArray );

            }

            int numberOfResults = resultLists.get( fName ).size();

            double[] ranks = computeRanks( ArrayUtils.toPrimitive( pvalArray ) );
            if ( pvalArray.length != numberOfResults ) {
                throw new AssertionError( "The number of P-values does not match the nmber of results for " + fName + "." );
            }

            if ( ranks.length != numberOfResults ) {
                throw new IllegalStateException( "The number of ranks does not match the number of results for " + fName + "." );
            }

            double[] qvalues = benjaminiHochberg( pvalArray );
            if ( qvalues != null && qvalues.length != numberOfResults ) {
                throw new IllegalStateException( "The number of Q-values does not match the number of results for " + fName + "." );
            }

            int i = 0;
            for ( DifferentialExpressionAnalysisResult pr : resultLists.get( fName ) ) {
                pr.setCorrectedPvalue( this.nan2Null( qvalues != null ? qvalues[i] : null ) );
                pr.setRank( this.nan2Null( ranks[i] ) );
                i++;
            }
        }
    }

    private Map<String, Collection<ExperimentalFactor>> getRNames( List<ExperimentalFactor> factors ) {
        final Map<String, Collection<ExperimentalFactor>> label2Factors = new LinkedHashMap<>();
        for ( ExperimentalFactor experimentalFactor : factors ) {
            label2Factors.computeIfAbsent( DiffExAnalyzerUtils.nameForR( experimentalFactor ), k -> new HashSet<>() )
                    .add( experimentalFactor );
        }
        return label2Factors;
    }

    /**
     * @return Analysis (no-npersistent)
     */
    private DifferentialExpressionAnalysis makeAnalysisEntity( BioAssaySet bioAssaySet,
            QuantitationType quantitationType,
            DifferentialExpressionAnalysisConfig config,
            final Map<String, Collection<ExperimentalFactor>> label2Factors,
            Map<ExperimentalFactor, FactorValue> baselineConditions, @Nullable ExperimentalFactor interceptFactor,
            List<String[]> interactionFactorLists, boolean oneSampleTtest,
            Map<String, List<DifferentialExpressionAnalysisResult>> resultLists,
            @Nullable FactorValue subsetFactorValue, String filterResultDescription ) {

        DifferentialExpressionAnalysis expressionAnalysis = new DifferentialExpressionAnalysis();
        expressionAnalysis.setProtocol( DiffExAnalyzerUtils.createProtocolForConfig( config, baselineConditions ) );
        expressionAnalysis.setExperimentAnalyzed( bioAssaySet );

        /*
         * Complete analysis config
         */
        expressionAnalysis.setName( this.getClass().getSimpleName() );
        expressionAnalysis.setDescription( String.format( "Linear model with %d factors%s%s.%s.\nQuantitation Type: %s\nData Filtering Result:\n%s",
                config.getFactorsToInclude().size(), interceptFactor == null ? "" : " with intercept treated as factor",
                interactionFactorLists.isEmpty() ? "" : " with interaction",
                subsetFactorValue == null ? "" : " Using subset " + bioAssaySet + " subset value= " + subsetFactorValue,
                quantitationType,
                // the filter configuration is described in the protocol object
                filterResultDescription ) );
        expressionAnalysis.setSubsetFactorValue( subsetFactorValue );

        Set<ExpressionAnalysisResultSet> resultSets = this
                .makeResultSets( label2Factors, baselineConditions, oneSampleTtest, expressionAnalysis, resultLists );

        expressionAnalysis.setResultSets( resultSets );

        return expressionAnalysis;
    }

    private Set<ExpressionAnalysisResultSet> makeResultSets(
            final Map<String, Collection<ExperimentalFactor>> label2Factors,
            Map<ExperimentalFactor, FactorValue> baselineConditions, boolean oneSampleTtest,
            DifferentialExpressionAnalysis expressionAnalysis,
            Map<String, List<DifferentialExpressionAnalysisResult>> resultLists ) {

        Map<CompositeSequence, Collection<Gene>> probeToGeneMap = this.getProbeToGeneMap( resultLists );

        /*
         * Result sets
         */
        LinearModelAnalyzer.log.info( "Processing " + resultLists.size() + " resultSets" );
        // StopWatch timer = new StopWatch();
        // timer.start();
        Set<ExpressionAnalysisResultSet> resultSets = new HashSet<>();
        for ( Map.Entry<String, List<DifferentialExpressionAnalysisResult>> rlEntry : resultLists.entrySet() ) {
            String fName = rlEntry.getKey();
            Collection<DifferentialExpressionAnalysisResult> results = rlEntry.getValue();

            Set<ExperimentalFactor> factorsUsed = new HashSet<>( label2Factors.get( fName ) );

            FactorValue baselineGroup = null;
            if ( !oneSampleTtest && factorsUsed.size() == 1 /* not interaction */ ) {
                ExperimentalFactor factor = factorsUsed.iterator().next();
                assert baselineConditions.containsKey( factor );
                baselineGroup = baselineConditions.get( factor );
            }

            Set<HitListSize> hitListSizes = this.computeHitListSizes( results, probeToGeneMap );

            int numberOfProbesTested = results.size();
            int numberOfGenesTested = this.getNumberOfGenesTested( results, probeToGeneMap );

            // make List into Set
            ExpressionAnalysisResultSet resultSet = ExpressionAnalysisResultSet.Factory
                    .newInstance( factorsUsed, numberOfProbesTested, numberOfGenesTested, baselineGroup,
                            new HashSet<>( results ), expressionAnalysis, null, hitListSizes );
            resultSets.add( resultSet );

            LinearModelAnalyzer.log.info( "Finished with result set for " + fName );

        }
        return resultSets;
    }

    /**
     * Recover the factor value id from a coefficient name such as {@code f42fv1005}.
     * <p>
     * The trailing {@code _base} is stripped because a sum-coded factor's derived level gets a contrast too, and
     * its coefficient name is built from the same {@code nameForR(fv, true)} the baseline uses — so the id is
     * followed by a suffix that {@link Long#parseLong} cannot read. Under treatment coding no such coefficient
     * exists and the strip is a no-op.
     */
    private static long factorValueIdIn( String term, String factorName ) {
        String id = term.replace( factorName + DiffExAnalyzerUtils.FACTOR_VALUE_RNAME_PREFIX, "" );
        if ( id.endsWith( DiffExAnalyzerUtils.FACTOR_VALUE_BASELINE_SUFFIX ) ) {
            id = id.substring( 0, id.length() - DiffExAnalyzerUtils.FACTOR_VALUE_BASELINE_SUFFIX.length() );
        }
        return Long.parseLong( id );
    }

    /**
     * Add a contrast to the given result.
     */
    private void makeContrast( DifferentialExpressionAnalysisResult probeAnalysisResult,
            Collection<ExperimentalFactor> experimentalFactors, String term, String factorName, Double contrastPvalue,
            Map<String, Double> tstats, Map<String, Double> coeffs ) {

        assert experimentalFactors.size() == 1 || experimentalFactors.size() == 2;

        Double contrastTstat = tstats.get( term );
        Double coefficient = coeffs.get( term );

        // no reason to store this. Note: Tiny coefficient could also be treated as a missing value, but hopefully such
        // situations would have been dealt with at a lower level.
        if ( coefficient == null || contrastTstat == null ) {
            return;
        }

        ContrastResult contrast = ContrastResult.Factory.newInstance();
        contrast.setPvalue( this.nan2Null( contrastPvalue ) );
        contrast.setTstat( this.nan2Null( contrastTstat ) );
        contrast.setCoefficient( this.nan2Null( coefficient ) );

        List<ExperimentalFactor> factorList = new ArrayList<>( experimentalFactors );
        boolean isInteraction = factorList.size() == 2;

        /*
         * The coefficient can be treated as fold-change if the data are log-transformed. This is because the
         * coefficient in the contrast is the (fitted;estimated) difference between the means, and log(x) - log(y) =
         * log(x/y). Limma uses this same trick.
         */
        contrast.setLogFoldChange( this.nan2Null( coefficient ) );

        if ( term.contains( DiffExAnalyzerUtils.FACTOR_VALUE_RNAME_PREFIX ) ) {
            // otherwise, it's continuous, and
            // we don't put in a
            // factorvalue.

            String[] terms = new String[2];
            String[] factorNames = new String[2];
            if ( term.contains( ":" ) ) {
                terms = StringUtils.split( term, ":" );
                factorNames = StringUtils.split( factorName, ":" );
            } else {
                terms[0] = term;
                factorNames[0] = factorName;
            }

            String firstTerm = terms[0];
            String secondTerm = terms[1];

            Long factorValueId;

            try {
                factorValueId = factorValueIdIn( firstTerm, factorNames[0] );
            } catch ( NumberFormatException e ) {
                throw new RuntimeException( "Failed to parse: " + firstTerm + " into a factorvalue id" );
            }

            for ( ExperimentalFactor f : factorList ) {
                for ( FactorValue fv : f.getFactorValues() ) {
                    if ( fv.getId().equals( factorValueId ) ) {
                        contrast.setFactorValue( fv );
                        break;
                    }
                }
            }

            assert contrast.getFactorValue() != null;

            if ( isInteraction ) {
                LinearModelAnalyzer.log.debug( "Interaction term" );
                assert secondTerm != null;

                try {
                    factorValueId = factorValueIdIn( secondTerm, factorNames[1] );
                } catch ( NumberFormatException e ) {
                    throw new RuntimeException( "Failed to parse: " + secondTerm + " into a factorvalue id" );
                }

                for ( ExperimentalFactor f : factorList ) {
                    for ( FactorValue fv : f.getFactorValues() ) {
                        if ( fv.getId().equals( factorValueId ) ) {
                            contrast.setSecondFactorValue( fv );
                            break;
                        }
                    }
                }

                if ( contrast.getSecondFactorValue() == null ) {
                    throw new IllegalStateException( "Failed to get interaction contrast second factorvalue" );
                }
            }

            if ( contrast.getFactorValue() == null ) {
                throw new IllegalStateException( "Failed to get contrast factorvalue" );
            }

            if ( contrast.getSecondFactorValue() != null && contrast.getSecondFactorValue()
                    .equals( contrast.getFactorValue() ) ) {
                throw new IllegalStateException(
                        "Contrast for interactions must be for two different factor values, got the same one twice" );
            }
        }

        probeAnalysisResult.getContrasts().add( contrast );
    }

    /**
     * Build the design matrix, including interactions if possible
     *
     * @param designMatrix           partially setup matrix
     * @param interactionFactorLists interactions to consider
     * @param baselineConditions     designation of baseline conditions for each factor
     * @param config                 supplies each factor's {@link ContrastCoding}
     * @return final design matrix
     */
    private DesignMatrix makeDesignMatrix( ObjectMatrix<String, String, Object> designMatrix,
            @Nullable List<String[]> interactionFactorLists, Map<ExperimentalFactor, FactorValue> baselineConditions,
            DifferentialExpressionAnalysisConfig config ) {
        /*
         * Determine the factors and interactions to include.
         */
        DesignMatrix properDesignMatrix = new DesignMatrix( designMatrix, true );
        // before addInteraction, which reads it
        properDesignMatrix.setCenterInteractions( config.isCenterInteractions() );

        if ( !( interactionFactorLists == null ) && !interactionFactorLists.isEmpty() ) {
            for ( String[] in : interactionFactorLists ) {
                // we actually only support (tested etc.) one interaction at a time, but this should actually work for
                // multiple
                properDesignMatrix.addInteraction( in );
            }
        }

        for ( Map.Entry<ExperimentalFactor, FactorValue> bcEntry : baselineConditions.entrySet() ) {
            ExperimentalFactor ef = bcEntry.getKey();
            FactorValue baseline = bcEntry.getValue();
            if ( ef.getType().equals( FactorType.CONTINUOUS ) ) {
                continue;
            }
            String factorName = DiffExAnalyzerUtils.nameForR( ef );
            String baselineFactorValue = DiffExAnalyzerUtils.nameForR( baseline, true );

            /*
             * If this is a subset, it is possible the baseline chosen is not eligible for the subset.
             */
            LinearModelAnalyzer.log.info( String.valueOf( ef ) );

            assert baseline.getExperimentalFactor().equals( ef ) : baseline + " is not a value of " + ef;
            properDesignMatrix.setBaseline( factorName, baselineFactorValue );

            /*
             * After setBaseline, not before: both rebuild the design, and the coding needs to know which level is
             * the derived one. A baseline is still chosen under SUM_TO_ZERO -- it is just no longer the thing the
             * other levels are measured against, only the one whose deviation is recovered from the others.
             */
            ContrastCoding coding = config.getContrastCoding( ef );
            if ( coding != ContrastCoding.TREATMENT ) {
                LinearModelAnalyzer.log.info( "Using " + coding + " contrasts for " + ef );
                properDesignMatrix.setContrastCoding( factorName, coding );
            }
        }
        return properDesignMatrix;
    }


    /**
     * Breakdown a data matrix into multiple matrices for each subset.
     */
    private static String formatFailures( List<String> failureReasons ) {
        return failureReasons.stream().sorted().map( r -> "\n\t" + r ).collect( Collectors.joining() );
    }

    /**
     * Say in one line why an analysis failed.
     */
    private static String describeFailure( AnalysisException e ) {
        Throwable cause = e.getCause();
        String reason = cause != null ? cause.getClass().getSimpleName() + ": " + cause.getMessage() : e.getMessage();
        return e.getDataSummary() != null ? reason + " (" + e.getDataSummary() + ")" : reason;
    }

    /**
     * Filtering blanks samples out without removing them, so a factor that varied over the samples of the design may
     * have a single level among those still carrying data. If that is true of every factor, there is nothing to
     * test, and the fit would only fail later for no apparent reason.
     */
    private void checkAFactorStillVaries( List<BioMaterial> samplesUsed, Collection<BioMaterial> samplesWithData,
            List<ExperimentalFactor> factors, DifferentialExpressionAnalysisConfig config ) throws NoFactorLeftForAnalysisException {
        List<String> constant = new ArrayList<>();
        for ( ExperimentalFactor factor : factors ) {
            if ( factor.getType().equals( FactorType.CONTINUOUS ) ) {
                return;
            }
            Collection<FactorValue> levels = new HashSet<>();
            DiffExAnalyzerUtils.populateFactorValues( new ArrayList<>( samplesWithData ), factor, levels );
            if ( levels.size() > 1 ) {
                return;
            }
            constant.add( factor.getName() + " (only " + levels.stream()
                    .map( FactorValueUtils::getSummaryString )
                    .collect( Collectors.joining() ) + ")" );
        }
        String removed = samplesUsed.stream()
                .filter( bm -> !samplesWithData.contains( bm ) )
                .map( BioMaterial::getName )
                .sorted()
                .collect( Collectors.joining( ", " ) );
        throw new NoFactorLeftForAnalysisException( String.format(
                "No factor left to test: after filtering, %d of %d samples have data and every factor has a single level: %s. Filtered out: %s.",
                samplesWithData.size(), samplesUsed.size(), String.join( "; ", constant ), removed ), config );
    }

    private Map<FactorValue, ExpressionDataDoubleMatrix> makeSubSetMatrices( ExpressionDataDoubleMatrix dmatrix, List<BioMaterial> samplesUsed, List<ExperimentalFactor> factors, ExperimentalFactor subsetFactor ) {
        if ( subsetFactor.getType().equals( FactorType.CONTINUOUS ) ) {
            throw new IllegalArgumentException( "You cannot subset on a continuous factor (has a Measurement)" );
        }

        if ( factors.contains( subsetFactor ) ) {
            throw new IllegalArgumentException(
                    "You cannot analyze a factor and use it for subsetting at the same time." );
        }

        Map<FactorValue, List<BioMaterial>> subSetSamples = HashMap.newHashMap( subsetFactor.getFactorValues().size() );
        for ( FactorValue fv : subsetFactor.getFactorValues() ) {
            assert fv.getMeasurement() == null;
            subSetSamples.put( fv, new ArrayList<>() );
        }

        for ( BioMaterial sample : samplesUsed ) {
            boolean ok = false;
            for ( FactorValue fv : sample.getAllFactorValues() ) {
                if ( fv.getExperimentalFactor().equals( subsetFactor ) ) {
                    subSetSamples.get( fv ).add( sample );
                    ok = true;
                    break;
                }
            }
            if ( !ok ) {
                throw new IllegalArgumentException(
                        "Cannot subset on a factor unless each sample has a value for it. Missing value for: " + sample
                                + " " + sample.getBioAssaysUsedIn() );
            }
        }

        Map<FactorValue, ExpressionDataDoubleMatrix> subMatrices = new HashMap<>();
        for ( Map.Entry<FactorValue, List<BioMaterial>> ssEntry : subSetSamples.entrySet() ) {
            FactorValue fv = ssEntry.getKey();
            List<BioMaterial> samplesInSubset = ssEntry.getValue();
            if ( samplesInSubset.isEmpty() ) {
                // No matrix for this arm, and therefore no entry in the returned map: doSubSetAnalysis skips a
                // factor value it finds no matrix for. Dropping it HERE rather than raising an exception the
                // per-subset catch could match is what makes -ignoreFailingSubsets able to help at all -- this
                // method runs during matrix construction, before the guarded loop exists, so a throw from here
                // aborts the whole experiment whatever the flag says (GSE74998/eid 34217, "The subset was empty
                // for fv: ... cell type embryonic stem cell").
                //
                // Emptiness is also not a failure to begin with. samplesUsed has already been through filtering
                // and QC, so a factor value several samples carry can still partition to nothing here; and a
                // subset factor may simply hold a value no analyzed sample uses. Either way there is nothing to
                // analyze for this arm, not a broken analysis.
                LinearModelAnalyzer.log.warn( "No analyzed samples carry " + fv
                        + "; there is no subset to analyze for it, skipping it." );
                continue;
            }
            // <=, not <: once an empty arm is dropped a single surviving arm can hold every sample.
            assert samplesInSubset.size() <= samplesUsed.size();
            samplesInSubset = orderByExperimentalDesign( samplesInSubset, factors, null );
            ExpressionDataDoubleMatrix subMatrix = dmatrix.sliceColumns( samplesInSubset, createBADMap( samplesInSubset ) );
            subMatrices.put( fv, subMatrix );
        }

        return subMatrices;

    }

    /**
     * Perform the analysis in a background thread, so that we can provide feedback and interrupt it if it takes too
     * long.
     */
    private Map<String, LinearModelSummary> runAnalysisInBackground( DoubleMatrix<String, String> sNamedMatrix,
            DesignMatrix designMatrix, DoubleMatrix1D librarySize, DifferentialExpressionAnalysisConfig config,
            @Nullable String[] blockIds ) {

        Future<Map<String, LinearModelSummary>> f = taskExecutor.submit( () -> runAnalysis( sNamedMatrix, designMatrix, librarySize, config, blockIds ) );

        StopWatch timer = StopWatch.createStarted();

        // this analysis should take just 10 or 20 seconds for most data sets.
        // but there are cases that take longer; addressing https://github.com/PavlidisLab/Gemma/issues/13
        // would help.
        long updateIntervalMillis = 60 * 1000; // 1 minute
        long maxAnalysisTimeMillis = config.getMaxAnalysisTimeMillis();
        while ( true ) {
            try {
                long s = updateIntervalMillis;
                if ( maxAnalysisTimeMillis > 0 ) {
                    s = Math.min( s, maxAnalysisTimeMillis );
                }
                Map<String, LinearModelSummary> rawResults = f.get( s, TimeUnit.MILLISECONDS );
                if ( timer.getTime() >= updateIntervalMillis ) {
                    LinearModelAnalyzer.log.info( String.format( "Analysis finished in %.1f minutes.",
                            timer.getTime( TimeUnit.SECONDS ) / 60.00 ) );
                }
                return rawResults;
            } catch ( InterruptedException e ) {
                Thread.currentThread().interrupt();
                throw new RuntimeException( "Analysis was interrupted!", e );
            } catch ( ExecutionException e ) {
                if ( e.getCause() instanceof RuntimeException ) {
                    throw ( RuntimeException ) e.getCause();
                } else {
                    throw new RuntimeException( e.getCause() );
                }
            } catch ( TimeoutException e ) {
                if ( maxAnalysisTimeMillis > 0 && timer.getTime() >= maxAnalysisTimeMillis ) {
                    LinearModelAnalyzer.log.error( "Analysis is taking too long, something bad must have happened; cancelling..." );
                    f.cancel( true );
                    throw new RuntimeException( "Analysis was taking too long, it was cancelled" );
                } else {
                    LinearModelAnalyzer.log.info( String.format( "Analysis running, %.1f minutes elapsed...",
                            timer.getTime( TimeUnit.SECONDS ) / 60.00 ) );
                }
            }
        }
    }

    /**
     * Important bit. Run the analysis
     *
     * @return results
     */
    private Map<String, LinearModelSummary> runAnalysis( DoubleMatrix<String, String> sNamedMatrix,
            DesignMatrix designMatrix, DoubleMatrix1D librarySize, DifferentialExpressionAnalysisConfig config,
            @Nullable String[] blockIds ) {
        StopWatch timer = new StopWatch();
        timer.start();
        LeastSquaresFit fit;
        if ( blockIds != null ) {
            /*
             * Mixed model: estimate the inter-block correlation (limma duplicateCorrelation), then fit by
             * GLS (limma gls.series). The estimation is a per-probe REML variance decomposition and is the
             * bulk of the added cost; it runs here inside the background task so the watchdog covers it.
             */
            MixedModelFit mmf = new MixedModelFit().estimateCorrelation( designMatrix.getDoubleMatrix(), blockIds,
                    new DenseDoubleMatrix2D( sNamedMatrix.asArray() ), null );
            if ( mmf.isDegenerateToZero() ) {
                LinearModelAnalyzer.log.info(
                        "Intrablock correlation degenerated to zero (all blocks of size one, or the block span is inside the design); fitting by ordinary least squares." );
            } else {
                LinearModelAnalyzer.log.info( String.format(
                        "Estimated intrablock correlation: %.4f (%d ms, from %d probes)",
                        mmf.getConsensusCorrelation(), timer.getTime(),
                        ( int ) Arrays.stream( mmf.getAtanhCorrelations() ).filter( Double::isFinite ).count() ) );
            }
            cern.colt.matrix.DoubleMatrix2D correlation = MixedModelFit
                    .blockCorrelationMatrix( blockIds, mmf.getConsensusCorrelation() );
            timer.reset();
            timer.start();
            fit = new LeastSquaresFit( designMatrix, correlation, sNamedMatrix );
        } else if ( config.isUseWeights() ) {
            MeanVarianceEstimator mv;
            try {
                mv = new MeanVarianceEstimator( designMatrix, sNamedMatrix, librarySize );
            } catch ( Exception e ) {
                throw new MeanVarianceFailureException( config, e );
            }
            LinearModelAnalyzer.log.info( "Model weights from mean-variance model: " + timer.getTime() + " ms" );
            timer.reset();
            timer.start();
            fit = new LeastSquaresFit( designMatrix, sNamedMatrix, mv.getWeights() );

            // DEBUG CODE
            //                    try {
            // String dir = "/Users/pzoot";
            //                        File file = File.createTempFile( "loess-fit-", ".txt", new File( dir ) );
            //                        OutputStream os = new PrintStream( file );
            //                        ubic.gemma.core.util.matrix.MatrixWriter w = new ubic.gemma.core.util.matrix.MatrixWriter( os );
            //                        w.writeMatrix( mv.getLoess() );
            //
            //                        File f2 = File.createTempFile( "mv-", ".txt", new File( dir ) );
            //                        OutputStream os2 = new PrintStream( f2 );
            //                        ubic.gemma.core.util.matrix.MatrixWriter w2 = new ubic.gemma.core.util.matrix.MatrixWriter( os2 );
            //                        w2.writeMatrix( mv.getMeanVariance() );
            //
            //                        File f3 = File.createTempFile( "prepared-data-", ".txt", new File( dir ) );
            //                        OutputStream os3 = new PrintStream( f3 );
            //                        ubic.gemma.core.util.matrix.MatrixWriter w3 = new ubic.gemma.core.util.matrix.MatrixWriter( os3 );
            //                        w3.writeMatrix( new DenseDoubleMatrix2D( preparedData.asArray() ) );
            //
            //                        File f4 = File.createTempFile( "voom-weights-", ".txt", new File( dir ) );
            //                        OutputStream os4 = new PrintStream( f4 );
            //                        ubic.gemma.core.util.matrix.MatrixWriter w4 = new ubic.gemma.core.util.matrix.MatrixWriter( os4 );
            //                        w4.writeMatrix( new DenseDoubleMatrix2D( preparedData.asArray() ) );
            //
            //                        File f5 = File.createTempFile( "designmatrix-", ".txt", new File( dir ) );
            //                        OutputStream os5 = new PrintStream( f5 );
            //                        ubic.gemma.core.util.matrix.MatrixWriter w5 = new ubic.gemma.core.util.matrix.MatrixWriter( os5 );
            //                        w5.writeMatrix( designMatrix.getMatrix(), true );
            //
            //                        File f6 = File.createTempFile( "libsize-", ".txt", new File( dir ) );
            //                        OutputStream os6 = new PrintStream( f6 );
            //                        ubic.gemma.core.util.matrix.MatrixWriter w6 = new ubic.gemma.core.util.matrix.MatrixWriter( os6 );
            //                        w6.writeMatrix( librarySize );
            //                    } catch ( Exception e ) {
            //                        ///
            //                    }

        } else {
            fit = new LeastSquaresFit( designMatrix, sNamedMatrix );
        }
        LinearModelAnalyzer.log.info( String.format( "Model fit preparedData matrix %d x %d: %d ms", sNamedMatrix.rows(), sNamedMatrix.columns(), timer.getTime() ) );
        timer.reset();
        timer.start();
        if ( config.isModerateStatistics() ) {
            try {
                ModeratedTstat.ebayes( fit );
            } catch ( Exception e ) {
                throw new EbayesFailureException( config, e );
            }

            // just for printing to logs:
            double rdof = 0.0;
            if ( fit.isHasMissing() ) {
                List<Integer> dofs = fit.getResidualDofs();
                for ( Integer k : dofs ) {
                    rdof += k;
                }
                rdof = rdof / ( double ) dofs.size();
            } else {
                rdof = fit.getResidualDof();
            }
            LinearModelAnalyzer.log.info( "Moderate test statistics: " + timer.getTime() + " ms; Mean.residual.dof=" + rdof + " dfPrior=" + fit.getDfPrior() + " varPrior=" + fit.getVarPrior() );
        }

        timer.reset();

        timer.start();
        Map<String, LinearModelSummary> res = fit.summarizeByKeys( true );
        LinearModelAnalyzer.log.info( "Model summarize/ANOVA: " + timer.getTime() + " ms" );
        LinearModelAnalyzer.log.info( "Analysis phase done ..." );
        return res;
    }

    /**
     * @param pvalues pvalues
     * @return normalized ranks of the pvalues, or null if they were invalid/unusable.
     */
    private double[] computeRanks( double[] pvalues ) {
        Assert.isTrue( pvalues.length > 0, "P-values array cannot be empty." );
        DoubleArrayList ranks = Rank.rankTransform( new DoubleArrayList( pvalues ) );
        if ( ranks == null ) {
            throw new RuntimeException( "P-value ranks could not be computed" );
        }
        double[] normalizedRanks = new double[ranks.size()];
        for ( int i = 0; i < ranks.size(); i++ ) {
            normalizedRanks[i] = ranks.get( i ) / ranks.size();
        }
        return normalizedRanks;
    }

    /**
     * @param pvalues pvalues
     * @return Qvalues, or null if they could not be computed.
     */
    @Nullable
    private double[] benjaminiHochberg( Double[] pvalues ) {
        DoubleMatrix1D benjaminiHochberg = MultipleTestCorrection
                .benjaminiHochberg( new ubic.gemma.core.util.matrix.DenseDoubleMatrix1D( ArrayUtils.toPrimitive( pvalues ) ) );
        return benjaminiHochberg != null ? benjaminiHochberg.toArray() : null;
    }

    /**
     * Needed to convert NaN or infinity values to a value we can store in the database.
     * <p>
     * These values cannot be stored in a FLOAT column.
     */
    @Nullable
    private Double nan2Null( @Nullable Double e ) {
        return e != null && Double.isFinite( e ) ? e : null;
    }

    /**
     * Determine if any factor should be treated as the intercept term.
     */
    private ExperimentalFactor determineInterceptFactor( Collection<ExperimentalFactor> factors,
            QuantitationType quantitationType ) {
        ExperimentalFactor interceptFactor = null;
        for ( ExperimentalFactor experimentalFactor : factors ) {

            /*
             * Check if we need to treat the intercept as a factor.
             */
            boolean useI = this.checkIfNeedToTreatAsIntercept( experimentalFactor, quantitationType );

            if ( useI && interceptFactor != null ) {
                throw new IllegalStateException( "Can only deal with one constant factor (intercept)" );
            } else if ( useI ) {
                interceptFactor = experimentalFactor;
            }
        }
        return interceptFactor;
    }
}
