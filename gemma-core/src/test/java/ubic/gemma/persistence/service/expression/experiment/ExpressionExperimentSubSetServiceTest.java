/*
 * The Gemma project
 *
 * Copyright (c) 2010 University of British Columbia
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */
package ubic.gemma.persistence.service.expression.experiment;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ubic.gemma.core.security.authorization.acl.AclTestUtils;
import ubic.gemma.core.util.test.BaseSpringContextTest5;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.expression.experiment.ExpressionExperimentSubSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * @author paul
 */
public class ExpressionExperimentSubSetServiceTest extends BaseSpringContextTest5 {

    @Autowired
    private ExpressionExperimentSubSetService expressionExperimentSubSetService;

    @Autowired
    private AclTestUtils aclTestUtils;

    @Test
    public final void testFind() {

        ExpressionExperiment ee = super.testHelper.getTestPersistentBasicExpressionExperiment();

        aclTestUtils.checkEEAcls( ee );

        ExpressionExperimentSubSet subset = ExpressionExperimentSubSet.Factory.newInstance( "foo", ee );
        subset.getBioAssays().addAll( ee.getBioAssays() );

        ExpressionExperimentSubSet persisted = expressionExperimentSubSetService.create( subset );

        assertNotNull( persisted );

        aclTestUtils.checkEESubSetAcls( persisted );

        ExpressionExperimentSubSet hit = expressionExperimentSubSetService.find( persisted );

        assertEquals( persisted, hit );

    }

    /**
     * deleteSubSets removes a subset it loaded outside any session.
     */
    @Test
    public final void testRemoveDetached() {
        ExpressionExperiment ee = super.testHelper.getTestPersistentBasicExpressionExperiment();
        ExpressionExperimentSubSet subset = ExpressionExperimentSubSet.Factory.newInstance( "bar", ee );
        subset.getBioAssays().addAll( ee.getBioAssays() );
        Long id = expressionExperimentSubSetService.create( subset ).getId();

        ExpressionExperimentSubSet detached = expressionExperimentSubSetService.loadWithBioAssays( id );
        assertNotNull( detached );
        expressionExperimentSubSetService.remove( detached );

        assertNull( expressionExperimentSubSetService.load( id ) );
    }
}
