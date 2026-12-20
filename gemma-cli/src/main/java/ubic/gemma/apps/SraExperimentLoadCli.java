package ubic.gemma.apps;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import ubic.gemma.core.loader.expression.simple.model.SimpleCharacteristic;
import ubic.gemma.core.loader.expression.simple.model.SimpleExpressionExperimentMetadata;
import ubic.gemma.core.loader.expression.simple.model.SimpleSampleMetadata;
import ubic.gemma.core.loader.expression.sra.SraExperimentConverter;
import ubic.gemma.core.loader.expression.sra.SraExperimentLoaderService;
import ubic.gemma.core.loader.expression.sra.SraFetcher;
import ubic.gemma.cli.util.AbstractAuthenticatedCLI;
import ubic.gemma.core.util.SimpleRetryPolicy;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;

import java.util.Comparator;
import java.util.stream.Collectors;

/**
 * Create an experiment from an SRA BioProject that has no GEO series.
 */
public class SraExperimentLoadCli extends AbstractAuthenticatedCLI {

    @Autowired
    private SraExperimentLoaderService sraExperimentLoaderService;

    @Value("${entrez.efetch.apikey}")
    private String ncbiApiKey;

    private String bioProject;
    @Nullable
    private String shortName;
    @Nullable
    private String platform;
    @Nullable
    private String pubMedId;
    private boolean preview;

    @Override
    public String getCommandName() {
        return "addSraData";
    }

    @Override
    public CommandGroup getCommandGroup() {
        return CommandGroup.EXPERIMENT;
    }

    @Override
    public String getShortDesc() {
        return "Create a bulk RNA-seq experiment, without data, from an SRA BioProject that is not in GEO";
    }

    @Override
    protected void buildOptions( Options options ) {
        options.addOption( Option.builder( "acc" ).longOpt( "accession" ).required().hasArg().argName( "BIOPROJECT" )
                .desc( "BioProject accession, e.g. PRJNA000000" ).build() );
        options.addOption( Option.builder( "shortName" ).longOpt( "short-name" ).hasArg()
                .desc( "Short name; defaults to the BioProject accession" ).build() );
        options.addOption( Option.builder( "a" ).longOpt( "platform" ).hasArg()
                .desc( "Platform short name; defaults to the generic gene platform of the taxon" ).build() );
        options.addOption( Option.builder( "pubmed" ).longOpt( "pubmed" ).hasArg()
                .desc( "PubMed ID of the primary publication" ).build() );
        options.addOption( Option.builder( "preview" ).longOpt( "preview" )
                .desc( "Print the experiment and samples that would be created, and create nothing" ).build() );
    }

    @Override
    protected void processOptions( CommandLine commandLine ) throws ParseException {
        bioProject = commandLine.getOptionValue( "acc" );
        if ( !bioProject.matches( "PRJ(NA|EB|DB)\\d+" ) ) {
            throw new ParseException( "Not a BioProject accession: " + bioProject );
        }
        shortName = commandLine.getOptionValue( "shortName" );
        platform = commandLine.getOptionValue( "a" );
        pubMedId = commandLine.getOptionValue( "pubmed" );
        preview = commandLine.hasOption( "preview" );
    }

    @Override
    protected void doAuthenticatedWork() throws Exception {
        SraFetcher fetcher = new SraFetcher( new SimpleRetryPolicy( 3, 1000, 1.5 ), ncbiApiKey );
        SimpleExpressionExperimentMetadata metadata = new SraExperimentConverter()
                .convert( bioProject, fetcher.fetchByBioProject( bioProject ), shortName, platform );
        if ( preview ) {
            getCliContext().getOutputStream().printf( "# %s\t%s\t%s%n", metadata.getShortName(), bioProject, metadata.getName() );
            getCliContext().getOutputStream().println( "name\taccession\tcharacteristics\tdescription" );
            for ( SimpleSampleMetadata s : metadata.getSamples() ) {
                getCliContext().getOutputStream().printf( "%s\t%s\t%s\t%s%n", s.getName(), s.getAccession().getAccession(),
                        s.getCharacteristics().stream()
                                .sorted( Comparator.comparing( SimpleCharacteristic::getCategory ) )
                                .map( c -> c.getCategory() + ": " + c.getValue() )
                                .collect( Collectors.joining( "; " ) ),
                        s.getDescription().replace( '\n', ' ' ) );
            }
            return;
        }
        ExpressionExperiment ee = sraExperimentLoaderService.load( metadata, pubMedId );
        addSuccessObject( ee.getShortName(), "Created from " + bioProject + " with " + metadata.getSamples().size() + " samples." );
    }
}
