package ubic.gemma.persistence.service.expression.experiment;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.acls.domain.ObjectIdentityImpl;
import org.springframework.security.acls.model.Acl;
import org.springframework.security.acls.model.AclService;
import ubic.gemma.core.util.test.BaseSpringContextTest5;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The persistence steps of the addSamples command: a new BioAssay with its BioMaterial and characteristics is added
 * to the experiment's assays and saved through the experiment service.
 */
@Tag("integration")
class AddSampleToExperimentIntegrationTest extends BaseSpringContextTest5 {

    @Autowired
    private ExpressionExperimentService eeService;

    @Autowired
    private ubic.gemma.persistence.service.expression.biomaterial.BioMaterialService bioMaterialService;

    @Autowired
    private AclService aclService;

    @Test
    void aSampleAddedToAnExperimentIsSavedWithItsCharacteristicsAndAcl() {
        ExpressionExperiment ee = getTestPersistentCompleteExpressionExperiment( false );
        ee = eeService.thaw( ee );
        int before = ee.getBioAssays().size();
        BioAssay template = ee.getBioAssays().iterator().next();

        BioMaterial bm = BioMaterial.Factory.newInstance();
        bm.setName( "newSample" );
        bm.setSourceTaxon( template.getSampleUsed().getSourceTaxon() );
        Characteristic c = Characteristic.Factory.newInstance();
        c.setCategory( "Sex" );
        c.setValue( "F" );
        bm.getCharacteristics().add( c );
        bm.setSecurityOwner( ee );
        bm = bioMaterialService.create( bm );
        BioAssay ba = BioAssay.Factory.newInstance();
        ba.setName( "newSample" );
        ba.setArrayDesignUsed( template.getArrayDesignUsed() );
        ba.setOriginalPlatform( template.getOriginalPlatform() );
        ba.setSecurityOwner( ee );
        ba.setSampleUsed( bm );
        bm.getBioAssaysUsedIn().add( ba );
        ee.getBioAssays().add( ba );

        eeService.update( ee );

        ExpressionExperiment reloaded = eeService.thaw( eeService.loadOrFail( ee.getId() ) );
        assertThat( reloaded.getBioAssays() ).hasSize( before + 1 );
        BioAssay added = reloaded.getBioAssays().stream().filter( b -> "newSample".equals( b.getName() ) ).findFirst().orElse( null );
        assertThat( added ).isNotNull();
        assertThat( added.getId() ).isNotNull();
        assertThat( added.getSampleUsed().getId() ).isNotNull();
        assertThat( added.getSampleUsed().getCharacteristics() ).hasSize( 1 );

        // the new assay and biomaterial sit under the same kind of parent as the ones the experiment already had
        Acl newBa = aclService.readAclById( new ObjectIdentityImpl( BioAssay.class, added.getId() ) );
        Acl oldBa = aclService.readAclById( new ObjectIdentityImpl( BioAssay.class, template.getId() ) );
        assertThat( newBa.getParentAcl() ).isNotNull();
        assertThat( newBa.getParentAcl().getObjectIdentity().getType() )
                .isEqualTo( oldBa.getParentAcl().getObjectIdentity().getType() );
        Acl newBm = aclService.readAclById( new ObjectIdentityImpl( BioMaterial.class, added.getSampleUsed().getId() ) );
        Acl oldBm = aclService.readAclById( new ObjectIdentityImpl( BioMaterial.class, template.getSampleUsed().getId() ) );
        assertThat( newBm.getParentAcl() ).isNotNull();
        assertThat( newBm.getParentAcl().getObjectIdentity().getType() )
                .isEqualTo( oldBm.getParentAcl().getObjectIdentity().getType() );
    }
}
