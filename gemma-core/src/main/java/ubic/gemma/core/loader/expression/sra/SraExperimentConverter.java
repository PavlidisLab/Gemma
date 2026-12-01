package ubic.gemma.core.loader.expression.sra;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.lang.Nullable;
import ubic.gemma.core.loader.expression.simple.model.*;
import ubic.gemma.core.loader.expression.sra.model.*;
import ubic.gemma.model.common.description.ExternalDatabases;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Describes the bulk RNA-seq experiment of a BioProject, as found in SRA, without any data.
 * <p>
 * There is one sample per BioSample: all the SRA experiments of a BioSample are one assay, whose accession is the
 * BioSample. The BioSample attributes become sample characteristics, verbatim and without ontology terms.
 */
@Slf4j
public class SraExperimentConverter {

    private static final Set<String> LIBRARY_STRATEGIES = new HashSet<>( Arrays.asList( "RNA-Seq", "ssRNA-seq", "OTHER" ) );
    private static final String LIBRARY_SOURCE = "TRANSCRIPTOMIC";

    /**
     * @param bioProject BioProject accession
     * @param packages   the SRA experiments of the BioProject
     * @param shortName  short name for the experiment, the BioProject accession if null
     * @param platform   platform short name, the generic gene platform of the taxon if null
     * @throws IllegalArgumentException if the records cannot be made into a single experiment
     */
    public SimpleExpressionExperimentMetadata convert( String bioProject, SraExperimentPackageSet packages,
            @Nullable String shortName, @Nullable String platform ) {
        List<SraExperimentPackage> usable = new ArrayList<>();
        for ( SraExperimentPackage p : packages.getExperimentPackages() ) {
            String foundBioProject = externalId( p.getStudy() == null ? null : p.getStudy().getIdentifiers(), "BioProject" );
            if ( !bioProject.equals( foundBioProject ) ) {
                throw new IllegalArgumentException( String.format( "%s belongs to BioProject %s, not %s.",
                        p.getExperiment().getAccession(), foundBioProject, bioProject ) );
            }
            if ( isFromGeo( p ) ) {
                throw new IllegalArgumentException( String.format( "%s was submitted to SRA by GEO (%s); load the GEO series instead.",
                        bioProject, p.getStudy().getAlias() ) );
            }
            SraLibraryDescriptor library = p.getExperiment().getDesign().getLibraryDescriptor();
            if ( LIBRARY_SOURCE.equals( library.getSource() ) && LIBRARY_STRATEGIES.contains( library.getStrategy() ) ) {
                usable.add( p );
            } else {
                log.warn( "Skipping {}: library source {} and strategy {} are not bulk RNA-seq.",
                        p.getExperiment().getAccession(), library.getSource(), library.getStrategy() );
            }
        }
        if ( usable.isEmpty() ) {
            throw new IllegalArgumentException( "No bulk RNA-seq experiments found in SRA for " + bioProject + "." );
        }

        Set<Integer> taxa = usable.stream()
                .map( p -> p.getSample().getSampleName().getTaxonId() )
                .collect( Collectors.toSet() );
        if ( taxa.size() != 1 ) {
            throw new IllegalArgumentException( bioProject + " has samples from several taxa (NCBI IDs " + taxa + ")." );
        }
        int taxonId = taxa.iterator().next();

        Map<String, List<SraExperimentPackage>> byBioSample = new TreeMap<>();
        for ( SraExperimentPackage p : usable ) {
            String bioSample = externalId( p.getSample().getIdentifiers(), "BioSample" );
            if ( bioSample == null ) {
                throw new IllegalArgumentException( "No BioSample for " + p.getExperiment().getAccession() + "." );
            }
            byBioSample.computeIfAbsent( bioSample, k -> new ArrayList<>() ).add( p );
        }

        SraStudy study = usable.iterator().next().getStudy();
        SimpleExpressionExperimentMetadata metadata = new SimpleExpressionExperimentMetadata();
        metadata.setShortName( shortName != null ? shortName : bioProject );
        metadata.setName( StringUtils.abbreviate( study.getDescriptor().getTitle(), ExpressionExperiment.MAX_NAME_LENGTH ) );
        metadata.setDescription( study.getDescriptor().getStudyAbstract() );
        metadata.setAccession( SimpleDatabaseEntry.fromAccession( bioProject, ExternalDatabases.BIOPROJECT ) );
        SimpleTaxonMetadata taxon = new SimpleTaxonMetadata();
        taxon.setNcbiId( taxonId );
        metadata.setTaxon( taxon );
        SimplePlatformMetadata platformMetadata = new SimplePlatformMetadata();
        platformMetadata.setShortName( platform != null ? platform : getGenericPlatform( taxonId ) );
        metadata.setArrayDesigns( new HashSet<>( Collections.singleton( platformMetadata ) ) );

        // BioSample names are used as sample names where they identify the sample
        Map<String, Long> aliasCounts = byBioSample.values().stream()
                .map( l -> l.get( 0 ).getSample().getAlias() )
                .filter( Objects::nonNull )
                .collect( Collectors.groupingBy( Function.identity(), Collectors.counting() ) );
        List<SimpleSampleMetadata> samples = new ArrayList<>();
        byBioSample.forEach( ( bioSample, experiments ) -> {
            SraSample sraSample = experiments.get( 0 ).getSample();
            String alias = sraSample.getAlias();
            // a name equal to the accession is rejected when data is loaded
            String name;
            if ( StringUtils.isBlank( alias ) || alias.equals( bioSample ) ) {
                name = metadata.getShortName() + "_" + bioSample;
            } else if ( aliasCounts.get( alias ) > 1 ) {
                name = alias + "_" + bioSample;
            } else {
                name = alias;
            }
            SimpleSampleMetadata sample = new SimpleSampleMetadata();
            sample.setName( name );
            sample.setDescription( describe( sraSample, experiments ) );
            sample.setPlatformUsed( platformMetadata );
            sample.setAccession( SimpleDatabaseEntry.fromAccession( bioSample, ExternalDatabases.BIOSAMPLE ) );
            if ( sraSample.getAttributes() != null ) {
                for ( SraSampleAttribute a : sraSample.getAttributes() ) {
                    sample.getCharacteristics().add( new SimpleCharacteristic( a.getTag(), null, a.getValue(), null ) );
                }
            }
            List<SraLibraryDescriptor> libraries = experiments.stream()
                    .map( p -> p.getExperiment().getDesign().getLibraryDescriptor() )
                    .collect( Collectors.toList() );
            sample.setLibraryStrategy( common( libraries, SraLibraryDescriptor::getStrategy ) );
            sample.setLibrarySelection( common( libraries, SraLibraryDescriptor::getSelection ) );
            sample.setPairedReads( common( libraries, l -> l.getLayout() == null ? null : l.getLayout().isPaired() ) );
            samples.add( sample );
        } );
        metadata.setSamples( samples );
        return metadata;
    }

    private static boolean isFromGeo( SraExperimentPackage p ) {
        return StringUtils.startsWith( p.getStudy().getAlias(), "GSE" )
                || StringUtils.startsWith( p.getSample().getAlias(), "GSM" );
    }

    private static String getGenericPlatform( int ncbiTaxonId ) {
        switch ( ncbiTaxonId ) {
            case 9606:
                return "Generic_human_ncbiIds";
            case 10090:
                return "Generic_mouse_ncbiIds";
            case 10116:
                return "Generic_rat_ncbiIds";
            default:
                throw new IllegalArgumentException( "No default platform for NCBI taxon " + ncbiTaxonId + "; specify one." );
        }
    }

    private static String describe( SraSample sample, List<SraExperimentPackage> experiments ) {
        String runs = experiments.stream()
                .sorted( Comparator.comparing( p -> p.getExperiment().getAccession() ) )
                .map( p -> p.getExperiment().getAccession() + " (" + ( p.getRunSets() == null ? "" : p.getRunSets().stream()
                        .filter( rs -> rs.getRuns() != null )
                        .flatMap( rs -> rs.getRuns().stream() )
                        .map( SraRun::getAccession )
                        .collect( Collectors.joining( ", " ) ) ) + ")" )
                .collect( Collectors.joining( "; " ) );
        return ( StringUtils.isBlank( sample.getTitle() ) ? "" : sample.getTitle() + "\n" ) + "SRA experiments (runs): " + runs;
    }

    /**
     * The value shared by all the libraries, or null if they differ.
     */
    @Nullable
    private static <T> T common( List<SraLibraryDescriptor> libraries, Function<SraLibraryDescriptor, T> getter ) {
        Set<T> values = libraries.stream().map( getter ).collect( Collectors.toSet() );
        return values.size() == 1 ? values.iterator().next() : null;
    }

    @Nullable
    private static String externalId( @Nullable SraIdentifiers identifiers, String namespace ) {
        if ( identifiers == null || identifiers.getExternalIds() == null ) {
            return null;
        }
        return identifiers.getExternalIds().stream()
                .filter( e -> namespace.equals( e.getNamespace() ) )
                .map( SraExternalId::getId )
                .findFirst()
                .orElse( null );
    }
}
