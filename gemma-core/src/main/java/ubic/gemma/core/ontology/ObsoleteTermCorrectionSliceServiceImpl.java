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

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ubic.gemma.model.common.auditAndSecurity.eventType.AutomatedAnnotationEvent;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditTrailService;
import ubic.gemma.persistence.service.common.description.CharacteristicReadService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;
import ubic.gemma.persistence.service.maintenance.TableMaintenanceUtil;

import java.util.Collection;
import java.util.function.Consumer;

/**
 * @see ObsoleteTermCorrectionSliceService
 */
@Service
public class ObsoleteTermCorrectionSliceServiceImpl implements ObsoleteTermCorrectionSliceService {

    @Autowired
    private CharacteristicReadService characteristicReadService;
    @Autowired
    private ExpressionExperimentService expressionExperimentService;
    @Autowired
    private TableMaintenanceUtil tableMaintenanceUtil;
    @Autowired
    private AuditTrailService auditTrailService;

    @Override
    @Transactional
    public void rewrite( Collection<Long> characteristicIds, Consumer<Characteristic> correction ) {
        characteristicReadService.load( characteristicIds ).forEach( correction );
    }

    @Override
    @Transactional
    public void resync( Long experimentId, ObsoleteTermCorrectionResult.Resync totals ) {
        ExpressionExperiment ee = expressionExperimentService.load( experimentId );
        if ( ee == null ) {
            totals.getResyncFailures().add( experimentId + ": no such experiment" );
            return;
        }
        int ee2cRows = tableMaintenanceUtil.updateExpressionExperiment2CharacteristicEntries( ee, null );
        // ANNOTATION_RELATION is derived from what EE2C carries, so it comes second.
        int relationRows = tableMaintenanceUtil.updateAnnotationRelationEntries( ee );
        // One event per experiment, not per characteristic: any audit event bumps curationDetails.lastUpdated (which
        // 409s in-flight drafts), and AutomatedAnnotationEvent is a type Gemma 1.32.7 can load, so this does not
        // break the 1.0 side of the shared production database.
        auditTrailService.addUpdateEvent( ee, AutomatedAnnotationEvent.class,
                "Obsolete ontology terms corrected to the successors their ontologies assert." );
        totals.setEe2cRowsWritten( totals.getEe2cRowsWritten() + ee2cRows );
        totals.setAnnotationRelationRowsWritten( totals.getAnnotationRelationRowsWritten() + relationRows );
        totals.setExperimentsResynced( totals.getExperimentsResynced() + 1 );
    }
}
