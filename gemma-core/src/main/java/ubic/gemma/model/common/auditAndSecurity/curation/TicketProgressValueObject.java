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
package ubic.gemma.model.common.auditAndSecurity.curation;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import org.springframework.lang.Nullable;

import java.io.Serializable;
import java.util.Date;
import java.util.EnumMap;
import java.util.Map;

/**
 * One row of {@code GET /tickets/progress}: a ticket's owner, state, dates and how far through its targets it is.
 *
 * <p>Like {@link TicketSearchHitValueObject} this carries counts, never the {@code targets} or {@code events}
 * collections, so a ticket holding tens of thousands of targets is one small row. The counts and the latest
 * comment are computed by the database.</p>
 *
 * @author paul
 */
@Data
public class TicketProgressValueObject implements Serializable {

    private static final long serialVersionUID = 1L;

    @Schema(description = "Ticket identifier.")
    private Long id;
    @Schema(description = "Ticket title.")
    private String title;
    @Schema(description = "Workflow state of the ticket.")
    private TicketState state;
    @Schema(description = "Ticket priority; never null.")
    private TicketPriority priority;
    @Nullable
    @Schema(description = "Due date, or null when none is set.")
    private Date dueDate;
    @Nullable
    @Schema(description = "Identifier of the assignee, or null when unassigned.")
    private Long assigneeId;
    /** The assignee's display name, as {@code GET /tickets/{id}} gives it, or null when unassigned. */
    @Nullable
    @Schema(description = "Display name of the assignee, or null when unassigned.")
    private String assigneeName;
    @Schema(description = "When the ticket was last updated.")
    private Date updatedAt;
    /** Total targets; equals the sum of {@link #getTargetCountsByStatus()}. */
    @Schema(description = "Total number of targets; the sum of targetCountsByStatus.")
    private long targetCount;
    /** Every {@link TicketTargetStatus} is present, zero when no target has it. */
    @Schema(description = "Number of targets in each status; every status is present, zero when empty.")
    private Map<TicketTargetStatus, Long> targetCountsByStatus = emptyCounts();
    /**
     * The payload of the most recent {@link TicketEventType#COMMENTED} event (matching the requested prefix when
     * one was given), as its author wrote it (a JSON-string payload is unquoted), or null when there is none.
     */
    @Nullable
    @Schema(description = "Text of the most recent comment (matching commentPrefix when one was given), or null when there is none.")
    private String latestComment;
    /** When {@link #getLatestComment()} was written. */
    @Nullable
    @Schema(description = "When latestComment was written, or null when there is none.")
    private Date latestCommentAt;

    public static Map<TicketTargetStatus, Long> emptyCounts() {
        Map<TicketTargetStatus, Long> m = new EnumMap<>( TicketTargetStatus.class );
        for ( TicketTargetStatus s : TicketTargetStatus.values() ) {
            m.put( s, 0L );
        }
        return m;
    }
}
