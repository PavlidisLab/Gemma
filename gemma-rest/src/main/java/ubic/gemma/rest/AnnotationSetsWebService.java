/*
 * The Gemma project
 *
 * Copyright (c) 2026 University of British Columbia
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package ubic.gemma.rest;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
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
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.UriInfo;
import jakarta.ws.rs.ClientErrorException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import ubic.gemma.rest.annotations.AllowsUnknownQueryParameters;
import ubic.gemma.core.security.authentication.UserManager;
import ubic.gemma.model.common.auditAndSecurity.User;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSet;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSetRole;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSetSource;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSetDisposition;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSetSummaryValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSetTriage;
import ubic.gemma.model.common.auditAndSecurity.curation.FindingDisposition;
import ubic.gemma.model.common.auditAndSecurity.curation.TriageJudgeKind;
import ubic.gemma.model.common.auditAndSecurity.curation.TriageVerdict;
import ubic.gemma.model.expression.experiment.AgentCurationKind;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.AnnotationSetDispositionService;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.AnnotationSetService;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.AnnotationSetTriageService;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.CurationLockService;
import ubic.gemma.persistence.util.Slice;
import ubic.gemma.persistence.util.Sort;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.AnnotationSetDao;
import ubic.gemma.rest.util.PaginatedResponseDataObject;
import ubic.gemma.rest.util.ResponseDataObject;
import ubic.gemma.rest.util.ResponseErrorObject;
import ubic.gemma.rest.util.Responders;
import ubic.gemma.core.security.util.SecurityUtil;
import ubic.gemma.rest.util.args.DatasetArg;
import ubic.gemma.rest.util.args.DatasetArgService;
import ubic.gemma.rest.util.args.LimitArg;
import ubic.gemma.rest.util.args.OffsetArg;

/**
 * REST surface for the unified {@link AnnotationSet} entity.
 *
 * <p>Two URL families:</p>
 * <ul>
 *   <li><b>Per-dataset</b> &mdash;
 *       {@code POST /datasets/{id}/annotation-sets},
 *       {@code GET /datasets/{id}/annotation-sets},
 *       {@code GET /datasets/{id}/annotation-sets/draft},
 *       {@code PUT /datasets/{id}/annotation-sets/draft}.
 *       JAX-RS annotations are declared on {@link DatasetsWebService}
 *       because Jersey resolves {@code /datasets/*} against the
 *       class-level {@code @Path("/datasets")} and never falls through
 *       to this resource's class-level {@code @Path("/")}. The handler
 *       bodies live here; the DatasetsWebService methods delegate.</li>
 *   <li><b>Cross-dataset</b> &mdash;
 *       {@code GET /annotation-sets},
 *       {@code GET /annotation-sets/{id}},
 *       {@code POST /annotation-sets/{id}/finalize},
 *       {@code POST /annotation-sets/{id}/reopen},
 *       {@code DELETE /annotation-sets/{id}}.
 *       Declared here directly.</li>
 * </ul>
 *
 * <p>Idempotency on create is {@code (investigation, role, runId)}. The
 * service-level {@code attach} carries the audit-conditional aspect so
 * an event row is emitted only on actual insert, not on retry.</p>
 */
@Service
@Path("/")
@Slf4j
@Tag(name = "Annotation Sets", description = "Agent- and curator-proposed annotation sets, with triage and per-finding dispositions")
public class AnnotationSetsWebService {

    @Autowired
    private DatasetArgService datasetArgService;

    @Autowired
    private AnnotationSetService annotationSetService;

    @Autowired
    private UserManager userManager;

    @Autowired
    private AnnotationSetTriageService annotationSetTriageService;

    @Autowired
    private AnnotationSetDispositionService annotationSetDispositionService;

    @Autowired
    private CurationLockService curationLockService;

    /**
     * Screening queue: redirect to the existing
     * {@code /datasets?filter=curationDetails.needsAttention=true} query.
     * Implemented as a 302 so any query parameters the caller supplies
     * (limit, offset, sort, etc.) pass through verbatim.
     */
    @GET
    @Path("/candidates")
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Screening queue (alias of /datasets?filter=curationDetails.needsAttention=true)",
            description = "Redirects to /datasets with `curationDetails.needsAttention = true` applied.",
            responses = { @ApiResponse(responseCode = "302",
                    description = "Redirection to /datasets with the needs-attention filter applied.") })
    @AllowsUnknownQueryParameters
    public Response getCandidates( @Context UriInfo uriInfo ) {
        UriBuilder builder = uriInfo.getBaseUriBuilder()
                .scheme( null ).host( null ).port( -1 )
                .path( "/datasets" )
                .queryParam( "filter", "curationDetails.needsAttention = true" );
        uriInfo.getQueryParameters().forEach( ( k, vs ) -> {
            if ( !"filter".equals( k ) ) {
                vs.forEach( v -> builder.queryParam( k, v ) );
            }
        } );
        return Response.status( Response.Status.FOUND ).location( builder.build() ).build();
    }

    /* ============== per-dataset (delegated from DatasetsWebService) ============== */

    /**
     * Create or upsert an annotation set on a dataset. The body's
     * {@code role} determines the lifecycle shape:
     * {@code PROPOSAL} requires a {@code runId}; {@code DRAFT} derives
     * one from the current user (use the dedicated draft PUT instead for
     * upsert semantics); {@code SNAPSHOT} generates a UUID when
     * {@code runId} is omitted.
     */
    public Response submitAnnotationSet( DatasetArg<?> datasetArg,
            @Nullable AnnotationSetRequest body ) {
        if ( body == null ) {
            throw new BadRequestException( "Request body is required." );
        }
        AnnotationSetRole role = parseRoleOrThrow( body.role,
                "Request body must include `role` (proposal|draft|snapshot|commit)." );
        AnnotationSetSource source = parseSourceOrThrow( body.source, defaultSourceForRole( role ) );
        AgentCurationKind kind = parseKindOrThrow( body.kind, role == AnnotationSetRole.PROPOSAL
                ? AgentCurationKind.PROPOSAL : null );
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        AnnotationSet parent = body.parentId != null
                ? requireLoad( body.parentId, "parentId" )
                : null;
        AnnotationSetService.AttachedAnnotationSet attached = annotationSetService.attach(
                ee, role, source, kind,
                body.runId, body.createdBy,
                new AnnotationSetService.RunProvenance( body.agentVersion, body.model, body.runSha,
                        body.agentName, body.ranAt ),
                body.payloadJson, parent );
        Response.Status status = attached.isCreated()
                ? Response.Status.CREATED : Response.Status.OK;
        return Response.status( status )
                .entity( toResponse( attached.getAnnotationSet() ) )
                .build();
    }

    /**
     * List annotation sets attached to a dataset, newest first. Filter
     * by {@code role}, {@code source}, {@code createdBy}; choose
     * response shape with {@code shape=full|meta} (default {@code full}).
     */
    public Response listAnnotationSets( DatasetArg<?> datasetArg,
            @Nullable String role, @Nullable String source, @Nullable String createdBy,
            @Nullable String shape, @Nullable String kind ) {
        AgentCurationKind kindFilter = parseKindFilter( kind );
        AnnotationSetRole roleFilter = parseRoleFilter( role );
        AnnotationSetSource sourceFilter = parseSourceFilter( source );
        boolean metaShape = parseShapeIsMeta( shape );
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( metaShape ) {
            List<AnnotationSetSummaryValueObject> summaries =
                    annotationSetService.findSummariesByInvestigation( ee, roleFilter );
            List<AnnotationSetSummaryResponse> rows = new ArrayList<>( summaries.size() );
            for ( AnnotationSetSummaryValueObject s : summaries ) {
                if ( sourceFilter != null && s.getSource() != sourceFilter ) continue;
                if ( createdBy != null && !createdBy.equals( s.getCreatedBy() ) ) continue;
                if ( !isListed( s.getKind(), kindFilter ) ) continue;
                rows.add( toSummaryResponse( s ) );
            }
            return Response.ok( rows ).build();
        }
        List<AnnotationSet> sets = annotationSetService.findByInvestigation( ee, roleFilter );
        List<AnnotationSet> kept = new ArrayList<>( sets.size() );
        for ( AnnotationSet a : sets ) {
            if ( sourceFilter != null && a.getSource() != sourceFilter ) continue;
            if ( createdBy != null && !createdBy.equals( a.getCreatedBy() ) ) continue;
            if ( !isListed( a.getKind(), kindFilter ) ) continue;
            kept.add( a );
        }
        // One query for the whole page rather than one per set: a dataset routinely carries
        // several sets, and folding dispositions in one at a time makes this list an N+1.
        Set<Long> keptIds = new LinkedHashSet<>();
        for ( AnnotationSet a : kept ) {
            keptIds.add( a.getId() );
        }
        Map<Long, List<AnnotationSetDisposition>> standing =
                annotationSetDispositionService.standingForIds( keptIds );
        List<AnnotationSetResponse> rows = new ArrayList<>( kept.size() );
        for ( AnnotationSet a : kept ) {
            // A set with no rulings gets an empty list rather than null: on this route
            // dispositions WERE loaded, and "loaded, none found" is a different fact from
            // "not loaded" for a client deciding whether to make a second call.
            rows.add( toResponse( a,
                    standing.getOrDefault( a.getId(), Collections.emptyList() ) ) );
        }
        return Response.ok( rows ).build();
    }

    /**
     * Fetch a curator's {@code DRAFT} for the given dataset. 404 if no draft
     * exists. Convenience over the role-filtered list because the curation
     * client hits this on every dataset open.
     *
     * @param onBehalfOf whose draft to read; see
     *                   {@link #resolveCurator(String)}. Reading is delegated
     *                   for the same reason writing is — an agent fetching
     *                   "the draft" without saying whose would get its own.
     */
    public Response getDraftForDataset( DatasetArg<?> datasetArg, @Nullable String onBehalfOf ) {
        String curator = resolveCurator( onBehalfOf );
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        AnnotationSet draft = findDraftFor( ee, curator );
        if ( draft == null ) {
            throw new NotFoundException( "No draft for dataset " + ee.getId()
                    + " belonging to " + curator + "." );
        }
        return Response.ok( toResponse( draft ) ).build();
    }

    /**
     * Upsert a curator's {@code DRAFT} for the given dataset.
     * One DRAFT per (dataset, curator); body's {@code payloadJson} +
     * optional {@code parkedElements} + optional {@code parentId}
     * (the PROPOSAL the draft was seeded from). Returns 201 on create,
     * 200 on update.
     *
     * @param onBehalfOf which curator this draft belongs to; see
     *                   {@link #resolveCurator(String)}
     */
    public Response upsertDraftForDataset( DatasetArg<?> datasetArg,
            @Nullable String onBehalfOf, @Nullable UpsertDraftRequest body ) {
        if ( body == null || body.payloadJson == null ) {
            throw new BadRequestException( "Request body must include `payloadJson`." );
        }
        String curator = resolveCurator( onBehalfOf );
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        AnnotationSet parent = body.parentId != null
                ? requireLoad( body.parentId, "parentId" )
                : null;
        boolean preExisted = annotationSetService.findByInvestigationAndRoleAndRunId(
                ee, AnnotationSetRole.DRAFT, draftRunId( curator ) ) != null;
        AnnotationSet draft = annotationSetService.upsertDraft( ee, curator,
                body.payloadJson, body.parkedElements, parent );
        // Editing holds the lease. Without this a curator working steadily for longer than the TTL loses the
        // lock while still typing, which is the opposite of what the lock is for -- and they would find out
        // only when someone else took it. Best-effort by construction: refresh() returns empty rather than
        // acquiring when this curator does not hold the lock, so a save never takes a lock nobody asked for
        // and never fails because the dataset happens to be unlocked.
        curationLockService.refresh( ee, curator, CurationLockService.DEFAULT_TTL_MINUTES );
        Response.Status status = preExisted ? Response.Status.OK : Response.Status.CREATED;
        return Response.status( status ).entity( toResponse( draft ) ).build();
    }

    /**
     * Whose draft this is.
     *
     * <p>🛑 Not the authenticated principal. Curation reaches Gemma through
     * the curation agent rather than from a curator's browser, so the
     * principal on these calls is normally the agent acting for someone else.
     * The curator's own name is part of a {@code DRAFT}'s run id
     * ({@code "draft-{curator}"}), and that run id is inside
     * {@code UNIQUE(investigation, ROLE, RUN_ID)} — so attributing a draft to
     * the caller does not merely mis-label it. Every curator's draft on a
     * dataset would key to {@code draft-agent}, one row, and the second
     * autosave would overwrite the first with no error.
     *
     * <p>Delegation is refused rather than ignored for a caller who is neither
     * agent nor admin: silently substituting their own name would store a
     * different fact from the one they asked for.
     */
    private String resolveCurator( @Nullable String onBehalfOf ) {
        if ( onBehalfOf == null || onBehalfOf.isBlank() ) {
            return requireCurrentUser().getUserName();
        }
        return SecurityUtil.resolveActingIdentity( onBehalfOf );
    }

    /* ============== cross-dataset routes ============== */

    /**
     * Cross-experiment list of annotation sets, paginated. Thin
     * metadata projection (no {@code payloadJson}).
     */
    @GET
    @Path("/annotation-sets")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Cross-experiment list of annotation sets (thin projection)",
            description = "Always the thin projection — there is no `shape` parameter here and no way to "
                    + "ask for `payloadJson`. Rows carry `payloadSize`, plus `factorCount` / `tagCount` so a "
                    + "list card can show what a proposal contains without fetching it, and "
                    + "`datasetShortName` so a row can name its experiment. Fetch one whole set with "
                    + "`GET /annotation-sets/{id}`.\n\n"
                    + "🛑 `role` AND `kind` ARE INDEPENDENT AXES, and `role=proposal` does not mean \"a "
                    + "proposal\". Audit runs also file their output with `role=proposal`, and on the corpus "
                    + "as it stands 6 of the 8 such rows are `kind=audit` (cab, 2026-09-04). A queue that "
                    + "filters `role` alone therefore lists another programme's findings as proposals — pass "
                    + "`kind=proposal` as well.\n\n"
                    + "`?sort=` takes `createdAt` (default), `ranAt` or `id`, prefixed `-` for descending "
                    + "(the default) or `+` for ascending. 🛑 `ranAt` is when the agent RUN happened and "
                    + "`createdAt` is when the row was stored; a queue wants the former, and sets no run "
                    + "produced have no `ranAt` and sort last under `-ranAt`.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The matching annotation sets as thin summary rows, paginated. The full payload is at `GET /annotation-sets/{id}`.", useReturnTypeSchema = true, content = @Content())
            })
    public PaginatedResponseDataObject<AnnotationSetSummaryResponse> listAnnotationSetsAcross(
            @Parameter(description = "Filter by role: `proposal`, `draft`, `snapshot`, `commit`, or `all` (default).")
            @QueryParam("role") @Nullable String role,
            @Parameter(description = "Filter by source: `agent`, `curator`, `gemma_intake`, `external_import`, or `all` (default).")
            @QueryParam("source") @Nullable String source,
            @Parameter(description = "Filter by createdBy (username or agent run identifier).")
            @QueryParam("createdBy") @Nullable String createdBy,
            @Parameter(description = "Filter by kind: `proposal`, `audit`, `evaluation`, `qc`, or `all` (default). `all` leaves out "
                    + "`qc`, which is listed only when asked for by name. 🛑 NOT the same axis as `role` — see the "
                    + "endpoint description.")
            @QueryParam("kind") @Nullable String kind,
            @Parameter(description = "Filter by review status, e.g. `pending`, `needs_changes`, `accepted`, "
                    + "`rejected`. Matched literally; any value the field can hold can be filtered on.")
            @QueryParam("status") @Nullable String status,
            @Parameter(description = "Restrict to a comma-separated list of dataset (investigation) ids.")
            @QueryParam("datasetIds") @Nullable String datasetIds,
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") @DefaultValue("0") OffsetArg offsetArg,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limitArg,
            @Parameter(description = "Order by `createdAt` (default), `ranAt` or `id`; `-` descending "
                    + "(default), `+` ascending.",
                    schema = @Schema(defaultValue = "-createdAt"))
            @QueryParam("sort") @DefaultValue("-createdAt") String sort
    ) {
        AnnotationSetRole roleFilter = parseRoleFilter( role );
        AnnotationSetSource sourceFilter = parseSourceFilter( source );
        List<Long> invIds = parseDatasetIdsOrThrow( datasetIds );
        int offset = offsetArg.getValue();
        int limit = limitArg.getValue();
        boolean descending = !sort.startsWith( "+" );
        AnnotationSetDao.SummarySort sortField = parseSummarySortOrThrow( sort );
        AgentCurationKind kindFilter = parseKindFilter( kind );
        String statusFilter = status == null || status.isBlank() || "all".equalsIgnoreCase( status )
                ? null : status.trim();
        List<AnnotationSetSummaryValueObject> vos = annotationSetService.listSummaries(
                roleFilter, sourceFilter, createdBy, kindFilter, statusFilter,
                invIds, offset, limit, sortField, descending );
        long total = annotationSetService.countSummaries( roleFilter, sourceFilter, createdBy,
                kindFilter, statusFilter, invIds );
        List<AnnotationSetSummaryResponse> rows = new ArrayList<>( vos.size() );
        for ( AnnotationSetSummaryValueObject vo : vos ) {
            rows.add( toSummaryResponse( vo ) );
        }
        Slice<AnnotationSetSummaryResponse> slice = new Slice<>( rows,
                Sort.by( null, sortFieldPropertyName( sortField ),
                        descending ? Sort.Direction.DESC : Sort.Direction.ASC, Sort.NullMode.DEFAULT ),
                offset, limit, total );
        return Responders.paginate( slice, new String[]{ "role" } );
    }

    /**
     * Parse the {@code ?sort=} argument, which is a field name optionally prefixed {@code +} / {@code -}.
     * <p>
     * Named fields only: the DAO orders by an enum, so an unrecognized name has to fail here rather
     * than fall through to a default, or a caller paging a queue by `ranAt` would silently be served
     * `createdAt` order and could not tell.
     */
    /**
     * Parse {@code ?kind=}. {@code null} / blank / {@code all} mean no filter; anything else must name
     * a kind, because silently ignoring an unrecognized value would serve an unfiltered list to a
     * caller that believes it filtered — the exact failure this parameter exists to fix.
     */
    /** With no kind asked for, every kind but {@link AgentCurationKind#QC}, which is not up for review. */
    private static boolean isListed( @Nullable AgentCurationKind kind, @Nullable AgentCurationKind kindFilter ) {
        return kindFilter == null ? kind != AgentCurationKind.QC : kind == kindFilter;
    }

    @Nullable
    private AgentCurationKind parseKindFilter( @Nullable String kind ) {
        if ( kind == null || kind.isBlank() || "all".equalsIgnoreCase( kind ) ) {
            return null;
        }
        try {
            return AgentCurationKind.fromDbValue( kind );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( e.getMessage() );
        }
    }

    private AnnotationSetDao.SummarySort parseSummarySortOrThrow( String sort ) {
        String field = sort.startsWith( "+" ) || sort.startsWith( "-" ) ? sort.substring( 1 ) : sort;
        switch ( field ) {
            case "createdAt":
                return AnnotationSetDao.SummarySort.CREATED_AT;
            case "ranAt":
                return AnnotationSetDao.SummarySort.RAN_AT;
            case "id":
                return AnnotationSetDao.SummarySort.ID;
            default:
                throw new BadRequestException( "Unknown sort field '" + field
                        + "'. This endpoint sorts by: createdAt, ranAt, id." );
        }
    }

    private static String sortFieldPropertyName( AnnotationSetDao.SummarySort sort ) {
        switch ( sort ) {
            case RAN_AT:
                return "ranAt";
            case ID:
                return "id";
            default:
                return "createdAt";
        }
    }

    /**
     * Single annotation set (full payload).
     */
    @GET
    @Path("/annotation-sets/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Fetch a single annotation set (full payload)",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The annotation set, full payload.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<AnnotationSetResponse> getAnnotationSet(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id
    ) {
        AnnotationSet a = requireLoad( id, "id" );
        return Responders.respond( toResponse( a, annotationSetDispositionService.standingFor( a ) ) );
    }

    /**
     * Mark an annotation set finalized. For DRAFT this means "done
     * editing"; for SNAPSHOT this is the curator's bless to mark the
     * row as the polished canonical view. Idempotent: second call
     * returns 200 with no state change.
     */
    @POST
    @Path("/annotation-sets/{id}/finalize")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Mark an annotation set finalized (done editing / polished)",
            description = "`?onBehalfOf=` records the finalizing curator when the call is relayed "
                    + "by an agent, so `finalizedBy` names the person who decided rather than the "
                    + "software that transmitted it. Honoured only for `GROUP_AGENT` / "
                    + "`GROUP_ADMIN`.\n\n"
                    + "The body is optional and carries one field, `note` — the curator's closing "
                    + "sentence, echoed back as `finalizedNotes`. Trimmed, and cut to 2048 "
                    + "characters rather than refused.\n\n"
                    + "🛑 The note is the one part of this that is not idempotent. A second call on "
                    + "an already-finalized set leaves `finalizedAt` / `finalizedBy` alone — "
                    + "re-stamping them would rewrite when the decision was made — but a non-blank "
                    + "`note` IS recorded, because answering 200 to a dropped sentence is "
                    + "indistinguishable from storing it. Reopening clears the note: it explains "
                    + "one closure and carrying it forward would attach those words to the next.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The set is finalized.",
                            content = @Content(schema = @Schema(implementation = AnnotationSetResponse.class))),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response finalizeAnnotationSet(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id,
            @Parameter(description = "Who is finalizing. Agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Nullable FinalizeRequest body
    ) {
        String by = resolveCurator( onBehalfOf );
        AnnotationSet updated = annotationSetService.finalizeSet( id, by,
                body != null ? body.note : null );
        if ( updated == null ) {
            throw new NotFoundException( "No annotation set with id " + id );
        }
        return Response.ok( toResponse( updated ) ).build();
    }

    /** Body for {@link #finalizeAnnotationSet}; optional, and one field. */
    public static class FinalizeRequest {
        /**
         * The curator's closing note on this finalization. Optional — closing
         * without one is the ordinary case.
         */
        @JsonProperty("note")
        @Nullable
        public String note;
    }

    /* ============== review status ============== */

    /**
     * Set where a proposal stands with its reviewer.
     */
    @PATCH
    @Path("/annotation-sets/{id}/status")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Set a proposal's review status",
            description = "The values in use are `pending`, `needs_changes`, `accepted` and `rejected` — the "
                    + "curation store's own four, adopted rather than re-spelled.\n\n"
                    + "🛑 THOSE ARE THE VALUES IN USE, NOT THE VALUES PERMITTED. The field is a free string on "
                    + "purpose (Paul, 2026-09-04: \"don't lock us into any kind of enums. if we settle down on "
                    + "this we might formalize it\"), so a value outside that list is STORED AND RETURNED rather "
                    + "than rejected. The gate here is structural only — a status must be non-blank and must fit "
                    + "the column — and never a vocabulary check. A client must not switch exhaustively on the "
                    + "value it reads back.\n\n"
                    + "Stored lowercase, which is the spelling every curation vocabulary uses on the wire, so a "
                    + "caller never has to case-fold to compare.\n\n"
                    + "🛑 Not `/triage`, which records one judge's `fine|wont_fix|might_fix|must_fix` on how much "
                    + "a set matters, and not the per-finding `/dispositions`. This answers what happened to the "
                    + "proposal as a whole.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The status was recorded.",
                            content = @Content(schema = @Schema(implementation = AnnotationSetResponse.class))),
                    @ApiResponse(responseCode = "400", description = "`status` is missing, blank, or too long.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response setAnnotationSetStatus( @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id, @Nullable StatusRequest body ) {
        if ( body == null || body.status == null || body.status.isBlank() ) {
            throw new BadRequestException( "Request body must include a non-blank `status`."
                    + " The values in use are pending, needs_changes, accepted and rejected, but any"
                    + " non-blank value is accepted -- this field is deliberately not a closed set." );
        }
        String normalized = body.status.trim().toLowerCase();
        // The column is VARCHAR(32). Truncating would silently store a different status than the one
        // sent, which on an open vocabulary nothing downstream could detect.
        if ( normalized.length() > MAX_STATUS_LENGTH ) {
            throw new BadRequestException( "`status` is longer than " + MAX_STATUS_LENGTH
                    + " characters." );
        }
        AnnotationSet set = requireLoad( id, "id" );
        return Response.ok( toResponse( annotationSetService.updateStatus( set, normalized ) ) ).build();
    }

    /** Matches the {@code STATUS VARCHAR(32)} column. */
    private static final int MAX_STATUS_LENGTH = 32;

    /** Body for {@link #setAnnotationSetStatus}. */
    public static class StatusRequest {
        /**
         * Where the proposal stands. Free text by design; see the endpoint description.
         */
        @JsonProperty("status")
        @Nullable
        public String status;
    }

    /* ============== triage ============== */

    /**
     * Record or replace the caller's triage ruling on an annotation set.
     *
     * <p>Idempotent per judge: a second call from the same judge updates their
     * standing ruling rather than adding one, so a curator changing their mind
     * leaves one row and not a history.</p>
     */
    @PATCH
    @Path("/annotation-sets/{id}/triage")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Rule on how much an annotation set matters",
            description = "`triage` is one of `fine`, `wont_fix`, `might_fix`, `must_fix`. There is no "
                    + "`pending` -- a set nobody has ruled on simply has no triage row, so absence is the "
                    + "state.\n\n"
                    + "One standing ruling per judge; several judges coexist, and the effective verdict is "
                    + "the most recent. `?onBehalfOf=` records the ruling curator when the call is relayed "
                    + "by an agent, and is honoured only for `GROUP_AGENT` / `GROUP_ADMIN`.\n\n"
                    + "🛑 Not the per-finding audit disposition (`accepted` / `dismissed` / ...), which "
                    + "answers whether a curator agrees with one finding. This answers how much the whole "
                    + "set matters, and a finding can be dismissed inside a set ruled `must_fix`.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The ruling was recorded.",
                            content = @Content(schema = @Schema(implementation = TriageResponse.class))),
                    @ApiResponse(responseCode = "400", description = "`triage` is missing or names no verdict.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response triageAnnotationSet(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id,
            @Parameter(description = "Who is ruling. Agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Nullable TriageRequest body
    ) {
        if ( body == null || body.triage == null || body.triage.isBlank() ) {
            throw new BadRequestException( "Request body must include `triage`"
                    + " (fine|wont_fix|might_fix|must_fix)." );
        }
        TriageVerdict verdict;
        try {
            verdict = TriageVerdict.fromDbValue( body.triage );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( e.getMessage() );
        }
        AnnotationSet set = requireLoad( id, "id" );
        String judgedBy = resolveCurator( onBehalfOf );
        // Whether a person or a machine decided this.
        TriageJudgeKind kind = resolveJudgeKind( body.judgeKind, onBehalfOf );
        AnnotationSetTriage t = annotationSetTriageService.judge( set, verdict, judgedBy, kind, body.note );
        return Response.ok( toTriageResponse( t ) ).build();
    }

    /**
     * Withdraw the caller's ruling, returning the set to un-triaged if it was
     * the only one. 204 whether or not a row was there -- a withdrawal that
     * finds nothing has still achieved what it asked for.
     */
    @DELETE
    @Path("/annotation-sets/{id}/triage")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Withdraw a triage ruling",
            responses = {
                    @ApiResponse(responseCode = "204", description = "Withdrawn, or there was nothing to withdraw."),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response withdrawTriage(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id,
            @Parameter(description = "Whose ruling to withdraw. Agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf
    ) {
        AnnotationSet set = requireLoad( id, "id" );
        annotationSetTriageService.withdraw( set, resolveCurator( onBehalfOf ) );
        return Response.noContent().build();
    }

    /**
     * Every ruling on an annotation set, most recent first. The head of the
     * list is the effective verdict.
     */
    @GET
    @Path("/annotation-sets/{id}/triage")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Read the triage rulings on an annotation set",
            description = "Most recent first, so the head of the list is the effective verdict. An empty "
                    + "list means nobody has ruled.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The rulings, most recent first. Empty when nobody has ruled.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, array = @ArraySchema(schema = @Schema(implementation = TriageResponse.class)))),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public Response getTriage( @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id ) {
        AnnotationSet set = requireLoad( id, "id" );
        List<TriageResponse> rows = new ArrayList<>();
        for ( AnnotationSetTriage t : annotationSetTriageService.findBySet( set ) ) {
            rows.add( toTriageResponse( t ) );
        }
        return Response.ok( rows ).build();
    }

    /**
     * Who decided: a person, or a machine.
     *
     * <p>🛑 <b>Taken from the caller, not inferred from the transport.</b> The
     * obvious inference — "no {@code onBehalfOf} and the caller holds
     * {@code GROUP_AGENT}, therefore AGENT" — is wrong in the deployment we
     * actually have. The agent authenticates as whichever account runs it,
     * which today is a human administrator, so that test reports
     * {@code CURATOR} for the agent's own verdicts and
     * {@link AnnotationSetTriage#reviewedByHuman} then answers true for
     * rulings no person made. That is the exact failure {@code JUDGE_KIND}
     * exists to prevent, inverted.</p>
     *
     * <p>The caller always knows which it is; the principal never did. So the
     * body carries it, and the inference survives only as a default for a
     * client that omits it: naming a curator implies a relayed human decision,
     * and the agent authority — once the agent has its own account — implies a
     * machine one.</p>
     */
    private static TriageJudgeKind resolveJudgeKind( @Nullable String declared, @Nullable String onBehalfOf ) {
        if ( declared != null && !declared.isBlank() ) {
            try {
                return TriageJudgeKind.fromDbValue( declared );
            } catch ( IllegalArgumentException e ) {
                throw new BadRequestException( "Unknown judgeKind '" + declared + "'; expected agent or curator." );
            }
        }
        boolean ruledForSomeoneNamed = onBehalfOf != null && !onBehalfOf.isBlank();
        return !ruledForSomeoneNamed && SecurityUtil.isUserAgent()
                ? TriageJudgeKind.AGENT : TriageJudgeKind.CURATOR;
    }

    /* ============== per-finding dispositions ============== */

    /**
     * Record a curator's ruling on ONE finding inside an audit set.
     *
     * <p>Append-only: a curator who changes their mind adds a row rather than
     * replacing one, and the read folds to the newest per finding.</p>
     */
    @POST
    @Path("/annotation-sets/{id}/dispositions")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Rule on one finding inside an annotation set",
            description = "`disposition` is one of `accepted`, `dismissed`, `needs_more_info` — the "
                    + "curation store's own per-finding vocabulary, adopted here rather than "
                    + "re-spelled. There is no `pending`: a finding nobody has ruled on has no row, "
                    + "so absence is the state.\n\n"
                    + "🛑 `reason` is REQUIRED for `needs_more_info` and optional for the other two. "
                    + "That value's entire content is the reason — `accepted` and `dismissed` are "
                    + "self-describing, but \"a human looked and stopped\" without the blocker "
                    + "cannot be told apart from nobody having looked. Free text; there is no "
                    + "vocabulary for it. The producing side enforces the same rule, so a ruling "
                    + "without one is a row it would refuse to construct.\n\n"
                    + "🛑 Not `/triage`, which rules on the whole set. A curator routinely accepts "
                    + "one finding and rejects another on the same target, and one set-level verdict "
                    + "cannot carry that outcome.\n\n"
                    + "`targetId` and `findingId` are both the PRODUCER's own strings and both "
                    + "opaque here — the payload is stored as JSON text and never parsed, so an id "
                    + "naming nothing is accepted and only the producer can tell.\n\n"
                    + "🛑 SEND `findingId` WHENEVER YOU HAVE ONE. A target does not name a finding: "
                    + "one target routinely carries several, and two of them can be actionable, so a "
                    + "ruling keyed on the target alone cannot say which finding it ruled on. "
                    + "Standing rulings key on `findingId` where present and `targetId` otherwise, "
                    + "and the two never supersede each other.\n\n"
                    + "Rulings are append-only, so this always writes a new row; `GET` returns the "
                    + "standing ruling per finding and `?history=true` the full sequence. "
                    + "`?onBehalfOf=` names the person ruling and is honoured only for `GROUP_AGENT` / "
                    + "`GROUP_ADMIN`. 🛑 An agent MUST send it, naming the person who directed it and never its "
                    + "own account: `decidedBy` names a person.",
            responses = {
                    @ApiResponse(responseCode = "201", description = "The ruling was recorded.",
                            content = @Content(schema = @Schema(implementation = DispositionResponse.class))),
                    @ApiResponse(responseCode = "400",
                            description = "`targetId` or `disposition` is missing, `disposition` names no value, "
                                    + "`needs_more_info` came without a `reason`, or an agent sent no `onBehalfOf` "
                                    + "or named its own account.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409",
                            description = "The set is finalized and is not taking rulings; reopen it first.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response ruleOnFinding(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id,
            @Parameter(description = "The person ruling. Required from an agent; agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Nullable DispositionRequest body
    ) {
        if ( body == null || body.targetId == null || body.targetId.isBlank() ) {
            throw new BadRequestException( "Request body must include `targetId` naming the finding." );
        }
        if ( body.disposition == null || body.disposition.isBlank() ) {
            throw new BadRequestException( "Request body must include `disposition`"
                    + " (accepted|dismissed|needs_more_info)." );
        }
        FindingDisposition disposition;
        try {
            disposition = FindingDisposition.fromDbValue( body.disposition );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( e.getMessage() );
        }
        SecurityUtil.requireOnBehalfOfFromAgent( onBehalfOf );
        AnnotationSet set = requireLoad( id, "id" );
        String decidedBy = resolveCurator( onBehalfOf );
        TriageJudgeKind kind = resolveJudgeKind( body.judgeKind, onBehalfOf );
        AnnotationSetDisposition d;
        try {
            d = annotationSetDispositionService.rule( set, body.targetId, body.findingId,
                    disposition, decidedBy, kind, body.reason );
        } catch ( IllegalArgumentException e ) {
            // A reason missing on needs_more_info: the caller sent a ruling that cannot be told
            // apart from no ruling, which is a bad request rather than a server fault.
            throw new BadRequestException( e.getMessage(), e );
        } catch ( IllegalStateException e ) {
            // Finalized: the review has been closed out, and a ruling dated after the
            // finalization that summarized it would contradict its own summary.
            throw new ClientErrorException( e.getMessage(), Response.Status.CONFLICT, e );
        }
        return Response.status( Response.Status.CREATED ).entity( toDispositionResponse( d ) ).build();
    }

    /**
     * The rulings on an annotation set's findings — the standing one per
     * finding, or the whole sequence.
     */
    @GET
    @Path("/annotation-sets/{id}/dispositions")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Read the per-finding rulings on an annotation set",
            description = "By default one row per finding: the STANDING ruling, which is the most "
                    + "recent. Pass `?history=true` for the full append-only sequence, most recent "
                    + "first, superseded rulings included — that is where a ruling that moved is "
                    + "visible. An empty list means nobody has ruled on any finding.\n\n"
                    + "Standing is keyed on `findingId` for rows that carry one and on `targetId` "
                    + "for rows that do not, and the two are SEPARATE — a ruling on a finding never "
                    + "supersedes a ruling on a target. So a set holding both kinds can return two "
                    + "rows for one target, which is correct rather than a duplicate.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "One row per finding by default, or the full append-only sequence with `?history=true`.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, array = @ArraySchema(schema = @Schema(implementation = DispositionResponse.class)))),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public Response getDispositions(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id,
            @Parameter(description = "Return every ruling rather than the standing one per finding.")
            @QueryParam("history") @DefaultValue("false") boolean history
    ) {
        AnnotationSet set = requireLoad( id, "id" );
        List<AnnotationSetDisposition> rows = history
                ? annotationSetDispositionService.findBySet( set )
                : annotationSetDispositionService.standingFor( set );
        List<DispositionResponse> out = new ArrayList<>( rows.size() );
        for ( AnnotationSetDisposition d : rows ) {
            out.add( toDispositionResponse( d ) );
        }
        return Response.ok( out ).build();
    }

    /**
     * Erase every per-finding ruling on an annotation set so it can be
     * dispositioned again from scratch.
     */
    @DELETE
    @Path("/annotation-sets/{id}/dispositions")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Erase every ruling on an annotation set's findings",
            description = "🛑 A DO-OVER AFTER A FAULT, not a curator changing their mind. Rulings are "
                    + "append-only everywhere else on this route: a curator who reconsiders POSTs again "
                    + "and both rows survive, which is what makes the history readable. This deletes, so "
                    + "it is admin-only and is for the case where the rulings record a MISTAKE rather "
                    + "than a decision — a calibration package rebuilt underneath them, or a wire-schema "
                    + "bug that made them meaningless. Superseding those one at a time would preserve "
                    + "exactly the noise the caller is trying to be rid of.\n\n"
                    + "🛑 It does NOT undo design edits a curator made in response to those rulings. "
                    + "Those live in the draft; discarding the draft is a separate act, and skipping it "
                    + "leaves a dataset carrying changes whose justification has just been erased.\n\n"
                    + "Reports `deleted`, the number of rows that went. Deleting nothing is a 200 with "
                    + "`deleted: 0`, not a 404 — a set nobody has ruled on is already in the state this "
                    + "asks for.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The rulings were erased.",
                            content = @Content(schema = @Schema(implementation = ClearDispositionsResponse.class))),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response clearDispositions( @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id ) {
        AnnotationSet set = requireLoad( id, "id" );
        ClearDispositionsResponse r = new ClearDispositionsResponse();
        r.annotationSetId = set.getId();
        r.deleted = annotationSetDispositionService.clearDispositions( set );
        return Response.ok( r ).build();
    }

    /** Body of {@link #clearDispositions}. */
    public static class ClearDispositionsResponse {
        public Long annotationSetId;
        /** How many rulings were deleted. Zero when there were none to delete. */
        public int deleted;
    }

    private static DispositionResponse toDispositionResponse( AnnotationSetDisposition d ) {
        DispositionResponse r = new DispositionResponse();
        r.id = d.getId();
        r.annotationSetId = d.getAnnotationSet() != null ? d.getAnnotationSet().getId() : null;
        r.targetId = d.getTargetId();
        r.findingId = d.getFindingId();
        r.disposition = d.getDisposition() != null ? d.getDisposition().getDbValue() : null;
        r.decidedBy = d.getDecidedBy();
        r.judgeKind = d.getJudgeKind() != null ? d.getJudgeKind().getDbValue() : null;
        r.decidedAt = d.getDecidedAt();
        r.reason = d.getReason();
        return r;
    }

    /** Body for {@link #ruleOnFinding}. */
    public static class DispositionRequest {
        /** Which target, in the producer's own numbering. Required. */
        @JsonProperty("targetId")
        @JsonAlias("target_id")
        public String targetId;
        /**
         * Which FINDING, when you have a stable id for one. Optional, and
         * opaque here.
         * <p>
         * Send it whenever you can: a target does NOT name a finding — one
         * routinely carries several and two of them can be actionable — so a
         * ruling keyed on the target alone cannot say which finding it ruled
         * on. Omitting it leaves the row target-keyed, which is what rows
         * written before this field have.
         */
        @JsonProperty("findingId")
        @JsonAlias("finding_id")
        @Nullable
        public String findingId;
        @Schema(allowableValues = { "accepted", "dismissed", "needs_more_info" })
        @JsonProperty("disposition")
        public String disposition;
        /**
         * Why. What the agent needs in order to stop emitting a finding it got
         * wrong; the disposition alone records the decision but not the cause.
         * <p>
         * REQUIRED when {@code disposition} is {@code needs_more_info}, whose
         * entire content is the reason; optional otherwise. Free text — there
         * is no vocabulary, deliberately, on either side of the wire.
         */
        @JsonProperty("reason")
        @Nullable
        public String reason;
        /**
         * {@code agent} or {@code curator} — who decided. Send it; the
         * fallback guesses from the transport and guesses wrong whenever the
         * agent runs as a human account.
         */
        @Schema(allowableValues = { "agent", "curator" })
        @JsonProperty("judgeKind")
        @Nullable
        public String judgeKind;
    }

    /** Wire shape of one per-finding ruling. */
    public static class DispositionResponse {
        public Long id;
        @JsonProperty("annotationSetId")
        public Long annotationSetId;
        @JsonProperty("targetId")
        public String targetId;
        /** Null on a target-keyed row; see the request shape. */
        @JsonProperty("findingId")
        @Nullable
        public String findingId;
        @Schema(allowableValues = { "accepted", "dismissed", "needs_more_info" })
        public String disposition;
        @JsonProperty("decidedBy")
        public String decidedBy;
        @Schema(allowableValues = { "agent", "curator" })
        @JsonProperty("judgeKind")
        public String judgeKind;
        @JsonProperty("decidedAt")
        public Date decidedAt;
        @Nullable
        public String reason;
    }

    private static TriageResponse toTriageResponse( AnnotationSetTriage t ) {
        TriageResponse r = new TriageResponse();
        r.id = t.getId();
        r.annotationSetId = t.getAnnotationSet() != null ? t.getAnnotationSet().getId() : null;
        r.triage = t.getVerdict() != null ? t.getVerdict().getDbValue() : null;
        r.judgedBy = t.getJudgedBy();
        r.judgeKind = t.getJudgeKind() != null ? t.getJudgeKind().getDbValue() : null;
        r.judgedAt = t.getJudgedAt();
        r.note = t.getNote();
        return r;
    }

    /** Body for {@link #triageAnnotationSet}. */
    public static class TriageRequest {
        @Schema(allowableValues = { "fine", "wont_fix", "might_fix", "must_fix" })
        @JsonProperty("triage")
        public String triage;
        @JsonProperty("note")
        public String note;
        /**
         * {@code agent} or {@code curator} — who decided. Send it; the
         * fallback guesses from the transport and guesses wrong whenever the
         * agent runs as a human account.
         */
        @Schema(allowableValues = { "agent", "curator" })
        @JsonProperty("judgeKind")
        public String judgeKind;
    }

    /** Wire shape of one triage ruling. */
    public static class TriageResponse {
        public Long id;
        @JsonProperty("annotationSetId")
        public Long annotationSetId;
        @Schema(allowableValues = { "fine", "wont_fix", "might_fix", "must_fix" })
        public String triage;
        @JsonProperty("judgedBy")
        public String judgedBy;
        @Schema(allowableValues = { "agent", "curator" })
        @JsonProperty("judgeKind")
        public String judgeKind;
        @JsonProperty("judgedAt")
        public Date judgedAt;
        public String note;
    }

    /**
     * Clear finalized status on an annotation set. Idempotent.
     */
    @POST
    @Path("/annotation-sets/{id}/reopen")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Clear finalized status on an annotation set",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The finalized status was cleared.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = AnnotationSetResponse.class)))
            })
    public Response reopenAnnotationSet(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id
    ) {
        AnnotationSet updated = annotationSetService.reopenSet( id );
        if ( updated == null ) {
            throw new NotFoundException( "No annotation set with id " + id );
        }
        return Response.ok( toResponse( updated ) ).build();
    }

    @PATCH
    @Path("/annotation-sets/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Correct the run-provenance envelope on an annotation set",
            description = "Fixes a mis-stamped `agentVersion` / `model` / `agentName` / `runSha` / "
                    + "`ranAt` in place. Without it the only correction is delete-and-recreate, which "
                    + "mints a new id, and set ids are quoted across handoffs.\n\n"
                    + "Envelope only. The set's content (`payloadJson`, `parkedElements`), its identity "
                    + "(`role`, `source`, `runId`, `investigation`, `parent`) and its finalized status are "
                    + "not reachable here.\n\n"
                    + "Per field: omit it to leave the stored value alone, send a blank string to clear "
                    + "it. `ranAt` has no blank form, so it can be corrected but not cleared.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The envelope was updated.",
                            content = @Content(schema = @Schema(implementation = AnnotationSetResponse.class))),
                    @ApiResponse(responseCode = "400", description = "The body names no envelope field.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response updateAnnotationSetProvenance(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id,
            @Nullable ProvenanceRequest body
    ) {
        // An unrecognized field name is dropped by the mapper, so a caller that misspelled one would
        // otherwise get a 200 for a correction that never happened.
        if ( body == null || ( body.agentVersion == null && body.model == null && body.runSha == null
                && body.agentName == null && body.ranAt == null ) ) {
            throw new BadRequestException( "Request body must name at least one of `agentVersion`, "
                    + "`model`, `runSha`, `agentName`, `ranAt`." );
        }
        AnnotationSet updated = annotationSetService.updateProvenance( id,
                new AnnotationSetService.RunProvenance( body.agentVersion, body.model, body.runSha,
                        body.agentName, body.ranAt ) );
        if ( updated == null ) {
            throw new NotFoundException( "No annotation set with id " + id );
        }
        return Response.ok( toResponse( updated ) ).build();
    }

    /**
     * Delete an annotation set by id. Descendants survive with their
     * {@code parent} cleared via FK {@code ON DELETE SET NULL}.
     */
    @DELETE
    @Path("/annotation-sets/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN')")
    @Operation(summary = "Delete an annotation set by id",
            responses = {
                    @ApiResponse(responseCode = "204", description = "Annotation set deleted."),
                    @ApiResponse(responseCode = "404", description = "No annotation set with that id.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response deleteAnnotationSet(
            @Parameter(description = "Identifier of the annotation set.") @PathParam("id") Long id
    ) {
        boolean removed = annotationSetService.delete( id );
        if ( !removed ) {
            throw new NotFoundException( "No annotation set with id " + id );
        }
        return Response.noContent().build();
    }

    /* ============== request / response shapes ============== */

    /**
     * Body for {@link #submitAnnotationSet}.
     */
    public static class AnnotationSetRequest {
        @JsonProperty("role")
        public String role;
        @JsonProperty("source")
        @Nullable
        public String source;
        @JsonProperty("kind")
        @Nullable
        public String kind;
        @JsonProperty("runId")
        @JsonAlias("run_id")
        @Nullable
        public String runId;
        @JsonProperty("createdBy")
        @JsonAlias("created_by")
        @Nullable
        public String createdBy;
        @JsonProperty("agentVersion")
        @JsonAlias("agent_version")
        @Nullable
        public String agentVersion;
        @JsonProperty("model")
        @Nullable
        public String model;
        /**
         * The producing repository's git head sha. Not redundant with {@link #model} — behaviour differs
         * between shas at one model, so the model alone does not identify the build.
         */
        @JsonProperty("runSha")
        @JsonAlias("run_sha")
        @Nullable
        public String runSha;
        /** Which specialist produced it ({@code cell_type}, {@code disease}, …); "the agent" is a fleet. */
        @JsonProperty("agentName")
        @JsonAlias("agent_name")
        @Nullable
        public String agentName;
        @JsonProperty("ranAt")
        @JsonAlias("ran_at")
        @Nullable
        public Date ranAt;
        @JsonProperty("payloadJson")
        @JsonAlias("payload_json")
        @Nullable
        public String payloadJson;
        @JsonProperty("parentId")
        @JsonAlias("parent_id")
        @Nullable
        public Long parentId;
    }

    /**
     * Body for {@link #updateAnnotationSetProvenance}. Every field is optional; an omitted one
     * leaves the stored value alone.
     */
    public static class ProvenanceRequest {
        @JsonProperty("agentVersion")
        @JsonAlias("agent_version")
        @Nullable
        public String agentVersion;
        @JsonProperty("model")
        @Nullable
        public String model;
        @JsonProperty("runSha")
        @JsonAlias("run_sha")
        @Nullable
        public String runSha;
        @JsonProperty("agentName")
        @JsonAlias("agent_name")
        @Nullable
        public String agentName;
        @JsonProperty("ranAt")
        @JsonAlias("ran_at")
        @Nullable
        public Date ranAt;
    }

    /**
     * Body for {@link #upsertDraftForDataset}.
     */
    public static class UpsertDraftRequest {
        @JsonProperty("payloadJson")
        @JsonAlias("payload_json")
        public String payloadJson;
        @JsonProperty("parkedElements")
        @JsonAlias("parked_elements")
        @Nullable
        public String parkedElements;
        @JsonProperty("parentId")
        @JsonAlias("parent_id")
        @Nullable
        public Long parentId;
    }

    /**
     * Full-payload response shape.
     */
    public static class AnnotationSetResponse {
        @JsonProperty("id")
        public Long id;
        @JsonProperty("datasetId")
        public Long datasetId;
        @JsonProperty("role")
        public String role;
        @JsonProperty("source")
        public String source;
        @JsonProperty("kind")
        @Nullable
        public String kind;
        @JsonProperty("runId")
        public String runId;
        @JsonProperty("parentId")
        @Nullable
        public Long parentId;
        @JsonProperty("createdBy")
        @Nullable
        public String createdBy;
        @JsonProperty("createdAt")
        public Date createdAt;
        @JsonProperty("updatedAt")
        public Date updatedAt;
        @JsonProperty("finalizedAt")
        @Nullable
        public Date finalizedAt;
        @JsonProperty("finalizedBy")
        @Nullable
        public String finalizedBy;
        /** The curator's closing note on this finalization; cleared on reopen. */
        @JsonProperty("finalizedNotes")
        @Nullable
        public String finalizedNotes;
        @JsonProperty("agentVersion")
        @Nullable
        public String agentVersion;
        @JsonProperty("model")
        @Nullable
        public String model;
        /** Round-tripped so a trace does not stop at Gemma's boundary; see the request DTO for why it matters. */
        @JsonProperty("runSha")
        @Nullable
        public String runSha;
        @JsonProperty("agentName")
        @Nullable
        public String agentName;
        @JsonProperty("ranAt")
        @Nullable
        public Date ranAt;
        @JsonProperty("payloadJson")
        @Nullable
        public String payloadJson;
        @JsonProperty("status")
        @Nullable
        @Schema(description = "Where a proposal stands with its reviewer. The values in use are `pending`, `needs_changes`, `accepted` and `rejected` -- the curation store's own four. \uD83D\uDED1 These are the values IN USE, not the values permitted: the field is a free string on purpose (Paul: \"don't lock us into any kind of enums\"), so a value outside this list round-trips rather than being rejected, and a client must not switch exhaustively on it. Null means the set is not a kind that gets reviewed -- a draft, a snapshot, a commit -- and never \"nobody has ruled yet\", which is `pending`.")
        public String status;
        @JsonProperty("factorCount")
        @Nullable
        @Schema(description = "How many factors the payload proposes. A derived hint read off the payload when the row was written, NOT a contract: the payload's shape belongs to its producer and Gemma serves it unread. Null means UNKNOWN, never zero -- a payload with no factors reports 0.")
        public Integer factorCount;
        @JsonProperty("tagCount")
        @Nullable
        @Schema(description = "How many experiment-level tags the payload proposes. A derived hint read off the payload when the row was written, NOT a contract: the payload's shape belongs to its producer and Gemma serves it unread. Null means UNKNOWN, never zero -- a payload with no tags reports 0.")
        public Integer tagCount;
        @JsonProperty("parkedElements")
        @Nullable
        public String parkedElements;
        /**
         * The STANDING ruling on each finding — most recent per {@code targetId},
         * not the full append-only sequence; {@code GET
         * /annotation-sets/{id}/dispositions?history=true} is where a ruling that
         * moved is visible. Present on the full shape so a review panel does not
         * have to make a second call per set; {@code null} rather than empty when
         * dispositions were not loaded for this response.
         */
        @JsonProperty("dispositions")
        @Nullable
        public List<DispositionResponse> dispositions;
    }

    /**
     * Thin metadata response shape (no payloadJson).
     */
    public static class AnnotationSetSummaryResponse {
        @JsonProperty("id")
        public Long id;
        @JsonProperty("datasetId")
        public Long datasetId;
        @JsonProperty("role")
        public String role;
        @JsonProperty("source")
        public String source;
        @JsonProperty("kind")
        @Nullable
        public String kind;
        @JsonProperty("runId")
        public String runId;
        @JsonProperty("parentId")
        @Nullable
        public Long parentId;
        @JsonProperty("createdBy")
        @Nullable
        public String createdBy;
        @JsonProperty("createdAt")
        public Date createdAt;
        @JsonProperty("updatedAt")
        public Date updatedAt;
        @JsonProperty("finalizedAt")
        @Nullable
        public Date finalizedAt;
        @JsonProperty("finalizedBy")
        @Nullable
        public String finalizedBy;
        @JsonProperty("agentVersion")
        @Nullable
        public String agentVersion;
        @JsonProperty("model")
        @Nullable
        public String model;
        /**
         * Present on the thin shape too: the cross-experiment {@code role=commit} listing is the
         * "which agent applied this, from which build" query, and answering it must not require an
         * N+1 into the full endpoint for the two fields that carry the answer.
         */
        @JsonProperty("runSha")
        @Nullable
        public String runSha;
        @JsonProperty("agentName")
        @Nullable
        public String agentName;
        @JsonProperty("ranAt")
        @Nullable
        public Date ranAt;
        @JsonProperty("payloadSize")
        @Nullable
        public Long payloadSize;
        @JsonProperty("status")
        @Nullable
        @Schema(description = "Where a proposal stands with its reviewer. The values in use are `pending`, `needs_changes`, `accepted` and `rejected` -- the curation store's own four. \uD83D\uDED1 These are the values IN USE, not the values permitted: the field is a free string on purpose (Paul: \"don't lock us into any kind of enums\"), so a value outside this list round-trips rather than being rejected, and a client must not switch exhaustively on it. Null means the set is not a kind that gets reviewed -- a draft, a snapshot, a commit -- and never \"nobody has ruled yet\", which is `pending`.")
        public String status;
        @JsonProperty("factorCount")
        @Nullable
        @Schema(description = "How many factors the payload proposes. A derived hint read off the payload when the row was written, NOT a contract: the payload's shape belongs to its producer and Gemma serves it unread. Null means UNKNOWN, never zero -- a payload with no factors reports 0.")
        public Integer factorCount;
        @JsonProperty("tagCount")
        @Nullable
        @Schema(description = "How many experiment-level tags the payload proposes. A derived hint read off the payload when the row was written, NOT a contract: the payload's shape belongs to its producer and Gemma serves it unread. Null means UNKNOWN, never zero -- a payload with no tags reports 0.")
        public Integer tagCount;
        @JsonProperty("datasetShortName")
        @Nullable
        @Schema(description = "The dataset's short name (e.g. `GSE6966`), so a list row can label "
                + "its experiment without a fetch per row. Null when the investigation is not an experiment.")
        public String datasetShortName;
    }

    /* ============== helpers ============== */

    private AnnotationSet requireLoad( Long id, String label ) {
        if ( id == null ) {
            throw new BadRequestException( label + " is required." );
        }
        AnnotationSet a = annotationSetService.load( id );
        if ( a == null ) {
            throw new NotFoundException( "No annotation set with " + label + " " + id );
        }
        return a;
    }

    private User requireCurrentUser() {
        User u = userManager.getCurrentUser();
        if ( u == null ) {
            throw new BadRequestException( "No authenticated user resolved." );
        }
        return u;
    }

    /**
     * The one place a curator's DRAFT is looked up. Package-private because sign-off
     * ({@code POST /datasets/{id}/curation/sign}) reads the same row, and the key is a convention
     * ({@code draft-<curator>} inside {@code UNIQUE(investigation, role, runId)}) that must not be
     * spelled out in a second class.
     */
    @Nullable
    AnnotationSet findDraftFor( ExpressionExperiment ee, String curator ) {
        return annotationSetService.findByInvestigationAndRoleAndRunId(
                ee, AnnotationSetRole.DRAFT, draftRunId( curator ) );
    }

    private static String draftRunId( String curatorUserName ) {
        return "draft-" + curatorUserName;
    }

    private static AnnotationSetSource defaultSourceForRole( AnnotationSetRole role ) {
        switch ( role ) {
            case DRAFT:
                return AnnotationSetSource.CURATOR;
            case PROPOSAL:
            case SNAPSHOT:
            case COMMIT:
            default:
                return AnnotationSetSource.AGENT;
        }
    }

    private static AnnotationSetRole parseRoleOrThrow( @Nullable String role, String emptyMsg ) {
        if ( role == null || role.trim().isEmpty() ) {
            throw new BadRequestException( emptyMsg );
        }
        try {
            return AnnotationSetRole.fromDbValue( role.trim() );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( "Unknown role: " + role
                    + " (expected 'proposal', 'draft', 'snapshot', or 'commit')" );
        }
    }

    @Nullable
    private static AnnotationSetRole parseRoleFilter( @Nullable String role ) {
        if ( role == null || role.isEmpty() || "all".equalsIgnoreCase( role ) ) {
            return null;
        }
        try {
            return AnnotationSetRole.fromDbValue( role );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( "Unknown role: " + role
                    + " (expected 'proposal', 'draft', 'snapshot', 'commit', or 'all')" );
        }
    }

    private static AnnotationSetSource parseSourceOrThrow( @Nullable String source,
            AnnotationSetSource fallback ) {
        if ( source == null || source.trim().isEmpty() ) {
            return fallback;
        }
        try {
            return AnnotationSetSource.fromDbValue( source.trim() );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( "Unknown source: " + source
                    + " (expected 'agent', 'curator', 'gemma_intake', or 'external_import')" );
        }
    }

    @Nullable
    private static AnnotationSetSource parseSourceFilter( @Nullable String source ) {
        if ( source == null || source.isEmpty() || "all".equalsIgnoreCase( source ) ) {
            return null;
        }
        try {
            return AnnotationSetSource.fromDbValue( source );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( "Unknown source: " + source );
        }
    }

    @Nullable
    private static AgentCurationKind parseKindOrThrow( @Nullable String kind,
            @Nullable AgentCurationKind fallback ) {
        if ( kind == null || kind.trim().isEmpty() ) {
            return fallback;
        }
        try {
            return AgentCurationKind.fromDbValue( kind.trim() );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( "Unknown kind: " + kind
                    + " (expected 'proposal', 'audit', 'evaluation' or 'qc')" );
        }
    }

    @Nullable
    private static List<Long> parseDatasetIdsOrThrow( @Nullable String s ) {
        if ( s == null || s.trim().isEmpty() ) {
            return null;
        }
        String[] parts = s.split( "," );
        List<Long> ids = new ArrayList<>( parts.length );
        for ( String part : parts ) {
            String t = part.trim();
            if ( t.isEmpty() ) continue;
            try {
                ids.add( Long.parseLong( t ) );
            } catch ( NumberFormatException e ) {
                throw new BadRequestException(
                        "datasetIds must be a comma-separated list of integers; got: " + t );
            }
        }
        return ids.isEmpty() ? null : ids;
    }

    private static boolean parseShapeIsMeta( @Nullable String shape ) {
        if ( shape == null || shape.isEmpty() || "full".equalsIgnoreCase( shape ) ) {
            return false;
        }
        if ( "meta".equalsIgnoreCase( shape ) ) {
            return true;
        }
        throw new BadRequestException( "Unknown shape: " + shape + " (expected 'meta' or 'full')" );
    }

    private static AnnotationSetResponse toResponse( AnnotationSet a ) {
        return toResponse( a, null );
    }

    /**
     * @param standing the standing ruling per finding, or {@code null} when
     *                 dispositions were not loaded — which leaves
     *                 {@link AnnotationSetResponse#dispositions} null rather
     *                 than empty, so "none loaded" and "none exist" stay
     *                 distinguishable on the wire.
     */
    private static AnnotationSetResponse toResponse( AnnotationSet a,
            @Nullable List<AnnotationSetDisposition> standing ) {
        AnnotationSetResponse r = new AnnotationSetResponse();
        r.id = a.getId();
        r.datasetId = a.getInvestigation() != null ? a.getInvestigation().getId() : null;
        r.role = a.getRole() != null ? a.getRole().getDbValue() : null;
        r.source = a.getSource() != null ? a.getSource().getDbValue() : null;
        r.kind = a.getKind() != null ? a.getKind().getDbValue() : null;
        r.runId = a.getRunId();
        r.parentId = a.getParent() != null ? a.getParent().getId() : null;
        r.createdBy = a.getCreatedBy();
        r.createdAt = a.getCreatedAt();
        r.updatedAt = a.getUpdatedAt();
        r.finalizedAt = a.getFinalizedAt();
        r.finalizedBy = a.getFinalizedBy();
        r.agentVersion = a.getAgentVersion();
        r.model = a.getModel();
        r.runSha = a.getRunSha();
        r.agentName = a.getAgentName();
        r.ranAt = a.getRanAt();
        r.payloadJson = a.getPayloadJson();
        r.status = a.getStatus();
        r.factorCount = a.getFactorCount();
        r.tagCount = a.getTagCount();
        r.parkedElements = a.getParkedElements();
        r.finalizedNotes = a.getFinalizedNotes();
        if ( standing != null ) {
            List<DispositionResponse> rows = new ArrayList<>( standing.size() );
            for ( AnnotationSetDisposition d : standing ) {
                rows.add( toDispositionResponse( d ) );
            }
            r.dispositions = rows;
        }
        return r;
    }

    private static AnnotationSetSummaryResponse toSummaryResponse( AnnotationSetSummaryValueObject s ) {
        AnnotationSetSummaryResponse r = new AnnotationSetSummaryResponse();
        r.id = s.getId();
        r.datasetId = s.getInvestigationId();
        r.role = s.getRole() != null ? s.getRole().getDbValue() : null;
        r.source = s.getSource() != null ? s.getSource().getDbValue() : null;
        r.kind = s.getKind() != null ? s.getKind().getDbValue() : null;
        r.runId = s.getRunId();
        r.parentId = s.getParentId();
        r.createdBy = s.getCreatedBy();
        r.createdAt = s.getCreatedAt();
        r.updatedAt = s.getUpdatedAt();
        r.finalizedAt = s.getFinalizedAt();
        r.finalizedBy = s.getFinalizedBy();
        r.agentVersion = s.getAgentVersion();
        r.model = s.getModel();
        r.runSha = s.getRunSha();
        r.agentName = s.getAgentName();
        r.ranAt = s.getRanAt();
        r.payloadSize = s.getPayloadSize();
        r.status = s.getStatus();
        r.factorCount = s.getFactorCount();
        r.tagCount = s.getTagCount();
        r.datasetShortName = s.getDatasetShortName();
        return r;
    }
}
