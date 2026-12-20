package ubic.gemma.persistence.service;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.transaction.annotation.Transactional;
import ubic.gemma.core.util.ListUtils;
import ubic.gemma.model.common.Identifiable;

import javax.annotation.CheckReturnValue;
import org.springframework.lang.NonNull;
import javax.annotation.OverridingMethodsMustInvokeSuper;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static java.util.Objects.requireNonNull;

/**
 * Base for all services handling DAO access.
 *
 * @param <O> the Identifiable Object type that this service is handling.
 * @author tesarst
 */
public abstract class AbstractService<O extends Identifiable> implements BaseService<O> {

    protected static final Log log = LogFactory.getLog( AbstractService.class );

    private final BaseDao<O> mainDao;

    protected AbstractService( BaseDao<O> mainDao ) {
        this.mainDao = mainDao;
    }

    @Override
    public Class<? extends O> getElementClass() {
        return mainDao.getElementClass();
    }

    @Override
    @Transactional(readOnly = true)
    public O find( O entity ) {
        return mainDao.find( entity );
    }

    @NonNull
    @Override
    @Transactional(readOnly = true)
    public O findOrFail( O entity ) {
        return requireNonNull( mainDao.find( entity ),
                String.format( "No %s matching %s could be found.", mainDao.getElementClass().getName(), entity ) );
    }

    @Override
    @Transactional
    public O findOrCreate( O entity ) {
        return mainDao.findOrCreate( entity );
    }

    @Override
    @Transactional
    public Collection<O> create( Collection<O> entities ) {
        return mainDao.create( entities );
    }

    @Override
    @Transactional
    @OverridingMethodsMustInvokeSuper
    public O create( O entity ) {
        return mainDao.create( entity );
    }

    @Override
    @Transactional
    public Collection<O> save( Collection<O> entities ) {
        return mainDao.save( entities );
    }

    @Override
    @Transactional
    @OverridingMethodsMustInvokeSuper
    public O save( O entity ) {
        return mainDao.save( entity );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<O> load( Collection<Long> ids ) {
        return mainDao.load( ids );
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<O> loadOrFail( Collection<Long> ids ) throws NullPointerException {
        return loadOrFail( ids, NullPointerException::new );
    }

    @Override
    @Transactional(readOnly = true)
    public <T extends Exception> Collection<O> loadOrFail( Collection<Long> ids, Function<String, T> exceptionSupplier ) throws T {
        ids = new HashSet<>( ids );
        Collection<O> result = load( ids );
        if ( result.size() < ids.size() ) {
            for ( O o : result ) {
                ids.remove( o.getId() );
            }
            throw exceptionSupplier.apply( String.format( "No %s with IDs %s found.",
                    mainDao.getElementClass().getName(),
                    ids.stream().sorted().map( String::valueOf ).collect( Collectors.joining( ", " ) ) ) );
        }
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public O load( Long id ) {
        return mainDao.load( id );
    }

    @NonNull
    @Override
    @Transactional(readOnly = true)
    public O loadOrFail( Long id ) {
        return loadOrFail( id, NullPointerException::new,
                String.format( "No %s with ID %d.", mainDao.getElementClass().getName(), id ) );
    }

    @NonNull
    @Override
    @Transactional(readOnly = true)
    public <T extends Exception> O loadOrFail( Long id, Supplier<T> exceptionSupplier ) throws T {
        O entity = mainDao.load( id );
        if ( entity == null ) {
            throw exceptionSupplier.get();
        }
        return entity;
    }

    @NonNull
    @Override
    @Transactional(readOnly = true)
    public <T extends Exception> O loadOrFail( Long id, Function<String, T> exceptionSupplier ) throws T {
        O entity = mainDao.load( id );
        if ( entity == null ) {
            throw exceptionSupplier.apply( String.format( "No %s with ID %d.", mainDao.getElementClass().getName(), id ) );
        }
        return entity;
    }

    @NonNull
    @Override
    @Transactional(readOnly = true)
    public <T extends Exception> O loadOrFail( Long id, Function<String, T> exceptionSupplier, String message ) throws T {
        O entity = mainDao.load( id );
        if ( entity == null ) {
            throw exceptionSupplier.apply( message );
        }
        return entity;
    }

    @Override
    @Transactional(readOnly = true)
    public Collection<O> loadAll() {
        return mainDao.loadAll();
    }

    @Override
    @Transactional(readOnly = true)
    public long countAll() {
        return this.mainDao.countAll();
    }

    @Override
    @Transactional(readOnly = true)
    public Stream<O> streamAll() {
        return mainDao.streamAll();
    }

    @Override
    @Transactional(readOnly = true)
    public Stream<O> streamAll( boolean createNewSession ) {
        return mainDao.streamAll( createNewSession );
    }

    @Override
    @Transactional
    public void remove( Collection<O> entities ) {
        mainDao.remove( entities );
    }

    @Override
    @Transactional
    @OverridingMethodsMustInvokeSuper
    public void remove( O entity ) {
        mainDao.remove( entity );
    }

    @Override
    @Transactional
    public void update( Collection<O> entities ) {
        mainDao.update( entities );
    }

    @Override
    @Transactional
    @OverridingMethodsMustInvokeSuper
    public void update( O entity ) {
        mainDao.update( entity );
    }

    /**
     * Ensure that a given entity is in the current session.
     * <p>
     * If not found in the current session, it will be retrieved from the persistent storage.
     * @deprecated avoid using this if possible and ensure that all operations are properly enclosed by a single
     *             Hibernate session
     */
    @Deprecated
    @CheckReturnValue
    protected O ensureInSession( O entity ) {
        // Tolerate null so test teardown can pass possibly-already-removed references without a
        // pre-check. Pre-Phase-2 ensureInSession was a guarded `if (entity == null) return null;`
        // path; the rewrite during the JPA-Criteria/Metamodel refactor dropped that. Re-add it —
        // callers that need to fail loud on null can do so explicitly via Assert.notNull.
        if ( entity == null ) {
            return null;
        }
        Long id = entity.getId();
        if ( id == null )
            return entity; // transient
        return requireNonNull( mainDao.load( id ),
                String.format( "No %s with ID %d.", mainDao.getElementClass().getName(), id ) );
    }

    /**
     * Ensure that a collection of entities are in the current session.
     * <p>
     * Implementation note: if all entities are already in the session - or are transient, this call is very fast and
     * does not involve any database interaction, otherwise the persistent entities are fetched in bulk.
     * @see #ensureInSession(Identifiable)
     * @deprecated avoid using this if possible and ensure that all operations are properly enclosed by a single
     *             Hibernate session
     */
    @Deprecated
    @CheckReturnValue
    protected Collection<O> ensureInSession( Collection<O> entities ) {
        boolean allEntitiesAlreadyInSession = true;
        for ( O e : entities ) {
            O se = ensureInSession( e );
            if ( e != se ) {
                allEntitiesAlreadyInSession = false;
                break;
            }
        }

        // no need to sort or fetch anything, just return the input
        if ( allEntitiesAlreadyInSession ) {
            log.debug( String.format( "All %d %s entities were already in the session; returning early.",
                    entities.size(), getElementClass().getName() ) );
            return entities;
        }

        // bulk load the remaining persistent entities (if any)
        Set<Long> ids = new HashSet<>( entities.size() );
        List<O> result = new ArrayList<>( entities.size() );
        for ( O f : entities ) {
            if ( f.getId() == null ) {
                result.add( f ); // transient
            } else {
                ids.add( f.getId() );
            }
        }
        if ( !ids.isEmpty() ) {
            log.debug( String.format( "%d %s entities will be loaded from persistent storage.",
                    ids.size(), getElementClass().getName() ) );
            result.addAll( mainDao.load( ids ) );
        }

        // Index by ID rather than by entity: the input may be detached, and hashing an entity can touch an
        // uninitialized association (DataVector.hashCode reads its experiment) and fail with no session.
        Map<Object, Integer> ix;
        try {
            List<Object> keys = new ArrayList<>( entities.size() );
            for ( O e : entities ) {
                keys.add( orderKey( e ) );
            }
            ix = ListUtils.indexOfElements( keys );
        } catch ( RuntimeException e ) {
            log.warn( String.format( "Failed to create index of elements for a collection of %d %s; the resulting output will not be sorted.",
                    entities.size(), mainDao.getElementClass().getName() ), e );
            return result;
        }

        // sort entries according to the input collection order
        result.sort( Comparator.comparingInt( e -> ix.get( orderKey( e ) ) ) );

        return result;
    }

    private Object orderKey( O entity ) {
        Long id = entity.getId();
        return id != null ? id : entity;
    }
}
