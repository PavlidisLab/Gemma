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

import org.springframework.lang.Nullable;
import ubic.gemma.model.common.auditAndSecurity.Contact;
import ubic.gemma.model.common.auditAndSecurity.curation.Ticket;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketEvent;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketPriority;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketProgressValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketSearchHitValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketSummaryForTargetValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketState;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTargetType;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketType;
import ubic.gemma.persistence.service.BaseDao;
import ubic.gemma.persistence.util.Cursor;
import ubic.gemma.persistence.util.CursorPage;

import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * Persistence operations for {@link Ticket} (Phase B-1 of
 * {@code AUDIT_AS_WORKFLOW_RECCE.md}).
 *
 * @author paul
 */
public interface TicketDao extends BaseDao<Ticket> {

    /**
     * Find all tickets that are not in a terminal state and target the
     * given entity. Used to answer "are there any open curation tickets
     * for this EE / array design?". Implements the lookup path described
     * in Decision 2: a composite index over {@code (target_type, target_id)}
     * serves it without joining through {@code ticket_id}.
     */
    List<Ticket> findOpenForTarget( TicketTargetType targetType, Long targetId );

    /**
     * Bulk counterpart to {@link #findOpenForTarget}: the same open-ticket question asked about a
     * whole page of targets in one query, keyed by target id.
     * <p>
     * Only target ids that are on at least one open ticket get a key. An absent id is on none — the
     * same "key off presence" contract {@code findCurrentLocks} uses, so a page of fifty quiet
     * datasets is not fifty empty lists.
     * <p>
     * The rows are {@link TicketSearchHitValueObject}s rather than {@link Ticket} entities because
     * the caller wants "is it on one, and which", not the other members: a scratchpad holding five
     * hundred datasets would otherwise ship five hundred target rows per experiment on the page.
     * {@code targetCount} is counted by the database.
     *
     * @param targetType the target type all ids are interpreted as
     * @param targetIds  the ids to ask about; an empty collection yields an empty map without a query
     * @return target id → its open tickets, most recently updated first; ids with none are absent
     */
    Map<Long, List<TicketSummaryForTargetValueObject>> findOpenSummariesForTargets( TicketTargetType targetType,
            Collection<Long> targetIds );

    /**
     * Find all tickets currently assigned to the given contact, regardless
     * of state. Used by curator dashboards.
     */
    List<Ticket> findAssignedTo( Contact assignee );

    /**
     * Find the curator's scratchpad: the {@link TicketType#SCRATCHPAD} ticket they reported.
     * <p>
     * State is deliberately NOT part of the predicate — a curator has one scratchpad, and a cancelled
     * one is still theirs (reopen it with {@code PUT /tickets/{id}} rather than getting a second).
     * <p>
     * 🛑 Ordered by {@code id} ascending and capped at one row rather than using a unique-result query.
     * Nothing in the schema forbids two rows (see
     * {@link TicketService#getOrCreateScratchpad(Contact)} for the race that could mint one), so a
     * {@code uniqueResult} here would turn a stray duplicate into a hard failure on every subsequent
     * read. Oldest-wins instead: the answer to "which one is the curator's scratchpad" stays the same
     * row forever.
     *
     * @return the curator's scratchpad, or {@code null} if they have none yet
     */
    @Nullable
    Ticket findScratchpad( Contact curator );

    /**
     * Paged, filtered list query for the REST surface (Phase B-2). All filter
     * arguments are independently optional; passing {@code null} for each one
     * disables that filter. Results are ordered by {@code updatedAt} desc.
     *
     * @param openOnly      if true, only OPEN/IN_PROGRESS tickets
     * @param assigneeId    filter by current assignee {@link Contact#getId()} (nullable)
     * @param priority      filter by priority (nullable)
     * @param offset        first row to return (0-based)
     * @param limit         max rows to return; values &lt;= 0 are treated as "no limit"
     */
    List<Ticket> findTickets( boolean openOnly, @Nullable Long assigneeId, @Nullable TicketPriority priority, int offset, int limit );

    /**
     * Paged, filtered list query for the REST surface — extended filter set
     * (queue-filter expansion). All filter arguments are independently
     * optional; passing {@code null} disables that filter. Results are
     * ordered by {@code updatedAt} desc.
     *
     * <p>When {@code state} is non-null it OVERRIDES the {@code openOnly}
     * predicate; pass any boolean for {@code openOnly} and it is ignored.
     * When {@code state} is null, {@code openOnly == true} continues to
     * restrict to OPEN/IN_PROGRESS (the legacy behaviour).</p>
     *
     * @param openOnly     if true and {@code state} is null, restrict to OPEN/IN_PROGRESS
     * @param assigneeId   filter by current assignee {@link Contact#getId()} (nullable)
     * @param priority     filter by priority (nullable)
     * @param type         filter by {@link TicketType} (nullable)
     * @param state        filter by exact {@link TicketState}; overrides {@code openOnly} when non-null
     * @param targetType   filter to tickets whose target collection includes a target of this type (nullable)
     * @param updatedSince filter to tickets with {@code updatedAt >= updatedSince} (nullable)
     * @param offset       first row to return (0-based)
     * @param limit        max rows to return; values &lt;= 0 are treated as "no limit"
     */
    List<Ticket> findTickets( boolean openOnly, @Nullable Long assigneeId, @Nullable TicketPriority priority,
            @Nullable TicketType type, @Nullable TicketState state, @Nullable TicketTargetType targetType,
            @Nullable Date updatedSince, int offset, int limit );

    /**
     * Count tickets matching the same filters as
     * {@link #findTickets(boolean, Long, TicketPriority, int, int)}.
     */
    long countTickets( boolean openOnly, @Nullable Long assigneeId, @Nullable TicketPriority priority );

    /**
     * Count tickets matching the same extended filter set as
     * {@link #findTickets(boolean, Long, TicketPriority, TicketType, TicketState, TicketTargetType, Date, int, int)}.
     */
    long countTickets( boolean openOnly, @Nullable Long assigneeId, @Nullable TicketPriority priority,
            @Nullable TicketType type, @Nullable TicketState state, @Nullable TicketTargetType targetType,
            @Nullable Date updatedSince );

    /**
     * Keyset-pagination counterpart to {@link #findOpenForTarget(TicketTargetType, Long)}
     * &mdash; cursor mode for {@code GET /datasets/{dataset}/tickets} and the
     * {@code GET /platforms/{platform}/tickets} sibling (step 1p of
     * {@code CURSOR_PAGINATION_STEP1_PLAN.md}).
     * <p>
     * Same scope as {@link #findOpenForTarget}: tickets in a non-terminal state
     * ({@code OPEN}/{@code IN_PROGRESS}) whose {@link ubic.gemma.model.common.auditAndSecurity.curation.TicketTarget} matches
     * {@code (targetType, targetId)}. Cursor mode forces a single-component
     * ascending {@code t.id} sort; the {@code targetType}/{@code targetId}
     * scope is preserved across pages. Fetches {@code limit+1} rows internally
     * to detect {@code hasMore} without a separate {@code COUNT(*)};
     * {@code totalElements} on the returned page is {@code null} by default.
     *
     * @param targetType the {@link TicketTargetType} (e.g. EXPRESSION_EXPERIMENT, ARRAY_DESIGN)
     * @param targetId   the target entity id
     * @param cursor     previous-response cursor token (nullable for the first page);
     *                   must have {@code sortSpec == "+id"} and a single-component
     *                   numeric {@code keyTuple} or the call throws
     *                   {@link IllegalArgumentException}.
     * @param limit      page size; must be {@code > 0}
     */
    CursorPage<Ticket> findOpenForTargetByCursor( TicketTargetType targetType, Long targetId,
            @Nullable Cursor cursor, int limit );

    /**
     * Keyset-pagination counterpart to {@link #findTickets(boolean, Long, TicketPriority, int, int)}
     * &mdash; cursor mode for {@code GET /tickets} (step 1o of
     * {@code CURSOR_PAGINATION_STEP1_PLAN.md}).
     * <p>
     * Unlike the offset variant (ordered by {@code t.updatedAt desc} for human-readable
     * dashboards), cursor mode forces a single-component ascending {@code t.id} sort
     * because the cursor DAO restricts cursors to id-only sorts until the indexed-column
     * audit in phase B lands. The filter triple ({@code openOnly}, {@code assigneeId},
     * {@code priority}) is shared with the offset variant so cursor mode honours the
     * same scope. Fetches {@code limit+1} rows internally to detect {@code hasMore}
     * without a separate {@code COUNT(*)}; {@code totalElements} on the returned page
     * is {@code null} by default.
     *
     * @param openOnly    if true, only OPEN/IN_PROGRESS tickets (same as offset variant)
     * @param assigneeId  filter by current assignee id (nullable, same as offset variant)
     * @param priority    filter by priority (nullable, same as offset variant)
     * @param cursor      previous-response cursor token (nullable for the first page);
     *                    must have {@code sortSpec == "+id"} and a single-component
     *                    numeric {@code keyTuple} or the call throws
     *                    {@link IllegalArgumentException}.
     * @param limit       page size; must be {@code > 0}
     */
    CursorPage<Ticket> findTicketsByCursor( boolean openOnly, @Nullable Long assigneeId,
            @Nullable TicketPriority priority, @Nullable Cursor cursor, int limit );

    /**
     * Extended-filter cursor-mode counterpart to
     * {@link #findTickets(boolean, Long, TicketPriority, TicketType, TicketState, TicketTargetType, Date, int, int)}.
     * Same id-asc single-component cursor semantics as
     * {@link #findTicketsByCursor(boolean, Long, TicketPriority, Cursor, int)};
     * accepts the same extended filter set as the offset variant, with identical
     * {@code state}-overrides-{@code openOnly} precedence when {@code state} is non-null.
     *
     * @see #findTicketsByCursor(boolean, Long, TicketPriority, Cursor, int)
     */
    CursorPage<Ticket> findTicketsByCursor( boolean openOnly, @Nullable Long assigneeId,
            @Nullable TicketPriority priority, @Nullable TicketType type, @Nullable TicketState state,
            @Nullable TicketTargetType targetType, @Nullable Date updatedSince,
            @Nullable Cursor cursor, int limit );

    /**
     * Keyset-pagination counterpart to the {@code Ticket.events} collection on a
     * single ticket &mdash; cursor mode for {@code GET /tickets/{id}/events}
     * (step 1r of {@code CURSOR_PAGINATION_STEP1_PLAN.md}).
     * <p>
     * Same scope as iterating {@link Ticket#getEvents()}: every
     * {@link TicketEvent} whose {@code ticket} FK matches the supplied ticket.
     * Cursor mode forces a single-component ascending {@code id} sort
     * (different from the legacy {@code occurredAt} ordering &mdash; {@code id}
     * is the unique primary key and the only column safe for keyset pagination
     * under the step 1b single-component-sort restriction; events on a ticket
     * are appended monotonically over time so {@code id} order tracks
     * {@code occurredAt} order in practice). The ticket scope is preserved
     * across pages. Fetches {@code limit+1} rows internally to detect
     * {@code hasMore} without a separate {@code COUNT(*)};
     * {@code totalElements} on the returned page is {@code null} by default.
     *
     * @param ticket the ticket whose events are being browsed; must have a
     *               persistent id
     * @param cursor previous-response cursor token (nullable for the first
     *               page); must have {@code sortSpec == "+id"} and a
     *               single-component numeric {@code keyTuple} or the call
     *               throws {@link IllegalArgumentException}.
     * @param limit  page size; must be {@code > 0}
     */
    CursorPage<TicketEvent> findEventsByCursor( Ticket ticket, @Nullable Cursor cursor, int limit );

    /**
     * Count open ({@code OPEN} + {@code IN_PROGRESS}) tickets grouped by
     * {@link TicketType}. Used by the admin curation-status surface.
     * <p>
     * Includes {@link TicketType#SCRATCHPAD}. This is the breakdown, not a workload figure, and it is
     * what makes the scratchpad exclusion in {@link #countOpen()} visible rather than invisible: the
     * difference between the two is exactly the SCRATCHPAD entry.
     */
    Map<TicketType, Long> countOpenByType();

    /**
     * Count tickets in a non-terminal state ({@code OPEN} + {@code IN_PROGRESS}), EXCLUDING
     * {@link TicketType#SCRATCHPAD}.
     * <p>
     * 🛑 The scratchpad exclusion is the point of the method, not a detail. A scratchpad is never
     * resolved — finishing with a dataset means removing it from the scratchpad, not closing the
     * ticket (Paul, 2026-08-31) — so counting one as open curation work would add a permanent +1 per
     * curator to every workload number. {@link #countOpenByType()} still reports it.
     */
    long countOpen();

    /**
     * @return the earliest {@code createdAt} across every ticket in a
     *         non-terminal state, EXCLUDING {@link TicketType#SCRATCHPAD}, or {@code null} if no
     *         open tickets exist. Used to surface "oldest open ticket age" on the admin
     *         curation-status surface.
     *         <p>
     *         Same exclusion and same reason as {@link #countOpen()}, and it bites harder here: a
     *         scratchpad outlives every real ticket, so including it would pin this number to the age
     *         of the first scratchpad ever provisioned and it would never move again.
     */
    @Nullable
    Date findOldestOpenCreatedAt();

    /**
     * Look one ticket up by id and project it to a {@link TicketSearchHitValueObject}, honouring the
     * same visibility rules as {@link #findSearchHitsByTitle}. Backs the "typed a ticket number"
     * half of {@code GET /tickets/search}.
     * <p>
     * Separate from the title query rather than folded into its {@code ORDER BY}: the ticket a
     * curator names by number can be older than the {@code limit} most recently touched title
     * matches, and a hit pushed off the end of that window is indistinguishable from one that does
     * not exist.
     *
     * @param openOnly            if true, only OPEN/IN_PROGRESS tickets are hits
     * @param scratchpadOwnerId   contact id of the caller, whose own {@link TicketType#SCRATCHPAD}
     *                            tickets are hits; null admits nobody's
     * @return the hit, or {@code null} when no ticket has that id or it is filtered out. An id that
     *         names no ticket is a non-hit, never an error.
     */
    @Nullable
    TicketSearchHitValueObject findSearchHitById( Long id, boolean openOnly, @Nullable Long scratchpadOwnerId );

    /**
     * Find tickets whose title contains {@code titleFragment}, case-insensitively, projected to
     * {@link TicketSearchHitValueObject} and ordered by {@code updatedAt} descending. Backs the
     * "typed some of the title" half of {@code GET /tickets/search}.
     * <p>
     * {@code targetCount} on each hit is counted by the database; no {@code TicketTarget} row is
     * fetched, which is the point of the endpoint.
     *
     * @param titleFragment     matched as a substring; its {@code LIKE} wildcards are escaped, so a
     *                          title fragment containing {@code %} or {@code _} matches literally
     * @param openOnly          if true, only OPEN/IN_PROGRESS tickets are hits
     * @param scratchpadOwnerId contact id of the caller, whose own {@link TicketType#SCRATCHPAD}
     *                          tickets are hits; null admits nobody's
     * @param limit             max rows to return; values &lt;= 0 are treated as "no limit"
     */
    List<TicketSearchHitValueObject> findSearchHitsByTitle( String titleFragment, boolean openOnly,
            @Nullable Long scratchpadOwnerId, int limit );

    /**
     * Progress rows for the tickets whose title starts with {@code titlePrefix} (case-insensitive,
     * {@code LIKE} wildcards escaped), most recently updated first. Scratchpads are never included.
     * <p>
     * Everything is computed by the database and no {@code TicketTarget} or {@code TicketEvent} entity is
     * loaded: one query for the tickets, one grouped count over their targets, and one single-row lookup per
     * ticket for its latest comment.
     *
     * @param openOnly      if true, only OPEN/IN_PROGRESS tickets
     * @param commentPrefix when non-null, {@code latestComment} is the latest comment whose stored text starts
     *                      with this (also when the text is stored as a JSON string, i.e. after a leading quote)
     * @param limit         max tickets; must be greater than zero
     */
    List<TicketProgressValueObject> findProgressByTitlePrefix( String titlePrefix, boolean openOnly,
            @Nullable String commentPrefix, int limit );
}
