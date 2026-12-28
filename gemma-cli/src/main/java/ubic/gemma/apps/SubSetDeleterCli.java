package ubic.gemma.apps;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import ubic.gemma.core.analysis.expression.diff.DifferentialExpressionAnalyzerService;
import ubic.gemma.model.analysis.expression.diff.DifferentialExpressionAnalysis;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.bioAssayData.BioAssayDimension;
import ubic.gemma.model.expression.experiment.ExpressionExperiment;
import ubic.gemma.model.expression.experiment.ExpressionExperimentSubSet;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentSubSetService;

import java.util.*;
import java.util.stream.Collectors;

/**
 * List a dataset's subsets and delete selected ones, with the differential expression analyses run on them.
 * <p>
 * Re-loading single-cell data leaves the previous cell type subsets behind, and {@code diffExAnalyze -subset} reuses
 * existing subsets. Without {@code -subsetIds} the subsets are only listed; nothing is deleted unless {@code -commit}
 * is also given.
 */
public class SubSetDeleterCli extends ExpressionExperimentManipulatingCLI {

    private static final String
            SUBSET_IDS_OPTION = "subsetIds",
            COMMIT_OPTION = "commit";

    @Autowired
    private ExpressionExperimentSubSetService expressionExperimentSubSetService;

    @Autowired
    private DifferentialExpressionAnalyzerService differentialExpressionAnalyzerService;

    @Nullable
    private Set<Long> subsetIds;
    private boolean commit;

    public SubSetDeleterCli() {
        setSingleExperimentMode();
    }

    @Override
    public String getCommandName() {
        return "deleteSubSets";
    }

    @Override
    public String getShortDesc() {
        return "List a dataset's subsets and delete selected ones with their analyses; dry-run unless -commit";
    }

    @Override
    protected void buildExperimentOptions( Options options ) {
        options.addOption( Option.builder( SUBSET_IDS_OPTION ).longOpt( "subset-ids" ).hasArgs().valueSeparator( ',' )
                .desc( "IDs of the subsets to delete, comma-separated. Without it, all subsets are listed." ).get() );
        options.addOption( COMMIT_OPTION, "commit", false, "Delete. Without it, only report what would be deleted." );
    }

    @Override
    protected void processExperimentOptions( CommandLine commandLine ) throws ParseException {
        if ( commandLine.hasOption( SUBSET_IDS_OPTION ) ) {
            try {
                subsetIds = Arrays.stream( commandLine.getOptionValues( SUBSET_IDS_OPTION ) )
                        .map( String::trim ).map( Long::parseLong ).collect( Collectors.toCollection( LinkedHashSet::new ) );
            } catch ( NumberFormatException e ) {
                throw new ParseException( "-" + SUBSET_IDS_OPTION + " takes numeric IDs: " + e.getMessage() );
            }
        }
        commit = commandLine.hasOption( COMMIT_OPTION );
        if ( commit && subsetIds == null ) {
            throw new ParseException( "-" + COMMIT_OPTION + " requires -" + SUBSET_IDS_OPTION + "." );
        }
    }

    @Override
    protected void processExpressionExperiment( ExpressionExperiment ee ) {
        SortedMap<Long, ExpressionExperimentSubSet> subsets = new TreeMap<>();
        for ( ExpressionExperimentSubSet s : eeService.getSubSetsWithBioAssays( ee ) ) {
            // there is no session here, and the assays of the above are not initialized despite the name
            subsets.put( s.getId(), Objects.requireNonNull( expressionExperimentSubSetService.loadWithBioAssays( s.getId() ) ) );
        }
        Collection<Long> selected = subsetIds != null ? subsetIds : subsets.keySet();
        // refuse the whole request rather than delete part of what was asked for
        List<Long> unknown = selected.stream().filter( id -> !subsets.containsKey( id ) ).collect( Collectors.toList() );
        if ( !unknown.isEmpty() ) {
            throw new IllegalArgumentException( "Not subsets of " + ee.getShortName() + ": " + unknown + "." );
        }

        // dimensions of the data currently loaded, to tell the subsets that are still backed by data
        Set<BioAssay> assaysWithData = eeService.getQuantitationTypes( ee ).stream()
                .flatMap( qt -> eeService.getBioAssayDimensionsWithAssays( ee, qt ).stream() )
                .map( BioAssayDimension::getBioAssays )
                .flatMap( Collection::stream )
                .collect( Collectors.toSet() );
        Map<Long, List<DifferentialExpressionAnalysis>> analyses = differentialExpressionAnalyzerService.getAnalyses( ee ).stream()
                .collect( Collectors.groupingBy( a -> a.getExperimentAnalyzed().getId() ) );

        StringBuilder plan = new StringBuilder();
        for ( Long id : selected ) {
            ExpressionExperimentSubSet s = subsets.get( id );
            plan.append( String.format( "Subset %d %s: %d assays, %d with data, analyses: %s%n", id, s.getName(),
                    s.getBioAssays().size(),
                    s.getBioAssays().stream().filter( assaysWithData::contains ).count(),
                    analyses.getOrDefault( id, Collections.emptyList() ).stream()
                            .map( a -> String.valueOf( a.getId() ) )
                            .collect( Collectors.joining( ", ", "[", "]" ) ) ) );
        }

        if ( subsetIds == null ) {
            addSuccessObject( ee, subsets.size() + " subsets:\n" + plan );
            return;
        }
        if ( !commit ) {
            addSuccessObject( ee, "Dry run, nothing deleted; -commit would delete:\n" + plan );
            return;
        }
        for ( Long id : selected ) {
            differentialExpressionAnalyzerService.deleteAnalyses( ee, analyses.getOrDefault( id, Collections.emptyList() ) );
            expressionExperimentSubSetService.remove( subsets.get( id ) );
        }
        refreshExpressionExperimentFromGemmaWebSilently( ee, false, true );
        addSuccessObject( ee, "Deleted:\n" + plan );
    }
}
