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
package ubic.gemma.persistence.service.common.auditAndSecurity.curation;

import org.hibernate.SessionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Repository;
import ubic.gemma.model.common.auditAndSecurity.Contact;
import ubic.gemma.model.common.auditAndSecurity.curation.Ticket;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketEvent;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketEventType;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketPriority;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketProgressValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketSearchHitValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketState;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketSummaryForTargetValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTargetStatus;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTargetType;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketType;
import ubic.gemma.persistence.service.AbstractDao;
import ubic.gemma.persistence.util.Cursor;
import ubic.gemma.persistence.util.CursorPage;
import ubic.gemma.persistence.util.Sort;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static ubic.gemma.persistence.util.QueryUtils.escapeLike;
import static ubic.gemma.persistence.util.QueryUtils.optimizeParameterList;

/**
 * Hibernate implementation of {@link TicketDao}. Mirrors the lightweight CRUD
 * + a-couple-of-finder shape of {@code BlacklistedEntityDaoImpl}.
 *
 * @author paul
 */
@Repository
public class TicketDaoImpl extends AbstractDao<Ticket> implements TicketDao {

    @Autowired
    public TicketDaoImpl( SessionFactory sessionFactory ) {
        super( Ticket.class, sessionFactory );
    }

    @Override
    public List<Ticket> findOpenForTarget( TicketTargetType targetType, Long targetId ) {
        //noinspection unchecked
        return ( List<Ticket> ) this.getSessionFactory().getCurrentSession().createQuery(
                        "select distinct t from Ticket t "
                                + "join t.targets tt "
                                + "where tt.targetType = :tt "
                                + "and tt.targetId = :tid "
                                + "and t.state in :openStates" )
                .setParameter( "tt", targetType )
                .setParameter( "tid", targetId )
                .setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) )
                .list();
    }

    @Override
    public Map<Long, List<TicketSummaryForTargetValueObject>> findOpenSummariesForTargets( TicketTargetType targetType,
            Collection<Long> targetIds ) {
        if ( targetIds.isEmpty() ) {
            // An empty `in` list is not valid HQL, and the answer is knowable without asking.
            return Collections.emptyMap();
        }
        // Scope deliberately identical to findOpenForTarget — same (targetType, targetId) predicate over
        // t.targets, same OPEN/IN_PROGRESS restriction, scratchpads included. A dataset's glyph on a list
        // and its drawer come from the two routes, so a difference here would read as a bug in one of them.
        // targetId and the target's status trail the shared select list, so the leading columns stay
        // exactly what fromRow consumes. The status is per-TARGET and so is not on the shared VO --
        // see TicketSummaryForTargetValueObject for why it is a subtype rather than a nullable field.
        //noinspection unchecked
        List<Object[]> rows = ( List<Object[]> ) this.getSessionFactory().getCurrentSession().createQuery(
                        "select " + SEARCH_HIT_SELECT_LIST + ", tgt.targetId, tgt.status "
                                + "from Ticket t "
                                + "join t.targets tgt "
                                + "where tgt.targetType = :targetType "
                                + "and tgt.targetId in :targetIds "
                                + "and t.state in :openStates "
                                + "order by t.updatedAt desc" )
                .setParameter( "targetType", targetType )
                .setParameterList( "targetIds", optimizeParameterList( targetIds ) )
                .setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) )
                .list();
        Map<Long, List<TicketSummaryForTargetValueObject>> out = new LinkedHashMap<>();
        for ( Object[] row : rows ) {
            Long targetId = ( Long ) row[SEARCH_HIT_SELECT_LIST_WIDTH];
            TicketTargetStatus status = ( TicketTargetStatus ) row[SEARCH_HIT_SELECT_LIST_WIDTH + 1];
            TicketSearchHitValueObject hit = TicketSearchHitValueObject.fromRow( row );
            out.computeIfAbsent( targetId, k -> new ArrayList<>() )
                    .add( new TicketSummaryForTargetValueObject( hit.getId(), hit.getTitle(), hit.getState(),
                            hit.getType(), hit.getTargetCount(), hit.getUpdatedAt(), hit.getPriority(), status ) );
        }
        return out;
    }

    @Override
    public List<Ticket> findAssignedTo( Contact assignee ) {
        //noinspection unchecked
        return ( List<Ticket> ) this.getSessionFactory().getCurrentSession().createQuery(
                        "select t from Ticket t where t.assignee = :a order by t.updatedAt desc" )
                .setParameter( "a", assignee )
                .list();
    }

    @Nullable
    @Override
    public Ticket findScratchpad( Contact curator ) {
        // setMaxResults(1) + an explicit order rather than uniqueResult: nothing in the schema forbids
        // a second row, and a duplicate must not turn every later read into a NonUniqueResultException.
        // See TicketDao#findScratchpad.
        //noinspection unchecked
        List<Ticket> rows = ( List<Ticket> ) this.getSessionFactory().getCurrentSession().createQuery(
                        "select t from Ticket t "
                                + "where t.type = :type and t.reporter = :curator "
                                + "order by t.id asc" )
                .setParameter( "type", TicketType.SCRATCHPAD )
                .setParameter( "curator", curator )
                .setMaxResults( 1 )
                .list();
        return rows.isEmpty() ? null : rows.get( 0 );
    }

    @Override
    public List<Ticket> findTickets( boolean openOnly, @Nullable Long assigneeId, @Nullable TicketPriority priority, int offset, int limit ) {
        return findTickets( openOnly, assigneeId, priority, null, null, null, null, offset, limit );
    }

    @Override
    public List<Ticket> findTickets( boolean openOnly, @Nullable Long assigneeId, @Nullable TicketPriority priority,
            @Nullable TicketType type, @Nullable TicketState state, @Nullable TicketTargetType targetType,
            @Nullable Date updatedSince, int offset, int limit ) {
        StringBuilder hql = new StringBuilder( "select " );
        if ( targetType != null ) {
            hql.append( "distinct " );
        }
        hql.append( "t from Ticket t" );
        if ( targetType != null ) {
            hql.append( " join t.targets tt" );
        }
        hql.append( " where 1=1" );
        appendTicketFilters( hql, openOnly, assigneeId, priority, type, state, targetType, updatedSince );
        hql.append( " order by t.updatedAt desc" );
        org.hibernate.query.Query<?> q = this.getSessionFactory().getCurrentSession().createQuery( hql.toString() );
        bindTicketFilters( q, openOnly, assigneeId, priority, type, state, targetType, updatedSince );
        if ( offset > 0 ) {
            q.setFirstResult( offset );
        }
        if ( limit > 0 ) {
            q.setMaxResults( limit );
        }
        //noinspection unchecked
        return ( List<Ticket> ) q.list();
    }

    /**
     * Build the WHERE-clause fragments shared by the offset and cursor variants of
     * {@code findTickets} / {@code countTickets}. When {@code state} is non-null it
     * overrides {@code openOnly} (a passed {@code state} pins the predicate to a
     * single value rather than the OPEN/IN_PROGRESS pair).
     */
    private static void appendTicketFilters( StringBuilder hql, boolean openOnly,
            @Nullable Long assigneeId, @Nullable TicketPriority priority,
            @Nullable TicketType type, @Nullable TicketState state,
            @Nullable TicketTargetType targetType, @Nullable Date updatedSince ) {
        if ( state != null ) {
            hql.append( " and t.state = :state" );
        } else if ( openOnly ) {
            hql.append( " and t.state in :openStates" );
        }
        if ( assigneeId != null ) {
            hql.append( " and t.assignee.id = :assigneeId" );
        }
        if ( priority != null ) {
            hql.append( " and t.priority = :priority" );
        }
        if ( type != null ) {
            hql.append( " and t.type = :type" );
        }
        if ( targetType != null ) {
            hql.append( " and tt.targetType = :targetType" );
        }
        if ( updatedSince != null ) {
            hql.append( " and t.updatedAt >= :updatedSince" );
        }
    }

    /** Bind parameters matching {@link #appendTicketFilters}. */
    private static void bindTicketFilters( org.hibernate.query.Query<?> q, boolean openOnly,
            @Nullable Long assigneeId, @Nullable TicketPriority priority,
            @Nullable TicketType type, @Nullable TicketState state,
            @Nullable TicketTargetType targetType, @Nullable Date updatedSince ) {
        if ( state != null ) {
            q.setParameter( "state", state );
        } else if ( openOnly ) {
            q.setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) );
        }
        if ( assigneeId != null ) {
            q.setParameter( "assigneeId", assigneeId );
        }
        if ( priority != null ) {
            q.setParameter( "priority", priority );
        }
        if ( type != null ) {
            q.setParameter( "type", type );
        }
        if ( targetType != null ) {
            q.setParameter( "targetType", targetType );
        }
        if ( updatedSince != null ) {
            q.setParameter( "updatedSince", updatedSince );
        }
    }

    @Override
    public CursorPage<Ticket> findTicketsByCursor( boolean openOnly, @Nullable Long assigneeId,
            @Nullable TicketPriority priority, @Nullable Cursor cursor, int limit ) {
        return findTicketsByCursor( openOnly, assigneeId, priority, null, null, null, null, cursor, limit );
    }

    @Override
    public CursorPage<Ticket> findTicketsByCursor( boolean openOnly, @Nullable Long assigneeId,
            @Nullable TicketPriority priority, @Nullable TicketType type, @Nullable TicketState state,
            @Nullable TicketTargetType targetType, @Nullable Date updatedSince,
            @Nullable Cursor cursor, int limit ) {
        // Step 1o: keyset pagination over /tickets. Mirrors the offset-mode shape of
        // findTickets but with single-component +id sort enforced (the offset variant
        // sorts by t.updatedAt desc for human-readable dashboards; cursor mode trades
        // that for a stable, indexed keyset walk pending the phase-B index audit).
        // Fetches limit+1 to detect hasMore; no COUNT(*) per request.
        if ( limit <= 0 ) {
            throw new IllegalArgumentException( "Cursor page limit must be > 0." );
        }
        final String expectedSortSpec = "+id";
        if ( cursor != null ) {
            if ( !expectedSortSpec.equals( cursor.getSortSpec() ) ) {
                throw new IllegalArgumentException( "Cursor sort spec '" + cursor.getSortSpec()
                        + "' does not match the requested sort '" + expectedSortSpec + "'." );
            }
            Object[] key = cursor.getKeyTuple();
            if ( key.length != 1 ) {
                throw new IllegalArgumentException( "Cursor key tuple must have exactly 1 component for sort '"
                        + expectedSortSpec + "'; got " + key.length + "." );
            }
        }
        boolean backward = cursor != null && cursor.getDirection() == Cursor.Direction.BACKWARD;
        Long lastSeenId = null;
        if ( cursor != null ) {
            try {
                lastSeenId = ( ( Number ) cursor.getKeyTuple()[0] ).longValue();
            } catch ( ClassCastException e ) {
                throw new IllegalArgumentException( "Cursor key component must be numeric for sort '"
                        + expectedSortSpec + "'.", e );
            }
        }

        StringBuilder hql = new StringBuilder( "select " );
        if ( targetType != null ) {
            hql.append( "distinct " );
        }
        hql.append( "t from Ticket t" );
        if ( targetType != null ) {
            hql.append( " join t.targets tt" );
        }
        hql.append( " where 1=1" );
        appendTicketFilters( hql, openOnly, assigneeId, priority, type, state, targetType, updatedSince );
        if ( lastSeenId != null ) {
            // forward: id > x; backward: id < x (id-asc client-visible order). When backward,
            // we reverse the order in the driver query and reverse the returned page below.
            hql.append( backward ? " and t.id < :lastSeenId" : " and t.id > :lastSeenId" );
        }
        // backward cursor: order by id DESC in the driver query, reverse the returned page.
        hql.append( backward ? " order by t.id desc" : " order by t.id asc" );

        org.hibernate.query.Query<?> q = this.getSessionFactory().getCurrentSession().createQuery( hql.toString() );
        bindTicketFilters( q, openOnly, assigneeId, priority, type, state, targetType, updatedSince );
        if ( lastSeenId != null ) {
            q.setParameter( "lastSeenId", lastSeenId );
        }
        q.setMaxResults( limit + 1 );
        //noinspection unchecked
        List<Ticket> data = ( List<Ticket> ) q.list();

        boolean hasMore = data.size() > limit;
        if ( hasMore ) {
            data = new ArrayList<>( data.subList( 0, limit ) );
        } else {
            data = new ArrayList<>( data );
        }
        if ( backward ) {
            Collections.reverse( data );
        }

        String nextCursor = null;
        String prevCursor = null;
        if ( !data.isEmpty() ) {
            Ticket last = data.get( data.size() - 1 );
            Ticket first = data.get( 0 );
            // emit nextCursor only when there's another page in the forward direction
            if ( backward || hasMore ) {
                nextCursor = new Cursor( expectedSortSpec, new Object[] { last.getId() }, Cursor.Direction.FORWARD ).encode();
            }
            // emit prevCursor whenever we have a cursor (at least one page is behind us)
            if ( cursor != null ) {
                prevCursor = new Cursor( expectedSortSpec, new Object[] { first.getId() }, Cursor.Direction.BACKWARD ).encode();
            }
        }

        Sort idSort = Sort.by( null, "id", Sort.Direction.ASC, Sort.NullMode.LAST, "id" );
        return new CursorPage<>( data, idSort, limit, nextCursor, prevCursor, null );
    }

    @Override
    public CursorPage<Ticket> findOpenForTargetByCursor( TicketTargetType targetType, Long targetId,
            @Nullable Cursor cursor, int limit ) {
        // Step 1p: keyset pagination over /datasets/{dataset}/tickets and
        // /platforms/{platform}/tickets. Mirrors findOpenForTarget's scope
        // (non-terminal tickets matching the (targetType, targetId) pair via
        // the t.targets collection) but adds id-asc ordering and an
        // id > lastSeenId / id < lastSeenId predicate when a cursor is supplied.
        // Single-component +id sort enforced (cursor DAO restricts cursors to
        // id-only sorts until the phase-B index audit lands). Fetches limit+1
        // to detect hasMore without a separate COUNT(*).
        if ( limit <= 0 ) {
            throw new IllegalArgumentException( "Cursor page limit must be > 0." );
        }
        final String expectedSortSpec = "+id";
        if ( cursor != null ) {
            if ( !expectedSortSpec.equals( cursor.getSortSpec() ) ) {
                throw new IllegalArgumentException( "Cursor sort spec '" + cursor.getSortSpec()
                        + "' does not match the requested sort '" + expectedSortSpec + "'." );
            }
            Object[] key = cursor.getKeyTuple();
            if ( key.length != 1 ) {
                throw new IllegalArgumentException( "Cursor key tuple must have exactly 1 component for sort '"
                        + expectedSortSpec + "'; got " + key.length + "." );
            }
        }
        boolean backward = cursor != null && cursor.getDirection() == Cursor.Direction.BACKWARD;
        Long lastSeenId = null;
        if ( cursor != null ) {
            try {
                lastSeenId = ( ( Number ) cursor.getKeyTuple()[0] ).longValue();
            } catch ( ClassCastException e ) {
                throw new IllegalArgumentException( "Cursor key component must be numeric for sort '"
                        + expectedSortSpec + "'.", e );
            }
        }

        StringBuilder hql = new StringBuilder( "select distinct t from Ticket t "
                + "join t.targets tt "
                + "where tt.targetType = :tt "
                + "and tt.targetId = :tid "
                + "and t.state in :openStates" );
        if ( lastSeenId != null ) {
            // forward: id > x; backward: id < x (id-asc client-visible order). When backward,
            // we reverse the order in the driver query and reverse the returned page below.
            hql.append( backward ? " and t.id < :lastSeenId" : " and t.id > :lastSeenId" );
        }
        // backward cursor: order by id DESC in the driver query, reverse the returned page.
        hql.append( backward ? " order by t.id desc" : " order by t.id asc" );

        org.hibernate.query.Query<?> q = this.getSessionFactory().getCurrentSession().createQuery( hql.toString() )
                .setParameter( "tt", targetType )
                .setParameter( "tid", targetId )
                .setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) );
        if ( lastSeenId != null ) {
            q.setParameter( "lastSeenId", lastSeenId );
        }
        q.setMaxResults( limit + 1 );
        //noinspection unchecked
        List<Ticket> data = ( List<Ticket> ) q.list();

        boolean hasMore = data.size() > limit;
        if ( hasMore ) {
            data = new ArrayList<>( data.subList( 0, limit ) );
        } else {
            data = new ArrayList<>( data );
        }
        if ( backward ) {
            Collections.reverse( data );
        }

        String nextCursor = null;
        String prevCursor = null;
        if ( !data.isEmpty() ) {
            Ticket last = data.get( data.size() - 1 );
            Ticket first = data.get( 0 );
            // emit nextCursor only when there's another page in the forward direction
            if ( backward || hasMore ) {
                nextCursor = new Cursor( expectedSortSpec, new Object[] { last.getId() }, Cursor.Direction.FORWARD ).encode();
            }
            // emit prevCursor whenever we have a cursor (at least one page is behind us)
            if ( cursor != null ) {
                prevCursor = new Cursor( expectedSortSpec, new Object[] { first.getId() }, Cursor.Direction.BACKWARD ).encode();
            }
        }

        Sort idSort = Sort.by( null, "id", Sort.Direction.ASC, Sort.NullMode.LAST, "id" );
        return new CursorPage<>( data, idSort, limit, nextCursor, prevCursor, null );
    }

    @Override
    public long countTickets( boolean openOnly, @Nullable Long assigneeId, @Nullable TicketPriority priority ) {
        return countTickets( openOnly, assigneeId, priority, null, null, null, null );
    }

    @Override
    public long countTickets( boolean openOnly, @Nullable Long assigneeId, @Nullable TicketPriority priority,
            @Nullable TicketType type, @Nullable TicketState state, @Nullable TicketTargetType targetType,
            @Nullable Date updatedSince ) {
        StringBuilder hql = new StringBuilder( "select count(" );
        // when joining the target collection we count DISTINCT tickets to avoid fan-out
        hql.append( targetType != null ? "distinct t" : "t" );
        hql.append( ") from Ticket t" );
        if ( targetType != null ) {
            hql.append( " join t.targets tt" );
        }
        hql.append( " where 1=1" );
        appendTicketFilters( hql, openOnly, assigneeId, priority, type, state, targetType, updatedSince );
        org.hibernate.query.Query<?> q = this.getSessionFactory().getCurrentSession().createQuery( hql.toString() );
        bindTicketFilters( q, openOnly, assigneeId, priority, type, state, targetType, updatedSince );
        return ( Long ) q.uniqueResult();
    }

    @Override
    public CursorPage<TicketEvent> findEventsByCursor( Ticket ticket, @Nullable Cursor cursor, int limit ) {
        // Step 1r: keyset pagination over /tickets/{id}/events. Mirrors the scope of
        // iterating Ticket.events (every TicketEvent whose ticket FK matches the
        // supplied ticket) but switches the order from the legacy occurredAt sort
        // (HBM order-by="OCCURRED_AT") to a single-component +id sort so the cursor
        // DAO restriction (id-only keyset, pending the phase-B index audit) is
        // honoured. TicketEvents are append-only with monotonically increasing
        // occurredAt timestamps, so id-asc tracks occurredAt-asc in practice.
        org.springframework.util.Assert.notNull( ticket, "Ticket cannot be null." );
        org.springframework.util.Assert.notNull( ticket.getId(), "Ticket must have a persistent id." );
        if ( limit <= 0 ) {
            throw new IllegalArgumentException( "Cursor page limit must be > 0." );
        }
        final String expectedSortSpec = "+id";
        if ( cursor != null ) {
            if ( !expectedSortSpec.equals( cursor.getSortSpec() ) ) {
                throw new IllegalArgumentException( "Cursor sort spec '" + cursor.getSortSpec()
                        + "' does not match the requested sort '" + expectedSortSpec + "'." );
            }
            Object[] key = cursor.getKeyTuple();
            if ( key.length != 1 ) {
                throw new IllegalArgumentException( "Cursor key tuple must have exactly 1 component for sort '"
                        + expectedSortSpec + "'; got " + key.length + "." );
            }
        }
        boolean backward = cursor != null && cursor.getDirection() == Cursor.Direction.BACKWARD;
        Long lastSeenId = null;
        if ( cursor != null ) {
            try {
                lastSeenId = ( ( Number ) cursor.getKeyTuple()[0] ).longValue();
            } catch ( ClassCastException e ) {
                throw new IllegalArgumentException( "Cursor key component must be numeric for sort '"
                        + expectedSortSpec + "'.", e );
            }
        }

        StringBuilder hql = new StringBuilder( "select e from TicketEvent e where e.ticket = :t" );
        if ( lastSeenId != null ) {
            // forward: id > x; backward: id < x (id-asc client-visible order). When backward,
            // we reverse the order in the driver query and reverse the returned page below.
            hql.append( backward ? " and e.id < :lastSeenId" : " and e.id > :lastSeenId" );
        }
        // backward cursor: order by id DESC in the driver query, reverse the returned page.
        hql.append( backward ? " order by e.id desc" : " order by e.id asc" );

        org.hibernate.query.Query<?> q = this.getSessionFactory().getCurrentSession().createQuery( hql.toString() )
                .setParameter( "t", ticket );
        if ( lastSeenId != null ) {
            q.setParameter( "lastSeenId", lastSeenId );
        }
        q.setMaxResults( limit + 1 );
        //noinspection unchecked
        List<TicketEvent> data = ( List<TicketEvent> ) q.list();

        boolean hasMore = data.size() > limit;
        if ( hasMore ) {
            data = new ArrayList<>( data.subList( 0, limit ) );
        } else {
            data = new ArrayList<>( data );
        }
        if ( backward ) {
            Collections.reverse( data );
        }

        String nextCursor = null;
        String prevCursor = null;
        if ( !data.isEmpty() ) {
            TicketEvent last = data.get( data.size() - 1 );
            TicketEvent first = data.get( 0 );
            // emit nextCursor only when there's another page in the forward direction
            if ( backward || hasMore ) {
                nextCursor = new Cursor( expectedSortSpec, new Object[] { last.getId() }, Cursor.Direction.FORWARD ).encode();
            }
            // emit prevCursor whenever we have a cursor (at least one page is behind us)
            if ( cursor != null ) {
                prevCursor = new Cursor( expectedSortSpec, new Object[] { first.getId() }, Cursor.Direction.BACKWARD ).encode();
            }
        }

        Sort idSort = Sort.by( null, "id", Sort.Direction.ASC, Sort.NullMode.LAST, "id" );
        return new CursorPage<>( data, idSort, limit, nextCursor, prevCursor, null );
    }

    @Override
    public Map<TicketType, Long> countOpenByType() {
        //noinspection unchecked
        List<Object[]> rows = ( List<Object[]> ) this.getSessionFactory().getCurrentSession().createQuery(
                        "select t.type, count(t) from Ticket t "
                                + "where t.state in :openStates "
                                + "group by t.type" )
                .setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) )
                .list();
        Map<TicketType, Long> out = new LinkedHashMap<>( rows.size() );
        for ( Object[] row : rows ) {
            TicketType type = ( TicketType ) row[0];
            Long count = ( Long ) row[1];
            out.put( type, count == null ? 0L : count );
        }
        return out;
    }

    @Override
    public long countOpen() {
        // Scratchpads are excluded: one per curator, never resolved, so they would add a permanent
        // per-curator constant to every workload number. countOpenByType() still reports them, which
        // is what keeps this exclusion visible to a caller. See TicketDao#countOpen.
        Long n = ( Long ) this.getSessionFactory().getCurrentSession().createQuery(
                        "select count(t) from Ticket t where t.state in :openStates and t.type <> :excludedType" )
                .setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) )
                .setParameter( "excludedType", TicketType.SCRATCHPAD )
                .uniqueResult();
        return n == null ? 0L : n;
    }

    @Nullable
    @Override
    public Date findOldestOpenCreatedAt() {
        // Same scratchpad exclusion as countOpen, and it matters more here: a scratchpad outlives
        // every real ticket, so including it would freeze this number at the age of the first one
        // provisioned. See TicketDao#findOldestOpenCreatedAt.
        return ( Date ) this.getSessionFactory().getCurrentSession().createQuery(
                        "select min(t.createdAt) from Ticket t where t.state in :openStates and t.type <> :excludedType" )
                .setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) )
                .setParameter( "excludedType", TicketType.SCRATCHPAD )
                .uniqueResult();
    }

    /**
     * Escape character for the {@code LIKE} pattern built from the caller's search text.
     * Deliberately not a backslash: whether a backslash escapes anything depends on the server's
     * {@code sql_mode}, and getting that wrong fails in the silent direction (matches nothing).
     * Same character {@link ubic.gemma.persistence.util.FilterQueryUtils} uses for {@code ?filter=}.
     */
    static final char SEARCH_LIKE_ESCAPE = '~';

    /**
     * Build the {@code LIKE} pattern for a title search: a case-insensitive substring match against
     * the lowercased {@code NAME} column.
     * <p>
     * The fragment's own wildcards are escaped, so a curator typing {@code 50%} looks for a title
     * containing "50%" rather than one containing "50", and {@code TNF_alpha} does not match
     * {@code TNFXalpha}. {@link Locale#ROOT} rather than the default locale so the case folding does
     * not depend on the server's locale.
     */
    static String searchLikePattern( String titleFragment ) {
        return "%" + escapeLike( titleFragment.toLowerCase( Locale.ROOT ), SEARCH_LIKE_ESCAPE ) + "%";
    }

    /**
     * HQL behind both halves of {@code GET /tickets/search}, in one builder so the two cannot drift
     * apart on what they consider a visible ticket.
     * <p>
     * The projection is scalar throughout &mdash; no {@link Ticket} entity is hydrated and the
     * {@code targets} collection is never referenced. {@code targetCount} comes from a correlated
     * {@code count()} over {@code TicketTarget}, which is the whole reason this endpoint exists
     * rather than {@code GET /tickets?query=}: selecting the entity and reading
     * {@code getTargets().size()} would fetch five hundred target rows to render one picker row.
     * The select list is positional and is projected by
     * {@link TicketSearchHitValueObject#fromRow(Object[])}.
     *
     * @param byId                  true for the exact-id lookup, false for the title substring scan
     * @param openOnly              restrict to OPEN/IN_PROGRESS
     * @param ownScratchpadsVisible admit {@link TicketType#SCRATCHPAD} tickets reported by
     *                              {@code :scratchpadOwnerId}; when false no scratchpad is a hit
     */
    /**
     * The projection {@link TicketSearchHitValueObject#fromRow} reads, positionally. Shared by the
     * ticket-search HQL and {@link #findOpenSummariesForTargets} so the two cannot drift apart: a
     * query that needs further columns appends them AFTER these six.
     */
    static final String SEARCH_HIT_SELECT_LIST = "t.id, t.name, t.state, t.type, "
            + "(select count(tt.id) from TicketTarget tt where tt.ticket = t), "
            + "t.updatedAt, t.priority";

    /** How many columns {@link #SEARCH_HIT_SELECT_LIST} projects; the index of the first appended one. */
    private static final int SEARCH_HIT_SELECT_LIST_WIDTH = 7;

    static String buildSearchHitHql( boolean byId, boolean openOnly, boolean ownScratchpadsVisible ) {
        StringBuilder hql = new StringBuilder( "select " + SEARCH_HIT_SELECT_LIST + " from Ticket t where " );
        hql.append( byId
                ? "t.id = :ticketId"
                : "lower(t.name) like :titleFragment escape '" + SEARCH_LIKE_ESCAPE + "'" );
        if ( openOnly ) {
            hql.append( " and t.state in :openStates" );
        }
        // A curator's own scratchpad is a perfectly good place to file the experiment they are
        // holding, so it stays offered; someone else's is not, so it does not. See the route
        // description on TicketsWebService.searchTickets — this is relevance, not access control.
        hql.append( ownScratchpadsVisible
                ? " and ( t.type <> :scratchpadType or t.reporter.id = :scratchpadOwnerId )"
                : " and t.type <> :scratchpadType" );
        if ( !byId ) {
            // Recency is the right tiebreak: the ticket wanted is usually one being worked. The
            // id hit is put ahead of these by the service, not by an ORDER BY here.
            hql.append( " order by t.updatedAt desc" );
        }
        return hql.toString();
    }

    /** Bind the parameters {@link #buildSearchHitHql} emits for everything but the match itself. */
    private static void bindSearchHitFilters( org.hibernate.query.Query<?> q, boolean openOnly,
            @Nullable Long scratchpadOwnerId ) {
        if ( openOnly ) {
            q.setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) );
        }
        q.setParameter( "scratchpadType", TicketType.SCRATCHPAD );
        if ( scratchpadOwnerId != null ) {
            q.setParameter( "scratchpadOwnerId", scratchpadOwnerId );
        }
    }

    @Nullable
    @Override
    public TicketSearchHitValueObject findSearchHitById( Long id, boolean openOnly, @Nullable Long scratchpadOwnerId ) {
        org.hibernate.query.Query<?> q = this.getSessionFactory().getCurrentSession()
                .createQuery( buildSearchHitHql( true, openOnly, scratchpadOwnerId != null ) )
                .setParameter( "ticketId", id );
        bindSearchHitFilters( q, openOnly, scratchpadOwnerId );
        Object[] row = ( Object[] ) q.uniqueResult();
        return row == null ? null : TicketSearchHitValueObject.fromRow( row );
    }

    @Override
    public List<TicketSearchHitValueObject> findSearchHitsByTitle( String titleFragment, boolean openOnly,
            @Nullable Long scratchpadOwnerId, int limit ) {
        org.hibernate.query.Query<?> q = this.getSessionFactory().getCurrentSession()
                .createQuery( buildSearchHitHql( false, openOnly, scratchpadOwnerId != null ) )
                .setParameter( "titleFragment", searchLikePattern( titleFragment ) );
        bindSearchHitFilters( q, openOnly, scratchpadOwnerId );
        if ( limit > 0 ) {
            q.setMaxResults( limit );
        }
        //noinspection unchecked
        List<Object[]> rows = ( List<Object[]> ) q.list();
        List<TicketSearchHitValueObject> hits = new ArrayList<>( rows.size() );
        for ( Object[] row : rows ) {
            hits.add( TicketSearchHitValueObject.fromRow( row ) );
        }
        return hits;
    }

    /** Tickets for {@link #findProgressByTitlePrefix}; positional, read by that method. */
    static final String PROGRESS_HQL = "select t.id, t.name, t.state, t.priority, t.dueDate, a.id, a.name, u.userName, t.updatedAt "
            + "from Ticket t left join t.assignee a left join User u on u.id = a.id "
            + "where lower(t.name) like :prefix escape '" + SEARCH_LIKE_ESCAPE + "' and t.type <> :scratchpadType";

    static String buildProgressHql( boolean openOnly ) {
        return PROGRESS_HQL + ( openOnly ? " and t.state in :openStates" : "" ) + " order by t.updatedAt desc";
    }

    /** Latest comment for one ticket; the prefix variant matches plain text or a JSON-quoted string. */
    static String buildLatestCommentHql( boolean withPrefix ) {
        return "select e.payload, e.occurredAt from TicketEvent e where e.ticket.id = :ticketId and e.type = :commented"
                + ( withPrefix ? " and ( e.payload like :plain escape '" + SEARCH_LIKE_ESCAPE + "' or e.payload like :quoted escape '"
                + SEARCH_LIKE_ESCAPE + "' )" : "" )
                + " order by e.occurredAt desc, e.id desc";
    }

    @Override
    public List<TicketProgressValueObject> findProgressByTitlePrefix( String titlePrefix, boolean openOnly,
            @Nullable String commentPrefix, int limit ) {
        org.hibernate.Session session = this.getSessionFactory().getCurrentSession();
        org.hibernate.query.Query<?> q = session.createQuery( buildProgressHql( openOnly ) )
                .setParameter( "prefix", escapeLike( titlePrefix.toLowerCase( Locale.ROOT ), SEARCH_LIKE_ESCAPE ) + "%" )
                .setParameter( "scratchpadType", TicketType.SCRATCHPAD );
        if ( openOnly ) {
            q.setParameterList( "openStates", Arrays.asList( TicketState.OPEN, TicketState.IN_PROGRESS ) );
        }
        q.setMaxResults( limit );
        //noinspection unchecked
        List<Object[]> rows = ( List<Object[]> ) q.list();
        Map<Long, TicketProgressValueObject> byId = new LinkedHashMap<>( rows.size() );
        for ( Object[] row : rows ) {
            TicketProgressValueObject vo = new TicketProgressValueObject();
            vo.setId( ( Long ) row[0] );
            vo.setTitle( ( String ) row[1] );
            vo.setState( ( TicketState ) row[2] );
            vo.setPriority( ( TicketPriority ) row[3] );
            vo.setDueDate( ( Date ) row[4] );
            vo.setAssigneeId( ( Long ) row[5] );
            String name = row[6] == null ? null : ( ( String ) row[6] ).trim();
            if ( name == null || name.isEmpty() ) {
                name = row[7] == null ? null : ( ( String ) row[7] ).trim();
            }
            vo.setAssigneeName( name != null && name.isEmpty() ? null : name );
            vo.setUpdatedAt( ( Date ) row[8] );
            byId.put( vo.getId(), vo );
        }
        if ( byId.isEmpty() ) {
            return new ArrayList<>();
        }
        // Counts: one grouped query over every ticket in the page, so no target row is loaded.
        //noinspection unchecked
        List<Object[]> counts = ( List<Object[]> ) session
                .createQuery( "select tt.ticket.id, tt.status, count(tt.id) from TicketTarget tt "
                        + "where tt.ticket.id in :ids group by tt.ticket.id, tt.status" )
                .setParameterList( "ids", optimizeParameterList( byId.keySet() ) )
                .list();
        for ( Object[] c : counts ) {
            TicketProgressValueObject vo = byId.get( ( Long ) c[0] );
            if ( vo == null ) {
                continue;
            }
            long n = ( ( Number ) c[2] ).longValue();
            vo.getTargetCountsByStatus().put( ( TicketTargetStatus ) c[1], n );
            vo.setTargetCount( vo.getTargetCount() + n );
        }
        for ( TicketProgressValueObject vo : byId.values() ) {
            org.hibernate.query.Query<?> cq = session.createQuery( buildLatestCommentHql( commentPrefix != null ) )
                    .setParameter( "ticketId", vo.getId() )
                    .setParameter( "commented", TicketEventType.COMMENTED );
            if ( commentPrefix != null ) {
                String escaped = escapeLike( commentPrefix, SEARCH_LIKE_ESCAPE );
                cq.setParameter( "plain", escaped + "%" );
                cq.setParameter( "quoted", "\"" + escaped + "%" );
            }
            cq.setMaxResults( 1 );
            Object[] latest = ( Object[] ) cq.uniqueResult();
            if ( latest != null ) {
                vo.setLatestComment( commentText( ( String ) latest[0] ) );
                vo.setLatestCommentAt( ( Date ) latest[1] );
            }
        }
        return new ArrayList<>( byId.values() );
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper COMMENT_MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * The comment as its author wrote it. The payload column is JSON, so a comment is stored as a JSON string
     * (quoted, escaped); plain text and any other JSON are returned as stored.
     */
    @Nullable
    static String commentText( @Nullable String payload ) {
        if ( payload == null || !payload.startsWith( "\"" ) ) {
            return payload;
        }
        try {
            com.fasterxml.jackson.databind.JsonNode n = COMMENT_MAPPER.readTree( payload );
            return n.isTextual() ? n.asText() : payload;
        } catch ( java.io.IOException e ) {
            return payload;
        }
    }
}
