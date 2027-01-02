/*
 * The Gemma project.
 *
 * Copyright (c) 2026 University of British Columbia
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 */
package ubic.gemma.persistence.service.common.description;

import org.hibernate.Hibernate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ubic.gemma.model.common.Identifiable;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.expression.experiment.FactorValue;
import ubic.gemma.model.expression.experiment.Statement;
import ubic.gemma.model.genome.Taxon;
import ubic.gemma.persistence.service.expression.experiment.StatementDao;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static ubic.gemma.persistence.util.QueryUtils.escapeLike;

/**
 * Implementation of {@link CharacteristicReadService}.
 * <p>
 * All public methods are {@code @Transactional(readOnly = true)}. ACL enforcement is the
 * responsibility of the facade {@link CharacteristicService} interface -- this class is
 * unsecured at the AOP boundary on purpose, so intra-{@code gemma-core} callers can
 * bypass duplicate ACL checks once authenticated.
 *
 * @see CharacteristicService
 */
@Service("characteristicReadService")
public class CharacteristicReadServiceImpl implements CharacteristicReadService {

    private final CharacteristicDao characteristicDao;
    private final StatementDao statementDao;

    @Autowired
    public CharacteristicReadServiceImpl( CharacteristicDao characteristicDao, StatementDao statementDao ) {
        this.characteristicDao = characteristicDao;
        this.statementDao = statementDao;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Characteristic> browse( int start, int limit ) {
        return this.characteristicDao.browse( start, limit );
    }

    @Override
    @Transactional(readOnly = true)
    public List<Characteristic> browse( int start, int limit, String sortField, boolean descending ) {
        return this.characteristicDao.browse( start, limit, sortField, descending );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Class<? extends Identifiable>, Map<String, Set<ExpressionExperiment>>> findExperimentsByUris( Collection<String> uris, boolean includeSubjects, boolean includePredicates, boolean includeObjects, @Nullable Taxon taxon, int limit, boolean loadEEs, boolean rankByLevel ) {
        if ( loadEEs ) {
            return this.characteristicDao.findExperimentsByUris( uris, includeSubjects, includePredicates, includeObjects, taxon, limit, rankByLevel );
        } else {
            return this.characteristicDao.findExperimentReferencesByUris( uris, includeSubjects, includePredicates, includeObjects, taxon, limit, rankByLevel );
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> countExperimentsByUris( Collection<String> uris, boolean includeSubjects, boolean includePredicates, boolean includeObjects, @Nullable Taxon taxon, Collection<Long> excludedExperimentIds ) {
        return this.characteristicDao.countExperimentsByUris( uris, includeSubjects, includePredicates, includeObjects, taxon, excludedExperimentIds );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> countExperimentsByUris( Collection<String> uris, boolean includeSubjects, boolean includePredicates, boolean includeObjects, boolean includeCategories, @Nullable Taxon taxon, Collection<Long> excludedExperimentIds ) {
        return this.characteristicDao.countExperimentsByUris( uris, includeSubjects, includePredicates, includeObjects, includeCategories, taxon, excludedExperimentIds );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Characteristic> findByParentClasses( @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, @Nullable String category, int maxResults ) {
        return this.characteristicDao.findByParentClasses( parentClasses, includeNoParents, category, maxResults );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Characteristic> findByUri( String uri, @Nullable String category, @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, int maxResults ) {
        return this.characteristicDao.findByUri( uri, category, parentClasses, includeNoParents, maxResults );
    }

    @Nullable
    @Override
    @Transactional(readOnly = true)
    public Characteristic findBestByUri( String uri ) {
        return this.characteristicDao.findBestByUri( uri );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, CharacteristicDao.UsageExample> findRepresentativeUsageByValueUris( Collection<String> valueUris ) {
        return this.characteristicDao.findRepresentativeUsageByValueUris( valueUris );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Characteristic> findByValueStartingWith( String search, @Nullable String category, @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, int maxResults ) {
        return this.characteristicDao.findByValueLike( escapeLike( search ) + '%', category, parentClasses, includeNoParents, maxResults );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Characteristic> findByValueLike( String search, @Nullable String category, @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, int maxResults ) {
        return this.characteristicDao.findByValueLike( search, category, parentClasses, includeNoParents, maxResults );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Characteristic> findByValueUriOrValueStartingWith( String search, @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents ) {
        Map<String, Characteristic> results = new HashMap<>();
        results.putAll( this.characteristicDao.findByValueLikeGroupedByNormalizedValue( escapeLike( search ) + '%', parentClasses, includeNoParents ) );
        // will override term found by like with an exact URI match if they have the same normalized value
        results.putAll( this.characteristicDao.findByValueUriGroupedByNormalizedValue( search, parentClasses, includeNoParents ) );
        return results;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> countByValueUri( Collection<String> uris, @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents ) {
        return this.characteristicDao.countByValueUriGroupedByNormalizedValue( uris, parentClasses, includeNoParents );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Map<String, Long>> findEeCountsByUriGroupedByCategory( Collection<String> uris ) {
        return this.characteristicDao.findEeCountsByUriGroupedByCategory( uris );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> findEeCountsByUriForOriginalValue( Collection<String> uris, String originalValue ) {
        return this.characteristicDao.findEeCountsByUriForOriginalValue( uris, originalValue );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Long> findEeCountsByUriForOriginalValue( Collection<String> uris, String originalValue, Collection<Long> excludedExperimentIds ) {
        return this.characteristicDao.findEeCountsByUriForOriginalValue( uris, originalValue, excludedExperimentIds );
    }

    @Override
    @Transactional(readOnly = true)
    public List<CharacteristicDao.PriorCurationUsage> findPriorCurationByOriginalValue( String originalValue, int maxResults, Collection<Long> excludedExperimentIds ) {
        return this.characteristicDao.findPriorCurationByOriginalValue( originalValue, maxResults, excludedExperimentIds );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> findValueGroupedByValueUri( @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, boolean includePredicates, boolean includeObjects, int maxResults ) {
        return this.characteristicDao.findValueGroupedByValueUri( parentClasses, includeNoParents, includePredicates, includeObjects, maxResults );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> findCategoryGroupedByCategoryUri( @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, int maxResults ) {
        return this.characteristicDao.findCategoryGroupedByCategoryUri( parentClasses, includeNoParents, maxResults );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Characteristic> findByUriInAnySlot( String uri ) {
        return this.characteristicDao.findByUriInAnySlot( uri );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Long> findExperimentIdsByUriInAnySlot( String uri ) {
        return this.characteristicDao.findExperimentIdsByUriInAnySlot( uri );
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Characteristic, Identifiable> getParents( Collection<Characteristic> characteristics, @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, boolean thawParents ) {
        Map<Characteristic, Identifiable> charToParent = characteristicDao.getParents( characteristics, parentClasses, includeNoParents );
        if ( thawParents ) {
            // batch-load all the proxies
            for ( Map.Entry<Characteristic, Identifiable> entry : charToParent.entrySet() ) {
                Identifiable parent = entry.getValue();
                Hibernate.initialize( parent );
                if ( parent instanceof FactorValue ) {
                    Hibernate.initialize( ( ( FactorValue ) parent ).getExperimentalFactor() );
                }
            }
        }
        return charToParent;
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Characteristic> findByCategoryStartingWith( String query, @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, int maxResults ) {
        return this.characteristicDao.findByCategoryLike( escapeLike( query ) + "%", parentClasses, includeNoParents, maxResults );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Characteristic> findByCategoryUri( String query, @Nullable Collection<Class<? extends Identifiable>> parentClasses, boolean includeNoParents, int maxResults ) {
        return this.characteristicDao.findByCategoryUri( query, parentClasses, includeNoParents, maxResults );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<? extends Characteristic> findByAnyValue( String value ) {
        Collection<Characteristic> results = new HashSet<>();
        results.addAll( this.characteristicDao.findByCategory( value ) );
        results.addAll( this.characteristicDao.findByValue( value ) );
        results.addAll( this.statementDao.findByPredicate( value ) );
        results.addAll( this.statementDao.findByObject( value ) );
        return results;
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<? extends Characteristic> findByAnyValueStartingWith( String value ) {
        Collection<Characteristic> results = new HashSet<>();
        String query = escapeLike( value ) + "%";
        results.addAll( this.characteristicDao.findByCategoryLike( query, null, true, -1 ) );
        results.addAll( this.characteristicDao.findByValueLike( query, null, null, true, -1 ) );
        results.addAll( this.statementDao.findByPredicateLike( query ) );
        results.addAll( this.statementDao.findByObjectLike( query ) );
        return results;
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<? extends Characteristic> findByAnyUri( String uri ) {
        Collection<Characteristic> results = new HashSet<>();
        results.addAll( this.characteristicDao.findByCategoryUri( uri, null, true, -1 ) );
        results.addAll( this.characteristicDao.findByUri( uri, null, null, true, -1 ) );
        results.addAll( this.statementDao.findByPredicateUri( uri ) );
        results.addAll( this.statementDao.findByObjectUri( uri ) );
        return results;
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Statement> findByPredicate( String value ) {
        return this.statementDao.findByPredicate( value );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Statement> findByPredicateUri( String uri ) {
        return this.statementDao.findByPredicateUri( uri );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Statement> findByObject( String value ) {
        return this.statementDao.findByObject( value );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Statement> findByObjectUri( String uri ) {
        return this.statementDao.findByObjectUri( uri );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<Characteristic> load( Collection<Long> ids ) {
        return this.characteristicDao.load( ids );
    }
}
