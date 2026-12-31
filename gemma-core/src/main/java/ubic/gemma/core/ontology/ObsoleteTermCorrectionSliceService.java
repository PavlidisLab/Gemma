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
package ubic.gemma.core.ontology;

import ubic.gemma.model.common.description.Characteristic;

import java.util.Collection;
import java.util.function.Consumer;

/**
 * The write steps of {@link ObsoleteTermCorrectionService}, each committing on its own so that a failure or a
 * restart loses at most one of them.
 */
public interface ObsoleteTermCorrectionSliceService {

    /**
     * Load these characteristics, apply the correction to each and commit.
     */
    void rewrite( Collection<Long> characteristicIds, Consumer<Characteristic> correction );

    /**
     * Rebuild EE2C and ANNOTATION_RELATION for one experiment, record the audit event, add to the counts in
     * {@code totals} and commit.
     */
    void resync( Long experimentId, ObsoleteTermCorrectionResult.Resync totals );
}
