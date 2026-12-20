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
package ubic.gemma.core.loader.expression.geo.service;

import lombok.Builder;
import org.springframework.lang.Nullable;
import org.springframework.transaction.annotation.Transactional;
import ubic.gemma.core.loader.expression.geo.GeoAssaySplitMode;
import ubic.gemma.core.loader.expression.geo.GeoDomainObjectGenerator;
import ubic.gemma.core.loader.expression.geo.model.GeoData;
import ubic.gemma.model.expression.arrayDesign.ArrayDesign;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;

import java.util.Collection;

/**
 * @author paul
 */
public interface GeoService {

    /**
     * For the rare cases (Exon arrays) where we load the platform in two stages.
     *
     * @param targetPlatform already persistent array design.
     * @return updated (persistent) array design
     */
    @SuppressWarnings("UnusedReturnValue")
    // Better reusability
    ArrayDesign addElements( ArrayDesign targetPlatform );

    /**
     * Load data, no restrictions on superseries or subseries
     *
     * @param doSampleMatching           do sample matching
     * @param geoAccession               accession
     * @param loadPlatformOnly           load platforms only
     * @param splitIncompatiblePlatforms split incompatible platforms
     * @return collection
     */
    @Nullable
    Collection<?> fetchAndLoad( String geoAccession, boolean loadPlatformOnly, boolean doSampleMatching,
            boolean splitIncompatiblePlatforms );

    /**
     * @param allowSuperSeriesImport     Allow loading if the Series is a SuperSeries
     * @param allowSubSeriesImport       Allow loading if the Series is a SubSeries
     * @param doSampleMatching           do sample matching
     * @param geoAccession               accession
     * @param loadPlatformOnly           load platforms only
     * @param splitIncompatiblePlatforms split incompatible platforms
     * @return collection
     */
    @Nullable
    Collection<?> fetchAndLoad( String geoAccession, boolean loadPlatformOnly, boolean doSampleMatching,
            boolean splitIncompatiblePlatforms, boolean allowSuperSeriesImport, boolean allowSubSeriesImport );

    /**
     * @param assaySplitMode how a series with both bulk and single-cell samples is split
     * @see #fetchAndLoad(String, boolean, boolean, boolean, boolean, boolean)
     */
    @Nullable
    Collection<?> fetchAndLoad( String geoAccession, boolean loadPlatformOnly, boolean doSampleMatching,
            boolean splitIncompatiblePlatforms, boolean allowSuperSeriesImport, boolean allowSubSeriesImport,
            GeoAssaySplitMode assaySplitMode );

    /**
     * @param additionalTaxa scientific names loaded in addition to the default taxa ({@code geo.defaultTaxa}); samples
     *                       of any other taxon are skipped, and a series with none left is refused
     * @see #fetchAndLoad(String, boolean, boolean, boolean, boolean, boolean, GeoAssaySplitMode)
     */
    @Nullable
    Collection<?> fetchAndLoad( String geoAccession, boolean loadPlatformOnly, boolean doSampleMatching,
            boolean splitIncompatiblePlatforms, boolean allowSuperSeriesImport, boolean allowSubSeriesImport,
            GeoAssaySplitMode assaySplitMode, Collection<String> additionalTaxa );

    /**
     * Convert already-fetched platform data and persist the resulting array designs.
     * <p>
     * 🛑 Not meant to be called directly — it exists so {@link #fetchAndLoad}, which is
     * {@code Propagation.NEVER} so the GEO fetch it wraps does not hold a transaction open, can reach a
     * real transaction boundary through this bean's proxy for the persist step. A self-invocation would
     * not open one.
     */
    @Transactional
    Collection<ArrayDesign> loadPlatforms( String geoAccession, Collection<? extends GeoData> platforms );

    /**
     * Convert an already-fetched series and persist the resulting experiment(s).
     * <p>
     * Same reason as {@link #loadPlatforms}: reached through the proxy from {@link #fetchAndLoad} once the
     * long GEO fetch has already returned, so the ACL-creating persist at the end of this call (and
     * everything that validates/converts the series beforehand) runs in its own fresh transaction rather
     * than the one the fetch would otherwise have held open.
     */
    @Nullable
    @Transactional
    Collection<?> convertAndPersist( Collection<? extends GeoData> parseResult, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport );

    /**
     * @param assaySplitMode how a series with both bulk and single-cell samples is split
     * @see #convertAndPersist(Collection, boolean, boolean, boolean, boolean)
     */
    @Nullable
    @Transactional
    Collection<?> convertAndPersist( Collection<? extends GeoData> parseResult, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport,
            GeoAssaySplitMode assaySplitMode );

    /**
     * @param additionalTaxa scientific names loaded in addition to the default taxa
     * @see #fetchAndLoad(String, boolean, boolean, boolean, boolean, boolean, GeoAssaySplitMode, Collection)
     */
    @Nullable
    @Transactional
    Collection<?> convertAndPersist( Collection<? extends GeoData> parseResult, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport,
            GeoAssaySplitMode assaySplitMode, Collection<String> additionalTaxa );

    /**
     * Refetch and reprocess the GEO series, updating select information. Currently only implemented for experiments (GSEs)
     * <p>
     * All experiments that uses the GEO accession will be updated as per {@link #updateFromGEO(ExpressionExperiment, GeoUpdateConfig)}.
     */
    void updateFromGEO( String geoAccession, GeoUpdateConfig geoUpdateConfig );

    /**
     * Refetch and reprocess a given experiment.
     */
    void updateFromGEO( ExpressionExperiment expressionExperiment, GeoUpdateConfig geoUpdateConfig );

    @Builder
    @lombok.Getter
    class GeoUpdateConfig {
        boolean experimentTags;
        boolean sampleCharacteristics;
        boolean publications;
        /**
         * Rebuild {@code Investigation.sourceMetadata} from the series this refetch parsed.
         * <p>
         * Separate from the three above because it is the only one that writes nothing of GEO's
         * opinion into Gemma's own curated fields: the document is a record of what GEO said, stored
         * beside the experiment rather than merged into it. That is what makes it safe to run over
         * the whole corpus, and why the backfill CLI sets this flag and none of the others.
         */
        boolean sourceMetadata;
    }

    /**
     * Load from a SOFT file. This can be used for testing but maybe there are other situations it is useful.
     *
     * @param accession e.g GSE1234
     * @param softFile the full path to the SOFT file. The file name has to be [accession].soft.gz
     * @return a single experiment.
     */
    Collection<?> loadFromSoftFile( String accession, String softFile, boolean loadPlatformOnly, boolean doSampleMatching, boolean splitByPlatform );

    void setGeoDomainObjectGenerator( GeoDomainObjectGenerator generator );
}