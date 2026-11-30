/*
 * The Gemma project
 *
 * Copyright (c) 2006-2011 University of British Columbia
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

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import org.springframework.util.Assert;
import ubic.gemma.core.analysis.preprocess.filter.RepetitiveValuesFilter;
import ubic.gemma.core.datastructure.matrix.ExpressionDataDoubleMatrix;
import ubic.gemma.core.util.math.linearmodels.ContrastCoding;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.experiment.ExperimentalFactor;
import ubic.gemma.model.expression.experiment.FactorType;
import ubic.gemma.model.expression.experiment.FactorValue;

import org.springframework.lang.Nullable;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Holds the settings used for differential expression analysis, and defines some defaults.
 *
 * @author keshav
 */
@Data
public class DifferentialExpressionAnalysisConfig {

    /**
     * Default value for whether moderated test statistics should be used.
     */
    public static final boolean DEFAULT_MODERATE_STATISTICS = true;

    /**
     * Type of analysis to perform.
     */
    private AnalysisType analysisType;

    /**
     * Whether moderated test statistics should be used.
     * <p>
     * This is usually done with the empirical Bayes method.
     */
    private boolean moderateStatistics = DifferentialExpressionAnalysisConfig.DEFAULT_MODERATE_STATISTICS;

    private final Set<ExperimentalFactor> factorsToInclude = new HashSet<>();

    /**
     * How each categorical factor's levels are coded in the design matrix, which decides what its coefficients
     * mean. A factor absent from this map is {@link ContrastCoding#TREATMENT}.
     * <p>
     * Per factor rather than per analysis because the two codings answer different questions and a single model
     * can want both: a genotype factor with a wild-type control is read against that control, while a tissue
     * factor in the same design has no control to be read against and wants
     * {@link ContrastCoding#SUM_TO_ZERO}, where every level is reported against the mean of the level means.
     *
     * @see #setContrastCoding(ExperimentalFactor, ContrastCoding)
     */
    private final Map<ExperimentalFactor, ContrastCoding> contrastCoding = new HashMap<>();

    /**
     * Whether the interaction column is built from centred factor columns, so that each main effect in an
     * interaction model is the equal-weighted mean of its effect over the other factor's levels rather than its
     * effect at the other factor's baseline. On by default.
     *
     * @see ubic.gemma.core.util.math.linearmodels.DesignMatrix#setCenterInteractions(boolean)
     */
    private boolean centerInteractions = true;

    private final Set<Set<ExperimentalFactor>> interactionsToInclude = new HashSet<>();

    /**
     * Factors whose levels are blocking terms (e.g. subjects in a paired or repeated-measures design). Their
     * columns stay in the design so every other factor's contrasts are adjusted for them, but the blocking
     * factor itself gets no result set: the subject-to-subject differences are nuisance, not findings.
     * <p>
     * Categorical factors only. The factor must still be in {@link #factorsToInclude}; a factor here but not
     * there is ignored with a warning. Explicit config overrides any curator hint the factor carries, and no
     * blocking factor is guessed automatically.
     *
     * @see #setBlockingFactors(Collection)
     */
    private final Set<ExperimentalFactor> blockingFactors = new HashSet<>();

    /**
     * Indicate if this analysis should be persisted.
     */
    private boolean persist = true;

    /**
     * After the new analyses are saved, delete the experiment's other analyses on the same subset factor: without a
     * subset factor, every other analysis that is not a subset analysis; with one, every other analysis of that
     * factor's subsets.
     * <p>
     * Only a fresh run honours this, and only when {@code persist} is set. Nothing is deleted before the new analyses
     * are saved, so a run that fails leaves the existing analyses in place.
     */
    private boolean deleteOtherAnalyses = false;

    /**
     * Factor to subset the analysis on, if non-null.
     */
    @Nullable
    private ExperimentalFactor subsetFactor;

    /**
     * If this is non-null, this is a subset analysis for this factor value.
     * <p>
     * Only applicable for analysis on a {@link ubic.gemma.model.expression.experiment.ExpressionExperimentSubSet}.
     */
    @Nullable
    private FactorValue subsetFactorValue;

    /**
     * Keep processing other subsets when encountering an {@link AnalysisException} on a subset.
     * <p>
     * This is about carrying on when SOME subsets succeed. If no subset yields an analysis, an
     * {@link AllSubSetAnalysesFailedException} is raised regardless of this setting — it carries whichever subset
     * failures were collected, and a subset can also leave the loop skipped rather than failed (DE_Exclude, no
     * samples left to analyze, or no factor the subset can model).
     */
    private boolean ignoreFailingSubsets = false;

    /**
     * Set true for RNA-seq data sets
     */
    private boolean useWeights = false;

    /**
     * Override the minimum number of cells for a particular sample to be included in the analysis.
     * <p>
     * This is only applied if {@link ExpressionDataDoubleMatrix#getNumberOfCells()} or {@link BioAssay#getNumberOfCells()}
     * is populated. Note that the {@link BioAssay}-level number of cells is only considered for preferred QTs.
     * <p>
     * Defaults to {@link DifferentialExpressionAnalysisFilter#DEFAULT_MINIMUM_NUMBER_OF_CELLS_PER_SAMPLE}.
     */
    @Nullable
    private Integer minimumNumberOfCellsPerSample = null;

    /**
     * Override the minimum number of cells for a particular gene  to be included in the analysis.
     * <p>
     * This is only applied if {@link ExpressionDataDoubleMatrix#getNumberOfCells()} is populated.
     * <p>
     * Defaults to {@link DifferentialExpressionAnalysisFilter#DEFAULT_MINIMUM_NUMBER_OF_CELLS_PER_GENE}.
     */
    @Nullable
    private Integer minimumNumberOfCellsPerGene = null;

    /**
     * Override the default mode of operation for the {@link RepetitiveValuesFilter}.
     * <p>
     * Defaults to {@link DifferentialExpressionAnalysisFilter#DEFAULT_REPETITIVE_VALUES_FILTER_MODE}
     */
    @Nullable
    private DifferentialExpressionAnalysisFilter.RepetitiveValuesFilterMode repetitiveValuesFilterMode = null;

    /**
     * Override the minimum number of samples to apply the repetitive value filter.
     * <p>
     * Defaults to {@link DifferentialExpressionAnalysisFilter#DEFAULT_MINIMUM_NUMBER_OF_SAMPLES_TO_APPLY_REPETITIVE_VALUES_FILTER}
     */
    @Nullable
    private Integer minimumNumberOfSamplesToApplyRepetitiveValuesFilter = null;

    /**
     * Override the minimum number of unique values (as a fraction of the number of assays) for a particular design
     * element to be included in the analysis.
     * <p>
     * Defaults to {@link DifferentialExpressionAnalysisFilter#DEFAULT_MINIMUM_FRACTION_OF_UNIQUE_VALUES}.
     */
    @Nullable
    private Double minimumFractionOfUniqueValues = null;

    /**
     * Override the minimum variance for a particular design element to be included in the analysis.
     * <p>
     * Defaults to {@link DifferentialExpressionAnalysisFilter#DEFAULT_MINIMUM_VARIANCE}.
     */
    @Nullable
    private Double minimumVariance = null;

    /**
     * Raw counts of the experiment being analyzed, {@code null} if it has none. Used to exempt design elements that
     * are expressed from the minimum variance filter. This is data rather than a setting: it is filled in for each
     * experiment before the analysis runs.
     *
     * @see DifferentialExpressionAnalysisFilter#LOW_VARIANCE_EXEMPT_MEDIAN_COUNT
     */
    @Nullable
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private ExpressionDataDoubleMatrix rawCounts = null;

    /**
     * Whether to create archive files.
     */
    private boolean makeArchiveFile = true;

    /**
     * Maximum time to spend on the analysis, in milliseconds. Ignored if zero or less.
     */
    private long maxAnalysisTimeMillis = 0;

    public DifferentialExpressionAnalysisConfig() {
    }

    /**
     * Copy constructor.
     */
    public DifferentialExpressionAnalysisConfig( DifferentialExpressionAnalysisConfig baseConfig ) {
        this.analysisType = baseConfig.getAnalysisType();
        this.moderateStatistics = baseConfig.isModerateStatistics();
        this.factorsToInclude.addAll( baseConfig.getFactorsToInclude() );
        this.blockingFactors.addAll( baseConfig.getBlockingFactors() );
        this.estimateBlockingCorrelation = baseConfig.isEstimateBlockingCorrelation();
        this.interactionsToInclude.addAll( baseConfig.getInteractionsToInclude() );
        this.centerInteractions = baseConfig.isCenterInteractions();
        this.persist = baseConfig.isPersist();
        this.deleteOtherAnalyses = baseConfig.isDeleteOtherAnalyses();
        this.subsetFactor = baseConfig.getSubsetFactor();
        this.subsetFactorValue = baseConfig.getSubsetFactorValue();
        this.ignoreFailingSubsets = baseConfig.isIgnoreFailingSubsets();
        this.useWeights = baseConfig.isUseWeights();
        this.makeArchiveFile = baseConfig.isMakeArchiveFile();
        this.maxAnalysisTimeMillis = baseConfig.getMaxAnalysisTimeMillis();
        this.repetitiveValuesFilterMode = baseConfig.getRepetitiveValuesFilterMode();
        this.minimumFractionOfUniqueValues = baseConfig.getMinimumFractionOfUniqueValues();
        this.minimumNumberOfSamplesToApplyRepetitiveValuesFilter = baseConfig.getMinimumNumberOfSamplesToApplyRepetitiveValuesFilter();
        this.minimumNumberOfCellsPerSample = baseConfig.getMinimumNumberOfCellsPerSample();
        this.minimumNumberOfCellsPerGene = baseConfig.getMinimumNumberOfCellsPerGene();
        this.minimumVariance = baseConfig.getMinimumVariance();
        this.rawCounts = baseConfig.getRawCounts();
    }

    /**
     * Add a collection of factors to include in the analysis.
     */
    /**
     * Choose how one factor's levels are coded. Continuous factors have no levels and are rejected.
     */
    public void setContrastCoding( ExperimentalFactor factor, ContrastCoding coding ) {
        Assert.notNull( coding, "Contrast coding cannot be null." );
        Assert.isTrue( factor.getType() != FactorType.CONTINUOUS,
                "A continuous factor has one column and no levels, so it has no contrast coding: " + factor );
        this.contrastCoding.put( factor, coding );
    }

    /**
     * How the given factor's levels are coded; {@link ContrastCoding#TREATMENT} unless set.
     */
    public ContrastCoding getContrastCoding( ExperimentalFactor factor ) {
        return this.contrastCoding.getOrDefault( factor, ContrastCoding.TREATMENT );
    }

    public boolean isCenterInteractions() {
        return centerInteractions;
    }

    public void setCenterInteractions( boolean centerInteractions ) {
        this.centerInteractions = centerInteractions;
    }

    public void addFactorsToInclude( Collection<ExperimentalFactor> factors ) {
        factorsToInclude.addAll( factors );
    }

    /**
     * Mark factors as blocking terms (subjects of a paired design). Categorical factors only; each must also be
     * in {@link #factorsToInclude} to reach the model.
     */
    public void setBlockingFactors( Collection<ExperimentalFactor> factors ) {
        for ( ExperimentalFactor f : factors ) {
            Assert.isTrue( f.getType() != FactorType.CONTINUOUS,
                    "A continuous factor has one column and no subject levels to block on: " + f );
        }
        blockingFactors.clear();
        blockingFactors.addAll( factors );
    }

    /**
     * Fit the blocking factor as a random intercept (mixed model) instead of fixed-effect columns: the
     * inter-block correlation is estimated from the data (limma {@code duplicateCorrelation}) and the fit
     * runs by GLS (limma {@code gls.series}). The blocking factor then has NO columns in the design -- it
     * lives in the correlation structure -- so its factor values are only used to assign samples to blocks.
     * <p>
     * Requires {@link #blockingFactors} to be non-empty and the data to be complete and unweighted: the
     * per-observation gls.series branch (voom weights + correlation, or missing values + correlation) is not
     * ported yet and the analyzer rejects the combination. Consensus correlation only (limma's default), not
     * per-probe correlations.
     */
    private boolean estimateBlockingCorrelation = false;

    /**
     * Add an interaction of two factors to include in the analysis.
     * <p>
     * A blocking factor (a paired-design subject term) cannot take part: subject-by-treatment terms are exactly
     * what a mixed model is for, and this analyzer does not support those. Model the treatment effect with the
     * subject as a pure block instead.
     */
    public void addInteractionToInclude( Collection<ExperimentalFactor> factors ) {
        HashSet<ExperimentalFactor> fs = new HashSet<>( factors );
        Assert.isTrue( fs.size() == 2, "An interaction must have two factors." );
        Set<ExperimentalFactor> clash = new HashSet<>( fs );
        clash.retainAll( blockingFactors );
        Assert.isTrue( clash.isEmpty(), "Blocking factor(s) " + clash
                + " cannot also be in an interaction: subject-by-treatment terms need a mixed model, which is not supported." );
        interactionsToInclude.add( fs );
    }

    public void addInteractionsToInclude( Collection<Collection<ExperimentalFactor>> interactions ) {
        for ( Collection<ExperimentalFactor> interaction : interactions ) {
            addInteractionToInclude( interaction );
        }
    }
}
