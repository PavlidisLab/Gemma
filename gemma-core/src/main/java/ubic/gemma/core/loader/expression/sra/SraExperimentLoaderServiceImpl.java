package ubic.gemma.core.loader.expression.sra;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import ubic.gemma.core.loader.expression.simple.SimpleExpressionDataLoaderService;
import ubic.gemma.core.loader.expression.simple.model.SimpleExpressionExperimentMetadata;
import ubic.gemma.core.loader.expression.simple.model.SimpleSampleMetadata;
import ubic.gemma.model.common.description.Categories;
import ubic.gemma.model.common.description.DatabaseEntry;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.persistence.service.expression.experiment.EeWriteService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentPrePersistService;
import ubic.gemma.persistence.service.expression.bioAssay.BioAssayService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;

import java.util.Objects;

@Service
public class SraExperimentLoaderServiceImpl implements SraExperimentLoaderService {

    @Autowired
    private SimpleExpressionDataLoaderService simpleExpressionDataLoaderService;
    @Autowired
    private ExpressionExperimentService expressionExperimentService;
    @Autowired
    private BioAssayService bioAssayService;
    @Autowired
    private EeWriteService eeWriteService;
    @Autowired
    private ExpressionExperimentPrePersistService expressionExperimentPrePersistService;

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public ExpressionExperiment load( SimpleExpressionExperimentMetadata metadata, @Nullable String pubMedId ) {
        Assert.isTrue( metadata.getAccession() != null, "A BioProject accession is required." );
        checkIsNew( metadata );
        metadata.setPubMedId( pubMedId );
        ExpressionExperiment ee = simpleExpressionDataLoaderService.convert( metadata, null );
        ee.setSource( "NCBI SRA" );
        ee.getCharacteristics().add( Characteristic.Factory.newInstance( Categories.ASSAY, "bulk RNA-seq assay",
                "http://purl.obolibrary.org/obo/OBI_0003090" ) );
        return eeWriteService.create( ee, expressionExperimentPrePersistService.prepare( ee ) );
    }

    private void checkIsNew( SimpleExpressionExperimentMetadata metadata ) {
        // persisting an experiment with a known short name returns the existing one
        if ( expressionExperimentService.findByShortName( metadata.getShortName() ) != null ) {
            throw new IllegalArgumentException( "There is already an experiment with short name " + metadata.getShortName() + "." );
        }
        String bioProject = Objects.requireNonNull( metadata.getAccession() ).getAccession();
        if ( !expressionExperimentService.findByAccession( bioProject ).isEmpty() ) {
            throw new IllegalArgumentException( "There is already an experiment for " + bioProject + "." );
        }
        for ( SimpleSampleMetadata sample : metadata.getSamples() ) {
            String bioSample = Objects.requireNonNull( sample.getAccession() ).getAccession();
            if ( !bioAssayService.findByAccession( bioSample ).isEmpty() ) {
                throw new IllegalArgumentException( "There is already an assay for " + bioSample + "." );
            }
        }
    }
}
