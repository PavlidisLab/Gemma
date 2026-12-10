/*
 * The Gemma project
 *
 * Copyright (c) 2006 University of British Columbia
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
package ubic.gemma.core.loader.expression.geo.service;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import ubic.gemma.core.analysis.report.ArrayDesignReportService;
import ubic.gemma.core.analysis.report.ExpressionExperimentReportService;
import ubic.gemma.core.loader.entrez.pubmed.PubMedSearch;
import ubic.gemma.core.loader.expression.geo.*;
import ubic.gemma.core.loader.expression.geo.fetcher2.GeoFetcher;
import ubic.gemma.core.loader.expression.geo.GeoAssaySplitMode;
import ubic.gemma.core.loader.expression.geo.model.*;
import ubic.gemma.core.loader.util.ftp.FTPClientFactory;
import ubic.gemma.core.util.SimpleRetryPolicy;
import ubic.gemma.core.util.locking.FileLockManager;

import java.nio.file.Path;
import ubic.gemma.core.loader.util.AlreadyExistsInSystemException;
import ubic.gemma.model.common.Identifiable;
import ubic.gemma.model.association.GOEvidenceCode;
import ubic.gemma.model.common.description.BibliographicReference;
import ubic.gemma.persistence.service.common.description.BibliographicReferenceService;
import ubic.gemma.persistence.service.common.description.PublicationAssertion;
import ubic.gemma.persistence.service.common.description.PublicationAssociationService;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.common.description.CharacteristicUtils;
import ubic.gemma.model.common.description.DatabaseEntry;
import ubic.gemma.model.common.description.DatabaseType;
import ubic.gemma.model.common.description.ExternalDatabase;
import ubic.gemma.model.common.description.ExternalDatabases;
import ubic.gemma.model.common.description.PublicationAssociation;
import ubic.gemma.model.common.description.PublicationAssociationRole;
import ubic.gemma.model.common.description.PublicationAssociationSource;
import ubic.gemma.model.expression.arrayDesign.ArrayDesign;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.designElement.CompositeSequence;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.genome.biosequence.BioSequence;
import ubic.gemma.persistence.persister.ArrayDesignsForExperimentCache;
import ubic.gemma.persistence.persister.ArrayDesignPersister;
import ubic.gemma.persistence.persister.GenomePersister;
import ubic.gemma.persistence.service.common.description.CharacteristicService;
import ubic.gemma.persistence.service.expression.arrayDesign.ArrayDesignService;
import ubic.gemma.persistence.service.expression.bioAssay.BioAssayService;
import ubic.gemma.persistence.service.expression.biomaterial.BioMaterialService;
import ubic.gemma.persistence.service.expression.experiment.EeWriteService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentPrePersistService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;
import ubic.gemma.persistence.service.genome.taxon.TaxonService;

import org.springframework.lang.Nullable;
import java.io.File;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.util.Objects.requireNonNull;

/**
 * Non-interactive fetching, processing and persisting of GEO data.
 *
 * @author pavlidis
 */
@Component
public class GeoServiceImpl implements GeoService, InitializingBean {

    private static final Pattern BIOPROJECT_ACCESSION = Pattern.compile( "PRJ(NA|EB|DB)\\d+" );

    static final Log log = LogFactory.getLog( GeoServiceImpl.class );
    @Autowired
    private GenomePersister genomePersister;
    @Autowired
    private ArrayDesignPersister arrayDesignPersister;
    @Autowired
    private EeWriteService eeWriteService;

    /**
     * Builds the schema-v1 upstream-metadata document. Constructed rather than injected, matching
     * GeoScrapeServiceImpl: the mapper needs no shared configuration and the builder is stateless.
     */
    private final GeoSourceMetadataBuilder sourceMetadataBuilder =
            new GeoSourceMetadataBuilder( new com.fasterxml.jackson.databind.ObjectMapper() );
    @Autowired
    private ArrayDesignService arrayDesignService;
    @Autowired
    private BeanFactory beanFactory;
    @Autowired
    private ArrayDesignReportService arrayDesignReportService;
    @Autowired
    private BioAssayService bioAssayService;
    @Autowired
    private ExpressionExperimentReportService expressionExperimentReportService;
    @Autowired
    private ExpressionExperimentService expressionExperimentService;
    @Autowired
    private ExpressionExperimentPrePersistService expressionExperimentPrePersistService;
    @Autowired
    private TaxonService taxonService;
    @Autowired
    private CharacteristicService characteristicService;
    @Autowired
    private BioMaterialService bioMaterialService;
    @Autowired
    private BibliographicReferenceService bibliographicReferenceService;
    @Autowired
    private PublicationAssociationService publicationAssociationService;
    @Autowired
    private GeoUpdateAuditService geoUpdateAuditService;

    @Autowired
    private FTPClientFactory ftpClientFactory;
    @Autowired
    private FileLockManager fileLockManager;

    /**
     * This bean, through its proxy. Needed because {@link #fetchAndLoad} declares
     * {@link Propagation#NEVER}: a self-invocation of {@link #loadPlatforms}/{@link #convertAndPersist}
     * would bypass the proxy and, with no transaction inherited from the caller any more, run without
     * one. {@code @Lazy} breaks the self-reference cycle at construction; the field is interface-typed, so
     * the proxy is what arrives.
     */
    @Lazy
    @Autowired
    private GeoService self;

    @Value("${geo.minimumSamplesToLoad}")
    private int minimumSampleCountToLoad;
    @Value("${geo.defaultTaxa}")
    private String defaultTaxa;
    @Value("${entrez.efetch.apikey}")
    private String ncbiApiKey;
    @Value("${geo.local.datafile.basepath}")
    private Path geoSeriesDownloadPath;

    private GeoDomainObjectGenerator geoDomainObjectGenerator = new GeoDomainObjectGenerator();

    @Override
    public void afterPropertiesSet() throws Exception {
        geoDomainObjectGenerator.setNcbiApiKey( ncbiApiKey );
        geoDomainObjectGenerator.setSeriesFamilySoftFetcher( buildSeriesFamilySoftFetcher() );
    }

    /**
     * Build the resilient series-family SOFT downloader (FTP → HTTPS → GEO on-demand generator).
     * NCBI has been deprecating anonymous FTP, so the legacy FTP-only fetcher fails on files that
     * are still served over HTTPS. Mirrors the wiring in {@code ExpressionExperimentGeoServiceImpl}:
     * same retry policy, download path, and shared FTP-client / file-lock infrastructure.
     */
    private GeoFetcher buildSeriesFamilySoftFetcher() {
        GeoFetcher fetcher = new GeoFetcher( new SimpleRetryPolicy( 5, 500, 1.5 ), geoSeriesDownloadPath );
        fetcher.setFtpClientFactory( ftpClientFactory );
        fetcher.setFileLockManager( fileLockManager );
        return fetcher;
    }

    @Override
    @Transactional
    public ArrayDesign addElements( ArrayDesign targetPlatform ) {

        if ( !targetPlatform.getCompositeSequences().isEmpty() ) {
            throw new IllegalArgumentException( "Only call this if you are filling in an empty platform" );
        }

        String geoAccession = targetPlatform.getExternalReferences().iterator().next().getAccession();
        Collection<? extends GeoData> platforms = geoDomainObjectGenerator.generate( geoAccession );
        if ( platforms.isEmpty() ) {
            throw new IllegalStateException( "No platform was generated for " + geoAccession );
        }

        /*
         * We do this to get a fresh instantiation of GeoConverter (prototype scope)
         */
        GeoConverter geoConverter = this.beanFactory.getBean( GeoConverter.class );

        geoDomainObjectGenerator.setProcessPlatformsOnly( true );

        geoConverter.setForceConvertElements( true );
        Collection<Identifiable> arrayDesigns = geoConverter.convert( platforms );

        Collection<CompositeSequence> els = ( ( ArrayDesign ) arrayDesigns.iterator().next() ).getCompositeSequences();

        for ( CompositeSequence cs : els ) {
            cs.setArrayDesign( targetPlatform );
            cs.setBiologicalCharacteristic(
                    genomePersister.persistBioSequence( cs.getBiologicalCharacteristic() ) );
        }

        GeoServiceImpl.log.info( "Adding " + els.size() + " elements to " + targetPlatform );

        targetPlatform.getCompositeSequences().addAll( els );

        arrayDesignService.update( targetPlatform );

        this.arrayDesignReportService.generateArrayDesignReport( targetPlatform.getId() );

        return targetPlatform;
    }

    /** See the 6-arg overload for why this is {@code Propagation.NEVER} and routes through {@link #self}. */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    @Nullable
    public Collection<?> fetchAndLoad( String geoAccession, boolean loadPlatformOnly, boolean doSampleMatching,
            boolean splitByPlatform ) {
        return self.fetchAndLoad( geoAccession, loadPlatformOnly, doSampleMatching, splitByPlatform, true, true );
    }

    /**
     * Given a GEO GSE or GDS (or GPL, but support might not be complete)
     * <ol>
     * <li>Check that it doesn't already exist in the system, filter samples</li>
     * <li>Download and parse GDS files and GSE file needed</li>
     * <li>Convert the GDS and GSE into a ExpressionExperiment (or just the ArrayDesigns)
     * <li>Load the resulting ExpressionExperiment and/or ArrayDesigns into Gemma</li>
     * </ol>
     */
    /**
     * 🛑 {@code Propagation.NEVER}: {@link GeoDomainObjectGenerator#generate} downloads and parses the
     * series' SOFT file over the network — 36 MB for one series the size of GSE1024, proportionally more
     * for a bigger one — and {@code hibernate.connection.handling_mode=DELAYED_ACQUISITION_AND_HOLD} means
     * a transaction open around that fetch pins a pooled connection for its entire duration without
     * issuing a statement. The blacklist/existence pre-checks above the fetch, and everything from
     * conversion through the persist below it, are unchanged — each already runs as its own transaction
     * (now reached through {@link #self}, since a self-invocation would not pass the proxy and this method
     * no longer carries one of its own) or, for the pre-checks, through the callee's own.
     */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    @Nullable
    public Collection<?> fetchAndLoad( String geoAccession, boolean loadPlatformOnly, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport ) {
        return self.fetchAndLoad( geoAccession, loadPlatformOnly, doSampleMatching, splitByPlatform, allowSuperSeriesImport,
                allowSubSeriesImport, GeoAssaySplitMode.AUTO );
    }

    /** See the 6-arg overload for why this is {@code Propagation.NEVER} and routes through {@link #self}. */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    @Nullable
    public Collection<?> fetchAndLoad( String geoAccession, boolean loadPlatformOnly, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport,
            GeoAssaySplitMode assaySplitMode ) {
        return self.fetchAndLoad( geoAccession, loadPlatformOnly, doSampleMatching, splitByPlatform, allowSuperSeriesImport,
                allowSubSeriesImport, assaySplitMode, Collections.emptySet() );
    }

    /** See the 6-arg overload for why this is {@code Propagation.NEVER} and routes through {@link #self}. */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    @Nullable
    public Collection<?> fetchAndLoad( String geoAccession, boolean loadPlatformOnly, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport,
            GeoAssaySplitMode assaySplitMode, Collection<String> additionalTaxa ) {

        if ( expressionExperimentService.isBlackListed( geoAccession ) ) {
            throw new IllegalArgumentException( "Entity with accession " + geoAccession + " is blacklisted" );
        }

        geoDomainObjectGenerator.setProcessPlatformsOnly( geoAccession.startsWith( "GPL" ) || loadPlatformOnly );
        geoDomainObjectGenerator.setDoSampleMatching( doSampleMatching && !splitByPlatform );

        Collection<DatabaseEntry> projectedAccessions = geoDomainObjectGenerator.getProjectedAccessions( geoAccession );
        this.checkForExisting( projectedAccessions );

        if ( loadPlatformOnly ) {
            // the network fetch: no transaction open while this runs
            Collection<? extends GeoData> platforms = geoDomainObjectGenerator.generate( geoAccession );
            if ( platforms.isEmpty() ) {
                GeoServiceImpl.log
                        .warn( "GeoService.fetchAndLoad( targetPlatformAcc, true, false, false, false );t no results" );
                return null;
            }
            return self.loadPlatforms( geoAccession, platforms );
        }

        // the network fetch: no transaction open while this runs
        Collection<? extends GeoData> parseResult = geoDomainObjectGenerator.generate( geoAccession );
        if ( parseResult.isEmpty() ) {
            GeoServiceImpl.log.warn( "Got no results" );
            return null;
        }
        GeoServiceImpl.log.debug( "Generated GEO domain objects for " + geoAccession );

        return self.convertAndPersist( parseResult, doSampleMatching, splitByPlatform, allowSuperSeriesImport, allowSubSeriesImport, assaySplitMode, additionalTaxa );
    }

    @Override
    @Transactional
    public Collection<ArrayDesign> loadPlatforms( String geoAccession, Collection<? extends GeoData> platforms ) {
        /*
         * We do this to get a fresh instantiation of GeoConverter (prototype scope)
         */
        GeoConverter geoConverter = this.beanFactory.getBean( GeoConverter.class );
        geoConverter.setForceConvertElements( true );

        for ( GeoData d : platforms ) {
            if ( d.getGeoAccession() != null && expressionExperimentService.isBlackListed( d.getGeoAccession() ) ) {
                throw new IllegalArgumentException(
                        "Entity with accession " + d.getGeoAccession() + " is blacklisted" );
            }
        }

        Collection<ArrayDesign> arrayDesigns = geoConverter.convert( platforms, ArrayDesign.class );
        // Persister-shrink S3: was persisterHelper.persist(arrayDesigns) into the
        // polymorphic ArrayDesign dispatch arm; now drive the typed bean directly.
        Collection<ArrayDesign> persistedAds = new ArrayList<>( arrayDesigns.size() );
        for ( ArrayDesign ad : arrayDesigns ) {
            persistedAds.add( arrayDesignPersister.persistArrayDesign( ad ) );
        }
        return persistedAds;
    }

    @Override
    @Transactional
    @Nullable
    public Collection<?> convertAndPersist( Collection<? extends GeoData> parseResult, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport ) {
        return self.convertAndPersist( parseResult, doSampleMatching, splitByPlatform, allowSuperSeriesImport,
                allowSubSeriesImport, GeoAssaySplitMode.AUTO );
    }

    @Override
    @Transactional
    @Nullable
    public Collection<?> convertAndPersist( Collection<? extends GeoData> parseResult, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport,
            GeoAssaySplitMode assaySplitMode ) {
        return self.convertAndPersist( parseResult, doSampleMatching, splitByPlatform, allowSuperSeriesImport,
                allowSubSeriesImport, assaySplitMode, Collections.emptySet() );
    }

    @Override
    @Transactional
    @Nullable
    public Collection<?> convertAndPersist( Collection<? extends GeoData> parseResult, boolean doSampleMatching,
            boolean splitByPlatform, boolean allowSuperSeriesImport, boolean allowSubSeriesImport,
            GeoAssaySplitMode assaySplitMode, Collection<String> additionalTaxa ) {
        /*
         * We do this to get a fresh instantiation of GeoConverter (prototype scope)
         */
        GeoConverter geoConverter = this.beanFactory.getBean( GeoConverter.class );

        Object obj = parseResult.iterator().next();
        if ( !( obj instanceof GeoSeries ) ) {
            throw new RuntimeException(
                    "Got a " + obj.getClass().getName() + " instead of a " + GeoSeries.class.getName()
                            + " (you may need to load platforms only)." );
        }

        GeoSeries series = ( GeoSeries ) obj;
        String seriesAccession = series.getGeoAccession();

        if ( series.isSuperSeries() ) {
            if ( allowSuperSeriesImport ) {
                GeoServiceImpl.log.info( " ========= SuperSeries Detected! =========" );
                GeoServiceImpl.log
                        .info( "Please make sure you want to import this as a superseries and not the individual subseries" );
            } else {
                throw new IllegalStateException(
                        "SuperSeries detected, set 'allowSuperSeriesImport' to 'true' to allow this dataset to load" );
            }
        }

        if ( series.isSubSeries() ) {
            if ( allowSubSeriesImport ) {
                GeoServiceImpl.log.info( " ========= Subseries Detected! =========" );
                GeoServiceImpl.log
                        .info( "Please make sure you want to import this as a subseries and not the superseries" );
            } else {
                throw new IllegalStateException(
                        "SubSeries detected, set 'allowSubSeriesImport' to 'true' to allow this dataset to load" );
            }
        }

        this.confirmPlatformUniqueness( series, doSampleMatching && !splitByPlatform );

        ArrayDesignsForExperimentCache c = new ArrayDesignsForExperimentCache();

        this.matchToExistingPlatforms( geoConverter, series, c );

        this.checkForSupportedTaxa( series, additionalTaxa );
        this.checkForExistingBioProject( series );
        this.checkSamplesAreNew( series );

        this.getSubSeriesInformation( series );

        geoConverter.clear();
        geoConverter.setSplitByPlatform( splitByPlatform );
        geoConverter.setAssaySplitMode( assaySplitMode );

        Collection<ExpressionExperiment> result = geoConverter.convert( series );

        result = this.check( result, geoConverter.getAssaySplitAccessions() );

        this.getPubMedInfo( result );

        GeoServiceImpl.log.debug( "Converted " + seriesAccession );
        assert eeWriteService != null;

        // One harvest timestamp for the whole import, so sibling experiments from a split series agree
        // on when Gemma read the source. This is our clock; GEO's own dates ride separately.
        Date harvestedAt = new Date();
        // A series that converts to more than one experiment has been split, so each one holds only a
        // subset of the series' samples.
        boolean split = result.size() > 1;

        Collection<ExpressionExperiment> persistedResult = new HashSet<>();
        for ( ExpressionExperiment ee : result ) {
            c = expressionExperimentPrePersistService.prepare( ee, c );
            ee = eeWriteService.create( ee, c );
            persistedResult.add( ee );
            GeoServiceImpl.log.debug( "Persisted " + seriesAccession );
            this.storeSourceMetadata( ee, series, split, harvestedAt );
            this.recordGeoPublicationProvenance( ee );
        }
        this.updateReports( persistedResult );

        return persistedResult;
    }

    /**
     * Store the verbatim upstream metadata document on a freshly persisted experiment.
     * <p>
     * This runs AFTER {@code create} because {@code experimentId} is part of the document and does not
     * exist until the row is saved. The sample list is narrowed to this experiment's own GSM
     * accessions: when a series is split, siblings share accession, title, summary and overall design,
     * so serializing the series wholesale would give each one the other's samples with nothing in the
     * document revealing it.
     * <p>
     * Never fails the import. The payload is a rebuildable cache of what GEO said; losing it costs a
     * re-harvest, whereas failing here would cost the entire ingest.
     */
    /**
     * Record where a freshly imported experiment's publications came from.
     *
     * <p>The links are set by {@link GeoConverterImpl#convertPubMedIds} straight from the series'
     * {@code !Series_pubmed_id} values — the first becomes the primary, the rest other-relevant — and
     * until now that provenance was lost the moment the experiment was persisted. Stating it here
     * gives a later curator something to disagree with, and gives the rank rule something to compare
     * against: a link recorded as GEO's can be overruled by a curator, whereas a link with no recorded
     * authority at all is just a number in a column.</p>
     *
     * <p>Best-effort, like {@link #storeSourceMetadata}: an import that succeeded is not failed
     * because the provenance note did not land.</p>
     */
    private void recordGeoPublicationProvenance( ExpressionExperiment ee ) {
        String geoAccession = ee.getAccession() != null ? ee.getAccession().getAccession() : ee.getShortName();
        try {
            if ( ee.getPrimaryPublication() != null ) {
                publicationAssociationService.assertAccepted( ee,
                        geoSubmitterLinkAssertion( ee.getPrimaryPublication(), geoAccession ),
                        PublicationAssociationRole.PRIMARY );
            }
            for ( BibliographicReference other : ee.getOtherRelevantPublications() ) {
                publicationAssociationService.assertAccepted( ee,
                        geoSubmitterLinkAssertion( other, geoAccession ),
                        PublicationAssociationRole.OTHER_RELEVANT );
            }
        } catch ( Exception e ) {
            GeoServiceImpl.log.warn( "Failed to record publication provenance for " + ee.getShortName()
                    + "; the import and its publication links are unaffected.", e );
        }
    }

    /**
     * The claim GEO's own cross-link amounts to: the submitter said so in the series record.
     * {@link GOEvidenceCode#TAS} rather than {@link GOEvidenceCode#IEA} because there is a traceable
     * statement behind it — it is just not one anybody checked.
     */
    private PublicationAssertion geoSubmitterLinkAssertion( BibliographicReference ref, @Nullable String geoAccession ) {
        return new PublicationAssertion( ref, PublicationAssociationSource.GEO_SUBMITTER_LINK,
                "GEO !Series_pubmed_id" + ( geoAccession != null ? " on " + geoAccession : "" )
                        + ", as written by the submitter; not independently checked against the paper.",
                null, GOEvidenceCode.TAS, null, null );
    }

    /**
     * Best-effort store at import time: a failure is logged and the import carries on.
     */
    private void storeSourceMetadata( ExpressionExperiment ee, GeoSeries series, boolean split, Date harvestedAt ) {
        try {
            writeSourceMetadata( ee, series, split, harvestedAt );
        } catch ( Exception e ) {
            GeoServiceImpl.log.warn( "Failed to store source metadata for " + ee.getShortName()
                    + "; the import is unaffected and the document can be rebuilt from GEO.", e );
        }
    }

    /**
     * @return false when the builder produced no document, in which case nothing was written
     */
    private boolean writeSourceMetadata( ExpressionExperiment ee, @Nullable GeoSeries series, boolean split, Date harvestedAt ) {
        Set<String> sampleAccessions = new HashSet<>();
        for ( BioAssay ba : ee.getBioAssays() ) {
            if ( ba.getAccession() != null && ba.getAccession().getAccession() != null ) {
                sampleAccessions.add( ba.getAccession().getAccession() );
            }
        }
        GeoSourceMetadataBuilder.ExperimentIdentity identity = new GeoSourceMetadataBuilder.ExperimentIdentity(
                ee.getShortName(), ee.getId(), split,
                sampleAccessions.isEmpty() ? null : sampleAccessions );
        String document = sourceMetadataBuilder.build( series, identity, harvestedAt );
        if ( document == null ) {
            return false;
        }
        ee.setSourceMetadata( document );
        ee.setSourceMetadataSchemaVersion( GeoSourceMetadataBuilder.SCHEMA_VERSION );
        expressionExperimentService.update( ee );
        return true;
    }

    @Override
    @Transactional
    public void updateFromGEO( String geoAccession, GeoUpdateConfig geoUpdateConfig ) {
        // load the experiment locally and complain if it doesn't exist. Note: might be split into parts in Gemma, in which case we do all.
        Collection<ExpressionExperiment> ees = this.expressionExperimentService.findByAccession( geoAccession );

        if ( ees.isEmpty() ) {
            throw new IllegalArgumentException( "No experiment with accession " + geoAccession + " found in Gemma" );
        } else {
            log.info( "Updating " + ees.size() + " experiments from accession " + geoAccession );
        }

        GeoRefetch refetch = fetchFromGEO( geoAccession, geoUpdateConfig );

        // multi-species automatically split by Gemma at conversion stage so we may have >1
        for ( ExpressionExperiment freshFromGEO : refetch.experiments ) {
            // multi-species automatically split by Gemma at conversion stage so we may have >1
            for ( ExpressionExperiment ee : ees ) { // because it could be a split by us.
                updateFromGEO( ee, geoAccession, freshFromGEO, geoUpdateConfig );
            }
        }
        if ( geoUpdateConfig.sourceMetadata ) {
            for ( ExpressionExperiment ee : ees ) {
                refreshSourceMetadata( ee, refetch.series );
            }
        }
    }

    @Override
    public void updateFromGEO( ExpressionExperiment ee, GeoUpdateConfig geoUpdateConfig ) {
        Assert.isTrue( ee.getAccession() != null
                        && ee.getAccession().getExternalDatabase().getName().equals( ExternalDatabases.GEO ),
                "This method is only for GEO experiments" );

        String geoAccession = ee.getAccession().getAccession();
        GeoRefetch refetch = fetchFromGEO( geoAccession, geoUpdateConfig );

        for ( ExpressionExperiment freshFromGEO : refetch.experiments ) {
            updateFromGEO( ee, geoAccession, freshFromGEO, geoUpdateConfig );
        }
        if ( geoUpdateConfig.sourceMetadata ) {
            refreshSourceMetadata( ee, refetch.series );
        }
    }

    /**
     * Store (or replace) the source metadata document for one experiment from a series just parsed.
     * <p>
     * Split-ness is DERIVED rather than passed: at import the caller knows whether it is splitting,
     * but a backfill only has the result, and the result says it — an experiment holding fewer of
     * the series' samples than the series has IS a split of it. Getting this wrong only mislabels
     * the {@code isSplitSubseries} flag, but the sample list it travels with would then describe a
     * whole series while claiming to be one part of it.
     */
    private void refreshSourceMetadata( ExpressionExperiment ee, @Nullable GeoSeries series ) {
        ExpressionExperiment thawed = expressionExperimentService.thawLite( ee );
        // Not the import path's best-effort store: storing this document is all a refresh asked for, so
        // a failure propagates and a missing document is an error. Swallowed, the backfill CLI recorded
        // "Stored the GEO source metadata document." for experiments where nothing was written.
        if ( !writeSourceMetadata( thawed, series, isSplitOfItsSeries( thawed ), new Date() ) ) {
            throw new IllegalStateException( "No source metadata document could be built for " + thawed.getShortName()
                    + ( series == null ? ": GEO returned no series" : "" ) + "; nothing was stored." );
        }
    }

    /**
     * Whether this experiment is one of several Gemma made from one GEO series.
     * <p>
     * 🛑 NOT "does it hold fewer samples than the series". That was the first version and it is a
     * different question: GSE8919 is one experiment holding 193 of its series' 200 samples, was
     * never split, and was flagged as a sub-series on production because of it. Samples get dropped
     * for reasons that have nothing to do with splitting.
     * <p>
     * The import path asks the real question — the conversion produced more than one experiment
     * from the series — and a refresh has to ask the same one of the database, or the same
     * experiment carries a different flag depending on which path last wrote its document.
     */
    private boolean isSplitOfItsSeries( ExpressionExperiment ee ) {
        if ( ee.getAccession() == null || ee.getAccession().getAccession() == null ) {
            return false;
        }
        return expressionExperimentService.findByAccession( ee.getAccession().getAccession() ).size() > 1;
    }

    /**
     * Whether this refetch is only being asked for the source metadata document.
     * <p>
     * The other three flags all write GEO's opinion into Gemma's own fields, and each of them needs
     * the converted experiment; {@code sourceMetadata} needs only the parsed series. Adding a flag
     * to {@link GeoUpdateConfig} without adding it here would quietly take the metadata-only path
     * for a caller that asked for more, so this reads every field rather than a stored count.
     */
    private boolean isSourceMetadataOnly( GeoUpdateConfig geoUpdateConfig ) {
        return geoUpdateConfig.sourceMetadata
                && !geoUpdateConfig.experimentTags
                && !geoUpdateConfig.sampleCharacteristics
                && !geoUpdateConfig.publications;
    }

    /**
     * What one refetch produced: the parsed series and the experiments converted from it.
     * <p>
     * The series used to be dropped on the floor here. It is the only thing that can build a source
     * metadata document, so a refetch that discards it cannot record what GEO said even though it
     * just read it.
     */
    private static class GeoRefetch {
        private final GeoSeries series;
        private final Collection<ExpressionExperiment> experiments;

        private GeoRefetch( GeoSeries series, Collection<ExpressionExperiment> experiments ) {
            this.series = series;
            this.experiments = experiments;
        }
    }

    private GeoRefetch fetchFromGEO( String geoAccession, GeoUpdateConfig geoUpdateConfig ) {
        // other complications arise if this is a multiplatform data set that was switched/merged etc, but we will take the data for the corresponding GSMs.

        if ( isSourceMetadataOnly( geoUpdateConfig ) ) {
            // Nothing downstream reads an ExpressionExperiment on this path: the document is built
            // from the parsed series alone. Converting anyway meant downloading the family SOFT file
            // -- platform table and every sample's data table, 36 MB for GSE1024 -- and then building
            // an experiment to discard it. The metadata-only records are two orders of magnitude
            // smaller and the conversion is the only thing that needed the platform.
            return new GeoRefetch( geoDomainObjectGenerator.generateSeriesMetadataOnly( geoAccession ),
                    Collections.emptyList() );
        }

        // fetch the experiment from GEO
        GeoConverter geoConverter = ( GeoConverter ) this.beanFactory.getBean( "geoConverter" );

        Collection<? extends GeoData> parseResult = geoDomainObjectGenerator.generate( geoAccession );
        Object obj = parseResult.iterator().next();
        GeoSeries series = ( GeoSeries ) obj;
        Collection<ExpressionExperiment> result = geoConverter.convert( series, true );

        /*
         * We're never splitting by platform, so we should have only one result.
         */
        if ( result.isEmpty() ) {
            throw new IllegalStateException( "No result from fetching and conversion of " + geoAccession );
        } else {
            log.info( "Got " + result.size() + " experiments from GEO for " + geoAccession );
        }

        if ( geoUpdateConfig.publications ) {
            this.getPubMedInfo( result );
        }

        return new GeoRefetch( series, result );
    }

    /**
     * update the experiment in Gemma:
     * 1) experiment-level tags
     * 2) publication
     * 3) BioMaterial Characteristics (mostly for backporting)
     * 4) Original platform (this is for backporting, and may be removed in the future)
     */
    private void updateFromGEO( ExpressionExperiment ee, String geoAccession, ExpressionExperiment freshFromGEO, GeoUpdateConfig geoUpdateConfig ) {
        /*
         * If we have more than one result from GEO due to species-splitting,
         * then we could try to match to the existing one instead of looping over all the ones in Gemma,
         * but it doesn't really matter, the loop over bioassays won't do anything for the mismatched one.
         */

        int numNewCharacteristics = 0;
        boolean pubUpdate = false;

        ee = expressionExperimentService.thawLite( ee );

        if ( geoUpdateConfig.experimentTags ) {
            // EE tags are often manually curated, so we don't want to overwrite them: add only what is
            // not already there.
            // 🛑 The dedup is an explicit sameTag scan rather than Set.add's equals. Two reasons: the
            // stored tags are persistent and the fresh ones transient, which is the mixed-collection
            // hashCode trap, and Statement.equals returns false against a plain Characteristic — so once
            // experiment tags are statements, an equals-based add would re-add every tag that is already
            // there. sameTag compares content and is blind to both.
            for ( Characteristic newEeTag : freshFromGEO.getCharacteristics() ) {
                boolean present = false;
                for ( Characteristic existing : ee.getCharacteristics() ) {
                    if ( CharacteristicUtils.sameTag( existing, newEeTag ) ) {
                        present = true;
                        break;
                    }
                }
                if ( !present && ee.getCharacteristics().add( newEeTag ) ) {
                    log.info( "Found a new experiment-level tag for " + geoAccession + ": " + newEeTag );
                    numNewCharacteristics++;
                }
            }
        }

        if ( geoUpdateConfig.publications ) {
            BibliographicReference primaryPublication = freshFromGEO.getPrimaryPublication();
            if ( ee.getPrimaryPublication() == null && primaryPublication != null ) {
                primaryPublication = bibliographicReferenceService.findOrCreate( primaryPublication );
                // GEO's !Series_pubmed_id is usually right and occasionally is the wrong one of the
                // submitter's own papers. When a curator has already read both and ruled this one out,
                // taking it here is how the correction gets silently undone on the next refresh — so
                // ask first. A rejection by an authority GEO does not outrank stands.
                PublicationAssociation blocked = publicationAssociationService.findBlockingRejection(
                        ee, primaryPublication, PublicationAssociationSource.GEO_SUBMITTER_LINK );
                if ( blocked != null ) {
                    log.info( "Leaving " + geoAccession + " without a primary publication: GEO links "
                            + primaryPublication.getPubAccession() + ", which was rejected by "
                            + blocked.getSource().getDbValue() + " on " + blocked.getAssertedAt()
                            + ( blocked.getEvidence() != null ? " — " + blocked.getEvidence() : "" ) );
                } else {
                    log.info( "Found new primary publication for " + geoAccession + ": " + primaryPublication.getPubAccession() );
                    ee.setPrimaryPublication( primaryPublication ); // persist first?
                    publicationAssociationService.assertAccepted( ee,
                            geoSubmitterLinkAssertion( primaryPublication, geoAccession ),
                            PublicationAssociationRole.PRIMARY );
                    pubUpdate = true;
                }
            }
        }

        if ( geoUpdateConfig.sampleCharacteristics ) {
            // make map of characteristics by GSM ID for bioassays
            Map<String, BioAssay> freshBAsByGSM = new HashMap<>();
            for ( BioAssay ba : freshFromGEO.getBioAssays() ) {
                // this BA is from GEO, it must have an accession
                freshBAsByGSM.put( requireNonNull( ba.getAccession() ).getAccession(), ba );
            }

            for ( BioAssay ba : ee.getBioAssays() ) {
                // this BA is from Gemma, it might lack an accession (although very unlikely!)
                if ( ba.getAccession() == null || !ba.getAccession().getExternalDatabase().getName().equals( ExternalDatabases.GEO ) ) {
                    log.warn( ba + " does not have a GEO accession, ignoring." );
                    continue;
                }
                String gsmID = ba.getAccession().getAccession();

                BioMaterial bm = ba.getSampleUsed();

                if ( !freshBAsByGSM.containsKey( gsmID ) ) { // sanity check ...
                    // suppress this warning, because if we split up front, then this is expected.
                    //log.warn( "GEO didn't have " + gsmID + " associated with " + ee );
                    continue;
                }

                // fill in the original platform, if we need to.
                ArrayDesign arrayDesignUsed = freshBAsByGSM.get( gsmID ).getArrayDesignUsed();
                if ( ba.getOriginalPlatform() == null ) {
                    ArrayDesign ad = arrayDesignService.findByShortName( arrayDesignUsed.getShortName() );
                    if ( ad != null ) {
                        log.info( "Updating original platform for " + gsmID + " in " + ee.getShortName() + " = " + arrayDesignUsed );
                        ba.setOriginalPlatform( ad );
                        bioAssayService.update( ba );
                    } else {
                        log.warn( "Could not update original platform for " + gsmID + " in " + ee.getShortName() + ", it was not in the system: " + arrayDesignUsed );
                    }
                }

                /*
                 delete the old characteristics and start over. Trying to match them up will often fail, and adding them instead of deleting them just creats a mess.
                 */
                Set<Characteristic> bmchars = bm.getCharacteristics();
                int numOldChars = bmchars.size();
                // Copied before the clear: remove() used to be handed the set after clear() had emptied
                // it, so it deleted nothing. The mapping has no orphan removal, so the replaced rows
                // stayed in CHARACTERISTIC with their biomaterial link nulled.
                List<Characteristic> oldChars = new ArrayList<>( bmchars );
                bmchars.clear();
                characteristicService.remove( oldChars );
                Collection<Characteristic> freshCharacteristics = freshBAsByGSM.get( gsmID ).getSampleUsed().getCharacteristics();
                if ( log.isDebugEnabled() )
                    log.debug( "Found " + freshCharacteristics.size() + " characteristics for " + gsmID + " replacing " + numOldChars + " old ones ..." );
                bmchars.addAll( freshCharacteristics );
                numNewCharacteristics += freshCharacteristics.size();
                bioMaterialService.update( bm );
            }
        }

        if ( numNewCharacteristics > 0 || pubUpdate ) {
            expressionExperimentService.update( ee );
            log.info( ee.getShortName() + " updated from GEO" );
        } else {
            // that's okay but probably shouldn't do anything
            log.debug( "No new characteristics for " + ee );
        }
        // Audit emission gated by @AuditedConditional's when= predicate on the helper -- a no-op call (both args zero/false) writes no audit row, mirroring the legacy guard.
        geoUpdateAuditService.recordGeoUpdate( ee, numNewCharacteristics, pubUpdate );
    }

    /** See {@link #fetchAndLoad} for why this is {@code Propagation.NEVER} and routes through {@link #self}. */
    @Override
    @Transactional(propagation = Propagation.NEVER)
    public Collection<?> loadFromSoftFile( String accession, String softFile, boolean loadPlatformOnly, boolean doSampleMatching, boolean splitByPlatform ) {
        File f = new File( softFile );
        this.geoDomainObjectGenerator = new GeoDomainObjectGeneratorLocal( f.getParent() );
        this.geoDomainObjectGenerator.setNcbiApiKey( ncbiApiKey );
        return self.fetchAndLoad( accession, loadPlatformOnly, doSampleMatching, splitByPlatform );
    }

    /**
     * @param assaySplitAccessions accessions of the experiments that are one assay type of a split series; they are
     *                             loaded whatever their size so that no part of the series is lost
     */
    private Collection<ExpressionExperiment> check( Collection<ExpressionExperiment> result, Collection<String> assaySplitAccessions ) {
        if ( result.size() < 2 ) {
            for ( ExpressionExperiment expressionExperiment : result ) {
                this.check( expressionExperiment, assaySplitAccessions.contains( expressionExperiment.getShortName() ) );
            }
            return result;
        }
        // A split series: a part with too few samples is left out, and the series fails only if none is left.
        Collection<ExpressionExperiment> kept = new ArrayList<>( result.size() );
        IllegalStateException firstFailure = null;
        for ( ExpressionExperiment expressionExperiment : result ) {
            try {
                this.check( expressionExperiment, assaySplitAccessions.contains( expressionExperiment.getShortName() ) );
                kept.add( expressionExperiment );
            } catch ( IllegalStateException e ) {
                if ( firstFailure == null ) {
                    firstFailure = e;
                }
                log.warn( "Leaving out a part of the split series: " + e.getMessage() );
            }
        }
        if ( kept.isEmpty() ) {
            throw firstFailure;
        }
        return kept;
    }

    private void check( ExpressionExperiment ee, boolean assaySplitPart ) {
        if ( ee.getBioAssays().isEmpty() ) {
            throw new IllegalStateException( "Experiment has no bioassays " + ee.getShortName() );
        }

        if ( !assaySplitPart && ee.getBioAssays().size() < minimumSampleCountToLoad ) {
            throw new IllegalStateException( "Experiment has too few bioassays "
                    + ee.getShortName() + ", has " + ee.getBioAssays().size() + ", minimum is  " + minimumSampleCountToLoad );
        }

        if ( ee.getRawExpressionDataVectors().isEmpty() ) {
            /*
             * This is okay if the platform is MPSS or Exon arrays for which we load data later.
             */
            GeoServiceImpl.log.warn( "Experiment has no data vectors (this might be expected): " + ee.getShortName() );
        }

    }

    private void checkForExisting( @Nullable Collection<DatabaseEntry> projectedAccessions ) {
        if ( projectedAccessions == null || projectedAccessions.isEmpty() ) {
            return; // that's okay, it might have been a GPL.
        }
        for ( DatabaseEntry entry : projectedAccessions ) {
            Collection<ExpressionExperiment> existing = expressionExperimentService.findByAccession( entry );
            if ( !existing.isEmpty() ) {
                String message = "There is already an expression experiment that matches " + entry.getAccession();
                GeoServiceImpl.log.info( message );
                throw new AlreadyExistsInSystemException( message, existing );
            }
        }
    }

    /**
     * A study loaded from SRA is known by its BioProject, which GEO lists among the series relations.
     */
    private void checkForExistingBioProject( GeoSeries series ) {
        for ( String value : series.getRelations().values().stream().flatMap( Collection::stream ).collect( Collectors.toList() ) ) {
            Matcher m = BIOPROJECT_ACCESSION.matcher( value );
            if ( m.find() ) {
                DatabaseEntry entry = DatabaseEntry.Factory.newInstance( m.group(),
                        ExternalDatabase.Factory.newInstance( ExternalDatabases.BIOPROJECT, DatabaseType.EXPRESSION ) );
                this.checkForExisting( Collections.singleton( entry ) );
            }
        }
    }

    private void checkForSupportedTaxa( GeoSeries series, Collection<String> additionalTaxa ) {
        Collection<GeoSample> toSkip = new HashSet<>();
        Collection<String> unsupportedTaxa = new HashSet<>();
        Set<String> allowed = new HashSet<>();
        for ( String t : StringUtils.split( defaultTaxa, ',' ) ) {
            allowed.add( t.trim().toLowerCase( Locale.ROOT ) );
        }
        for ( String t : additionalTaxa ) {
            allowed.add( t.trim().toLowerCase( Locale.ROOT ) );
        }

        for ( GeoSample sample : series.getSamples() ) {

            // the GEO sample organism is the binomial e.g. Mus musculus, hopefully this is consistent
            if ( sample.getOrganism() == null || !allowed.contains( sample.getOrganism().trim().toLowerCase( Locale.ROOT ) )
                    || taxonService.findByScientificName( sample.getOrganism() ) == null ) {
                toSkip.add( sample );
                unsupportedTaxa.add( sample.getOrganism() );
            }

        }

        for ( GeoSample gs : toSkip ) {
            series.getSamples().remove( gs );
            if ( series.getSampleCorrespondence() != null ) {
                series.getSampleCorrespondence().removeSample( gs.getGeoAccession() );
            }
        }

        for ( GeoDataset gds : series.getDataSets() ) {
            for ( GeoSubset gSub : gds.getSubsets() ) {
                for ( GeoSample gs : toSkip ) {
                    gSub.getSamples().remove( gs );
                }
            }
        }

        if ( series.getSamples().isEmpty() ) {
            throw new IllegalStateException(
                    "Dataset is for unsupported taxa (" + StringUtils.join( unsupportedTaxa, ";" ) + ")" + series );
        }

        if ( series.getSamples().size() < minimumSampleCountToLoad ) {
            throw new IllegalStateException(
                    "After removing samples from unsupported taxa, this data set is too small to load: " + series
                            .getSamples().size() + " left (removed " + toSkip.size() + ")" );
        }

        if ( !toSkip.isEmpty() ) {
            GeoServiceImpl.log.info( "Found " + toSkip.size()
                    + " samples from unsupported taxa: " + StringUtils.join( unsupportedTaxa, "; " ) );
            GeoServiceImpl.log
                    .info( "Series now contains " + series.getSamples().size() );
        }

    }

    /**
     * Another common case, typified by samples in GSE3193. We must confirm that all samples included in the data set
     * are not included in other data sets. In GEO this primarily occurs in 'superseries' that combine other series.
     */
    private void checkSamplesAreNew( GeoSeries series ) {
        Collection<GeoSample> toSkip = new HashSet<>();

        for ( GeoSample sample : series.getSamples() ) {
            if ( sample.getGeoAccession() == null ) {
                log.warn( "Ignoring sample without GEO accession in " + series );
                continue;
            }
            if ( !sample.appearsInMultipleSeries() ) {
                // nothing to worry about: if this series is not loaded, then we're guaranteed to be new.
                continue;
            }

            Collection<BioAssay> existingBioAssays = bioAssayService.findByAccession( sample.getGeoAccession() );
            for ( BioAssay ba : existingBioAssays ) {
                DatabaseEntry acc = ba.getAccession();
                if ( acc == null )
                    continue;

                String sampleId = sample.getGeoAccession();
                String existingAcc = acc.getAccession();
                if ( existingAcc.equals( sampleId ) && acc.getExternalDatabase().getName()
                        .equals( ExternalDatabases.GEO ) ) {
                    GeoServiceImpl.log
                            .debug( sampleId + " appears in an expression experiment already in the system, skipping" );
                    toSkip.add( sample );
                }
            }
        }

        if ( !toSkip.isEmpty() ) {
            GeoServiceImpl.log.info( "Found " + toSkip.size()
                    + " samples that are already in the system; they will be removed from the new set (example: "
                    + toSkip.iterator().next().getGeoAccession() + ")" );
        }

        for ( GeoSample gs : toSkip ) {
            series.getSamples().remove( gs );
            if ( series.getSampleCorrespondence() != null ) {
                series.getSampleCorrespondence().removeSample( gs.getGeoAccession() );
            }
        }

        for ( GeoDataset gds : series.getDataSets() ) {
            for ( GeoSubset gSub : gds.getSubsets() ) {
                for ( GeoSample gs : toSkip ) {
                    gSub.getSamples().remove( gs );
                }
            }
        }

        // update the description, so we keep some kind of record.
        if ( !toSkip.isEmpty() ) {
            series.addToSummaries( String.format( "Note: %d samples from this series, which appear in other Expression Experiments in Gemma, were not imported from the GEO source. The following samples were removed: %s",
                    toSkip.size(), StringUtils.join( toSkip, "," ) ) );
        }

        if ( series.getSamples().isEmpty() ) {
            throw new AlreadyExistsInSystemException(
                    "All the samples in " + series + " are in the system already (in other ExpressionExperiments)" );
        }

        if ( series.getSamples().size() < 2 /* we don't really have a lower limit set anywhere else */ ) {
            throw new IllegalStateException(
                    "After removing samples already in the system, this data set is too small to load: " + series
                            .getSamples().size() + " left (removed " + toSkip.size() + ")" );
        }

        GeoServiceImpl.log
                .info( "Series now contains " + series.getSamples().size() + " (removed " + toSkip.size() + ")" );

    }

    /**
     * @param  datasets all of which must use the same platform.
     * @return one data set, which contains all the samples and subsets.
     */
    private GeoDataset combineDatasets( Collection<GeoDataset> datasets ) {
        if ( datasets.size() == 1 )
            return datasets.iterator().next();

        // defensive programming
        GeoPlatform lastPlatform = null;
        for ( GeoDataset dataset : datasets ) {
            GeoPlatform platform = dataset.getPlatform();
            if ( lastPlatform != null ) {
                if ( !platform.equals( lastPlatform ) ) {
                    throw new IllegalArgumentException( "All datasets to be collapsed must use the same platform" );
                }
            }
            lastPlatform = platform;
        }

        // arbitrarily use the first.
        GeoDataset result = datasets.iterator().next();
        for ( GeoDataset dataset : datasets ) {
            if ( dataset.equals( result ) )
                continue;
            assert dataset.getPlatform().equals( lastPlatform );
            GeoServiceImpl.log
                    .info( "Collapsing " + dataset + " into " + result + " Platform=" + dataset.getPlatform() );
            result.setDescription(
                    result.getDescription() + " Note: this dataset " + "includes the samples from " + dataset );
            result.getSubsets().addAll( dataset.getSubsets() );
            result.setNumSamples( result.getNumSamples() + dataset.getNumSamples() );
            result.getColumnNames().addAll( dataset.getColumnNames() );
            result.getColumnDescriptions().addAll( dataset.getColumnDescriptions() );
        }

        return result;
    }

    /**
     * Check if all the data sets are on different platforms. This is a rare case in GEO (example: GSE18). When it
     * happens we merge the datasets.
     */
    private void confirmPlatformUniqueness( GeoSeries series, boolean doSampleMatching ) {
        Set<GeoPlatform> platforms = this.getPlatforms( series );
        if ( platforms.size() == series.getDataSets().size() ) {
            return;
        }
        Collection<GeoDataset> collapsed = this.potentiallyCombineDatasets( series.getDataSets() );
        series.setDataSets( collapsed );
        DatasetCombiner combiner = new DatasetCombiner( doSampleMatching );
        GeoSampleCorrespondence corr = combiner.findGSECorrespondence( series );
        series.setSampleCorrespondence( corr );
    }

    /**
     * Build the map between the existing probe names and the ones in gemma. The information is stored in the
     * GeoPlatform object
     */
    private void fillExistingProbeNameMap( GeoPlatform pl, String columnWithGemmaNames, String columnWithGeoNames ) {

        assert StringUtils.isNotBlank( columnWithGemmaNames );
        assert StringUtils.isNotBlank( columnWithGeoNames );

        List<String> gemmaNames = pl.getColumnData( columnWithGemmaNames );
        if ( gemmaNames == null ) {
            // only if we are not loading the data here.
            GeoServiceImpl.log.warn( "Not associating data from GEO for this platform." );
            return;
        }
        List<String> geoNames = pl.getColumnData( columnWithGeoNames );
        assert gemmaNames.size() == geoNames.size();
        GeoServiceImpl.log.debug( "Matching up " + geoNames.size() + " probe names" );
        for ( int i = 0; i < gemmaNames.size(); i++ ) {
            String gemmaName = gemmaNames.get( i );
            String geoName = geoNames.get( i );
            if ( GeoServiceImpl.log.isDebugEnabled() )
                GeoServiceImpl.log.debug( "GEO name:" + geoName + "; name to be used for Gemma:" + gemmaName );
            pl.getProbeNamesInGemma().put( geoName, gemmaName );
        }
    }

    /**
     * If the names in Gemma are not the same as the ID in GEO, we have to switch the new data over. This only works if
     * the new names are given in another column in the GEO data. It also happens that sometimes some names in Gemma
     * match multiple columns in GEO (for example, blank spots). We need to find the column with the unique match.
     * The default column is 'ID' as per GEO specifications. We always use this unless the platform probes have been
     * renamed (which we don't do routinely, any more; this was a practice in response to an annoying feature of GEO).
     */
    private void getGemmaIDColumnNameInGEO( GeoPlatform rawGEOPlatform, Map<CompositeSequence, BioSequence> m,
            String columnWithGeoNames ) {

        /*
         * This can happen if there is a corrupt version of the array design in the system -- can occur in tests for
         * example.
         */
        if ( m.isEmpty() ) {
            // use the same column name.
            GeoServiceImpl.log.warn( "Array design had no probes (corrupt or test?" );
            this.fillExistingProbeNameMap( rawGEOPlatform, columnWithGeoNames, columnWithGeoNames );
            return;
        }

        Map<String, Integer> countMatches = new HashMap<>();
        for ( String geoColName : rawGEOPlatform.getColumnNames() ) {
            List<String> columnData = rawGEOPlatform.getColumnData( geoColName );

            if ( columnData == null ) {
                GeoServiceImpl.log.warn( "No column data for " + geoColName ); // ok
                continue;
            }

            /*
             * Never bother with columns like "COL" or "ROW" as these are positions.
             */
            if ( geoColName.equalsIgnoreCase( "ROW" ) || geoColName.equalsIgnoreCase( "COL" ) ) {
                continue;
            }

            // figure out the best column;if not ID, then usually NAME or SPOT_ID etc
            Set<String> colDataSet = new HashSet<>( columnData );

            int numMatchesInColumn = 0;
            for ( CompositeSequence cs : m.keySet() ) {
                String gemmaProbeName = cs.getName();
                if ( colDataSet.contains( gemmaProbeName ) ) {
                    numMatchesInColumn++;
                }
            }

            if ( numMatchesInColumn == m.size() ) {
                GeoServiceImpl.log.info( "Exact Gemma probe names were found in GEO column=" + geoColName );
                this.fillExistingProbeNameMap( rawGEOPlatform, geoColName, columnWithGeoNames );
                return;
            }

            countMatches.put( geoColName, numMatchesInColumn );
        }

        String bestCol = "";
        int bestMatchSize = 0;
        for ( Map.Entry<String, Integer> cmEntry : countMatches.entrySet() ) {
            if ( cmEntry.getValue() > bestMatchSize ) {
                bestMatchSize = cmEntry.getValue();
                bestCol = cmEntry.getKey();
            }
        }

        if ( bestMatchSize == 0 ) {
            GeoServiceImpl.log
                    .warn( "The best-matching column, " + bestCol + " matched too few: " + bestMatchSize + "/" + m
                            .size() + " probe names for " + rawGEOPlatform );
            throw new IllegalStateException(
                    "Could not figure out which column the Gemma probe names came (e.g.: " + m.keySet().iterator()
                            .next().getName() + ") from for platform=" + rawGEOPlatform );
        }

        GeoServiceImpl.log
                .warn( "Using the best-matching column, " + bestCol + "  matched " + bestMatchSize + "/" + m.size()
                        + " probe names for " + rawGEOPlatform );
        this.fillExistingProbeNameMap( rawGEOPlatform, bestCol, columnWithGeoNames );

    }

    /**
     * @param rawGEOPlatform Our representation of the original GEO platform
     * @param geoArrayDesign Our conversion
     */
    @Nullable
    private String getGEOIDColumnName( GeoPlatform rawGEOPlatform, ArrayDesign geoArrayDesign ) {

        if ( rawGEOPlatform.getDesignElements().isEmpty() ) {
            GeoServiceImpl.log.info( "Platform has no elements: " + rawGEOPlatform );
            return null;
        }

        // This should always be "ID", so this is just defensive programming.
        for ( CompositeSequence cs : geoArrayDesign.getCompositeSequences() ) {
            String geoProbeName = cs.getName();
            for ( String colName : rawGEOPlatform.getColumnNames() ) {
                List<String> columnData = rawGEOPlatform.getColumnData( colName );
                if ( columnData != null && columnData.contains( geoProbeName ) ) {
                    if ( !colName.equals( "ID" ) ) {
                        // this would be unusual
                        GeoServiceImpl.log.info( "GEO probe names were found in GEO column=" + colName );
                    }
                    return colName;
                }
            }
        }

        throw new IllegalStateException( "Could not figure out which column the GEO probe names came from!" );

    }

    private Set<GeoPlatform> getPlatforms( GeoSeries series ) {
        Set<GeoPlatform> platforms = new HashSet<>();

        if ( !series.getDataSets().isEmpty() ) {
            for ( GeoDataset dataset : series.getDataSets() ) {
                platforms.add( dataset.getPlatform() );
            }
        } else {
            for ( GeoSample sample : series.getSamples() ) {
                Collection<GeoPlatform> samplePlatforms = sample.getPlatforms();
                platforms.addAll( samplePlatforms );
            }
        }
        return platforms;
    }

    private void getPubMedInfo( Collection<ExpressionExperiment> result ) {
        for ( ExpressionExperiment experiment : result ) {
            BibliographicReference pubmed = experiment.getPrimaryPublication();
            if ( pubmed == null )
                continue;
            PubMedSearch fetcher = new PubMedSearch( ncbiApiKey );
            try {
                pubmed = fetcher.retrieve( pubmed.getPubAccession().getAccession() );
            } catch ( Exception e ) {
                GeoServiceImpl.log.warn( "Filed to get data from pubmed, continuing without it." );
                GeoServiceImpl.log.error( e, e );
            }
            if ( pubmed == null )
                continue;
            experiment.setPrimaryPublication( pubmed );
        }
    }

    /**
     * Populate the series information based on the sub-series.
     */
    private void getSubSeriesInformation( GeoSeries superSeries ) {
        for ( String subSeriesAccession : superSeries.getSubSeries() ) {
            GeoServiceImpl.log.info( "Processing subseries " + subSeriesAccession );
            Collection<? extends GeoData> parseResult = geoDomainObjectGenerator.generate( subSeriesAccession );
            if ( parseResult.isEmpty() ) {
                GeoServiceImpl.log.warn( "Got no results for " + subSeriesAccession );
                continue;
            }
            GeoServiceImpl.log.debug( "Generated GEO domain objects for SubSeries " + subSeriesAccession );

            Object obj = parseResult.iterator().next();
            if ( !( obj instanceof GeoSeries ) ) {
                throw new RuntimeException(
                        "Got a " + obj.getClass().getName() + " instead of a " + GeoSeries.class.getName()
                                + " (you may need to load platforms only)." );
            }
            GeoSeries subSeries = ( GeoSeries ) obj;

            /*
             * Copy basic information
             */
            superSeries.getKeyWords().addAll( subSeries.getKeyWords() );
            superSeries.getContributors().addAll( subSeries.getContributors() );
            superSeries.getPubmedIds().addAll( subSeries.getPubmedIds() );
            for ( String subSeriesSummary : subSeries.getSummaries() ) {
                superSeries.addToSummaries( "Summary from subseries " + subSeries.getGeoAccession() + ":\n"
                        + subSeriesSummary );
            }
        }
    }

    private void matchToExistingPlatform( GeoConverter geoConverter, GeoPlatform rawGEOPlatform,
            ArrayDesignsForExperimentCache c ) {
        // we have to populate this.
        Map<String, String> probeNamesInGemma = rawGEOPlatform.getProbeNamesInGemma();

        // do a partial conversion. We will throw this away;
        ArrayDesign geoArrayDesign = geoConverter.convert( rawGEOPlatform );

        if ( geoArrayDesign == null ) {
            if ( !rawGEOPlatform.useDataFromGeo() ) {
                // MPSS, exon arrays
                return;
            }
            throw new IllegalStateException( "Platform is missing" );
        }

        // find in our system. Note we only use the short name. The full name can change in GEO, causing trouble.
        ArrayDesign existing = arrayDesignService.findByShortName( geoArrayDesign.getShortName() );

        if ( existing == null ) {
            GeoServiceImpl.log.info( rawGEOPlatform + " looks new to Gemma" );
            for ( CompositeSequence cs : geoArrayDesign.getCompositeSequences() ) {
                String geoProbeName = cs.getName();
                probeNamesInGemma.put( geoProbeName, geoProbeName );
                // no mapping needed. NB the converter fills
                // this in already, we're just being defensive
                // here.
            }
        } else {
            GeoServiceImpl.log.info( "Platform " + rawGEOPlatform.getGeoAccession()
                    + " exists in Gemma, checking for correct probe names and re-matching if necessary ..." );

            String columnWithGeoNames;
            columnWithGeoNames = this.getGEOIDColumnName( rawGEOPlatform, geoArrayDesign );

            if ( columnWithGeoNames == null ) {
                // no problem: this means the design has no elements, so it is actually a placeholder (e.g., MPSS)
                return;
            }

            GeoServiceImpl.log.info( "Loading probes ..." );
            Map<CompositeSequence, BioSequence> m = arrayDesignService.getBioSequences( existing );
            c.add( existing, m );

            this.getGemmaIDColumnNameInGEO( rawGEOPlatform, m, columnWithGeoNames );

        }
    }

    /**
     * If platforms used exist in Gemma already, make sure the probe names match the ones in our system, and if not, try
     * to figure out the correct mapping. This is necessary because we sometimes rename probes to match other data
     * sources. Often GEO platforms just have integer ids.
     * In addition, we test if platforms are blacklisted.
     */
    private void matchToExistingPlatforms( GeoConverter geoConverter, GeoSeries series,
            ArrayDesignsForExperimentCache c ) {

        Set<GeoPlatform> platforms = this.getPlatforms( series );
        if ( platforms.isEmpty() )
            throw new IllegalStateException( "Series " + series.getGeoAccession() + " has no platform." );
        for ( GeoPlatform pl : platforms ) {

            if ( pl.getGeoAccession() != null && expressionExperimentService.isBlackListed( pl.getGeoAccession() ) ) {
                throw new IllegalArgumentException(
                        "A platform used by " + series.getGeoAccession() + " is blacklisted: " + pl.getGeoAccession() );
            }

            /*
             * We suppress the analysis of the array design if it is not supported (i.e. MPSS or exon arrays)
             */
            if ( !pl.useDataFromGeo() ) {
                continue;
            }

            this.matchToExistingPlatform( geoConverter, pl, c );
        }
    }

    /**
     * Combine data sets that use the same platform into one.
     *
     * @param datasets, some of which will be combined.
     */
    private Collection<GeoDataset> potentiallyCombineDatasets( Collection<GeoDataset> datasets ) {
        if ( datasets.size() == 1 )
            return datasets;
        Map<GeoPlatform, Collection<GeoDataset>> seenPlatforms = new HashMap<>();
        for ( GeoDataset dataset : datasets ) {
            GeoPlatform platform = dataset.getPlatform();
            if ( !seenPlatforms.containsKey( platform ) ) {
                seenPlatforms.put( platform, new HashSet<>() );
            }
            seenPlatforms.get( platform ).add( dataset );
        }

        Collection<GeoDataset> finishedDatasets = new HashSet<>();
        for ( Collection<GeoDataset> datasetsForPlatform : seenPlatforms.values() ) {
            if ( datasetsForPlatform.size() > 1 ) {
                GeoDataset combined = this.combineDatasets( datasetsForPlatform );
                finishedDatasets.add( combined );
            } else {
                finishedDatasets.add( datasetsForPlatform.iterator().next() );
            }
        }
        return finishedDatasets;

    }

    private void updateReports( Collection<?> entities ) {
        Collection<ArrayDesign> adsToUpdate = new HashSet<>();
        for ( Object entity : entities ) {
            if ( entity instanceof ExpressionExperiment ) {
                ExpressionExperiment expressionExperiment = ( ExpressionExperiment ) entity;
                expressionExperiment = this.expressionExperimentService.thaw( expressionExperiment );
                this.expressionExperimentReportService.generateSummary( expressionExperiment.getId() );

                expressionExperiment = this.expressionExperimentService.thaw( expressionExperiment );
                for ( BioAssay ba : expressionExperiment.getBioAssays() ) {
                    adsToUpdate.add( ba.getArrayDesignUsed() );
                }

            } else if ( entity instanceof ArrayDesign ) {
                adsToUpdate.add( ( ArrayDesign ) entity );
            }
        }

        for ( ArrayDesign arrayDesign : adsToUpdate ) {
            this.arrayDesignReportService.generateArrayDesignReport( arrayDesign.getId() );
        }

    }

    @Override
    public void setGeoDomainObjectGenerator( GeoDomainObjectGenerator generator ) {
        this.geoDomainObjectGenerator = generator;
        if ( StringUtils.isNotBlank( ncbiApiKey ) ) {
            this.geoDomainObjectGenerator.setNcbiApiKey( ncbiApiKey );
        }
    }
}
