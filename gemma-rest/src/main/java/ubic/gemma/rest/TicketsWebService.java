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
package ubic.gemma.rest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import ubic.gemma.core.security.authentication.UserManager;
import ubic.gemma.core.security.authentication.UserReadService;
import ubic.gemma.model.common.auditAndSecurity.User;
import ubic.gemma.model.common.auditAndSecurity.curation.Ticket;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketEventValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketMode;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketPriority;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketProgressValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketSearchHitValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketSummaryForTargetValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketState;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTarget;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTargetStatus;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTargetType;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketType;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentDao;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;
import ubic.gemma.persistence.service.expression.experiment.PreboardedExperimentService;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTargetValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketValueObject;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.TicketService;
import ubic.gemma.persistence.util.CursorPage;
import ubic.gemma.persistence.util.Slice;
import ubic.gemma.rest.util.CursorPaginatedResponseDataObject;
import ubic.gemma.rest.util.OpenApiResponseTypes.*;
import ubic.gemma.rest.util.PaginatedResponseDataObject;
import ubic.gemma.rest.util.ResponseDataObject;
import ubic.gemma.rest.util.ResponseErrorObject;
import ubic.gemma.rest.util.args.CursorArg;
import ubic.gemma.rest.util.args.LimitArg;
import ubic.gemma.rest.util.args.OffsetArg;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static ubic.gemma.rest.util.Responders.paginate;
import static ubic.gemma.rest.util.Responders.paginateByCursor;
import static ubic.gemma.rest.util.Responders.respond;

/**
 * RESTful interface for curation tickets (Phase B-2 of
 * {@code AUDIT_AS_WORKFLOW_RECCE.md}). Read endpoints are open to any caller
 * the rest of the v2 surface accepts; write endpoints (POST/PUT/DELETE)
 * require an authenticated principal — anonymous callers get a 401/403 via
 * {@link PreAuthorize}.
 *
 * <p>DELETE is a SOFT close: the ticket is transitioned to
 * {@link TicketState#CANCELLED} and a CANCELLED event is appended. The
 * ticket row + its event log are preserved (Decision 4 of the recce:
 * append-only).</p>
 *
 * @author paul
 */
@Service
@Path("/tickets")
@Tag(name = "Tickets", description = "Curation workflow tickets")
public class TicketsWebService {

    private final TicketService ticketService;
    private final UserManager userManager;
    private final UserReadService userReadService;
    private final ExpressionExperimentService expressionExperimentService;
    private final PreboardedExperimentService preboardedExperimentService;

    @Autowired
    public TicketsWebService( TicketService ticketService, UserManager userManager, UserReadService userReadService,
            ExpressionExperimentService expressionExperimentService,
            PreboardedExperimentService preboardedExperimentService ) {
        this.ticketService = ticketService;
        this.userManager = userManager;
        this.userReadService = userReadService;
        this.expressionExperimentService = expressionExperimentService;
        this.preboardedExperimentService = preboardedExperimentService;
    }

    /**
     * Fill in {@code displayLabel} / {@code displayName} on every EXPRESSION_EXPERIMENT target, and
     * {@code displayLabel} on every PREBOARDED_EXPERIMENT target, across the given tickets — one query per
     * kind for the whole batch.
     * <p>
     * The fields have been on {@link TicketTargetValueObject} since Phase B-2 and nothing ever wrote
     * them, so a ticket's targets arrived as bare ids and the navigator rendered "31491 (no title)"
     * however many rows deep the ticket went. The UI resolved them itself at five requests per ticket
     * (/datasets/{ids} caps limit at 100); a populated label makes that resolver dead code.
     * <p>
     * 🛑 Batched across ALL the tickets passed, not per ticket: the dashboard renders a page of them,
     * and one query per ticket would just move uib's N+1 onto the server.
     * <p>
     * Ids the caller cannot read are not resolved and keep their null, which is the documented
     * fallback — {@code loadIdentifiers} is ACL-filtered, so a ticket cannot be used to read out the
     * name of a dataset the caller cannot see.
     */
    private void resolveTargetLabels( Collection<TicketValueObject> tickets ) {
        Set<Long> eeIds = new HashSet<>();
        Set<Long> preboardedIds = new HashSet<>();
        for ( TicketValueObject t : tickets ) {
            if ( t == null || t.getTargets() == null ) {
                continue;
            }
            for ( TicketTargetValueObject tt : t.getTargets() ) {
                if ( tt.getTargetId() == null ) {
                    continue;
                }
                if ( tt.getTargetType() == TicketTargetType.EXPRESSION_EXPERIMENT ) {
                    eeIds.add( tt.getTargetId() );
                } else if ( tt.getTargetType() == TicketTargetType.PREBOARDED_EXPERIMENT ) {
                    preboardedIds.add( tt.getTargetId() );
                }
            }
        }
        if ( eeIds.isEmpty() && preboardedIds.isEmpty() ) {
            return;
        }
        Map<Long, ExpressionExperimentDao.Identifiers> byId = new HashMap<>();
        for ( ExpressionExperimentDao.Identifiers i : expressionExperimentService.loadIdentifiers( eeIds ) ) {
            byId.put( i.getId(), i );
        }
        // One query for every preboarded target across the whole page, for the same reason the EE lookup is
        // batched: a batch triage ticket carries every candidate from its scrape, so per-target loads would
        // put the navigator's N+1 on the server instead of the client.
        Map<Long, String> preboardedAccessions = preboardedIds.isEmpty()
                ? Collections.emptyMap()
                : preboardedExperimentService.loadAccessions( preboardedIds );
        for ( TicketValueObject t : tickets ) {
            if ( t == null || t.getTargets() == null ) {
                continue;
            }
            for ( TicketTargetValueObject tt : t.getTargets() ) {
                if ( tt.getTargetType() == TicketTargetType.EXPRESSION_EXPERIMENT ) {
                    ExpressionExperimentDao.Identifiers i = byId.get( tt.getTargetId() );
                    if ( i != null ) {
                        tt.setDisplayLabel( i.getShortName() );
                        tt.setDisplayName( i.getName() );
                    }
                } else if ( tt.getTargetType() == TicketTargetType.PREBOARDED_EXPERIMENT ) {
                    String accession = preboardedAccessions.get( tt.getTargetId() );
                    if ( accession != null ) {
                        // A preboarded row has no name of its own -- it is an accession Gemma has not loaded.
                        tt.setDisplayLabel( accession );
                    }
                }
            }
        }
    }

    /** Single-ticket form of {@link #resolveTargetLabels(Collection)}; returns its argument. */
    private TicketValueObject withTargetLabels( TicketValueObject vo ) {
        resolveTargetLabels( Collections.singletonList( vo ) );
        return vo;
    }

    /** Collection form of {@link #resolveTargetLabels(Collection)}; returns its argument. CursorPage is
     * itself a List, so a page of tickets goes through here too. */
    private <C extends Collection<TicketValueObject>> C withTargetLabels( C vos ) {
        resolveTargetLabels( vos );
        return vos;
    }


    /**
     * List tickets with optional filters and offset/limit or cursor pagination.
     * <p>
     * Step 1o of {@code CURSOR_PAGINATION_STEP1_PLAN.md} adds opt-in keyset
     * (cursor) pagination alongside the legacy offset path. Legacy mode keeps
     * the {@code t.updatedAt desc} ordering used for human-readable
     * dashboards; cursor mode forces a single-component ascending {@code id}
     * sort because the cursor DAO restricts cursors to id-only sorts until
     * the phase-B indexed-column audit lands.
     */
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "List curation tickets",
            description = "Filterable, paginated list of curation tickets. "
                    + "Event logs are NOT included for payload economy; fetch /{id} for events.\n\n"
                    + "Supports two pagination modes. Legacy mode: pass `offset` (and `limit`); "
                    + "response includes `offset` and `totalElements`; ordering is "
                    + "`updatedAt` desc (the dashboard-friendly default). "
                    + "Cursor mode (recommended for deep listings and consistency under writes "
                    + "as the ticket table grows): pass an opaque `cursor` token from a "
                    + "previous response's `nextCursor` / `prevCursor` field. "
                    + "`offset` and `cursor` are mutually exclusive — passing a non-null "
                    + "`cursor` selects cursor mode. In cursor mode the result is always "
                    + "sorted by ascending `id` (cursor mode forces a single-component id "
                    + "sort pending the indexed-column audit in phase B); the full filter set "
                    + "(`openOnly`, `assignee`, `priority`, `type`, `state`, `targetType`, "
                    + "`updatedSince`) is honoured identically in both modes; `totalElements` "
                    + "is `null` by default (no count query per request).\n\n"
                    + "Filter precedence note: `state` and `openOnly` are mutually exclusive — "
                    + "a passed `state` pins the predicate to that single state and the "
                    + "`openOnly` flag is ignored. With no `state` parameter, `openOnly=true` "
                    + "retains its legacy OPEN+IN_PROGRESS semantics.\n\n"
                    + "Curator scratchpads are INCLUDED here and reachable with `type=SCRATCHPAD`. This is a "
                    + "list, not a workload figure, so it is not filtered — the exclusion applies to the counts "
                    + "on `GET /tickets/summary`. Use `GET /tickets/scratchpad` for the caller's own.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The matching tickets, in whichever pagination envelope the request selected.",
                            content = @Content(schema = @Schema(oneOf = {
                                    PaginatedResponseDataObjectTicketValueObject.class,
                                    CursorPaginatedResponseDataObjectTicketValueObject.class
                            }))),
            })
    public Object getTickets(
            @Parameter(description = "If true, restrict to OPEN/IN_PROGRESS tickets. Ignored when `state` is supplied.")
            @QueryParam("openOnly") @DefaultValue("false") boolean openOnly,
            @Parameter(description = "Filter by current assignee (Contact id).")
            @QueryParam("assignee") @Nullable Long assigneeId,
            @Parameter(description = "Filter by priority.")
            @QueryParam("priority") @Nullable TicketPriority priority,
            @Parameter(description = "Filter by ticket type (e.g. GENERIC, AGENT_PROPOSAL, NEEDS_ATTENTION).")
            @QueryParam("type") @Nullable TicketType type,
            @Parameter(description = "Filter by exact ticket state (OPEN, IN_PROGRESS, RESOLVED, CANCELLED). When supplied this overrides `openOnly`.")
            @QueryParam("state") @Nullable TicketState state,
            @Parameter(description = "Filter to tickets whose target collection includes a target of this type (EXPRESSION_EXPERIMENT, ARRAY_DESIGN, etc).")
            @QueryParam("targetType") @Nullable TicketTargetType targetType,
            @Parameter(description = "ISO-8601 date/time; restrict to tickets with `updatedAt >=` this value.")
            @QueryParam("updatedSince") @Nullable Date updatedSince,
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") @DefaultValue("0") OffsetArg offsetArg,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limitArg,
            @Parameter(description = "Opaque keyset-pagination cursor token; mutually exclusive with `offset`.")
            @QueryParam("cursor") CursorArg cursorArg
    ) {
        int limit = limitArg.getValue();
        if ( cursorArg != null ) {
            // Mutual-exclusion: a non-null cursor selects cursor mode. The default offset=0 is
            // not considered user-supplied (parallels GET /genes step 1b and the other 1c-1n
            // conversions). In cursor mode the full filter set (openOnly, assigneeId, priority,
            // type, state, targetType, updatedSince) is honoured identically; the legacy
            // updatedAt-desc sort is swapped for a single-component +id ascending sort because
            // the DAO restricts cursors to id-only sorts until the phase-B index audit lands.
            CursorPage<Ticket> page = ticketService.findTicketsByCursor(
                    openOnly, assigneeId, priority, type, state, targetType, updatedSince,
                    cursorArg.getValue(), limit );
            CursorPage<TicketValueObject> voPage = withTargetLabels( page.map( TicketValueObject::from ) );
            return paginateByCursor( voPage, new String[] { "id" } );
        }
        int offset = offsetArg.getValue();
        List<Ticket> tickets = ticketService.findTickets( openOnly, assigneeId, priority,
                type, state, targetType, updatedSince, offset, limit );
        long total = ticketService.countTickets( openOnly, assigneeId, priority,
                type, state, targetType, updatedSince );
        List<TicketValueObject> vos = withTargetLabels( tickets.stream()
                .map( TicketValueObject::from )
                .collect( Collectors.toList() ) );
        Slice<TicketValueObject> slice = new Slice<>( vos, null, offset, limit, total );
        return paginate( slice, new String[] { "id" } );
    }

    /**
     * Calling admin's own ticket queue: assigned-to-me + the few cheap counters that
     * back a "My Queue" card in the curation-UI. Splits assigned tickets into open
     * (OPEN + IN_PROGRESS) and recently-resolved buckets — both capped per request
     * to keep the response compact.
     * <p>
     * Carries no scratchpad filter and needs none: every list here is scoped by ASSIGNEE, and a
     * scratchpad is provisioned with a reporter and no assignee, so it does not reach this queue.
     * The scratchpad has its own handle at {@code GET /tickets/scratchpad}; a curator who does
     * assign one to themselves has asked for it in their queue.
     */
    @GET
    @Path("/mine")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "List tickets assigned to the calling admin",
            description = "Convenience view over `GET /tickets?assignee={me}`. Returns two lists: `open` (OPEN + IN_PROGRESS, capped at `limit`, default 50) sorted by `updatedAt desc`; and `recentlyResolved` (RESOLVED + CANCELLED with updatedAt within the last `resolvedWithinDays` days, default 7, capped at `limit`). Sorted by updatedAt desc. Both lists carry the lightweight TicketValueObject (no event log). Use `GET /tickets/{id}` for the full ticket including events.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The calling admin's assigned tickets, split into open and recently-resolved, each bucket capped per request.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "401", description = "Not authenticated.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<MyQueueResponse> getMyQueue(
            @Parameter(description = "Max items in each list. Defaults to 50, capped at 200.")
            @QueryParam("limit") @DefaultValue("50") int limit,
            @Parameter(description = "Window for `recentlyResolved`, in days. Defaults to 7.")
            @QueryParam("resolvedWithinDays") @DefaultValue("7") int resolvedWithinDays
    ) {
        Long meId = currentUserContactId();
        int cappedLimit = Math.min( Math.max( limit, 1 ), 200 );

        // Open + InProgress: reuse findTickets(openOnly=true, assignee=me)
        List<Ticket> open = ticketService.findTickets( true, meId, null, 0, cappedLimit );

        // Recently-resolved: pull a generous superset of resolved-by-me, filter by date in-memory.
        // The dao doesn't expose a state+since filter today; pulling cappedLimit*3 keeps the
        // payload bounded while still letting us trim to the time window. If this proves too
        // coarse the next iteration can add a TicketDao.findResolvedSince(assignee, since, limit).
        List<Ticket> resolvedSuperset = ticketService.findTickets( false, meId, null, 0, cappedLimit * 3 );
        long cutoffMillis = System.currentTimeMillis() - resolvedWithinDays * 24L * 3600L * 1000L;
        List<Ticket> recentlyResolved = new ArrayList<>();
        for ( Ticket t : resolvedSuperset ) {
            if ( t.getState() == TicketState.RESOLVED || t.getState() == TicketState.CANCELLED ) {
                Date updated = t.getUpdatedAt();
                if ( updated != null && updated.getTime() >= cutoffMillis ) {
                    recentlyResolved.add( t );
                    if ( recentlyResolved.size() >= cappedLimit ) break;
                }
            }
        }

        MyQueueResponse body = new MyQueueResponse();
        body.assigneeContactId = meId;
        body.openLimit = cappedLimit;
        body.resolvedWithinDays = resolvedWithinDays;
        body.open = withTargetLabels( open.stream().map( TicketValueObject::from ).collect( Collectors.toList() ) );
        body.recentlyResolved = withTargetLabels( recentlyResolved.stream().map( TicketValueObject::from ).collect( Collectors.toList() ) );
        body.openCount = body.open.size();
        body.recentlyResolvedCount = body.recentlyResolved.size();
        return respond( body );
    }

    /**
     * Lightweight counters about the calling admin's ticket workload. Cheap (two count
     * queries + one find for oldest-open); intended for top-of-page badges.
     * <p>
     * Assignee-scoped like {@link #getMyQueue}, so a scratchpad — reported by the curator, assigned
     * to nobody — is already out of these counts without a type filter.
     */
    @GET
    @Path("/summary/me")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Workload summary for the calling admin",
            description = "Returns counts of open (OPEN+IN_PROGRESS) and total tickets assigned to the calling admin, plus the age of the oldest open ticket in days. No event logs, no list of tickets — see `/tickets/mine` for those.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Counts describing the calling admin's workload.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "401", description = "Not authenticated.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<MyQueueSummaryResponse> getMyQueueSummary() {
        Long meId = currentUserContactId();
        long openCount = ticketService.countTickets( true, meId, null );
        long totalCount = ticketService.countTickets( false, meId, null );
        // Oldest open: ask for one ticket sorted ascending by updatedAt? The current dao sorts
        // desc; for the dashboard we read the top-1 of a generous slice and pick the min created.
        Long oldestOpenAgeDays = null;
        if ( openCount > 0 ) {
            List<Ticket> openSlice = ticketService.findTickets( true, meId, null, 0, 200 );
            long oldestCreated = Long.MAX_VALUE;
            for ( Ticket t : openSlice ) {
                if ( t.getCreatedAt() != null && t.getCreatedAt().getTime() < oldestCreated ) {
                    oldestCreated = t.getCreatedAt().getTime();
                }
            }
            if ( oldestCreated != Long.MAX_VALUE ) {
                oldestOpenAgeDays = ( System.currentTimeMillis() - oldestCreated ) / ( 24L * 3600L * 1000L );
            }
        }
        MyQueueSummaryResponse body = new MyQueueSummaryResponse();
        body.assigneeContactId = meId;
        body.openCount = openCount;
        body.totalCount = totalCount;
        body.oldestOpenAgeDays = oldestOpenAgeDays;
        return respond( body );
    }

    private Long currentUserContactId() {
        User u = userManager.getCurrentUser();
        if ( u == null ) {
            throw new jakarta.ws.rs.NotAuthorizedException( "anonymous callers have no ticket queue" );
        }
        return u.getId();
    }

    public static class MyQueueResponse {
        public Long assigneeContactId;
        public int openLimit;
        public int resolvedWithinDays;
        public int openCount;
        public int recentlyResolvedCount;
        public List<TicketValueObject> open;
        public List<TicketValueObject> recentlyResolved;
    }

    public static class MyQueueSummaryResponse {
        public Long assigneeContactId;
        public long openCount;
        public long totalCount;
        @Nullable
        public Long oldestOpenAgeDays;
    }

    /**
     * Global open-ticket roll-up for the admin dashboard's TicketsSection. Sums
     * {@link TicketService#countOpenByType()} for the total, exposes the per-type
     * breakdown for at-a-glance triage. Single DAO call; intended to fire on a
     * dashboard refetch interval.
     */
    @GET
    @Path("/summary")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Open-ticket roll-up across the corpus",
            description = "Returns the total open ticket count and a per-TicketType breakdown. Cheap (single grouped count query); intended for the admin Systems Monitoring dashboard panel.\n\n"
                    + "`totalOpen` EXCLUDES scratchpads. A SCRATCHPAD ticket is never resolved — a curator "
                    + "finishes with a dataset by removing it from the scratchpad — so counting one as open work "
                    + "would add a permanent +1 per curator. The count is not hidden: it is reported as "
                    + "`scratchpadOpen` and the `byType` breakdown still carries its `SCRATCHPAD` entry, so "
                    + "`totalOpen + scratchpadOpen == sum(byType)`.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Open-ticket counts across the whole corpus.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "401", description = "Not authenticated.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<OpenTicketSummaryResponse> getOpenTicketSummary() {
        java.util.Map<TicketType, Long> byType = ticketService.countOpenByType();
        long total = 0;
        for ( java.util.Map.Entry<TicketType, Long> e : byType.entrySet() ) {
            // Scratchpads are open forever by design, so they are not curation work to be got
            // through. They stay out of totalOpen and are reported on their own field instead;
            // byType still carries the SCRATCHPAD entry, so the exclusion is visible and
            // totalOpen + scratchpadOpen == sum(byType) holds.
            if ( e.getValue() != null && e.getKey() != TicketType.SCRATCHPAD ) total += e.getValue();
        }
        OpenTicketSummaryResponse body = new OpenTicketSummaryResponse();
        body.totalOpen = total;
        body.scratchpadOpen = byType.getOrDefault( TicketType.SCRATCHPAD, 0L );
        body.byType = new java.util.EnumMap<>( TicketType.class );
        // Ensure every enum value appears in the map even if count is zero — UI table
        // doesn't have to handle "missing key" vs "zero" specially.
        for ( TicketType t : TicketType.values() ) {
            body.byType.put( t, byType.getOrDefault( t, 0L ) );
        }
        return respond( body );
    }

    public static class OpenTicketSummaryResponse {
        /**
         * Open tickets across the corpus, EXCLUDING {@link TicketType#SCRATCHPAD}. See
         * {@link #scratchpadOpen} — this is deliberately not the sum of {@link #byType}.
         */
        public long totalOpen;
        /**
         * Open scratchpads, held out of {@link #totalOpen} so the exclusion is a number a caller can
         * see and add back rather than a filter it has to know about. Equals the {@code SCRATCHPAD}
         * entry of {@link #byType}, and roughly tracks the number of curators who have used one.
         */
        public long scratchpadOpen;
        /** Per-type open counts. Every {@link TicketType} appears, including {@code SCRATCHPAD}. */
        public java.util.Map<TicketType, Long> byType;
    }

    /**
     * The calling curator's scratchpad, provisioned on first access.
     * <p>
     * A scratchpad is one ticket per curator, kept open indefinitely, holding whatever they are
     * currently looking at; finishing with a dataset means removing it with
     * {@code DELETE /tickets/{id}/targets/{targetType}/{targetId}}, not resolving the ticket (Paul,
     * 2026-08-31). This route exists so a client has a direct handle on it without listing and
     * filtering — the dashboard pins it first, which is the client's job, not this route's.
     * <p>
     * ⚠️ The literal {@code /scratchpad} segment beats {@code /{id}}: JAX-RS sorts candidate methods
     * by literal character count before template count (JSR-370 §3.7.2), so this never reaches
     * {@link #getTicket} to be parsed as a {@code Long}. The sibling {@code /mine},
     * {@code /summary} and {@code /summary/me} routes rely on the same rule.
     */
    @GET
    @Path("/scratchpad")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Retrieve (and provision on first access) the calling curator's scratchpad",
            description = "Returns the caller's SCRATCHPAD ticket, creating it if they do not have one yet. "
                    + "The scratchpad is a single ticket per curator that stays open indefinitely; it carries "
                    + "`acceptsTargets: true`, so datasets are added with `POST /tickets/{id}/targets` and — this "
                    + "is how a scratchpad is finished with — removed again with "
                    + "`DELETE /tickets/{id}/targets/{targetType}/{targetId}`. The response includes the full event "
                    + "log, as `GET /tickets/{id}` does. Scratchpads are excluded from `totalOpen` on "
                    + "`GET /tickets/summary` (reported separately as `scratchpadOpen`) because a ticket that is "
                    + "never resolved is not outstanding work.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The caller's scratchpad ticket, created on this request if they did not have one.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "401", description = "Not authenticated.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<TicketValueObject> getScratchpad() {
        User me = userManager.getCurrentUser();
        if ( me == null ) {
            // Defensive — @PreAuthorize already excludes anonymous. Mirrors currentUserContactId().
            throw new jakarta.ws.rs.NotAuthorizedException( "anonymous callers have no scratchpad" );
        }
        // The service initializes the lazy fields inside its transaction, so this projection is safe
        // after it returns. See TicketServiceImpl#initializeForProjection.
        Ticket scratchpad = ticketService.getOrCreateScratchpad( me );
        return respond( withTargetLabels( TicketValueObject.from( scratchpad, true ) ) );
    }

    /**
     * Ticket picker: "choose a ticket by typing". Distinct from {@code GET /tickets?query=} in one
     * respect that matters — a hit carries {@code targetCount}, not the {@code targets} array, so
     * drawing twenty rows does not pull several hundred target rows to do it.
     */
    @GET
    @Path("/search")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Search tickets by id or title, for a ticket picker",
            description = "Matches `query` against a ticket id typed verbatim — `6` finds ticket 6, listed first — "
                    + "or, case-insensitively, against any substring of the title. A curator has whichever of the "
                    + "two is to hand. A `query` that parses as an id but names no ticket is simply not a hit; it is "
                    + "NOT a 404.\n\n"
                    + "Hits are ordered exact-id-match first, then by `updatedAt` descending — the ticket wanted is "
                    + "usually one being worked.\n\n"
                    + "Each hit carries `targetCount` rather than the `targets` array, counted in SQL, so a picker "
                    + "rendering 20 hits does not fetch the targets of each. Use `GET /tickets/{id}` for the targets "
                    + "themselves.\n\n"
                    + "`openOnly` defaults to **true**: work is rarely added to a closed ticket.\n\n"
                    + "Scratchpad tickets (`type=SCRATCHPAD`) are offered only to the curator who reported them — "
                    + "your own scratchpad is a reasonable place to file the experiment in hand, another curator's "
                    + "is not — and to nobody when the caller is anonymous. This is a relevance rule, not an access "
                    + "control: a scratchpad left out here is still readable through `GET /tickets` and "
                    + "`GET /tickets/{id}`.\n\n"
                    + "`limit` defaults to 20 and is refused with a 400 above 100 rather than silently clamped.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The matching tickets as thin picker rows.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<List<TicketSearchHitValueObject>> searchTickets(
            @Parameter(description = "A ticket id typed verbatim, or a fragment of a ticket title. Required.", required = true)
            @QueryParam("query") String query,
            @Parameter(description = "If true (the default), restrict to OPEN/IN_PROGRESS tickets.")
            @QueryParam("openOnly") @DefaultValue("true") boolean openOnly,
            @Parameter(description = "Maximum number of hits to return.",
                    schema = @Schema(type = "integer", defaultValue = "20", minimum = "1"))
            @QueryParam("limit") @DefaultValue("20") LimitArg limitArg
    ) {
        if ( query == null || query.trim().isEmpty() ) {
            throw new BadRequestException( "A query must be supplied." );
        }
        // getValue() raises MalformedArgException — a 400 — above LimitArg.MAXIMUM rather than
        // clamping, so a client asking for 500 is told no instead of quietly getting 100. Same
        // rule the rest of this API already applies (/experiment-sets, /datasets/search).
        int limit = limitArg.getValue();
        return respond( ticketService.searchTickets( query, openOnly, callerContactIdOrNull(), limit ) );
    }

    /**
     * Thin per-ticket progress rows, for a table with one row per ticket. Unlike {@code GET /tickets} it carries
     * no {@code targets} or {@code events}, so a ticket with tens of thousands of targets is one small row.
     */
    @GET
    @Path("/progress")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Per-ticket progress: owner, state, due date, target counts by status, latest comment",
            description = "One row per ticket whose title starts with `titlePrefix` (case-insensitive), most recently "
                    + "updated first. Each row carries `assigneeId`/`assigneeName`, `state`, `priority`, `dueDate`, "
                    + "`targetCount`, `targetCountsByStatus` (NOT_DONE, UNDERWAY and DONE, each present and zero when "
                    + "empty) and `latestComment`/`latestCommentAt`, the most recent COMMENTED event. Counts and the "
                    + "comment are computed in SQL; no target or event is loaded.\n\n"
                    + "`commentPrefix`, when given, restricts `latestComment` to the latest comment whose text starts "
                    + "with it (for example `Blocked:`); a ticket with none gets null.\n\n"
                    + "`openOnly` defaults to **false** here, since a finished ticket is still a row in a tracking "
                    + "table. Scratchpads are never listed. `limit` defaults to 50 and is refused with a 400 above 100.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The progress rows.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<List<TicketProgressValueObject>> getTicketProgress(
            @Parameter(description = "Ticket title prefix, for example `Expansion:`. Required.", required = true)
            @QueryParam("titlePrefix") String titlePrefix,
            @Parameter(description = "If true, restrict to OPEN/IN_PROGRESS tickets.")
            @QueryParam("openOnly") @DefaultValue("false") boolean openOnly,
            @Parameter(description = "Restrict `latestComment` to comments starting with this text, e.g. `Blocked:`.")
            @QueryParam("commentPrefix") String commentPrefix,
            @Parameter(description = "Maximum number of tickets to return.",
                    schema = @Schema(type = "integer", defaultValue = "50", minimum = "1"))
            @QueryParam("limit") @DefaultValue("50") LimitArg limitArg
    ) {
        if ( titlePrefix == null || titlePrefix.trim().isEmpty() ) {
            throw new BadRequestException( "A titlePrefix must be supplied." );
        }
        return respond( ticketService.getProgress( titlePrefix, openOnly, commentPrefix, limitArg.getValue() ) );
    }

    /**
     * The calling user's contact id, or null when the caller is anonymous.
     * <p>
     * Deliberately not {@link #currentUserContactId()}, which refuses anonymous callers: the ticket
     * read surface is open to whoever the rest of the v2 read surface is open to, and this id is
     * used only to decide whose scratchpad is worth offering.
     */
    @Nullable
    private Long callerContactIdOrNull() {
        User u = userManager.getCurrentUser();
        return u != null ? u.getId() : null;
    }

    /**
     * Retrieve a single ticket, including its full event log.
     */
    @GET
    @Path("/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve a single ticket by id, with full event log",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The ticket, with its full event log.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<TicketValueObject> getTicket(
            @Parameter(description = "Identifier of the ticket.") @PathParam("id") Long id
    ) {
        // Use the service-side VO projection so the lazy collections (reporter, events,
        // each event's actor) initialize INSIDE the service's @Transactional rather than
        // raising LazyInitializationException once the session closes. See
        // TicketServiceImpl.loadValueObject + the regression IT.
        TicketValueObject vo = withTargetLabels( ticketService.loadValueObject( id, true ) );
        if ( vo == null ) {
            throw new NotFoundException( "No ticket with id " + id );
        }
        return respond( vo );
    }

    /**
     * Retrieve only the event log for a ticket. Intended for client-side
     * polling — cheaper than re-fetching the whole ticket.
     * <p>
     * Step 1r of {@code CURSOR_PAGINATION_STEP1_PLAN.md} adds opt-in
     * keyset (cursor) pagination alongside the legacy unpaginated path.
     * Legacy mode (no {@code cursor}) returns the full event list as a
     * {@link ResponseDataObject} (occurredAt-asc ordering); cursor mode
     * pages by ascending {@code id} (the cursor DAO restricts cursors to
     * single-component id sorts until the phase-B indexed-column audit
     * lands &mdash; events on a ticket are appended monotonically so
     * id-asc tracks occurredAt-asc in practice).
     */
    @GET
    @Path("/{id}/events")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve only the event log for a ticket",
            description = "Legacy mode (no `cursor` parameter): returns the full unpaginated event "
                    + "list in the existing shape (no count query, full result set, sorted by `occurredAt`). "
                    + "Cursor mode (recommended for tickets accumulating long workflow histories): "
                    + "pass an opaque `cursor` token from a previous response's `nextCursor` / `prevCursor` "
                    + "field along with a `limit`. In cursor mode the result is always sorted by ascending `id` "
                    + "(cursor mode forces a single-component id sort pending the indexed-column audit in phase B; "
                    + "ticket events are append-only so id-asc tracks occurredAt-asc in practice); the path-derived "
                    + "ticket scope is preserved; `totalElements` is `null` by default (no count query per request).",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The ticket's event log — a plain list, or the cursor envelope when a `cursor` was supplied.",
                            content = @Content(schema = @Schema(oneOf = {
                                    ResponseDataObjectListTicketEventValueObject.class,
                                    CursorPaginatedResponseDataObjectTicketEventValueObject.class
                            }))),
                    @ApiResponse(responseCode = "404", description = "The ticket does not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Object getTicketEvents(
            @Parameter(description = "Identifier of the ticket.") @PathParam("id") Long id,
            @Parameter(description = "Opaque keyset-pagination cursor token.")
            @QueryParam("cursor") CursorArg cursorArg,
            @Parameter(description = "Page size for cursor mode (ignored when no `cursor` is supplied).")
            @QueryParam("limit") @DefaultValue("20") LimitArg limitArg
    ) {
        Ticket t = ticketService.load( id );
        if ( t == null ) {
            throw new NotFoundException( "No ticket with id " + id );
        }
        if ( cursorArg != null ) {
            // the service initializes each event's actor; the map() below runs after its transaction
            CursorPage<TicketEventValueObject> page = ticketService
                    .findEventsByCursor( t, cursorArg.getValue(), limitArg.getValue() )
                    .map( TicketEventValueObject::from );
            return paginateByCursor( page, new String[] { "id" } );
        }
        // 🛑 Projected by the service, inside its transaction. Building the VO here from the entity
        // `t` above -- which this did -- reads the event log and each event's actor on a ticket
        // loaded and detached, and answered 500 "Could not initialize proxy [Contact#1] - no
        // session" for every ticket whose events have an actor, which is all of them.
        TicketValueObject vo = ticketService.loadValueObject( id, true );
        if ( vo == null ) {
            throw new NotFoundException( "No ticket with id " + id );
        }
        return respond( vo.getEvents() );
    }

    /**
     * Open a new ticket. The current authenticated user is recorded as the
     * reporter. Per Decision 3 of {@code AUDIT_AS_WORKFLOW_RECCE.md}, any
     * authenticated principal may create a ticket; anonymous callers are
     * denied at the {@link PreAuthorize} layer.
     *
     * @return 201 Created with the new {@link TicketValueObject} (event log
     * included so the caller can see the seeded OPENED event without a
     * follow-up GET).
     */
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Open a new curation ticket",
            description = "Creates a new ticket; the authenticated user is recorded as the reporter. "
                    + "The response includes the seeded OPENED event.\n\n"
                    + "Each entry in `targets` may carry its own `payload` — opaque JSON text, with an "
                    + "optional `payloadSchemaVersion` — holding the task for that one target, written in "
                    + "this call rather than by a follow-up per target. The ticket's own `body` and "
                    + "`payload` are one per ticket, so a finding that differs per target belongs here.",
            responses = {
                    @ApiResponse(responseCode = "201", description = "The ticket as opened, with the seeded OPENED event already in its log.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseDataObjectTicketValueObject.class)))
            })
    public Response createTicket( CreateTicketRequest req ) {
        if ( req == null ) {
            throw new BadRequestException( "Request body is required." );
        }
        if ( req.getType() == null ) {
            throw new BadRequestException( "type is required." );
        }
        if ( req.getTitle() == null || req.getTitle().trim().isEmpty() ) {
            throw new BadRequestException( "title is required." );
        }
        if ( req.getTargets() == null || req.getTargets().isEmpty() ) {
            throw new BadRequestException( "At least one target is required." );
        }
        User reporter = userManager.getCurrentUser();
        if ( reporter == null ) {
            // Defensive — @PreAuthorize already excludes anonymous, but the
            // user-manager contract permits null on edge cases.
            throw new BadRequestException( "No authenticated user resolved." );
        }
        Set<TicketTarget> targets = new HashSet<>();
        for ( TicketTargetRequest tr : req.getTargets() ) {
            if ( tr.getTargetType() == null || tr.getTargetId() == null ) {
                throw new BadRequestException( "Each target requires targetType and targetId." );
            }
            TicketTarget tt = TicketTarget.Factory.newInstance( tr.getTargetType(), tr.getTargetId() );
            if ( tr.getStatus() != null ) {
                tt.setStatus( tr.getStatus() );
            }
            // Set on the target itself, so the whole batch is written by openTicket's single insert.
            tt.setPayload( tr.getPayload() );
            tt.setPayloadSchemaVersion( tr.getPayloadSchemaVersion() );
            targets.add( tt );
        }
        Ticket created;
        try {
            created = ticketService.openTicket( reporter, req.getType(), req.getTitle(), targets );
        } catch ( IllegalStateException e ) {
            // a rule about the caller's existing tickets, not a malformed request -- currently the
            // one-scratchpad-per-curator rule, which used to surface as a raw constraint violation
            throw new ClientErrorException( e.getMessage(), Response.Status.CONFLICT, e );
        }

        // Optional follow-up mutations seeded from the create payload.
        List<String> changedFields = new ArrayList<>();
        if ( req.getPriority() != null ) {
            created.setPriority( req.getPriority() );
            changedFields.add( "priority" );
        }
        if ( req.getDueDate() != null ) {
            created.setDueDate( req.getDueDate() );
            changedFields.add( "dueDate" );
        }
        if ( req.getBody() != null ) {
            created.setBody( req.getBody() );
            changedFields.add( "body" );
        }
        if ( req.getAcceptsTargets() != null ) {
            created.setAcceptsTargets( req.getAcceptsTargets() );
            changedFields.add( "acceptsTargets" );
        }
        if ( req.getMode() != null ) {
            created.setMode( req.getMode() );
            changedFields.add( "mode" );
        }
        // Create-only: the payload records what question the screen asked, so rewriting it later would
        // rewrite what curators were shown. PATCH deliberately does not offer it.
        if ( req.getPayload() != null ) {
            created.setPayload( req.getPayload() );
            changedFields.add( "payload" );
        }
        if ( req.getPayloadSchemaVersion() != null ) {
            created.setPayloadSchemaVersion( req.getPayloadSchemaVersion() );
            changedFields.add( "payloadSchemaVersion" );
        }
        if ( !changedFields.isEmpty() ) {
            // No TicketEvent for metadata edits, but the governance audit
            // trail picks up the change via @Audited(TicketMetadataChangedEvent).
            ticketService.updateMetadata( created, String.join( ", ", changedFields ) );
        }
        if ( req.getAssigneeId() != null ) {
            User assignee = userReadService.load( req.getAssigneeId() );
            if ( assignee == null ) {
                throw new BadRequestException( "No user with id " + req.getAssigneeId() );
            }
            created = ticketService.assign( created, reporter, assignee );
        }
        // 🛑 Projected by the service, inside its transaction -- same rule as the GET and PUT paths.
        // Building the VO from `created` read the reporter through whatever instance the last
        // service call returned; assign() hands back a REATTACHED ticket whose reporter is an
        // uninitialized proxy, so every create that named an assignee answered 500 "Could not
        // initialize proxy [Contact#6886] - the owning session was closed" AFTER the ticket had been
        // committed. A client retrying on 5xx minted duplicates (frinkbro, 2026-09-11).
        TicketValueObject vo = ticketService.loadValueObject( created.getId(), true );
        if ( vo == null ) {
            throw new IllegalStateException( "Ticket " + created.getId() + " disappeared immediately after creation." );
        }
        return Response.status( Response.Status.CREATED )
                .entity( new ResponseDataObject<>( withTargetLabels( vo ) ) )
                .build();
    }

    /**
     * Open a ticket over an experiment named by accession, resolving the
     * accession to the dataset(s) in one call.
     *
     * <p>The seam the curation store has as {@code POST /tickets/from-accession},
     * minus the half that does not apply here. In the store that route imports
     * the experiment from Gemma and then opens the ticket; against Gemma the
     * experiment is already the source, so what is left is the resolution
     * step — which is exactly the part a caller holding an accession cannot do
     * without a second round trip.</p>
     *
     * @return 201 Created with the new ticket, targets attached.
     */
    @POST
    @Path("/from-accession")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Open a ticket over an experiment named by accession",
            description = "Resolves `accession` to the dataset(s) it names and opens a ticket over them, "
                    + "so a caller holding a GEO accession does not have to look the id up first.\n\n"
                    + "Resolution tries the external accession (`GSE12345`) and then the Gemma short "
                    + "name; for GEO-sourced datasets these are usually the same string, and trying both "
                    + "means a caller need not know which they hold.\n\n"
                    + "🛑 ONE ACCESSION CAN NAME SEVERAL DATASETS. A GSE that was split during import "
                    + "backs one experiment per split, and all of them become targets of the one ticket "
                    + "— a review of that accession is a review of every part. Picking one arbitrarily "
                    + "would silently drop the rest, and a caller that wants a single dataset should "
                    + "open the ticket by id through `POST /tickets` instead.\n\n"
                    + "`type` defaults to `CURATION`, which is where the store's own `REVIEW` maps. "
                    + "An accession naming nothing is a 404 and opens no ticket.",
            responses = {
                    @ApiResponse(responseCode = "201", description = "The ticket was opened.",
                            content = @Content(schema = @Schema(implementation = ResponseDataObjectTicketValueObject.class))),
                    @ApiResponse(responseCode = "400", description = "`accession` is missing or blank.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "No dataset carries that accession or short name.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response createTicketFromAccession( CreateTicketFromAccessionRequest req ) {
        if ( req == null || req.getAccession() == null || req.getAccession().trim().isEmpty() ) {
            throw new BadRequestException( "accession is required." );
        }
        String accession = req.getAccession().trim();

        // Accession first, short name second. For a GEO import the two are usually the same string, so
        // this is one lookup in the common case and a fallback for a caller holding the other kind.
        List<ExpressionExperiment> matches =
                new ArrayList<>( expressionExperimentService.findByAccession( accession ) );
        if ( matches.isEmpty() ) {
            ExpressionExperiment byShortName = expressionExperimentService.findByShortName( accession );
            if ( byShortName != null ) {
                matches.add( byShortName );
            }
        }
        if ( matches.isEmpty() ) {
            throw new NotFoundException( "No dataset carries the accession or short name " + accession + "." );
        }

        CreateTicketRequest delegate = new CreateTicketRequest();
        delegate.setType( req.getType() != null ? req.getType() : TicketType.CURATION );
        delegate.setTitle( req.getTitle() != null && !req.getTitle().trim().isEmpty()
                ? req.getTitle()
                : accession + " — ad-hoc review" );
        delegate.setBody( req.getBody() );
        delegate.setPriority( req.getPriority() );
        delegate.setMode( req.getMode() );
        delegate.setAssigneeId( req.getAssigneeId() );
        List<TicketTargetRequest> targets = new ArrayList<>( matches.size() );
        for ( ExpressionExperiment ee : matches ) {
            TicketTargetRequest t = new TicketTargetRequest();
            t.setTargetType( TicketTargetType.EXPRESSION_EXPERIMENT );
            t.setTargetId( ee.getId() );
            targets.add( t );
        }
        delegate.setTargets( targets );
        // Through the same method the ordinary create goes through, so the seeded OPENED event, the
        // scratchpad rule and the metadata follow-ups behave identically however the ticket was opened.
        return createTicket( delegate );
    }

    /**
     * Update mutable fields of a ticket. Any combination of the following
     * may be supplied in the body:
     * <ul>
     *   <li>{@code state} — transition; appends a STATE_CHANGED / RESOLVED /
     *       CANCELLED / REOPENED event.</li>
     *   <li>{@code assigneeId} — assign or re-assign (use a {@code null}
     *       JSON value to clear); appends an ASSIGNED event.</li>
     *   <li>{@code comment} — append a COMMENTED event with the supplied
     *       free-form body.</li>
     *   <li>{@code priority}, {@code dueDate}, {@code title}, {@code body},
     *       {@code mode} — metadata; no TicketEvent log entry, but a
     *       {@code TicketMetadataChangedEvent} is appended to the governance
     *       audit trail with the list of changed fields in NOTE.</li>
     * </ul>
     */
    @PUT
    @Path("/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Update a ticket (state, assignee, comment, metadata)",
            description = "Partial update: any subset of state / assigneeId / comment / priority / dueDate "
                    + "may be supplied. Each populated field triggers the corresponding service call and event.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The ticket after the change.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<TicketValueObject> updateTicket(
            @Parameter(description = "Identifier of the ticket.") @PathParam("id") Long id,
            UpdateTicketRequest req
    ) {
        if ( req == null ) {
            throw new BadRequestException( "Request body is required." );
        }
        Ticket ticket = ticketService.load( id );
        if ( ticket == null ) {
            throw new NotFoundException( "No ticket with id " + id );
        }
        User actor = userManager.getCurrentUser();
        if ( actor == null ) {
            throw new BadRequestException( "No authenticated user resolved." );
        }

        // Metadata first (priority, due date, title, body, mode) — no
        // TicketEvent log spam, but TicketMetadataChangedEvent on the
        // governance audit trail picks up the diff via updateMetadata().
        List<String> changedFields = new ArrayList<>();
        if ( req.getPriority() != null ) {
            ticket.setPriority( req.getPriority() );
            changedFields.add( "priority" );
        }
        if ( req.isDueDateSet() ) {
            ticket.setDueDate( req.getDueDate() );
            changedFields.add( "dueDate" );
        }
        if ( req.getTitle() != null ) {
            ticket.setTitle( req.getTitle() );
            changedFields.add( "title" );
        }
        if ( req.isBodySet() ) {
            ticket.setBody( req.getBody() );
            changedFields.add( "body" );
        }
        if ( req.getAcceptsTargets() != null ) {
            ticket.setAcceptsTargets( req.getAcceptsTargets() );
            changedFields.add( "acceptsTargets" );
        }
        if ( req.getMode() != null ) {
            ticket.setMode( req.getMode() );
            changedFields.add( "mode" );
        }
        if ( !changedFields.isEmpty() ) {
            ticket = ticketService.updateMetadata( ticket, String.join( ", ", changedFields ) );
        }

        // Assignee
        if ( req.isAssigneeIdSet() ) {
            User assignee = null;
            if ( req.getAssigneeId() != null ) {
                assignee = userReadService.load( req.getAssigneeId() );
                if ( assignee == null ) {
                    throw new BadRequestException( "No user with id " + req.getAssigneeId() );
                }
            }
            ticket = ticketService.assign( ticket, actor, assignee );
        }

        // Comment
        if ( req.getComment() != null && !req.getComment().isEmpty() ) {
            ticket = ticketService.addComment( ticket, actor, req.getComment() );
        }

        // State transition — last, so any companion edits land first.
        if ( req.getState() != null ) {
            ticket = ticketService.transition( ticket, req.getState(), actor, req.getReason() );
        }

        // Project the response through the service so reporter + events lazy-load inside
        // the service's @Transactional. Building from the handler-side `ticket` reference
        // would raise LazyInitializationException — same bug class as the GET path
        // (see TicketServiceImpl.loadValueObject + DetachedEntityRegression tests).
        TicketValueObject vo = withTargetLabels( ticketService.loadValueObject( id, true ) );
        if ( vo == null ) {
            // Race: ticket deleted between the mutation and the read. Surface as 404.
            throw new NotFoundException( "Ticket " + id + " disappeared after update." );
        }
        return respond( vo );
    }

    /**
     * PATCH alias for {@link #updateTicket(Long, UpdateTicketRequest)}. Same semantics —
     * Gemma's PUT has always behaved as a partial update (only fields explicitly set in
     * the request body are touched), which is exactly what PATCH expresses semantically.
     * The alias exists so callers (notably gemma-curation-ui) can use the verb that
     * matches their intent without forcing every existing PUT consumer to switch.
     */
    @PATCH
    @Path("/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Update a ticket (PATCH alias for PUT)",
            description = "Partial update; same fields and semantics as PUT /tickets/{id}. "
                    + "Provided so PATCH-leaning callers can use the verb that matches their intent.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The ticket after the change.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<TicketValueObject> patchTicket(
            @Parameter(description = "Identifier of the ticket.") @PathParam("id") Long id,
            UpdateTicketRequest req
    ) {
        return updateTicket( id, req );
    }

    /**
     * Update the status of a single {@link TicketTarget} on a multi-target
     * ticket — the canonical agent-workflow move. The agent picks up an
     * open ticket, marks each target {@link TicketTargetStatus#UNDERWAY}
     * when it starts work on it, then {@link TicketTargetStatus#DONE} when
     * it finishes. Appends a
     * {@link ubic.gemma.model.common.auditAndSecurity.curation.TicketEventType#TARGET_STATUS_CHANGED} event and a
     * {@code TicketTargetStatusChangedEvent} audit-trail row in lockstep.
     * No-op when the target is already at {@code status}.
     *
     * <p>The {@code targetRowId} path param is the {@code TicketTarget}
     * primary key (the row id), NOT the {@code targetId} field (which is
     * the FK to the targeted entity like an EE).</p>
     */
    /**
     * Add a target to a ticket that is open to additions.
     * <p>
     * The sibling of the PATCH below, which can only address a row that already exists and so cannot
     * create membership. Until this route a ticket's targets were fixed at creation.
     * <p>
     * Refused with 409 when the ticket does not accept additions, when it is RESOLVED, or when the
     * target is already on the ticket. The last is deliberately a 409 rather than a silent success:
     * "it was already there" is something the caller wants to know, and it matches how a duplicate
     * experiment tag is refused on {@code POST /annotations/datasets/{id}/annotations}.
     */
    @POST
    @Path("/{id}/targets")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Add a target to a ticket that accepts additions",
            description = "Appends targets to an existing ticket. Requires the ticket's `acceptsTargets` flag — it is "
                    + "false by default, so a ticket's targets stay as they were opened unless a curator opens it up, "
                    + "which is what makes a scratchpad. Idempotent on (targetType, targetId): re-adding is not an "
                    + "error, and the response splits the ids into `added` and `alreadyPresent` so a bulk call can be "
                    + "reported honestly. A RESOLVED or CANCELLED ticket is a 409, as is a ticket whose flag is off; "
                    + "an empty `targets` array is a 400, since an add that adds nothing is the bug. Each entry "
                    + "may carry its own `payload` / `payloadSchemaVersion`, the task for that target; a target "
                    + "already on the ticket is left exactly as it is, payload included, so a re-add cannot "
                    + "overwrite the task a curator is working from.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Which targets were added, which were already on the ticket, and the ticket as it now stands.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<AddTargetsResult> addTicketTarget(
            @Parameter(description = "Identifier of the ticket.") @PathParam("id") Long id,
            AddTargetRequest req
    ) {
        if ( req == null || req.getTargets() == null || req.getTargets().isEmpty() ) {
            // An add that adds nothing is the bug, not a no-op worth honouring.
            throw new BadRequestException( "Request body with a non-empty `targets` array is required." );
        }
        Ticket ticket = ticketService.load( id );
        if ( ticket == null ) {
            throw new NotFoundException( "No ticket with id " + id );
        }
        User actor = userManager.getCurrentUser();
        if ( actor == null ) {
            throw new BadRequestException( "No authenticated user resolved." );
        }
        List<Long> added = new ArrayList<>();
        List<Long> alreadyPresent = new ArrayList<>();
        for ( AddTargetRequest.TargetRef ref : req.getTargets() ) {
            if ( ref == null || ref.getTargetId() == null ) {
                throw new BadRequestException( "Each `targets` entry needs a `targetId`." );
            }
            TicketTargetType type = ref.getTargetType() != null ? ref.getTargetType() : TicketTargetType.EXPRESSION_EXPERIMENT;
            TicketService.TargetAddition outcome;
            try {
                outcome = ticketService.addTarget( ticket, type, ref.getTargetId(), actor,
                        ref.getPayload(), ref.getPayloadSchemaVersion() );
            } catch ( IllegalStateException e ) {
                // flag off, or the ticket is finished — a conflict with the ticket's state, not a
                // malformed request. Adding is idempotent, so a duplicate never reaches here.
                throw new ClientErrorException( e.getMessage(), Response.Status.CONFLICT, e );
            }
            // 🛑 The service says whether it added. Comparing ticket.getTargets().size() before and
            // after -- which this did -- reads a LAZY collection on a ticket this handler holds
            // detached, and threw LazyInitializationException before addTarget was ever reached.
            ticket = outcome.getTicket();
            if ( outcome.isAdded() ) {
                added.add( ref.getTargetId() );
            } else {
                alreadyPresent.add( ref.getTargetId() );
            }
        }
        TicketValueObject vo = withTargetLabels( ticketService.loadValueObject( id, true ) );
        if ( vo == null ) {
            throw new NotFoundException( "Ticket " + id + " disappeared after adding targets." );
        }
        return respond( new AddTargetsResult( added, alreadyPresent, vo ) );
    }

    /**
     * Remove a target from a ticket.
     * <p>
     * On a curator scratchpad this is what finishing looks like: the ticket stays open indefinitely and
     * the dataset leaves it (Paul, 2026-08-31). Addressed by {@code (targetType, targetId)} rather than
     * by row id, because the caller knows the experiment it is looking at, not the row id the server
     * minted.
     */
    @DELETE
    @Path("/{id}/targets/{targetType}/{targetId}")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Remove a target from a ticket",
            description = "Removes one target, addressed by type and Gemma id. Idempotent: removing a target the "
                    + "ticket does not have is a 204, not a 404 — the caller has already reached the state it asked "
                    + "for. A RESOLVED or CANCELLED ticket is a 409. Removing a target whose status is past NOT_DONE "
                    + "is permitted and the removed status is reported, so the caller can say what it discarded; the "
                    + "membership goes but the TARGET_REMOVED event stays on the ticket log.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The target was removed; the body carries the ticket as it now stands.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseDataObjectRemovedTargetResult.class))),
                    @ApiResponse(responseCode = "204", description = "The ticket carried no such target, so nothing was removed.")
            })
    public Response removeTicketTarget(
            @Parameter(description = "Identifier of the ticket.") @PathParam("id") Long id,
            @Parameter(description = "Type of the ticket target, for example EXPRESSION_EXPERIMENT or ARRAY_DESIGN.") @PathParam("targetType") TicketTargetType targetType,
            @Parameter(description = "Identifier of the target entity, within its target type.") @PathParam("targetId") Long targetId
    ) {
        Ticket ticket = ticketService.load( id );
        if ( ticket == null ) {
            throw new NotFoundException( "No ticket with id " + id );
        }
        User actor = userManager.getCurrentUser();
        if ( actor == null ) {
            throw new BadRequestException( "No authenticated user resolved." );
        }
        TicketTargetStatus removed;
        try {
            removed = ticketService.removeTarget( ticket, targetType, targetId, actor );
        } catch ( IllegalStateException e ) {
            throw new ClientErrorException( e.getMessage(), Response.Status.CONFLICT, e );
        }
        if ( removed == null ) {
            return Response.noContent().build();
        }
        TicketValueObject vo = withTargetLabels( ticketService.loadValueObject( id, true ) );
        if ( vo == null ) {
            throw new NotFoundException( "Ticket " + id + " disappeared after removing a target." );
        }
        return Response.ok( respond( new RemovedTargetResult( targetType, targetId, removed, vo ) ) ).build();
    }

    @PATCH
    @Path("/{id}/targets/{targetRowId}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Update one target's status on a multi-target ticket",
            description = "Sets status on the specified TicketTarget row. Idempotent on no-op; "
                    + "writes a TARGET_STATUS_CHANGED event + audit row when status actually changes.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The ticket after the target's status changed.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<TicketValueObject> updateTargetStatus(
            @Parameter(description = "Identifier of the ticket.") @PathParam("id") Long id,
            @Parameter(description = "Identifier of the ticket-target row.") @PathParam("targetRowId") Long targetRowId,
            UpdateTargetStatusRequest req
    ) {
        if ( req == null || ( req.getStatus() == null && !req.hasScreeningResult() ) ) {
            throw new BadRequestException( "Request body with `status` and/or `screeningResult` is required." );
        }
        Ticket ticket = ticketService.load( id );
        if ( ticket == null ) {
            throw new NotFoundException( "No ticket with id " + id );
        }
        User actor = userManager.getCurrentUser();
        if ( actor == null ) {
            throw new BadRequestException( "No authenticated user resolved." );
        }
        try {
            if ( req.getStatus() != null ) {
                ticketService.updateTargetStatus( ticket, targetRowId, req.getStatus(), actor );
            }
            if ( req.hasScreeningResult() ) {
                ticketService.updateTargetScreeningResult( ticket, targetRowId, req.getScreeningResult(), req.getScreeningResultReason(), req.hasScreeningResultReason(), actor );
            }
        } catch ( IllegalArgumentException e ) {
            // the update methods throw IAE when the targetRowId isn't on this ticket.
            throw new NotFoundException( e.getMessage() );
        }
        TicketValueObject vo = withTargetLabels( ticketService.loadValueObject( id, true ) );
        if ( vo == null ) {
            throw new NotFoundException( "Ticket " + id + " disappeared after target update." );
        }
        return respond( vo );
    }

    /**
     * Soft-close a ticket: transition to {@link TicketState#CANCELLED} and
     * append a CANCELLED event. The row itself is NOT hard-deleted — the
     * ticket and its event log remain queryable for audit (Decision 4 of
     * the recce). Calling DELETE on an already-terminal ticket is a no-op
     * but still returns 204.
     */
    @DELETE
    @Path("/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Cancel (soft-close) a ticket",
            description = "Transitions the ticket to CANCELLED. Append-only: the row and event log are preserved.",
            responses = {
                    @ApiResponse(responseCode = "204", description = "The ticket was cancelled.")
            })
    public Response deleteTicket(
            @Parameter(description = "Identifier of the ticket.") @PathParam("id") Long id,
            @Parameter(description = "Optional human-readable reason; recorded on the CANCELLED event.")
            @QueryParam("reason") @Nullable String reason
    ) {
        Ticket ticket = ticketService.load( id );
        if ( ticket == null ) {
            throw new NotFoundException( "No ticket with id " + id );
        }
        User actor = userManager.getCurrentUser();
        if ( actor == null ) {
            throw new BadRequestException( "No authenticated user resolved." );
        }
        if ( ticket.getState() != TicketState.CANCELLED ) {
            ticketService.transition( ticket, TicketState.CANCELLED, actor, reason );
        }
        return Response.noContent().build();
    }

    private List<TicketValueObject> loadOpenTargetingVOs( TicketTargetType type, Long targetId ) {
        List<Ticket> tickets = ticketService.findOpenForTarget( type, targetId );
        List<TicketValueObject> out = new ArrayList<>( tickets.size() );
        for ( Ticket t : tickets ) {
            out.add( TicketValueObject.from( t ) );
        }
        return withTargetLabels( out );
    }

    /**
     * Public hook for {@link DatasetsWebService} so the dataset-tickets route
     * can delegate here without duplicating the Ticket→VO mapping logic.
     */
    public List<TicketValueObject> openTicketsForExpressionExperiment( Long eeId ) {
        return loadOpenTargetingVOs( TicketTargetType.EXPRESSION_EXPERIMENT, eeId );
    }

    /**
     * Public hook for {@link PlatformsWebService} so the platform-tickets
     * route can delegate here without duplicating the Ticket→VO mapping
     * logic.
     */
    public List<TicketValueObject> openTicketsForArrayDesign( Long adId ) {
        return loadOpenTargetingVOs( TicketTargetType.ARRAY_DESIGN, adId );
    }

    /**
     * Public hook for {@link DatasetsWebService}'s bulk {@code POST /datasets/tickets}: the same
     * question {@link #openTicketsForExpressionExperiment} answers for one dataset, asked about a
     * page of them in one query.
     * <p>
     * Only datasets that ARE on an open ticket get a key; an absent id is on none. Callers must have
     * filtered the ids for readability first — this reads the ticket table, which carries no ACL of
     * its own.
     */
    public Map<Long, List<TicketSummaryForTargetValueObject>> openTicketSummariesForExpressionExperiments(
            Collection<Long> eeIds ) {
        return ticketService.findOpenSummariesForTargets( TicketTargetType.EXPRESSION_EXPERIMENT, eeIds );
    }

    /**
     * Cursor-mode counterpart to {@link #openTicketsForExpressionExperiment(Long)}
     * (step 1p of {@code CURSOR_PAGINATION_STEP1_PLAN.md}). Returns a
     * {@link CursorPage} of {@link TicketValueObject} so the
     * {@link DatasetsWebService} can forward it directly through
     * {@link ubic.gemma.rest.util.Responders#paginateByCursor}.
     */
    public CursorPage<TicketValueObject> openTicketsForExpressionExperimentByCursor( Long eeId,
            @org.springframework.lang.Nullable ubic.gemma.persistence.util.Cursor cursor, int limit ) {
        CursorPage<Ticket> page = ticketService.findOpenForTargetByCursor(
                TicketTargetType.EXPRESSION_EXPERIMENT, eeId, cursor, limit );
        return withTargetLabels( page.map( TicketValueObject::from ) );
    }

    /**
     * Cursor-mode counterpart to {@link #openTicketsForArrayDesign(Long)}
     * (step 1s of {@code CURSOR_PAGINATION_STEP1_PLAN.md}). Returns a
     * {@link CursorPage} of {@link TicketValueObject} so the
     * {@link PlatformsWebService} can forward it directly through
     * {@link ubic.gemma.rest.util.Responders#paginateByCursor}. Mirrors
     * {@link #openTicketsForExpressionExperimentByCursor(Long, ubic.gemma.persistence.util.Cursor, int)}
     * but bound to {@link TicketTargetType#ARRAY_DESIGN}.
     */
    public CursorPage<TicketValueObject> openTicketsForArrayDesignByCursor( Long adId,
            @org.springframework.lang.Nullable ubic.gemma.persistence.util.Cursor cursor, int limit ) {
        CursorPage<Ticket> page = ticketService.findOpenForTargetByCursor(
                TicketTargetType.ARRAY_DESIGN, adId, cursor, limit );
        return withTargetLabels( page.map( TicketValueObject::from ) );
    }

    /* ====== Request DTOs (kept inner-class for proximity to the endpoints) ====== */

    /**
     * Body for {@link #createTicket(CreateTicketRequest)}. All fields except
     * {@code type}, {@code title}, and {@code targets} are optional.
     */
    public static class CreateTicketRequest {
        private TicketType type;
        private String title;
        private List<TicketTargetRequest> targets;
        @Nullable
        private TicketPriority priority;
        @Nullable
        private Date dueDate;
        @Nullable
        private Long assigneeId;
        /** Curator-facing instructions; optional, defaults to empty body. */
        @Nullable
        private String body;
        /** Advance mode; optional, defaults to {@link TicketMode#MANUAL}. */
        @Nullable
        private TicketMode mode;

        /**
         * Whether experiments may be added to this ticket after it is opened — a curator scratchpad.
         * Boxed on purpose: absent must be distinguishable from an explicit {@code false}, or an
         * unrelated metadata edit would silently close an open scratchpad. Defaults to false.
         */
        @Nullable
        private Boolean acceptsTargets;

        /**
         * What the screen that produced this ticket asked — opaque JSON, stored and served verbatim.
         * Gemma never parses it; the schema belongs to the producing agent.
         */
        @Nullable
        private String payload;

        /** Which schema {@link #payload} follows. Null means the writer declared none. */
        @Nullable
        private Integer payloadSchemaVersion;

        @Nullable
        public Boolean getAcceptsTargets() { return acceptsTargets; }
        public void setAcceptsTargets( @Nullable Boolean acceptsTargets ) { this.acceptsTargets = acceptsTargets; }

        @Nullable
        public String getPayload() { return payload; }
        public void setPayload( @Nullable String payload ) { this.payload = payload; }

        @Nullable
        public Integer getPayloadSchemaVersion() { return payloadSchemaVersion; }
        public void setPayloadSchemaVersion( @Nullable Integer payloadSchemaVersion ) { this.payloadSchemaVersion = payloadSchemaVersion; }


        public TicketType getType() { return type; }
        public void setType( TicketType type ) { this.type = type; }

        public String getTitle() { return title; }
        public void setTitle( String title ) { this.title = title; }

        public List<TicketTargetRequest> getTargets() { return targets; }
        public void setTargets( List<TicketTargetRequest> targets ) { this.targets = targets; }

        @Nullable
        public TicketPriority getPriority() { return priority; }
        public void setPriority( @Nullable TicketPriority priority ) { this.priority = priority; }

        @Nullable
        public Date getDueDate() { return dueDate; }
        public void setDueDate( @Nullable Date dueDate ) { this.dueDate = dueDate; }

        @Nullable
        public Long getAssigneeId() { return assigneeId; }
        public void setAssigneeId( @Nullable Long assigneeId ) { this.assigneeId = assigneeId; }

        @Nullable
        public String getBody() { return body; }
        public void setBody( @Nullable String body ) { this.body = body; }

        @Nullable
        public TicketMode getMode() { return mode; }
        public void setMode( @Nullable TicketMode mode ) { this.mode = mode; }
    }

    /**
     * Body for {@link #createTicketFromAccession(CreateTicketFromAccessionRequest)}.
     * Only {@code accession} is required.
     */
    /**
     * The 201 body of {@link #createTicketFromAccession(CreateTicketFromAccessionRequest)}.
     * <p>
     * A named subclass rather than {@code ResponseDataObject.class}, because the erased form publishes
     * a {@code data} of no particular type — the defect 36 operations were corrected for on
     * 2026-09-04. The route returns a raw {@link Response} to set 201, so {@code useReturnTypeSchema}
     * has no typed return to read and the envelope has to be named here.
     */
    public static class ResponseDataObjectTicketValueObject extends ResponseDataObject<TicketValueObject> {
        public ResponseDataObjectTicketValueObject( TicketValueObject payload ) {
            super( payload );
        }
    }

    public static class CreateTicketFromAccessionRequest {
        /** A GEO accession (`GSE12345`) or a Gemma short name; both are tried. */
        private String accession;
        /** Optional; defaults to "&lt;accession&gt; — ad-hoc review". */
        @Nullable
        private String title;
        @Nullable
        private String body;
        /** Optional; defaults to {@link TicketType#CURATION}. */
        @Nullable
        private TicketType type;
        @Nullable
        private TicketPriority priority;
        @Nullable
        private TicketMode mode;
        @Nullable
        private Long assigneeId;

        public String getAccession() { return accession; }
        public void setAccession( String accession ) { this.accession = accession; }

        @Nullable
        public String getTitle() { return title; }
        public void setTitle( @Nullable String title ) { this.title = title; }

        @Nullable
        public String getBody() { return body; }
        public void setBody( @Nullable String body ) { this.body = body; }

        @Nullable
        public TicketType getType() { return type; }
        public void setType( @Nullable TicketType type ) { this.type = type; }

        @Nullable
        public TicketPriority getPriority() { return priority; }
        public void setPriority( @Nullable TicketPriority priority ) { this.priority = priority; }

        @Nullable
        public TicketMode getMode() { return mode; }
        public void setMode( @Nullable TicketMode mode ) { this.mode = mode; }

        @Nullable
        public Long getAssigneeId() { return assigneeId; }
        public void setAssigneeId( @Nullable Long assigneeId ) { this.assigneeId = assigneeId; }
    }

    public static class TicketTargetRequest {
        private TicketTargetType targetType;
        private Long targetId;
        /** Initial status for the target; optional, defaults to {@link TicketTargetStatus#NOT_DONE}. */
        @Nullable
        private TicketTargetStatus status;

        /**
         * This target's own task — opaque JSON text, stored and served verbatim, never parsed here.
         * Written with the target, so one call opens a thousand targets each carrying its own finding
         * rather than a thousand follow-up calls (frinkbro, 2026-09-11).
         */
        @Nullable
        private String payload;

        /** Which schema {@link #payload} follows. Null means the writer declared none. */
        @Nullable
        private Integer payloadSchemaVersion;

        public TicketTargetType getTargetType() { return targetType; }
        public void setTargetType( TicketTargetType targetType ) { this.targetType = targetType; }

        public Long getTargetId() { return targetId; }
        public void setTargetId( Long targetId ) { this.targetId = targetId; }

        @Nullable
        public TicketTargetStatus getStatus() { return status; }
        public void setStatus( @Nullable TicketTargetStatus status ) { this.status = status; }

        @Nullable
        public String getPayload() { return payload; }
        public void setPayload( @Nullable String payload ) { this.payload = payload; }

        @Nullable
        public Integer getPayloadSchemaVersion() { return payloadSchemaVersion; }
        public void setPayloadSchemaVersion( @Nullable Integer payloadSchemaVersion ) { this.payloadSchemaVersion = payloadSchemaVersion; }
    }

    /** Body of {@code POST /tickets/{id}/targets}. */
    public static class AddTargetRequest {
        /**
         * An array even though the UI sends one today: a bulk "add these twelve to a ticket" from the
         * dashboard is the obvious next caller and should not need a second route or twelve round
         * trips (uib, 2026-08-31).
         */
        @Nullable
        private List<TargetRef> targets;

        @Nullable
        public List<TargetRef> getTargets() { return targets; }
        public void setTargets( @Nullable List<TargetRef> targets ) { this.targets = targets; }

        public static class TargetRef {
            /** Defaults to {@link TicketTargetType#EXPRESSION_EXPERIMENT}, the case this route exists for. */
            @Nullable
            private TicketTargetType targetType;
            @Nullable
            private Long targetId;

            /** This target's own task; same field and same opacity as on {@link TicketTargetRequest}. */
            @Nullable
            private String payload;

            /** Which schema {@link #payload} follows. Null means the writer declared none. */
            @Nullable
            private Integer payloadSchemaVersion;

            @Nullable
            public TicketTargetType getTargetType() { return targetType; }
            public void setTargetType( @Nullable TicketTargetType targetType ) { this.targetType = targetType; }

            @Nullable
            public Long getTargetId() { return targetId; }
            public void setTargetId( @Nullable Long targetId ) { this.targetId = targetId; }

            @Nullable
            public String getPayload() { return payload; }
            public void setPayload( @Nullable String payload ) { this.payload = payload; }

            @Nullable
            public Integer getPayloadSchemaVersion() { return payloadSchemaVersion; }
            public void setPayloadSchemaVersion( @Nullable Integer payloadSchemaVersion ) { this.payloadSchemaVersion = payloadSchemaVersion; }
        }
    }

    /**
     * Result of adding targets: which ids landed and which were already there.
     * <p>
     * The per-input split is what lets a caller report honestly on a bulk add, where one status code
     * cannot say that eleven were added and one was already present.
     */
    public static class AddTargetsResult {
        private final List<Long> added;
        private final List<Long> alreadyPresent;
        private final TicketValueObject ticket;

        public AddTargetsResult( List<Long> added, List<Long> alreadyPresent, TicketValueObject ticket ) {
            this.added = added;
            this.alreadyPresent = alreadyPresent;
            this.ticket = ticket;
        }

        public List<Long> getAdded() { return added; }
        public List<Long> getAlreadyPresent() { return alreadyPresent; }
        public TicketValueObject getTicket() { return ticket; }
    }

    /** Result of removing a target: what went, and what state it was in. */
    public static class RemovedTargetResult {
        @Schema(description = "Type of the target that was removed.")
        private final TicketTargetType targetType;
        @Schema(description = "Identifier of the target that was removed, within its type.")
        private final Long targetId;
        @Schema(description = "The status the target held when it was removed.")
        private final TicketTargetStatus status;
        private final TicketValueObject ticket;

        public RemovedTargetResult( TicketTargetType targetType, Long targetId, TicketTargetStatus status,
                TicketValueObject ticket ) {
            this.targetType = targetType;
            this.targetId = targetId;
            this.status = status;
            this.ticket = ticket;
        }

        public TicketTargetType getTargetType() { return targetType; }
        public Long getTargetId() { return targetId; }
        public TicketTargetStatus getStatus() { return status; }
        public TicketValueObject getTicket() { return ticket; }
    }


    /**
     * Body for {@link #updateTicket(Long, UpdateTicketRequest)}. Distinguishes
     * "field absent" (no change) from "field present and null" (clear) for
     * {@code assigneeId} and {@code dueDate} via setter-tracking flags.
     */
    public static class UpdateTicketRequest {
        @Nullable
        private TicketState state;
        @Nullable
        private String reason;
        @Nullable
        private String comment;
        @Nullable
        private TicketPriority priority;

        @Nullable
        private Long assigneeId;
        private boolean assigneeIdSet = false;

        @Nullable
        private Date dueDate;
        private boolean dueDateSet = false;

        @Nullable
        private String title;
        @Nullable
        private String body;
        private boolean bodySet = false;
        @Nullable
        private TicketMode mode;

        /**
         * Whether experiments may be added to this ticket after it is opened — a curator scratchpad.
         * Boxed on purpose: absent must be distinguishable from an explicit {@code false}, or an
         * unrelated metadata edit would silently close an open scratchpad. Defaults to false.
         */
        @Nullable
        private Boolean acceptsTargets;

        @Nullable
        public Boolean getAcceptsTargets() { return acceptsTargets; }
        public void setAcceptsTargets( @Nullable Boolean acceptsTargets ) { this.acceptsTargets = acceptsTargets; }


        @Nullable
        public TicketState getState() { return state; }
        public void setState( @Nullable TicketState state ) { this.state = state; }

        @Nullable
        public String getReason() { return reason; }
        public void setReason( @Nullable String reason ) { this.reason = reason; }

        @Nullable
        public String getComment() { return comment; }
        public void setComment( @Nullable String comment ) { this.comment = comment; }

        @Nullable
        public TicketPriority getPriority() { return priority; }
        public void setPriority( @Nullable TicketPriority priority ) { this.priority = priority; }

        @Nullable
        public Long getAssigneeId() { return assigneeId; }
        public void setAssigneeId( @Nullable Long assigneeId ) {
            this.assigneeId = assigneeId;
            this.assigneeIdSet = true;
        }
        public boolean isAssigneeIdSet() { return assigneeIdSet; }

        @Nullable
        public Date getDueDate() { return dueDate; }
        public void setDueDate( @Nullable Date dueDate ) {
            this.dueDate = dueDate;
            this.dueDateSet = true;
        }
        public boolean isDueDateSet() { return dueDateSet; }

        @Nullable
        public String getTitle() { return title; }
        public void setTitle( @Nullable String title ) { this.title = title; }

        @Nullable
        public String getBody() { return body; }
        public void setBody( @Nullable String body ) {
            this.body = body;
            this.bodySet = true;
        }
        public boolean isBodySet() { return bodySet; }

        @Nullable
        public TicketMode getMode() { return mode; }
        public void setMode( @Nullable TicketMode mode ) { this.mode = mode; }
    }

    /**
     * Body for {@link #updateTargetStatus(Long, Long, UpdateTargetStatusRequest)}.
     * Single field, but kept as a DTO so the JSON shape can grow later
     * (e.g. a per-target note) without a v2 endpoint.
     */
    public static class UpdateTargetStatusRequest {
        @Schema(description = "Desired status for this target. Omit to leave unchanged.", example = "DONE")
        private TicketTargetStatus status;

        @Schema(description = "Screening decision for this target (INCLUDE / REJECT / UNDECIDED). "
                + "Omit to leave unchanged; send null to clear.", example = "INCLUDE")
        private ubic.gemma.model.common.auditAndSecurity.curation.ScreeningResult screeningResult;
        private boolean screeningResultSet = false;

        public TicketTargetStatus getStatus() { return status; }
        public void setStatus( TicketTargetStatus status ) { this.status = status; }

        public ubic.gemma.model.common.auditAndSecurity.curation.ScreeningResult getScreeningResult() { return screeningResult; }

        public void setScreeningResult( ubic.gemma.model.common.auditAndSecurity.curation.ScreeningResult screeningResult ) {
            this.screeningResult = screeningResult;
            this.screeningResultSet = true;
        }

        /** True once the JSON carried a {@code screeningResult} key, even if its value was null. */
        public boolean hasScreeningResult() { return screeningResultSet; }

        @Schema(description = "Free-text reason for the screening decision. Omit the key to leave the "
                + "existing reason unchanged (including when re-sending the same screeningResult); send "
                + "an explicit null to clear it. Only applied on a patch that also carries screeningResult.",
                example = "Superseded by GSE99999")
        private String screeningResultReason;
        private boolean screeningResultReasonSet = false;

        public String getScreeningResultReason() { return screeningResultReason; }

        public void setScreeningResultReason( String screeningResultReason ) {
            this.screeningResultReason = screeningResultReason;
            this.screeningResultReasonSet = true;
        }

        /** True once the JSON carried a {@code screeningResultReason} key, even if its value was null. */
        public boolean hasScreeningResultReason() { return screeningResultReasonSet; }
    }

    /**
     * Response shape for {@link #removeTicketTarget}.
     * <p>
     * Doc-only: the method returns {@code Response} so it can set the status, which leaves
     * swagger-core nothing to introspect, and naming the raw {@code ResponseDataObject} would erase
     * the payload type. Naming a bound subclass is the only way an annotation can carry it.
     */
    public static class ResponseDataObjectRemovedTargetResult extends ResponseDataObject<RemovedTargetResult> {

        public ResponseDataObjectRemovedTargetResult( RemovedTargetResult payload ) {
            super( payload );
        }
    }

}
