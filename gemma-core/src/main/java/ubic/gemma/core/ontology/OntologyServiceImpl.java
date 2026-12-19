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
package ubic.gemma.core.ontology;

import io.micrometer.core.annotation.Timed;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.lucene.queryparser.classic.ParseException;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.CacheManager;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import ubic.gemma.core.ontology.model.AnnotationProperty;
import ubic.gemma.core.ontology.model.OntologyProperty;
import ubic.gemma.core.ontology.model.OntologyResource;
import ubic.gemma.core.ontology.model.OntologyTerm;
import ubic.gemma.core.ontology.providers.ExperimentalFactorOntologyService;
import ubic.gemma.core.ontology.providers.ObiService;
import ubic.gemma.core.ontology.search.OntologySearchException;
import ubic.gemma.core.ontology.search.OntologySearchResult;
import ubic.gemma.core.ontology.simple.OntologyPropertySimple;
import ubic.gemma.core.ontology.simple.OntologyTermSimple;
import ubic.gemma.core.ontology.providers.GeneOntologyService;
import ubic.gemma.core.ontology.providers.OntologyServiceFactory;
import ubic.gemma.core.search.SearchException;
import ubic.gemma.core.search.SearchService;
import ubic.gemma.core.search.SearchTimeoutException;
import ubic.gemma.core.search.lucene.LuceneParseSearchException;
import ubic.gemma.model.common.Identifiable;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.common.description.CharacteristicValueObject;
import ubic.gemma.model.common.search.SearchResult;
import ubic.gemma.model.common.search.SearchSettings;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.experiment.ExperimentalDesign;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.expression.experiment.FactorValue;
import ubic.gemma.model.expression.experiment.Statement;
import ubic.gemma.model.genome.Gene;
import ubic.gemma.model.genome.Taxon;
import ubic.gemma.persistence.service.common.description.CharacteristicReadService;
import ubic.gemma.persistence.service.common.description.CharacteristicService;
import ubic.gemma.persistence.service.genome.gene.GeneService;

import org.springframework.lang.Nullable;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Has a static method for finding out which ontologies are loaded into the system and a general purpose find method
 * that delegates to the many ontology services. NOTE: Logging messages from this service are important for tracking
 * changes to annotations.
 *
 * @author pavlidis
 */
@Service
public class OntologyServiceImpl implements OntologyService, InitializingBean {

    private static final Log log = LogFactory.getLog( OntologyServiceImpl.class.getName() );
    private static final String
            SEARCH_CACHE_NAME = "OntologyService.search",
            PARENTS_CACHE_NAME = "OntologyService.parents",
            CHILDREN_CACHE_NAME = "OntologyService.children";

    /**
     * The amount of time to wait for resolving the next available future.
     */
    private static final long checkFrequencyMillis = 1000;

    /**
     * If the future does not resolve within the timeout, increase it by the given amount.
     */
    private static final double exponentialBackoff = 1.5;

    /**
     * When searching terms in the database, only consider characteristics owned by the following entity types.
     */
    private static final Collection<Class<? extends Identifiable>> parentClasses = Arrays.asList(
            ExpressionExperiment.class,
            ExperimentalDesign.class,
            FactorValue.class,
            BioMaterial.class );

    @Autowired
    private CharacteristicService characteristicService;
    @Autowired
    private CharacteristicReadService characteristicReadService;
    @Autowired
    private SearchService searchService;
    @Autowired
    private GeneOntologyService geneOntologyService;
    @Autowired
    private GeneService geneService;
    @Autowired
    private AsyncTaskExecutor taskExecutor = new SimpleAsyncTaskExecutor();

    @Autowired
    private ExperimentalFactorOntologyService experimentalFactorOntologyService;
    @Autowired
    private ObiService obiService;

    @Autowired(required = false)
    private List<OntologyServiceFactory<?>> ontologyServiceFactories;

    @Autowired
    private List<ubic.gemma.core.ontology.providers.OntologyService> ontologyServices;

    @Autowired
    @Qualifier("ontologyTaskExecutor")
    private TaskExecutor ontologyTaskExecutor;

    @Autowired
    private CacheManager cacheManager;

    @Value("${load.ontologies}")
    private boolean autoLoadOntologies;

    private OntologyCache ontologyCache;
    private Set<OntologyTermSimple> categoryTerms = null;

    private Set<OntologyPropertySimple> relationTerms = null;

    @Override
    public void afterPropertiesSet() throws Exception {
        ontologyCache = new OntologyCache( cacheManager.getCache( SEARCH_CACHE_NAME ), cacheManager.getCache( PARENTS_CACHE_NAME ), cacheManager.getCache( CHILDREN_CACHE_NAME ) );
        if ( ontologyServiceFactories != null && autoLoadOntologies ) {
            List<ubic.gemma.core.ontology.providers.OntologyService> enabledOntologyServices = ontologyServiceFactories.stream()
                    .map( factory -> {
                        try {
                            return factory.getObject();
                        } catch ( Exception e ) {
                            throw new RuntimeException( e );
                        }
                    } )
                    .filter( ubic.gemma.core.ontology.providers.OntologyService::isEnabled )
                    .collect( Collectors.toList() );
            if ( !enabledOntologyServices.isEmpty() ) {
                log.info( "The following ontologies are enabled:\n\t" + enabledOntologyServices.stream()
                        .map( ubic.gemma.core.ontology.providers.OntologyService::toString )
                        .collect( Collectors.joining( "\n\t" ) ) );
            } else {
                log.warn( "No ontologies are enabled, consider enabling them by setting 'load.{name}Ontology' options in Gemma.properties." );
            }
        }
        // remove GeneOntologyService, it was originally not included in the list before bean injection was used
        ontologyServices.remove( geneOntologyService );
        initializeCategoryTerms();
        initializeRelationTerms();
    }

    /**
     * Share of a result window held for the supplementary tier when it has anything to contribute.
     * A fifth is enough for a gap-filling catalogue hit to be seen without displacing the
     * conventional ontologies that should normally answer.
     */
    private static final double SUPPLEMENTARY_RESERVED_SHARE = 0.2;

    private void countOccurrences( Map<String, CharacteristicValueObject> results ) {
        StopWatch watch = new StopWatch();
        watch.start();
        Set<String> uris = results.values().stream()
                .map( CharacteristicValueObject::getValueUri )
                .filter( Objects::nonNull ) // ignore free-text terms
                .map( String::toLowerCase ) // we can merge URIs with the same case
                .collect( Collectors.toSet() );

        Map<String, Long> existingCharacteristicsUsingTheseTerms = characteristicReadService.countByValueUri( uris, parentClasses, false );

        for ( Map.Entry<String, CharacteristicValueObject> entry : results.entrySet() ) {
            String k = entry.getKey();
            CharacteristicValueObject v = entry.getValue();
            if ( v.getValueUri() == null ) {
                // free text, frequency is 1
                v.setNumTimesUsed( 1 );
            } else {
                v.setNumTimesUsed( existingCharacteristicsUsingTheseTerms.getOrDefault( k, 0L ).intValue() );
            }
        }

        if ( OntologyServiceImpl.log.isDebugEnabled() || ( watch.getTime() > 200
                && results.size() > 0 ) )
            OntologyServiceImpl.log.warn( String.format(
                    "Found %d matching characteristics used in the database in %d ms  Filtered from initial set of %d",
                    results.size(), watch.getTime(), existingCharacteristicsUsingTheseTerms.size() ) );
    }

    /**
     * Using the ontology and values in the database, for a search searchQuery given by the client give an ordered list
     * of possible choices
     */
    @Override
    public Collection<CharacteristicValueObject> findExperimentsCharacteristicTags( String searchQuery, int maxResults,
            boolean useNeuroCartaOntology, boolean forceGeneOntology, long timeout, TimeUnit timeUnit ) throws SearchException {

        // Two characters is a real term name -- H1, H7 and H9 are among the most-used human
        // embryonic stem cell lines, and EFO_0003042 (H1-hESC, 18 uses in the corpus) carries `H1`
        // as an exact synonym. The floor sat at 3 and returned an empty set with no log line, so
        // every such query looked like an ontology-coverage gap rather than a guard: CAB filed
        // H1/H7 as "in the source index but not served" on 2026-08-11, and bare H9 failed
        // identically, which is what showed the variable was length rather than coverage.
        //
        // One character stays out. That is where the candidate set stops being a name and becomes
        // a scan of the index, and no designation we annotate is one character.
        if ( searchQuery.trim().length() < 2 ) {
            return new HashSet<>();
        }

        Map<String, CharacteristicValueObject> characteristicFromDatabaseWithValueUri = new HashMap<>();
        Collection<CharacteristicValueObject> characteristicFromDatabaseFreeText = new HashSet<>();

        // this will do like 'search%'
        String wildcardQuery = prepareDatabaseLikeQuery( searchQuery );
        if ( wildcardQuery != null ) {
            Collection<CharacteristicValueObject> characteristicsFromDatabase = CharacteristicValueObject
                    .characteristic2CharacteristicVO( this.characteristicReadService.findByValueLike( wildcardQuery, null, Collections.singleton( ExpressionExperiment.class ), false, maxResults ) );
            for ( CharacteristicValueObject characteristicInDatabase : characteristicsFromDatabase ) {
                // flag to let know that it was found in the database
                characteristicInDatabase.setAlreadyPresentInDatabase( true );
                if ( characteristicInDatabase.getValueUri() != null && !characteristicInDatabase.getValueUri().isEmpty() ) {
                    characteristicFromDatabaseWithValueUri
                            .put( characteristicInDatabase.getValueUri(), characteristicInDatabase );
                } else {
                    // free txt, no value uri
                    characteristicFromDatabaseFreeText.add( characteristicInDatabase );
                }
            }
        }

        // search the ontology for the given searchTerm, but if already found in the database dont add it again
        Collection<CharacteristicValueObject> characteristicsFromOntology = this
                .findCharacteristicsFromOntology( searchQuery, maxResults, useNeuroCartaOntology, forceGeneOntology,
                        characteristicFromDatabaseWithValueUri, timeUnit.toMillis( timeout ) );

        // order to show the the term: 1-exactMatch, 2-startWith, 3-substring and 4- no rule
        // order to show values for each List : 1-From database with Uri, 2- from Ontology, 3- from from database with
        // no Uri
        Collection<CharacteristicValueObject> characteristicsWithExactMatch = new ArrayList<>();
        Collection<CharacteristicValueObject> characteristicsStartWithQuery = new ArrayList<>();
        Collection<CharacteristicValueObject> characteristicsSubstring = new ArrayList<>();
        Collection<CharacteristicValueObject> characteristicsNoRuleFound = new ArrayList<>();

        // from the database with a uri -- values() of a HashMap, so ordered here or not at all
        List<CharacteristicValueObject> dbWithUri = new ArrayList<>( characteristicFromDatabaseWithValueUri.values() );
        dbWithUri.sort( Comparator.comparing( CharacteristicValueObject::getValueUri, Comparator.nullsLast( Comparator.naturalOrder() ) ) );
        this.putCharacteristicsIntoSpecificList( searchQuery, dbWithUri,
                characteristicsWithExactMatch, characteristicsStartWithQuery, characteristicsSubstring,
                characteristicsNoRuleFound );
        // from the ontology
        this.putCharacteristicsIntoSpecificList( searchQuery, characteristicsFromOntology,
                characteristicsWithExactMatch, characteristicsStartWithQuery, characteristicsSubstring,
                characteristicsNoRuleFound );
        // from the database with no uri -- a HashSet, same reasoning as above
        List<CharacteristicValueObject> dbFreeText = new ArrayList<>( characteristicFromDatabaseFreeText );
        dbFreeText.sort( Comparator.comparing( CharacteristicValueObject::getValue, Comparator.nullsLast( Comparator.naturalOrder() ) ) );
        this.putCharacteristicsIntoSpecificList( searchQuery, dbFreeText,
                characteristicsWithExactMatch, characteristicsStartWithQuery, characteristicsSubstring,
                characteristicsNoRuleFound );

        // Within a bucket the order is the order the three sources were added — database-with-URI,
        // then ontology, then database free-text — and each source is now internally ordered before
        // it gets here: the ontology block by search score (best first), the database collections
        // below by URI, since a HashMap's values and a HashSet iterate in an order nobody chose.
        //
        // Deliberately NOT re-sorted by URI here. An earlier pass did exactly that to kill the
        // nondeterminism and it worked, but it also threw away relevance at the one point that
        // decides who survives the cap: EFO_0003042 is a poor match for `H1 cell line` on its LABEL
        // and a strong one on its declared synonym, so alphabetical order buried it under chemicals
        // that merely contain the substring. Stable and wrong is worse than flaky and wrong -- the
        // flake at least announces itself.
        List<CharacteristicValueObject> allCharacteristicsFound = new ArrayList<>();
        allCharacteristicsFound.addAll( characteristicsWithExactMatch );
        allCharacteristicsFound.addAll( characteristicsStartWithQuery );
        allCharacteristicsFound.addAll( characteristicsSubstring );
        allCharacteristicsFound.addAll( characteristicsNoRuleFound );

        // Never silently: a truncated tail is indistinguishable from "the ontology does not have
        // it", which is the reading that sent us looking for a missing term rather than a dropped
        // one.
        if ( allCharacteristicsFound.size() > maxResults ) {
            log.warn( String.format( "Candidate set for '%s' is %d terms, over the %d cap; dropping %d."
                            + " The cut is relevance-bucketed and stable, but a term below it cannot be ranked or promoted.",
                    searchQuery, allCharacteristicsFound.size(), maxResults, allCharacteristicsFound.size() - maxResults ) );
            return allCharacteristicsFound.subList( 0, maxResults );
        }

        return allCharacteristicsFound;
    }

    @Override
    public Collection<OntologySearchResult<OntologyTerm>> findTerms( String search, int maxResults, long timeout, TimeUnit timeUnit ) throws SearchException {
        Collection<OntologySearchResult<OntologyTerm>> results = new HashSet<>();

        if ( StringUtils.isBlank( search ) ) {
            return results;
        }

        /*
         * URI input: just retrieve the term.
         *
         * 🛑 https as well as http, and it is not a tidy-up. Every OBO PURL is http, so this read as a
         * complete test for years; Cellosaurus is the first source Gemma loads that mints https
         * (`https://www.cellosaurus.org/CVCL_1234` — the PURL form 404s, so it cannot mint the other).
         * Under the http-only test not one of its ~169k terms could be fetched by its own URI, and the
         * query fell through to a lexical search that had nothing to match a bare accession on.
         */
        if ( search.startsWith( "http://" ) || search.startsWith( "https://" ) ) {
            try {
                OntologyTerm foundByUri = findFirst( ontology -> ontology.getTerm( search ), "terms matching " + search, timeUnit.toMillis( timeout ) );
                if ( foundByUri != null ) {
                    return Collections.singleton( new ubic.gemma.core.ontology.search.OntologySearchResult<>( foundByUri, 1.0 ) );
                }
            } catch ( TimeoutException e ) {
                throw new SearchTimeoutException( "Ontology search timed out for querying terms matching " + search, e );
            }
        }

        // Supplementary sources (the flat lexical catalogues) are ranked apart from the conventional
        // ontologies because their scores are not comparable: every source scores against its own Lucene
        // index, and the lexical index applies a large exact-name boost, so merging by score would let a
        // catalogue hit outrank every ontology term. They are appended below instead of merged.
        //
        // Both groups are searched in ONE fan-out, tagging each hit with its source tier, rather than in
        // two. Running them as two sequential searchInThreads calls costs a second barrier on every
        // query — the lexical fan-out stops overlapping the conventional one — for no benefit, since the
        // split only matters when the results are ranked.
        List<SourcedTerm> allHits = searchInThreads( ontology -> {
            boolean supplementary = ontology.isSupplementary();
            Collection<OntologySearchResult<OntologyTerm>> hits = ontologyCache.findTerm( ontology, search, maxResults );
            List<SourcedTerm> tagged = new ArrayList<>( hits.size() );
            for ( OntologySearchResult<OntologyTerm> hit : hits ) {
                tagged.add( new SourcedTerm( hit, supplementary ) );
            }
            return tagged;
        }, search, 5000 );

        Collection<OntologySearchResult<OntologyTerm>> supplementaryResults = new HashSet<>();
        for ( SourcedTerm hit : allHits ) {
            ( hit.supplementary ? supplementaryResults : results ).add( hit.result );
        }

        // GO is by far the largest index and the slowest to search, and it is the fallback of last
        // resort for term search — only consult it when the other ontologies came up empty. Running
        // it on every query lengthens the search (and, because the whole search runs in a read-only
        // transaction, the DB connection it holds) enough to starve the pool under load.
        // Note this tests the conventional ontologies alone: a supplementary catalogue hit must not
        // suppress the GO fallback, or enabling Cellosaurus would quietly switch GO search off.
        if ( results.isEmpty() && geneOntologyService.isOntologyLoaded() ) {
            try {
                results.addAll( ontologyCache.findTerm( geneOntologyService, search, maxResults ) );
            } catch ( OntologySearchException e ) {
                throw convertBaseCodeOntologySearchExceptionToSearchException( e, search );
            }
        }

        // Supplementary hits are ranked below conventional ones, but "below" has to mean "later in
        // the list", not "only if there is room left over". Giving them the LEFTOVER budget --
        // maxResults - ranked.size() -- hands them exactly zero whenever the conventional
        // ontologies fill the limit, which is the common case: `Gorlin Goltz Syndrome` had 20
        // partial `syndrome` matches saturating a default limit of 20, so the catalogues were
        // enabled, loaded, searched, and then silently discarded on almost every multi-word query.
        // Reserving a slice keeps the tier's ordering intact while guaranteeing it can be reached.
        int reserved = supplementaryResults.isEmpty()
                ? 0
                : Math.min( supplementaryResults.size(),
                        Math.max( 1, ( int ) Math.floor( maxResults * SUPPLEMENTARY_RESERVED_SHARE ) ) );
        LinkedHashSet<OntologySearchResult<OntologyTerm>> ranked = results.stream()
                .sorted( Comparator.comparingDouble( osr -> -osr.getScore() ) )
                .limit( Math.max( maxResults - reserved, 0 ) )
                .collect( Collectors.toCollection( LinkedHashSet::new ) );
        // equality is on the term, so a URI already contributed by a conventional ontology is not re-added
        supplementaryResults.stream()
                .sorted( Comparator.comparingDouble( osr -> -osr.getScore() ) )
                .filter( osr -> !ranked.contains( osr ) )
                .limit( Math.max( maxResults - ranked.size(), 0 ) )
                .forEach( ranked::add );
        // Anything the supplementary tier did not claim goes back to the conventional hits, so
        // reserving a slice never costs a result when there is nothing to put in it.
        if ( ranked.size() < maxResults ) {
            results.stream()
                    .sorted( Comparator.comparingDouble( osr -> -osr.getScore() ) )
                    .filter( osr -> !ranked.contains( osr ) )
                    .limit( maxResults - ranked.size() )
                    .forEach( ranked::add );
        }
        return ranked;
    }

    @Override
    public Collection<CharacteristicValueObject> findTermsInexact( String queryString, int maxResults, @Nullable Taxon taxon, long timeout, TimeUnit timeUnit ) throws SearchException {
        if ( StringUtils.isBlank( queryString ) )
            return Collections.emptySet();

        StopWatch watch = StopWatch.createStarted();

        if ( StringUtils.isBlank( queryString ) ) {
            OntologyServiceImpl.log.warn( "The query was not valid (ended up being empty): " + queryString );
            return Collections.emptySet();
        }

        if ( OntologyServiceImpl.log.isDebugEnabled() ) {
            OntologyServiceImpl.log
                    .debug( "starting findExactTerm for " + queryString + ". Timing information begins from here" );
        }

        Map<String, CharacteristicValueObject> results = new HashMap<>();

        StopWatch searchForCharacteristics = StopWatch.createStarted();
        this.searchForCharacteristics( queryString, results );
        searchForCharacteristics.stop();

        StopWatch searchForGenesTimer = StopWatch.createStarted();
        this.searchForGenes( queryString, taxon, results );
        searchForGenesTimer.stop();

        // get ontology terms
        Set<CharacteristicValueObject> ontologySearchResults = new HashSet<>();
        ontologySearchResults.addAll( searchInThreads( service -> {
            Collection<OntologySearchResult<OntologyTerm>> results2 = ontologyCache.findTerm( service, queryString, maxResults );
            if ( results2.isEmpty() )
                return Collections.emptySet();
            return CharacteristicValueObject.characteristic2CharacteristicVO( this.termsToCharacteristics( results2 ) );
        }, queryString, Math.max( timeUnit.toMillis( timeout ) - watch.getTime(), 0 ) ) );

        // Only consult GO when the other ontologies came up empty — implementing the long-standing
        // intent of the (previously unenforced) "if we don't already have a lot of possibilities"
        // note. GO is the largest, slowest index and the fallback of last resort; searching it on
        // every query holds the request's DB connection far longer than needed and is a primary
        // driver of connection-pool exhaustion under load.
        StopWatch findGoTerms = StopWatch.createStarted();
        if ( ontologySearchResults.isEmpty() && geneOntologyService.isOntologyLoaded() ) {
            try {
                ontologySearchResults.addAll( CharacteristicValueObject.characteristic2CharacteristicVO(
                        this.termsToCharacteristics( ontologyCache.findTerm( geneOntologyService, queryString, maxResults ) ) ) );
            } catch ( OntologySearchException e ) {
                throw convertBaseCodeOntologySearchExceptionToSearchException( e, queryString );
            }
        }
        findGoTerms.stop();

        // replace terms labels by their ontology equivalent
        ontologySearchResults.forEach( or -> {
            String k = or.getValueUri().toLowerCase();
            if ( results.containsKey( k ) ) {
                results.get( k ).setValue( or.getValue() );
            }
        } );

        // since those are ontology terms, the normalized value is always the lowercase URI
        for ( CharacteristicValueObject cvo : ontologySearchResults ) {
            String key = cvo.getValueUri().toLowerCase();
            if ( results.containsKey( key ) ) {
                // only update the label, prefer the value in the database already
                results.get( key ).setValue( cvo.getValue() );
            } else {
                results.put( key, cvo );
            }
        }

        StopWatch countOccurrencesTimerAfter = StopWatch.createStarted();
        this.countOccurrences( results );
        countOccurrencesTimerAfter.stop();

        // Sort the results rather elaborately.
        LinkedHashSet<CharacteristicValueObject> sortedResults = results.values().stream()
                .sorted( getCharacteristicComparator( queryString ) )
                .limit( maxResults )
                .collect( Collectors.toCollection( LinkedHashSet::new ) );

        watch.stop();

        if ( watch.getTime() > 1000 ) {
            OntologyServiceImpl.log
                    .info( "Ontology term query for: " + queryString + ": " + watch.getTime() + " ms "
                            + "count occurrences: " + searchForCharacteristics.getTime() + " ms "
                            + "search for genes: " + searchForGenesTimer.getTime() + " ms "
                            + "count occurrences (after ont): " + countOccurrencesTimerAfter.getTime() + " ms "
                            + "find GO terms: " + findGoTerms.getTime() );
        }

        return sortedResults;
    }

    @Override
    @Timed
    public Set<OntologyTerm> getParents( Collection<OntologyTerm> terms, boolean direct, boolean includeAdditionalProperties, long timeout, TimeUnit timeUnit ) throws TimeoutException {
        return getParentsOrChildren( terms, direct, includeAdditionalProperties, true, timeUnit.toMillis( timeout ) );
    }

    @Override
    @Timed
    public Set<OntologyTerm> getChildren( Collection<OntologyTerm> terms, boolean direct, boolean includeAdditionalProperties, long timeout, TimeUnit timeUnit ) throws TimeoutException {
        return getParentsOrChildren( terms, direct, includeAdditionalProperties, false, timeUnit.toMillis( timeout ) );
    }

    private Set<OntologyTerm> getParentsOrChildren( Collection<OntologyTerm> terms, boolean direct, boolean includeAdditionalProperties, boolean parents, long timeoutMs ) throws TimeoutException {
        if ( terms.isEmpty() ) {
            return Collections.emptySet();
        }
        StopWatch totalTimer = StopWatch.createStarted();
        Set<OntologyTerm> toQuery = new HashSet<>( terms );
        List<OntologyTerm> results = new ArrayList<>();
        while ( !toQuery.isEmpty() ) {
            List<OntologyTerm> newResults = combineInThreads( os -> {
                StopWatch timer = StopWatch.createStarted();
                try {
                    return parents ? ontologyCache.getParents( os, toQuery, direct, includeAdditionalProperties )
                            : ontologyCache.getChildren( os, toQuery, direct, includeAdditionalProperties );
                } finally {
                    if ( timer.getTime() > Math.max( 10L * terms.size(), 1000L ) ) {
                        log.warn( String.format( "Obtaining %s from %s for %s took %d ms",
                                parents ? "parents" : "children",
                                os,
                                terms.size() == 1 ? terms.iterator().next() : terms.size() + " terms",
                                timer.getTime() ) );
                    }
                }
            }, String.format( "%s %s of %d terms", direct ? "direct" : "all", parents ? "parents" : "children", terms.size() ), Math.max( timeoutMs - totalTimer.getTime(), 0 ) );

            if ( results.addAll( newResults ) && !direct ) {
                // there are new results (i.e. a term was inferred from a different ontology), we need to requery them
                // if they were not in the query
                newResults.removeAll( toQuery );
                toQuery.clear();
                toQuery.addAll( newResults );
                log.debug( String.format( "Found %d new %s terms, will requery them.", newResults.size(),
                        parents ? "parents" : "children" ) );
            } else {
                toQuery.clear();
            }
        }

        // when an ontology returns a result without a label, it might be referring to another ontology, so we attempt
        // to retrieve a results with a label as a replacement
        Set<String> resultsWithMissingLabels = results.stream()
                .filter( t -> t.getLabel() == null )
                .map( OntologyResource::getUri )
                .collect( Collectors.toSet() );
        if ( !resultsWithMissingLabels.isEmpty() ) {
            Set<OntologyTerm> replacements = getTerms( resultsWithMissingLabels, Math.max( timeoutMs - totalTimer.getTime(), 0 ), TimeUnit.MILLISECONDS );
            results.removeAll( replacements );
            results.addAll( replacements );
        }

        // drop terms without labels
        results.removeIf( t -> t.getLabel() == null );
        return new HashSet<>( results );
    }

    @Override
    public Set<OntologyTerm> getCategoryTerms() {
        return categoryTerms.stream()
                .map( term -> {
                    String termUri = term.getUri();
                    if ( termUri == null ) {
                        return term; // a free-text category
                    }
                    if ( experimentalFactorOntologyService.isOntologyLoaded() ) {
                        OntologyTerm efoTerm = experimentalFactorOntologyService.getTerm( termUri );
                        // EFO_0000408 is obsolete in EFO and loads as "obsolete_disease"; the category file's own
                        // label ("disease", which is what the corpus stores) must win, or no lookup by label finds it.
                        if ( efoTerm != null && !efoTerm.isObsolete() ) {
                            return efoTerm;
                        }
                    }
                    return term;
                } )
                .collect( Collectors.toSet() );
    }


    @Override
    public Set<OntologyProperty> getRelationTerms() {
        // FIXME: it's not quite like categoryTerms so this map operation is probably not needed at all, the relations don't come from any particular ontology
        return Collections.unmodifiableSet( relationTerms );
    }

    @Override
    public String getDefinition( String uri, long timeout, TimeUnit timeUnit ) throws TimeoutException {
        OntologyTerm ot = this.getTerm( uri, timeout, timeUnit );
        if ( ot == null ) {
            return null;
        }
        // UBERON, HP, MP and MONDO all use the OBO definition property.
        AnnotationProperty annot = ot.getAnnotation( OntologyUtils.DEFINITION_URI );
        if ( annot != null && StringUtils.isNotBlank( annot.getContents() ) ) {
            return annot.getContents();
        }
        // CLO does not. It writes what it knows about a cell line into rdfs:comment instead —
        // CLO_0008127 (NCI-H929) carries "disease: plasmacytoma;   myeloma" and no OBO definition at all —
        // so reading only the OBO property returned null for the very terms whose description is the point.
        // That disease is a property of the line, knowable without anyone curating it onto an experiment,
        // and it was sitting in an ontology already loaded here. OLS resolves the same fallback, and reports
        // the result as the term's definition, so this agrees with what a caller sees there.
        String comment = ot.getComment();
        return StringUtils.isNotBlank( comment ) ? comment : null;
    }

    @Override
    public OntologyTerm getTerm( String uri, long timeout, TimeUnit timeUnit ) throws TimeoutException {
        return findFirst( ontology -> {
            OntologyTerm term = ontology.getTerm( uri );
            if ( term != null && term.getLabel() == null ) {
                return null;
            }
            return term;
        }, uriAddressableOntologyServices(), uri, timeUnit.toMillis( timeout ) );
    }

    @Override
    public String getVersion( String uri, long timeout, TimeUnit timeUnit ) throws TimeoutException {
        // Resolve the owning ontology the same way getTerm does, then read its version. findFirst returns
        // the first non-null result, so an ontology that owns the term but declares no version yields null
        // and the scan continues — harmless, since only the term's owner can match the URI.
        return findFirst( ontology -> {
            OntologyTerm term = ontology.getTerm( uri );
            if ( term == null || term.getLabel() == null ) {
                return null;
            }
            return ontology.getVersion();
        }, uriAddressableOntologyServices(), uri, timeUnit.toMillis( timeout ) );
    }

    @Override
    public Set<OntologyTerm> getTerms( Collection<String> uris, long timeout, TimeUnit timeUnit ) throws TimeoutException {
        Set<String> distinctUris = uris instanceof Set ? ( Set<String> ) uris : new HashSet<>( uris );
        List<OntologyTerm> results = combineInThreads( os -> distinctUris.stream().map( os::getTerm ).filter( Objects::nonNull ).collect( Collectors.toSet() ),
                uriAddressableOntologyServices(), String.format( "terms for %d URIs", uris.size() ), timeUnit.toMillis( timeout ) );
        results.removeIf( t -> t.getLabel() == null );
        return new HashSet<>( results );
    }

    @Override
    public void reindexAllOntologies() {
        for ( ubic.gemma.core.ontology.providers.OntologyService serv : this.ontologyServices ) {
            if ( serv.isEnabled() && serv.isSearchEnabled() ) {
                ontologyTaskExecutor.execute( () -> {
                    OntologyServiceImpl.log.info( "Reindexing " + serv + "..." );
                    serv.index( true );
                    ontologyCache.clearSearchCacheByOntology( serv );
                } );
            }
        }
    }

    @Override
    public void clearCachesForOntology( ubic.gemma.core.ontology.providers.OntologyService serv ) {
        // Mirrors the post-init invalidation in reinitializeAndReindexAllOntologies. Parents/children
        // are always cleared because the model swap can change hierarchy. The search cache only matters
        // when search is enabled, but the per-ontology cost of evicting an empty namespace is trivial,
        // so clear unconditionally to keep callers' contract simple.
        ontologyCache.clearParentsAndChildrenCachesByOntology( serv );
        ontologyCache.clearSearchCacheByOntology( serv );
    }

    @Override
    public void reinitializeAndReindexAllOntologies() {
        for ( ubic.gemma.core.ontology.providers.OntologyService serv : this.ontologyServices ) {
            if ( serv.isOntologyLoaded() ) {
                if ( serv.isEnabled() ) {
                    boolean isSearchEnabled = serv.isSearchEnabled();
                    ontologyTaskExecutor.execute( () -> {
                        OntologyServiceImpl.log.info( "Reinitializing " + serv + "..." );
                        serv.initialize( true, isSearchEnabled );
                        ontologyCache.clearParentsAndChildrenCachesByOntology( serv );
                        if ( isSearchEnabled ) {
                            ontologyCache.clearSearchCacheByOntology( serv );
                        }
                    } );
                }
            }
        }
    }


    /**
     * Convert raw ontology resources into Characteristics.
     */
    private Collection<Characteristic> termsToCharacteristics( Collection<OntologySearchResult<OntologyTerm>> terms ) {
        Collection<Characteristic> results = new HashSet<>();
        if ( ( terms == null ) || ( terms.isEmpty() ) )
            return results;
        for ( OntologySearchResult<OntologyTerm> term : terms ) {
            if ( term == null || term.getResult() == null )
                continue;
            Characteristic vc = this.termToCharacteristic( term.getResult() );
            if ( vc == null )
                continue;
            results.add( vc );
        }
        OntologyServiceImpl.log.debug( "returning " + results.size() + " terms after filter" );
        return results;
    }


    private Characteristic termToCharacteristic( OntologyTerm res ) {
        if ( res.isObsolete() ) {
            OntologyServiceImpl.log.warn( "Skipping an obsolete term: " + res.getLabel() + " / " + res.getUri() );
            return null;
        }

        Characteristic vc = Characteristic.Factory.newInstance();
        vc.setValue( res.getLabel() );
        vc.setValueUri( res.getUri() );
        vc.setDescription( res.getComment() );

        if ( vc.getValue() == null ) {
            OntologyServiceImpl.log
                    .warn( "Skipping a characteristic with no value: " + res.getLabel() + " / " + res.getUri() );
            return null;
        }

        return vc;
    }

    @Override
    public Map<OntologyTerm, Long> findObsoleteTermUsage( long timeout, TimeUnit timeUnit ) throws TimeoutException {
        StopWatch timer = StopWatch.createStarted();
        long timeoutMs = timeUnit.toMillis( timeout );

        // sometimes the part we are looking at is the objects, not the subject/value.
        Map<OntologyTerm, Long> obsoleteTerms = new HashMap<>();
        int prevObsoleteCnt = 0;
        int checked = 0;
        long total = characteristicService.countAll();
        Collection<String> checkedUris = new HashSet<>();

        int step = 5000;

        for ( int start = 0; ; start += step ) {
            Collection<Characteristic> chars = characteristicReadService.browse( start, step );

            if ( chars == null || chars.isEmpty() ) {
                break;
            }

            for ( Characteristic ch : chars ) {

                if ( ch.getCategory() == null && ch.getValueUri() != null && ch.getValueUri().startsWith( "http://purl.obolibrary.org/obo/GO" ) ) {
                    // these will generally be for gene annotations, obsoleteness there is a separate issue
                    continue;
                }

                ch.setId( null ); // make occurrences non-unique

                checked++;

                String valueUri = ch.getValueUri();
                String value = ch.getValue();

                if ( !checkedUris.contains( valueUri ) ) {
                    checkedUris.add( valueUri );
                    checkForObsolete( obsoleteTerms, valueUri, value, Math.max( timeoutMs - timer.getTime(), 0 ) );
                }

                if ( ch instanceof Statement ) {

                    Statement st = ( Statement ) ch;

                    String objectUri = st.getObjectUri();
                    String objectLabel = st.getObject();

                    if ( !checkedUris.contains( objectUri ) ) {
                        checkedUris.add( objectUri );
                        checkForObsolete( obsoleteTerms, objectUri, objectLabel, Math.max( timeoutMs - timer.getTime(), 0 ) );
                    }

                    String secondObjectUri = st.getSecondObjectUri();
                    String secondObject = st.getSecondObject();

                    if ( !checkedUris.contains( secondObjectUri ) ) {
                        checkedUris.add( secondObjectUri );
                        checkForObsolete( obsoleteTerms, secondObjectUri, secondObject, Math.max( timeoutMs - timer.getTime(), 0 ) );
                    }
                }
            }

            if ( obsoleteTerms.size() > prevObsoleteCnt ) {
                OntologyServiceImpl.log.info( "Found " + obsoleteTerms.size() + " obsolete terms so far, tested " + checked + " out of " + total + " characteristics" );
            }

            if ( start % ( step * 10 ) == 0 ) {
                OntologyServiceImpl.log.info( "Checked " + checked + " characteristics, found " + obsoleteTerms.size() + " obsolete terms so far" );
            }

            prevObsoleteCnt = obsoleteTerms.size();
        }

        OntologyServiceImpl.log.info( "Done, obsolete or missing terms found: " + obsoleteTerms.size() );

        return obsoleteTerms;
    }

    @Override
    public List<ObsoleteTermUsage> findObsoleteTermsInUse( long timeout, TimeUnit timeUnit ) throws TimeoutException {
        StopWatch timer = StopWatch.createStarted();
        long timeoutMs = timeUnit.toMillis( timeout );

        // One grouped query across the subject, predicate and object slots rather than a walk over every
        // characteristic: a URI is obsolete or it is not, so checking it once per distinct URI is the same answer
        // for a fraction of the work.
        Map<String, String> termLabelsByUri = characteristicReadService
                .findValueGroupedByValueUri( null, true, true, true, -1 );
        // The CATEGORY slot holds ontology terms too and goes stale the same way -- "disease" is EFO_0000408,
        // which EFO obsoleted. Reading only the term slots reports it as unused rather than as a problem.
        Map<String, String> categoryLabelsByUri = characteristicReadService
                .findCategoryGroupedByCategoryUri( null, true, -1 );

        Map<String, String> storedLabelsByUri = new LinkedHashMap<>( categoryLabelsByUri );
        storedLabelsByUri.putAll( termLabelsByUri );

        Map<String, OntologyTerm> obsolete = new LinkedHashMap<>();
        for ( Map.Entry<String, String> e : storedLabelsByUri.entrySet() ) {
            String uri = e.getKey();
            if ( StringUtils.isBlank( uri ) || uri.startsWith( Gene.NCBI_URI_PREFIX ) ) {
                // gene annotations are not ontology terms; they would all read as "not found"
                continue;
            }
            if ( uri.startsWith( OntologyUtils.BASE_PURL_URI + "GO_" ) ) {
                continue;
            }
            OntologyTerm term = getTerm( uri, Math.max( timeoutMs - timer.getTime(), 0 ), TimeUnit.MILLISECONDS );
            if ( term != null && term.isObsolete() ) {
                obsolete.put( uri, term );
            }
        }

        log.info( "Checked " + storedLabelsByUri.size() + " distinct term URIs in " + timer.getTime()
                + " ms, " + obsolete.size() + " are obsolete." );

        if ( obsolete.isEmpty() ) {
            return Collections.emptyList();
        }

        Map<String, Long> experimentCounts = characteristicReadService
                .countExperimentsByUris( obsolete.keySet(), true, true, true, true, null, Collections.emptyList() );

        List<ObsoleteTermUsage> report = new ArrayList<>( obsolete.size() );
        for ( Map.Entry<String, OntologyTerm> e : obsolete.entrySet() ) {
            ObsoleteTermUsage usage = describeObsolete( e.getKey(), e.getValue(), storedLabelsByUri.get( e.getKey() ),
                    experimentCounts.getOrDefault( e.getKey(), 0L ),
                    Math.max( timeoutMs - timer.getTime(), 0 ) );
            usage.setUsedAsCategory( categoryLabelsByUri.containsKey( e.getKey() ) );
            usage.setUsedAsTerm( termLabelsByUri.containsKey( e.getKey() ) );
            report.add( usage );
        }
        report.sort( Comparator.comparingLong( ObsoleteTermUsage::getExperimentCount ).reversed() );
        return report;
    }

    /**
     * Resolve what an ontology says should replace one obsolete term.
     * <p>
     * A replacement is only usable without a curator when the ontology asserts it via {@code IAO:0100001} AND that
     * replacement itself resolves and is not obsolete — an obsolete term replaced by another obsolete term is a
     * chain someone has to look at, not one to follow blindly.
     */
    private ObsoleteTermUsage describeObsolete( String uri, OntologyTerm term, @Nullable String storedValue,
            long experimentCount, long timeoutMs ) throws TimeoutException {
        ObsoleteTermUsage usage = new ObsoleteTermUsage();
        usage.setUri( uri );
        usage.setLabel( term.getLabel() );
        usage.setStoredValue( storedValue );
        usage.setExperimentCount( experimentCount );

        for ( AnnotationProperty consider : term.getAnnotations( OntologyUtils.CONSIDER_URI ) ) {
            String considerUri = referencedTermUri( consider );
            if ( considerUri != null ) {
                usage.getConsiderUris().add( considerUri );
            }
        }

        // Rung 1/2: what the ontology asserts, followed through obsolete intermediates.
        if ( applyAssertedReplacement( usage, term, timeoutMs ) ) {
            return usage;
        }
        // Rung 3: the merge record. An ontology that merges X into Y often does not write a replaced-by on X; it
        // writes X into Y's hasAlternativeId instead. Same fact recorded from the other end, so a reverse lookup
        // finds it, and it is every bit as mechanical.
        if ( applyMergeRecord( usage, term, timeoutMs ) ) {
            return usage;
        }
        if ( usage.getBlockedReason() == null ) {
            usage.setBlockedReason( usage.getConsiderUris().isEmpty()
                    ? "the ontology obsoleted this term without naming a replacement, and no term claims it as an alternative ID"
                    : "the ontology offers oboInOwl:consider candidates but asserts no replacement; a curator has to choose" );
        }
        return usage;
    }

    /**
     * Cap on how far {@code IAO:0100001} chains are followed. A term replaced by a term that was itself replaced is
     * ordinary ontology housekeeping; a chain longer than this is a sign of something odd and is left to a human.
     */
    private static final int MAX_REPLACEMENT_HOPS = 5;

    /**
     * Read the term URI an annotation points at, whichever of the two ways the ontology wrote it.
     * <p>
     * 🛑 Ontologies disagree here, and reading only one spelling silently loses the other. MONDO, OBI, CL and CLO
     * write {@code IAO:0100001} as a RESOURCE, so {@link AnnotationProperty#getValueUri()} is the accessor and
     * {@code getContents()} would return the target's label instead. EFO writes it as a LITERAL whose text IS the
     * URI:
     * <pre>{@code <obo:IAO_0100001>http://purl.obolibrary.org/obo/MONDO_0011122</obo:IAO_0100001>}</pre>
     * so {@code getValueUri()} is null and the URI is in the contents. Reading resources only made every EFO term
     * look like it had been obsoleted with no successor named — 100 of them, when EFO had said what to use.
     * <p>
     * The literal branch is gated on {@link OntologyUtils#isTermUri}, which keeps free-text annotation values from
     * being mistaken for a replacement.
     */
    @Nullable
    private static String referencedTermUri( @Nullable AnnotationProperty annotation ) {
        if ( annotation == null ) {
            return null;
        }
        String uri = annotation.getValueUri();
        if ( StringUtils.isNotBlank( uri ) ) {
            return uri;
        }
        String contents = StringUtils.strip( annotation.getContents() );
        return StringUtils.isNotBlank( contents ) && OntologyUtils.isTermUri( contents ) ? contents : null;
    }

    /**
     * Follow {@code IAO:0100001} to a term that is not itself obsolete.
     *
     * @return true if the usage was resolved or definitively blocked by this rule
     */
    private boolean applyAssertedReplacement( ObsoleteTermUsage usage, OntologyTerm term, long timeoutMs ) throws TimeoutException {
        Set<String> visited = new HashSet<>();
        OntologyTerm current = term;
        for ( int hop = 1; hop <= MAX_REPLACEMENT_HOPS; hop++ ) {
            String replacementUri = referencedTermUri( current.getAnnotation( OntologyUtils.TERM_REPLACED_BY_URI ) );
            if ( replacementUri == null ) {
                if ( hop > 1 ) {
                    // We did follow an assertion; it just landed on an obsolete term that names no successor. Say
                    // that, because "obsoleted without naming a replacement" would describe the wrong term. Still
                    // fall through to the next rung, which may find the successor from the other end.
                    usage.setBlockedReason( "the asserted replacement " + usage.getReplacedByUri()
                            + " is itself obsolete and names no further replacement" );
                }
                return false; // nothing asserted here; let the next rung try
            }
            if ( !visited.add( replacementUri ) ) {
                usage.setBlockedReason( "the replaced-by chain from this term is cyclic at " + replacementUri );
                return true;
            }
            usage.setReplacedByUri( replacementUri );
            OntologyTerm replacement = getTerm( replacementUri, timeoutMs, TimeUnit.MILLISECONDS );
            if ( replacement == null ) {
                usage.setBlockedReason( "the asserted replacement " + replacementUri + " is not in any ontology Gemma has loaded" );
                return true;
            }
            usage.setReplacedByLabel( replacement.getLabel() );
            if ( !replacement.isObsolete() ) {
                usage.setAutoCorrectable( true );
                usage.setResolvedVia( hop == 1 ? "IAO:0100001" : "IAO:0100001-chain" );
                usage.setReplacementHops( hop );
                return true;
            }
            current = replacement;
        }
        usage.setBlockedReason( "the replaced-by chain from this term is still obsolete after " + MAX_REPLACEMENT_HOPS + " hops" );
        return true;
    }

    /**
     * Look for a current term that claims this obsolete one as an alternative ID, which is how an OBO merge is
     * recorded on the surviving term.
     *
     * @return true if the usage was resolved by this rule
     */
    private boolean applyMergeRecord( ObsoleteTermUsage usage, OntologyTerm term, long timeoutMs ) throws TimeoutException {
        String termId = OntologyUtils.getTermId( term );
        if ( StringUtils.isBlank( termId ) ) {
            return false;
        }
        OntologyTerm successor = findFirst( ontology -> ontology.findUsingAlternativeId( termId ), termId, timeoutMs );
        if ( successor == null || successor.isObsolete() || StringUtils.isBlank( successor.getUri() ) ) {
            return false;
        }
        usage.setReplacedByUri( successor.getUri() );
        usage.setReplacedByLabel( successor.getLabel() );
        usage.setAutoCorrectable( true );
        usage.setResolvedVia( "hasAlternativeId" );
        usage.setReplacementHops( 1 );
        // A dead-ended replaced-by chain may have left a reason behind; this rung resolved it, so it is not blocked.
        usage.setBlockedReason( null );
        return true;
    }

    private void checkForObsolete( Map<OntologyTerm, Long> obsoleteTerms, String uri, String label, long timeoutMs ) throws TimeoutException {
        if ( StringUtils.isNotBlank( uri ) ) {
            OntologyTerm term = this.getTerm( uri, timeoutMs, TimeUnit.MILLISECONDS );

            if ( uri.startsWith( Gene.NCBI_URI_PREFIX ) ) {
                // these are false positives, they aren't in an ontology. No-op. There may be others.
                return;
            } else if ( term == null ) {
                // these are often just terms in ontologies we are not fully supporting.
                log.debug( "No term found for:\t" + uri + "\t" + label ); // we can grep these out of the logs if we want them.
            } else if ( term.isObsolete() ) {
                obsoleteTerms.compute( term, ( k, v ) -> v == null ? 1L : v + 1L );
            }
        }
    }


    @Override
    public Map<String, OntologyTerm> fixOntologyTermLabels( boolean dryRun, long timeout, TimeUnit timeUnit ) throws TimeoutException {
        StopWatch timer = StopWatch.createStarted();
        long timeoutMs = timeUnit.toMillis( timeout );

        if ( dryRun ) {
            log.info( " *** DRY RUN - no database changes will be made *** " );
        }

        int checked = 0;
        Characteristic lastChanged = null;
        String lastFixedLabel = null;
        String lastFixedLabelCorrected = null;

        int step = 5000;
        int numUpdated = 0;
        Map<String, OntologyTerm> mismatchedTerms = new HashMap<>(); // just for logging.
        for ( int start = 0; ; start += step ) {
            Collection<Characteristic> chars = characteristicReadService.browse( start, step );

            if ( chars == null || chars.isEmpty() ) {
                break;
            }

            for ( Characteristic ch : chars ) {
                boolean needsUpdate = false;
                String valueUri = ch.getValueUri();
                if ( StringUtils.isNotBlank( valueUri ) ) {
                    OntologyTerm term = this.getTerm( valueUri, Math.max( timeoutMs - timer.getTime(), 0 ), TimeUnit.MILLISECONDS );

                    if ( term == null ) {
                        if ( log.isDebugEnabled() && !ch.getValueUri().startsWith( Gene.NCBI_URI_PREFIX ) ) {
                            log.debug( "No term for " + valueUri + " (In Gemma: " + ch.getValue() + ")" );
                        }
                        checked++;
                        continue;
                    }

                    if ( term.getLabel() != null && !term.getLabel().equals( ch.getValue() ) ) {
                        mismatchedTerms.put( ch.getValue(), term );
                        lastFixedLabel = ch.getValue();
                        ch.setValue( term.getLabel() );
                        lastFixedLabelCorrected = term.getLabel();

                        needsUpdate = true;
                    }
                }

                if ( ch instanceof Statement ) {
                    Statement statement = ( Statement ) ch;

                    String objectUri = statement.getObjectUri();
                    if ( StringUtils.isNotBlank( objectUri ) ) {
                        OntologyTerm term = this.getTerm( objectUri, Math.max( timeoutMs - timer.getTime(), 0 ), TimeUnit.MILLISECONDS );

                        // an unresolved object URI only skips this field: a correction already made to the value (or
                        // to be made to the second object) must still be saved below
                        if ( term == null ) {
                            if ( log.isDebugEnabled() )
                                log.debug( "No term for " + objectUri + " (In Gemma: " + statement.getObject() + ")" );
                        } else if ( term.getLabel() != null && !term.getLabel().equals( statement.getObject() ) ) {
                            lastFixedLabel = statement.getObject();
                            mismatchedTerms.put( statement.getObject(), term );
                            statement.setObject( term.getLabel() );
                            lastFixedLabelCorrected = term.getLabel();
                            needsUpdate = true;
                        }
                    }

                    String secondObjectUri = statement.getSecondObjectUri();
                    if ( StringUtils.isNotBlank( secondObjectUri ) ) {
                        OntologyTerm term = this.getTerm( secondObjectUri, Math.max( timeoutMs - timer.getTime(), 0 ), TimeUnit.MILLISECONDS );

                        if ( term == null ) {
                            if ( log.isDebugEnabled() )
                                log.debug( "No term for " + secondObjectUri + " (In Gemma: " + statement.getSecondObject() + ")" );
                        } else if ( term.getLabel() != null && !term.getLabel().equals( statement.getSecondObject() ) ) {
                            lastFixedLabel = statement.getSecondObject();
                            mismatchedTerms.put( statement.getSecondObject(), term );
                            statement.setSecondObject( term.getLabel() );
                            lastFixedLabelCorrected = term.getLabel();
                            needsUpdate = true;
                        }
                    }

                }

                if ( log.isDebugEnabled() && lastChanged != null ) {
                    OntologyServiceImpl.log.info( "Last updated: " + lastChanged + "; " + lastFixedLabel + " -> " + lastFixedLabelCorrected );
                }

                if ( needsUpdate ) {
                    if ( !dryRun ) {
                        lastChanged = ch;
                        characteristicService.update( ch );
                    }
                    numUpdated++;
                }

                checked++;
                if ( checked % ( step * 5 ) == 0 ) {
                    OntologyServiceImpl.log.info( "Checked " + checked + " characteristics; " + ( dryRun ? "Needing updates: " : "Updated:" ) + numUpdated + " ..." );
                    if ( lastChanged != null ) {
                        if ( lastChanged instanceof Statement ) {
                            OntologyServiceImpl.log.info( "Last updated: " + ( Statement ) lastChanged + "; " + lastFixedLabel + " -> " + lastFixedLabelCorrected );

                        } else {
                            OntologyServiceImpl.log.info( "Last updated: " + lastChanged + "; " + lastFixedLabel + " -> " + lastFixedLabelCorrected );
                        }
                    }
                }

                lastChanged = null;
            }
        }
        OntologyServiceImpl.log.info( "Finished checking " + checked + " characteristics, updated " + numUpdated );

        return mismatchedTerms;
    }


    private void searchForCharacteristics( String queryString, Map<String, CharacteristicValueObject> previouslyUsedInSystem ) {
        StopWatch watch = new StopWatch();
        watch.start();

        Map<String, Characteristic> foundChars = characteristicReadService.findByValueUriOrValueStartingWith( queryString, parentClasses, false );

        /*
         * Want to flag in the web interface that these are already used by Gemma (also ignore capitalization; category
         * is always ignored; remove duplicates.)
         */
        for ( Map.Entry<String, Characteristic> characteristicByValueCount : foundChars.entrySet() ) {
            // count up number of usages; see bug 3897
            String key = characteristicByValueCount.getKey();
            if ( !previouslyUsedInSystem.containsKey( key ) ) {
                if ( OntologyServiceImpl.log.isDebugEnabled() )
                    OntologyServiceImpl.log.debug( "saw " + key + " (" + key + ") for " + characteristicByValueCount );
                previouslyUsedInSystem.put( key, characteristicToValueObject( characteristicByValueCount.getValue() ) );
            }
        }

        String message = String.format( "Found %d matching characteristics used in the database in %d ms  Filtered from initial set of %d",
                previouslyUsedInSystem.size(), watch.getTime(), foundChars.size() );
        if ( watch.getTime() > 300 ) {
            OntologyServiceImpl.log.warn( message );
        } else {
            OntologyServiceImpl.log.debug( message );
        }
    }

    private CharacteristicValueObject characteristicToValueObject( Characteristic characteristic ) {
        CharacteristicValueObject vo = new CharacteristicValueObject( characteristic.getValue(), characteristic.getValueUri() );
        vo.setCategory( null );
        vo.setCategoryUri( null ); // to avoid us counting separately by category.
        vo.setAlreadyPresentInDatabase( true );
        return vo;
    }

    /**
     * given a collection of characteristics add them to the correct List
     */
    /**
     * A candidate plus the search score that produced it, so relevance survives the trip from the
     * ontology index to the point where the candidate set is capped.
     */
    private static final class ScoredCandidate {
        private final CharacteristicValueObject vo;
        private final double score;

        private ScoredCandidate( CharacteristicValueObject vo, double score ) {
            this.vo = vo;
            this.score = score;
        }
    }

    private Collection<CharacteristicValueObject> findCharacteristicsFromOntology( String searchQuery, int maxResults,
            boolean useNeuroCartaOntology, boolean forceGeneOntology,
            Map<String, CharacteristicValueObject> characteristicFromDatabaseWithValueUri, long timeoutMs ) throws SearchException {

        // in neurocarta we don't need to search all Ontologies
        List<ubic.gemma.core.ontology.providers.OntologyService> ontologyServicesToUse;
        if ( useNeuroCartaOntology ) {
            ontologyServicesToUse = Arrays.asList(
//                    nifstdOntologyService,
//                    fmaOntologyService,
                    obiService );
        } else {
            ontologyServicesToUse = this.ontologyServices;
        }

        // The search score is carried out of the fan-out rather than discarded at the VO boundary,
        // because the cap downstream has to choose WHICH candidates to keep. Lucene already knows
        // that a term matching `h1` as a declared synonym is a far better answer than a chemical
        // whose label merely contains the substring; throwing that away left the cut to break ties
        // on whatever order a HashSet iterated in.
        List<ScoredCandidate> scored = searchInThreads( ontologyService -> {
            // Whether this source is a flat lexical catalogue rather than a conventional ontology.
            // The sibling findTermsInexact() consumes the same flag to append these hits after the
            // merged ontology results; this path merges by score, so it carries the flag onto the
            // value object instead and lets the ranking layer decide. Dropping it here is what let
            // an exact-name catalogue hit climb back over every ontology term downstream.
            boolean supplementary = ontologyService.isSupplementary();
            Collection<OntologySearchResult<OntologyTerm>> ontologyTerms = ontologyCache.findTerm( ontologyService, searchQuery, maxResults );
            Collection<ScoredCandidate> characteristicsFromOntology = new ArrayList<>();
            for ( OntologySearchResult<OntologyTerm> ontologyTerm : ontologyTerms ) {
                // if the ontology term wasnt already found in the database
                if ( characteristicFromDatabaseWithValueUri.get( ontologyTerm.getResult().getUri() ) == null ) {
                    if ( ontologyTerm.getResult().getLabel() == null ) {
                        log.warn( "Term with null label: " + ontologyTerm.getResult().getUri() + "; it cannot be converted to a CharacteristicValueObject" );
                        continue;
                    }
                    CharacteristicValueObject phenotype = new CharacteristicValueObject( ontologyTerm.getResult().getLabel().toLowerCase(), ontologyTerm.getResult().getUri() );
                    phenotype.setSupplementary( supplementary );
                    characteristicsFromOntology.add( new ScoredCandidate( phenotype, ontologyTerm.getScore() ) );
                }
            }
            return characteristicsFromOntology;
        }, ontologyServicesToUse, searchQuery, timeoutMs );

        // Best first, across every ontology, before anything downstream cuts. URI breaks ties so
        // the order is total: equal scores are common and must not fall back on arrival order.
        Collection<CharacteristicValueObject> fromOntologies = scored.stream()
                .sorted( Comparator.comparingDouble( ( ScoredCandidate sc ) -> -sc.score )
                        .thenComparing( sc -> sc.vo.getValueUri(), Comparator.nullsLast( Comparator.naturalOrder() ) ) )
                .map( sc -> sc.vo )
                .distinct()
                .collect( Collectors.toList() );

        // GeneOntologyServiceImpl isn't part of the autowired ontologyServices list (it's a
        // delegating-bean wrapper around basecode's GO service); the sibling findTerms() method
        // adds it explicitly. Consult GO only when the other ontologies came up empty: it is the
        // largest, slowest index and the fallback of last resort, and searching it on every query
        // holds the request's read-only DB connection long enough to starve the pool under load.
        // A caller that explicitly wants GO (e.g. the Visualize picker filtering to the GO_ prefix)
        // passes forceGeneOntology=true to consult GO regardless of what the other ontologies returned.
        if ( ( fromOntologies.isEmpty() || forceGeneOntology ) && !useNeuroCartaOntology && geneOntologyService.isOntologyLoaded() ) {
            try {
                Collection<OntologySearchResult<OntologyTerm>> goTerms = ontologyCache.findTerm( geneOntologyService, searchQuery, maxResults );
                List<CharacteristicValueObject> combined = new ArrayList<>( fromOntologies );
                for ( OntologySearchResult<OntologyTerm> hit : goTerms ) {
                    OntologyTerm t = hit.getResult();
                    if ( t.getLabel() == null || characteristicFromDatabaseWithValueUri.get( t.getUri() ) != null ) {
                        continue;
                    }
                    combined.add( new CharacteristicValueObject( t.getLabel().toLowerCase(), t.getUri() ) );
                }
                return combined;
            } catch ( OntologySearchException e ) {
                throw convertBaseCodeOntologySearchExceptionToSearchException( e, searchQuery );
            }
        }
        return fromOntologies;
    }

    /**
     * Allow us to store gene information as a characteristic associated with our entities. This doesn't work so well
     * for non-ncbi genes.
     */
    private Characteristic gene2Characteristic( Gene g ) {
        Characteristic vc = Characteristic.Factory.newInstance();
        vc.setCategory( "gene" );
        vc.setCategoryUri( "http://purl.org/commons/hcls/gene" );
        vc.setValue( g.getOfficialSymbol() + " [" + g.getTaxon().getCommonName() + "]" + " " + g.getOfficialName() );
        vc.setDescription( g.toString() );
        if ( g.getNcbiGeneId() != null ) {
            vc.setValueUri( Gene.NCBI_URI_PREFIX + g.getNcbiGeneId() );
        }
        return vc;
    }

    private void initializeCategoryTerms() throws IOException {
        Set<OntologyTermSimple> categoryTerms = new HashSet<>();
        Resource resource = new ClassPathResource( "/ubic/gemma/core/ontology/EFO.factor.categories.txt" );
        try ( BufferedReader reader = new BufferedReader( new InputStreamReader( resource.getInputStream(), StandardCharsets.UTF_8 ) ) ) {
            String line;
            while ( ( line = reader.readLine() ) != null ) {
                if ( line.startsWith( "#" ) || StringUtils.isEmpty( line ) )
                    continue;
                String[] f = StringUtils.split( line, '\t' );
                if ( f.length < 2 ) {
                    continue;
                }
                categoryTerms.add( new OntologyTermSimple( f[0], f[1] ) );
            }
            this.categoryTerms = Collections.unmodifiableSet( categoryTerms );
        }
        if ( autoLoadOntologies && !experimentalFactorOntologyService.isEnabled() ) {
            OntologyServiceImpl.log.warn( String.format( "%s is not enabled; using light-weight placeholder for categories.",
                    experimentalFactorOntologyService ) );
        }
    }


    private void initializeRelationTerms() throws IOException {
        Set<OntologyPropertySimple> relationTerms = new HashSet<>();
        Resource resource = new ClassPathResource( "/ubic/gemma/core/ontology/Relation.terms.txt" );
        try ( BufferedReader reader = new BufferedReader( new InputStreamReader( resource.getInputStream(), StandardCharsets.UTF_8 ) ) ) {
            String line;
            while ( ( line = reader.readLine() ) != null ) {
                if ( line.startsWith( "#" ) || StringUtils.isEmpty( line ) )
                    continue;
                String[] f = StringUtils.split( line, '\t' );
                if ( f.length < 2 ) {
                    continue;
                }
                relationTerms.add( new OntologyPropertySimple( f[0], f[1] ) );
            }
            this.relationTerms = Collections.unmodifiableSet( relationTerms );
        }
    }

    /**
     * given a collection of characteristics add them to the correct List
     */
    private void putCharacteristicsIntoSpecificList( String searchQuery,
            Collection<CharacteristicValueObject> characteristics,
            Collection<CharacteristicValueObject> characteristicsWithExactMatch,
            Collection<CharacteristicValueObject> characteristicsStartWithQuery,
            Collection<CharacteristicValueObject> characteristicsSubstring,
            Collection<CharacteristicValueObject> characteristicsNoRuleFound ) {

        for ( CharacteristicValueObject cha : characteristics ) {
            // Case 1, exact match
            if ( cha.getValue().equalsIgnoreCase( searchQuery ) ) {
                characteristicsWithExactMatch.add( cha );
            }
            // Case 2, starts with a substring of the word
            else if ( cha.getValue().toLowerCase().startsWith( searchQuery.toLowerCase() ) ) {
                characteristicsStartWithQuery.add( cha );
            }
            // Case 3, contains a substring of the word
            else if ( cha.getValue().toLowerCase().contains( searchQuery.toLowerCase() ) ) {
                characteristicsSubstring.add( cha );
            } else {
                characteristicsNoRuleFound.add( cha );
            }
        }
    }

    /**
     * Look for genes, but only for certain category Uris (genotype, etc.)
     *
     * @param taxon         okay if null, but then all matches returned.
     * @param searchResults added to this
     */
    private void searchForGenes( String queryString, @Nullable Taxon taxon,
            Map<String, CharacteristicValueObject> searchResults ) throws SearchException {

        SearchSettings ss = SearchSettings.builder()
                .query( queryString )
                .taxonConstraint( taxon )
                .resultType( Gene.class )
                .build();
        SearchService.SearchResultMap geneResults = this.searchService.search( ss.withFillResults( true ).withMode( SearchSettings.SearchMode.BALANCED ) );

        for ( SearchResult<Gene> sr : geneResults.getByResultObjectType( Gene.class ) ) {
            if ( sr.getResultObject() == null ) {
                log.warn( String.format( "There is no gene with ID=%d (in response to search for %s) - index out of date?",
                        sr.getResultId(), queryString ) );
                continue;
            }
            Gene g = sr.getResultObject();
            if ( OntologyServiceImpl.log.isDebugEnabled() )
                OntologyServiceImpl.log.debug( "Search for " + queryString + " returned: " + g );
            searchResults.put( this.gene2Characteristic( g ).getValue(), new CharacteristicValueObject( this.gene2Characteristic( g ) ) );
        }
    }

    /**
     * Organize the list into 3 parts. Want to get the exact match showing up on top
     */
    static Comparator<CharacteristicValueObject> getCharacteristicComparator( String searchTerm ) {
        return Comparator
                // never show free-text terms
                .comparing( ( CharacteristicValueObject c ) -> c.getValueUri() != null, Comparator.reverseOrder() )
                .thenComparingInt( ( CharacteristicValueObject s ) -> {
                    String uri = s.getValueUri();
                    String value = s.getValue();
                    String q = searchTerm.trim().toLowerCase();
                    if ( ( uri != null && uri.equalsIgnoreCase( q ) )
                            || ( value != null && value.equalsIgnoreCase( q ) ) ) {
                        return 0; // exact match
                    } else if ( value != null && value.toLowerCase().startsWith( q ) ) {
                        return 1; // prefix match
                    } else if ( value != null && value.toLowerCase().contains( q ) ) {
                        return 2; // somewhere
                    } else {
                        return 3; // not mentioned at all!
                    }
                } )
                .thenComparing( CharacteristicValueObject::getNumTimesUsed, Comparator.reverseOrder() )            // most frequently used first
                .thenComparing( CharacteristicValueObject::isAlreadyPresentInDatabase, Comparator.reverseOrder() ) // already used terms first
                .thenComparing( c -> c.getValue() != null ? c.getValue().length() : null, Comparator.nullsLast( Comparator.naturalOrder() ) ); // shorter term first
    }

    /**
     * The ontologies a URI-addressed lookup may consult: the fan-out list plus Gene Ontology.
     * <p>
     * GO is removed from {@code ontologyServices} in {@link #afterPropertiesSet()}, which took it out of
     * <em>every</em> fan-out at once — search, the parent/child walk, and plain URI resolution alike. The
     * documented reason to hold GO back is the cost of SEARCHING it: it is the largest and slowest index, and
     * sweeping it on every query holds the request's read-only DB connection long enough to starve the pool
     * (see {@code findTermsInOntologies}, where it stays a zero-hits fallback). Resolving a URI carries none
     * of that — it is a lookup against a model already in memory.
     * <p>
     * The effect of not separating the two was that {@code /annotations/term} answered "no such term" for a
     * GO URI while {@code /admin/ontologies} reported GO {@code loaded: true} — reported for
     * {@code GO_0007610}, reached as the parent of {@code EFO_0002756 fasting}. A cross-vocabulary parent
     * that resolves to no label is also dropped by {@link #getTerms}, so the walk returned a bare URI.
     * <p>
     * 🛑 Deliberately NOT extended to the parent/child walk: a transitive ancestor walk into GO's DAG is a
     * real cost, and cross-vocabulary edges can now reach GO from ordinary terms.
     */
    private List<ubic.gemma.core.ontology.providers.OntologyService> uriAddressableOntologyServices() {
        if ( geneOntologyService == null || !geneOntologyService.isOntologyLoaded() ) {
            return ontologyServices;
        }
        List<ubic.gemma.core.ontology.providers.OntologyService> services = new ArrayList<>( ontologyServices.size() + 1 );
        services.addAll( ontologyServices );
        services.add( geneOntologyService );
        return services;
    }

    /**
     * Find the first non-null result among loaded ontology services.
     */
    @Nullable
    private <T> T findFirst( Function<ubic.gemma.core.ontology.providers.OntologyService, T> function, String query, long timeoutMs ) throws TimeoutException {
        return findFirst( function, ontologyServices, query, timeoutMs );
    }

    @Nullable
    private <T> T findFirst( Function<ubic.gemma.core.ontology.providers.OntologyService, T> function, List<ubic.gemma.core.ontology.providers.OntologyService> services, String query, long timeoutMs ) throws TimeoutException {
        StopWatch timer = StopWatch.createStarted();
        List<Future<T>> futures = new ArrayList<>( services.size() );
        List<Object> objects = new ArrayList<>( services.size() );
        ExecutorCompletionService<T> completionService = new ExecutorCompletionService<>( taskExecutor );
        for ( ubic.gemma.core.ontology.providers.OntologyService service : services ) {
            if ( service.isOntologyLoaded() ) {
                futures.add( completionService.submit( () -> function.apply( service ) ) );
                objects.add( service );
            }
        }
        try {
            for ( int i = 0; i < futures.size(); i++ ) {
                T result = pollCompletionService( completionService, "Finding first result for " + query, futures, objects, timeoutMs - timer.getTime() );
                if ( result != null ) {
                    return result;
                }
            }
            return null;
        } catch ( InterruptedException e ) {
            Thread.currentThread().interrupt();
            log.warn( "Current thread was interrupted while finding first result for " + query + ", will return null.", e );
            return null;
        } catch ( ExecutionException e ) {
            if ( e.getCause() instanceof RuntimeException ) {
                throw ( RuntimeException ) e.getCause();
            } else {
                throw new RuntimeException( e.getCause() );
            }
        } finally {
            for ( Future<?> future : futures ) {
                if ( !future.isDone() ) {
                    // a thread cannot be interrupted as it might close the Lucene index, see https://github.com/PavlidisLab/Gemma/issues/1257 for details
                    future.cancel( false );
                }
            }
        }
    }

    /**
     * Similar to {@link #combineInThreads(CallableWithOntologyService, String, long)}, but also handles {@link OntologySearchException}.
     */
    private <T> List<T> searchInThreads( CallableWithOntologyService<Collection<T>> function, String query, long timeoutMs ) throws SearchException {
        return searchInThreads( function, ontologyServices, query, timeoutMs );
    }

    private <T> List<T> searchInThreads( CallableWithOntologyService<Collection<T>> function, List<ubic.gemma.core.ontology.providers.OntologyService> ontologyServices, String query, long timeoutMs ) throws SearchException {
        try {
            return combineInThreads( function, ontologyServices, query, timeoutMs );
        } catch ( TimeoutException e ) {
            throw new SearchTimeoutException( "Ontology search timed out for querying " + query, e );
        } catch ( RuntimeException e ) {
            if ( e.getCause() instanceof OntologySearchException ) {
                // unwrap the exception
                throw convertBaseCodeOntologySearchExceptionToSearchException( ( OntologySearchException ) e.getCause(), query );
            } else {
                throw e;
            }
        }
    }

    @FunctionalInterface
    private interface CallableWithOntologyService<T> {
        T call( ubic.gemma.core.ontology.providers.OntologyService service ) throws Exception;
    }

    /**
     * A hit plus the tier of the source that produced it, so one parallel fan-out can serve both
     * groups and the split is applied when ranking rather than by searching twice.
     */
    private static final class SourcedTerm {
        final OntologySearchResult<OntologyTerm> result;
        final boolean supplementary;

        SourcedTerm( OntologySearchResult<OntologyTerm> result, boolean supplementary ) {
            this.result = result;
            this.supplementary = supplementary;
        }
    }

    private <T> List<T> combineInThreads( CallableWithOntologyService<Collection<T>> work, String query, long timeoutMs ) throws TimeoutException {
        return combineInThreads( work, ontologyServices, query, timeoutMs );
    }

    /**
     * Apply a given function to all the loaded ontology service and combine the results in a set.
     * <p>
     * The functions are evaluated using Gemma's short-lived task executor.
     */
    private <T> List<T> combineInThreads( CallableWithOntologyService<Collection<T>> work, List<ubic.gemma.core.ontology.providers.OntologyService> ontologyServices, String query, long timeoutMs ) throws TimeoutException {
        StopWatch timer = StopWatch.createStarted();
        List<Future<Collection<T>>> futures = new ArrayList<>( ontologyServices.size() );
        List<Object> objects = new ArrayList<>( ontologyServices.size() );
        ExecutorCompletionService<Collection<T>> completionService = new ExecutorCompletionService<>( taskExecutor );
        for ( ubic.gemma.core.ontology.providers.OntologyService os : ontologyServices ) {
            if ( os.isOntologyLoaded() ) {
                futures.add( completionService.submit( () -> work.call( os ) ) );
                objects.add( os );
            }
        }
        List<T> children = new ArrayList<>();
        try {
            for ( int i = 0; i < futures.size(); i++ ) {
                children.addAll( pollCompletionService( completionService, "Combining all the results for " + query, futures, objects, Math.max( timeoutMs - timer.getTime(), 0 ) ) );
            }
        } catch ( InterruptedException e ) {
            Thread.currentThread().interrupt();
            log.warn( "Current thread was interrupted while finding first result for " + query + ", will return nothing.", e );
            return children;
        } catch ( ExecutionException e ) {
            if ( e.getCause() instanceof RuntimeException ) {
                throw ( RuntimeException ) e.getCause();
            } else {
                throw new RuntimeException( e.getCause() );
            }
        } finally {
            for ( Future<?> future : futures ) {
                if ( !future.isDone() ) {
                    // a thread cannot be interrupted as it might close the Lucene index, see https://github.com/PavlidisLab/Gemma/issues/1257 for details
                    future.cancel( false );
                }
            }
        }
        return children;
    }

    /**
     * Poll the next available future from the given completion service.
     *
     * @param completionService the completion service to poll from
     * @param description       a description of the task being waited for logging purposes
     * @param futures           the list of futures being awaited
     * @param objects           the list of objects corresponding to the futures for logging purposes
     * @param timeoutMs         the amount of time to wait until a {@link TimeoutException} is raised, in milliseconds
     */
    private <T> T pollCompletionService( ExecutorCompletionService<T> completionService, String description, List<Future<T>> futures, List<?> objects, long timeoutMs ) throws InterruptedException, ExecutionException, TimeoutException {
        Assert.isTrue( futures.size() == objects.size(), "The number of futures must match the number of descriptive objects." );
        Assert.isTrue( timeoutMs >= 0, "The timeout must be zero or greater." );
        StopWatch timer = StopWatch.createStarted();
        Future<T> future;
        double recheckMs = Math.min( checkFrequencyMillis, timeoutMs );
        while ( ( future = completionService.poll( ( long ) recheckMs, TimeUnit.MILLISECONDS ) ) == null ) {
            long remainingTimeMs = Math.max( timeoutMs - timer.getTime(), 0 );
            long i = futures.stream().filter( Future::isDone ).count();
            String message = String.format( "%s is taking too long (%d/%d completed so far, %s elapsed). The following tasks %s:%n\t%s",
                    description, i, futures.size(), timer,
                    remainingTimeMs > 0 ? "are still running" : "will be cancelled",
                    futures.stream()
                            .filter( f -> !f.isDone() )
                            .map( futures::indexOf )
                            .map( objects::get )
                            .map( Object::toString )
                            .collect( Collectors.joining( "\n\t" ) ) );
            if ( remainingTimeMs > 0 ) {
                log.warn( message );
            } else {
                throw new TimeoutException( message );
            }
            recheckMs = Math.min( recheckMs * exponentialBackoff, remainingTimeMs );
        }
        return future.get();
    }

    /**
     * Convert a basecode ontology search failure into the search-layer exception.
     * <p>
     * A Lucene {@link ParseException} anywhere in the cause chain means the query itself could not be
     * parsed, which is caller input rather than a server fault. Reporting that as a plain
     * {@link SearchException} is what made {@code /annotations/search} answer 500 for a query carrying a
     * bare boolean keyword, while the callers' existing {@code catch ( ParseSearchException )} -> 400
     * sat unused. The retry in {@code LuceneOntologySearchIndex} escapes reserved CHARACTERS, which
     * cannot neutralize the AND/OR/NOT keywords, so the reattempt re-throws the same ParseException.
     *
     * @param query the query as the caller supplied it -- it is echoed back on a 400, so callers must
     *              pass the original rather than an internally rewritten form
     */
    private SearchException convertBaseCodeOntologySearchExceptionToSearchException( OntologySearchException e, String query ) {
        String message = "Ontology search failed for query: " + query;
        for ( Throwable t : ExceptionUtils.getThrowableList( e ) ) {
            if ( t instanceof ParseException ) {
                return new LuceneParseSearchException( query, message, ( ParseException ) t );
            }
        }
        return new SearchException( message, e );
    }

    @Nullable
    private static String prepareDatabaseLikeQuery( String query ) {
        if ( query == null ) return null;
        String trimmed = query.trim();
        if ( trimmed.isEmpty() ) return null;
        String escaped = trimmed.replace( "\\", "\\\\" ).replace( "%", "\\%" ).replace( "_", "\\_" );
        return escaped + "%";
    }
}