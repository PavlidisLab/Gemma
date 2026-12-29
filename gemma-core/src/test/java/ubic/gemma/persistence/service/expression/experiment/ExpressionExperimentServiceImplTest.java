/*
 * The Gemma project
 *
 * Copyright (c) 2006 University of British Columbia
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package ubic.gemma.persistence.service.expression.experiment;

import ubic.gemma.core.analysis.expression.diff.DifferentialExpressionAnalyzerService;
import ubic.gemma.core.security.SecurityService;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDecisionManager;
import org.springframework.test.context.ContextConfiguration;
import ubic.gemma.core.analysis.preprocess.svd.SVDService;
import ubic.gemma.core.context.TestComponent;
import ubic.gemma.core.ontology.OntologyService;
import ubic.gemma.core.search.SearchService;
import ubic.gemma.core.util.test.BaseTest5;
import ubic.gemma.model.association.GOEvidenceCode;
import ubic.gemma.model.analysis.expression.diff.DifferentialExpressionAnalysis;
import ubic.gemma.model.common.auditAndSecurity.User;
import com.fasterxml.jackson.databind.JsonNode;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.common.description.CharacteristicUtils;
import ubic.gemma.model.common.description.CharacteristicValueObject;
import ubic.gemma.model.common.measurement.Measurement;
import ubic.gemma.model.common.measurement.MeasurementType;
import ubic.gemma.model.common.measurement.MeasurementValueObject;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import ubic.gemma.core.security.audit.AuditedConditional;
import ubic.gemma.model.common.measurement.Unit;
import ubic.gemma.model.common.quantitationtype.PrimitiveType;
import ubic.gemma.model.common.quantitationtype.QuantitationType;
import ubic.gemma.model.expression.arrayDesign.ArrayDesign;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.bioAssayData.BioAssayDimension;
import ubic.gemma.model.expression.bioAssayData.RawExpressionDataVector;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.designElement.CompositeSequence;
import ubic.gemma.model.expression.experiment.DesignApplyOutcome;
import ubic.gemma.model.expression.experiment.DesignPreflightReport;
import ubic.gemma.model.expression.experiment.ExperimentalDesign;
import ubic.gemma.model.expression.experiment.ExperimentalDesignValueObject;
import ubic.gemma.model.expression.experiment.ExperimentalFactor;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.expression.experiment.ExpressionExperimentSubSet;
import ubic.gemma.model.expression.experiment.FactorType;
import ubic.gemma.model.expression.experiment.FactorValue;
import ubic.gemma.model.expression.experiment.FactorValueBasicValueObject;
import ubic.gemma.model.expression.experiment.Statement;
import ubic.gemma.model.expression.experiment.StatementValueObject;
import ubic.gemma.persistence.service.analysis.expression.diff.DifferentialExpressionAnalysisService;
import ubic.gemma.persistence.service.analysis.expression.pca.PrincipalComponentAnalysisService;
import ubic.gemma.persistence.service.analysis.expression.sampleCoexpression.SampleCoexpressionAnalysisService;
import ubic.gemma.persistence.service.blacklist.BlacklistedEntityService;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditEventService;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditTrailService;
import ubic.gemma.persistence.service.common.description.CharacteristicService;
import ubic.gemma.persistence.service.common.measurement.UnitDao;
import ubic.gemma.persistence.service.common.quantitationtype.QuantitationTypeService;
import ubic.gemma.persistence.service.expression.bioAssayData.BioAssayDimensionService;
import ubic.gemma.persistence.service.expression.biomaterial.BioMaterialService;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/**
 * @author daq2101
 * @author paul
 * @author poirigui
 */
@ContextConfiguration
public class ExpressionExperimentServiceImplTest extends BaseTest5 {

    @Configuration
    @TestComponent
    static class ExpressionExperimentServiceImplTestContextConfiguration {

        @Bean
        public ExpressionExperimentDao expressionExperimentDao() {
            return mock( ExpressionExperimentDao.class );
        }

        @Bean
        public org.hibernate.SessionFactory sessionFactory() {
            return mock( org.hibernate.SessionFactory.class );
        }

        @Bean
        public ExpressionExperimentService expressionExperimentService( ExpressionExperimentDao expressionExperimentDao ) {
            return new ExpressionExperimentServiceImpl( expressionExperimentDao );
        }

        @Bean
        public ubic.gemma.persistence.service.common.auditAndSecurity.curation.AnnotationSetService annotationSetService() {
            return mock( ubic.gemma.persistence.service.common.auditAndSecurity.curation.AnnotationSetService.class );
        }

        @Bean
        public ubic.gemma.persistence.service.common.auditAndSecurity.curation.TicketService ticketService() {
            return mock( ubic.gemma.persistence.service.common.auditAndSecurity.curation.TicketService.class );
        }

        @Bean
        public ubic.gemma.core.security.authentication.UserManager userManager() {
            return mock( ubic.gemma.core.security.authentication.UserManager.class );
        }

        @Bean
        public ExpressionExperimentReadService expressionExperimentReadService() {
            return mock( ExpressionExperimentReadService.class );
        }

        @Bean
        public ExpressionExperimentWriteService expressionExperimentWriteService() {
            return mock( ExpressionExperimentWriteService.class );
        }

        @Bean
        public ExpressionExperimentSubSetReadService expressionExperimentSubSetReadService() {
            return mock( ExpressionExperimentSubSetReadService.class );
        }

        @Bean
        public ExpressionExperimentDataVectorService expressionExperimentDataVectorService(
                ExpressionExperimentDao expressionExperimentDao,
                BioAssayDimensionService bioAssayDimensionService,
                QuantitationTypeService quantitationTypeService ) {
            return new ExpressionExperimentDataVectorServiceImpl( expressionExperimentDao,
                    bioAssayDimensionService, quantitationTypeService );
        }

        @Bean
        public AuditEventService auditEventService() {
            return mock( AuditEventService.class );
        }

        @Bean
        public BioAssayDimensionService bioAssayDimensionService() {
            return mock( BioAssayDimensionService.class );
        }

        @Bean
        public DifferentialExpressionAnalysisService differentialExpressionAnalysisService() {
            return mock( DifferentialExpressionAnalysisService.class );
        }

        @Bean
        public DifferentialExpressionAnalyzerService differentialExpressionAnalyzerService() {
            return mock( DifferentialExpressionAnalyzerService.class );
        }

        @Bean
        public ExpressionExperimentSetService expressionExperimentSetService() {
            return mock( ExpressionExperimentSetService.class );
        }

        @Bean
        public ExpressionExperimentFilterRewriteHelperService expressionExperimentFilterInferenceHelperService() {
            return mock( ExpressionExperimentFilterRewriteHelperService.class );
        }

        @Bean
        public ExpressionExperimentSubSetService expressionExperimentSubSetService() {
            return mock( ExpressionExperimentSubSetService.class );
        }

        @Bean
        public ExperimentalFactorService experimentalFactorService() {
            return mock( ExperimentalFactorService.class );
        }

        @Bean
        public ExperimentalDesignService experimentalDesignService() {
            return mock( ExperimentalDesignService.class );
        }

        @Bean
        public FactorValueService factorValueService() {
            return mock( FactorValueService.class );
        }

        @Bean
        public OntologyService ontologyService() {
            return mock( OntologyService.class );
        }

        @Bean
        public ubic.gemma.persistence.service.common.description.PublicationAssociationService publicationAssociationService() {
            return mock( ubic.gemma.persistence.service.common.description.PublicationAssociationService.class );
        }

        @Bean
        public PrincipalComponentAnalysisService principalComponentAnalysisService() {
            return mock( PrincipalComponentAnalysisService.class );
        }

        @Bean
        public QuantitationTypeService quantitationTypeService() {
            return mock( QuantitationTypeService.class );
        }

        @Bean
        public SearchService searchService() {
            return mock( SearchService.class );
        }

        @Bean
        public SecurityService securityService() {
            return mock( SecurityService.class );
        }

        @Bean
        public SVDService svdService() {
            return mock( SVDService.class );
        }

        @Bean
        public BioMaterialService bioMaterialService() {
            return mock();
        }

        @Bean
        public SampleCoexpressionAnalysisService sampleCoexpressionAnalysisService() {
            return mock( SampleCoexpressionAnalysisService.class );
        }

        @Bean
        public BlacklistedEntityService blacklistedEntityService() {
            return mock( BlacklistedEntityService.class );
        }

        @Bean
        public AccessDecisionManager accessDecisionManager() {
            return mock( AccessDecisionManager.class );
        }

        @Bean
        public CharacteristicService characteristicService() {
            return mock();
        }

        @Bean
        public AuditTrailService auditTrailService() {
            return mock();
        }

        @Bean
        public UnitDao unitDao() {
            return mock();
        }

        @Bean
        public ubic.gemma.persistence.service.maintenance.TableMaintenanceUtil tableMaintenanceUtil() {
            return mock( ubic.gemma.persistence.service.maintenance.TableMaintenanceUtil.class );
        }
    }

    @Autowired
    private ExpressionExperimentService svc;

    @Autowired
    private BioAssayDimensionService bioAssayDimensionService;

    @Autowired
    private QuantitationTypeService quantitationTypeService;

    @Autowired
    private ExpressionExperimentDao eeDao;

    @Autowired
    private DifferentialExpressionAnalysisService deaService;

    @Autowired
    private DifferentialExpressionAnalyzerService analyzerService;

    @Autowired
    private ExperimentalFactorService experimentalFactorService;

    @Autowired
    private FactorValueService factorValueService;

    @Autowired
    private BioMaterialService bioMaterialService;

    @Autowired
    private UnitDao unitDao;

    /**
     * The subset source {@code previewDesignChange} actually reads. It delegates through
     * {@code getSubSetsWithBioAssays}, NOT through {@code eeDao.getSubSets} — stubbing the latter leaves this
     * one returning an empty list, which is why the stale-anchor case looked undetectable and sat
     * {@code @Disabled} as a "pre-existing failure".
     */
    @Autowired
    private ExpressionExperimentSubSetReadService subSetReadService;

    @Autowired
    private ubic.gemma.persistence.service.maintenance.TableMaintenanceUtil tableMaintenanceUtil;

    @Autowired
    private ExpressionExperimentReadService readService;

    @Autowired
    private org.hibernate.SessionFactory sessionFactory;

    @BeforeEach
    public void setupMocks() {
        when( eeDao.getElementClass() ).thenAnswer( a -> ExpressionExperiment.class );
        // commitCuration flushes before rebuilding EE2C; the mocked factory hands back no session otherwise.
        when( sessionFactory.getCurrentSession() ).thenReturn( mock( org.hibernate.Session.class ) );
    }

    @AfterEach
    public void resetMocks() {
        reset( bioAssayDimensionService, quantitationTypeService, eeDao, tableMaintenanceUtil, readService,
                sessionFactory );
    }

    @Test
    public void testExpressionExperimentFindAll() {

        svc = new ExpressionExperimentServiceImpl( eeDao );

        User nobody = User.Factory.newInstance( "foo" );

        ExpressionExperiment ee = ExpressionExperiment.Factory.newInstance();
        ee.setDescription( "From test" );
        ee.setName( "Test experiment" );
        ee.setOwner( nobody );

        ArrayDesign ad1 = ArrayDesign.Factory.newInstance();
        ad1.setShortName( "foo" );
        ArrayDesign ad2 = ArrayDesign.Factory.newInstance();
        ad2.setShortName( "bar" );

        for ( long i = 0; i < 10; i++ ) {
            BioAssay ba = BioAssay.Factory.newInstance();
            ba.setId( i + 1 );
            if ( i % 2 == 0 ) {
                ba.setArrayDesignUsed( ad1 );
            } else {
                ba.setArrayDesignUsed( ad2 );
            }
            ee.getBioAssays().add( ba );
        }

        Collection<ExpressionExperiment> c = new HashSet<>();
        ExpressionExperiment numberTwelve = ExpressionExperiment.Factory.newInstance();
        numberTwelve.setId( 12L );

        c.add( numberTwelve );
        c.add( ExpressionExperiment.Factory.newInstance() );
        c.add( ExpressionExperiment.Factory.newInstance() );

        Collection<ExpressionExperiment> cJustTwelve = new HashSet<>();
        cJustTwelve.add( numberTwelve );

        when( eeDao.loadAll() ).thenReturn( c );
        assertThat( svc.loadAll() ).isEqualTo( c );
        verify( eeDao ).loadAll();
    }

    @Test
    public void testReplaceAllRawDataVectors() {
        ExpressionExperiment ee = new ExpressionExperiment();
        ee.setId( 1L );
        when( eeDao.load( 1L ) ).thenReturn( ee );
        QuantitationType qt = new QuantitationType();
        qt.setIsPreferred( true );
        BioAssayDimension bad = new BioAssayDimension();
        bad.setBioAssays( Collections.singletonList( new BioAssay() ) );
        ArrayDesign ad = new ArrayDesign();
        when( bioAssayDimensionService.findOrCreate( bad ) ).thenReturn( bad );
        when( quantitationTypeService.create( qt, RawExpressionDataVector.class ) ).thenReturn( qt );
        Set<RawExpressionDataVector> vectors = createRawVectors( ee, qt, bad, ad );
        svc.replaceAllRawDataVectors( ee, vectors );
        verify( bioAssayDimensionService ).findOrCreate( bad );
        verify( quantitationTypeService ).create( qt, RawExpressionDataVector.class );
        verify( eeDao ).addRawDataVectors( ee, qt, vectors );
    }

    @Test
    public void testReplaceAllRawDataVectorsWithMoreThanOnePreferredQt() {
        ExpressionExperiment ee = new ExpressionExperiment();
        ee.setId( 1L );
        when( eeDao.load( 1L ) ).thenReturn( ee );
        QuantitationType qt1 = new QuantitationType();
        qt1.setName( "qt1" );
        qt1.setIsPreferred( true );
        QuantitationType qt2 = new QuantitationType();
        qt2.setName( "qt2" );
        qt2.setIsPreferred( true );
        BioAssayDimension bad = new BioAssayDimension();
        ArrayDesign ad = new ArrayDesign();
        Set<RawExpressionDataVector> vectors = new HashSet<>();
        vectors.addAll( createRawVectors( ee, qt1, bad, ad ) );
        vectors.addAll( createRawVectors( ee, qt2, bad, ad ) );
        assertThatThrownBy( () -> svc.replaceAllRawDataVectors( ee, vectors ) )
                .isInstanceOf( IllegalArgumentException.class );
        verifyNoInteractions( eeDao );
    }

    private Set<RawExpressionDataVector> createRawVectors( ExpressionExperiment ee, QuantitationType qt, BioAssayDimension bad, ArrayDesign ad ) {
        Set<RawExpressionDataVector> vectors = new HashSet<>();
        for ( int i = 0; i < 10; i++ ) {
            RawExpressionDataVector v = new RawExpressionDataVector();
            v.setExpressionExperiment( ee );
            v.setQuantitationType( qt );
            v.setBioAssayDimension( bad );
            CompositeSequence cs = new CompositeSequence();
            cs.setName( "cs" + i );
            cs.setArrayDesign( ad );
            v.setDesignElement( cs );
            vectors.add( v );
        }
        return vectors;
    }

    // ============================================================================================
    // previewDesignChange() tests
    //
    // Fixture: one experiment with one categorical factor "treatment" (id=10) containing two FVs
    // (id=100 "control", id=101 "treated"), each with one Statement. Two biomaterials (id=1000 and
    // id=1001) each assigned to one of the factor values, surfaced via BioAssays. The mocked DAO
    // returns this fixture from reload(). Hibernate.initialize() calls inside the service are
    // no-ops on already-populated Java collections.
    // ============================================================================================

    private ExpressionExperiment fixture;
    private ExperimentalFactor treatmentFactor;
    private FactorValue controlFv;
    private FactorValue treatedFv;
    private BioMaterial bm1000;
    private BioMaterial bm1001;

    private void buildFixture() {
        // @After in this class only resets a subset of mocks; reset the ones we touch here to keep
        // stubs from leaking between preflight tests.
        reset( eeDao, deaService, analyzerService, subSetReadService );
        when( eeDao.getElementClass() ).thenAnswer( a -> ExpressionExperiment.class );

        fixture = new ExpressionExperiment();
        fixture.setId( 1L );
        fixture.setShortName( "GSE0001" );

        ExperimentalDesign ed = new ExperimentalDesign();
        ed.setId( 5L );
        fixture.setExperimentalDesign( ed );

        treatmentFactor = new ExperimentalFactor();
        treatmentFactor.setId( 10L );
        treatmentFactor.setName( "treatment" );
        treatmentFactor.setType( FactorType.CATEGORICAL );
        ed.getExperimentalFactors().add( treatmentFactor );

        controlFv = makeFv( 100L, treatmentFactor, 1000L, "treatment", "control" );
        treatedFv = makeFv( 101L, treatmentFactor, 1001L, "treatment", "treated" );

        bm1000 = makeBm( 1000L, "sample-A", controlFv );
        bm1001 = makeBm( 1001L, "sample-B", treatedFv );

        BioAssay ba1 = BioAssay.Factory.newInstance();
        ba1.setId( 200L );
        ba1.setSampleUsed( bm1000 );
        BioAssay ba2 = BioAssay.Factory.newInstance();
        ba2.setId( 201L );
        ba2.setSampleUsed( bm1001 );
        fixture.getBioAssays().add( ba1 );
        fixture.getBioAssays().add( ba2 );

        when( eeDao.reload( fixture ) ).thenReturn( fixture );
        when( eeDao.getSubSets( fixture ) ).thenReturn( Collections.emptyList() );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.emptyList() );
    }

    private FactorValue makeFv( long id, ExperimentalFactor parent, long statementId, String category, String subject ) {
        FactorValue fv = new FactorValue();
        fv.setId( id );
        fv.setExperimentalFactor( parent );
        Statement s = new Statement();
        s.setId( statementId );
        s.setCategory( category );
        s.setSubject( subject );
        fv.getCharacteristics().add( s );
        parent.getFactorValues().add( fv );
        return fv;
    }

    private BioMaterial makeBm( long id, String name, FactorValue... assignedFvs ) {
        BioMaterial bm = BioMaterial.Factory.newInstance();
        bm.setId( id );
        bm.setName( name );
        for ( FactorValue fv : assignedFvs ) {
            bm.getFactorValues().add( fv );
        }
        return bm;
    }

    /** Build a proposed design VO that mirrors the current fixture. Starting point for diff-test mutations. */
    private ExperimentalDesignValueObject mirrorProposal() {
        return new ExperimentalDesignValueObject( fixture.getExperimentalDesign(), fixture.getBioAssays() );
    }

    @Test
    public void testPreviewNoChange() {
        buildFixture();
        DesignPreflightReport report = svc.previewDesignChange( fixture, mirrorProposal() );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getFactorsToDelete() ).isEmpty();
        assertThat( report.getFactorValuesToDelete() ).isEmpty();
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).isEmpty();
        assertThat( report.getSummary().getBiomaterialsWithChangedAssignments() ).isZero();
    }

    @Test
    public void testPreviewDeletingAFactorValueFlagsDependentAnalyses() {
        buildFixture();
        DifferentialExpressionAnalysis dea = new DifferentialExpressionAnalysis();
        dea.setId( 9001L );
        dea.setName( "treatment effect" );
        testsFactor( dea, treatmentFactor );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.singletonList( dea ) );

        // remove controlFv from the proposal, AND remove its id from bm1000's assignment
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).getValues()
                .removeIf( v -> v.getId() != null && v.getId() == 100L );
        proposal.getBioMaterialAssignments().stream()
                .filter( a -> a.getBioMaterialId().equals( 1000L ) )
                .forEach( a -> a.setFactorValueIds( new ArrayList<>() ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getFactorValuesToDelete() ).hasSize( 1 );
        assertThat( report.getFactorValuesToDelete().get( 0 ).getId() ).isEqualTo( 100L );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).hasSize( 1 );
        assertThat( report.getDifferentialExpressionAnalysesToDelete().get( 0 ).getId() ).isEqualTo( 9001L );
    }

    @Test
    public void testPreviewDeletingAFactorCascadesToItsValuesAndAnalyses() {
        buildFixture();
        DifferentialExpressionAnalysis dea = new DifferentialExpressionAnalysis();
        dea.setId( 9001L );
        testsFactor( dea, treatmentFactor );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.singletonList( dea ) );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().clear();
        proposal.getBioMaterialAssignments().forEach( a -> a.setFactorValueIds( new ArrayList<>() ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getFactorsToDelete() ).hasSize( 1 );
        assertThat( report.getFactorValuesToDelete() ).hasSize( 2 );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).hasSize( 1 );
    }

    @Test
    public void testPreviewReassigningBiomaterialFlagsAnalyses() {
        buildFixture();
        DifferentialExpressionAnalysis dea = new DifferentialExpressionAnalysis();
        dea.setId( 9001L );
        testsFactor( dea, treatmentFactor );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.singletonList( dea ) );

        // No FVs deleted, no factors changed; only bm1000 switches from controlFv (100) to treatedFv (101)
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getBioMaterialAssignments().stream()
                .filter( a -> a.getBioMaterialId().equals( 1000L ) )
                .forEach( a -> a.setFactorValueIds( Collections.singletonList( 101L ) ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getFactorValuesToDelete() ).isEmpty();
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).hasSize( 1 );
        assertThat( report.getSummary().getBiomaterialsWithChangedAssignments() ).isEqualTo( 1 );
    }

    @Test
    public void testPreviewAddingNewFvFlagsAnalysesOnTheParentFactor() {
        buildFixture();
        DifferentialExpressionAnalysis dea = new DifferentialExpressionAnalysis();
        dea.setId( 9001L );
        testsFactor( dea, treatmentFactor );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.singletonList( dea ) );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject newFv = new FactorValueBasicValueObject();
        newFv.setId( null );
        newFv.setCharacteristics( Collections.emptyList() );
        newFv.setStatements( Collections.emptyList() );
        proposal.getExperimentalFactors().get( 0 ).getValues().add( newFv );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getSummary().getFactorValuesToCreate() ).isEqualTo( 1 );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).hasSize( 1 );
    }

    /**
     * 🛑 A biomaterial bound to a factor value the commit CREATES cannot be seen in the design payload at all: an
     * assignment carries factor value ids, and a new factor value has none until the first apply pass makes it.
     * Those bindings ride in the {@link DesignCommitPlan} and are attached by a second pass, so a preflight that
     * ignores the plan reports zero changed biomaterials for a create whose bindings do land — measured on
     * GSE35977, where the preflight said 0 and the write bound 168 of 168 (cab, 2026-09-10).
     */
    @Test
    public void testPreviewCountsBiomaterialsBoundToAFactorValueTheCommitCreates() {
        buildFixture();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject newFv = new FactorValueBasicValueObject();
        newFv.setId( null );
        newFv.setCharacteristics( Collections.emptyList() );
        newFv.setStatements( Collections.emptyList() );
        proposal.getExperimentalFactors().get( 0 ).getValues().add( newFv );

        DesignCommitPlan plan = new DesignCommitPlan();
        plan.getPendingAssignments().add( new DesignCommitPlan.PendingAssignment( "fv-new",
                new HashSet<>( Arrays.asList( 1000L, 1001L ) ) ) );

        // The payload on its own cannot express the binding, so the two-argument form must report none.
        assertThat( svc.previewDesignChange( fixture, proposal ).getSummary()
                .getBiomaterialsWithChangedAssignments() ).isZero();

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal, plan );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getSummary().getBiomaterialsWithChangedAssignments() ).isEqualTo( 2 );
    }

    /**
     * A biomaterial that both loses a factor value in the payload and gains a deferred one from the plan is ONE
     * changed biomaterial. Counting the two apply passes separately instead reported 240 changed biomaterials for
     * GSE19804, an experiment with 120 samples (cab, 2026-09-10).
     */
    @Test
    public void testPreviewCountsABiomaterialOnceWhenItBothLosesAndGainsAFactorValue() {
        buildFixture();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject newFv = new FactorValueBasicValueObject();
        newFv.setId( null );
        newFv.setCharacteristics( Collections.emptyList() );
        newFv.setStatements( Collections.emptyList() );
        proposal.getExperimentalFactors().get( 0 ).getValues().add( newFv );
        // bm1000 gives up factor value 100 here, and the plan re-binds that same biomaterial below.
        proposal.getBioMaterialAssignments().stream()
                .filter( a -> a.getBioMaterialId().equals( 1000L ) )
                .forEach( a -> a.setFactorValueIds( new ArrayList<>() ) );

        DesignCommitPlan plan = new DesignCommitPlan();
        plan.getPendingAssignments().add( new DesignCommitPlan.PendingAssignment( "fv-new",
                new HashSet<>( Collections.singletonList( 1000L ) ) ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal, plan );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getSummary().getBiomaterialsWithChangedAssignments() ).isEqualTo( 1 );
    }

    /**
     * The plan may name a biomaterial that is not part of this experiment. {@code buildAssignmentPass} binds
     * nothing for such a biomaterial, so the prediction must not count it either.
     */
    @Test
    public void testPreviewIgnoresADeferredBindingForAForeignBiomaterial() {
        buildFixture();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject newFv = new FactorValueBasicValueObject();
        newFv.setId( null );
        newFv.setCharacteristics( Collections.emptyList() );
        newFv.setStatements( Collections.emptyList() );
        proposal.getExperimentalFactors().get( 0 ).getValues().add( newFv );

        DesignCommitPlan plan = new DesignCommitPlan();
        plan.getPendingAssignments().add( new DesignCommitPlan.PendingAssignment( "fv-new",
                new HashSet<>( Arrays.asList( 1000L, 999999L ) ) ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal, plan );
        assertThat( report.getSummary().getBiomaterialsWithChangedAssignments() ).isEqualTo( 1 );
    }

    @Test
    public void testPreviewEditingStatementOnKeptFvDoesNotFlagAnalyses() {
        buildFixture();
        DifferentialExpressionAnalysis dea = new DifferentialExpressionAnalysis();
        dea.setId( 9001L );
        testsFactor( dea, treatmentFactor );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.singletonList( dea ) );

        // rename "control" -> "vehicle" on the kept FV; nothing structural changes
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).getValues().stream()
                .filter( v -> v.getId().equals( 100L ) )
                .findFirst()
                .ifPresent( v -> v.getStatements().get( 0 ).setSubject( "vehicle" ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).isEmpty();
    }

    /**
     * A re-term of a kept factor value is a change the report has to be able to state. It moves no structural
     * counter — same factor, same factor value, same samples — and before 2026-08-28 the whole class of edit
     * preflighted as {@code {created: 0, updated: 0, deleted: 0, unchanged: 1}}, which reads as "nothing to do"
     * for an edit the commit applies (cab on GSE49354.1 · FV 213751 · 2026-08-27).
     */
    @Test
    public void testPreviewReportsAReTermOfAKeptFactorValue() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 100L ).getStatements().get( 0 ).setSubjectUri( "http://purl.obolibrary.org/obo/UBERON_8600023" );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getFactorValuesToUpdate() ).extracting( DesignPreflightReport.EntityRef::getId )
                .containsExactly( 100L );
        assertThat( report.getSummary().getFactorValuesToUpdate() ).isEqualTo( 1 );
        assertThat( report.getSummary().getFactorsToUpdate() ).isZero();
        // The edit relabels; it must not be reported as structural, or it would cascade the analyses.
        assertThat( report.getSummary().getFactorValuesToCreate() ).isZero();
        assertThat( report.getSummary().getFactorValuesToDelete() ).isZero();
        assertThat( report.getSummary().getBiomaterialsWithChangedAssignments() ).isZero();
    }

    /**
     * The factor half of the same gap: renaming a kept factor touches no factor value at all.
     */
    @Test
    public void testPreviewReportsARenameOfAKeptFactor() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).setName( "treatment (renamed)" );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getFactorsToUpdate() ).extracting( DesignPreflightReport.EntityRef::getId )
                .containsExactly( 10L );
        assertThat( report.getSummary().getFactorsToUpdate() ).isEqualTo( 1 );
        assertThat( report.getSummary().getFactorValuesToUpdate() ).isZero();
    }

    /**
     * 🛑 A design round-trip must not perform the parked term-URI migration.
     * <p>
     * The API serves canonical URIs, so a client that edits nothing still proposes the canonical form
     * of every retired URI it was shown. Two things went wrong with that: the diff compared the
     * canonical proposal against the raw entity and called it an edit — cab saw a constant surplus of
     * +1 or +2 `updated` on 8 datasets, none of it theirs — and committing wrote the canonical value
     * onto the row, performing {@code scripts/sql/term_uri_migration.sql} one statement at a time on
     * whatever rode along with an unrelated edit.
     * <p>
     * The fixture uses a pair the shim carries: stored {@code CLO_0007365} "LNCAP cell" is served as
     * {@code CLO_0037116} "LNCaP cell".
     */
    @Test
    public void testARoundTripDoesNotMigrateARetiredTermUri() {
        buildFixture();
        Statement stored = controlFv.getCharacteristics().iterator().next();
        stored.setSubject( "LNCAP cell" );
        stored.setSubjectUri( "http://purl.obolibrary.org/obo/CLO_0007365" );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        assertThat( proposalFv( proposal, 100L ).getStatements() )
                .withFailMessage( "the proposal must carry the canonical URI, or this test proves nothing" )
                .anySatisfy( sv -> assertThat( sv.getSubjectUri() )
                        .isEqualTo( "http://purl.obolibrary.org/obo/CLO_0037116" ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getFactorValuesToUpdate() ).isEmpty();
        assertThat( report.getSummary().getFactorValuesToUpdate() ).isZero();

        assertThat( svc.applyDesignChange( fixture, mirrorProposal() ).isApplied() )
                .withFailMessage( "echoing the served design must not emit a design-change event" )
                .isFalse();
        assertThat( stored.getSubjectUri() )
                .withFailMessage( "the migration is parked; a design commit must not run it row by row" )
                .isEqualTo( "http://purl.obolibrary.org/obo/CLO_0007365" );
        assertThat( stored.getSubject() ).isEqualTo( "LNCAP cell" );
    }

    /**
     * The other half of the rule: a proposal that changes nothing reports nothing. Without this the two counters
     * above could be satisfied by a report that calls every design edited.
     */
    @Test
    public void testPreviewReportsNoUpdatesWhenNothingIsEdited() {
        buildFixture();
        DesignPreflightReport report = svc.previewDesignChange( fixture, mirrorProposal() );

        assertThat( report.getFactorsToUpdate() ).isEmpty();
        assertThat( report.getFactorValuesToUpdate() ).isEmpty();
        assertThat( report.getSummary().getFactorsToUpdate() ).isZero();
        assertThat( report.getSummary().getFactorValuesToUpdate() ).isZero();
    }

    /**
     * 🛑 The shape an HTTP client actually round-trips. {@code AbstractFactorValueValueObjectSerializer} writes a
     * statement into {@code statements} only when it has an object, so a plain {@code treatment: control} comes
     * back to the client under {@code characteristics} with {@code statements: []}. Echoing that back is not an
     * edit — the characteristic claims the same row by id and rewrites the same subject — and reading the
     * statements list alone made it look like a deletion of every such row on every full-design PUT.
     */
    @Test
    public void testPreviewDoesNotReportAnEchoOfTheSerializedProjection() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject pv = proposalFv( proposal, 100L );
        assertThat( pv.getCharacteristics() ).extracting( CharacteristicValueObject::getId )
                .withFailMessage( "the fixture must carry the statement's id on the characteristic projection, "
                        + "or this test cannot tell an echo from a deletion" )
                .containsExactly( 1000L );
        pv.setStatements( Collections.emptyList() );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getFactorValuesToUpdate() ).isEmpty();
        assertThat( svc.applyDesignChange( fixture, proposal ).isApplied() )
                .withFailMessage( "echoing the serialized design must not emit a design-change event" )
                .isFalse();
    }

    @Test
    public void testPreviewBlocksUnknownFactorId() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        ExperimentalDesignValueObject.ExperimentalFactorEntry bogus = new ExperimentalDesignValueObject.ExperimentalFactorEntry();
        bogus.setId( 99999L );
        bogus.setType( "categorical" );
        proposal.getExperimentalFactors().add( bogus );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).extracting( DesignPreflightReport.Blocker::getType )
                .contains( "UNKNOWN_FACTOR_ID" );
    }

    @Test
    public void testPreviewBlocksUnknownFactorValueId() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject bogus = new FactorValueBasicValueObject();
        bogus.setId( 88888L );
        bogus.setCharacteristics( Collections.emptyList() );
        bogus.setStatements( Collections.emptyList() );
        proposal.getExperimentalFactors().get( 0 ).getValues().add( bogus );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).extracting( DesignPreflightReport.Blocker::getType )
                .contains( "UNKNOWN_FACTOR_VALUE_ID" );
    }

    @Test
    public void testPreviewBlocksTypeChangeWhenFactorHasValues() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).setType( "continuous" );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).extracting( DesignPreflightReport.Blocker::getType )
                .contains( "FACTOR_TYPE_CHANGE_WITH_VALUES" );
    }

    @Test
    public void testPreviewBlocksAssignmentReferencingUnknownFv() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getBioMaterialAssignments().stream()
                .filter( a -> a.getBioMaterialId().equals( 1000L ) )
                .forEach( a -> a.setFactorValueIds( new ArrayList<>( Arrays.asList( 100L, 99999L ) ) ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).extracting( DesignPreflightReport.Blocker::getType )
                .contains( "ASSIGNMENT_REFERENCES_UNKNOWN_FV" );
    }

    @Test
    public void testPreviewBlocksUnknownBiomaterial() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        ExperimentalDesignValueObject.BioMaterialFactorValueAssignment ghost =
                new ExperimentalDesignValueObject.BioMaterialFactorValueAssignment( 77777L, "ghost", Collections.singletonList( 100L ) );
        proposal.getBioMaterialAssignments().add( ghost );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).extracting( DesignPreflightReport.Blocker::getType )
                .contains( "UNKNOWN_BIOMATERIAL_ID" );
    }

    // ============================================================================================
    // applyDesignChange() tests
    //
    // Coverage focus: idempotent no-op + blocker rejection. The mutation path itself is covered by
    // the previewDesignChange tests above (apply re-runs preview as its gate). These tests live in
    // the AOP-less impl test context, so the @AuditedConditional annotation does not fire here;
    // aspect-level coverage lives in AuditedAspectTest.
    // ============================================================================================

    @Test
    public void testApplyNoChangeIsIdempotentNoOp() {
        buildFixture();
        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, mirrorProposal() );
        assertThat( outcome ).isNotNull();
        assertThat( outcome.isApplied() ).isFalse();
        assertThat( outcome.getPreflightAtApply() ).isNotNull();
        assertThat( outcome.getPreflightAtApply().getBlockers() ).isEmpty();
        // No-op branch must not write any structural mutation.
        verify( experimentalFactorService, never() ).remove( any( ExperimentalFactor.class ) );
        verify( factorValueService, never() ).remove( any( FactorValue.class ) );
        verify( bioMaterialService, never() ).update( anyCollection() );
    }

    @Test
    public void testApplyRejectsBlockerWithIllegalArgumentException() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        // type change while factor has values is a hard blocker
        proposal.getExperimentalFactors().get( 0 ).setType( "continuous" );
        assertThatThrownBy( () -> svc.applyDesignChange( fixture, proposal ) )
                .isInstanceOf( IllegalArgumentException.class )
                .hasMessageContaining( "Cannot apply proposed design" );
    }

    /**
     * Setting only a factor value's baseline flag is a real change: it must NOT be short-circuited as a no-op, must
     * be written to the entity, and must be reflected in the rebuilt design returned by the apply. Regression guard
     * for the round-trip gap where isNoOpDesignApply ignored in-place kept-FV edits (baseline PUT accepted but the
     * flag never came back).
     */
    @Test
    public void testApplyBaselineOnlyChangeIsAppliedAndReflected() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 100L ).setBaseline( true );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        // entity mutated (the persist half of the round-trip)
        assertThat( controlFv.getIsBaseline() ).isTrue();
        // read half: constructing the design VO from the mutated entity surfaces the flag (the symptom was
        // "PUT accepts isBaseline but it doesn't come back"). getExperimentalDesignValueObject delegates to a
        // read service that is mocked in this AOP-less context, so we exercise the VO construction directly.
        assertThat( designFv( new ExperimentalDesignValueObject(
                fixture.getExperimentalDesign(), fixture.getBioAssays() ), 100L ).getBaseline() ).isTrue();
    }

    /**
     * Designating a baseline leaves its siblings alone. Clearing them used to make a second baseline impossible to
     * record — marking B silently unmarked A — so a dataset holding two experiments could never carry its two
     * reference levels. {@code null} still means "no change", so a client that omits the field is unaffected.
     * <p>
     * The one-reference-level requirement is real, but it belongs to ANALYSIS: {@code LinearModelAnalyzer} refuses
     * a multi-baseline factor unless a subset factor is configured.
     */
    @Test
    public void testApplyDesignatingBaselineLeavesSiblingAlone() {
        buildFixture();
        controlFv.setIsBaseline( true ); // pre-existing baseline on FV 100
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 100L ).setBaseline( null ); // client leaves the old baseline untouched
        proposalFv( proposal, 101L ).setBaseline( true ); // and designates a second one

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( treatedFv.getIsBaseline() ).isTrue();
        assertThat( controlFv.getIsBaseline() )
                .withFailMessage( "a sibling the payload did not mention must keep its flag" )
                .isTrue();
    }

    /**
     * Editing only a kept factor value's statement (no structural add/delete) is a real change: it must not be
     * short-circuited as a no-op, and the edit must reach the entity. Guards the statement half of the kept-FV
     * no-op gap.
     */
    @Test
    public void testApplyStatementOnlyEditIsAppliedAndReflected() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        // change the subject of FV 100's single statement
        proposalFv( proposal, 100L ).getStatements().get( 0 ).setSubject( "control-edited" );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() )
                .anySatisfy( s -> assertThat( s.getSubject() ).isEqualTo( "control-edited" ) );
    }

    /**
     * A factor MAY designate more than one baseline: a dataset holding two experiments has a reference level per
     * experiment, and a curator has to be able to record that. Curation does not block it — the constraint lives
     * where it bites, in {@code LinearModelAnalyzer}, which refuses to run such a factor as a single contrast
     * unless a subset factor is configured.
     */
    @Test
    public void testMultipleBaselinesInFactorIsAllowed() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 100L ).setBaseline( true );
        proposalFv( proposal, 101L ).setBaseline( true );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() )
                .noneSatisfy( b -> assertThat( b.getType() ).isEqualTo( "MULTIPLE_BASELINES" ) );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getIsBaseline() ).isTrue();
        assertThat( treatedFv.getIsBaseline() )
                .withFailMessage( "marking a second baseline must not silently unmark the first" )
                .isTrue();
    }

    // ============================================================================================
    // commitCuration() → EXPRESSION_EXPERIMENT2CHARACTERISTIC refresh
    //
    // The denormalized table used to move only on the nightly Quartz run, so an added annotation was
    // invisible in it for a day while a deleted one vanished at once (EE2C_CHARACTERISTIC_FKC is
    // ON DELETE CASCADE) — one all-or-none commit reading as a partial write. An applied commit now
    // refreshes the levels it touched, in its own transaction.
    //
    // The level matters, not just the call: the all-levels union costs 159 s on production's largest
    // single-cell experiment because of the cell-level branch, which no curation section can move.
    // ============================================================================================

    /** A tag add/remove reaches EE2C at the ExpressionExperiment level and at no other. */
    @Test
    public void testCommitCurationRefreshesEe2cAtTheExperimentLevelForATagChange() {
        buildFixture();
        Characteristic tag = Characteristic.Factory.newInstance();
        tag.setId( 99L );
        tag.setCategory( "organism part" );
        tag.setValue( "brain" );
        fixture.getCharacteristics().add( tag );
        when( eeDao.load( 1L ) ).thenReturn( fixture );

        CurationCommitRequest request = new CurationCommitRequest();
        request.setTagsPresent( true );
        request.setTagsToDelete( Collections.singletonList( 99L ) );

        CurationCommitResult result = svc.commitCuration( fixture, request, false );

        assertThat( result.getTagsDeleted() ).isEqualTo( 1 );
        verify( tableMaintenanceUtil ).updateExpressionExperiment2CharacteristicEntries( fixture, ExpressionExperiment.class );
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), eq( BioMaterial.class ) );
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), eq( ExperimentalDesign.class ) );
        // never the whole union: that is the 159 s case
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), isNull() );
    }

    /**
     * A tag delete that names nothing on the experiment is refused before anything writes, on the commit and on the
     * dry run. It used to be skipped: the commit answered 200 with a lower count while the other sections applied.
     */
    @Test
    public void testCommitCurationRefusesATagDeleteThatNamesNoTagOfTheExperiment() {
        buildFixture();
        Characteristic tag = Characteristic.Factory.newInstance();
        tag.setId( 99L );
        tag.setCategory( "organism part" );
        tag.setValue( "brain" );
        fixture.getCharacteristics().add( tag );
        when( eeDao.load( 1L ) ).thenReturn( fixture );

        CurationCommitRequest request = new CurationCommitRequest();
        request.setTagsPresent( true );
        request.setTagsToDelete( Arrays.asList( 99L, 12345L ) );
        // the mocks are shared across tests, so earlier tests' calls would otherwise satisfy or break never()
        clearInvocations( tableMaintenanceUtil );

        for ( boolean dryRun : new boolean[] { false, true } ) {
            org.assertj.core.api.Assertions.assertThatThrownBy( () -> svc.commitCuration( fixture, request, dryRun ) )
                    .isInstanceOf( UnknownDeletedIdsException.class )
                    .hasMessageContaining( "tags.deletedIds" )
                    .hasMessageContaining( "[12345]" );
        }
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), any() );
    }

    /** The same refusal for a sample characteristic that belongs to no sample of the experiment. */
    @Test
    public void testCommitCurationRefusesASampleCharacteristicDeleteThatNamesNothingOnTheExperiment() {
        buildFixture();
        Characteristic sampleChar = Characteristic.Factory.newInstance();
        sampleChar.setId( 555L );
        sampleChar.setCategory( "organism part" );
        sampleChar.setValue( "cortex" );
        bm1000.getCharacteristics().add( sampleChar );
        when( eeDao.load( 1L ) ).thenReturn( fixture );
        when( readService.thawBioAssays( fixture ) ).thenReturn( fixture );

        CurationCommitRequest request = new CurationCommitRequest();
        request.setSampleCharsPresent( true );
        request.setSampleCharsToDelete( Arrays.asList( 555L, 777L ) );
        // the mocks are shared across tests, and the EE2C test above removes this same characteristic
        clearInvocations( bioMaterialService );

        org.assertj.core.api.Assertions.assertThatThrownBy( () -> svc.commitCuration( fixture, request, false ) )
                .isInstanceOf( UnknownDeletedIdsException.class )
                .hasMessageContaining( "sampleCharacteristics.deletedIds" )
                .hasMessageContaining( "[777]" );
        verify( bioMaterialService, never() ).removeAnnotation( any(), any(), any(), any() );
    }

    /** A per-sample characteristic change reaches EE2C at the BioMaterial level and at no other. */
    @Test
    public void testCommitCurationRefreshesEe2cAtTheBioMaterialLevelForASampleCharacteristicChange() {
        buildFixture();
        Characteristic sampleChar = Characteristic.Factory.newInstance();
        sampleChar.setId( 555L );
        sampleChar.setCategory( "organism part" );
        sampleChar.setValue( "cortex" );
        bm1000.getCharacteristics().add( sampleChar );
        when( eeDao.load( 1L ) ).thenReturn( fixture );
        when( readService.thawBioAssays( fixture ) ).thenReturn( fixture );
        when( bioMaterialService.removeAnnotation( fixture, bm1000, 555L, null ) ).thenReturn( sampleChar );

        CurationCommitRequest request = new CurationCommitRequest();
        request.setSampleCharsPresent( true );
        request.setSampleCharsToDelete( Collections.singletonList( 555L ) );

        CurationCommitResult result = svc.commitCuration( fixture, request, false );

        assertThat( result.getSampleCharsDeleted() ).isEqualTo( 1 );
        verify( tableMaintenanceUtil ).updateExpressionExperiment2CharacteristicEntries( fixture, BioMaterial.class );
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), eq( ExpressionExperiment.class ) );
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), eq( ExperimentalDesign.class ) );
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), isNull() );
    }

    /** Re-terming a statement on a kept factor value reaches EE2C at the ExperimentalDesign level. */
    @Test
    public void testCommitCurationRefreshesEe2cAtTheDesignLevelForAStatementReTerm() {
        buildFixture();
        when( eeDao.load( 1L ) ).thenReturn( fixture );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 100L ).getStatements().get( 0 ).setSubject( "control-edited" );

        CurationCommitRequest request = new CurationCommitRequest();
        request.setDesignPresent( true );
        request.setProposedDesign( proposal );

        CurationCommitResult result = svc.commitCuration( fixture, request, false );

        assertThat( result.getDesignUpdated() ).isGreaterThan( 0 );
        verify( tableMaintenanceUtil ).updateExpressionExperiment2CharacteristicEntries( fixture, ExperimentalDesign.class );
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), eq( ExpressionExperiment.class ) );
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), eq( BioMaterial.class ) );
        verify( tableMaintenanceUtil, never() ).updateExpressionExperiment2CharacteristicEntries( any(), isNull() );
    }

    /**
     * A preflight computes the same tallies without writing, so it must not rebuild EE2C either — the
     * rebuild would publish annotations the dry run did not apply.
     */
    @Test
    public void testCommitCurationDryRunRefreshesNothing() {
        buildFixture();
        Characteristic tag = Characteristic.Factory.newInstance();
        tag.setId( 99L );
        tag.setCategory( "organism part" );
        tag.setValue( "brain" );
        fixture.getCharacteristics().add( tag );
        when( eeDao.load( 1L ) ).thenReturn( fixture );

        CurationCommitRequest request = new CurationCommitRequest();
        request.setTagsPresent( true );
        request.setTagsToDelete( Collections.singletonList( 99L ) );

        CurationCommitResult result = svc.commitCuration( fixture, request, true );

        assertThat( result.getTagsDeleted() ).isEqualTo( 1 );
        verifyNoInteractions( tableMaintenanceUtil );
    }

    /** A commit whose sections all matched what was already stored pays for no rebuild. */
    @Test
    public void testCommitCurationWithNoChangeRefreshesNothing() {
        buildFixture();
        when( eeDao.load( 1L ) ).thenReturn( fixture );

        CurationCommitRequest request = new CurationCommitRequest();
        request.setTagsPresent( true );
        request.setTagsUnchanged( 3 );
        request.setDesignPresent( true );
        request.setProposedDesign( mirrorProposal() );

        CurationCommitResult result = svc.commitCuration( fixture, request, false );

        assertThat( result.getTagsCreated() ).isZero();
        assertThat( result.getTagsDeleted() ).isZero();
        assertThat( result.getDesignUpdated() ).isZero();
        verifyNoInteractions( tableMaintenanceUtil );
    }

    // ============================================================================================
    // Compound statements survive the wire round-trip (gembro, 2026-09-03).
    //
    // A statement with two objects does not reach a client as one entry: AbstractFactorValueValueObjectSerializer
    // splits it into TWO entries in statements[] sharing one id, the second carrying the second clause under the
    // generic predicate/object keys. That is the settled wire contract (#814). What was missing was the inverse
    // on the way in — both entries claimed the same row and each wrote the second* slots as null, so a GET
    // followed by an unedited PUT flattened the statement. 9,031 statements on prod carry a second object.
    // ============================================================================================

    /** Give FV 100's statement two objects, the shape the flattening exists for. */
    private Statement makeControlStatementCompound() {
        Statement s = controlFv.getCharacteristics().iterator().next();
        s.setPredicate( "has dose" );
        s.setObject( "10 mg" );
        s.setSecondPredicate( "has duration" );
        s.setSecondObject( "12 weeks" );
        return s;
    }

    /**
     * Rewrite one factor value's statements the way the serializer puts them on the wire: a compound statement
     * becomes two entries sharing the statement id, neither carrying the second* fields.
     */
    private static void flattenStatementsAsSerializerDoes( FactorValueBasicValueObject pv ) {
        List<StatementValueObject> flattened = new ArrayList<>();
        for ( StatementValueObject svo : pv.getStatements() ) {
            StatementValueObject first = new StatementValueObject();
            first.setId( svo.getId() );
            first.setCategory( svo.getCategory() );
            first.setCategoryUri( svo.getCategoryUri() );
            first.setSubject( svo.getSubject() );
            first.setSubjectUri( svo.getSubjectUri() );
            first.setPredicate( svo.getPredicate() );
            first.setPredicateUri( svo.getPredicateUri() );
            first.setObject( svo.getObject() );
            first.setObjectUri( svo.getObjectUri() );
            flattened.add( first );
            if ( svo.getSecondObject() == null ) {
                continue;
            }
            StatementValueObject second = new StatementValueObject();
            second.setId( svo.getId() );
            second.setCategory( svo.getCategory() );
            second.setCategoryUri( svo.getCategoryUri() );
            second.setSubject( svo.getSubject() );
            second.setSubjectUri( svo.getSubjectUri() );
            second.setPredicate( svo.getSecondPredicate() );
            second.setPredicateUri( svo.getSecondPredicateUri() );
            second.setObject( svo.getSecondObject() );
            second.setObjectUri( svo.getSecondObjectUri() );
            flattened.add( second );
        }
        pv.setStatements( flattened );
    }

    /**
     * The curator edits the subject and nothing else. The second clause is not theirs to lose: it rode in on the
     * second wire entry, which carries it under the generic object keys, and the write has to put it back where
     * it came from.
     */
    @Test
    public void testApplyEditingAFlattenedStatementKeepsItsSecondObject() {
        buildFixture();
        Statement stored = makeControlStatementCompound();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject pv = proposalFv( proposal, 100L );
        flattenStatementsAsSerializerDoes( pv );
        assertThat( pv.getStatements() ).hasSize( 2 ); // the shape under test: two entries, one id
        pv.getStatements().forEach( svo -> svo.setSubject( "vehicle" ) );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).hasSize( 1 );
        assertThat( stored.getSubject() ).isEqualTo( "vehicle" );
        assertThat( stored.getPredicate() ).isEqualTo( "has dose" );
        assertThat( stored.getObject() ).isEqualTo( "10 mg" );
        assertThat( stored.getSecondPredicate() ).isEqualTo( "has duration" );
        assertThat( stored.getSecondObject() ).isEqualTo( "12 weeks" );
    }

    /**
     * And the echo is a no-op: before the halves were re-joined, one entry became two content keys neither of
     * which matched the stored statement, so an unedited round-trip counted as an edit on every compound
     * statement in the design.
     */
    @Test
    public void testPreviewEchoingTheWireFormIsNotAnEdit() {
        buildFixture();
        makeControlStatementCompound();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        flattenStatementsAsSerializerDoes( proposalFv( proposal, 100L ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getSummary().getFactorValuesToUpdate() ).isZero();
    }

    /** A statement holds two objects and no more, so a third entry for one id is refused rather than dropped. */
    @Test
    public void testPreviewRefusesAThirdEntryForOneStatementId() {
        buildFixture();
        makeControlStatementCompound();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject pv = proposalFv( proposal, 100L );
        flattenStatementsAsSerializerDoes( pv );
        StatementValueObject extra = new StatementValueObject();
        extra.setId( pv.getStatements().get( 0 ).getId() );
        extra.setCategory( "treatment" );
        extra.setSubject( "control" );
        extra.setPredicate( "has route" );
        extra.setObject( "oral" );
        pv.getStatements().add( extra );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() )
                .extracting( DesignPreflightReport.Blocker::getType )
                .contains( "STATEMENT_ID_REPEATED" );
    }

    /** Half a first pair is refused on the design routes, which take the value objects directly. */
    @Test
    public void testPreviewRefusesAPredicateWithoutAnObject() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        StatementValueObject ps = proposalFv( proposal, 100L ).getStatements().get( 0 );
        ps.setPredicate( "has role" );
        ps.setObject( null );
        ps.setObjectUri( null );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() )
                .extracting( DesignPreflightReport.Blocker::getType )
                .containsExactly( "STATEMENT_HALF_PAIR" );
    }

    /** And half a second pair, which only PUT /curation refused before. */
    @Test
    public void testPreviewRefusesASecondPredicateWithoutASecondObject() {
        buildFixture();
        makeControlStatementCompound();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        StatementValueObject ps = proposalFv( proposal, 100L ).getStatements().get( 0 );
        ps.setSecondObject( null );
        ps.setSecondObjectUri( null );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() )
                .extracting( DesignPreflightReport.Blocker::getType )
                .containsExactly( "STATEMENT_HALF_PAIR" );
    }

    /**
     * A free-text value longer than {@code FACTOR_VALUE.VALUE} is refused by the preflight rather than by the
     * flush. On experiment 38401 the curation UI sent back Gemma's own statement summary as the free-text label
     * — 318 characters on 7 of that design's 18 factor values — and the apply wrote it through, so MySQL
     * answered {@code Data too long for column 'VALUE'} and the curator got a 500 on a commit the UI had
     * already shown as applied.
     */
    @Test
    public void testPreviewRefusesAFreeTextValueLongerThanTheColumn() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        //noinspection deprecation
        proposalFv( proposal, 100L ).setValue( StringUtils.repeat( "a", FactorValue.MAX_VALUE_LENGTH + 1 ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() )
                .extracting( DesignPreflightReport.Blocker::getType )
                .containsExactly( "FACTOR_VALUE_VALUE_TOO_LONG" );
        assertThat( report.getBlockers().get( 0 ).getMessage() )
                .contains( "256 characters long", "the limit is 255" );
        assertThat( report.getBlockers().get( 0 ).getFactorValueId() ).isEqualTo( 100L );
    }

    /** One of exactly the length the column holds is not refused -- the guard is off-by-one otherwise. */
    @Test
    public void testPreviewAcceptsAFreeTextValueThatExactlyFillsTheColumn() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        //noinspection deprecation
        proposalFv( proposal, 100L ).setValue( StringUtils.repeat( "a", FactorValue.MAX_VALUE_LENGTH ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() ).isEmpty();
    }

    private static FactorValueBasicValueObject proposalFv( ExperimentalDesignValueObject vo, long fvId ) {
        return designFv( vo, fvId );
    }

    private static FactorValueBasicValueObject designFv( ExperimentalDesignValueObject vo, long fvId ) {
        return vo.getExperimentalFactors().stream()
                .flatMap( f -> f.getValues().stream() )
                .filter( v -> v.getId() != null && v.getId() == fvId )
                .findFirst()
                .orElseThrow( () -> new AssertionError( "no factor value " + fvId + " in design VO" ) );
    }

    // ============================================================================================
    // Gold write-back acceptance cases (handoffs/CAB_TO_GEMBRO_2026_08_16_GOLD_WRITE_BACK_CASES.md).
    //
    // W-numbers are that document's case labels. These cover edits the curation side intends to send
    // that the tests above never reach: factor-level metadata edits, continuous-factor measurements,
    // and the two id-addressing cases where name- or label-keyed matching would fail silently.
    // ============================================================================================

    /**
     * W11 — a factor description-only edit is a real change. Nothing structural moves, so every preflight
     * counter stays at zero and {@code hasKeptFactorValueEdits} (which only inspects factor <em>values</em>)
     * sees nothing; the apply must still reach {@code updateFactorMetadata} rather than short-circuiting.
     */
    @Test
    public void testApplyFactorDescriptionOnlyEditIsNotANoOp() {
        buildFixture();
        treatmentFactor.setDescription( "WT, p53 heterozygous, p53 KO" );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).setDescription( "Mycn oe, Myc oe" );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( treatmentFactor.getDescription() ).isEqualTo( "Mycn oe, Myc oe" );
        // a metadata-only edit must not disturb the factor values
        assertThat( treatmentFactor.getFactorValues() ).hasSize( 2 );
        verify( factorValueService, never() ).remove( any( FactorValue.class ) );
    }

    /**
     * The omission contract (Paul, 2026-09-13): on a {@code gemmaId} factor item, a null field is no change. cab
     * writes a relevance hint on an existing factor with an item carrying nothing else.
     */
    @Test
    public void testApplyNullFactorFieldsChangeNothing() {
        buildFixture();
        treatmentFactor.setDescription( "stored description" );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        ExperimentalDesignValueObject.ExperimentalFactorEntry item = proposal.getExperimentalFactors().get( 0 );
        item.setName( null );
        item.setDescription( null );
        item.setType( null );
        item.setCategory( null );

        svc.applyDesignChange( fixture, proposal );

        assertThat( treatmentFactor.getName() ).isEqualTo( "treatment" );
        assertThat( treatmentFactor.getDescription() ).isEqualTo( "stored description" );
        assertThat( treatmentFactor.getType() ).isEqualTo( FactorType.CATEGORICAL );
        assertThat( treatmentFactor.getFactorValues() ).hasSize( 2 );
    }

    /**
     * W11 — same gap, reached through the factor name. A rename with no structural change is the other
     * metadata-only edit the curation side sends.
     */
    @Test
    public void testApplyFactorNameOnlyEditIsNotANoOp() {
        buildFixture();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).setName( "treatment (corrected)" );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( treatmentFactor.getName() ).isEqualTo( "treatment (corrected)" );
    }

    /**
     * W11 / W1 — a factor category re-term with the factor values left in place. This is the edit that
     * changes what the factor <em>means</em> while every id survives, so dropping it silently is the worst
     * of the three: readers keep seeing the old category and nothing signals otherwise.
     */
    @Test
    public void testApplyFactorCategoryOnlyEditIsNotANoOp() {
        buildFixture();
        treatmentFactor.setCategory( Characteristic.Factory.newInstance( "cell line",
                "http://purl.obolibrary.org/obo/EFO_0000322", "cell line", "http://purl.obolibrary.org/obo/EFO_0000322" ) );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).setCategory( new CharacteristicValueObject(
                "individual", "http://www.ebi.ac.uk/efo/EFO_0000542",
                "individual", "http://www.ebi.ac.uk/efo/EFO_0000542" ) );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( treatmentFactor.getCategory().getCategory() ).isEqualTo( "individual" );
        assertThat( treatmentFactor.getCategory().getCategoryUri() ).isEqualTo( "http://www.ebi.ac.uk/efo/EFO_0000542" );
    }

    /**
     * W14 — editing the measurement on a kept continuous factor value. {@code applyFactorValueChanges} updates
     * statements, the deprecated {@code value}, and the baseline flag on an existing factor value; the
     * measurement is the fourth field a continuous factor actually carries.
     */
    @Test
    public void testApplyMeasurementEditOnKeptFactorValueIsApplied() {
        buildContinuousFixture();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        MeasurementValueObject edited = new MeasurementValueObject();
        edited.setValue( "37" );
        edited.setUnit( "day" );
        edited.setType( MeasurementType.ABSOLUTE.name() );
        edited.setRepresentation( PrimitiveType.DOUBLE.name() );
        designFv( proposal, 200L ).setMeasurementObject( edited );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( day7Fv.getMeasurement() ).isNotNull();
        assertThat( day7Fv.getMeasurement().getValue() ).isEqualTo( "37" );
    }

    @Test
    public void testApplyEmptyMeasurementValueSetsItMissing() throws NoSuchMethodException {
        buildContinuousFixture();
        //noinspection deprecation
        day7Fv.setValue( "" );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        MeasurementValueObject cleared = new MeasurementValueObject();
        cleared.setValue( "" );
        designFv( proposal, 200L ).setMeasurementObject( cleared );
        designFv( proposal, 200L ).setValue( null );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( day7Fv.getMeasurement() ).isNotNull();
        assertThat( day7Fv.getMeasurement().getValue() ).isNull();
        //noinspection deprecation
        assertThat( day7Fv.getValue() ).isNull();
        assertThat( outcome.getMeasurementNote() )
                .isEqualTo( " Measurements changed: factor value 200: value \"7\" -> missing." );

        // the note has to reach the audit event, through the SpEL on the annotation
        String spel = ExpressionExperimentServiceImpl.class
                .getMethod( "applyDesignChange", ExpressionExperiment.class, ExperimentalDesignValueObject.class )
                .getAnnotation( AuditedConditional.class ).messageSpel();
        StandardEvaluationContext context = new StandardEvaluationContext();
        context.setVariable( "result", outcome );
        assertThat( new SpelExpressionParser().parseExpression( spel ).getValue( context, String.class ) )
                .startsWith( "Design replaced via REST" )
                .endsWith( "value \"7\" -> missing." );
    }

    /**
     * W14 — a newly created continuous factor value must keep its unit. {@code createFactorValue} copies the
     * measurement's value, representation and type; the unit is what makes "37" mean anything.
     */
    @Test
    public void testCreateFactorValueCarriesMeasurementUnit() {
        buildContinuousFixture();
        when( factorValueService.create( any( FactorValue.class ) ) ).thenAnswer( a -> {
            FactorValue created = a.getArgument( 0 );
            created.setId( 299L );
            return created;
        } );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        FactorValueBasicValueObject newFv = new FactorValueBasicValueObject();
        newFv.setStatements( Collections.emptyList() );
        newFv.setCharacteristics( Collections.emptyList() );
        MeasurementValueObject m = new MeasurementValueObject();
        m.setValue( "48" );
        m.setUnit( "day" );
        m.setType( MeasurementType.ABSOLUTE.name() );
        m.setRepresentation( PrimitiveType.DOUBLE.name() );
        newFv.setMeasurementObject( m );
        proposal.getExperimentalFactors().get( 0 ).getValues().add( newFv );

        svc.applyDesignChange( fixture, proposal );

        ArgumentCaptor<FactorValue> captor = ArgumentCaptor.forClass( FactorValue.class );
        verify( factorValueService ).create( captor.capture() );
        assertThat( captor.getValue().getMeasurement() ).isNotNull();
        assertThat( captor.getValue().getMeasurement().getValue() ).isEqualTo( "48" );
        assertThat( captor.getValue().getMeasurement().getUnit() ).isNotNull();
        assertThat( captor.getValue().getMeasurement().getUnit().getUnitNameCV() ).isEqualTo( "day" );
    }

    /**
     * W9 — two factors sharing both category and name. The write path must address them by id; any
     * (category, name) keying would edit whichever one it hit first. 20 of the curation side's 500
     * experiments carry such sibling pairs.
     */
    @Test
    public void testApplyAddressesSameCategorySameNameFactorsById() {
        buildFixture();
        // a second "treatment" factor, same name and category as the first
        ExperimentalFactor sibling = new ExperimentalFactor();
        sibling.setId( 11L );
        sibling.setName( "treatment" );
        sibling.setType( FactorType.CATEGORICAL );
        fixture.getExperimentalDesign().getExperimentalFactors().add( sibling );
        FactorValue siblingFv = makeFv( 102L, sibling, 1002L, "treatment", "estradiol" );
        bm1000.getFactorValues().add( siblingFv );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        // edit the statement on the SIBLING's factor value only
        designFv( proposal, 102L ).getStatements().get( 0 ).setSubject( "estradiol, 10 nM" );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( siblingFv.getCharacteristics() )
                .anySatisfy( s -> assertThat( s.getSubject() ).isEqualTo( "estradiol, 10 nM" ) );
        // the same-named sibling's values are untouched
        assertThat( controlFv.getCharacteristics() )
                .allSatisfy( s -> assertThat( s.getSubject() ).isEqualTo( "control" ) );
        assertThat( treatedFv.getCharacteristics() )
                .allSatisfy( s -> assertThat( s.getSubject() ).isEqualTo( "treated" ) );
    }

    /**
     * W10 — two factor values under one factor whose statements serialize identically (distinguished only by
     * a zygosity statement the curation side adds). Addressing one by id must change only that one; any
     * label-keyed match would edit both, or the wrong one, and would do it silently.
     */
    @Test
    public void testApplyAddressesIdenticalLabelFactorValuesById() {
        buildFixture();
        // two factor values whose single statement has identical content, different ids
        FactorValue trp53a = makeFv( 110L, treatmentFactor, 1010L, "genotype", "Trp53" );
        FactorValue trp53b = makeFv( 111L, treatmentFactor, 1011L, "genotype", "Trp53" );
        bm1000.getFactorValues().add( trp53a );
        bm1001.getFactorValues().add( trp53b );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 110L ).getStatements().get( 0 ).setSubject( "Trp53 homozygous negative" );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( trp53a.getCharacteristics() )
                .allSatisfy( s -> assertThat( s.getSubject() ).isEqualTo( "Trp53 homozygous negative" ) );
        assertThat( trp53b.getCharacteristics() )
                .allSatisfy( s -> assertThat( s.getSubject() ).isEqualTo( "Trp53" ) );
    }

    /**
     * W8 — a factor value carrying deliberately ungrounded free text (JAX strain nomenclature, hybrid
     * backgrounds with no ontology term in existence) round-trips with the text intact. The apply path must
     * not coerce, drop, or auto-bind it to a nearest term.
     */
    @Test
    public void testApplyPreservesUngroundedFreeTextStatement() {
        buildFixture();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        StatementValueObject s = designFv( proposal, 100L ).getStatements().get( 0 );
        s.setSubject( "129SvEv-Tac/C57BL/6" );
        s.setSubjectUri( null );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).singleElement().satisfies( st -> {
            assertThat( st.getSubject() ).isEqualTo( "129SvEv-Tac/C57BL/6" );
            assertThat( st.getSubjectUri() ).isNull();
        } );
    }

    /**
     * W16 — non-ASCII in curated text survives the apply byte-exact. The curation side repaired unicode our
     * GEO import mangled in 68 experiments, so a write path that re-mangles undoes the repair.
     */
    @Test
    public void testApplyPreservesNonAsciiCuratedText() {
        buildFixture();
        String curated = "10 µM β-estradiol, 37 °C";

        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 100L ).getStatements().get( 0 ).setSubject( curated );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( st -> assertThat( st.getSubject() ).isEqualTo( curated ) );
    }

    /**
     * W3 — deleting a continuous factor takes its measurement-bearing factor values with it, and the
     * preflight says so before the caller commits.
     */
    @Test
    public void testPreviewDeletingContinuousFactorReportsItsMeasurementValues() {
        buildContinuousFixture();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().clear();
        proposal.getBioMaterialAssignments().forEach( a -> a.setFactorValueIds( new ArrayList<>() ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getFactorsToDelete() ).hasSize( 1 );
        assertThat( report.getFactorsToDelete().get( 0 ).getId() ).isEqualTo( 20L );
        assertThat( report.getFactorValuesToDelete() ).hasSize( 1 );
        assertThat( report.getFactorValuesToDelete().get( 0 ).getId() ).isEqualTo( 200L );
    }

    /**
     * W13 — supporting evidence attached to a factor-value statement reaches the entity. The design section is
     * the bulk of what curation produces, and until now it was the one section that could not carry a
     * justification at all.
     */
    @Test
    public void testApplyWritesSupportingEvidenceOntoAStatement() {
        buildFixture();
        JsonNode evidence = CharacteristicUtils.parseSupportingEvidence(
                "[{\"quote\":\"organism part: stroma\",\"source\":\"characteristic\",\"location\":\"GSM1197956\"}]" );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 100L ).getStatements().get( 0 ).setSupportingEvidence( evidence );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( s -> assertThat( s.getSupportingEvidence() ).contains( "GSM1197956" ) );
    }

    /**
     * Attaching evidence to an otherwise-unchanged statement leaves every content key identical, so the
     * structural summary and {@code statementsChanged} both see nothing. Without a dedicated check this is
     * swallowed as a no-op — the same defect class as the factor description-only edit above.
     */
    @Test
    public void testApplyEvidenceOnlyEditIsNotANoOp() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        // identical content, evidence added
        designFv( proposal, 100L ).getStatements().get( 0 ).setSupportingEvidence(
                CharacteristicUtils.parseSupportingEvidence( "[{\"quote\":\"only the evidence changed\"}]" ) );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( s -> assertThat( s.getSupportingEvidence() ).contains( "only the evidence changed" ) );
    }

    /**
     * 🛑 This service applies FULL-RECORD REPLACEMENT, so an omitted {@code supportingEvidence} CLEARS a stored
     * one and counts as a change. It does not follow the {@code null = "no change"} convention, and this test
     * asserted that it did until {@code ce61a2f9cb} (2026-09-06) retired the hybrid contract.
     * <p>
     * The protection against a client silently dropping provenance somebody else recorded is
     * {@code DatasetsWebService.requireEvidenceEchoed}, which refuses the omission with a 400 before it ever
     * reaches this method — REST is the only caller. Pinned here so nobody restores "omission is a no-op" in the
     * service and quietly gives the payload two contracts again.
     */
    @Test
    public void testApplyClearsEvidenceWhenThePayloadOmitsIt() {
        buildFixture();
        controlFv.getCharacteristics().iterator().next().setSupportingEvidence( "[{\"quote\":\"recorded earlier\"}]" );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 100L ).getStatements().get( 0 ).setSupportingEvidence( null );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( s -> assertThat( s.getSupportingEvidence() ).isNull() );
    }

    /**
     * frinkbro's notes, rewritten as Python-serialized JSON on 2026-09-13, preflighted as an update on every experiment
     * that carried one (GSE4036, GSE3489): the echo is compact and the comparison was by string. An echo of the same
     * content is not an edit, and the apply keeps the stored bytes.
     */
    @Test
    public void testAnEchoOfSpacedJsonEvidenceIsNotAnUpdate() {
        buildFixture();
        String spaced = "[{\"source\": \"legacy_note\", \"quote\": \"control arm of a disease-vs-control design\"}]";
        controlFv.getCharacteristics().iterator().next().setSupportingEvidence( spaced );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        assertThat( designFv( proposal, 100L ).getStatements().get( 0 ).getSupportingEvidence() ).isNotNull();

        assertThat( svc.previewDesignChange( fixture, proposal ).getFactorValuesToUpdate() ).isEmpty();
        svc.applyDesignChange( fixture, proposal );
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( s -> assertThat( s.getSupportingEvidence() ).isEqualTo( spaced ) );
    }

    /**
     * Stored evidence that is not JSON is served as nothing, so no client can echo it. A proposal without evidence
     * leaves it in place instead of clearing it (Paul approved, 2026-09-13), and the preflight does not report it.
     */
    @Test
    public void testEvidenceThatCannotBeReadSurvivesAProposalWithoutEvidence() {
        buildFixture();
        String text = "control arm of a disease-vs-control design: this sample is the CONTROL";
        controlFv.getCharacteristics().iterator().next().setSupportingEvidence( text );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        assertThat( designFv( proposal, 100L ).getStatements().get( 0 ).getSupportingEvidence() ).isNull();

        assertThat( svc.previewDesignChange( fixture, proposal ).getFactorValuesToUpdate() ).isEmpty();
        svc.applyDesignChange( fixture, proposal );
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( s -> assertThat( s.getSupportingEvidence() ).isEqualTo( text ) );
    }

    /** An evidence code stated on a factor-value statement reaches the entity, so a design write can say how it was decided. */
    @Test
    public void testApplyWritesEvidenceCodeOntoAStatement() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 100L ).getStatements().get( 0 ).setEvidenceCode( "IEA" );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( s -> assertThat( s.getEvidenceCode() ).isEqualTo( GOEvidenceCode.IEA ) );
    }

    /**
     * An evidence code is as invisible to the structural summary and to {@code statementsChanged} as supporting
     * evidence is, so a code-only edit needs the same dedicated check or it is swallowed as a no-op.
     */
    @Test
    public void testApplyEvidenceCodeOnlyEditIsNotANoOp() {
        buildFixture();
        controlFv.getCharacteristics().iterator().next().setEvidenceCode( GOEvidenceCode.IC );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 100L ).getStatements().get( 0 ).setEvidenceCode( "IEA" );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( s -> assertThat( s.getEvidenceCode() ).isEqualTo( GOEvidenceCode.IEA ) );
    }

    /**
     * The evidence code replaces on the same terms as supporting evidence: an omitted one CLEARS a stored code
     * and counts as a change. {@code 9923b7c62d} put the refusal one layer up, in
     * {@code DatasetsWebService}, after a client echoing a statement without carrying the code back destroyed a
     * stored IC and got an ordinary {@code updated: 1}.
     * <p>
     * The clear is spelled {@code ""} rather than an absent key, because {@code evidenceCode} is a String and
     * absent-vs-explicit-null are not distinguishable on one.
     */
    @Test
    public void testApplyClearsTheEvidenceCodeWhenThePayloadOmitsIt() {
        buildFixture();
        controlFv.getCharacteristics().iterator().next().setEvidenceCode( GOEvidenceCode.IEA );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 100L ).getStatements().get( 0 ).setEvidenceCode( null );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( controlFv.getCharacteristics() ).singleElement()
                .satisfies( s -> assertThat( s.getEvidenceCode() ).isNull() );
    }

    /**
     * A stranded subset requires the same explicit consent as the analysis cascade. It is the more dangerous of
     * the two precisely because it survives the change: still there, still named, still listed, and now anchored
     * on factor values that were deleted out from under it.
     */
    @Test
    public void testPreviewSubsetWithLostAnchorRequiresForce() {
        buildFixture();
        ExpressionExperimentSubSet subset = new ExpressionExperimentSubSet();
        subset.setId( 7001L );
        subset.setName( "control arm" );
        BioAssay ba = BioAssay.Factory.newInstance();
        ba.setId( 200L );
        ba.setSampleUsed( bm1000 );
        subset.getBioAssays().add( ba );
        when( subSetReadService.getSubSetsWithBioAssays( fixture ) ).thenReturn( Collections.singletonList( subset ) );

        // drop the FV the subset is anchored on
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).getValues()
                .removeIf( v -> v.getId() != null && v.getId() == 100L );
        proposal.getBioMaterialAssignments().stream()
                .filter( a -> a.getBioMaterialId().equals( 1000L ) )
                .forEach( a -> a.setFactorValueIds( new ArrayList<>() ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() ).as( "a stale anchor is a consent question, not a payload error" ).isEmpty();
        assertThat( report.getSubsetsWithStaleAnchor() ).hasSize( 1 );
        assertThat( report.getSubsetsWithStaleAnchor().get( 0 ).getLostFactorValueIds() ).containsExactly( 100L );
        assertThat( report.requiresForce() ).isTrue();
    }

    /** A change with no analyses to delete and no stranded subsets proceeds without consent. */
    @Test
    public void testPreviewWithoutConsequencesDoesNotRequireForce() {
        buildFixture();
        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 100L ).getStatements().get( 0 ).setSubject( "vehicle" );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );

        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.requiresForce() ).isFalse();
    }

    private ExperimentalFactor timepointFactor;
    private FactorValue day7Fv;

    /**
     * A one-factor CONTINUOUS fixture: factor 20 ("timepoint") with a single measurement-bearing factor value
     * 200 (7 days) on one sample. Continuous factors carry {@link ubic.gemma.model.common.measurement.Measurement}
     * objects that categorical ones don't, which is why they need their own fixture.
     */
    private void buildContinuousFixture() {
        reset( eeDao, deaService, unitDao );
        when( eeDao.getElementClass() ).thenAnswer( a -> ExpressionExperiment.class );
        // no persistent Unit row exists in this mocked context; create echoes what it was handed
        when( unitDao.find( any( Unit.class ) ) ).thenReturn( null );
        when( unitDao.create( any( Unit.class ) ) ).thenAnswer( a -> a.getArgument( 0 ) );

        fixture = new ExpressionExperiment();
        fixture.setId( 2L );
        fixture.setShortName( "GSE0002" );

        ExperimentalDesign ed = new ExperimentalDesign();
        ed.setId( 6L );
        fixture.setExperimentalDesign( ed );

        timepointFactor = new ExperimentalFactor();
        timepointFactor.setId( 20L );
        timepointFactor.setName( "timepoint" );
        timepointFactor.setType( FactorType.CONTINUOUS );
        ed.getExperimentalFactors().add( timepointFactor );

        day7Fv = new FactorValue();
        day7Fv.setId( 200L );
        day7Fv.setExperimentalFactor( timepointFactor );
        day7Fv.setMeasurement( Measurement.Factory.newInstance( MeasurementType.ABSOLUTE, "7",
                PrimitiveType.DOUBLE ) );
        day7Fv.getMeasurement().setUnit( Unit.Factory.newInstance( "day" ) );
        timepointFactor.getFactorValues().add( day7Fv );

        BioMaterial bm = makeBm( 2000L, "sample-T", day7Fv );
        BioAssay ba = BioAssay.Factory.newInstance();
        ba.setId( 300L );
        ba.setSampleUsed( bm );
        fixture.getBioAssays().add( ba );

        when( eeDao.reload( fixture ) ).thenReturn( fixture );
        when( eeDao.getSubSets( fixture ) ).thenReturn( Collections.emptyList() );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.emptyList() );
    }

    // ============================================================================================
    // commitCuration() design helpers: order-based clientRef→id correlation + second-pass assignment
    // ============================================================================================

    @Test
    public void testCorrelateNewDesignIdsMapsNewFactorsAndValues() {
        ExpressionExperimentServiceImpl impl = new ExpressionExperimentServiceImpl( eeDao );
        // Rebuilt design: existing factor 5 (existing FV 10) + new factor 7 (new FV 20).
        ExperimentalDesignValueObject rebuilt = new ExperimentalDesignValueObject();
        ExperimentalDesignValueObject.ExperimentalFactorEntry f5 = new ExperimentalDesignValueObject.ExperimentalFactorEntry();
        f5.setId( 5L );
        f5.setValues( new ArrayList<>( List.of( new FactorValueBasicValueObject( 10L ) ) ) );
        ExperimentalDesignValueObject.ExperimentalFactorEntry f7 = new ExperimentalDesignValueObject.ExperimentalFactorEntry();
        f7.setId( 7L );
        f7.setValues( new ArrayList<>( List.of( new FactorValueBasicValueObject( 20L ) ) ) );
        rebuilt.setExperimentalFactors( new ArrayList<>( List.of( f5, f7 ) ) );

        DesignCommitPlan plan = new DesignCommitPlan();
        plan.setPreExistingFactorIds( new HashSet<>( List.of( 5L ) ) );
        plan.setPreExistingFactorValueIds( new HashSet<>( List.of( 10L ) ) );
        plan.setNewFactorClientRefs( new ArrayList<>( List.of( "f1" ) ) );
        java.util.Map<String, List<String>> byParent = new java.util.HashMap<>();
        byParent.put( DesignCommitPlan.newFactorKey( "f1" ), new ArrayList<>( List.of( "fv1" ) ) );
        plan.setNewFactorValueClientRefsByParentKey( byParent );

        java.util.Map<String, Long> idMap = new java.util.LinkedHashMap<>();
        impl.correlateNewDesignIds( rebuilt, plan, idMap );
        assertThat( idMap ).containsEntry( "f1", 7L ).containsEntry( "fv1", 20L ).hasSize( 2 );
    }

    @Test
    public void testCorrelateNewFactorValueUnderExistingFactor() {
        ExpressionExperimentServiceImpl impl = new ExpressionExperimentServiceImpl( eeDao );
        ExperimentalDesignValueObject rebuilt = new ExperimentalDesignValueObject();
        ExperimentalDesignValueObject.ExperimentalFactorEntry f5 = new ExperimentalDesignValueObject.ExperimentalFactorEntry();
        f5.setId( 5L );
        // existing FV 10 + new FV 21 (higher id) under the same existing factor
        f5.setValues( new ArrayList<>( List.of( new FactorValueBasicValueObject( 10L ), new FactorValueBasicValueObject( 21L ) ) ) );
        rebuilt.setExperimentalFactors( new ArrayList<>( List.of( f5 ) ) );

        DesignCommitPlan plan = new DesignCommitPlan();
        plan.setPreExistingFactorIds( new HashSet<>( List.of( 5L ) ) );
        plan.setPreExistingFactorValueIds( new HashSet<>( List.of( 10L ) ) );
        java.util.Map<String, List<String>> byParent = new java.util.HashMap<>();
        byParent.put( DesignCommitPlan.existingFactorKey( 5L ), new ArrayList<>( List.of( "fvX" ) ) );
        plan.setNewFactorValueClientRefsByParentKey( byParent );

        java.util.Map<String, Long> idMap = new java.util.LinkedHashMap<>();
        impl.correlateNewDesignIds( rebuilt, plan, idMap );
        assertThat( idMap ).containsEntry( "fvX", 21L ).hasSize( 1 );
    }

    @Test
    public void testBuildAssignmentPassWiresNewFvToBiomaterial() {
        ExpressionExperimentServiceImpl impl = new ExpressionExperimentServiceImpl( eeDao );
        ExperimentalDesignValueObject rebuilt = new ExperimentalDesignValueObject();
        rebuilt.setBioMaterialAssignments( new ArrayList<>( List.of(
                new ExperimentalDesignValueObject.BioMaterialFactorValueAssignment( 100L, "bm", new ArrayList<>() ) ) ) );

        DesignCommitPlan plan = new DesignCommitPlan();
        plan.getPendingAssignments().add( new DesignCommitPlan.PendingAssignment( "fv1", new HashSet<>( List.of( 100L ) ) ) );
        java.util.Map<String, Long> idMap = new java.util.LinkedHashMap<>();
        idMap.put( "fv1", 20L );

        ExperimentalDesignValueObject edvo2 = impl.buildAssignmentPass( rebuilt, plan, idMap );
        assertThat( edvo2 ).isNotNull();
        assertThat( edvo2.getBioMaterialAssignments().get( 0 ).getFactorValueIds() ).containsExactly( 20L );
        // Nothing pending → null (caller skips the redundant second apply).
        assertThat( impl.buildAssignmentPass( rebuilt, new DesignCommitPlan(), idMap ) ).isNull();
    }

    /**
     * Re-enabled 2026-08-16. It was not a preflight defect: the test stubbed {@code eeDao.getSubSets}, while
     * {@code previewDesignChange} reads through {@code subSetReadService.getSubSetsWithBioAssays}, so the
     * unstubbed mock returned an empty list and no subset could ever be flagged. Stubbing the source the code
     * actually reads makes the detection visible.
     */
    @Test
    public void testPreviewSubsetWithLostAnchorIsFlaggedButNotBlocked() {
        buildFixture();
        // subset whose single BM is bm1000, which is assigned to controlFv (id=100) — when we delete
        // controlFv, the subset's shared FV disappears.
        ubic.gemma.model.expression.experiment.ExpressionExperimentSubSet ss =
                new ubic.gemma.model.expression.experiment.ExpressionExperimentSubSet();
        ss.setId( 5000L );
        ss.setName( "controls" );
        BioAssay subsetBa = BioAssay.Factory.newInstance();
        subsetBa.setId( 300L );
        subsetBa.setSampleUsed( bm1000 );
        ss.getBioAssays().add( subsetBa );
        when( subSetReadService.getSubSetsWithBioAssays( fixture ) ).thenReturn( Collections.singletonList( ss ) );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().get( 0 ).getValues()
                .removeIf( v -> v.getId() != null && v.getId() == 100L );
        proposal.getBioMaterialAssignments().stream()
                .filter( a -> a.getBioMaterialId().equals( 1000L ) )
                .forEach( a -> a.setFactorValueIds( new ArrayList<>() ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getSubsetsWithStaleAnchor() ).hasSize( 1 );
        assertThat( report.getSubsetsWithStaleAnchor().get( 0 ).getLostFactorValueIds() ).containsExactly( 100L );
    }

    /**
     * Since 2026-09-13 an analysis is deleted only when the change reaches a factor it uses (Paul: "if the factor
     * isn't used in the DEA, then it shouldn't be deleted"). The analysis stubbed here tests the treatment factor.
     */
    private DifferentialExpressionAnalysis stubAnalysisOnTreatment() {
        return stubAnalysisOn( treatmentFactor, null );
    }

    private DifferentialExpressionAnalysis stubAnalysisOn( ExperimentalFactor factor, FactorValue baseline ) {
        DifferentialExpressionAnalysis dea = new DifferentialExpressionAnalysis();
        dea.setId( 9001L );
        dea.setName( "treatment effect" );
        ubic.gemma.model.analysis.expression.diff.ExpressionAnalysisResultSet rs =
                ubic.gemma.model.analysis.expression.diff.ExpressionAnalysisResultSet.Factory.newInstance();
        rs.setId( 9101L );
        rs.setExperimentalFactors( new java.util.HashSet<>( Collections.singleton( factor ) ) );
        rs.setBaselineGroup( baseline );
        dea.getResultSets().add( rs );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.singletonList( dea ) );
        return dea;
    }

    private static void testsFactor( DifferentialExpressionAnalysis dea, ExperimentalFactor factor ) {
        ubic.gemma.model.analysis.expression.diff.ExpressionAnalysisResultSet rs =
                ubic.gemma.model.analysis.expression.diff.ExpressionAnalysisResultSet.Factory.newInstance();
        rs.setExperimentalFactors( new java.util.HashSet<>( Collections.singleton( factor ) ) );
        dea.getResultSets().add( rs );
    }

    /**
     * Adding a factor deletes nothing: the existing analyses still test what they tested. Re-running one to take in
     * the new factor is the curator's call (Paul, 2026-09-13).
     */
    @Test
    public void testPreviewAddingAWholeFactorDeletesNoAnalysis() {
        buildFixture();
        stubAnalysisOnTreatment();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        ExperimentalDesignValueObject.ExperimentalFactorEntry added =
                new ExperimentalDesignValueObject.ExperimentalFactorEntry();
        added.setId( null ); // a creation
        added.setName( "batch" );
        proposal.getExperimentalFactors().add( added );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getSummary().getFactorsToCreate() ).isEqualTo( 1 );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).isEmpty();
        assertThat( report.requiresForce() ).isFalse();
    }

    /**
     * An analysis whose factors cannot be read is still deleted by a structural change: not knowing what it uses is
     * not evidence that it uses nothing.
     */
    @Test
    public void testPreviewStillDeletesAnAnalysisWhoseFactorsCannotBeRead() {
        buildFixture();
        DifferentialExpressionAnalysis unreadable = new DifferentialExpressionAnalysis();
        unreadable.setId( 9003L );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Collections.singletonList( unreadable ) );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        ExperimentalDesignValueObject.ExperimentalFactorEntry added =
                new ExperimentalDesignValueObject.ExperimentalFactorEntry();
        added.setId( null );
        added.setName( "batch" );
        proposal.getExperimentalFactors().add( added );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() )
                .extracting( DesignPreflightReport.AnalysisRef::getId )
                .containsExactly( 9003L );
    }

    /**
     * A baseline flip moves no structural counter, so it rode through as "safe" and quietly falsified the
     * analysis: the stored result set still names the OLD reference, and every contrast is relative to it.
     */
    @Test
    public void testPreviewFlippingABaselineInvalidatesTheAnalyses() {
        buildFixture();
        stubAnalysisOnTreatment();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 100L ).setBaseline( true );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).hasSize( 1 );
        assertThat( report.requiresForce() ).isTrue();
    }

    /**
     * 🛑 Flagging the value the analysis was already fitted against moves no reference. GSE391: result set 559530
     * names FV 783 as baseline while its flag is stored null, and a draft setting {@code isBaseline: true} on it
     * was refused as deleting DEA 316735 (Paul, 2026-09-12).
     */
    @Test
    public void testPreviewFlaggingTheBaselineTheAnalysisWasFittedWithDoesNotInvalidateIt() {
        buildFixture();
        stubAnalysisFittedAgainst( controlFv );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 100L ).setBaseline( true );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).isEmpty();
        assertThat( report.requiresForce() ).isFalse();
    }

    /** The other side of that exemption: flagging a value other than the fitted reference still invalidates. */
    @Test
    public void testPreviewFlaggingADifferentBaselineThanTheFittedOneStillInvalidates() {
        buildFixture();
        stubAnalysisFittedAgainst( controlFv );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 101L ).setBaseline( true );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).hasSize( 1 );
        assertThat( report.requiresForce() ).isTrue();
    }

    private void stubAnalysisFittedAgainst( FactorValue baseline ) {
        stubAnalysisOn( treatmentFactor, baseline );
    }

    /**
     * The exclusion, and the only one: relabelling a kept factor value does not move a sample, a level or a
     * reference, so the analysis still describes what it described.
     */
    @Test
    public void testPreviewRelabellingAKeptFactorValueDoesNotInvalidateAnything() {
        buildFixture();
        stubAnalysisOnTreatment();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        //noinspection deprecation
        proposalFv( proposal, 100L ).setValue( "a different label" );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).isEmpty();
        assertThat( report.requiresForce() ).isFalse();
    }

    /**
     * The apply side executes the report's list instead of deriving its own. It used to derive its own, and the
     * two derivations disagreed: the preflight warned that a baseline flip would delete an analysis, the curator
     * consented with {@code force=true}, and the apply deleted nothing — leaving an analysis whose every contrast
     * points at the old reference.
     */
    @Test
    public void testApplyRemovesTheAnalysesThePreflightEnumerated() {
        buildFixture();
        DifferentialExpressionAnalysis dea = stubAnalysisOnTreatment();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposalFv( proposal, 100L ).setBaseline( true );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( outcome.getPreflightAtApply().requiresForce() ).isTrue();
        verify( analyzerService ).deleteAnalysis( fixture, dea );
        // and NOT through the database-only removal, which is what left the files behind
        verify( deaService, never() ).remove( dea );
    }

    /**
     * The other half of the same contract: the one excluded edit removes nothing. A relabel that deleted analyses
     * would make every wording fix cost a re-run.
     */
    @Test
    public void testApplyRemovesNoAnalysisForALabelOnlyEdit() {
        buildFixture();
        stubAnalysisOnTreatment();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        designFv( proposal, 100L ).getStatements().get( 0 ).setSubject( "vehicle" );

        DesignApplyOutcome outcome = svc.applyDesignChange( fixture, proposal );

        assertThat( outcome.isApplied() ).isTrue();
        assertThat( outcome.getPreflightAtApply().requiresForce() ).isFalse();
        verify( analyzerService, never() ).deleteAnalysis( any( ExpressionExperiment.class ), any( DifferentialExpressionAnalysis.class ) );
    }

    /**
     * An analysis on another factor survives a change to the treatment factor. Before 2026-09-13 it went too.
     */
    @Test
    public void testPreviewKeepsAnAnalysisOnAFactorTheChangeDoesNotReach() {
        buildFixture();
        ExperimentalFactor sex = new ExperimentalFactor();
        sex.setId( 11L );
        sex.setName( "biological sex" );
        sex.setType( FactorType.CATEGORICAL );
        fixture.getExperimentalDesign().getExperimentalFactors().add( sex );
        DifferentialExpressionAnalysis sibling = new DifferentialExpressionAnalysis();
        sibling.setId( 9002L );
        sibling.setName( "sex effect" );
        testsFactor( sibling, sex );
        DifferentialExpressionAnalysis onTreatment = new DifferentialExpressionAnalysis();
        onTreatment.setId( 9001L );
        testsFactor( onTreatment, treatmentFactor );
        when( deaService.findByExperiment( fixture, true ) ).thenReturn( Arrays.asList( sibling, onTreatment ) );

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().stream().filter( f -> f.getId() == 10L ).findFirst().orElseThrow( AssertionError::new )
                .getValues().removeIf( v -> v.getId() != null && v.getId() == 100L );
        proposal.getBioMaterialAssignments().stream()
                .filter( a -> a.getBioMaterialId().equals( 1000L ) )
                .forEach( a -> a.setFactorValueIds( new ArrayList<>() ) );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() )
                .extracting( DesignPreflightReport.AnalysisRef::getId )
                .containsExactly( 9001L );
    }

    /**
     * The re-type frinkbro preflighted on GSE93069 (2026-09-12): delete a categorical age factor and create a
     * continuous one. The only analysis tests another factor, so nothing is deleted, although a sample loses its
     * age value.
     */
    @Test
    public void testPreviewReplacingAFactorNoAnalysisUsesDeletesNoAnalysis() {
        buildFixture();
        ExperimentalFactor age = new ExperimentalFactor();
        age.setId( 12L );
        age.setName( "age" );
        age.setType( FactorType.CATEGORICAL );
        fixture.getExperimentalDesign().getExperimentalFactors().add( age );
        FactorValue fortyNine = makeFv( 102L, age, 1002L, "age", "49" );
        bm1000.getFactorValues().add( fortyNine );
        stubAnalysisOnTreatment();

        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().removeIf( f -> f.getId() != null && f.getId() == 12L );
        proposal.getBioMaterialAssignments().stream()
                .filter( a -> a.getBioMaterialId().equals( 1000L ) )
                .forEach( a -> a.setFactorValueIds( Collections.singletonList( 100L ) ) );
        ExperimentalDesignValueObject.ExperimentalFactorEntry continuousAge =
                new ExperimentalDesignValueObject.ExperimentalFactorEntry();
        continuousAge.setId( null );
        continuousAge.setName( "age" );
        continuousAge.setType( "continuous" );
        proposal.getExperimentalFactors().add( continuousAge );

        DesignPreflightReport report = svc.previewDesignChange( fixture, proposal );
        assertThat( report.getBlockers() ).isEmpty();
        assertThat( report.getFactorsToDelete() ).extracting( DesignPreflightReport.EntityRef::getId ).containsExactly( 12L );
        assertThat( report.getSummary().getBiomaterialsWithChangedAssignments() ).isEqualTo( 1 );
        assertThat( report.getDifferentialExpressionAnalysesToDelete() ).isEmpty();
        assertThat( report.requiresForce() ).isFalse();
    }

    /**
     * 🛑 A dropped factor is STILL IN its design's factor collection when {@code experimentalFactorService.remove}
     * is called. Authorization depends on it, so detaching first denies the call.
     * <p>
     * {@code ExperimentalFactorService#remove} is {@code @Secured({"GROUP_USER","ACL_SECURABLE_EDIT"})}, and an
     * ExperimentalFactor is a SecuredChild whose ACL parent {@link ubic.gemma.core.security.authorization.acl.ParentIdentityRetrievalStrategyImpl}
     * resolves via {@code ExpressionExperimentDao.findIdByFactor} — HQL that joins {@code ed.experimentalFactors}.
     * Removing the factor from that collection before the call makes the query auto-flush the pending change and
     * match no row: parent identity null, the factor's ACL cannot inherit from the experiment, and the vote denies
     * with "Access is denied" even for an administrator, because it is a lookup that found nothing rather than a
     * permission that was refused.
     * <p>
     * 🛑 This class mocks the services, so there is no security proxy here and no 403 to assert. What it can pin is
     * the ordering the proxy depends on — the same reason a missing {@code @Transactional} passes a mocked test and
     * 500s live. The detach itself is not skipped: {@code ExperimentalFactorServiceImpl.remove} performs it at its
     * own line 67, after the interceptor has passed.
     * <p>
     * cab hit this on GSE19804 (2026-09-09), signing off a categorical → continuous age re-type. The 403 landed
     * after {@code deleteAnalysis} had already removed DEA 432031's archive, so the rollback left a surviving
     * analysis without its cached files.
     */
    @Test
    public void testDroppedFactorIsStillInItsDesignWhenTheSecuredRemoveIsCalled() {
        buildFixture();
        ExperimentalDesign ed = fixture.getExperimentalDesign();
        List<Boolean> stillAttachedAtCallTime = new ArrayList<>();
        doAnswer( inv -> {
            stillAttachedAtCallTime.add( ed.getExperimentalFactors()
                    .contains( ( ExperimentalFactor ) inv.getArgument( 0 ) ) );
            return null;
        } ).when( experimentalFactorService ).remove( any( ExperimentalFactor.class ) );

        // propose a design with the factor dropped
        ExperimentalDesignValueObject proposal = mirrorProposal();
        proposal.getExperimentalFactors().clear();
        proposal.getBioMaterialAssignments().forEach( a -> a.setFactorValueIds( new ArrayList<>() ) );

        svc.applyDesignChange( fixture, proposal );

        verify( experimentalFactorService ).remove( treatmentFactor );
        assertThat( stillAttachedAtCallTime )
                .withFailMessage( "the factor was detached from its design before the secured remove, so the ACL "
                        + "parent lookup that authorizes it would find no row" )
                .containsExactly( true );
    }
}
