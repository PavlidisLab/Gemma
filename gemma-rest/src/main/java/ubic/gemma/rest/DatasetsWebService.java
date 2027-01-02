/*
 * The Gemma project
 *
 * Copyright (c) 2011 University of British Columbia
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
package ubic.gemma.rest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonInclude;
import ubic.gemma.core.security.SecurityService;
import ubic.gemma.core.security.util.SecurityUtil;
import io.swagger.v3.oas.annotations.ExternalDocumentation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.Explode;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Value;
import lombok.extern.slf4j.Slf4j;
import ubic.gemma.core.security.audit.AuditEventPayload;
import ubic.gemma.core.security.audit.payload.DifferentialExpressionAnalysisPayload;
import ubic.gemma.core.security.audit.payload.ProcessedVectorComputationPayload;
import ubic.gemma.core.security.audit.payload.ReleaseDetailsUpdatePayload;
import ubic.gemma.core.security.audit.payload.SampleCorrelationAnalysisPayload;
import ubic.gemma.core.security.audit.payload.SampleRemovalPayload;
import ubic.gemma.core.security.audit.payload.SingleCellAggregationPayload;
import ubic.gemma.core.security.audit.payload.SingleCellSubSetsCreatedPayload;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.time.DateUtils;
import org.apache.commons.lang3.time.StopWatch;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.AccessDecisionManager;
import org.springframework.security.access.SecurityConfig;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import ubic.gemma.core.ontology.model.OntologyTerm;
import ubic.gemma.core.analysis.preprocess.batcheffects.BatchConfound;
import ubic.gemma.core.analysis.preprocess.batcheffects.BatchEffectDetails;
import ubic.gemma.core.analysis.preprocess.batcheffects.ExpressionExperimentBatchInformationService;
import ubic.gemma.core.analysis.preprocess.filter.FilteringException;
import ubic.gemma.core.analysis.preprocess.filter.NoDesignElementsException;
import ubic.gemma.core.analysis.preprocess.svd.SVDResult;
import ubic.gemma.core.analysis.preprocess.svd.SVDService;
import ubic.gemma.core.util.GzipUtils;
import ubic.gemma.model.analysis.expression.pca.ProbeLoading;
import ubic.gemma.model.expression.designElement.CompositeSequence;
import ubic.gemma.core.analysis.report.ExpressionExperimentReportService;
import ubic.gemma.core.analysis.preprocess.OutlierDetectionService;
import ubic.gemma.core.analysis.preprocess.qc.SequencingQcMetrics;
import ubic.gemma.core.analysis.preprocess.qc.SequencingQcMetricsService;
import ubic.gemma.core.analysis.preprocess.OutlierDetails;
import ubic.gemma.core.analysis.service.BioAssayMetadataService;
import ubic.gemma.core.analysis.service.OutlierFlaggingService;
import ubic.gemma.persistence.service.expression.experiment.FactorValueNeedsAttentionService;
import ubic.gemma.persistence.service.expression.experiment.FactorValueService;
import ubic.gemma.model.expression.experiment.FactorValue;
import ubic.gemma.core.job.SubmittedTask;
import ubic.gemma.core.job.TaskRunningService;
import ubic.gemma.core.tasks.analysis.diffex.DifferentialExpressionAnalysisRemoveTaskCommand;
import ubic.gemma.core.tasks.analysis.diffex.DifferentialExpressionAnalysisTaskCommand;
import ubic.gemma.core.tasks.analysis.expression.BatchInfoFetchTaskCommand;
import ubic.gemma.core.tasks.analysis.expression.ExpressionExperimentPlatformSwitchTaskCommand;
import ubic.gemma.core.tasks.analysis.expression.GeeqTaskCommand;
import ubic.gemma.core.tasks.analysis.expression.SvdTaskCommand;
import ubic.gemma.core.tasks.analysis.expression.ExpressionExperimentLoadTaskCommand;
import ubic.gemma.core.tasks.analysis.expression.PreprocessTaskCommand;
import ubic.gemma.core.analysis.service.DifferentialExpressionAnalysisResultListFileService;
import ubic.gemma.core.analysis.service.ExpressionDataFileService;
import ubic.gemma.core.analysis.service.ExpressionExperimentDataFileType;
import ubic.gemma.core.loader.expression.singleCell.metadata.CellLevelCharacteristicsWriter;
import ubic.gemma.core.ontology.OntologyService;
import ubic.gemma.core.ontology.OntologyTermValidator;
import ubic.gemma.core.ontology.TermCanonicalization;
import ubic.gemma.core.ontology.TermViolation;
import ubic.gemma.core.util.RoundingUtils;
import ubic.gemma.core.util.locking.LockedPath;
import ubic.gemma.model.analysis.CellTypeAssignmentValueObject;
import ubic.gemma.model.analysis.expression.diff.*;
import ubic.gemma.model.annotations.MayBeUninitialized;
import ubic.gemma.model.common.auditAndSecurity.AuditEvent;
import ubic.gemma.model.common.auditAndSecurity.AuditEventValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.CurationDecision;
import ubic.gemma.model.common.auditAndSecurity.curation.CurationDecisionScope;
import ubic.gemma.model.common.auditAndSecurity.curation.CurationDecisionType;
import ubic.gemma.model.common.auditAndSecurity.curation.TriageJudgeKind;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.CurationDecisionService;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSet;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSetRole;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSetSource;
import ubic.gemma.model.common.auditAndSecurity.curation.CurationDetails;
import ubic.gemma.model.common.auditAndSecurity.curation.CurationDetailsValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.Ticket;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketState;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTarget;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketTargetType;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketType;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketSearchHitValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketSummaryForTargetValueObject;
import ubic.gemma.model.common.auditAndSecurity.curation.TicketValueObject;
import ubic.gemma.model.common.auditAndSecurity.eventType.AuditEventType;
import ubic.gemma.model.common.auditAndSecurity.eventType.BatchCorrectionEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.BatchInformationEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.CurationNoteUpdateEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.DatasetShortNameChangedEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.DesignChangeEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.SampleRemovalEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.DifferentialExpressionAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.FailedDifferentialExpressionAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.FailedLinkAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.FailedMeanVarianceUpdateEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.FailedMissingValueAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.FailedPCAAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.FailedProcessedVectorComputationEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.FailedSampleCorrelationAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.GeeqEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.LinkAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.MeanVarianceUpdateEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.MissingValueAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.PCAAnalysisEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.ProcessedVectorComputationEvent;
import ubic.gemma.model.common.auditAndSecurity.eventType.SampleCorrelationAnalysisEvent;
import ubic.gemma.model.association.GOEvidenceCode;
import ubic.gemma.model.common.description.AnnotationValueObject;
import ubic.gemma.model.common.description.BibliographicReference;
import ubic.gemma.model.common.description.BibliographicReferenceValueObject;
import ubic.gemma.model.common.description.Characteristic;
import ubic.gemma.model.common.description.CharacteristicUtils;
import ubic.gemma.model.common.description.CharacteristicValueObject;
import ubic.gemma.model.common.description.DatabaseEntry;
import ubic.gemma.model.common.description.DatasetPublicationValueObject;
import ubic.gemma.model.common.description.ExternalDatabases;
import ubic.gemma.model.common.description.PublicationAssociation;
import ubic.gemma.model.common.description.PublicationAssociationSource;
import ubic.gemma.model.expression.experiment.Statement;
import ubic.gemma.model.common.quantitationtype.GeneralType;
import ubic.gemma.model.common.quantitationtype.QuantitationType;
import ubic.gemma.model.common.quantitationtype.ScaleType;
import ubic.gemma.model.common.quantitationtype.StandardQuantitationType;
import ubic.gemma.model.common.quantitationtype.QuantitationTypeValueObject;
import ubic.gemma.model.common.search.SearchResult;
import ubic.gemma.model.expression.arrayDesign.ArrayDesign;
import ubic.gemma.model.expression.arrayDesign.ArrayDesignValueObject;
import ubic.gemma.model.expression.arrayDesign.TechnologyType;
import ubic.gemma.model.expression.bioAssay.BioAssay;
import ubic.gemma.model.expression.bioAssay.BioAssayUtils;
import ubic.gemma.model.expression.bioAssay.BioAssayValueObject;
import ubic.gemma.model.expression.bioAssayData.*;
import ubic.gemma.model.expression.biomaterial.BioMaterial;
import ubic.gemma.model.expression.experiment.*;
import ubic.gemma.model.genome.Gene;
import ubic.gemma.model.genome.Taxon;
import ubic.gemma.model.genome.TaxonValueObject;
import ubic.gemma.core.analysis.service.ExpressionDataDeleterService;
import ubic.gemma.persistence.service.analysis.expression.diff.DifferentialExpressionAnalysisService;
import ubic.gemma.model.common.auditAndSecurity.curation.CurationLock;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.CurationLockService;
import ubic.gemma.persistence.service.analysis.expression.sampleCoexpression.SampleCoexpressionAnalysisService;
import ubic.gemma.core.util.matrix.DoubleMatrix;
import ubic.gemma.core.security.authentication.UserManager;
import ubic.gemma.model.common.auditAndSecurity.User;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditEventService;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.AnnotationSetService;
import ubic.gemma.model.common.auditAndSecurity.curation.AnnotationSetTriage;
import ubic.gemma.rest.util.args.DatasetArrayArg;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.AnnotationSetTriageService;
import ubic.gemma.persistence.service.common.auditAndSecurity.AuditTrailService;
import ubic.gemma.persistence.service.common.auditAndSecurity.curation.TicketService;
import ubic.gemma.persistence.service.common.description.BibliographicReferenceService;
import ubic.gemma.persistence.service.common.description.PublicationAssertion;
import ubic.gemma.persistence.service.common.description.PublicationAssociationConflictException;
import ubic.gemma.persistence.service.common.description.PublicationAssociationService;
import ubic.gemma.persistence.service.analysis.expression.diff.DifferentialExpressionResultService;
import ubic.gemma.persistence.service.analysis.expression.diff.ExpressionAnalysisResultSetService;
import ubic.gemma.persistence.service.common.quantitationtype.QuantitationTypeService;
import ubic.gemma.persistence.service.expression.arrayDesign.ArrayDesignService;
import ubic.gemma.persistence.service.expression.bioAssay.BioAssayService;
import ubic.gemma.persistence.service.expression.biomaterial.BioMaterialService;
import ubic.gemma.persistence.service.expression.bioAssayData.ProcessedExpressionDataVectorService;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentMetaFileType;
import ubic.gemma.persistence.service.expression.experiment.CurationCommitRequest;
import ubic.gemma.persistence.service.expression.experiment.CurationCommitResult;
import ubic.gemma.persistence.service.expression.experiment.DesignCommitPlan;
import ubic.gemma.model.common.measurement.MeasurementValueObject;
import ubic.gemma.persistence.service.expression.experiment.ExpressionExperimentService;
import ubic.gemma.persistence.service.expression.experiment.GeeqService;
import ubic.gemma.persistence.service.expression.experiment.SingleCellExpressionExperimentService;
import ubic.gemma.persistence.service.genome.gene.GeneService;
import ubic.gemma.persistence.service.maintenance.TableMaintenanceUtil;
import ubic.gemma.persistence.util.*;
import ubic.gemma.rest.annotations.Costly;
import ubic.gemma.rest.annotations.CacheControl;
import ubic.gemma.rest.annotations.GZIP;
import ubic.gemma.rest.util.*;
import ubic.gemma.rest.util.OpenApiResponseTypes.*;
import ubic.gemma.rest.util.args.*;

import org.springframework.lang.Nullable;
import org.springframework.lang.NonNullApi;
import jakarta.ws.rs.*;
import jakarta.ws.rs.core.*;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import static ubic.gemma.core.analysis.preprocess.batcheffects.BatchEffectUtils.getBatchEffectType;
import static ubic.gemma.core.analysis.service.ExpressionDataFileUtils.*;
import static ubic.gemma.persistence.util.IdentifiableUtils.toIdentifiableSet;
import static ubic.gemma.rest.util.MediaTypeUtils.negotiate;
import static ubic.gemma.rest.util.MediaTypeUtils.withQuality;
import static ubic.gemma.rest.util.Responders.paginateByCursor;
import static ubic.gemma.rest.util.Responders.respond;
import static ubic.gemma.rest.util.Responders.sendfile;

/**
 * RESTful interface for datasets.
 *
 * @author tesarst
 */
@Service
@Path("/datasets")
@Slf4j
@Tag(name = "Datasets", description = "Expression experiments: metadata, samples, design, expression data and analyses")
public class DatasetsWebService {

    public static final String TEXT_TAB_SEPARATED_VALUES_UTF8 = "text/tab-separated-values; charset=UTF-8";
    public static final MediaType TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE = new MediaType( "text", "tab-separated-values", "UTF-8" );

    /**
     * <a href="https://www.10xgenomics.com/support/software/cell-ranger/latest/analysis/outputs/cr-outputs-mex-matrices">Cell Ranger Feature Barcode Matrices (MEX Format)</a>
     */
    public static final String APPLICATION_10X_MEX = "application/vnd.10xgenomics.mex";
    public static final MediaType APPLICATION_10X_MEX_TYPE = new MediaType( "application", "vnd.10xgenomics.mex" );

    private static final String SEARCH_TIMEOUT_DESCRIPTION = "The search has timed out. This can only occur if the `search` parameter is provided. It can generally be resolved by reattempting the search 30 seconds later. Lookup the `Retry-After` header for the recommended delay.";

    private static final int MAX_DATASETS_CATEGORIES = 200;
    private static final int MAX_DATASETS_ANNOTATIONS = 5000;

    // fields allowed to be excluded
    private static final Set<String> SCD_ALLOWED_EXCLUDE_FIELDS = new HashSet<>( Arrays.asList( "cellIds", "bioAssayIds", "cellTypeAssignments.cellTypeIds", "cellLevelCharacteristics.characteristicIds" ) );
    private static final Set<String> CTA_ALLOWED_EXCLUDE_FIELDS = Collections.singleton( "cellTypeIds" );
    private static final Set<String> ANNOTATION_ALLOWED_EXCLUDE_FIELDS = Collections.singleton( "parentTerms" );
    private static final Set<String> SAMPLES_ALLOWED_EXCLUDE_FIELDS = Collections.singleton( "sample.statements" );

    /**
     * Page size the sample listings use when cursor mode is selected without a {@code limit}.
     * <p>
     * Declared as a {@link String} because it is also spliced into the {@code @Parameter} description, and an
     * annotation value has to be a compile-time constant. {@link #DEFAULT_CURSOR_LIMIT} parses it so the number
     * is written once.
     * <p>
     * This is deliberately not a {@code @DefaultValue("20")} on the parameter: a {@code @DefaultValue} makes
     * "no limit was sent" and "limit=20 was sent" arrive at the method as the same value, and the sample
     * listings have to tell them apart — the first is the unpaginated legacy body, the second selects cursor
     * mode. See {@link #cursorLimit(LimitArg)}.
     */
    private static final String DEFAULT_CURSOR_LIMIT_DOC = "20";
    private static final int DEFAULT_CURSOR_LIMIT = Integer.parseInt( DEFAULT_CURSOR_LIMIT_DOC );

    @Autowired
    private ExpressionExperimentService expressionExperimentService;

    /**
     * Only used to hand the stored GEO document to the serializer as an object rather than a
     * string; it parses what we wrote ourselves, so it needs no configuration.
     */
    private final ObjectMapper sourceMetadataMapper = new ObjectMapper();

    /**
     * Reads {@code AUDIT_EVENT.PAYLOAD} back into its record type.
     * <p>
     * Every payload record has to be registered, not just the one this class reads. {@code AuditEventPayload}
     * carries {@code @JsonTypeInfo(use = NAME)} with no {@code @JsonSubTypes} list, so a mapper that has not been
     * told about a record cannot resolve its type id -- and the pipeline-status read walks the latest event of
     * EVERY step, most of which carry a payload of some other type. Registering only the one being looked for
     * turns each of those into a parse failure and a warning per dataset per read.
     * <p>
     * Unknown properties are ignored so that a payload written by a newer build -- one that has added a field --
     * still deserialises here.
     */
    private static final ObjectMapper auditPayloadMapper = newAuditPayloadMapper();

    private static ObjectMapper newAuditPayloadMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.configure( DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false );
        mapper.registerSubtypes( DifferentialExpressionAnalysisPayload.class, ProcessedVectorComputationPayload.class,
                ReleaseDetailsUpdatePayload.class, SampleCorrelationAnalysisPayload.class, SampleRemovalPayload.class,
                SingleCellAggregationPayload.class, SingleCellSubSetsCreatedPayload.class );
        return mapper;
    }
    @Autowired
    private ExpressionDataFileService expressionDataFileService;
    @Autowired
    private ArrayDesignService arrayDesignService;
    @Autowired
    private ProcessedExpressionDataVectorService processedExpressionDataVectorService;
    @Autowired
    private SVDService svdService;
    @Autowired
    private SampleCoexpressionAnalysisService sampleCoexpressionAnalysisService;
    @Autowired
    private DifferentialExpressionAnalysisService differentialExpressionAnalysisService;
    @Autowired
    private QuantitationTypeArgService quantitationTypeArgService;
    @Autowired
    private OntologyService ontologyService;
    @Autowired
    private ExpressionExperimentReportService expressionExperimentReportService;
    @Autowired
    private DatasetArgService datasetArgService;
    @Autowired
    private TaxonArgService taxonArgService;
    @Autowired
    private GeneArgService geneArgService;
    @Autowired
    private GeneService geneService;
    @Autowired
    private DifferentialExpressionResultService differentialExpressionResultService;
    @Autowired
    private TableMaintenanceUtil tableMaintenanceUtil;
    @Autowired
    private ExpressionExperimentBatchInformationService expressionExperimentBatchInformationService;
    @Autowired
    private DifferentialExpressionAnalysisResultListFileService differentialExpressionAnalysisResultListFileService;
    @Autowired
    private ExpressionAnalysisResultSetService expressionAnalysisResultSetService;
    @Autowired
    private SingleCellExpressionExperimentService singleCellExpressionExperimentService;
    @Autowired
    private AccessDecisionManager accessDecisionManager;
    @Autowired
    private QuantitationTypeService quantitationTypeService;
    @Autowired
    private EntityUrlBuilder entityUrlBuilder;
    @Autowired
    private AuditEventService auditEventService;
    @Autowired
    private AuditTrailService auditTrailService;
    @Autowired
    private AnnotationSetsWebService annotationSetsWebService;

    @Autowired
    private CurationLockService curationLockService;
    /** Used by the snapshot/restore pair to load a stored payload; the delegating routes go through the web service above. */
    @Autowired
    private AnnotationSetService annotationSetService;

    @Autowired
    private CurationDecisionService curationDecisionService;
    @Autowired
    private AnnotationSetTriageService annotationSetTriageService;
    @Autowired
    private SecurityService securityService;
    @Autowired
    private TaskRunningService taskRunningService;
    @Autowired
    private GeeqService geeqService;
    @Autowired
    private TicketsWebService ticketsWebService;
    @Autowired
    private GroupsWebService groupsWebService;
    @Autowired
    private TicketService ticketService;
    @Autowired
    private UserManager userManager;
    @Autowired
    private BioAssayService bioAssayService;
    @Autowired
    private BioMaterialService bioMaterialService;
    @Autowired
    private OutlierFlaggingService outlierFlaggingService;

    @Autowired
    private BioAssayMetadataService bioAssayMetadataService;
    @Autowired
    private OutlierDetectionService outlierDetectionService;
    @Autowired
    private SequencingQcMetricsService sequencingQcMetricsService;
    @Autowired
    private FactorValueService factorValueService;
    @Autowired
    private FactorValueNeedsAttentionService factorValueNeedsAttentionService;
    @Autowired
    private ExpressionDataDeleterService expressionDataDeleterService;
    @Autowired
    private BibliographicReferenceService bibliographicReferenceService;
    @Autowired
    private PublicationAssociationService publicationAssociationService;
    @Autowired
    private OntologyTermValidator ontologyTermValidator;

    /**
     * When {@code true} (default), a term URI that resolves nowhere (Gemma nor OLS) because OLS could not be
     * reached is treated as a blocking validation failure. When {@code false}, such unverified terms are
     * allowed through (a transient OLS outage does not block curators), while genuine mismatches and
     * fabricated URIs are still rejected.
     */
    @org.springframework.beans.factory.annotation.Value("${gemma.ontology.validation.olsFailClosed}")
    private boolean ontologyValidationOlsFailClosed;

    @Context
    private UriInfo uriInfo;

    @GZIP
    @GET
    @CacheControl(maxAge = 1200)
    @CacheControl(isPrivate = true, authorities = { "GROUP_USER" })
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve all datasets", responses = {
            @ApiResponse(responseCode = "200", description = "The matching datasets, paginated. `searchResult` carries the score and highlights when a `query` was given, and is absent otherwise.", useReturnTypeSchema = true, content = @Content()),
            @ApiResponse(responseCode = "503", description = SEARCH_TIMEOUT_DESCRIPTION,
                    headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
    })
    public QueriedAndFilteredAndInferredAndPaginatedResponseDataObject<ExpressionExperimentWithSearchResultValueObject> getDatasets( // Params:
            @Parameter(description = "If specified, `sort` will default to `-searchResult.score` instead of `+id`. Note that sorting by `searchResult.score` is only valid if a query is specified.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filterArg, // Optional, default null
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") @DefaultValue("0") OffsetArg offsetArg, // Optional, default 0
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limitArg, // Optional, default 20
            @Parameter(description = "Order the results by a property: `+` for ascending, `-` for descending.", schema = @Schema(defaultValue = "+id")) @QueryParam("sort") SortArg<ExpressionExperiment> sortArg // Optional, default +id
    ) {
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filters = datasetArgService.getFilters( filterArg, null, inferredTerms );
        int offset = offsetArg.getValue();
        int limit = limitArg.getValue();
        Slice<ExpressionExperimentWithSearchResultValueObject> payload;
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        if ( query != null ) {
            List<Long> ids;
            Sort sort;
            if ( sortArg == null || sortArg.getValue().getOrderBy().equals( "searchResult.score" ) ) {
                Sort.Direction direction;
                if ( sortArg != null ) {
                    direction = sortArg.getValue().getDirection() == SortArg.Sort.Direction.ASC ? Sort.Direction.ASC : Sort.Direction.DESC;
                } else {
                    direction = Sort.Direction.DESC;
                }
                sort = Sort.by( null, "searchResult.score", direction, Sort.NullMode.LAST );
                ids = new ArrayList<>( expressionExperimentService.loadIdsWithCache( filters, null ) );
                Map<Long, Double> scoreById = new HashMap<>();
                ids.retainAll( datasetArgService.getIdsForSearchQuery( query, scoreById, warnings ) );
                // sort is stable, so the order of IDs with the same score is preserved
                ids.sort( Comparator.comparing( scoreById::get, direction == Sort.Direction.ASC ? Comparator.naturalOrder() : Comparator.reverseOrder() ) );
            } else {
                sort = datasetArgService.getSort( sortArg );
                ids = new ArrayList<>( expressionExperimentService.loadIdsWithCache( filters, sort ) );
                ids.retainAll( datasetArgService.getIdsForSearchQuery( query, warnings ) );
            }

            // slice the ranked IDs
            List<Long> idsSlice = sliceIds( ids, offset, limit );

            // now highlight the results in the slice. With the Phase-3 Step-5 wiring, the
            // HibernateSearchSource projects the projectable text fields of each hit and routes
            // them through this Highlighter; DefaultHighlighter returns the matched value verbatim
            // under its field name (no span tagging yet — that pairs with the Step-6 reindex when
            // we flip fields to highlightable = Highlightable.ANY for the HS 7 native projection).
            ubic.gemma.core.search.Highlighter highlighter = new ubic.gemma.core.search.DefaultHighlighter();
            List<SearchResult<ExpressionExperiment>> results = datasetArgService.getResultsForSearchQuery( query, highlighter, warnings );
            Map<Long, SearchResult<ExpressionExperiment>> resultById = results.stream().collect( Collectors.toMap( SearchResult::getResultId, e -> e ) );

            List<ExpressionExperimentValueObject> vos = expressionExperimentService.loadValueObjectsByIdsWithRelationsAndCache( idsSlice );
            payload = new Slice<>( vos, sort, offset, limit, ( long ) ids.size() )
                    .map( vo -> {
                        EntityUrlBuilder.EntityUrl<?> entityUrl = getResultObjectUrlSafely( resultById.get( vo.getId() ) );
                        return new ExpressionExperimentWithSearchResultValueObject( vo, resultById.get( vo.getId() ), entityUrl.toUriString(), entityUrl.isExternal() );
                    } );
        } else {
            Sort sort = sortArg != null ? datasetArgService.getSort( sortArg ) : datasetArgService.getSort( SortArg.valueOf( "+id" ) );
            payload = expressionExperimentService.loadValueObjectsWithCache( filters, sort, offset, limit )
                    .map( ExpressionExperimentWithSearchResultValueObject::new );
        }
        return paginate( payload, query != null ? query.getValue() : null, filters, new String[] { "id" }, inferredTerms )
                .addWarnings( warnings, "query", LocationType.QUERY );
    }

    @Value
    @EqualsAndHashCode(callSuper = true)
    public static class ExpressionExperimentWithSearchResultValueObject extends ExpressionExperimentValueObject {

        @Nullable
        @JsonInclude(JsonInclude.Include.NON_NULL)
        SearchWebService.SearchResultValueObject<ExpressionExperimentValueObject> searchResult;

        public ExpressionExperimentWithSearchResultValueObject( ExpressionExperimentValueObject vo ) {
            super( vo );
            this.searchResult = null;
        }

        public ExpressionExperimentWithSearchResultValueObject( ExpressionExperimentValueObject vo, @Nullable SearchResult<ExpressionExperiment> result, String resultObjectUrl, boolean resultObjectUrlExternal ) {
            super( vo );
            if ( result != null ) {
                this.searchResult = new SearchWebService.SearchResultValueObject<>( result.withResultObject( null ), resultObjectUrl, resultObjectUrlExternal );
            } else {
                this.searchResult = null;
            }
        }
    }

    @Nullable
    private EntityUrlBuilder.EntityUrl<?> getResultObjectUrlSafely( SearchResult<?> searchResult ) {
        try {
            return entityUrlBuilder
                    .fromHostUrl()
                    .entity( searchResult.getResultType(), searchResult.getResultId() )
                    .rest();
        } catch ( UnsupportedEntityUrlException e ) {
            return null;
        }
    }

    /**
     * Typeahead-style search for datasets. Wraps the global {@link ubic.gemma.core.search.SearchService}
     * filtered to {@link ExpressionExperiment} and projects each hit to a thin
     * {@link DatasetSearchHitValueObject}. Intended for the curation-UI browser import dialog
     * (see {@code GEMMA_UI_ENDPOINT_GAP.md} §3i).
     *
     * @deprecated redundant with {@code GET /datasets?query=...} (the paginated catalogue runs the
     * same search), which every known client uses instead — no caller of this endpoint was found
     * across gemma-ui, gemma-curation-agents, or gemma.R. Scheduled for removal in the 2.10 release.
     */
    @Deprecated
    @GET
    @Path("/search")
    @Costly("search")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(operationId = "searchDatasetsTypeahead",
            summary = "Typeahead search for datasets by short name, accession, or title",
            deprecated = true,
            description = "Deprecated: use `GET /datasets?query=...` instead (same search, paginated); scheduled for removal in 2.10. "
                    + "Returns a thin list of dataset hits ranked by search score.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The matching datasets as thin hits, ranked by search score.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The query parameter is missing or invalid.", content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "503", description = SEARCH_TIMEOUT_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public ResponseDataObject<List<DatasetSearchHitValueObject>> searchDatasets(
            @Parameter(description = "The search query (e.g. a short name, accession, or fragment of the title). Required.", required = true) @QueryParam("query") QueryArg query,
            @Parameter(description = "Maximum number of hits to return.", schema = @Schema(type = "integer", defaultValue = "20", minimum = "1")) @QueryParam("limit") @DefaultValue("20") LimitArg limit
    ) {
        if ( query == null ) {
            throw new BadRequestException( "A query must be supplied." );
        }
        int max = limit.getValue( SearchWebService.MAX_SEARCH_RESULTS );
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        // SearchService already returns hits ordered by descending score.
        List<SearchResult<ExpressionExperiment>> results = datasetArgService.getResultsForSearchQuery( query, null, warnings );
        List<Long> idsRanked = results.stream()
                .map( SearchResult::getResultId )
                .limit( max )
                .collect( Collectors.toList() );
        if ( idsRanked.isEmpty() ) {
            return respond( Collections.<DatasetSearchHitValueObject>emptyList() )
                    .addWarnings( warnings, "query", LocationType.QUERY );
        }
        Map<Long, Double> scoreById = new HashMap<>();
        for ( SearchResult<ExpressionExperiment> r : results ) {
            scoreById.putIfAbsent( r.getResultId(), r.getScore() );
        }
        // ACL filtering is applied by the @Secured annotation on this loader; results the
        // caller cannot read are silently dropped, matching the global /search behaviour.
        List<ExpressionExperimentValueObject> vos = expressionExperimentService.loadValueObjectsByIds( idsRanked, true );
        List<DatasetSearchHitValueObject> hits = vos.stream()
                .map( vo -> new DatasetSearchHitValueObject( vo, scoreById.get( vo.getId() ) ) )
                .collect( Collectors.toList() );
        return respond( hits ).addWarnings( warnings, "query", LocationType.QUERY );
    }

    /**
     * Thin dataset projection for the typeahead {@code /datasets/search} endpoint. Carries
     * only the fields the curation-UI browser import dialog needs to render a result chip
     * (short name + title + taxon + score), to keep the payload small enough for
     * keystroke-rate fetching.
     */
    @Value
    public static class DatasetSearchHitValueObject {

        Long id;
        @Nullable
        String shortName;
        @Nullable
        String name;
        @Nullable
        String accession;
        /** Common name of the taxon, suitable for a typeahead chip. */
        @Nullable
        String taxon;
        @Nullable
        Long taxonId;
        /** Search relevance score; higher is better. May be null if the hit was not directly scored. */
        @Nullable
        Double score;

        public DatasetSearchHitValueObject( ExpressionExperimentValueObject vo, @Nullable Double score ) {
            this.id = vo.getId();
            this.shortName = vo.getShortName();
            this.name = vo.getName();
            this.accession = vo.getAccession();
            this.taxon = vo.getTaxon();
            this.taxonId = vo.getTaxonObject() != null ? vo.getTaxonObject().getId() : null;
            this.score = score;
        }
    }

    @GET
    @Path("/count")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Count datasets matching the provided query and filter", responses = {
            @ApiResponse(responseCode = "200", description = "The number of datasets matching the query and filter.", useReturnTypeSchema = true, content = @Content()),
            @ApiResponse(responseCode = "503", description = SEARCH_TIMEOUT_DESCRIPTION,
                    headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
    })
    public ResponseDataObject<Long> getNumberOfDatasets(
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter
    ) {
        Filters filters = datasetArgService.getFilters( filter );
        Set<Long> extraIds;
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        if ( query != null ) {
            extraIds = datasetArgService.getIdsForSearchQuery( query, warnings );
        } else {
            extraIds = null;
        }
        return respond( expressionExperimentService.countWithCache( filters, extraIds ) )
                .addWarnings( warnings, "query", LocationType.QUERY );
    }

    @GET
    @Path("/samples/count")
    @CacheControl(maxAge = 1200)
    @CacheControl(isPrivate = true, authorities = { "GROUP_USER" })
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Count distinct biomaterials (samples) across datasets matching the provided filter",
            description = "Corpus-wide sample-count aggregate, used by the public home page tile. "
                    + "Same `filter` grammar as `GET /datasets`. Cached on the same TTL as the other usage-stats endpoints.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The number of distinct biomaterials across the matching datasets — distinct, so a sample shared by several datasets counts once.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<Long> getNumberOfSamples(
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter
    ) {
        Filters filters = datasetArgService.getFilters( filter );
        return respond( expressionExperimentService.countBioMaterials( filters ) );
    }

    public interface UsageStatistics {
        Long getNumberOfExpressionExperiments();
    }

    @GZIP
    @GET
    @Path("/platforms")
    @CacheControl(maxAge = 1200)
    @CacheControl(isPrivate = true, authorities = { "GROUP_USER" })
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve usage statistics of platforms among datasets matching the provided query and filter",
            description = "Usage statistics are aggregated across experiment tags, samples and factor values mentioned in the experimental design.", responses = {
            @ApiResponse(responseCode = "200", description = "Each platform used by the matching datasets, with how many of them use it.", useReturnTypeSchema = true, content = @Content()),
            @ApiResponse(responseCode = "503", description = SEARCH_TIMEOUT_DESCRIPTION,
                    headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
    })
    public QueriedAndFilteredAndInferredAndLimitedResponseDataObject<ArrayDesignWithUsageStatisticsValueObject> getDatasetsPlatformsUsageStatistics(
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("50") LimitArg limit
    ) {
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filters = datasetArgService.getFilters( filter, null, inferredTerms );
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        Set<Long> extraIds;
        if ( query != null ) {
            extraIds = datasetArgService.getIdsForSearchQuery( query, warnings );
        } else {
            extraIds = null;
        }
        Integer l = limit.getValueNoMaximum();
        Map<TechnologyType, Long> tts = expressionExperimentService.getTechnologyTypeUsageFrequency( filters, extraIds );
        Map<ArrayDesign, Long> ads = expressionExperimentService.getArrayDesignUsedOrOriginalPlatformUsageFrequency( filters, extraIds, l );
        List<ArrayDesignValueObject> adsVos = arrayDesignService.loadValueObjects( ads.keySet() );
        Map<Long, Long> countsById = ads.entrySet().stream().collect( Collectors.toMap( e -> e.getKey().getId(), Map.Entry::getValue ) );
        List<ArrayDesignWithUsageStatisticsValueObject> results =
                adsVos.stream()
                        .map( e -> new ArrayDesignWithUsageStatisticsValueObject( e, countsById.get( e.getId() ), tts.getOrDefault( TechnologyType.valueOf( e.getTechnologyType() ), 0L ) ) )
                        .sorted( Comparator.comparing( UsageStatistics::getNumberOfExpressionExperiments, Comparator.reverseOrder() ) )
                        .collect( Collectors.toList() );
        return top( results, query != null ? query.getValue() : null, filters, new String[] { "id" }, Sort.by( null, "numberOfExpressionExperiments", Sort.Direction.DESC, Sort.NullMode.LAST, "numberOfExpressionExperiments" ), l, inferredTerms )
                .addWarnings( warnings, "query", LocationType.QUERY );
    }

    @GET
    @Path("/platforms/refresh")
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(
            summary = "Retrieve refreshed experiment-to-platform associations.",
            security = {
                    @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" })
            },
            responses = { @ApiResponse(responseCode = "201", description = "The refreshed experiment-to-platform associations. This GET rebuilds cached state, which is why it answers 201 rather than 200.", content = @Content(schema = @Schema(ref = "QueriedAndFilteredAndInferredAndLimitedResponseDataObjectArrayDesignWithUsageStatisticsValueObject"))) })
    public Response refreshDatasetsPlatforms(
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("50") LimitArg limit
    ) {
        tableMaintenanceUtil.evictEe2AdQueryCache();
        return Response.created( URI.create( "/datasets/platforms" ) )
                .entity( getDatasetsPlatformsUsageStatistics( query, filter, limit ) )
                .build();
    }

    @Value
    public static class CategoryWithUsageStatisticsValueObject implements UsageStatistics {
        /**
         * Named to match {@link ubic.gemma.model.common.description.Characteristic} and the curation
         * write side, which both say {@code category} / {@code categoryUri}. This route said
         * {@code className} / {@code classUri} for the same thing, so a caller reading categories here
         * and filtering datasets by them was using two vocabularies for one concept.
         */
        String categoryUri;
        String category;
        Long numberOfExpressionExperiments;
    }

    @GET
    @Path("/categories")
    @CacheControl(maxAge = 1200)
    @CacheControl(isPrivate = true, authorities = { "GROUP_USER" })
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve usage statistics of categories among datasets matching the provided query and filter",
            description = "Usage statistics are aggregated across experiment tags, samples and factor values mentioned in the experimental design.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Each annotation category used by the matching datasets, with how many of them use it.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "503", description = SEARCH_TIMEOUT_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public QueriedAndFilteredAndInferredAndLimitedResponseDataObject<CategoryWithUsageStatisticsValueObject> getDatasetsCategoriesUsageStatistics(
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limit,
            @Parameter(description = "Excluded category URIs.", hidden = true) @QueryParam("excludedCategories") StringArrayArg excludedCategoryUris,
            @Parameter(description = "Exclude free-text categories (i.e. those with null URIs).", hidden = true) @QueryParam("excludeFreeTextCategories") @DefaultValue("false") Boolean excludeFreeTextCategories,
            @Parameter(description = "Excluded term URIs; this list is expanded with subClassOf inference.", hidden = true) @QueryParam("excludedTerms") StringArrayArg excludedTermUris,
            @Parameter(description = "Exclude free-text terms (i.e. those with null URIs).", hidden = true) @QueryParam("excludeFreeTextTerms") @DefaultValue("false") Boolean excludeFreeTextTerms,
            @Parameter(description = "Exclude uncategorized terms.", hidden = true) @QueryParam("excludeUncategorizedTerms") @DefaultValue("false") Boolean excludeUncategorizedTerms,
            @Parameter(description = "Retain the categories applicable to terms mentioned in the `filter` parameter even if they are excluded by `excludedCategories` or `excludedTerms`.", hidden = true) @QueryParam("retainMentionedTerms") @DefaultValue("false") Boolean retainMentionedTerms
    ) {
        // ensure that implied terms are retained in the usage frequency
        Collection<OntologyTerm> mentionedTerms = retainMentionedTerms ? new HashSet<>() : null;
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filters = datasetArgService.getFilters( filter, mentionedTerms, inferredTerms );
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        Set<Long> extraIds;
        if ( query != null ) {
            extraIds = datasetArgService.getIdsForSearchQuery( query, warnings );
        } else {
            extraIds = null;
        }
        int maxResults = limit.getValue( MAX_DATASETS_CATEGORIES );
        List<CategoryWithUsageStatisticsValueObject> results = expressionExperimentService.getCategoriesUsageFrequency(
                        filters,
                        extraIds,
                        datasetArgService.getExcludedUris( excludedCategoryUris, excludeFreeTextCategories, excludeUncategorizedTerms ),
                        datasetArgService.getExcludedUris( excludedTermUris, excludeFreeTextTerms, excludeUncategorizedTerms ),
                        mentionedTerms != null ? mentionedTerms.stream().map( OntologyTerm::getUri ).collect( Collectors.toSet() ) : null,
                        maxResults )
                .entrySet()
                .stream()
                .map( e -> new CategoryWithUsageStatisticsValueObject( e.getKey().getCategoryUri(), e.getKey().getCategory(), e.getValue() ) )
                .sorted( Comparator.comparing( UsageStatistics::getNumberOfExpressionExperiments, Comparator.reverseOrder() ) )
                .collect( Collectors.toList() );
        return top( results, query != null ? query.getValue() : null, filters, new String[] { "categoryUri", "category" }, Sort.by( null, "numberOfExpressionExperiments", Sort.Direction.DESC, Sort.NullMode.LAST, "numberOfExpressionExperiments" ), maxResults, inferredTerms )
                .addWarnings( warnings, "query", LocationType.QUERY );
    }

    @Value
    @EqualsAndHashCode(callSuper = true)
    @JsonIgnoreProperties({ "expressionExperimentCount", "numberOfSwitchedExpressionExperiments" })
    public static class ArrayDesignWithUsageStatisticsValueObject extends ArrayDesignValueObject implements UsageStatistics {

        Long numberOfExpressionExperimentsForTechnologyType;

        public ArrayDesignWithUsageStatisticsValueObject( ArrayDesignValueObject arrayDesign, Long numberOfExpressionExperiments, Long numberOfExpressionExperimentsForTechnologyType ) {
            super( arrayDesign );
            setExpressionExperimentCount( numberOfExpressionExperiments );
            this.numberOfExpressionExperimentsForTechnologyType = numberOfExpressionExperimentsForTechnologyType;
        }
    }

    @GET
    @GZIP
    @CacheControl(maxAge = 1200)
    @CacheControl(isPrivate = true, authorities = { "GROUP_USER" })
    @Path("/annotations")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve usage statistics of annotations among datasets matching the provided query and filter",
            description = "Usage statistics are aggregated across experiment tags, samples and factor values mentioned in the experimental design.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Each annotation term used by the matching datasets, with how many of them use it.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "503", description = SEARCH_TIMEOUT_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public QueriedAndFilteredAndInferredAndLimitedResponseDataObject<AnnotationWithUsageStatisticsValueObject> getDatasetsAnnotationsUsageStatistics(
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter,
            @Parameter(description = "List of fields to exclude from the payload. Only `parentTerms` can be excluded.") @QueryParam("exclude") ExcludeArg<AnnotationWithUsageStatisticsValueObject> exclude,
            @Parameter(description = "Maximum number of annotations to returned; capped at " + MAX_DATASETS_ANNOTATIONS + ".", schema = @Schema(type = "integer", minimum = "1", maximum = "" + MAX_DATASETS_ANNOTATIONS)) @QueryParam("limit") LimitArg limitArg,
            @Parameter(description = "Minimum number of associated datasets to report an annotation. If used, the limit will default to " + MAX_DATASETS_ANNOTATIONS + ".") @QueryParam("minFrequency") Integer minFrequency,
            @Parameter(description = "A category URI to restrict reported annotations. If unspecified, annotations from all categories are reported. If empty, uncategorized terms are reported.") @QueryParam("category") String category,
            @Parameter(description = "Excluded category URIs.", hidden = true) @QueryParam("excludedCategories") StringArrayArg excludedCategoryUris,
            @Parameter(description = "Exclude free-text categories (i.e. those with null URIs).", hidden = true) @QueryParam("excludeFreeTextCategories") @DefaultValue("false") Boolean excludeFreeTextCategories,
            @Parameter(description = "Excluded term URIs; this list is expanded with subClassOf inference.", hidden = true) @QueryParam("excludedTerms") StringArrayArg excludedTermUris,
            @Parameter(description = "Exclude free-text terms (i.e. those with null URIs).", hidden = true) @QueryParam("excludeFreeTextTerms") @DefaultValue("false") Boolean excludeFreeTextTerms,
            @Parameter(description = "Exclude uncategorized terms.", hidden = true) @QueryParam("excludeUncategorizedTerms") @DefaultValue("false") Boolean excludeUncategorizedTerms,
            @Parameter(description = "Retain terms mentioned in the `filter` parameter even if they don't meet the `minFrequency` threshold or are excluded via `excludedCategories` or `excludedTerms`.", hidden = true) @QueryParam("retainMentionedTerms") @DefaultValue("false") Boolean retainMentionedTerms,
            @Parameter(description = "Include statement predicates in usage statistics.", hidden = true) @QueryParam("includePredicates") @DefaultValue("false") Boolean includePredicates,
            @Parameter(description = "Include statement objects in usage statistics.", hidden = true) @QueryParam("includeObjects") @DefaultValue("false") Boolean includeObjects
    ) {
        boolean excludeParentTerms = exclude != null && exclude.getValue( ANNOTATION_ALLOWED_EXCLUDE_FIELDS ).contains( "parentTerms" );
        // if a minFrequency is requested, use the hard cap, otherwise use 100 as a reasonable default
        int limit = limitArg != null ? limitArg.getValue( MAX_DATASETS_ANNOTATIONS ) : minFrequency != null ? MAX_DATASETS_ANNOTATIONS : 100;
        if ( minFrequency != null && minFrequency < 0 ) {
            throw new BadRequestException( "Minimum frequency must be positive." );
        }
        // ensure that implied terms are retained in the usage frequency
        Collection<OntologyTerm> mentionedTerms = retainMentionedTerms ? new HashSet<>() : null;
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        List<Throwable> queryWarnings = new ArrayList<>();
        Set<Long> extraIds;
        if ( query != null ) {
            extraIds = datasetArgService.getIdsForSearchQuery( query, queryWarnings );
        } else {
            extraIds = null;
        }
        if ( category != null && category.isEmpty() ) {
            category = ExpressionExperimentService.UNCATEGORIZED;
        }
        int timeoutMs = 30000;
        StopWatch timer = StopWatch.createStarted();
        Filters filters;
        List<ExpressionExperimentService.CharacteristicWithUsageStatisticsAndOntologyTerm> initialResults;
        try {
            filters = datasetArgService.getFilters( filter, mentionedTerms, inferredTerms, Math.max( timeoutMs - timer.getTime(), 0 ), TimeUnit.MILLISECONDS );
            initialResults = expressionExperimentService.getAnnotationsUsageFrequency(
                    filters,
                    extraIds,
                    category,
                    datasetArgService.getExcludedUris( excludedCategoryUris, excludeFreeTextCategories, excludeUncategorizedTerms ),
                    datasetArgService.getExcludedUris( excludedTermUris, excludeFreeTextTerms, excludeUncategorizedTerms ),
                    minFrequency != null ? minFrequency : 0,
                    mentionedTerms != null ? mentionedTerms.stream().map( OntologyTerm::getUri ).collect( Collectors.toSet() ) : null,
                    limit,
                    includePredicates, includeObjects,
                    Math.max( timeoutMs - timer.getTime(), 0 ),
                    TimeUnit.MILLISECONDS );
        } catch ( TimeoutException e ) {
            throw new ServiceUnavailableException( DateUtils.addSeconds( new Date(), 30 ), e );
        }
        List<AnnotationWithUsageStatisticsValueObject> results = new ArrayList<>();
        if ( !excludeParentTerms ) {
            // cache for visited parents (if two term share the same parent, we can save significant time generating the ancestors)
            Map<OntologyTerm, Set<OntologyTermValueObject>> visited = new HashMap<>();
            for ( ExpressionExperimentService.CharacteristicWithUsageStatisticsAndOntologyTerm e : initialResults ) {
                Set<OntologyTermValueObject> parentTerms;
                if ( e.getTerm() != null && timer.getTime() < timeoutMs ) {
                    try {
                        parentTerms = getParentTerms( e.getTerm(), visited, Math.max( timeoutMs - timer.getTime(), 0 ) );
                    } catch ( TimeoutException ex ) {
                        log.warn( "Populating parent terms timed out, will stop populating those for the remaining results.", ex );
                        parentTerms = null;
                    }
                } else {
                    parentTerms = null;
                }
                results.add( new AnnotationWithUsageStatisticsValueObject( e.getCharacteristic(), e.getNumberOfExpressionExperiments(), parentTerms ) );
            }
        } else {
            for ( ExpressionExperimentService.CharacteristicWithUsageStatisticsAndOntologyTerm e : initialResults ) {
                results.add( new AnnotationWithUsageStatisticsValueObject( e.getCharacteristic(), e.getNumberOfExpressionExperiments(), null ) );
            }
        }
        return top( results, query != null ? query.getValue() : null, filters, new String[] { "categoryUri", "category", "valueUri", "value" },
                Sort.by( null, "numberOfExpressionExperiments", Sort.Direction.DESC, Sort.NullMode.LAST, "numberOfExpressionExperiments" ),
                limit, inferredTerms )
                .addWarnings( queryWarnings, "query", LocationType.QUERY );
    }

    private Set<OntologyTermValueObject> getParentTerms( OntologyTerm c, Map<OntologyTerm, Set<OntologyTermValueObject>> visited, long timeoutMs ) throws TimeoutException {
        return getParentTerms( c, new LinkedHashSet<>(), visited, timeoutMs, StopWatch.createStarted() );
    }

    private Set<OntologyTermValueObject> getParentTerms( OntologyTerm c, LinkedHashSet<OntologyTerm> stack, Map<OntologyTerm, Set<OntologyTermValueObject>> visited, long timeoutMs, StopWatch timer ) throws TimeoutException {
        Set<OntologyTermValueObject> results = new HashSet<>();
        for ( OntologyTerm t : ontologyService.getParents( Collections.singleton( c ), true, true, Math.max( timeoutMs - timer.getTime(), 0 ), TimeUnit.MILLISECONDS ) ) {
            Set<OntologyTermValueObject> parentVos;
            if ( stack.contains( t ) ) {
                log.debug( "Detected a cycle when visiting " + t + ": " + stack.stream()
                        .map( ot -> ot.equals( t ) ? ot + "*" : ot.toString() )
                        .collect( Collectors.joining( " -> " ) ) + " -> " + t + "*" );
                continue;
            } else if ( visited.containsKey( t ) ) {
                parentVos = visited.get( t );
            } else {
                stack.add( t );
                parentVos = getParentTerms( t, stack, visited, timeoutMs, timer );
                stack.remove( t );
                visited.put( t, parentVos );
            }
            results.add( new OntologyTermValueObject( t, parentVos ) );
        }
        return results;
    }

    @Value
    @EqualsAndHashCode(of = { "uri" })
    public static class OntologyTermValueObject {

        String uri;
        String name;
        Set<OntologyTermValueObject> parentTerms;

        public OntologyTermValueObject( OntologyTerm ontologyTerm, Set<OntologyTermValueObject> parentTerms ) {
            this.uri = ontologyTerm.getUri();
            this.name = ontologyTerm.getLabel();
            this.parentTerms = parentTerms;
        }
    }

    /**
     * This is an aggregated entity across value URI and value, thus the {@code id} and {@code objectClass} are omitted.
     */
    @Value
    @EqualsAndHashCode(callSuper = true)
    @JsonIgnoreProperties(value = { "id", "objectClass" })
    public static class AnnotationWithUsageStatisticsValueObject extends AnnotationValueObject implements UsageStatistics {

        /**
         * Number of times the characteristic is mentioned among matching datasets.
         */
        Long numberOfExpressionExperiments;

        /**
         * URIs of parent terms, or null if excluded.
         */
        @Nullable
        @JsonInclude(JsonInclude.Include.NON_NULL)
        Set<OntologyTermValueObject> parentTerms;

        public AnnotationWithUsageStatisticsValueObject( Characteristic c, Long numberOfExpressionExperiments, @Nullable Set<OntologyTermValueObject> parentTerms ) {
            super( c );
            this.numberOfExpressionExperiments = numberOfExpressionExperiments;
            this.parentTerms = parentTerms;
        }
    }

    @GET
    @Path("/annotations/count")
    @CacheControl(maxAge = 1200)
    @CacheControl(isPrivate = true, authorities = { "GROUP_USER" })
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Count distinct annotation terms in use, optionally constrained by category",
            description = "Returns the number of distinct value+valueUri annotation terms seen across datasets matching the filter. "
                    + "Pass `category` as either an ontology URI (e.g. `http://purl.obolibrary.org/obo/UBERON_0001062`) "
                    + "or a category label (e.g. `disease`, `organism part`, `cell type`, `treatment`); empty means uncategorized. "
                    + "By default free-text characteristics (those without a `valueUri`) are counted as distinct terms; pass "
                    + "`excludeFreeText=true` to restrict the count to ontology-backed terms — typically the right answer "
                    + "for an \"ontology terms in use\" tile (curator-submitted strings like `lung tissue` / `Lung` / "
                    + "`lung biopsy from patient 3` inflate the count otherwise). "
                    + "Cheaper than walking `GET /datasets/annotations` and counting the payload — backed by the same usage-frequency "
                    + "query with `maxResults=0` (unlimited).",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The number of distinct annotation terms in use.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "503", description = SEARCH_TIMEOUT_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public ResponseDataObject<Long> getNumberOfAnnotations(
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter,
            @Parameter(description = "Annotation category URI or label; empty for uncategorized; omitted for all categories.")
            @QueryParam("category") String category,
            @Parameter(description = "Minimum number of associated datasets per term (default 1).")
            @QueryParam("minFrequency") @DefaultValue("1") Integer minFrequency,
            @Parameter(description = "Exclude free-text characteristics (those with a null `valueUri`) from the count. Default false.")
            @QueryParam("excludeFreeText") @DefaultValue("false") Boolean excludeFreeText
    ) {
        if ( minFrequency < 0 ) {
            throw new BadRequestException( "Minimum frequency must be non-negative." );
        }
        if ( category != null && category.isEmpty() ) {
            category = ExpressionExperimentService.UNCATEGORIZED;
        }
        int timeoutMs = 30000;
        StopWatch timer = StopWatch.createStarted();
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Set<Long> extraIds;
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        if ( query != null ) {
            extraIds = datasetArgService.getIdsForSearchQuery( query, warnings );
        } else {
            extraIds = null;
        }
        // Same plumbing /datasets/annotations uses for `excludeFreeTextTerms`: appends the
        // FREE_TEXT sentinel to excludedTermUris so the DAO drops rows with null valueUri.
        Collection<String> excludedTermUris = datasetArgService.getExcludedUris( null, excludeFreeText, false );
        try {
            Filters filters = datasetArgService.getFilters( filter, null, inferredTerms, Math.max( timeoutMs - timer.getTime(), 0 ), TimeUnit.MILLISECONDS );
            List<ExpressionExperimentService.CharacteristicWithUsageStatisticsAndOntologyTerm> terms = expressionExperimentService.getAnnotationsUsageFrequency(
                    filters,
                    extraIds,
                    category,
                    null,
                    excludedTermUris,
                    minFrequency,
                    null,
                    0, // unlimited — we count rather than render
                    false, false,
                    Math.max( timeoutMs - timer.getTime(), 0 ),
                    TimeUnit.MILLISECONDS );
            return respond( ( long ) terms.size() )
                    .addWarnings( warnings, "query", LocationType.QUERY );
        } catch ( TimeoutException e ) {
            throw new ServiceUnavailableException( DateUtils.addSeconds( new Date(), 30 ), e );
        }
    }

    @GET
    @Path("/annotations/refresh")
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve refreshed dataset annotations.",
            responses = {
                    @ApiResponse(responseCode = "201", description = "The refreshed dataset annotations. This GET rebuilds cached state, which is why it answers 201 rather than 200.", content = @Content(schema = @Schema(ref = "QueriedAndFilteredAndInferredAndLimitedResponseDataObjectAnnotationWithUsageStatisticsValueObject")))
            })
    public Response refreshDatasetsAnnotations(
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter,
            @Parameter(description = "List of fields to exclude from the payload. Only `parentTerms` can be excluded.") @QueryParam("exclude") ExcludeArg<AnnotationWithUsageStatisticsValueObject> exclude,
            @Parameter(description = "Maximum number of annotations to returned; capped at " + MAX_DATASETS_ANNOTATIONS + ".", schema = @Schema(type = "integer", minimum = "1", maximum = "" + MAX_DATASETS_ANNOTATIONS)) @QueryParam("limit") LimitArg limitArg,
            @Parameter(description = "Minimum number of associated datasets to report an annotation. If used, the limit will default to " + MAX_DATASETS_ANNOTATIONS + ".") @QueryParam("minFrequency") Integer minFrequency,
            @Parameter(description = "A category URI to restrict reported annotations. If unspecified, annotations from all categories are reported. If empty, uncategorized terms are reported.") @QueryParam("category") String category,
            @Parameter(description = "Excluded category URIs.", hidden = true) @QueryParam("excludedCategories") StringArrayArg excludedCategoryUris,
            @Parameter(description = "Exclude free-text categories (i.e. those with null URIs).", hidden = true) @QueryParam("excludeFreeTextCategories") @DefaultValue("false") Boolean excludeFreeTextCategories,
            @Parameter(description = "Excluded term URIs; this list is expanded with subClassOf inference.", hidden = true) @QueryParam("excludedTerms") StringArrayArg excludedTermUris,
            @Parameter(description = "Exclude free-text terms (i.e. those with null URIs).", hidden = true) @QueryParam("excludeFreeTextTerms") @DefaultValue("false") Boolean excludeFreeTextTerms,
            @Parameter(description = "Exclude uncategorized terms.", hidden = true) @QueryParam("excludeUncategorizedTerms") @DefaultValue("false") Boolean excludeUncategorizedTerms,
            @Parameter(description = "Retain terms mentioned in the `filter` parameter even if they don't meet the `minFrequency` threshold or are excluded via `excludedCategories` or `excludedTerms`.", hidden = true) @QueryParam("retainMentionedTerms") @DefaultValue("false") Boolean retainMentionedTerms,
            @Parameter(description = "Include statement predicates in usage statistics.", hidden = true) @QueryParam("includePredicates") @DefaultValue("false") Boolean includePredicates,
            @Parameter(description = "Include statement objects in usage statistics.", hidden = true) @QueryParam("includeObjects") @DefaultValue("false") Boolean includeObjects
    ) {
        tableMaintenanceUtil.evictEe2CQueryCache();
        return Response.created( URI.create( "/datasets/annotations" ) )
                .entity( getDatasetsAnnotationsUsageStatistics( query, filter, exclude, limitArg, minFrequency, category, excludedCategoryUris, excludeFreeTextCategories, excludedTermUris, excludeFreeTextTerms, excludeUncategorizedTerms, retainMentionedTerms, includePredicates, includeObjects ) )
                .build();
    }

    @GET
    @Path("/taxa")
    @CacheControl(maxAge = 1200)
    @CacheControl(isPrivate = true, authorities = { "GROUP_USER" })
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve taxa usage statistics for datasets matching the provided query and filter", responses = {
            @ApiResponse(responseCode = "200", description = "Each taxon represented among the matching datasets, with how many of them it covers.", useReturnTypeSchema = true, content = @Content()),
            @ApiResponse(responseCode = "503", description = SEARCH_TIMEOUT_DESCRIPTION,
                    headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
    })
    public QueriedAndFilteredAndInferredResponseDataObject<TaxonWithUsageStatisticsValueObject> getDatasetsTaxaUsageStatistics(
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filterArg
    ) {
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filters = datasetArgService.getFilters( filterArg, null, inferredTerms );
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        Set<Long> extraIds;
        if ( query != null ) {
            extraIds = datasetArgService.getIdsForSearchQuery( query, warnings );
        } else {
            extraIds = null;
        }
        List<TaxonWithUsageStatisticsValueObject> payload = expressionExperimentService.getTaxaUsageFrequency( filters, extraIds )
                .entrySet().stream()
                .sorted( Map.Entry.comparingByValue( Comparator.reverseOrder() ) )
                .map( e -> new TaxonWithUsageStatisticsValueObject( e.getKey(), e.getValue() ) )
                .collect( Collectors.toList() );
        return all( payload, query != null ? query.getValue() : null, filters, new String[] { "id" },
                Sort.by( null, "numberOfExpressionExperiments", Sort.Direction.DESC, Sort.NullMode.LAST, "numberOfExpressionExperiments" ),
                inferredTerms )
                .addWarnings( warnings, "query", LocationType.QUERY );
    }

    @Value
    @EqualsAndHashCode(callSuper = true)
    public static class TaxonWithUsageStatisticsValueObject extends TaxonValueObject implements UsageStatistics {

        Long numberOfExpressionExperiments;

        public TaxonWithUsageStatisticsValueObject( Taxon taxon, Long numberOfExpressionExperiments ) {
            super( taxon );
            this.numberOfExpressionExperiments = numberOfExpressionExperiments;
        }
    }

    /**
     * Retrieves all datasets matching the given identifiers.
     *
     * @param datasetsArg a list of identifiers, separated by commas (','). Identifiers can either be the
     *                    ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                    is more efficient.
     *                    <p>
     *                    Only datasets that user has access to will be available.
     *                    </p>
     *                    <p>
     *                    Do not combine different identifiers in one query.
     *                    </p>
     */
    @GET
    @Path("/{dataset}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve datasets by their identifiers",
            description = "Supports two pagination modes. Legacy mode: pass `offset` (and `limit`); response includes `offset` and `totalElements`. "
                    + "Cursor mode (recommended for deep pagination and consistency under writes): pass an opaque `cursor` token from a previous response's `nextCursor` / `prevCursor` field. "
                    + "`offset` and `cursor` are mutually exclusive -- passing a non-null `cursor` selects cursor mode. "
                    + "In cursor mode the result is always sorted by ascending `id` (the user `sort` arg is currently ignored, pending the indexed-column audit in phase B); "
                    + "the path-derived dataset-id constraint is preserved on top of the user-supplied `?filter=`; `totalElements` is `null` by default (no count query per request). "
                    + "Mirrors GET /datasets/blacklisted step 1t.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The datasets the identifiers resolved to, in whichever pagination envelope the request selected.",
                            content = @Content(schema = @Schema(oneOf = {
                                    FilteredAndInferredAndPaginatedResponseDataObjectExpressionExperimentValueObject.class,
                                    FilteredAndInferredAndCursorPaginatedResponseDataObjectExpressionExperimentValueObject.class
                            }))),
            })
    public Object getDatasetsByIds( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArrayArg datasetsArg, // Optional
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter, // Optional, default null
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") @DefaultValue("0") OffsetArg offset, // Optional, default 0
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limit, // Optional, default 20
            @Parameter(description = "Order the results by a property: `+` for ascending, `-` for descending.") @QueryParam("sort") @DefaultValue("+id") SortArg<ExpressionExperiment> sort, // Optional, default +id
            @Parameter(description = "Opaque keyset-pagination cursor token; mutually exclusive with `offset`.")
            @QueryParam("cursor") CursorArg cursorArg
    ) {
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filters = datasetArgService.getFilters( filter, null, inferredTerms ).and( datasetArgService.getFilters( datasetsArg ) );
        if ( cursorArg != null ) {
            // Mutual-exclusion: a non-null cursor selects cursor mode. The default offset=0 is
            // not considered user-supplied (parallels step 1d /taxa/{taxon}/datasets and step 1t
            // /datasets/blacklisted). In cursor mode we currently force a +id sort
            // (DatasetArgService.getDatasetsByCursor) -- the DAO restricts cursors to
            // single-component id sorts until the index audit lands. The path-derived
            // dataset-id constraint composed into `filters` above still applies, so the
            // {dataset} path scope is enforced identically in both modes.
            CursorPage<ExpressionExperimentValueObject> page = datasetArgService.getDatasetsByCursor(
                    filters, cursorArg.getValue(), limit.getValue() );
            return new FilteredAndInferredAndCursorPaginatedResponseDataObject<>( page, filters, new String[] { "id" }, inferredTerms );
        }
        return paginate( expressionExperimentService::loadValueObjectsWithCache, filters, new String[] { "id" },
                datasetArgService.getSort( sort ), offset.getValue(), limit.getValue(), inferredTerms );
    }

    /**
     * Browse blacklisted datasets.
     */
    @GET
    @Path("/blacklisted")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Retrieve all blacklisted datasets", hidden = true,
            description = "Supports two pagination modes. Legacy mode: pass `offset` (and `limit`); response includes `offset` and `totalElements`. "
                    + "Cursor mode (recommended for deep pagination and consistency under writes): pass an opaque `cursor` token from a previous response's `nextCursor` / `prevCursor` field. "
                    + "`offset` and `cursor` are mutually exclusive -- passing a non-null `cursor` selects cursor mode. "
                    + "In cursor mode the result is always sorted by ascending `id` (the user `sort` arg is currently ignored, pending the indexed-column audit in phase B); "
                    + "the blacklist short-name/accession predicate is preserved on top of the user-supplied `?filter=`; `totalElements` is `null` by default (no count query per request). "
                    + "Mirrors GET /platforms/blacklisted step 1h.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The blacklisted datasets, in whichever pagination envelope the request selected.",
                            content = @Content(schema = @Schema(oneOf = {
                                    FilteredAndInferredAndPaginatedResponseDataObjectExpressionExperimentValueObject.class,
                                    FilteredAndInferredAndCursorPaginatedResponseDataObjectExpressionExperimentValueObject.class
                            }))),
            })
    public Object getBlacklistedDatasets(
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filterArg,
            @Parameter(description = "Order the results by a property: `+` for ascending, `-` for descending.") @QueryParam("sort") @DefaultValue("+id") SortArg<ExpressionExperiment> sortArg,
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") @DefaultValue("0") OffsetArg offset,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limit,
            @Parameter(description = "Opaque keyset-pagination cursor token; mutually exclusive with `offset`.")
            @QueryParam("cursor") CursorArg cursorArg ) {
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filters = datasetArgService.getFilters( filterArg, null, inferredTerms );
        if ( cursorArg != null ) {
            // Mutual-exclusion: a non-null cursor selects cursor mode. The default offset=0 is
            // not considered user-supplied (parallels step 1h /platforms/blacklisted). In cursor
            // mode we currently force a +id sort (DatasetArgService.getBlacklistedDatasetsByCursor) --
            // the DAO restricts cursors to single-component id sorts until the index audit lands.
            // The blacklist short-name/accession predicate is composed inside the DAO so the
            // blacklist scope is enforced identically in both modes.
            CursorPage<ExpressionExperimentValueObject> page = datasetArgService.getBlacklistedDatasetsByCursor(
                    filters, cursorArg.getValue(), limit.getValue() );
            return new FilteredAndInferredAndCursorPaginatedResponseDataObject<>( page, filters, new String[] { "id" }, inferredTerms );
        }
        return paginate( expressionExperimentService::loadBlacklistedValueObjects,
                filters, new String[] { "id" }, datasetArgService.getSort( sortArg ),
                offset.getValue(), limit.getValue(), inferredTerms );
    }

    /**
     * Retrieves platforms for the given dataset.
     *
     * @param datasetArg can either be the ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                   is more efficient. Only datasets that user has access to will be available.
     */
    @GET
    @Path("/{dataset}/platforms")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the platforms of a dataset",
            description = "By default, the platforms the dataset's assays are on NOW.\n\n"
                    + "`?original=true` answers the other question — what it was **originally submitted** on, "
                    + "before any platform switch. That is a list, not a single value: a dataset's assays need "
                    + "not have come from one submitted platform.\n\n"
                    + "A dataset that was never switched returns an **empty list** for `?original=true`, not its "
                    + "current platform. A platform recorded as an original that is also the one in use is a "
                    + "no-op switch and is excluded, so a non-empty answer always names something that actually "
                    + "changed.\n\n"
                    + "🛑 Do not read the original platform out of `GET /datasets/{id}/samples` instead. It is "
                    + "per-assay there, so the whole assay list comes with it — megabytes for a line of text on "
                    + "a large dataset — unless you remember to bound it with `?limit=`, and it answers the "
                    + "original-platform question only for the assays on the page you happened to ask for.",
            responses = {
            @ApiResponse(responseCode = "200", description = "The platforms the dataset's samples were run on.", useReturnTypeSchema = true, content = @Content()),
            @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<List<ArrayDesignValueObject>> getDatasetPlatforms( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg, // Required
            @Parameter(description = "Return the platforms the dataset was originally submitted on, rather than the ones in use. Empty when it was never switched.")
            @QueryParam("original") @DefaultValue("false") Boolean original
    ) {
        return respond( Boolean.TRUE.equals( original )
                ? datasetArgService.getOriginalPlatforms( datasetArg )
                : datasetArgService.getPlatforms( datasetArg ) );
    }

    /**
     * Retrieves the samples for the given dataset.
     *
     * @param datasetArg can either be the ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                   is more efficient. Only datasets that user has access to will be available.
     */
    @GET
    @GZIP
    @Path("/{dataset}/samples")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the samples of a dataset",
            description = "Legacy mode (neither `cursor` nor `limit`): returns the full unpaginated assay list in the existing shape. "
                    + "Cursor mode: send `limit` to get the first page, then pass the opaque `cursor` token from the response's `nextCursor` / `prevCursor` field to walk. "
                    + "`limit` alone is enough to start — you do not need a token in hand to ask for a short answer. "
                    + "For the library fields specifically, do not sample this route at all: `libraryStrategies` / `librarySelections` / `extractedMolecules` on the dataset payload give the distinct values with counts, for every sample, in no extra request. "
                    + "In cursor mode the result is always sorted by ascending `id` (cursor mode forces a single-component id sort pending the indexed-column audit in phase B); "
                    + "the path-derived `expressionExperiment.id = ?` constraint is preserved; `totalElements` is `null` by default (no count query per request), "
                    + "and `numberOfBioAssays` on the dataset payload already agrees with what this route returns, single-cell included, so callers have a total to page against. "
                    + "The `quantitationType` and `useProcessedQuantitationType` query parameters narrow the assays to a specific `BioAssayDimension` and intentionally remain unpaginated "
                    + "(they sort by assay name and apply a dimension restriction that is not expressible as an `id`-only cursor); supplying `cursor` or `limit` together with either of those is a `400`.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's samples — a plain list, or the cursor envelope when a `cursor` was supplied.",
                            content = @Content(schema = @Schema(oneOf = {
                                    ResponseDataObjectListBioAssayValueObject.class,
                                    CursorPaginatedResponseDataObjectBioAssayValueObject.class
                            }))),
                    @ApiResponse(responseCode = "400", description = "`cursor` or `limit` was combined with `quantitationType` / `useProcessedQuantitationType`.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Object getDatasetSamples( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg, // Required
            @Parameter(description = "Identifier of the quantitation type. Defaults to the dataset's preferred one.") @QueryParam("quantitationType") QuantitationTypeArg<?> quantitationTypeArg,
            @Parameter(description = "Resolve the samples against the preferred processed quantitation type rather than the experiment's own.") @QueryParam("useProcessedQuantitationType") boolean useProcessedQuantitationType,
            @Parameter(description = "Opaque keyset-pagination cursor token; not supported in combination with `quantitationType` or `useProcessedQuantitationType`.")
            @QueryParam("cursor") CursorArg cursorArg,
            @Parameter(description = "Page size. Supplying it selects cursor mode, starting at the first page when no `cursor` is given; "
                    + "defaults to " + DEFAULT_CURSOR_LIMIT_DOC + " when a `cursor` is given without one. Omit both to get the unpaginated legacy body.")
            @QueryParam("limit") LimitArg limitArg,
            @Parameter(description = "List of fields to exclude from the payload. Only `sample.statements` "
                    + "can be excluded. It is 21.5% of this response and carries the same rows as "
                    + "`sample.characteristics` plus a predicate and object, so a client that renders "
                    + "only subjects can decline it.")
            @QueryParam("exclude") ExcludeArg<BioAssayValueObject> excludeArg,
            @Parameter(description = "Include `predictedOutlier`, the median-correlation algorithm's guess. "
                    + "Off by default: computing it loads the dataset's whole sample-correlation matrix, which is "
                    + "unrelated to the page size and can exceed the request timeout on large datasets. The curated "
                    + "`outlier` flag is always returned regardless of this parameter.")
            @QueryParam("includePredictedOutliers") @DefaultValue("false") boolean includePredictedOutliers
    ) {
        boolean excludeStatements = excludeArg != null
                && excludeArg.getValue( SAMPLES_ALLOWED_EXCLUDE_FIELDS ).contains( "sample.statements" );
        // Either parameter selects cursor mode: a `cursor` continues a walk, a bare `limit` starts one.
        // See #cursorLimit for why a bare `limit` no longer answers 400.
        if ( cursorArg != null || limitArg != null ) {
            // Mutual-exclusion: the QT-narrowed variants apply a BioAssayDimension restriction and sort
            // by assay name (see DatasetArgService.getSamples(DatasetArg, QuantitationType)); neither is
            // expressible as an id-only cursor under the step 1b restriction, so refuse instead of silently
            // ignoring the user's request.
            if ( quantitationTypeArg != null || useProcessedQuantitationType ) {
                throw new BadRequestException( "Pagination is not supported together with quantitationType / "
                        + "useProcessedQuantitationType; either drop cursor / limit or drop the QT parameters." );
            }
            CursorPage<BioAssayValueObject> page = datasetArgService.getSamplesByCursor( datasetArg,
                    cursorArg != null ? cursorArg.getValue() : null, cursorLimit( limitArg ), includePredictedOutliers );
            dropSampleStatements( page, excludeStatements );
            return paginateByCursor( page, new String[] { "id" } );
        }
        if ( quantitationTypeArg != null ) {
            ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
            QuantitationType qt = quantitationTypeArgService.getEntity( quantitationTypeArg, ee );
            return respond( dropSampleStatements( datasetArgService.getSamples( datasetArg, qt, includePredictedOutliers ), excludeStatements ) );
        }
        if ( useProcessedQuantitationType ) {
            QuantitationType qt = datasetArgService.getPreferredQuantitationType( datasetArg );
            return respond( dropSampleStatements( datasetArgService.getSamples( datasetArg, qt, includePredictedOutliers ), excludeStatements ) );
        }
        return respond( dropSampleStatements( datasetArgService.getSamples( datasetArg, includePredictedOutliers ), excludeStatements ) );
    }

    /**
     * Page size for a cursor-mode sample listing, defaulting to {@link #DEFAULT_CURSOR_LIMIT} when the caller
     * sent no {@code limit}.
     * <p>
     * A {@code limit} with no {@code cursor} starts a walk at the first page — {@code getSamplesByCursor} and
     * {@code getSubSetSamplesByCursor} both take a nullable cursor and treat null as the first page, so the
     * keyset query needs nothing else. Without that, cursor mode was unreachable: these two listings have no
     * offset mode, so no response they could produce carried a {@code nextCursor} to start from, and a client
     * could only enter cursor mode by hand-building an opaque token the schema tells it not to read.
     * <p>
     * It also answers a {@code limit} truthfully for the first time. The route used to bind {@code limit} and
     * then ignore it: {@code GET /datasets/7332/samples?limit=20} on production returned all 2158 assays of
     * GSE2109, 22,846,518 bytes, with nothing in the body marking the parameter as dropped. Truncating the
     * unpaginated {@link ResponseDataObject} to 20 would have lost 2138 rows just as silently, because that
     * wrapper has no {@code totalElements} and no {@code nextCursor} in which to declare it. The cursor wrapper
     * does, so a short answer is now a complete one.
     */
    private static int cursorLimit( @Nullable LimitArg limitArg ) {
        return limitArg != null ? limitArg.getValue() : DEFAULT_CURSOR_LIMIT;
    }

    /**
     * Null out {@code sample.statements} on every assay when the caller excluded it, so the field is
     * absent rather than empty — {@link BioMaterialValueObject#getStatements()} carries
     * {@code @JsonInclude(NON_NULL)}, the same way {@code SingleCellDimensionValueObject} drops its
     * excluded fields. An empty array would read as "this sample has no statements", which is a
     * different claim from "you asked not to be sent them".
     */
    private static <T extends Collection<BioAssayValueObject>> T dropSampleStatements( T assays, boolean exclude ) {
        if ( exclude ) {
            for ( BioAssayValueObject ba : assays ) {
                if ( ba.getSample() != null ) {
                    ba.getSample().setStatements( null );
                }
            }
        }
        return assays;
    }

    /**
     * Request body for {@link #markDatasetSampleOutlier}. {@code outlier=true} flags the sample as an
     * outlier (delegating to {@link OutlierFlaggingService#markAsMissing(Collection)}); {@code outlier=false}
     * reverts an existing flag (delegating to {@link OutlierFlaggingService#unmarkAsMissing(Collection)}).
     */
    public static class SampleOutlierRequest {
        @Nullable
        private Boolean outlier;

        @Nullable
        public Boolean getOutlier() {
            return outlier;
        }

        public void setOutlier( @Nullable Boolean outlier ) {
            this.outlier = outlier;
        }
    }

    /**
     * Mark (or unmark) a BioAssay as a sample outlier.
     * <p>
     * Curation-UI workflow-step endpoint: the experiment-page "flag/unflag outlier" buttons call this. Flagging
     * sets the assay's processed-data values to missing via {@link OutlierFlaggingService#markAsMissing}; the
     * inverse reverts that. The endpoint validates that the supplied bioAssay belongs to the path-derived
     * dataset before mutating, returning {@code 400} otherwise.
     */
    @PUT
    @Path("/{dataset}/samples/{bioAssayId}/outlier")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Mark or unmark a BioAssay as a sample outlier",
            description = "Body: `{\"outlier\": true|false}`. `true` flags the assay as an outlier (its processed-data "
                    + "values are set to missing); `false` reverts that. Returns the updated `BioAssayValueObject` "
                    + "for the flipped assay. The bioAssay must belong to the path-derived dataset; otherwise a "
                    + "`400` is returned.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The sample after its outlier flag changed.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The request body is missing the `outlier` field, or the bioAssay does not belong to the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset or bioAssay does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<BioAssayValueObject> markDatasetSampleOutlier(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the sample (BioAssay).") @PathParam("bioAssayId") Long bioAssayId,
            @Nullable SampleOutlierRequest body
    ) {
        if ( body == null || body.getOutlier() == null ) {
            throw new BadRequestException( "A request body with a non-null `outlier` field is required." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        ee = expressionExperimentService.thawBioAssays( ee );
        BioAssay target = null;
        for ( BioAssay ba : ee.getBioAssays() ) {
            if ( bioAssayId.equals( ba.getId() ) ) {
                target = ba;
                break;
            }
        }
        if ( target == null ) {
            throw new BadRequestException( "BioAssay " + bioAssayId + " does not belong to dataset " + ee.getShortName() + "." );
        }
        Collection<BioAssay> assays = Collections.singleton( target );
        if ( body.getOutlier() ) {
            outlierFlaggingService.markAsMissing( assays );
        } else {
            outlierFlaggingService.unmarkAsMissing( assays );
        }
        // Reload the assay so the VO reflects the flip (markAsMissing toggles isOutlier on the BioAssay).
        BioAssay refreshed = bioAssayService.loadOrFail( bioAssayId );
        refreshed = bioAssayService.thaw( refreshed );
        BioAssayValueObject vo = new BioAssayValueObject( refreshed, false );
        return respond( vo );
    }

    /**
     * Request body for {@link #batchMarkSampleOutliers}. {@code mark} flips the listed
     * assays to outlier=true; {@code unmark} flips the listed assays to outlier=false.
     * Both arrays are optional; null/empty means "no change in that direction". Ids that
     * appear in BOTH arrays are rejected with 400 (caller bug).
     */
    public static class BatchOutlierRequest {
        @Nullable
        public List<Long> mark;
        @Nullable
        public List<Long> unmark;
    }

    /**
     * Batch outlier mark / unmark. Pairs with {@code GET /sample-correlation} — the UI
     * builds up mark/unmark deltas as the curator clicks samples, then sends a single
     * request to persist the change. Delta semantics (not declarative replacement) so a
     * filtered UI view can't accidentally unflag samples the user couldn't see.
     */
    @POST
    @Path("/{dataset}/samples/outliers")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Batch mark or unmark sample outliers",
            description = "Body: `{\"mark\": [bioAssayId,...], \"unmark\": [bioAssayId,...]}`. The listed assays must all belong to the path-derived dataset; otherwise a 400 is returned and NOTHING is mutated (validation runs before any service call). Returns the updated full outlier set (across the dataset).",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "What the batch changed, per sample.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "An id appears in both mark and unmark, or doesn't belong to the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<BatchOutlierResponse> batchMarkSampleOutliers(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable BatchOutlierRequest body
    ) {
        List<Long> mark = body != null && body.mark != null ? body.mark : Collections.emptyList();
        List<Long> unmark = body != null && body.unmark != null ? body.unmark : Collections.emptyList();
        // Reject ambiguous deltas — caller bug.
        Set<Long> markSet = new HashSet<>( mark );
        for ( Long id : unmark ) {
            if ( markSet.contains( id ) ) {
                throw new BadRequestException( "BioAssay id " + id + " appears in both `mark` and `unmark`." );
            }
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        ee = expressionExperimentService.thawBioAssays( ee );
        // Build (and validate) the assay sets up front; touch the service only after every id is known-valid.
        Map<Long, BioAssay> byId = new HashMap<>();
        for ( BioAssay ba : ee.getBioAssays() ) {
            byId.put( ba.getId(), ba );
        }
        List<BioAssay> toMark = new ArrayList<>( mark.size() );
        List<BioAssay> toUnmark = new ArrayList<>( unmark.size() );
        for ( Long id : mark ) {
            BioAssay ba = byId.get( id );
            if ( ba == null ) {
                throw new BadRequestException( "BioAssay " + id + " does not belong to dataset " + ee.getShortName() + "." );
            }
            toMark.add( ba );
        }
        for ( Long id : unmark ) {
            BioAssay ba = byId.get( id );
            if ( ba == null ) {
                throw new BadRequestException( "BioAssay " + id + " does not belong to dataset " + ee.getShortName() + "." );
            }
            toUnmark.add( ba );
        }
        if ( !toMark.isEmpty() ) {
            outlierFlaggingService.markAsMissing( toMark );
        }
        if ( !toUnmark.isEmpty() ) {
            outlierFlaggingService.unmarkAsMissing( toUnmark );
        }
        // Rebuild outlier set from authoritative state.
        ExpressionExperiment refreshed = expressionExperimentService.thawBioAssays(
                expressionExperimentService.loadOrFail( ee.getId(), NotFoundException::new, "ee gone after outlier batch?" ) );
        List<Long> outlierIds = new ArrayList<>();
        for ( BioAssay ba : refreshed.getBioAssays() ) {
            if ( ba.getIsOutlier() ) {
                outlierIds.add( ba.getId() );
            }
        }
        outlierIds.sort( Comparator.naturalOrder() );
        BatchOutlierResponse out = new BatchOutlierResponse();
        out.outlierBioAssayIds = outlierIds;
        out.markedCount = toMark.size();
        out.unmarkedCount = toUnmark.size();
        return respond( out );
    }

    public static class BatchOutlierResponse {
        /** Full sorted list of outlier-flagged bioAssay ids in this dataset after the mutation. */
        public List<Long> outlierBioAssayIds;
        public int markedCount;
        public int unmarkedCount;
    }

    /**
     * Request body for {@link #updateDatasetSampleMetadata}. Each field is optional; a field that is
     * absent is left alone, and an explicitly {@code null} field CLEARS the column. {@code bioAssayIds}
     * selects the samples — omit it to apply to every sample in the dataset.
     * <p>
     * Distinguishing "absent" from "null" is why these are boxed and why {@code *Present} flags exist:
     * clearing a wrong {@code libraryStrategy} is a real curation act and has to be expressible.
     */
    public static class SampleMetadataRequest {
        @Nullable
        public List<Long> bioAssayIds;
        @Nullable
        public String libraryStrategy;
        @Nullable
        public String librarySelection;
        @Nullable
        public String extractedMolecule;
        /** Set true to apply {@code libraryStrategy} even when it is null (i.e. to clear the column). */
        public boolean clearLibraryStrategy;
        /** Set true to apply {@code librarySelection} even when it is null. */
        public boolean clearLibrarySelection;
        /** Set true to apply {@code extractedMolecule} even when it is null. */
        public boolean clearExtractedMolecule;
    }

    public static class SampleMetadataResponse {
        /** Sample ids actually changed, per field. A sample already holding the value is not listed. */
        public List<Long> libraryStrategyChanged = new ArrayList<>();
        public List<Long> librarySelectionChanged = new ArrayList<>();
        public List<Long> extractedMoleculeChanged = new ArrayList<>();
    }

    /**
     * Set the upstream-derived metadata on a dataset's samples.
     * <p>
     * These three columns are otherwise written only by {@code GeoConverterImpl}, at import, from what GEO
     * declared — so before this route the only way to correct one was direct SQL, which validates nothing
     * and emits no audit event. Each field that actually changes records one
     * {@code SampleMetadataChangedEvent} against the dataset, naming the samples in a typed payload.
     */
    @PUT
    @Path("/{dataset}/samples/metadata")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority(\'GROUP_CURATOR\') or hasAuthority(\'GROUP_ADMIN\')")
    @Operation(summary = "Set libraryStrategy, librarySelection and/or extractedMolecule on samples",
            description = "Body: `{\"bioAssayIds\": [1,2], \"libraryStrategy\": \"RIBO_SEQ\"}`. Omit `bioAssayIds` to apply to "
                    + "every sample in the dataset. A field that is absent is left alone; to CLEAR a column send the field as "
                    + "null together with its `clear*` flag. `libraryStrategy` must be a GeoLibraryStrategy constant name "
                    + "(`RNA_SEQ`, `RIBO_SEQ`, `ATAC_SEQ`, …) or `MICROARRAY_ONE_COLOR` / `MICROARRAY_TWO_COLOR`; "
                    + "`extractedMolecule` must be an ExtractedMolecule constant (`totalRNA`, `polyARNA`, `genomicDNA`, …). "
                    + "`librarySelection` is free text on purpose — it is the submitter\'s raw string and normalizing it to a "
                    + "closed set would drop values we do not know. Samples already holding the value are skipped, so a repeat "
                    + "call is a no-op and records no audit event.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_CURATOR" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_CURATOR" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The samples after the metadata was set.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "No field supplied, an unknown vocabulary value, or a bioAssay that does not belong to the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<SampleMetadataResponse> updateDatasetSampleMetadata(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable SampleMetadataRequest body
    ) {
        if ( body == null ) {
            throw new BadRequestException( "A request body is required." );
        }
        boolean doStrategy = body.libraryStrategy != null || body.clearLibraryStrategy;
        boolean doSelection = body.librarySelection != null || body.clearLibrarySelection;
        boolean doMolecule = body.extractedMolecule != null || body.clearExtractedMolecule;
        if ( !doStrategy && !doSelection && !doMolecule ) {
            throw new BadRequestException( "Supply at least one of libraryStrategy, librarySelection or extractedMolecule." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        ee = expressionExperimentService.thawBioAssays( ee );

        Collection<BioAssay> targets;
        if ( body.bioAssayIds == null ) {
            targets = ee.getBioAssays();
        } else {
            Map<Long, BioAssay> byId = new HashMap<>();
            for ( BioAssay ba : ee.getBioAssays() ) {
                byId.put( ba.getId(), ba );
            }
            List<BioAssay> selected = new ArrayList<>( body.bioAssayIds.size() );
            for ( Long id : body.bioAssayIds ) {
                BioAssay ba = byId.get( id );
                if ( ba == null ) {
                    throw new BadRequestException( "BioAssay " + id + " does not belong to dataset " + ee.getShortName() + "." );
                }
                selected.add( ba );
            }
            targets = selected;
        }

        SampleMetadataResponse out = new SampleMetadataResponse();
        try {
            if ( doStrategy ) {
                out.libraryStrategyChanged = ids( bioAssayMetadataService.setLibraryStrategy( ee, targets, body.libraryStrategy ) );
            }
            if ( doSelection ) {
                out.librarySelectionChanged = ids( bioAssayMetadataService.setLibrarySelection( ee, targets, body.librarySelection ) );
            }
            if ( doMolecule ) {
                out.extractedMoleculeChanged = ids( bioAssayMetadataService.setExtractedMolecule( ee, targets, body.extractedMolecule ) );
            }
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( e.getMessage(), e );
        }
        return respond( out );
    }

    private static List<Long> ids( Collection<BioAssay> bioAssays ) {
        List<Long> out = new ArrayList<>( bioAssays.size() );
        for ( BioAssay ba : bioAssays ) {
            out.add( ba.getId() );
        }
        out.sort( Comparator.naturalOrder() );
        return out;
    }

    /**
     * Request body for {@link #markFactorValueNeedsAttention} and
     * {@link #clearFactorValueNeedsAttention}. {@code note} is the human-readable
     * reason recorded on the Ticket the service opens / resolves.
     */
    public static class FactorValueNeedsAttentionRequest {
        @Nullable
        private String note;

        @Nullable
        public String getNote() {
            return note;
        }

        public void setNote( @Nullable String note ) {
            this.note = note;
        }
    }

    /**
     * Open a "needs attention" ticket against a factor value.
     * <p>
     * Replaces the legacy gemma-web {@code ExperimentalDesignController.markFactorValuesAsNeedsAttention}
     * AJAX call. Routes through {@link FactorValueNeedsAttentionService}, which opens a
     * {@code TicketType.GENERIC} ticket targeting both the factor value and its owning EE.
     */
    @POST
    @Path("/{dataset}/factor-values/{factorValueId}/needs-attention")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_USER')")
    @Operation(summary = "Mark a factor value as needing curator attention",
            description = "Opens a curator ticket against the factor value. Body: `{\"note\": \"...\"}` — the note is the ticket title suffix. The factor value must belong to the path-derived dataset; otherwise a 400 is returned. Idempotency is enforced by the underlying service: marking an already-flagged factor value throws 409.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_USER" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_USER" }) },
            responses = {
                    @ApiResponse(responseCode = "204", description = "Ticket opened."),
                    @ApiResponse(responseCode = "400", description = "The factor value does not belong to the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset or factor value does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "The factor value already has an open needs-attention ticket.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response markFactorValueNeedsAttention(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the factor value.") @PathParam("factorValueId") Long factorValueId,
            @Nullable FactorValueNeedsAttentionRequest body
    ) {
        FactorValue fv = resolveFactorValueForDataset( datasetArg, factorValueId );
        String note = body != null && body.getNote() != null ? body.getNote() : "";
        try {
            factorValueNeedsAttentionService.markAsNeedsAttention( fv, note );
        } catch ( IllegalArgumentException e ) {
            // Service throws IAE when the FV already needs attention (see service contract).
            throw new ClientErrorException( e.getMessage(), Response.Status.CONFLICT );
        }
        return Response.noContent().build();
    }

    /**
     * Resolve every open needs-attention ticket on a factor value.
     */
    @DELETE
    @Path("/{dataset}/factor-values/{factorValueId}/needs-attention")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_USER')")
    @Operation(summary = "Clear the needs-attention flag on a factor value",
            description = "Resolves every open ticket targeting the factor value. `note` is recorded as the resolution reason. 409 if the factor value is not currently flagged.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_USER" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_USER" }) },
            responses = {
                    @ApiResponse(responseCode = "204", description = "Tickets resolved."),
                    @ApiResponse(responseCode = "400", description = "The factor value does not belong to the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset or factor value does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "The factor value has no open needs-attention ticket.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response clearFactorValueNeedsAttention(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the factor value.") @PathParam("factorValueId") Long factorValueId,
            @Parameter(description = "Resolution reason; recorded on every ticket transition.") @QueryParam("note") @Nullable String note
    ) {
        FactorValue fv = resolveFactorValueForDataset( datasetArg, factorValueId );
        try {
            factorValueNeedsAttentionService.clearNeedsAttentionFlag( fv, note != null ? note : "" );
        } catch ( IllegalArgumentException e ) {
            throw new ClientErrorException( e.getMessage(), Response.Status.CONFLICT );
        }
        return Response.noContent().build();
    }

    private FactorValue resolveFactorValueForDataset( DatasetArg<?> datasetArg, Long factorValueId ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        FactorValue fv = factorValueService.loadWithExperimentalFactorOrFail( factorValueId, NotFoundException::new );
        if ( fv.getExperimentalFactor() == null
                || fv.getExperimentalFactor().getExperimentalDesign() == null
                || ee.getExperimentalDesign() == null
                || !ee.getExperimentalDesign().getId().equals( fv.getExperimentalFactor().getExperimentalDesign().getId() ) ) {
            throw new BadRequestException( "FactorValue " + factorValueId
                    + " does not belong to dataset " + ee.getShortName() + "." );
        }
        return fv;
    }

    @GET
    @Path("/{dataset}/publications")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve all publications associated with a dataset",
            description = "Each publication carries an `association` object recording why it is attached: "
                    + "the authority behind the claim (`curator`, `geo_submitter_link`, `agent`, …), the "
                    + "one-line evidence, an evidence code, and when it was asserted. A null `association` "
                    + "means the link exists but nothing was recorded about where it came from. "
                    + "Set `includeRejected=true` to also list the publications ruled out for this dataset — "
                    + "the \"do not re-propose\" set a publication finder should read before it starts. They "
                    + "are excluded by default because a rejection is a record of a decision, not a "
                    + "publication of the dataset.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Every publication associated with the dataset, primary and otherwise.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<List<DatasetPublicationValueObject>> getDatasetAllPublications(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Also list the publications that were considered for this dataset and ruled out.")
            @QueryParam("includeRejected") @DefaultValue("false") Boolean includeRejected
    ) {

        List<DatasetPublicationValueObject> out = datasetArgService.getPublications( datasetArg,
                Boolean.TRUE.equals( includeRejected ) );
        return respond( out );

    }

    @GET
    @GZIP
    @Path("/{dataset}/sourceMetadata")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the GEO record a dataset was built from",
            description = "A verbatim cache of what GEO said when the dataset was imported or last "
                    + "harvested: the per-sample view as the submitter wrote it — characteristic "
                    + "columns, titles, source names, protocols — plus the series-level text. It is "
                    + "not curation and carries no judgement of ours; Gemma's own annotations are on "
                    + "the design and the samples.\n\n"
                    + "`data` is null when nothing has been harvested for this dataset, which is the "
                    + "normal state for most of the corpus. That is deliberately not a 404: a 404 "
                    + "here would be indistinguishable from a dataset that does not exist.\n\n"
                    + "Not a field on the dataset value object because of its size — p95 142 KB, "
                    + "largest on production 1.09 MB — which would bloat every list response.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The source record the dataset was built from, verbatim as fetched.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<JsonNode> getDatasetSourceMetadata(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        String document = expressionExperimentService.getSourceMetadata( ee );
        if ( document == null ) {
            // NullNode, not null: respond() turns a null payload into a 404 by design, and 404 is
            // the answer for a dataset that does not exist. Nothing harvested is a different fact.
            return respond( NullNode.getInstance() );
        }
        try {
            // Served as an object, not as the string it is stored as: a string would make every
            // consumer parse it themselves, and the envelope around it already is JSON.
            return respond( sourceMetadataMapper.readTree( document ) );
        } catch ( JsonProcessingException e ) {
            // Stored by us, so this is a corrupt row rather than bad input; say so plainly instead
            // of serving something that parses as an empty document.
            throw new InternalServerErrorException( "The stored GEO source metadata for "
                    + ee.getShortName() + " is not valid JSON.", e );
        }
    }

    @PUT
    @Path("/{dataset}/publications")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Replace the publications associated with a dataset",
            description = "Idempotent set-replace for the dataset's primary, other-relevant and rejected "
                    + "publications. Each publication is an object carrying exactly one of `pubMedId` or "
                    + "`doi`, e.g. `{\"pubMedId\":\"22438826\"}` or `{\"doi\":\"10.1101/2025.01.02.634567\"}`. "
                    + "`primaryPublication` sets the primary publication, or clears it when null/omitted; "
                    + "`otherRelevantPublications` replaces the other-relevant set (an empty list clears it, "
                    + "and the field is required so a partial body can't silently wipe publications). "
                    + "Identifiers not already held by Gemma are fetched and persisted on demand: PubMed ids "
                    + "from PubMed; DOIs via PubMed-by-DOI then CrossRef (which covers bioRxiv / medRxiv "
                    + "preprints PubMed doesn't index). An identifier that resolves nowhere yields a 400. "
                    + "A publication given both as the primary and in the other-relevant list is kept only as "
                    + "the primary; one given as both accepted and rejected is a 400.\n\n"
                    + "Every entry may carry the evidence behind it — `source`, `evidence`, "
                    + "`supportingEvidence`, `evidenceCode`, `confidence`, `assertedBy` — which is stored "
                    + "against the (dataset, publication) pair and returned under `association` by the GET.\n\n"
                    + "`rejectedPublications` records the papers considered for this dataset and ruled out. "
                    + "This is not the same as leaving them out: a rejection is enforced, so a later writer "
                    + "of lower authority (a GEO re-fetch, a publication finder) that re-proposes the paper is "
                    + "refused, whereas a paper merely dropped from the lists can be re-attached by anyone. "
                    + "Precedence runs curator > geo_submitter_link / external_import > agent > legacy. "
                    + "An accepted publication that stands rejected by an authority the caller's `source` does "
                    + "not outrank yields a 409. **Omit the field entirely to leave the standing rejections "
                    + "untouched**; send a list (an empty one included) to replace them wholesale. The default "
                    + "is deliberate: rejections are not in what the plain GET returns, so a client writing "
                    + "back what it read has not seen them and its silence must not delete them.\n\n"
                    + "Returns the dataset's publication list, same shape as the GET (rejections excluded — "
                    + "read them back with `?includeRejected=true`). Requires `ACL_SECURABLE_EDIT` on the "
                    + "dataset. Replaces the retired gemma-web `updatePubMed` / `removePrimaryPublication` "
                    + "controller methods, and the workaround of noting a preprint in a curation comment.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's publications after the replacement.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The request body is missing or malformed, a PubMed id could not be resolved, or a publication was given as both accepted and rejected.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "403", description = "The caller lacks edit permission on the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "A publication being accepted was rejected for this dataset by an authority the caller's source does not outrank.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<List<DatasetPublicationValueObject>> updateDatasetPublications(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable PublicationsUpdateRequest body
    ) {
        if ( body == null || body.getOtherRelevantPublications() == null ) {
            throw new BadRequestException( "A request body with an 'otherRelevantPublications' list is required (use an empty list, and a null 'primaryPublication', to clear all publications)." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );

        PublicationAssertion primary = resolveAssertion( body.getPrimaryPublication(), "primaryPublication" );

        List<PublicationAssertion> other = new ArrayList<>();
        for ( PublicationEntry entry : body.getOtherRelevantPublications() ) {
            PublicationAssertion a = resolveAssertion( entry, "otherRelevantPublications" );
            if ( a == null ) {
                throw new BadRequestException( "Each entry in 'otherRelevantPublications' must carry a non-blank 'pubMedId' or 'doi'." );
            }
            other.add( a );
        }

        // 🛑 Absent stays null all the way down; only a present list (including an empty one) replaces
        // the standing rejections. Unlike 'otherRelevantPublications' this field is optional, and a
        // rejection is not in what the plain GET returns -- so a client that reads a dataset and PUTs
        // back what it read has never been shown them. Coercing its silence to an empty list deleted
        // every ruling on the dataset: on GSE227854 that is Rachel's rejection of GEO's own wrong
        // !Series_pubmed_id, and with it gone the next GEO refresh re-installs that paper unopposed.
        List<PublicationAssertion> rejected = null;
        if ( body.getRejectedPublications() != null ) {
            rejected = new ArrayList<>();
            for ( PublicationEntry entry : body.getRejectedPublications() ) {
                PublicationAssertion a = resolveAssertion( entry, "rejectedPublications" );
                if ( a == null ) {
                    throw new BadRequestException( "Each entry in 'rejectedPublications' must carry a non-blank 'pubMedId' or 'doi'." );
                }
                rejected.add( a );
            }
        }

        try {
            expressionExperimentService.updatePublications( ee, primary, other, rejected );
        } catch ( PublicationAssociationConflictException e ) {
            // A refusal, not a malformed request: the caller asked for something coherent and was
            // outranked. 409 so a client can tell "you got this wrong" from "someone else decided".
            throw new ClientErrorException( e.getMessage(), Response.Status.CONFLICT, e );
        }
        return respond( datasetArgService.getPublications( datasetArg ) );
    }

    /**
     * Resolve a wire {@link PublicationEntry} into a {@link PublicationAssertion}: the persistent
     * reference plus the evidence given for it.
     * <p>
     * {@code source} defaults to {@link PublicationAssociationSource#CURATOR}, which is right for the
     * endpoint's normal user — a human with edit rights on the dataset — and is why an automated
     * client has to say so explicitly. An unrecognised value is a 400 rather than a silent fallback to
     * the highest authority in the ranking.
     */
    @Nullable
    private PublicationAssertion resolveAssertion( @Nullable PublicationEntry entry, String field ) {
        BibliographicReference ref = resolvePublication( entry );
        if ( ref == null ) {
            return null;
        }
        PublicationAssociationSource source = PublicationAssociationSource.CURATOR;
        if ( StringUtils.isNotBlank( entry.getSource() ) ) {
            try {
                source = PublicationAssociationSource.fromDbValue( entry.getSource().trim() );
            } catch ( IllegalArgumentException e ) {
                throw new BadRequestException( "Unknown 'source' " + entry.getSource() + " in '" + field
                        + "'. Use one of: curator, geo_submitter_link, external_import, agent." );
            }
        }
        GOEvidenceCode evidenceCode = parseEvidenceCode( entry.getEvidenceCode(), field + ".evidenceCode" );
        if ( entry.getConfidence() != null && ( entry.getConfidence() < 0.0 || entry.getConfidence() > 1.0 ) ) {
            throw new BadRequestException( "'confidence' in '" + field + "' must be between 0 and 1." );
        }
        return new PublicationAssertion( ref, source, StringUtils.stripToNull( entry.getEvidence() ),
                StringUtils.stripToNull( entry.getSupportingEvidence() ), evidenceCode, entry.getConfidence(),
                StringUtils.stripToNull( entry.getAssertedBy() ) );
    }

    /**
     * Resolve a wire evidence code to a {@link GOEvidenceCode}, or {@code null} when the caller sent nothing.
     * <p>
     * {@code GOEvidenceCode} has no {@code getDbValue()}: its constants are the codes themselves, and every
     * surface that carries one — {@code AnnotationValueObject}, {@code PublicationAssociationValueObject},
     * {@code PublicationEntry} here, {@code AnnotationDto} on the annotations route — spells it as the
     * uppercase enum name. Accepted case-insensitively so a lowercase {@code "iea"} works.
     * <p>
     * An unrecognised code is a 400 naming the field. Dropping it instead would leave the annotation on the
     * server default while the caller believes it set one, which is the failure this field exists to end.
     *
     * @param field where the code came from, for the error message (e.g. {@code tags[clientRef=t7]}).
     */
    @Nullable
    private static GOEvidenceCode parseEvidenceCode( @Nullable String raw, String field ) {
        if ( StringUtils.isBlank( raw ) ) {
            return null;
        }
        try {
            return GOEvidenceCode.valueOf( raw.trim().toUpperCase( Locale.ROOT ) );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( "Unknown 'evidenceCode' " + raw + " in '" + field
                    + "'. Expected a GOEvidenceCode name, e.g. IC, IEA, IIA, TAS." );
        }
    }

    /**
     * Resolve a wire {@link PublicationEntry} to a persistent {@link BibliographicReference}, fetching
     * from PubMed or CrossRef when necessary. A null / empty identifier resolves to {@code null} (i.e. "no
     * publication"). An identifier that names both a PubMed id and a DOI, or one whose id can't be resolved,
     * is surfaced as a {@code 400} rather than a {@code 500}.
     */
    @Nullable
    private BibliographicReference resolvePublication( @Nullable PublicationEntry id ) {
        if ( id == null ) {
            return null;
        }
        boolean hasPubMed = StringUtils.isNotBlank( id.getPubMedId() );
        boolean hasDoi = StringUtils.isNotBlank( id.getDoi() );
        if ( hasPubMed && hasDoi ) {
            throw new BadRequestException( "A publication identifier must carry exactly one of 'pubMedId' or 'doi', not both." );
        }
        if ( !hasPubMed && !hasDoi ) {
            return null;
        }
        try {
            return hasPubMed
                    ? bibliographicReferenceService.findOrCreateByPubMedId( id.getPubMedId().trim() )
                    : bibliographicReferenceService.findOrCreateByDoi( id.getDoi().trim() );
        } catch ( IllegalStateException | IllegalArgumentException e ) {
            throw new BadRequestException( "Could not resolve publication "
                    + ( hasPubMed ? "PubMed id '" + id.getPubMedId() + "'" : "DOI '" + id.getDoi() + "'" )
                    + ": " + e.getMessage() );
        }
    }

    /**
     * Request body for {@link #updateDatasetPublications}. Publications are addressed by
     * {@link PublicationEntry} (PubMed id or DOI, plus the evidence for the claim);
     * {@code primaryPublication} may be null (clears the primary), {@code otherRelevantPublications} may
     * be an empty list (clears the other-relevant set), and {@code rejectedPublications} records the
     * papers ruled out for this dataset. Symmetric with the {@link #getDatasetAllPublications} read,
     * which returns full {@link DatasetPublicationValueObject}s (the identifier is on each VO's
     * {@code pubAccession}, the evidence under {@code association}).
     */
    public static class PublicationsUpdateRequest {
        @Nullable
        private PublicationEntry primaryPublication;
        @Nullable
        private List<PublicationEntry> otherRelevantPublications;
        @Schema(description = "Publications considered for this dataset and ruled out. Recorded rather than merely omitted, so a later automated writer that re-finds one of them is refused instead of quietly re-attaching it. Omit or send an empty list to clear the rejections.")
        @Nullable
        private List<PublicationEntry> rejectedPublications;

        @Nullable
        public PublicationEntry getPrimaryPublication() {
            return primaryPublication;
        }

        public void setPrimaryPublication( @Nullable PublicationEntry primaryPublication ) {
            this.primaryPublication = primaryPublication;
        }

        @Nullable
        public List<PublicationEntry> getOtherRelevantPublications() {
            return otherRelevantPublications;
        }

        public void setOtherRelevantPublications( @Nullable List<PublicationEntry> otherRelevantPublications ) {
            this.otherRelevantPublications = otherRelevantPublications;
        }

        @Nullable
        public List<PublicationEntry> getRejectedPublications() {
            return rejectedPublications;
        }

        public void setRejectedPublications( @Nullable List<PublicationEntry> rejectedPublications ) {
            this.rejectedPublications = rejectedPublications;
        }
    }

    /**
     * A single publication on the {@link #updateDatasetPublications} wire: which paper, and why.
     * <p>
     * Identity is exactly one of {@code pubMedId} or {@code doi}. DOIs may be given bare
     * ({@code 10.x/…}), as a {@code doi.org} URL, or {@code doi:}-prefixed; a DOI not indexed by PubMed
     * is resolved via CrossRef (covers bioRxiv / medRxiv preprints). Manual metadata entry
     * (title/authors) is intentionally not accepted here yet.
     * <p>
     * Everything after the identity is the evidence, and it is optional in the sense that a request
     * without it still works — but {@code source} is what decides precedence between writers, so a
     * caller that leaves it out is recorded as {@code curator}, the highest authority. An agent must
     * set {@code "source": "agent"} rather than let it default, or its proposals will outrank the
     * curators they are meant to defer to.
     */
    public static class PublicationEntry {
        @Nullable
        private String pubMedId;
        @Nullable
        private String doi;
        @Schema(description = "Who is making this claim: `curator`, `agent`, `geo_submitter_link`, `external_import`. Defaults to `curator`, which outranks everything — an automated caller must set this explicitly.",
                allowableValues = { "curator", "agent", "geo_submitter_link", "external_import" })
        @Nullable
        private String source;
        @Schema(description = "The one-line quotable basis, e.g. \"the series title names this paper almost verbatim\" or \"the paper cites this accession under Data Availability\".")
        @Nullable
        private String evidence;
        @Schema(description = "Structured evidence items backing the one-line basis, as a JSON array in the curation agents' FindingEvidence shape. Stored verbatim and never parsed by Gemma.")
        @Nullable
        private String supportingEvidence;
        @Schema(description = "How the claim was arrived at, in the vocabulary annotations use: IC (curator inference), TAS (stated in a traceable source), IEA (software, unchecked), IIA (carried in from imported data).")
        @Nullable
        private String evidenceCode;
        @Schema(description = "Self-reported confidence in [0,1], for machine claims.")
        @Nullable
        private Double confidence;
        @Schema(description = "Username or agent run identifier behind the claim. Defaults to the authenticated user.")
        @Nullable
        private String assertedBy;

        @Nullable
        public String getPubMedId() {
            return pubMedId;
        }

        public void setPubMedId( @Nullable String pubMedId ) {
            this.pubMedId = pubMedId;
        }

        @Nullable
        public String getDoi() {
            return doi;
        }

        public void setDoi( @Nullable String doi ) {
            this.doi = doi;
        }

        @Nullable
        public String getSource() {
            return source;
        }

        public void setSource( @Nullable String source ) {
            this.source = source;
        }

        @Nullable
        public String getEvidence() {
            return evidence;
        }

        public void setEvidence( @Nullable String evidence ) {
            this.evidence = evidence;
        }

        @Nullable
        public String getSupportingEvidence() {
            return supportingEvidence;
        }

        public void setSupportingEvidence( @Nullable String supportingEvidence ) {
            this.supportingEvidence = supportingEvidence;
        }

        @Nullable
        public String getEvidenceCode() {
            return evidenceCode;
        }

        public void setEvidenceCode( @Nullable String evidenceCode ) {
            this.evidenceCode = evidenceCode;
        }

        @Nullable
        public Double getConfidence() {
            return confidence;
        }

        public void setConfidence( @Nullable Double confidence ) {
            this.confidence = confidence;
        }

        @Nullable
        public String getAssertedBy() {
            return assertedBy;
        }

        public void setAssertedBy( @Nullable String assertedBy ) {
            this.assertedBy = assertedBy;
        }
    }

    @GET
    @Path("/{dataset}/tickets")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the open curation tickets for a dataset",
            description = "Legacy mode (no `cursor` parameter): returns the full unpaginated open-ticket list "
                    + "in the existing shape (no count query, full result set). "
                    + "Cursor mode (recommended for noisy datasets accumulating long curation histories): "
                    + "pass an opaque `cursor` token from a previous response's `nextCursor` / `prevCursor` "
                    + "field along with a `limit`. In cursor mode the result is always sorted by ascending `id` "
                    + "(cursor mode forces a single-component id sort pending the indexed-column audit in phase B); "
                    + "the path-derived `targetType = EXPRESSION_EXPERIMENT, targetId = {dataset}` constraint and "
                    + "the open-state restriction (OPEN/IN_PROGRESS) are preserved; `totalElements` is `null` by "
                    + "default (no count query per request).",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's open curation tickets — a plain list, or the cursor envelope when a `cursor` was supplied.",
                            content = @Content(schema = @Schema(oneOf = {
                                    ResponseDataObjectListTicketValueObject.class,
                                    CursorPaginatedResponseDataObjectTicketValueObject.class
                            }))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Object getDatasetTickets(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Opaque keyset-pagination cursor token.")
            @QueryParam("cursor") CursorArg cursorArg,
            @Parameter(description = "Page size for cursor mode (ignored when no `cursor` is supplied).")
            @QueryParam("limit") @DefaultValue("20") LimitArg limitArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( cursorArg != null ) {
            CursorPage<TicketValueObject> page = ticketsWebService.openTicketsForExpressionExperimentByCursor(
                    ee.getId(), cursorArg.getValue(), limitArg.getValue() );
            return paginateByCursor( page, new String[] { "id" } );
        }
        return respond( ticketsWebService.openTicketsForExpressionExperiment( ee.getId() ) );
    }

    /**
     * Maximum datasets per bulk ticket-membership request. Matches the bulk lock READ cap rather than
     * the write cap: this is one query and holds nothing, and the caller is painting a list page.
     */
    private static final int MAX_DATASET_TICKETS_BULK = 1000;

    /** Body for {@link #getDatasetTicketsBulk}. */
    public static class DatasetTicketsBulkRequest {
        @Nullable
        private List<Long> datasetIds;

        @Nullable
        public List<Long> getDatasetIds() {
            return datasetIds;
        }

        @com.fasterxml.jackson.annotation.JsonProperty("datasetIds")
        public void setDatasetIds( @Nullable List<Long> datasetIds ) {
            this.datasetIds = datasetIds;
        }
    }

    @POST
    @Path("/tickets")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Which open tickets hold each of these datasets",
            description = "The bulk read of `GET /datasets/{dataset}/tickets`. Ticket membership is the one "
                    + "thing an experiment-list row cannot get from the dataset itself, and asking per row is "
                    + "a round-trip per row to paint one screen.\n\n"
                    + "**Only datasets that are on an open ticket appear in the map.** An id that is absent is "
                    + "on none — the same key-off-presence contract as `POST /datasets/curation/locks/query`, "
                    + "so a page of fifty quiet rows is not fifty empty arrays. This makes the absence "
                    + "meaningful: a caller that got a 200 can render \"not on a ticket\" rather than \"not "
                    + "known\".\n\n"
                    + "Each entry is a ticket SUMMARY — id, title, type, state, priority, updatedAt, and a "
                    + "`targetCount` the database counts. Not the targets: a scratchpad holding five hundred "
                    + "datasets would otherwise ship five hundred rows per experiment on the page. Fetch "
                    + "`GET /tickets/{id}` when the members are actually wanted.\n\n"
                    + "Each entry also carries `targetStatus`: THIS dataset's status on that ticket "
                    + "(`NOT_DONE`, `UNDERWAY`, `DONE`), never an aggregate over the ticket's other "
                    + "targets. A queue deciding whether a dataset still has outstanding work reads this; "
                    + "without it every summary row looks outstanding, including one already done.\n\n"
                    + "Same scope as the single-dataset route: OPEN and IN_PROGRESS only, scratchpads included "
                    + "(a dataset sitting in a curator's scratchpad is on a ticket). Tickets are ordered most "
                    + "recently updated first.\n\n"
                    + "A POST that only reads, for the same reason `POST /datasets/pipeline-status` is one — a "
                    + "page of ids does not fit a query string. It writes nothing and takes no lock.\n\n"
                    + "Datasets the caller cannot read are dropped rather than failing the request. Cap: "
                    + MAX_DATASET_TICKETS_BULK + " ids.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The open tickets holding each dataset, keyed by dataset id.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Missing or empty `datasetIds`, or over the cap.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Map<Long, List<TicketSummaryForTargetValueObject>>> getDatasetTicketsBulk(
            @Nullable DatasetTicketsBulkRequest body
    ) {
        if ( body == null || body.getDatasetIds() == null || body.getDatasetIds().isEmpty() ) {
            throw new BadRequestException( "A request body with non-empty 'datasetIds' is required." );
        }
        // Deduplicated, caller order preserved — same handling as the other two bulk dataset reads.
        List<Long> ids = new ArrayList<>( new LinkedHashSet<>( body.getDatasetIds() ) );
        if ( ids.size() > MAX_DATASET_TICKETS_BULK ) {
            throw new BadRequestException( "At most " + MAX_DATASET_TICKETS_BULK
                    + " datasets per request; got " + ids.size() + ". Chunk the page." );
        }
        // Resolved first so the ticket lookup runs over readable ids only: the ticket table carries no ACL
        // of its own, so a caller must not be able to learn that a dataset they cannot see is under review.
        List<Long> readable = new ArrayList<>();
        for ( ExpressionExperiment ee : resolveReadableDatasets( ids ) ) {
            readable.add( ee.getId() );
        }
        if ( readable.isEmpty() ) {
            return respond( Collections.emptyMap() );
        }
        return respond( ticketsWebService.openTicketSummariesForExpressionExperiments( readable ) );
    }

    /**
     * Groups that have ANY permission (read or admin) on the given dataset
     * (gap §3c of {@code GEMMA_UI_ENDPOINT_GAP.md}). When
     * {@code includeSummaries=true}, each entry includes the group's
     * lightweight summary (name, description, memberCount); otherwise only
     * the group names are returned.
     */
    @GET
    @Path("/{dataset}/groups")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve groups that have any permission on the given dataset",
            description = "Returns the names (or summaries) of groups with read or admin permission "
                    + "on the dataset's ACL. The set is computed from the SecurityService union of "
                    + "groupsReadableBy + groupsEditableBy. Filtered by the current caller's ACL view.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The groups holding any permission on the dataset.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<?> getDatasetGroups(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Populate the per-row summary fields.") @QueryParam("includeSummaries") @DefaultValue("false") boolean includeSummaries,
            // Legacy spelling, accepted so a stale caller gets the behaviour it asked for rather
            // than silently falling back to the default. Remove once no client sends it.
            @Parameter(hidden = true)
            @QueryParam("include_summaries") @DefaultValue("false") boolean includeSummariesLegacy
    ) {
        includeSummaries = includeSummaries || includeSummariesLegacy;
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        Set<String> groupNames = new LinkedHashSet<>();
        groupNames.addAll( securityService.getGroupsReadableBy( ee ) );
        groupNames.addAll( securityService.getGroupsEditableBy( ee ) );
        if ( includeSummaries ) {
            return respond( groupsWebService.summariesForGroupNames( groupNames ) );
        }
        return respond( new ArrayList<>( groupNames ) );
    }

    @GET
    @GZIP
    @Path("/{dataset}/auditEvents")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the audit events of a dataset",
            description = "Legacy mode (no `cursor` parameter): returns the audit-event list in the existing "
                    + "shape (no count query, sorted by `date, id` — OLDEST FIRST, so the newest events are at "
                    + "the END of `data`). With no `limit` the whole trail is returned; with a `limit` the MOST "
                    + "RECENT `limit` entries are returned, still oldest-first within that window. That is the "
                    + "window a history view wants: the head of an oldest-first trail is the wrong end. `limit` "
                    + "is applied last, after `excludeEmpty` and `compact`, so the response carries at most "
                    + "`limit` entries whatever the other options do. "
                    + "Cursor mode (recommended for datasets accumulating long curation/processing histories): "
                    + "pass an opaque `cursor` token from a previous response's `nextCursor` / `prevCursor` "
                    + "field along with a `limit`. In cursor mode the result is always sorted by ascending `id` "
                    + "(cursor mode forces a single-component id sort pending the indexed-column audit in phase B; "
                    + "audit events are append-only so id-asc tracks date-asc in practice); the path-derived "
                    + "dataset (AuditTrail) scope is preserved; `totalElements` is `null` by default "
                    + "(no count query per request). "
                    + "Pass `compact=true` to collapse consecutive same-(eventType, performer, onBehalfOf) events into a "
                    + "single entry carrying `collapsedCount` (run length) and `lastOccurrence` (last event's "
                    + "date); the first event's message is kept verbatim. Compression happens within the "
                    + "response page only — runs are never merged across cursor boundaries. "
                    + "Pass `excludeEmpty=true` to drop entries that have no eventType AND blank note/detail "
                    + "(plain audit ticks that carry no story); when combined with `compact=true`, filtering "
                    + "happens FIRST so collapsing runs over the post-filter sequence. Default for both "
                    + "options is `false` (full fidelity).",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's audit events. `compact=true` collapses them to a thinner shape, and a `cursor` switches to the cursor envelope.",
                            content = @Content(schema = @Schema(oneOf = {
                                    ResponseDataObjectListAuditEventValueObject.class,
                                    ResponseDataObjectListCompactAuditEventValueObject.class,
                                    CursorPaginatedResponseDataObjectAuditEventValueObject.class,
                                    CursorPaginatedResponseDataObjectCompactAuditEventValueObject.class
                            }))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Object getDatasetAuditEvents(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Opaque keyset-pagination cursor token.")
            @QueryParam("cursor") CursorArg cursorArg,
            @Parameter(description = "Maximum number of entries to return. In cursor mode this is the page size (default "
                    + DEFAULT_AUDIT_EVENT_PAGE_SIZE + "). Without a `cursor`, omitting it returns the whole trail; supplying it "
                    + "returns the MOST RECENT `limit` entries, still oldest-first within that window. Applied last, "
                    + "after `excludeEmpty` and `compact`.")
            @QueryParam("limit") @Nullable LimitArg limitArg,
            @Parameter(description = "Collapse runs of consecutive same-(eventType, performer, onBehalfOf) events into one entry with `collapsedCount` + `lastOccurrence`. Default `false`.")
            @QueryParam("compact") @DefaultValue("false") boolean compact,
            @Parameter(description = "Drop entries with no eventType AND blank note/detail (boring update ticks). Default `false`. Combine with `compact=true` for a tight curator-story view.")
            @QueryParam("excludeEmpty") @DefaultValue("false") boolean excludeEmpty
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( cursorArg != null ) {
            int pageSize = limitArg != null ? limitArg.getValue() : DEFAULT_AUDIT_EVENT_PAGE_SIZE;
            CursorPage<AuditEventValueObject> page = auditEventService
                    .getEventsByCursor( ee, cursorArg.getValue(), pageSize )
                    .map( AuditEventValueObject::new );
            if ( excludeEmpty ) {
                // CursorPage extends AbstractList<O>, so stream directly off it
                List<AuditEventValueObject> filtered = page.stream()
                        .filter( e -> !isEmptyUpdate( e ) )
                        .collect( Collectors.toList() );
                page = new CursorPage<>( filtered, page.getSort(), page.getLimit(),
                        page.getNextCursor(), page.getPrevCursor(), page.getTotalElements() );
            }
            if ( compact ) {
                List<CompactAuditEventValueObject> collapsed = collapseAuditEvents( page );
                CursorPage<CompactAuditEventValueObject> compactPage = new CursorPage<>(
                        collapsed,
                        page.getSort(),
                        page.getLimit(),
                        page.getNextCursor(),
                        page.getPrevCursor(),
                        page.getTotalElements() );
                return paginateByCursor( compactPage, new String[] { "id" } );
            }
            return paginateByCursor( page, new String[] { "id" } );
        }
        List<AuditEventValueObject> out = auditEventService.getEvents( ee ).stream()
                .map( AuditEventValueObject::new )
                .collect( Collectors.toList() );
        if ( excludeEmpty ) {
            out = out.stream().filter( e -> !isEmptyUpdate( e ) ).collect( Collectors.toList() );
        }
        if ( compact ) {
            return respond( mostRecent( collapseAuditEvents( out ), limitArg ) );
        }
        return respond( mostRecent( out, limitArg ) );
    }

    /**
     * Page size used by {@link #getDatasetAuditEvents} in cursor mode when the caller supplies no {@code limit}.
     */
    private static final int DEFAULT_AUDIT_EVENT_PAGE_SIZE = 20;

    /**
     * Trim an audit-event list to its last {@code limit} entries, preserving their order.
     * <p>
     * The trail is served oldest-first, so the interesting end for a caller asking for N entries is the
     * tail: taking the head would hand a history view the oldest events and never reach the recent ones.
     * A null {@code limitArg} means the caller sent no {@code limit} and the list is returned untouched,
     * so an unparameterized request still gets the whole trail.
     */
    private static <T> List<T> mostRecent( List<T> events, @Nullable LimitArg limitArg ) {
        if ( limitArg == null ) {
            return events;
        }
        int limit = limitArg.getValue();
        if ( events.size() <= limit ) {
            return events;
        }
        return new ArrayList<>( events.subList( events.size() - limit, events.size() ) );
    }

    /**
     * An audit event entry is "empty" / boring when it carries no specific {@code eventType} and
     * its {@code note} + {@code detail} are both blank — i.e. just a "something was touched" tick
     * with no story value to a curator scanning the trail.
     */
    private static boolean isEmptyUpdate( AuditEventValueObject e ) {
        if ( e.getEventType() != null ) {
            return false;
        }
        return ( e.getNote() == null || e.getNote().trim().isEmpty() )
                && ( e.getDetail() == null || e.getDetail().trim().isEmpty() );
    }

    /**
     * Fold a chronological audit-event list into runs sharing the same (eventType, performer, onBehalfOf) triple.
     * Each maximal run emits ONE {@link CompactAuditEventValueObject} carrying the first event's full
     * content, a {@code collapsedCount} = run length, and a {@code lastOccurrence} = date of the LAST
     * event in the run (= the first event's date for a solo entry).
     */
    private static List<CompactAuditEventValueObject> collapseAuditEvents( List<AuditEventValueObject> events ) {
        List<CompactAuditEventValueObject> out = new ArrayList<>();
        if ( events == null || events.isEmpty() ) {
            return out;
        }
        AuditEventValueObject runHead = null;
        int runCount = 0;
        Date runLast = null;
        for ( AuditEventValueObject ev : events ) {
            if ( runHead != null
                    && Objects.equals( ev.getEventType(), runHead.getEventType() )
                    && Objects.equals( ev.getPerformer(), runHead.getPerformer() )
                    // onBehalfOf is part of the identity of a run, not a detail of it: an agent writes every
                    // commit under its own credential, so two commits made for DIFFERENT curators share an
                    // eventType and a performer and would otherwise collapse into one entry naming whichever
                    // curator happened to be first.
                    && Objects.equals( ev.getOnBehalfOf(), runHead.getOnBehalfOf() ) ) {
                runCount++;
                if ( ev.getDate() != null ) {
                    runLast = ev.getDate();
                }
            } else {
                if ( runHead != null ) {
                    out.add( new CompactAuditEventValueObject( runHead, runCount, runLast ) );
                }
                runHead = ev;
                runCount = 1;
                runLast = ev.getDate();
            }
        }
        out.add( new CompactAuditEventValueObject( runHead, runCount, runLast ) );
        return out;
    }

    /*
     * Per-dataset annotation-set surface. The handler bodies live on
     * AnnotationSetsWebService — these wrappers exist because Jersey resolves
     * /datasets/* against the class-level @Path("/datasets") and never falls
     * through to AnnotationSetsWebService's class-level @Path("/"), so the
     * routes have to be declared on this resource class to be reachable.
     */

    @POST
    @Path("/{dataset}/annotation-sets")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Attach an AnnotationSet to a dataset.",
            description = "Idempotent on `(role, runId)`: a retry returns the existing row as 200 OK "
                    + "rather than 201 Created. Body's `role` selects PROPOSAL / DRAFT / SNAPSHOT.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The annotation set as attached; 201 when this call created it.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = AnnotationSetsWebService.AnnotationSetResponse.class))),
                    @ApiResponse(responseCode = "201", description = "The annotation set as created.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = AnnotationSetsWebService.AnnotationSetResponse.class)))
            })
    public Response submitDatasetAnnotationSet(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable AnnotationSetsWebService.AnnotationSetRequest body
    ) {
        return annotationSetsWebService.submitAnnotationSet( datasetArg, body );
    }

    @POST
    @Path("/{dataset}/annotation-sets/snapshot")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Capture the dataset's current curation as an immutable SNAPSHOT AnnotationSet.",
            description = "Takes the backup for you: the server reads the current basics, publications "
                    + "(with the evidence on record for each), design, tags, sample characteristics and curation note "
                    + "and stores them as the AnnotationSet's `payloadJson`. "
                    + "Append-only, and deliberate: this is the backup you take before letting an agent apply a "
                    + "batch of changes. `PUT /datasets/{id}/curation` also takes one on its own — an automatic "
                    + "capture of what each commit displaced, marked by a `precommit-` run id — so this endpoint "
                    + "is for the backup you want at a moment of your choosing.\n\n"
                    + "The payload is a `CurationDocument`, the same shape `PUT /datasets/{id}/curation` accepts. "
                    + "That is what makes the two companion operations free: "
                    + "`POST /datasets/{id}/annotation-sets/{setId}/restore?dryRun=true` compares the snapshot "
                    + "with the present, and the same call without `dryRun` puts it back.\n\n"
                    + "Emits no audit event, so the dataset's `lastUpdated` does not move: a backup must not "
                    + "modify what it backs up, and `lastUpdated` is the optimistic-concurrency token the "
                    + "curation commit checks. The AnnotationSet row is its own record of the capture, carrying "
                    + "`createdAt`, `createdBy` and `runId`. (PROPOSAL and DRAFT do emit an `AnnotationSetEvent`.)",
            responses = {
                    @ApiResponse(responseCode = "201", description = "The snapshot was captured.",
                            content = @Content(schema = @Schema(implementation = AnnotationSetsWebService.AnnotationSetResponse.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response snapshotDatasetCuration(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Optional note recorded as the snapshot's producer identity, e.g. why the backup was taken.")
            @QueryParam("createdBy") @Nullable String createdBy
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        AnnotationSetsWebService.AnnotationSetRequest body = new AnnotationSetsWebService.AnnotationSetRequest();
        body.role = "snapshot";
        body.createdBy = createdBy;
        body.payloadJson = writeSnapshotPayload( buildCurationSnapshot( ee ) );
        return annotationSetsWebService.submitAnnotationSet( datasetArg, body );
    }

    @POST
    @Path("/{dataset}/annotation-sets/{setId}/restore")
    @Produces(MediaType.APPLICATION_JSON)
    // GROUP_AGENT included deliberately, and it grants no capability the agent lacks: a restore
    // REPLAYS the snapshot through PUT /datasets/{id}/curation, which is
    // @Secured({"GROUP_USER", "ACL_SECURABLE_EDIT"}) and already open to agents -- an agent that
    // wanted this could post the snapshot document to the commit route itself. Without it the
    // actor that makes a change cannot revert it: gemmaAgent took a snapshot (201) and was
    // refused the replay (403), which is the one asymmetry that makes an edit irreversible for
    // the party performing it. Every neighbouring route here (submit, snapshot, list) already
    // includes GROUP_AGENT.
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Restore a dataset's curation from a SNAPSHOT, or compare it with the present.",
            description = "Replays the snapshot's `CurationDocument` through the ordinary all-or-none commit, so "
                    + "there is no second diff implementation that could disagree with the first.\n\n"
                    + "`?dryRun=true` is the compare: it reports exactly what would change to get back to the "
                    + "snapshot, and writes nothing.\n\n"
                    + "🛑 A restore returns the curation's CONTENT, not its IDENTITY. Entities whose ids no longer "
                    + "exist — because an intervening run deleted and recreated them — come back as new rows with "
                    + "new ids, and any differential-expression analysis that survived that run is cascaded again "
                    + "on the way back. Run with `dryRun=true` first and read `requiresForce`.\n\n"
                    + "Two commit rules read differently on a restore. The free-text experiment-tag checks "
                    + "(`UNGROUNDED_NOT_DECLARED`, `FREE_TEXT_NOT_HOOKED`) do not apply to the tags a snapshot "
                    + "re-creates. And a statement the snapshot holds WITHOUT a second predicate/object pair has "
                    + "the live pair cleared — except in a snapshot captured before 2026-09-08T16:43:10Z, when "
                    + "snapshots did not record pairs at all; there the live pair is kept.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Restored, or (dryRun) the predicted changes."),
                    @ApiResponse(responseCode = "400", description = "The set is not a SNAPSHOT, or its payload is not a CurationDocument.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "The restore would delete analyses or strand a subset; retry with ?force=true.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<CurationCommitReport> restoreDatasetCurationFromSnapshot(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the annotation set.") @PathParam("setId") Long setId,
            @Parameter(description = "Predict the changes without writing. This is the 'compare with the snapshot' mode.")
            @QueryParam("dryRun") @DefaultValue("false") Boolean dryRun,
            @Parameter(description = "Consent to the restore's consequences (analysis cascade, stranded subsets).")
            @QueryParam("force") @DefaultValue("false") Boolean force,
            @Parameter(description = "Which curator this restore is FOR, when an agent is carrying it. Agents and "
                    + "admins only. A restore is a write like any other and mints its own snapshot, so it names "
                    + "the curator the same way a commit does; the document is Gemma's own bytes and has nowhere "
                    + "to carry the answer, which makes the parameter the only place it can come from.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        AnnotationSet set = requireSnapshotFor( setId, ee );
        CurationDocument snapshot = readSnapshotPayload( set );
        RestoreIdentityDelta identity = reconcileSnapshotForRestore( snapshot, ee, recordsSecondPairs( set ) );
        // The baseline token belongs to the moment the snapshot was taken, not to now; a restore is deliberately
        // overwriting whatever happened since, so carrying it would 409 on exactly the case this exists for.
        snapshot.setBaseline( null );
        CurationCommitReport report = doCommitCuration( datasetArg, snapshot, dryRun, force, false,
                resolveActingIdentityIfNamed( onBehalfOf ), false, true );
        // Attached on BOTH the dry run and the apply. The dry run is the only step a human reads before
        // deciding, and its section tallies say "one tag created" for an entity that is really being
        // re-identified -- measured 2026-09-03: tag 9018 came back as 9019 and nothing in the preview said so.
        report.setIdentityDelta( identity.reidentified, identity.deleted );
        return respond( report );
    }

    @GET
    @GZIP
    @Path("/{dataset}/annotation-sets")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "List AnnotationSets attached to a dataset, newest first.",
            description = "`?role=` filters by role (`proposal`/`draft`/`snapshot`/`commit`/`all`). "
                    + "`?source=` filters by source. `?createdBy=` filters by producer identity. "
                    + "`?shape=full|meta` selects response shape.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Newest first. `?shape=meta` returns the summary rows instead of the full sets.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, array = @ArraySchema(schema = @Schema(oneOf = { AnnotationSetsWebService.AnnotationSetResponse.class, AnnotationSetsWebService.AnnotationSetSummaryResponse.class })))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public Response listDatasetAnnotationSets(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Filter by role: `proposal`, `draft`, `snapshot`, `commit`, or `all` (default).")
            @QueryParam("role") @Nullable String role,
            @Parameter(description = "Filter by source.")
            @QueryParam("source") @Nullable String source,
            @Parameter(description = "Filter by createdBy (username or agent run identifier).")
            @QueryParam("createdBy") @Nullable String createdBy,
            @Parameter(description = "Response shape: `full` (default; carries payloadJson) "
                    + "or `meta` (thin projection, payloadSize only).")
            @QueryParam("shape") @Nullable String shape,
            @Parameter(description = "Filter by kind: `proposal`, `audit`, `evaluation`, `qc`, or `all` (default). "
                    + "`all` leaves out `qc`, which is listed only when asked for by name.")
            @QueryParam("kind") @Nullable String kind
    ) {
        return annotationSetsWebService.listAnnotationSets( datasetArg, role, source, createdBy, shape, kind );
    }

    /* ============== curation decisions (refusals) ============== */

    /**
     * Record a curator's standing ruling that a change must NOT be made -- or,
     * rarely, that one may be.
     */
    @POST
    @Path("/{dataset}/curation/decisions")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Record a refusal (or an approval) on a dataset",
            description = "A refusal has nothing to commit -- the whole content is the \"no\" -- so this is "
                    + "where it lives. Without it a curator who rules against a proposed edit can only "
                    + "delete the proposal, losing the fact that they considered it, or leave it, where it "
                    + "reads as pending forever.\n\n"
                    + "`decision` is `refused` or `allowed`. `scope` is `item` (this tag, this deletion), "
                    + "`key` (everything under a key, INCLUDING siblings not yet proposed) or `proposal` "
                    + "(a whole annotation set, which `annotationSetId` names instead of a key).\n\n"
                    + "🛑 `decisionKey` describes WHAT was ruled on, not which proposed item was in front of "
                    + "the curator. The point of a refusal is that the same edit is not proposed again next "
                    + "quarter, and next quarter's proposal is a new item with a new id -- so a ruling keyed "
                    + "on an item can never match the thing it exists to prevent. It is opaque here: Gemma "
                    + "never parses curation content, so the producer computes and matches it.\n\n"
                    + "🛑 GEMMA RECORDS A REFUSAL AND DOES NOT ENFORCE ONE. A commit that violates a standing "
                    + "refusal is not rejected. The gate belongs on the proposing side, where the key means "
                    + "something.\n\n"
                    + "`reason` is REQUIRED -- a refusal has no other content, and a later reader needs it to "
                    + "judge whether the refusal still applies. Free text.\n\n"
                    + "Append-only: lifting a refusal means posting `allowed`, not deleting the `refused`, so "
                    + "why it was refused survives the reversal.\n\n"
                    + "`?onBehalfOf=` names the person deciding and is honoured only for `GROUP_AGENT` / "
                    + "`GROUP_ADMIN`. 🛑 An agent MUST send it, naming the person who directed it and never its own "
                    + "account: `decidedBy` names a person. The agent's part is recorded in `judgeKind`, which "
                    + "defaults to `agent` for an agent caller and `curator` for anyone else.\n\n"
                    + "Per dataset. A ruling that applies corpus-wide is a CONVENTION and belongs in the "
                    + "curation rules the agent reads, not here.",
            responses = {
                    @ApiResponse(responseCode = "201", description = "The decision was recorded.",
                            content = @Content(schema = @Schema(implementation = CurationDecisionResponse.class))),
                    @ApiResponse(responseCode = "400",
                            description = "A field is missing or names no value, `reason` is blank, the "
                                    + "scope disagrees with the key / proposal given, or an agent sent no "
                                    + "`onBehalfOf` or named its own account.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "No such dataset or annotation set.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response recordCurationDecision(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "The person deciding. Required from an agent; agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Nullable CurationDecisionRequest body
    ) {
        if ( body == null ) {
            throw new BadRequestException( "Request body is required." );
        }
        SecurityUtil.requireOnBehalfOfFromAgent( onBehalfOf );
        CurationDecisionType decision;
        CurationDecisionScope scope;
        try {
            decision = CurationDecisionType.fromDbValue( body.decision );
            scope = CurationDecisionScope.fromDbValue( body.scope );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( e.getMessage() );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        AnnotationSet answered = null;
        if ( body.annotationSetId != null ) {
            answered = annotationSetService.load( body.annotationSetId );
            if ( answered == null ) {
                throw new NotFoundException( "No annotation set with id " + body.annotationSetId );
            }
        }
        String decidedBy = SecurityUtil.resolveActingIdentity( onBehalfOf );
        TriageJudgeKind kind = resolveDecisionJudgeKind( body.judgeKind );
        CurationDecision d;
        try {
            d = curationDecisionService.decide( ee, decision, scope, body.decisionKey,
                    answered, body.reason, decidedBy, kind );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( e.getMessage(), e );
        }
        return Response.status( Response.Status.CREATED ).entity( toDecisionResponse( d ) ).build();
    }

    /**
     * The standing refusals on a dataset, or the whole decision log.
     */
    @GET
    @Path("/{dataset}/curation/decisions")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Read the standing refusals on a dataset",
            description = "By default one row per key: the STANDING decision, which is the most recent. "
                    + "Pass `?history=true` for the full append-only sequence, newest first, reversed "
                    + "decisions included.\n\n"
                    + "A key whose latest row is `allowed` appears here as allowed rather than vanishing: "
                    + "\"refused, then lifted\" and \"never ruled on\" are different states and the caller "
                    + "decides what each means.\n\n"
                    + "🛑 The scope is part of what a decision supersedes. A ruling on one item does not "
                    + "reverse a ruling on the whole key it belongs to, nor the other way round, so this can "
                    + "return an `item` row and a `key` row that look contradictory and are not.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The standing refusals by default, or every decision with `?history=true`.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, array = @ArraySchema(schema = @Schema(implementation = CurationDecisionResponse.class)))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public Response getCurationDecisions(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Return every decision rather than the standing one per key.")
            @QueryParam("history") @DefaultValue("false") boolean history
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        List<CurationDecision> rows = history
                ? curationDecisionService.findByInvestigation( ee )
                : curationDecisionService.standingFor( ee );
        List<CurationDecisionResponse> out = new ArrayList<>( rows.size() );
        for ( CurationDecision d : rows ) {
            out.add( toDecisionResponse( d ) );
        }
        return Response.ok( out ).build();
    }

    /**
     * Who decided: a person, or a machine. The caller's declaration wins; otherwise an agent caller records AGENT.
     * <p>
     * An agent must name the person it acts for (Paul, 2026-09-15), so naming someone no longer says a curator
     * judged. A curator's ruling that the agent only relays is declared as {@code judgeKind=curator}.
     */
    private static TriageJudgeKind resolveDecisionJudgeKind( @Nullable String declared ) {
        if ( declared != null && !declared.isBlank() ) {
            try {
                return TriageJudgeKind.fromDbValue( declared );
            } catch ( IllegalArgumentException e ) {
                throw new BadRequestException( "Unknown judgeKind '" + declared
                        + "'; expected agent or curator." );
            }
        }
        return SecurityUtil.isUserAgent() ? TriageJudgeKind.AGENT : TriageJudgeKind.CURATOR;
    }

    private static CurationDecisionResponse toDecisionResponse( CurationDecision d ) {
        CurationDecisionResponse r = new CurationDecisionResponse();
        r.id = d.getId();
        r.datasetId = d.getInvestigation() != null ? d.getInvestigation().getId() : null;
        r.decision = d.getDecision() != null ? d.getDecision().getDbValue() : null;
        r.scope = d.getScope() != null ? d.getScope().getDbValue() : null;
        r.decisionKey = d.getDecisionKey();
        r.annotationSetId = d.getAnnotationSet() != null ? d.getAnnotationSet().getId() : null;
        r.reason = d.getReason();
        r.decidedBy = d.getDecidedBy();
        r.judgeKind = d.getJudgeKind() != null ? d.getJudgeKind().getDbValue() : null;
        r.decidedAt = d.getDecidedAt();
        return r;
    }

    /** Body for {@link #recordCurationDecision}. */
    public static class CurationDecisionRequest {
        @Schema(allowableValues = { "refused", "allowed" })
        @JsonProperty("decision")
        public String decision;
        @Schema(allowableValues = { "item", "key", "proposal" })
        @JsonProperty("scope")
        public String scope;
        /**
         * WHAT was ruled on, in your own terms -- not which proposed item was
         * in front of the curator. Required except for scope `proposal`.
         */
        @JsonProperty("decisionKey")
        @JsonAlias("decision_key")
        @Nullable
        public String decisionKey;
        /** The proposal answered. Required for scope `proposal`, optional otherwise. */
        @JsonProperty("annotationSetId")
        @JsonAlias("annotation_set_id")
        @Nullable
        public Long annotationSetId;
        /** Why. REQUIRED -- a refusal has no other content. Free text. */
        @JsonProperty("reason")
        public String reason;
        @Schema(allowableValues = { "agent", "curator" })
        @JsonProperty("judgeKind")
        @Nullable
        public String judgeKind;
    }

    /** Wire shape of one curation decision. */
    public static class CurationDecisionResponse {
        public Long id;
        @JsonProperty("datasetId")
        public Long datasetId;
        @Schema(allowableValues = { "refused", "allowed" })
        public String decision;
        @Schema(allowableValues = { "item", "key", "proposal" })
        public String scope;
        @JsonProperty("decisionKey")
        @Nullable
        public String decisionKey;
        @JsonProperty("annotationSetId")
        @Nullable
        public Long annotationSetId;
        public String reason;
        @JsonProperty("decidedBy")
        public String decidedBy;
        @Schema(allowableValues = { "agent", "curator" })
        @JsonProperty("judgeKind")
        public String judgeKind;
        @JsonProperty("decidedAt")
        public Date decidedAt;
    }

    /* ============== curation lock ============== */

    /**
     * 🛑 This route deliberately serves the BARE object, not the {@code {"data": …}} envelope the rest of the
     * service uses. Do not "fix" the inconsistency.
     *
     * <p>The curation UI's {@code api/client.ts} unwraps only when a {@code data} key is present and nothing but
     * envelope keys sits beside it, so the bare body passes through intact and {@code getCurationLock} types it as
     * {@code CurationLock}. Wrapping it would make the client read {@code locked} off the envelope, get
     * {@code undefined} — falsy — and conclude that nobody holds the lock. It would not error. It would invite a
     * second curator into an experiment someone else is editing, which is the failure this lock exists to
     * prevent, and no test here would catch it because the response is still valid JSON.</p>
     *
     * <p>The inconsistency was raised by cab on 2026-09-09 after their cleanup read {@code data.locked}, got
     * {@code {}} and skipped a release, leaving a dataset locked for its lease. That was a client assuming an
     * envelope it had not checked, not a shape problem; cab now accepts both. uib established the direction of
     * the danger and asked that it not change without their client landing first.</p>
     *
     * <p>⇒ If this ever does gain the envelope: uib's client goes first, this second, and the two are separate
     * deploys. Not a change to make quietly alongside something else.</p>
     */
    @GET
    @Path("/{dataset}/curation/lock")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Who is curating this dataset right now",
            description = "`{\"locked\": false}` when free. A lapsed claim reads as free — expiry is never "
                    + "swept, so an abandoned tab frees itself.\n\n"
                    + "Note this route answers with the bare object rather than the `{\"data\": …}` envelope the "
                    + "rest of the service uses. Read `locked` off the top level; reading `data.locked` yields "
                    + "nothing, which is indistinguishable from \"not locked\".",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Always a body: `locked` is false and the other fields are absent when nobody holds the lock.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = CurationLockResponse.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public Response getCurationLock( @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        return Response.ok( toLockResponse( curationLockService.current( ee ).orElse( null ) ) ).build();
    }

    @POST
    @Path("/{dataset}/curation/lock")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Take, refresh or steal the curation lock",
            description = "🛑 **Holding this lock now blocks other people's writes.** A commit, restore or "
                    + "sign by anyone else on this dataset is refused 409 `LOCK_REQUIRED` while the lease "
                    + "lasts. It previously gated only sign-off and was advisory everywhere else; that is no "
                    + "longer true, and any client written against \"a held lock is never permission\" needs "
                    + "re-reading.\n\n"
                    + "The correctness guarantee is still the commit's `baseline.lastModified` 409 — the lock "
                    + "does not replace it. What the lock adds is stating a claim BEFORE the work instead of "
                    + "discovering the collision after it, which is what a batch run needs.\n\n"
                    + "A dataset nobody holds commits exactly as before, so acquiring is not a precondition "
                    + "for writing. A dry-run preflight is never gated.\n\n"
                    + "`?steal=true` takes a lock someone else holds. Always available, by design — there is no "
                    + "unlock ceremony to forget — and it destroys nothing, because the displaced curator's "
                    + "draft is a separate row. Their next commit 409s and they re-sync.\n\n"
                    + "Emits no audit event: an audit event moves `lastUpdated`, which is the very token the "
                    + "commit checks, so taking a lock would 409 every draft in flight on the dataset.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Granted, refreshed or stolen.",
                            content = @Content(schema = @Schema(implementation = CurationLockResponse.class))),
                    @ApiResponse(responseCode = "409", description = "Held by someone else; retry with ?steal=true.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response acquireCurationLock(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Take a lock another curator holds.")
            @QueryParam("steal") @DefaultValue("false") Boolean steal,
            @Parameter(description = "Lease length in minutes; defaults to 30.")
            @QueryParam("ttlMinutes") @DefaultValue("30") Integer ttlMinutes,
            @Parameter(description = "Which curator is taking the lock. Agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Parameter(description = "What is taking the lock, when that is a job — e.g. "
                    + "`category-policy-rebuild-2026-08-09`. Shown to a curator this lock blocks, who has to "
                    + "decide whether to wait or steal. Omit for a person.")
            @QueryParam("runId") @Nullable String runId,
            @Parameter(description = "Which agent, when the holder is one. Omit for a person.")
            @QueryParam("agentName") @Nullable String agentName
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        String holder = SecurityUtil.resolveActingIdentity( onBehalfOf );
        try {
            return Response.ok( toLockResponse( curationLockService.acquire( ee, holder,
                    Boolean.TRUE.equals( steal ), ttlMinutes, runId, agentName ) ) ).build();
        } catch ( CurationLockService.CurationLockedException e ) {
            // 409 rather than 403: the caller is permitted, the dataset is busy. Naming the holder is the point --
            // "someone else has it" without saying who leaves the curator with nobody to ask.
            throw new jakarta.ws.rs.ClientErrorException( e.getMessage()
                    + " Retry with ?steal=true to take it.", Response.Status.CONFLICT );
        }
    }

    @DELETE
    @Path("/{dataset}/curation/lock")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Release the curation lock",
            description = "Releases only your own lock, unless you are an admin. 204 either way — a release "
                    + "that finds nothing has still achieved what it asked for.",
            responses = {
                    @ApiResponse(responseCode = "204", description = "The lock was released, or there was none to release.")
            })
    public Response releaseCurationLock(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Whose lock to release. Agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        String holder = SecurityUtil.resolveActingIdentity( onBehalfOf );
        if ( !curationLockService.release( ee, holder ) && SecurityUtil.isUserAdmin() ) {
            curationLockService.forceRelease( ee );
        }
        return Response.noContent().build();
    }

    /**
     * Maximum datasets per bulk lock request. Matches the bulk pipeline-status cap.
     * <p>
     * A run larger than this chunks. That is deliberate rather than a limitation to raise later: a claim over
     * hundreds of datasets is held for a fixed lease, and a caller that has to ask for it in chunks is a caller
     * that notices how much of the corpus it is holding.
     */
    private static final int MAX_CURATION_LOCK_BULK = 500;

    /** Body for the bulk lock routes. */
    public static class CurationLockBulkRequest {
        @Nullable
        private List<Long> datasetIds;

        @Nullable
        public List<Long> getDatasetIds() {
            return datasetIds;
        }

        @com.fasterxml.jackson.annotation.JsonProperty("datasetIds")
        public void setDatasetIds( @Nullable List<Long> datasetIds ) {
            this.datasetIds = datasetIds;
        }
    }

    /** One dataset's outcome in a bulk lock request. */
    public static class CurationLockBulkResult {
        @Schema(description = "Whether this request took or refreshed the lock on this dataset.")
        public boolean granted;
        @Schema(description = "Why it was not granted; null when it was. Currently only `heldByAnother`.")
        public String reason;
        @Schema(description = "The lock as it now stands — the caller's if granted, the incumbent's if not.")
        public CurationLockResponse lock;
    }

    @GET
    @Path("/curation/locks")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Who is curating each of these datasets right now",
            description = "The bulk read of `GET /datasets/{dataset}/curation/lock`. The lock question is asked "
                    + "about a LIST — the curation queue pages up to 1000 rows — and asking per row is a "
                    + "round-trip per row to paint one screen. One `in` query serves the whole page.\n\n"
                    + "Only datasets that are actually held appear in the map. An id that is absent is not "
                    + "locked, which is the same thing an unlocked dataset's single-dataset read reports.\n\n"
                    + "🛑 A lapsed lease is NOT a holder. Nothing sweeps expiry, so the table still contains "
                    + "rows past their `expiresAt`; those are dropped here exactly as the single-dataset route "
                    + "drops them, and exactly as the commit gate does. A stale-but-unreaped lock can never "
                    + "block a write or appear in this map.\n\n"
                    + "Datasets the caller cannot read are dropped rather than failing the request.",
            responses = @ApiResponse(responseCode = "200", description = "Who holds the curation lock on each dataset, keyed by dataset id.", useReturnTypeSchema = true, content = @Content()))
    public ResponseDataObject<Map<Long, CurationLockResponse>> getCurationLocks(
            @Parameter(description = "Dataset identifiers, comma-separated. Each is an ExpressionExperiment id or short name.", schema = @Schema(implementation = DatasetArrayArg.class), explode = Explode.FALSE)
            @QueryParam("datasets") DatasetArrayArg datasets
    ) {
        if ( datasets == null ) {
            return respond( Collections.emptyMap() );
        }
        // Resolved through DatasetArrayArg so the collection convention matches the rest of /datasets:
        // comma-delimited with explode=false. Repeated params silently yield one result.
        Collection<ExpressionExperiment> ees = datasetArgService.getEntities( datasets );
        if ( ees.isEmpty() ) {
            return respond( Collections.emptyMap() );
        }
        Set<Long> ids = ees.stream().map( ExpressionExperiment::getId ).collect( Collectors.toSet() );
        Map<Long, CurationLockResponse> out = new LinkedHashMap<>();
        for ( Map.Entry<Long, CurationLock> e : curationLockService.current( ids ).entrySet() ) {
            out.put( e.getKey(), toLockResponse( e.getValue() ) );
        }
        return respond( out );
    }

    @POST
    @Path("/curation/locks/query")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Who is curating each of these datasets right now, for a large list",
            description = "The same answer as `GET /datasets/curation/locks`, with the ids in a body instead of "
                    + "the query string.\n\n"
                    + "🛑 It exists for size. A thousand ids is roughly 7 KB of query string, and the whole "
                    + "request line has to fit the container's header limit — 8 KB by default on Tomcat — so "
                    + "the queue's largest page sits right on that boundary. Past it the request is refused by "
                    + "the container with a 400 that says nothing about datasets, which is a bad way to find "
                    + "out. Use the GET for a handful and this for a page.\n\n"
                    + "A POST that only reads, for the same reason `POST /datasets/pipeline-status` is one. It "
                    + "writes nothing and takes no lock.\n\n"
                    + "Same contract as the GET: only held datasets appear, an absent id is not locked, a "
                    + "lapsed lease is not a holder, and unreadable ids are dropped. Cap: "
                    + MAX_CURATION_LOCK_READ_BULK + " ids.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Who holds the curation lock on each dataset, keyed by dataset id.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Missing or empty `datasetIds`, or over the cap.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Map<Long, CurationLockResponse>> getCurationLocksBulk(
            @Nullable CurationLockBulkRequest body
    ) {
        List<Long> ids = requireBulkLockIds( body, MAX_CURATION_LOCK_READ_BULK );
        // Resolved first so the lock lookup runs over readable ids only: a caller must not be able to learn
        // that a dataset is locked by asking about one they cannot see.
        Set<Long> readable = resolveReadableDatasets( ids ).stream()
                .map( ExpressionExperiment::getId ).collect( Collectors.toSet() );
        Map<Long, CurationLockResponse> out = new LinkedHashMap<>();
        for ( Map.Entry<Long, CurationLock> e : curationLockService.current( readable ).entrySet() ) {
            out.put( e.getKey(), toLockResponse( e.getValue() ) );
        }
        return respond( out );
    }

    @POST
    @Path("/curation/locks")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Take or refresh the curation lock on many datasets in one round-trip",
            description = "For a batch run that wants to state its claim over the datasets it is about to work "
                    + "on, rather than discovering a collision one dataset at a time after doing each one's "
                    + "work. Holding these locks refuses everyone else's commits on those datasets — see "
                    + "`POST /datasets/{dataset}/curation/lock`.\n\n"
                    + "🛑 **Partial by design: this never fails as a unit.** Each dataset gets its own entry, "
                    + "`granted` true or false with the incumbent named. An all-or-nothing batch would be the "
                    + "wrong shape — one dataset held by a curator would sink a 500-dataset claim, and the "
                    + "caller can simply proceed with what it got and skip the rest.\n\n"
                    + "`steal=true` applies to every id in the request. Prefer taking what is free and skipping "
                    + "the rest: a batch that steals is a batch that overrides whatever a curator is in the "
                    + "middle of, on every dataset at once.\n\n"
                    + "⚠️ Nothing sweeps expiry, so a run that dies holds its claims until the lease lapses. "
                    + "Keep `ttlMinutes` near the time you actually need and re-take rather than asking for "
                    + "hours up front. Releasing when done is `POST /datasets/curation/locks/release`.\n\n"
                    + "Hard cap: " + MAX_CURATION_LOCK_BULK + " ids per request; a larger run chunks. IDs the "
                    + "caller cannot read are dropped rather than 404ing the batch.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The lock state of each dataset after the attempt, keyed by dataset id.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Missing or empty `datasetIds`, or over the cap.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Map<Long, CurationLockBulkResult>> acquireCurationLocks(
            @Parameter(description = "Take locks other curators hold. Applies to every id in the request.")
            @QueryParam("steal") @DefaultValue("false") Boolean steal,
            @Parameter(description = "Lease length in minutes; defaults to 30.")
            @QueryParam("ttlMinutes") @DefaultValue("30") Integer ttlMinutes,
            @Parameter(description = "Which curator the batch is acting for. Agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Parameter(description = "What is taking the lock, when that is a job — e.g. "
                    + "`category-policy-rebuild-2026-08-09`. Shown to a curator this lock blocks, who has to "
                    + "decide whether to wait or steal. Omit for a person.")
            @QueryParam("runId") @Nullable String runId,
            @Parameter(description = "Which agent, when the holder is one. Omit for a person.")
            @QueryParam("agentName") @Nullable String agentName,
            @Nullable CurationLockBulkRequest body
    ) {
        List<Long> ids = requireBulkLockIds( body, MAX_CURATION_LOCK_BULK );
        String holder = SecurityUtil.resolveActingIdentity( onBehalfOf );
        Map<Long, CurationLockBulkResult> out = new LinkedHashMap<>( ids.size() );
        for ( ExpressionExperiment ee : resolveReadableDatasets( ids ) ) {
            CurationLockBulkResult r = new CurationLockBulkResult();
            try {
                r.lock = toLockResponse( curationLockService.acquire( ee, holder,
                        Boolean.TRUE.equals( steal ), ttlMinutes, runId, agentName ) );
                r.granted = true;
            } catch ( CurationLockService.CurationLockedException e ) {
                // Not an error for a batch: it asked about many and this one is busy. The incumbent is named
                // so the caller can report or retry, and the rest of the batch is unaffected.
                r.granted = false;
                r.reason = "heldByAnother";
                r.lock = toLockResponse( curationLockService.current( ee ).orElse( null ) );
            }
            out.put( ee.getId(), r );
        }
        return respond( out );
    }

    @POST
    @Path("/curation/locks/release")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Release the curation lock on many datasets in one round-trip",
            description = "The companion to `POST /datasets/curation/locks`, and the thing a finished batch run "
                    + "should call. Without it a completed run's claims sit until their lease lapses, blocking "
                    + "curators on datasets nothing is working on any more.\n\n"
                    + "Releases only the locks this caller holds; ids held by someone else are reported "
                    + "`released: false` rather than refused, so a batch can release its whole set without "
                    + "first working out which ones it still owns.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Whether the lock was released on each dataset, keyed by dataset id.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Missing or empty `datasetIds`, or over the cap.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Map<Long, Boolean>> releaseCurationLocks(
            @Parameter(description = "Which curator the batch is acting for. Agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Nullable CurationLockBulkRequest body
    ) {
        List<Long> ids = requireBulkLockIds( body, MAX_CURATION_LOCK_BULK );
        String holder = SecurityUtil.resolveActingIdentity( onBehalfOf );
        Map<Long, Boolean> out = new LinkedHashMap<>( ids.size() );
        for ( ExpressionExperiment ee : resolveReadableDatasets( ids ) ) {
            out.put( ee.getId(), curationLockService.release( ee, holder ) );
        }
        return respond( out );
    }

    /**
     * Maximum datasets per bulk lock READ. Higher than the write cap because a read is one query and holds
     * nothing: the curation queue's largest page is 1000 rows, and the point of the route is one request per
     * screen.
     */
    private static final int MAX_CURATION_LOCK_READ_BULK = 1000;

    private static List<Long> requireBulkLockIds( @Nullable CurationLockBulkRequest body, int cap ) {
        if ( body == null || body.getDatasetIds() == null || body.getDatasetIds().isEmpty() ) {
            throw new BadRequestException( "A request body with non-empty 'datasetIds' is required." );
        }
        // Deduplicated, caller order preserved: a repeated id would otherwise acquire twice and, on release,
        // report a second false for a lock the first entry already dropped.
        List<Long> ids = new ArrayList<>( new LinkedHashSet<>( body.getDatasetIds() ) );
        if ( ids.size() > cap ) {
            throw new BadRequestException( "At most " + cap
                    + " datasets per request; got " + ids.size() + ". Chunk the run." );
        }
        return ids;
    }

    /**
     * Resolve ids to datasets the caller can read, dropping the ones they cannot.
     * <p>
     * Same ACL-pre-filtered load the bulk pipeline-status route uses: {@code load(Filters, Sort)} filters in
     * the query (see {@code SecurableFilteringVoEnabledService}), so this is one round-trip for the whole
     * batch rather than one per id, and unreadable or absent ids simply do not come back.
     * <p>
     * Dropped rather than 404: a batch asking about 500 datasets should not lose the whole request to one id
     * it cannot see, and the response is keyed by id so the caller can tell what came back.
     */
    private List<ExpressionExperiment> resolveReadableDatasets( List<Long> ids ) {
        Filters filters = Filters.by(
                expressionExperimentService.getFilter( "id", Long.class, Filter.Operator.in, ids ) );
        return expressionExperimentService.load( filters, null );
    }

    private static CurationLockResponse toLockResponse( @Nullable ubic.gemma.model.common.auditAndSecurity.curation.CurationLock lock ) {
        CurationLockResponse r = new CurationLockResponse();
        r.locked = lock != null;
        if ( lock != null ) {
            r.lockedBy = lock.getLockedBy();
            r.lockedAt = lock.getLockedAt();
            r.expiresAt = lock.getExpiresAt();
            r.stolenFrom = lock.getStolenFrom();
            r.stolenAt = lock.getStolenAt();
            r.runId = lock.getRunId();
            r.agentName = lock.getAgentName();
        }
        return r;
    }

    /** Wire shape of the curation lock. Field names are already the JSON names. */
    public static class CurationLockResponse {
        public boolean locked;
        public String lockedBy;
        public Date lockedAt;
        public Date expiresAt;
        public String stolenFrom;
        public Date stolenAt;
        /**
         * What is holding it, when that is a job rather than a person; null for a person.
         * <p>
         * `lockedBy` alone cannot answer the question a blocked curator actually has — wait, or steal? An
         * agent acting for someone records the CURATOR in `lockedBy`, so without these a batch mid-run and
         * a curator at lunch look identical.
         */
        public String runId;
        public String agentName;
    }

    /* ============== sign-off ============== */

    @POST
    @Path("/{dataset}/curation/sign")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Sign off a dataset's curation, applying what an ordinary commit holds back.",
            description = "🛑 Not `POST /datasets/{id}/publish`. That one flips the ACL with a named reviewer and "
                    + "is unrelated; this one applies curation.\n\n"
                    + "An ordinary `PUT /datasets/{id}/curation` refuses a change that would destroy derived data "
                    + "(409 `REQUIRES_FORCE`). Sign-off is where such a change belongs: it is the same commit, run "
                    + "once, with the analysis cascade, and **the signature is the consent** — no `?force=true`, "
                    + "and no admin requirement.\n\n"
                    + "**The lock is what gates it.** Take it with `POST /datasets/{id}/curation/lock` first; "
                    + "signing without it is 409 `LOCK_REQUIRED`, as is signing while someone else holds it. Sign "
                    + "is the one write that requires holding the lock; a commit or restore is refused only while "
                    + "someone else holds it.\n\n"
                    + "**With no request body — or an empty one** — the caller's `DRAFT` annotation set is what "
                    + "gets signed: that is the held-back delta, and its payload must be a `CurationDocument`. "
                    + "Pass a body with at least one section to sign something else; the body wins.\n\n"
                    + "Everything the ordinary commit does still happens: the pre-commit `SNAPSHOT`, the `COMMIT` "
                    + "annotation set parented to the proposal when `run.proposalSetId` is given, the "
                    + "`baseline.lastModified` 409, and the ontology-term gate.\n\n"
                    + "**A successful sign releases the lock**, because signing off ends the curator's turn — "
                    + "otherwise every signed dataset stays locked until its lease lapses. A sign that fails does "
                    + "not: the curator keeps the lock they need in order to re-read and sign again. A dry run "
                    + "never releases anything.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Signed (or, with ?dryRun=true, predicted)."),
                    @ApiResponse(responseCode = "400", description = "No body and no draft to sign, a draft whose payload is not a CurationDocument, or validation blockers.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "`LOCK_REQUIRED` (no lock, or held by someone else), `STALE_BASELINE`, or `PUBLICATION_REJECTED`.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<CurationCommitReport> signDatasetCuration(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Which curator is signing. Agents and admins only; the lock must be held by that identity.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Parameter(description = "Predict the sign without writing. Still requires the lock — a dry run of a sign a curator could not perform is a misleading answer.")
            @QueryParam("dryRun") @DefaultValue("false") Boolean dryRun,
            @Parameter(description = "Keep the lock instead of releasing it on success. For a batch run, which "
                    + "signs many datasets under one claim and would otherwise drop its lock at the first sign "
                    + "and have every later commit refused by its own gate.")
            @QueryParam("keepLock") @DefaultValue("false") Boolean keepLock,
            @Nullable CurationDocument body
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        String signer = SecurityUtil.resolveActingIdentity( onBehalfOf );
        requireCurationLockHeldBy( ee, signer );
        // An empty body counts as no body. A client that POSTs `{}` means "sign what I have been drafting", and
        // committing nothing while reporting success is the wrong answer to that.
        CurationDocument doc = hasAnySection( body ) ? body : readDraftPayloadForSigning( ee, signer );
        // 🛑 `run` is deliberately not a section, so a body carrying ONLY run provenance counts as "no body"
        // above and the curator's DRAFT is signed instead. The runId still describes THIS sign and has to
        // survive that, or a relay that dutifully sends one has it accepted and silently dropped — and the
        // snapshot records no courier, which is the whole reason to send it.
        if ( body != null && body.getRun() != null && doc.getRun() == null ) {
            doc.setRun( body.getRun() );
        }
        CurationCommitReport report = doCommitCuration( datasetArg, doc, dryRun, false, true, signer, true, false );
        if ( !dryRun && !Boolean.TRUE.equals( keepLock ) ) {
            // Signing off ends the curator's turn on this dataset, so the lock goes back with it -- otherwise
            // every signed dataset stays locked until its lease runs out or somebody steals it. Only on success,
            // and never on a dry run: a sign that 409'd leaves the curator holding the lock, which is exactly
            // what they need to re-read and sign again.
            //
            // ?keepLock=true is the batch case: one claim over many datasets, signing several of them. Releasing
            // per sign would drop that claim at the first one and every later commit in the run would then be
            // refused by the gate this same lock now applies.
            curationLockService.release( ee, signer );
        }
        return respond( report );
    }

    /** Whether a document asks for anything at all. {@code run} and {@code baseline} alone do not count -- they
     * describe a commit rather than being one. */
    private static boolean hasAnySection( @Nullable CurationDocument doc ) {
        return doc != null && ( doc.getBasics() != null || doc.getPublications() != null || doc.getDesign() != null
                || doc.getTags() != null || doc.getSampleCharacteristics() != null
                || doc.getCurationDetails() != null );
    }

    /**
     * The lock check, and the only gate on sign-off. Reads through {@link CurationLockService#isHeldBy}, so a
     * lapsed lease counts as nobody holding it — the same reading `GET .../curation/lock` reports.
     */
    /**
     * The commit gate: a write is refused while a DIFFERENT identity holds the curation lock.
     * <p>
     * 🛑 <b>This reverses a written invariant.</b> The lock was advisory — "nothing downstream may read a held
     * lock as permission" — with {@code baseline.lastModified} as the correctness guarantee and the lock there
     * only to make that 409 rare. It still is the correctness guarantee; what changed is that a claim can now
     * be stated BEFORE the work rather than discovered after it. That matters for a batch run: a 1000-dataset
     * job otherwise finds a collision one dataset at a time, after doing each one's work.
     * <p>
     * An unheld dataset commits exactly as before, so no existing caller has to acquire anything. Only a
     * foreign holder refuses. A lapsed lease is not a holder — {@link CurationLockService#current} reads an
     * expired row as empty — so a batch that dies mid-run frees its claims when the lease runs out rather than
     * wedging the corpus.
     * <p>
     * ⚠️ Deliberately NOT applied to a dry run: a preflight writes nothing, and refusing it would stop a
     * curator finding out what a commit WOULD do while somebody else holds the lock — which is exactly when
     * they most want to know.
     * <p>
     * {@code steal} remains available to everyone, so this gate never wedges: it makes a side edit deliberate
     * rather than impossible.
     */
    private void requireNoForeignCurationLock( ExpressionExperiment ee, @Nullable String actingAs ) {
        String holder = curationLockService.current( ee ).map( CurationLock::getLockedBy ).orElse( null );
        if ( holder == null ) {
            // Nobody holds it, or the lease lapsed. Commit as before -- the overwhelmingly common case, and
            // deciding it needs no caller identity at all. Resolving the identity first would make an
            // unauthenticated request fail HERE, turning what should be a 400 or a 403 into a 500.
            return;
        }
        String actor = actingAs != null ? actingAs : currentUsernameOrNull();
        if ( holder.equals( actor ) ) {
            return;
        }
        throw new CurationCommitConflictException( CurationCommitConflictException.Reason.LOCK_REQUIRED,
                "This dataset is held by " + holder + ", so committing would edit underneath them. Wait, ask "
                        + "them, or take it with POST /datasets/" + ee.getId() + "/curation/lock?steal=true." );
    }

    /**
     * The caller's username, or null when there is no recognized principal.
     * <p>
     * {@link SecurityUtil#getCurrentUsername()} throws rather than returning null in that case. Whoever cannot
     * be named cannot be the holder, which is all this gate needs to know -- and a request that would be
     * refused later for some other reason should reach that reason rather than dying here.
     */
    @Nullable
    private static String currentUsernameOrNull() {
        try {
            return SecurityUtil.getCurrentUsername();
        } catch ( RuntimeException e ) {
            return null;
        }
    }

    private void requireCurationLockHeldBy( ExpressionExperiment ee, String signer ) {
        if ( curationLockService.isHeldBy( ee, signer ) ) {
            return;
        }
        String holder = curationLockService.current( ee ).map( l -> l.getLockedBy() ).orElse( null );
        // Naming the holder is the point, as it is on the lock endpoint itself: "you do not hold it" without
        // saying who does leaves the curator with nobody to ask.
        throw new CurationCommitConflictException( CurationCommitConflictException.Reason.LOCK_REQUIRED,
                holder == null
                        ? "Sign-off requires the curation lock and nobody holds it; take it with POST /datasets/"
                                + ee.getId() + "/curation/lock first."
                        : "Sign-off requires the curation lock, which " + holder + " holds. Ask them, or take it "
                                + "with POST /datasets/" + ee.getId() + "/curation/lock?steal=true." );
    }

    /**
     * The held-back delta: the signer's own {@code DRAFT}, parsed as a {@link CurationDocument}. Same contract
     * as a snapshot restore — the payload is opaque to the draft endpoint, so being the wrong shape is a 400
     * here rather than earlier.
     */
    private CurationDocument readDraftPayloadForSigning( ExpressionExperiment ee, String signer ) {
        AnnotationSet draft = annotationSetsWebService.findDraftFor( ee, signer );
        if ( draft == null ) {
            throw new BadRequestException( "Nothing to sign: " + signer + " has no draft for dataset " + ee.getId()
                    + ", and no request body was supplied." );
        }
        if ( StringUtils.isBlank( draft.getPayloadJson() ) ) {
            throw new BadRequestException( "Nothing to sign: the draft for dataset " + ee.getId() + " is empty." );
        }
        try {
            return SNAPSHOT_MAPPER.readValue( draft.getPayloadJson(), CurationDocument.class );
        } catch ( com.fasterxml.jackson.core.JsonProcessingException e ) {
            throw new BadRequestException( "The draft for dataset " + ee.getId()
                    + " is not a CurationDocument, so it cannot be signed: " + e.getOriginalMessage() );
        }
    }

    @GET
    @Path("/{dataset}/annotation-sets/draft")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Fetch a curator's DRAFT for a dataset (404 if none).",
            description = "Defaults to the caller's own draft. `?onBehalfOf=` reads another "
                    + "curator's, and is honoured only for a caller holding `GROUP_AGENT` or "
                    + "`GROUP_ADMIN`. An agent asking for \"the draft\" without naming a curator "
                    + "would get its own, which is never what it means.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The curator's draft.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = AnnotationSetsWebService.AnnotationSetResponse.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist, or the curator has no draft on it.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public Response getDatasetDraftAnnotationSet(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Whose draft to read. Agents and admins only; anyone else claiming another identity is refused.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf
    ) {
        return annotationSetsWebService.getDraftForDataset( datasetArg, onBehalfOf );
    }

    @PUT
    @Path("/{dataset}/annotation-sets/draft")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN') or hasAuthority('GROUP_AGENT')")
    @Operation(summary = "Upsert a curator's DRAFT for a dataset.",
            description = "One DRAFT per (dataset, curator); returns 201 on create, 200 on update.\n\n"
                    + "🛑 Pass `?onBehalfOf=` when writing for someone else. The curator's name is "
                    + "part of the draft's run id, and that run id sits inside "
                    + "`UNIQUE(investigation, role, runId)` — so a client that writes several "
                    + "curators' drafts without naming them keys them all to its own identity, "
                    + "one row, and each autosave silently overwrites the last. Honoured only for "
                    + "`GROUP_AGENT` / `GROUP_ADMIN`; refused, not ignored, for anyone else.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The draft as stored, having already existed.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = AnnotationSetsWebService.AnnotationSetResponse.class))),
                    @ApiResponse(responseCode = "201", description = "The draft as created by this call.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = AnnotationSetsWebService.AnnotationSetResponse.class)))
            })
    public Response upsertDatasetDraftAnnotationSet(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Which curator this draft belongs to. Agents and admins only.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Nullable AnnotationSetsWebService.UpsertDraftRequest body
    ) {
        return annotationSetsWebService.upsertDraftForDataset( datasetArg, onBehalfOf, body );
    }

    @GET
    @Path("/{dataset}/curationDetails")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the curation details of a dataset",
            description = "The `curationNote` and `lastNoteUpdateEvent` fields are only populated for administrators.\n\n"
                    + "`curationPending` is **administrators only** and is null for everyone else. It is true while "
                    + "someone holds an unexpired curation lock on the dataset — curation is under way, so what you "
                    + "read here is provisional. Cheap edits (tags, labels, publications, basics) land as they are "
                    + "made while a design change waits for sign-off, so a dataset can show new labels against the "
                    + "old design; this is the flag that says so.\n\n"
                    + "It reports only that. It never names the holder, the run or the agent — "
                    + "`/datasets/{dataset}/curation/lock` serves that identity. And it clears itself when the lease "
                    + "lapses rather than waiting on a sign-off, so a curator who only relabels does not leave it "
                    + "stuck on.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's curation details.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<CurationDetailsValueObject> getDatasetCurationDetails(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        // one lock read for the one dataset being described; expiry is applied by current(), so present == pending
        return respond( new CurationDetailsValueObject( ee.getCurationDetails(),
                curationLockService.current( ee ).isPresent() ) );
    }

    /**
     * Request body for {@link #updateDatasetCurationDetails}. Each field is optional; only provided fields are updated.
     */
    public static class CurationDetailsUpdateRequest {
        @Nullable
        private Boolean troubled;
        @Nullable
        private Boolean needsAttention;
        @Nullable
        private String curationNote;
        @Nullable
        private String note;

        @Nullable
        public Boolean getTroubled() {
            return troubled;
        }

        public void setTroubled( @Nullable Boolean troubled ) {
            this.troubled = troubled;
        }

        @Nullable
        public Boolean getNeedsAttention() {
            return needsAttention;
        }

        public void setNeedsAttention( @Nullable Boolean needsAttention ) {
            this.needsAttention = needsAttention;
        }

        @Nullable
        public String getCurationNote() {
            return curationNote;
        }

        public void setCurationNote( @Nullable String curationNote ) {
            this.curationNote = curationNote;
        }

        @Nullable
        public String getNote() {
            return note;
        }

        public void setNote( @Nullable String note ) {
            this.note = note;
        }
    }

    /**
     * @deprecated per Decision 1 of {@code AUDIT_AS_WORKFLOW_RECCE.md} the
     * {@code troubled} / {@code needsAttention} flips are now backed by
     * {@link TicketService}: a {@code troubled=true} flip opens a
     * {@link TicketType#QUALITY_REVIEW} ticket, {@code troubled=false} resolves the
     * matching open ticket(s), and analogously for {@code needsAttention}
     * (mapped to {@link TicketType#GENERIC} on open). Clients should migrate to
     * {@code POST /tickets} + {@code PUT /tickets/{id}} on {@code TicketsWebService}.
     * The endpoint is retained for back-compat while the UI moves over.
     * The {@code curationNote} field is still routed through
     * {@link CurationNoteUpdateEvent} pending the note-to-ticket-comment migration
     * (see {@code CURATION_DETAILS_RETIREMENT.md}).
     */
    @PUT
    @Path("/{dataset}/curationDetails")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Deprecated
    @Operation(summary = "Update the curation details of a dataset (deprecated; use /tickets)",
            description = "DEPRECATED — the troubled/needsAttention flips are now backed by the Ticket layer "
                    + "(see /tickets). Setting troubled=true opens a QUALITY_REVIEW ticket targeting the dataset; "
                    + "troubled=false resolves all open QUALITY_REVIEW tickets. needsAttention=true opens a GENERIC "
                    + "ticket; needsAttention=false resolves all open GENERIC/BATCH_INFO_NEEDED tickets. "
                    + "An optional `note` is supplied as the ticket title (on open) or transition reason (on resolve). "
                    + "`curationNote` is still applied via the legacy CurationNoteUpdateEvent pending the note-to-comment "
                    + "migration. New clients should call /tickets directly.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The curation details after the change.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<CurationDetailsValueObject> updateDatasetCurationDetails(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable CurationDetailsUpdateRequest body
    ) {
        if ( body == null ) {
            throw new BadRequestException( "A request body is required." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        // applied whatever the flag reads now: an open ticket and its flag can disagree
        if ( body.getTroubled() != null ) {
            applyFlagViaTickets( ee, body.getTroubled(), TicketType.QUALITY_REVIEW,
                    Collections.singleton( TicketType.QUALITY_REVIEW ),
                    body.getNote(), "Dataset flagged as troubled" );
            // tickets never move this flag; only this explicit request does
            ticketService.setTroubled( TicketTargetType.EXPRESSION_EXPERIMENT, ee.getId(), body.getTroubled(),
                    body.getNote() );
        }
        if ( body.getNeedsAttention() != null ) {
            applyFlagViaTickets( ee, body.getNeedsAttention(), TicketType.GENERIC,
                    EnumSet.of( TicketType.GENERIC, TicketType.BATCH_INFO_NEEDED ),
                    body.getNote(), "Dataset needs attention" );
        }
        // the ticket layer wrote the flags to its own instance; a stale one would merge them back below
        ee = datasetArgService.getEntity( datasetArg );
        if ( body.getCurationNote() != null ) {
            // Curation notes do not yet map onto ticket comments — keep the legacy event path
            // until the note-to-comment migration lands (see CURATION_DETAILS_RETIREMENT.md).
            //noinspection deprecation
            auditTrailService.addUpdateEvent( ee, CurationNoteUpdateEvent.class, body.getCurationNote() );
        }
        // same representation as the GET, so curationPending is populated here too rather than reading null
        return respond( new CurationDetailsValueObject( ee.getCurationDetails(),
                curationLockService.current( ee ).isPresent() ) );
    }

    /**
     * Request body for {@link #renameDatasetShortName}.
     */
    public static class RenameDatasetRequest {
        @com.fasterxml.jackson.annotation.JsonProperty("shortName")
        @Nullable
        private String shortName;

        @Nullable
        public String getShortName() {
            return shortName;
        }

        public void setShortName( @Nullable String shortName ) {
            this.shortName = shortName;
        }
    }

    /**
     * Response body for {@link #renameDatasetShortName}.
     */
    public static class RenameDatasetResponse {
        @com.fasterxml.jackson.annotation.JsonProperty("experimentId")
        private final Long experimentId;
        @com.fasterxml.jackson.annotation.JsonProperty("shortName")
        private final String shortName;

        public RenameDatasetResponse( Long experimentId, String shortName ) {
            this.experimentId = experimentId;
            this.shortName = shortName;
        }

        public Long getExperimentId() {
            return experimentId;
        }

        public String getShortName() {
            return shortName;
        }
    }

    /**
     * Whitespace + character whitelist. Permitted: letters, digits, dot, underscore, hyphen.
     * Matches the values present in the existing INVESTIGATION.SHORT_NAME column
     * (e.g. {@code GSE12345.1}, {@code E-MTAB-2025}, {@code Lopes_2026}).
     */
    private static final java.util.regex.Pattern SHORT_NAME_ALLOWED =
            java.util.regex.Pattern.compile( "[A-Za-z0-9._-]+" );

    /**
     * Cap matches the DB column (VARCHAR(255) on INVESTIGATION.SHORT_NAME).
     */
    private static final int SHORT_NAME_MAX_LENGTH = 255;

    @PUT
    @Path("/{dataset}/short-name")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Rename the shortName of a dataset",
            description = "Updates the curator-facing shortName identifier on an ExpressionExperiment. "
                    + "Returns 400 on blank/too-long/illegal-character names, 404 on unknown dataset, "
                    + "409 when the requested shortName is already in use (DB unique constraint).",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's short name before and after the rename.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Invalid shortName (blank, too long, or contains forbidden characters).",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "The requested shortName is already in use.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<RenameDatasetResponse> renameDatasetShortName(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable RenameDatasetRequest body
    ) {
        if ( body == null || body.getShortName() == null ) {
            throw new BadRequestException( "A request body with 'shortName' is required." );
        }
        String trimmed = body.getShortName().trim();
        if ( trimmed.isEmpty() ) {
            throw new BadRequestException( "shortName must not be blank." );
        }
        if ( trimmed.length() > SHORT_NAME_MAX_LENGTH ) {
            throw new BadRequestException( "shortName exceeds " + SHORT_NAME_MAX_LENGTH + " characters." );
        }
        if ( !SHORT_NAME_ALLOWED.matcher( trimmed ).matches() ) {
            throw new BadRequestException( "shortName may only contain letters, digits, '.', '_', and '-'." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        String previous = ee.getShortName();
        if ( trimmed.equals( previous ) ) {
            // No-op: idempotent rename to the same value. Skip mutation + audit; return success.
            return respond( new RenameDatasetResponse( ee.getId(), ee.getShortName() ) );
        }
        // Uniqueness is enforced by the UNIQUE KEY on INVESTIGATION.SHORT_NAME; the explicit
        // existsByShortName check turns that into a 409 instead of a 500 on DataIntegrityViolation.
        if ( expressionExperimentService.existsByShortName( trimmed ) ) {
            throw new jakarta.ws.rs.ClientErrorException(
                    "shortName '" + trimmed + "' is already in use.",
                    jakarta.ws.rs.core.Response.Status.CONFLICT );
        }
        ee.setShortName( trimmed );
        expressionExperimentService.update( ee );
        //noinspection deprecation
        auditTrailService.addUpdateEvent( ee, DatasetShortNameChangedEvent.class,
                "Renamed shortName: '" + previous + "' -> '" + trimmed + "'" );
        return respond( new RenameDatasetResponse( ee.getId(), ee.getShortName() ) );
    }

    @PATCH
    @Path("/{dataset}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Update the name and/or description of a dataset",
            description = "Partial update of the curator-editable basics of an ExpressionExperiment: `name` "
                    + "(the human-readable title) and `description`. A field omitted or null is left "
                    + "unchanged; a provided `name` must be non-blank. The `shortName` (identity) has its own "
                    + "admin-only route (`PUT /{dataset}/short-name`). Requires `ACL_SECURABLE_EDIT` on the "
                    + "dataset. Closes the name/description half of the retired gemma-web `updateBasics`.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's name and description after the change.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Neither name nor description supplied, or a blank name.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "403", description = "The caller lacks edit permission on the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<DatasetBasicsResponse> updateDatasetBasics(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable DatasetBasicsUpdateRequest body
    ) {
        if ( body == null || ( body.getName() == null && body.getDescription() == null ) ) {
            throw new BadRequestException( "A request body with a 'name' and/or 'description' is required." );
        }
        String name = body.getName() != null ? body.getName().trim() : null;
        if ( name != null && name.isEmpty() ) {
            throw new BadRequestException( "name must not be blank." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        boolean changed = expressionExperimentService.updateNameAndDescription( ee, name, body.getDescription() );
        if ( changed ) {
            //noinspection deprecation
            auditTrailService.addUpdateEvent( ee, "Updated dataset basics ("
                    + ( name != null ? "name" : "" )
                    + ( name != null && body.getDescription() != null ? " + " : "" )
                    + ( body.getDescription() != null ? "description" : "" ) + ")" );
        }
        return respond( new DatasetBasicsResponse( ee.getId(), ee.getName(), ee.getDescription() ) );
    }

    /**
     * Request body for {@link #updateDatasetBasics}. Both fields optional; a null field is left unchanged.
     */
    public static class DatasetBasicsUpdateRequest {
        @Nullable
        private String name;
        @Nullable
        private String description;

        @Nullable
        public String getName() {
            return name;
        }

        public void setName( @Nullable String name ) {
            this.name = name;
        }

        @Nullable
        public String getDescription() {
            return description;
        }

        public void setDescription( @Nullable String description ) {
            this.description = description;
        }
    }

    /**
     * Response body for {@link #updateDatasetBasics} — the persisted name and description after the update.
     */
    public static class DatasetBasicsResponse {
        @com.fasterxml.jackson.annotation.JsonProperty("experimentId")
        private final Long experimentId;
        private final String name;
        private final String description;

        public DatasetBasicsResponse( Long experimentId, String name, String description ) {
            this.experimentId = experimentId;
            this.name = name;
            this.description = description;
        }

        public Long getExperimentId() {
            return experimentId;
        }

        public String getName() {
            return name;
        }

        public String getDescription() {
            return description;
        }
    }

    // ─────────────────────────── Composite curation commit ───────────────────────────
    // All-or-none commit of a curator's whole draft. All six sections now apply: basics, publications,
    // design, tags, sampleCharacteristics, and curationDetails (curationNote only — troubled /
    // needsAttention stay on the ticket endpoints and 400 here).
    // Envelope source of truth: CAB's curation_commit.py.

    @PUT
    @Path("/{dataset}/curation")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Commit a curation draft to a dataset (all-or-none)",
            description = "Applies a whole curation draft (CurationDocument) in one transaction — either every "
                    + "supported section applies or, on any failure, nothing does. Sections: `basics` "
                    + "(name/description/shortName), `publications`, `design` (factors → factor-values → statements, "
                    + "per-sample assignments, baseline flags, split advice), `tags` (experiment-level), "
                    + "`sampleCharacteristics` (per-sample), and `curationDetails` (curationNote only — troubled / "
                    + "needsAttention 400 here and go through the ticket endpoints). New entities carry a `clientRef` "
                    + "(echoed as `clientRef → newGemmaId` in the report `idMap`); "
                    + "deletions are declared via each section's `deletedIds`.\n\n"
                    + "🛑 In `tags` and `sampleCharacteristics`, an item carrying a `gemmaId` is a KEEP-MARKER, not "
                    + "an update: those sections are add/delete only, so the id is the only field read. Sending any "
                    + "other field on such an item — `category`, `value`, `statements`, `supportingEvidence`, "
                    + "`evidenceCode`, `bioassayShortName` — is a 400 naming every offending field, because "
                    + "accepting it would report success for an edit that never happened. To change one of these, "
                    + "drop the `gemmaId`, send the new content under a `clientRef`, and name the old id in the "
                    + "section's `deletedIds`. The `design` section is different: a `gemmaId` factor / factor-value "
                    + "/ statement IS updated in place from the fields it carries.\n\n"
                    + "🛑 **What an omission means is a contract** (Paul, 2026-09-13): clients compose minimal documents "
                    + "that rely on every rule below, so changing one changes what their unchanged payloads do.\n"
                    + "- **Factors:** a factor the document does not mention is carried forward unchanged. On a "
                    + "`gemmaId` item a null or absent field is no change. `deletedIds` removes; an id that is not a "
                    + "factor of this dataset is a 400.\n"
                    + "- **Factor values:** a value not mentioned is carried forward unchanged. On a `gemmaId` item a "
                    + "null label, baseline flag or measurement is no change; absent sample bindings leave the "
                    + "assignments untouched, a list replaces them, and `[]` clears them. An unknown `deletedIds` "
                    + "entry is a 400.\n"
                    + "- **Statements:** a statement not mentioned is carried forward unchanged. A `gemmaId` statement "
                    + "is full-record replacement: omitting its subject, `evidenceCode`, `supportingEvidence` or second "
                    + "pair while the stored row has one is a 400. Clear them deliberately with `\"\"` (evidenceCode), "
                    + "`[]` (supportingEvidence) or `clearSecondPair: true`. An unknown `deletedIds` entry is a 400.\n"
                    + "- **Evidence on a `gemmaId` factor or factor value:** omitted while stored is a 400; `[]` "
                    + "clears it.\n"
                    + "- **Tags and sample characteristics:** anything not mentioned is untouched; a `gemmaId` item "
                    + "is a keep-marker; `deletedIds` removes, and an id that is not on this dataset is a 400, on the "
                    + "commit and on the preflight.\n\n"
                    + "A design change that would delete "
                    + "differential-expression analyses requires `?force=true` (admin) or returns 409. "
                    + "Optimistic concurrency: `baseline.lastModified` (the dataset `lastUpdated` the draft was "
                    + "built against) is checked; a stale baseline returns 409. Requires `ACL_SECURABLE_EDIT`; a "
                    + "shortName change additionally requires admin. Returns a CurationCommitReport.\n\n"
                    + "A commit that changes anything first keeps what it displaced: the dataset's curation as it "
                    + "stood is stored as a SNAPSHOT AnnotationSet in the same transaction, and its id comes back "
                    + "as `snapshotAnnotationSetId`. Hand that id to "
                    + "`POST /datasets/{id}/annotation-sets/{setId}/restore` to undo the commit, or with "
                    + "`?dryRun=true` to see what the commit changed. The capture covers every section this "
                    + "endpoint writes — basics, publications (with the evidence on record for each), design, "
                    + "tags, sample characteristics and the curation note — the same capture "
                    + "`POST /datasets/{id}/annotation-sets/snapshot` takes.\n\n"
                    + "The report carries `newBaseline`, the dataset's `lastUpdated` after the commit: send it as "
                    + "`baseline.lastModified` on the next commit and a client can edit and commit repeatedly "
                    + "without re-reading the dataset between writes.\n\n"
                    + "Provenance: a `tags` item and a `statements` item each accept `supportingEvidence` (opaque "
                    + "JSON, stored verbatim) and `evidenceCode` (a GOEvidenceCode name — `IC`, `IEA`, `IIA`, "
                    + "`TAS`, …, case-insensitive; an unknown one is a 400 on the commit and on the preflight). "
                    + "Omitting `evidenceCode` preserves the behaviour this route has always had: a tag is "
                    + "recorded as `IC` (curator inference) and a design statement keeps the code it has. The "
                    + "server never picks a code from the caller's identity, so an automated client that should "
                    + "not be claiming a curator's inference has to say so.\n\n"
                    + "🛑 **A free-text experiment tag needs both a declaration and a grounded hook.** A new "
                    + "`tags` item whose `value` carries no URI must set `freeTextIntended: true` (the absence "
                    + "was a decision, not an oversight) AND carry a statement pairing a predicate with a "
                    + "grounded object — e.g. `cell line: WTC-11` + `derives from cell line cell` -> "
                    + "`induced pluripotent stem cell line cell [CLO_0037307]`. Either one missing is a 400 "
                    + "(`UNGROUNDED_NOT_DECLARED`, `FREE_TEXT_NOT_HOOKED`); they ask different questions and "
                    + "neither substitutes for the other. `sampleCharacteristics` and `design` are deliberately "
                    + "NOT gated this way — a GEO characteristic is a string the submitter wrote, and requiring "
                    + "a term there would refuse the corpus.\n\n"
                    + "🛑 **A commit is never only a design write.** On success it also advances the review "
                    + "state of any open CURATION/SCREENING ticket targeting this dataset (each matching target "
                    + "row to DONE, and the ticket to RESOLVED once all its targets are), mints an auto-snapshot "
                    + "of the curation it displaced, and refreshes EE2C. **A no-op payload prevents none of "
                    + "that** — an empty `items` list means \"I mention no factors\", not \"there are none\", so it "
                    + "reconciles to no design change while the rest still fires. There is therefore no free "
                    + "probe of this route: any call against a real dataset is a production write and should be "
                    + "planned as one. Use `POST /datasets/{id}/curation/preflight` to ask what a commit WOULD "
                    + "do; a dry run advances nothing and snapshots nothing.\n\n"
                    + "Every 409 names which conflict it was in `errors[0].reason`, because the client's next "
                    + "move differs per case: `STALE_BASELINE` (re-read, rebuild the diff, commit again — the "
                    + "response deliberately does not hand back a fresher token, since committing over a change "
                    + "you have not seen is what the token prevents), `REQUIRES_FORCE` (get the curator's consent, "
                    + "then retry with `?force=true` as admin), `PUBLICATION_REJECTED` (a paper being attached "
                    + "stands rejected for this dataset), `UNSPECIFIED` (refused as a conflict without a code — "
                    + "e.g. a short name already in use).",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "What the commit changed. It is all-or-none, so a report showing no changes means nothing was applied.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Malformed body, or an unsupported section was supplied.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "403", description = "Missing edit (or admin, for shortName) permission.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "The dataset moved since the draft's baseline.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<CurationCommitReport> commitCuration(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Consent (admin only) to deleting differential-expression analyses that a design-section change would invalidate. Ignored unless the design section triggers such a cascade.") @QueryParam("force") @DefaultValue("false") Boolean force,
            @Parameter(description = "Which curator this commit is FOR, when an agent is carrying it. Agents and "
                    + "admins only; refused, not ignored, for anyone else. It is what attributes the restore "
                    + "point this commit mints to the curator rather than to the courier, and what stops the "
                    + "commit being refused as a foreign lock holder when the curator holds the lock.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Nullable CurationDocument body
    ) {
        return respond( doCommitCuration( datasetArg, body, false, force, false,
                resolveActingIdentityIfNamed( onBehalfOf ), true, false ) );
    }

    @POST
    @Path("/{dataset}/curation/preflight")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Preflight (dry-run) a curation draft",
            description = "Same body and validation as the commit, but writes nothing: returns the "
                    + "CurationCommitReport with `applied=false` and the per-section change counts, so the UI "
                    + "can preview the diff before committing. `newBaseline` comes back as the dataset's current "
                    + "`lastUpdated`, so a preflight is also how a client picks up the token to commit with. "
                    + "A dry run never 409s on the force gate — it predicts that consequence rather than "
                    + "hitting it — so check `changes` and `designReport`, not the status code. "
                    + "`designReport.requiresForce` is the verdict: true means the real PUT is refused "
                    + "`409 REQUIRES_FORCE` unless it is signed off (or forced by an admin), and "
                    + "`designReport.differentialExpressionAnalysesToDelete` and `.subsetsWithStaleAnchor` name "
                    + "what you would be consenting to. `designReport` is null when the body carried no design "
                    + "section — that is not the same as no consequences.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "What a commit would change. Nothing is applied.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Malformed body, or an unsupported section was supplied.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "The dataset moved since the draft's baseline.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<CurationCommitReport> preflightCuration(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Which curator this preflight is for, when an agent is carrying it. Changes "
                    + "nothing about the dry run's answer — accepted so a relay can send the same parameter to "
                    + "every call in the commit chain instead of special-casing this one.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf,
            @Nullable CurationDocument body
    ) {
        // A dry run never writes, so the differential-expression cascade never fires — force is irrelevant here.
        // resolveActingIdentity is still called on a dry run: it REFUSES a caller who may not act for someone
        // else, and a preflight that quietly accepted what the commit will reject is a dry run that does not
        // predict the commit -- which is the one thing it is for.
        return respond( doCommitCuration( datasetArg, body, true, false, false,
                resolveActingIdentityIfNamed( onBehalfOf ), false, false ) );
    }

    /**
     * The resolved curator when the caller named one, and {@code null} when they did not.
     * <p>
     * 🛑 Not simply {@code SecurityUtil.resolveActingIdentity(onBehalfOf)}. That method resolves a null
     * {@code onBehalfOf} to the authenticated principal and THROWS when there is none, so calling it
     * unconditionally turns every unauthenticated commit into a 500 where the route used to answer on its own
     * terms. It also matters that the answer stays null rather than becoming the principal's own name:
     * {@code actingAs} is documented as "the resolved curator on that path and null everywhere else", and the
     * two places that read it ({@code requireNoForeignCurationLock}, {@code snapshotCreatedBy}) each fall back
     * to the current user themselves. Passing a name where the convention says null would work today and
     * quietly diverge the moment either of them stops falling back.
     * <p>
     * A non-blank value is still resolved, and so still REFUSED for a caller who may not act for someone else.
     */
    @Nullable
    private String resolveActingIdentityIfNamed( @Nullable String onBehalfOf ) {
        return StringUtils.isBlank( onBehalfOf ) ? null : SecurityUtil.resolveActingIdentity( onBehalfOf );
    }

    /**
     * The one commit path. {@code force} is the admin's consent flag on an ordinary commit; {@code signed} is
     * sign-off's, and they are separate because they are earned differently — {@code force} by being an admin,
     * {@code signed} by holding the curation lock and calling {@code POST /datasets/{id}/curation/sign}.
     * Collapsing them into one boolean would make sign-off admin-only, which is not what gates it.
     * <p>
     * {@code restoring} is set only by the snapshot restore. It exempts the tags the snapshot re-creates from the
     * two free-text experiment-tag checks (Paul's ruling, 2026-09-13); every other check applies as on a commit.
     */
    private CurationCommitReport doCommitCuration( DatasetArg<?> datasetArg, @Nullable CurationDocument body,
            boolean dryRun, boolean force, boolean signed, @Nullable String actingAs, boolean advanceTickets,
            boolean restoring ) {
        if ( body == null ) {
            throw new BadRequestException( "A CurationDocument request body is required." );
        }

        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );

        // Every write path lands here -- commit, restore and sign -- so the gate goes here rather than on each
        // route. Sign checks the stronger condition (it must HOLD the lock) a few lines up in its own handler;
        // this one only refuses a foreign holder, which is a weaker check that sign already satisfies.
        if ( !dryRun ) {
            requireNoForeignCurationLock( ee, actingAs );
        }

        CurationCommitRequest request = new CurationCommitRequest();
        // Commit + sign close the curation ticket that asked for the work; restore + preflight do not
        // (the commitCuration transaction still gates on !dryRun).
        request.setAdvanceLinkedTickets( advanceTickets );
        // Blank is not a reason; normalize it away so a client sending "" does not append a bare
        // separator to every audit note this commit writes.
        request.setReason( StringUtils.trimToNull( body.getReason() ) );
        request.setReasonCode( StringUtils.trimToNull( body.getReasonCode() ) );
        request.setExpectedLastUpdated( parseBaselineToken( body.getBaseline() != null ? body.getBaseline().getLastModified() : null ) );

        // Accumulate ontology-term grounding failures across every new/changed annotation in the document and
        // reject the whole commit at once (below) — the last checkpoint before a hallucinated term is persisted.
        List<OntologyTermValidationException.Located> termViolations = new ArrayList<>();
        // Accepted near-match / blank-fill label rewrites the validator applied to persisted annotations (tags +
        // sampleCharacteristics), echoed back in the report so the UI can silently update its chip labels.
        List<Canonicalization> canonicalizations = new ArrayList<>();
        // Keep-markers that came decorated with content the keep path does not read. Accumulated across tags +
        // sampleCharacteristics and rejected together (below), the same way term violations are, so a caller
        // learns about every one of them in a single response instead of one per round trip.
        List<String> decoratedKeepMarkers = new ArrayList<>();

        if ( body.getBasics() != null ) {
            CurationBasics b = body.getBasics();
            String name = b.getName() != null ? b.getName().trim() : null;
            if ( name != null && name.isEmpty() ) {
                throw new BadRequestException( "basics.name must not be blank." );
            }
            request.setBasicsPresent( true );
            request.setName( name );
            request.setDescription( b.getDescription() );
            request.setShortName( b.getShortName() );
            request.setShortNameChangeAllowed( SecurityUtil.isUserAdmin() );
        }

        if ( body.getPublications() != null ) {
            CurationPublications pubs = body.getPublications();
            if ( pubs.getOtherRelevant() == null ) {
                throw new BadRequestException( "publications.otherRelevant is required (use an empty list to clear)." );
            }
            request.setPublicationsPresent( true );
            // Resolve identifiers -> references BEFORE the commit transaction (PubMed/CrossRef fetch is slow).
            // Through resolveAssertion, the same mapper PUT /datasets/{id}/publications uses, so the evidence
            // fields PublicationEntry advertises mean here what they mean there instead of being dropped.
            request.setPrimaryPublication( resolveAssertion( pubs.getPrimary(), "publications.primary" ) );
            List<PublicationAssertion> other = new ArrayList<>();
            for ( PublicationEntry id : pubs.getOtherRelevant() ) {
                PublicationAssertion a = resolveAssertion( id, "publications.otherRelevant" );
                if ( a == null ) {
                    throw new BadRequestException( "Each publications.otherRelevant entry needs a non-blank 'pubMedId' or 'doi'." );
                }
                other.add( a );
            }
            request.setOtherRelevantPublications( other );
        }

        // Carried out of the design block so it can reach the reply. Stays null when the commit has no design
        // section — absent means "not asked", where an empty report would mean "asked, no consequences".
        DesignPreflightReport designReport = null;

        if ( body.getDesign() != null ) {
            DesignCommit dc = body.getDesign();
            // Map CAB's declared-delete DesignCommit onto a COMPLETE ExperimentalDesignValueObject (carry-forward
            // untouched entities + delta) so the shipped replace-by-absence apply yields CAB's semantics; the plan
            // carries the clientRef ledgers + deferred new-FV assignments the service needs after apply. Resolving
            // the current design + GSM→biomaterial index here (before the tx) mirrors how publications resolve above.
            ExperimentalDesignValueObject current = datasetArgService.getExperimentalDesign( datasetArg );
            SampleIndex samples = buildSampleIndex( ee );
            DesignCommitPlan plan = new DesignCommitPlan();
            ExperimentalDesignValueObject proposed = mapDesignCommit( dc, current, samples, plan );
            request.setDesignPresent( true );
            request.setProposedDesign( proposed );
            request.setDesignPlan( plan );
            request.setSplitOnFactorId( dc.getShouldSplitOnFactorId() );
            request.setSplitRationale( dc.getShouldSplitRationale() );

            // Ground-check the ontology terms on the asserted factors / factor-value statements (same gate as
            // tags + sampleCharacteristics). Only items present in the commit are checked; pure carry-forward
            // entities aren't. Rejection only here — the near-match canonicalization the tag path applies would
            // need to be threaded into mapStatements' VO build, which is out of scope for this gate.
            collectDesignTermViolations( dc, termViolations );

            // Gate on the same preflight the standalone PUT /design uses: blockers → 400; a change with
            // consequences the curator has to agree to → 409 unless force (admin). A dry run predicts, so it
            // never 409s.
            // The plan goes with the payload: it holds the bindings to factor values this commit creates, which
            // the design VO cannot name yet, and without it the report counts none of them.
            DesignPreflightReport report = datasetArgService.previewDesignChange( datasetArg, proposed, plan );
            designReport = report;
            if ( !report.getBlockers().isEmpty() ) {
                throw new BadRequestException( "The proposed design has validation blockers: " + summarizeDesignBlockers( report ) );
            }
            if ( !dryRun && report.requiresForce() && !signed && !( force && SecurityUtil.isUserAdmin() ) ) {
                throw new CurationCommitConflictException( CurationCommitConflictException.Reason.REQUIRES_FORCE,
                        summarizeDesignConsequences( report ) + "; sign it off (POST /datasets/{id}/curation/sign, "
                                + "holding the curation lock), or retry with ?force=true (admin only) to consent here." );
            }
        }

        if ( body.getTags() != null ) {
            Section<TagCommit> ts = body.getTags();
            request.setTagsPresent( true );
            List<CurationCommitRequest.TagAdd> adds = new ArrayList<>();
            int unchanged = 0;
            int idx = 0;
            for ( TagCommit tc : nullSafe( ts.getItems() ) ) {
                if ( isExisting( tc, "tags item" ) ) {
                    // gemmaId item = keep (absence never deletes; deletions are declared). The id is the only
                    // thing read here, so anything else the item carries is refused rather than dropped on the
                    // floor -- there is no tag-update path, and a caller that decorated a keep-marker otherwise
                    // gets a 200 for an edit that never happened.
                    collectKeepMarkerDecoration( "tags", tc.getGemmaId(), tagDecoration( tc ), decoratedKeepMarkers );
                    unchanged++;
                } else {
                    String location = "tags[" + refOrIndex( tc.getClientRef(), idx ) + "]";
                    Characteristic ch = tagCommitToCharacteristic( tc, location );
                    // An experiment tag must be grounded unless the caller declares the free text deliberate.
                    // 🛑 Sample characteristics are NOT gated this way: a GEO characteristic is a string the
                    // submitter wrote, and requiring a URI there would refuse the corpus.
                    // A restore is exempt from both checks below (Paul's ruling, 2026-09-13); the grounded-term
                    // checks in collectTermViolations still run on it.
                    if ( !restoring && StringUtils.isBlank( ch.getValueUri() ) ) {
                        if ( !Boolean.TRUE.equals( tc.getFreeTextIntended() ) ) {
                            termViolations.add( new OntologyTermValidationException.Located( location + ".value",
                                    new TermViolation( "value", ch.getValue(), null, null,
                                            TermViolation.Reason.UNGROUNDED_NOT_DECLARED ) ) );
                        }
                        // Paul's ruling, 2026-09-06: free text is allowed only where it is hooked to a
                        // grounded object, so the reader gets some context the ontology can reach. The
                        // declaration above and this are different questions -- "did you mean to leave the
                        // URI off" and "is this annotation attached to anything" -- so BOTH are required and
                        // neither substitutes for the other. Enforced here rather than in the proposer
                        // because a client-side rule binds one client; the UI and any script post the same
                        // route.
                        if ( !hasGroundedHook( ch ) ) {
                            termViolations.add( new OntologyTermValidationException.Located( location,
                                    new TermViolation( "value", ch.getValue(), null, null,
                                            TermViolation.Reason.FREE_TEXT_NOT_HOOKED ) ) );
                        }
                    }
                    collectTermViolations( ch, location, tc.getClientRef(), termViolations, canonicalizations );
                    adds.add( new CurationCommitRequest.TagAdd( tc.getClientRef(), ch ) );
                }
                idx++;
            }
            request.setTagsToAdd( adds );
            request.setTagsToDelete( new ArrayList<>( nullSafe( ts.getDeletedIds() ) ) );
            request.setTagsUnchanged( unchanged );
        }

        if ( body.getSampleCharacteristics() != null ) {
            Section<SampleCharacteristicCommit> scs = body.getSampleCharacteristics();
            request.setSampleCharsPresent( true );
            SampleIndex samples = buildSampleIndex( ee );
            List<CurationCommitRequest.SampleCharacteristicAdd> adds = new ArrayList<>();
            int unchanged = 0;
            int idx = 0;
            for ( SampleCharacteristicCommit sc : nullSafe( scs.getItems() ) ) {
                if ( isExisting( sc, "sampleCharacteristics item" ) ) {
                    // Same keep-marker shape as tags, same silent discard, so the same refusal -- including
                    // bioassayShortName, which on a keep-marker reads like "move this characteristic to that
                    // sample" and does nothing of the sort.
                    collectKeepMarkerDecoration( "sampleCharacteristics", sc.getGemmaId(),
                            sampleCharacteristicDecoration( sc ), decoratedKeepMarkers );
                    unchanged++;
                } else {
                    // bioMaterialId wins when both are sent: an id cannot be ambiguous and a name can.
                    Long bmId;
                    if ( sc.getBioMaterialId() != null ) {
                        if ( !samples.ids().contains( sc.getBioMaterialId() ) ) {
                            throw new BadRequestException( "sampleCharacteristics references biomaterial id "
                                    + sc.getBioMaterialId() + ", which is not a sample of this dataset." );
                        }
                        bmId = sc.getBioMaterialId();
                    } else {
                        if ( StringUtils.isBlank( sc.getBioassayShortName() ) ) {
                            throw new BadRequestException( "Each new sampleCharacteristics item needs a"
                                    + " 'bioMaterialId' or a 'bioassayShortName'." );
                        }
                        bmId = samples.resolveName( sc.getBioassayShortName().trim(), "sampleCharacteristics" );
                        if ( bmId == null ) {
                            throw new BadRequestException( "sampleCharacteristics references unknown sample short"
                                    + " name '" + sc.getBioassayShortName() + "' for this dataset. Accepted names"
                                    + " are the GSM accession, the bioassay short name, and the biomaterial name;"
                                    + " send bioMaterialId instead if the sample has none." );
                        }
                    }
                    Characteristic ch = sampleCharacteristicToCharacteristic( sc );
                    collectTermViolations( ch, "sampleCharacteristics[" + refOrIndex( sc.getClientRef(), idx ) + "]", sc.getClientRef(), termViolations, canonicalizations );
                    adds.add( new CurationCommitRequest.SampleCharacteristicAdd( sc.getClientRef(), bmId, ch ) );
                }
                idx++;
            }
            request.setSampleCharsToAdd( adds );
            request.setSampleCharsToDelete( new ArrayList<>( nullSafe( scs.getDeletedIds() ) ) );
            request.setSampleCharsUnchanged( unchanged );
        }

        // Both id-addressed sections have been walked; refuse every decorated keep-marker at once. Placed here
        // rather than inside either loop so a caller fixing a payload sees all of them in one response, and
        // before anything writes -- so the preflight refuses exactly what the commit refuses.
        if ( !decoratedKeepMarkers.isEmpty() ) {
            throw new BadRequestException( "An item carrying a gemmaId is a keep-marker: its id is the only field "
                    + "read, and every other field on it would be silently discarded, so it is refused instead. "
                    + "Remove the fields listed below to keep the item as it is. To CHANGE it, drop the gemmaId, "
                    + "send the new content as a clientRef item, and name the old id in the section's deletedIds "
                    + "-- neither tags nor sampleCharacteristics has an in-place update. Offending items: "
                    + String.join( "; ", decoratedKeepMarkers ) + "." );
        }

        if ( body.getCurationDetails() != null ) {
            CurationDetailsCommit cd = body.getCurationDetails();
            // troubled / needsAttention are ticket-backed on the read side and can't join this transaction cleanly.
            if ( cd.getTroubled() != null || cd.getNeedsAttention() != null ) {
                throw new BadRequestException( "curationDetails.troubled / needsAttention are not settable through the "
                        + "composite commit (they route through the ticket layer — use the /datasets/{id}/tickets endpoints). "
                        + "Only curationNote commits here." );
            }
            request.setCurationDetailsPresent( true );
            request.setCurationDetailsNote( cd.getCurationNote() );
        }

        // ── run provenance: name the agent run applying this, if the caller gave one ──
        // A preflight carries it too so the shape is validated on the dry run, but a dry run mints no row.
        if ( body.getRun() != null ) {
            CurationRunRef run = body.getRun();
            if ( StringUtils.isNotBlank( run.getRunId() ) ) {
                request.setRunId( run.getRunId().trim() );
            } else if ( run.getAgentName() != null || run.getModel() != null || run.getRunSha() != null
                    || run.getAgentVersion() != null || run.getRanAt() != null ) {
                // Provenance with no run to hang it off cannot be stored and must not be dropped silently — the
                // caller believes it recorded something. Say so rather than accepting a write that loses it.
                throw new BadRequestException( "run.runId is required when any other run field is supplied: "
                        + "the run reference is what a COMMIT annotation set is keyed on." );
            }
            request.setRunProvenance( new AnnotationSetService.RunProvenance(
                    run.getAgentVersion(), run.getModel(), run.getRunSha(), run.getAgentName(),
                    parseRanAt( run.getRanAt() ) ) );
            if ( run.getProposalSetId() != null ) {
                request.setRunParentProposal( requireProposalFor( run.getProposalSetId(), ee ) );
            }
        }

        // Every new/changed annotation has now been ground-checked; reject the whole commit if any term failed
        // (applies equally to preflight, so a client catches these on the dry run).
        if ( !termViolations.isEmpty() ) {
            throw new OntologyTermValidationException( termViolations );
        }

        // ── the restore point: capture what this commit is about to displace ──
        // Read here — after every validation above, before anything writes — and handed to the service so the
        // SNAPSHOT row is minted inside the commit's own transaction and dies with it on a rollback. A dry run
        // displaces nothing, so it captures nothing.
        // Covers what a deliberate `POST .../annotation-sets/snapshot` covers, which is every section this
        // endpoint can write — publications included, each with the claim on record for it.
        if ( !dryRun ) {
            request.setSnapshotPayloadJson( writeSnapshotPayload( buildCurationSnapshot( ee ) ) );
            // Attributed to whoever the commit is FOR, not to whoever carried it. On a relayed sign
            // (`?onBehalfOf=`) the authenticated principal is the agent, and recording that would name the
            // courier on the curator's restore point. `actingAs` is already the resolved curator on that path
            // and null everywhere else, where the principal is the actor.
            if ( actingAs != null ) {
                request.setSnapshotCreatedBy( actingAs );
            } else {
                User committer = userManager.getCurrentUser();
                request.setSnapshotCreatedBy( committer != null ? committer.getUserName() : null );
            }
        }

        CurationCommitResult result;
        // Bind the curator for the duration of the commit so every audit row it writes names them beside the
        // credential. Those rows are minted by @Audited aspects deep inside the transaction, which never see
        // this method's arguments; the scope is read at exactly one place,
        // AuditTrailServiceImpl.createAuditEvent. Closing it is what keeps the name off the next request to
        // land on this pooled thread.
        try ( ubic.gemma.core.security.util.ActingIdentity.Scope actingScope =
                      ubic.gemma.core.security.util.ActingIdentity.scope( actingAs ) ) {
        try {
            result = expressionExperimentService.commitCuration( ee, request, dryRun );
        } catch ( org.springframework.dao.OptimisticLockingFailureException e ) {
            // Deliberately without the current token: the draft was built against a state that no longer holds,
            // so a retry carrying a fresher one would commit over the change the client has not seen — the very
            // overwrite the token exists to prevent. Re-read, re-diff, commit again.
            throw new CurationCommitConflictException( CurationCommitConflictException.Reason.STALE_BASELINE, e.getMessage() );
        } catch ( org.springframework.security.access.AccessDeniedException e ) {
            throw new jakarta.ws.rs.ForbiddenException( e.getMessage() );
        } catch ( PublicationAssociationConflictException e ) {
            // A paper this commit attaches stands rejected for the dataset. Its own code, because the client's
            // move is to drop the paper or overrule the rejection, not to re-read anything.
            throw new CurationCommitConflictException( CurationCommitConflictException.Reason.PUBLICATION_REJECTED, e.getMessage() );
        } catch ( ubic.gemma.persistence.service.expression.experiment.UnknownDeletedIdsException e ) {
            // A malformed body, as the same mistake is in the design section: 400, and nothing was written.
            throw new BadRequestException( e.getMessage() );
        } catch ( IllegalArgumentException e ) {
            // e.g. shortName already in use
            throw new CurationCommitConflictException( CurationCommitConflictException.Reason.UNSPECIFIED, e.getMessage() );
        }
        }
        CurationCommitReport reply = CurationCommitReport.from( result, request, !dryRun, canonicalizations );
        // On an APPLIED commit this describes what was just done rather than what would be; on a preflight it is
        // the only place the force gate's verdict is visible, because a dry run does not 409.
        reply.setDesignReport( designReport );
        return reply;
    }

    /**
     * Parse a run's {@code ranAt} stamp. Same lenient contract as the baseline token — epoch millis or ISO-8601,
     * with an unparseable value yielding null rather than failing the commit. Provenance is recorded, not
     * enforced: refusing a whole curation because a timestamp was formatted oddly would trade a real write for a
     * cosmetic field.
     */
    @Nullable
    private static java.util.Date parseRanAt( @Nullable String token ) {
        return parseBaselineToken( token );
    }

    /**
     * Parse the baseline concurrency token (the dataset {@code lastUpdated} the draft was built against).
     * Accepts epoch milliseconds or an ISO-8601 instant; blank/unparseable yields {@code null} (the check is
     * then skipped rather than failing the commit — lenient while clients settle on the format).
     */
    @Nullable
    private static java.util.Date parseBaselineToken( @Nullable String token ) {
        if ( StringUtils.isBlank( token ) ) {
            return null;
        }
        String t = token.trim();
        try {
            return new java.util.Date( Long.parseLong( t ) );
        } catch ( NumberFormatException ignored ) {
            // fall through to ISO parsing
        }
        try {
            return java.util.Date.from( java.time.Instant.parse( t ) );
        } catch ( java.time.format.DateTimeParseException ignored ) {
            return null;
        }
    }

    /**
     * The whole desired curation state for one dataset (CAB's {@code CurationDocument}). Any section left
     * null is untouched. All six sections apply: {@code basics}, {@code publications}, {@code design},
     * {@code tags}, {@code sampleCharacteristics}, and {@code curationDetails} (note only — troubled /
     * needsAttention are 400 here and go through the ticket endpoints).
     */
    public static class CurationDocument {
        @Nullable
        private CurationBaseline baseline;
        @Nullable
        private CurationBasics basics;
        @Nullable
        private CurationPublications publications;
        @Nullable
        private DesignCommit design;
        @Nullable
        private Section<TagCommit> tags;
        @Nullable
        private Section<SampleCharacteristicCommit> sampleCharacteristics;
        @Nullable
        private CurationDetailsCommit curationDetails;
        @Nullable
        private CurationRunRef run;
        /**
         * Why this commit was made. Appended to the audit-event note of every annotation the commit
         * adds or removes, AFTER the server's own mechanical description ("Removed tag strain = CBA/J")
         * rather than replacing it.
         * <p>
         * 🛑 It exists for DELETIONS. An addition justifies itself — {@code supportingEvidence} on the
         * annotation records where the claim came from — but a deletion ends with no annotation to hang
         * evidence off, so the record said what went and never why. This is the only class of curation
         * change that could not say.
         * <p>
         * Per commit, not per change: one sentence covers the deletions in one commit, and a caller
         * that commits one dataset at a time gets one note per dataset instead of one per tag. Not
         * {@code curationDetails.curationNote}, which is dataset-scoped and overwrites.
         */
        @Schema(description = "Why this commit was made. APPENDED to the audit-event note of every "
                + "annotation the commit adds or removes, after the server's own mechanical "
                + "description (\"Removed tag strain = CBA/J\") rather than replacing it. It exists "
                + "for DELETIONS: an addition justifies itself through `supportingEvidence` on the "
                + "annotation, but a deletion ends with no annotation to hang evidence off. Per "
                + "commit, not per change. Not `curationDetails.curationNote`, which is "
                + "dataset-scoped and overwrites.")
        @Nullable
        private String reason;
        /**
         * An optional short key for {@code reason}, recorded verbatim and never interpreted, so that
         * reasons written by different callers can be grouped by a later query rather than grepped.
         * <p>
         * 🛑 There is deliberately no vocabulary for this field. Gemma does not define the keys, does
         * not validate them, and keeps no list. Send whatever short key your side uses; sending none is
         * fine, and free text alone is a complete answer.
         * <p>
         * 🛑 It is NOT the audit-finding dismissal vocabulary. Dismissing a proposed finding and
         * deleting a tag a curator previously asserted are different acts, and those keys are written
         * about findings. What the right categories are for a tag deletion is an open question — which
         * is why this field does not answer it.
         */
        @Schema(description = "An optional short key for `reason`, recorded VERBATIM and never "
                + "interpreted, so reasons written by different callers can be grouped by a later "
                + "query rather than grepped. Both fields reach the same place: the note carries "
                + "`reasonCode: reason` when both are sent, and whichever one was sent when only "
                + "one is, with the key leading because that is the part a query groups on.\n\n"
                + "🛑 FREE TEXT, and deliberately so — there is no vocabulary for this field. Gemma "
                + "does not define the keys, does not validate them, and keeps no list. Send "
                + "whatever short key your side uses; sending none is fine, and free text alone is "
                + "a complete answer. What a good vocabulary for tag deletion looks like is not yet "
                + "known, and a fixed one chosen now would be a fixed one to live with.\n\n"
                + "🛑 It is NOT the audit-finding dismissal vocabulary. Dismissing a proposed "
                + "finding and deleting a tag a curator previously asserted are different acts with "
                + "different reasons; per-finding dismissals belong on "
                + "`POST /annotation-sets/{id}/dispositions`.")
        @Nullable
        private String reasonCode;

        @Nullable
        public CurationBaseline getBaseline() { return baseline; }
        public void setBaseline( @Nullable CurationBaseline baseline ) { this.baseline = baseline; }
        @Nullable
        public CurationBasics getBasics() { return basics; }
        public void setBasics( @Nullable CurationBasics basics ) { this.basics = basics; }
        @Nullable
        public CurationPublications getPublications() { return publications; }
        public void setPublications( @Nullable CurationPublications publications ) { this.publications = publications; }
        @Nullable
        public DesignCommit getDesign() { return design; }
        public void setDesign( @Nullable DesignCommit design ) { this.design = design; }
        @Nullable
        public Section<TagCommit> getTags() { return tags; }
        public void setTags( @Nullable Section<TagCommit> tags ) { this.tags = tags; }
        @Nullable
        public Section<SampleCharacteristicCommit> getSampleCharacteristics() { return sampleCharacteristics; }
        public void setSampleCharacteristics( @Nullable Section<SampleCharacteristicCommit> n ) { this.sampleCharacteristics = n; }
        @Nullable
        public CurationDetailsCommit getCurationDetails() { return curationDetails; }
        public void setCurationDetails( @Nullable CurationDetailsCommit n ) { this.curationDetails = n; }
        @Nullable
        public CurationRunRef getRun() { return run; }
        public void setRun( @Nullable CurationRunRef run ) { this.run = run; }
        @Nullable
        public String getReason() { return reason; }
        public void setReason( @Nullable String reason ) { this.reason = reason; }
        @Nullable
        public String getReasonCode() { return reasonCode; }
        public void setReasonCode( @Nullable String reasonCode ) { this.reasonCode = reasonCode; }
    }

    /**
     * Which agent run is applying this commit. Optional, and absent for an ordinary curator commit.
     * <p>
     * Keyed on Gemma's own AnnotationSet id, carrying the producing side's run reference as attributes — CAB's
     * ruling, and the right one: their {@code runId} is a human-authored label in a foreign namespace, it is 1:N
     * against a commit (one run writes many experiments), and it is not stable under resume.
     * <p>
     * Supplying {@code runId} mints a {@code COMMIT} AnnotationSet in the commit's own transaction; omitting it
     * mints nothing. The other four fields are recorded verbatim and never interpreted. {@code runSha} is not
     * redundant with {@code model}: behaviour differs between shas at one model, so the model alone does not
     * identify the build that wrote an annotation.
     */
    public static class CurationRunRef {
        @Nullable
        private String runId;
        @Nullable
        private String agentName;
        @Nullable
        private String agentVersion;
        @Nullable
        private String model;
        @Nullable
        private String runSha;
        @Nullable
        private String ranAt;
        /**
         * Id of the PROPOSAL annotation set this commit is applying, if it is applying one. Becomes the COMMIT
         * row's parent, so the trail reads proposal -> decision -> effect. Must belong to this dataset and be a
         * PROPOSAL.
         */
        @Nullable
        private Long proposalSetId;

        @Nullable
        public String getRunId() { return runId; }
        public void setRunId( @Nullable String runId ) { this.runId = runId; }
        @Nullable
        public String getAgentName() { return agentName; }
        public void setAgentName( @Nullable String agentName ) { this.agentName = agentName; }
        @Nullable
        public String getAgentVersion() { return agentVersion; }
        public void setAgentVersion( @Nullable String agentVersion ) { this.agentVersion = agentVersion; }
        @Nullable
        public String getModel() { return model; }
        public void setModel( @Nullable String model ) { this.model = model; }
        @Nullable
        public String getRunSha() { return runSha; }
        public void setRunSha( @Nullable String runSha ) { this.runSha = runSha; }
        @Nullable
        public String getRanAt() { return ranAt; }
        public void setRanAt( @Nullable String ranAt ) { this.ranAt = ranAt; }
        @Nullable
        public Long getProposalSetId() { return proposalSetId; }
        public void setProposalSetId( @Nullable Long proposalSetId ) { this.proposalSetId = proposalSetId; }
    }

    public static class CurationBaseline {
        @Nullable
        private String lastModified;
        @Nullable
        public String getLastModified() { return lastModified; }
        public void setLastModified( @Nullable String lastModified ) { this.lastModified = lastModified; }
    }

    public static class CurationBasics {
        @Nullable
        private String name;
        @Nullable
        private String description;
        @Nullable
        private String shortName;
        @Nullable
        public String getName() { return name; }
        public void setName( @Nullable String name ) { this.name = name; }
        @Nullable
        public String getDescription() { return description; }
        public void setDescription( @Nullable String description ) { this.description = description; }
        @Nullable
        public String getShortName() { return shortName; }
        public void setShortName( @Nullable String shortName ) { this.shortName = shortName; }
    }

    /** Publications section — same identifier shape and set-replace semantics as {@code PUT /publications}. */
    public static class CurationPublications {
        @Nullable
        private PublicationEntry primary;
        @Nullable
        private List<PublicationEntry> otherRelevant;
        @Nullable
        public PublicationEntry getPrimary() { return primary; }
        public void setPrimary( @Nullable PublicationEntry primary ) { this.primary = primary; }
        @Nullable
        public List<PublicationEntry> getOtherRelevant() { return otherRelevant; }
        public void setOtherRelevant( @Nullable List<PublicationEntry> otherRelevant ) { this.otherRelevant = otherRelevant; }
    }

    // ── Design section DTOs (mirror CAB's curation_commit.py: DesignCommit / FactorCommit / … ) ──
    // Every committable entity carries an EntityRef: exactly one of gemmaId (existing, matched by id) or clientRef
    // (new, created server-side and echoed clientRef → newGemmaId in the report idMap). Every collection is a
    // {items, deletedIds} Section: absence never deletes — only ids in deletedIds are removed. The mapper
    // (mapDesignCommit) validates the gemmaId-XOR-clientRef rule and translates this onto an ExperimentalDesignVO.

    /** Identity half of every committable design entity: exactly one of {@code gemmaId} or {@code clientRef}. */
    @Data
    public static class EntityRef {
        @Nullable
        private Long gemmaId;
        @Nullable
        private String clientRef;
    }

    /** An ontology term reference — a human label plus an optional ontology URI. (Named to avoid clashing with the core {@code OntologyTerm}.) */
    @Data
    public static class OntologyTermRef {
        @Nullable
        private String label;
        @Nullable
        private String uri;
    }

    /**
     * A per-factor-value numeric measurement (continuous factors).
     * <p>
     * 🛑 Named {@code MeasurementRef}, not {@code Measurement}, for the same reason
     * {@link OntologyTermRef} is not {@code OntologyTerm}: the core
     * {@link ubic.gemma.model.common.measurement.Measurement} entity is also published, and two classes
     * sharing one schema name in the OpenAPI document means one of them wins. The one that won was the
     * entity, whose {@code unit} is a {@code Unit} object — so the spec told every client to send
     * {@code "unit": {"unitNameCV": "day"}} while this route binds a {@code String} and answered
     * {@code 400 Cannot deserialize value of type java.lang.String from Object value} to the documented
     * shape (cab, 2026-09-04, against build 59678f84). The wire shape is unchanged by the rename; only the
     * name the schema is published under.
     */
    @Data
    public static class MeasurementRef {
        /** {@code null} = no change; {@code ""} = set the value to missing. */
        @Nullable
        @Schema(description = "The measured value. Omitted or null means no change; an empty string sets the value "
                + "to missing.")
        private String value;
        @Nullable
        private String unit;
        @Nullable
        private String type;
        @Nullable
        private String representation;
    }

    /** A committable collection: authoritative {@code items} plus explicit {@code deletedIds} (the only way to remove). */
    @Data
    public static class Section<T> {
        private List<T> items = new ArrayList<>();
        private List<Long> deletedIds = new ArrayList<>();
    }

    /** The experimental-design section (CAB {@code DesignCommit}). */
    @Data
    public static class DesignCommit {
        private Section<FactorCommit> factors = new Section<>();
        /** Curator split advice (factor id, or {@code -1} for "do not split"); recorded in the curation note. */
        @Nullable
        private Long shouldSplitOnFactorId;
        @Nullable
        private String shouldSplitRationale;
    }

    /** One experimental factor. */
    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class FactorCommit extends EntityRef {
        @Nullable
        private String name;
        @Nullable
        private OntologyTermRef category;
        @Nullable
        private String description;
        /** {@code "categorical"} | {@code "continuous"}. */
        @Nullable
        private String type;
        /**
         * Curator/agent hint about whether this factor warrants picking a baseline factor value —
         * the write side of {@code ExperimentalFactorValueObject.baselineRelevance}, which was
         * readable and unsettable until now (cab, 2026-09-04: the curation UI offers "Tick to
         * override: no baseline" with a reason box and had nowhere to put the answer).
         * <p>
         * The values in use are {@code "required"}, {@code "not_applicable"} and {@code "uncertain"},
         * and they are documented rather than enforced: an unknown value round-trips instead of 400ing.
         * It is a hint whose vocabulary has already moved once, and a closed list here would make the
         * next word a schema change, a deploy and a compatibility question.
         * <p>
         * {@code null} / omitted = leave whatever is recorded untouched. An EMPTY string clears it —
         * the one thing evidence deliberately cannot do, because this is a toggle a curator unticks
         * and not an append-only justification.
         */
        @Nullable
        @Schema(description = "Curator/agent baseline-relevance hint. \"required\" | \"not_applicable\" | "
                + "\"uncertain\" are the values in use, not the values permitted — an unknown value is stored "
                + "and served back rather than rejected. Null or omitted leaves the recorded hint untouched; "
                + "an empty string clears it.")
        private String baselineRelevance;
        /**
         * Free-text rationale paired with {@link #baselineRelevance} — what the curator typed in the
         * reason box. Same conventions: null leaves it untouched, empty clears it, no vocabulary.
         */
        @Nullable
        @Schema(description = "Free-text rationale for baselineRelevance. Null or omitted leaves it untouched; "
                + "an empty string clears it.")
        private String baselineRelevanceReason;
        /**
         * Curator/agent hint about whether a differential expression analysis should SUBSET by this
         * factor — the write side of {@code ExperimentalFactorValueObject.subsetRelevance}.
         * <p>
         * 🛑 Advice, not a record of what happened. What an analysis actually subsetted by is its own
         * {@code subsetFactorValue} and is not settable here; the two are allowed to disagree, and a
         * recommendation not yet acted on is the normal state of a factor between curation and the
         * next analysis run.
         * <p>
         * The values in use are {@code "recommended"}, {@code "not_applicable"} and {@code "uncertain"},
         * documented rather than enforced on the same reasoning as {@link #baselineRelevance} — and more
         * so here, since the curation agents are the intended writer and {@code "covariate"} (do not
         * subset, model it) is a plausible fourth value that should not need a Gemma release.
         * <p>
         * {@code null} / omitted = leave whatever is recorded untouched. An EMPTY string clears it.
         */
        @Nullable
        @Schema(description = "Curator/agent hint about whether a differential expression analysis should "
                + "subset by this factor. \"recommended\" | \"not_applicable\" | \"uncertain\" are the values "
                + "in use, not the values permitted — an unknown value is stored and served back rather than "
                + "rejected. Advice only: what an analysis actually subsetted by is its own subsetFactorValue "
                + "and is not settable here. Null or omitted leaves the recorded hint untouched; an empty "
                + "string clears it.")
        private String subsetRelevance;
        /**
         * Free-text rationale paired with {@link #subsetRelevance}. Same conventions: null leaves it
         * untouched, empty clears it, no vocabulary.
         */
        @Nullable
        @Schema(description = "Free-text rationale for subsetRelevance. Null or omitted leaves it untouched; "
                + "an empty string clears it.")
        private String subsetRelevanceReason;
        /**
         * Verbatim provenance for this FACTOR — a JSON array of {@code {quote, source, location, …}} items.
         * Stored and served opaquely; the agents repo owns the schema.
         * <p>
         * Backs the factor as a curated claim: that this axis exists, is named this, and is categorised this way.
         * Its values and their statements carry their own evidence at their own levels, and none of the three
         * stands in for another.
         * <p>
         * The design section is full-record replacement (Paul, 2026-09-06): a {@code gemmaId} item that omits this
         * while the factor HAS evidence is refused with a 400 ({@code requireEvidenceEchoed}), so a client that does
         * not carry provenance cannot silently wipe it; send the stored evidence back to keep it, or {@code []} to
         * clear it deliberately.
         */
        @Nullable
        @Schema(description = "Verbatim provenance backing this factor — a JSON array of {quote, source, location} "
                + "items, stored opaquely. Full-record replacement: on a gemmaId item, omitting it while the factor "
                + "has evidence is a 400; send the stored evidence back to keep it, or [] to clear it.")
        private com.fasterxml.jackson.databind.JsonNode supportingEvidence;
        private Section<FactorValueCommit> factorValues = new Section<>();
    }

    /** One factor value, with the samples it applies to (by GSM short name) and its statements. */
    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class FactorValueCommit extends EntityRef {
        /**
         * The value's human-readable label.
         * <p>
         * 🛑 On a CONTINUOUS factor this must equal {@link #getMeasurement() measurement.value}, or the commit
         * is a 409 ("the value of the factor must match the measurement value"). The obvious client move is to
         * keep the submitter's own string — {@code "20 days"} against a measurement of {@code "20"} — and that
         * is the case this rejects (cab, 2026-09-04). Send the bare number as the label, or omit the label and
         * let the measurement speak.
         */
        @Nullable
        @Schema(description = "The value's label. On a CONTINUOUS factor it must equal measurement.value or the "
                + "commit is a 409 — sending the submitter's raw string (\"20 days\") against a measurement of "
                + "\"20\" is the usual way to hit that.")
        private String freeTextLabel;
        /** {@code null} = leave the baseline flag unchanged. */
        @com.fasterxml.jackson.annotation.JsonProperty("isBaseline")
        @Nullable
        private Boolean baseline;
        @Nullable
        private MeasurementRef measurement;
        /**
         * {@code null} (or omitted) = leave sample assignments untouched; a list ({@code []} = clear) =
         * set-replace.
         * <p>
         * 🛑 A sample can hold only ONE value of a CONTINUOUS factor. Assigning it a second is a 409 naming
         * both values and their measurements — which is usually the source contradicting itself (two conflicting
         * age characteristics on one sample) rather than a client error, and the message carries enough to act
         * on. Categorical factors are unaffected.
         */
        /**
         * @deprecated use {@link #biomaterialIds}. <b>Scheduled for removal</b> — Paul, 2026-09-05: "as a
         * choice of way to parameterize, we should not allow it, by removing that as an option for the
         * endpoints. Deprecation is the right step now." Kept working meanwhile so no existing caller breaks.
         * <p>
         * A name is not an addressing form. It is not guaranteed to EXIST — a single-cell sub-bioassay has no
         * accession of its own — and not guaranteed to be UNIQUE: on GEO-sourced single-cell data every
         * sub-bioassay descends from one GSM, so that accession names fifteen samples rather than one. Such a
         * name is now a 400 rather than an arbitrary pick.
         * <p>
         * An id, by contrast, always exists here: these endpoints never add or remove a dataset's samples, so
         * every sample a commit can refer to was already persisted and already has one. That is what makes
         * removal safe rather than merely desirable — there is no new-entity case for samples, and
         * {@code clientRef} covers the entities a commit genuinely does create.
         */
        @Deprecated
        @Nullable
        @Schema(deprecated = true,
                description = "DEPRECATED, scheduled for removal — use biomaterialIds. Samples this value "
                + "applies to, by name: a GSM "
                + "accession, a bioassay short name, or the biomaterial name GET /datasets/{id}/design reports. "
                + "A name may not exist (single-cell sub-bioassays have none) and may not be unique (a duplicate "
                + "is a 400). Omit or send null to leave assignments untouched; a list (including []) replaces "
                + "them. A sample can hold only one value of a CONTINUOUS factor — a second is a 409 naming both.")
        private List<String> biomaterialShortNames;

        /**
         * Samples this value applies to, by {@code BioMaterial} id — the identifier
         * {@code GET /datasets/{id}/design} already reports as
         * {@code bioMaterialAssignments[].bioMaterialId}. Authoritative when present:
         * {@link #biomaterialShortNames} is ignored on the same item.
         * <p>
         * 🛑 <b>The id is the only identifier every sample has.</b> Names do not survive two cases that are
         * not edge cases:
         * <ul>
         * <li>a dataset that did not come from GEO has no accession to send, and</li>
         * <li>a single-cell sub-bioassay has none <em>by construction</em> — many descend from one GSM, so no
         * accession can name one of them. Measured on GSE124952 subset 68405 (uib, 2026-09-05): 15
         * sub-bioassays, 15 distinct biomaterial ids, <b>0</b> accessions.</li>
         * </ul>
         * Paul, ruling on it: "Gemma must do it by its own ID for the sample. Not everything comes from GEO,
         * not everything has an accession, period. The id is the primary key."
         * <p>
         * Same {@code null} = leave untouched, {@code []} = clear convention as the names field.
         */
        @Nullable
        @Schema(description = "Samples this value applies to, by BioMaterial id — the bioMaterialId that "
                + "GET /datasets/{id}/design reports. Authoritative over biomaterialShortNames when both are "
                + "sent. Prefer this: a non-GEO dataset has no accession, and a single-cell sub-bioassay has "
                + "none by construction. Omit or send null to leave assignments untouched; a list (including "
                + "[]) replaces them.")
        private List<Long> biomaterialIds;
        /**
         * Verbatim provenance for this factor VALUE — a JSON array of {@code {quote, source, location, …}} items.
         * Stored and served opaquely; the agents repo owns the schema.
         * <p>
         * 🛑 Not a fallback for {@link StatementCommit#getSupportingEvidence()} and not superseded by it. A
         * statement's evidence backs its triple; this backs the value — its label, its baseline flag, its
         * measurement, the samples it covers — and a value carrying no statements at all (a continuous value, a
         * plain free-text one) still has a curator behind those choices. Both may be sent on one commit and both
         * are kept.
         * <p>
         * Full-record replacement, as for the factor: a {@code gemmaId} item that omits this while the value HAS
         * evidence is refused with a 400; send the stored evidence back to keep it, or {@code []} to clear it.
         */
        @Nullable
        @Schema(description = "Verbatim provenance backing this factor value — a JSON array of {quote, source, "
                + "location} items, stored opaquely. Distinct from the evidence on its statements, which backs the "
                + "triple rather than the value. Full-record replacement: on a gemmaId item, omitting it while the "
                + "value has evidence is a 400; send the stored evidence back to keep it, or [] to clear it.")
        private com.fasterxml.jackson.databind.JsonNode supportingEvidence;
        private Section<StatementCommit> statements = new Section<>();
    }

    /** One statement (subject / predicate / object triple with an optional category). */
    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class StatementCommit extends EntityRef {
        @Nullable
        private OntologyTermRef category;
        @Nullable
        private OntologyTermRef subject;
        @Nullable
        @Schema(description = "Predicate of the statement's first pair. Send predicate and object together, or neither; half a pair is a 400.")
        private OntologyTermRef predicate;
        @Nullable
        @Schema(description = "Object, paired with predicate. See predicate.")
        private OntologyTermRef object;
        /**
         * The second predicate-object pair, for a statement that makes two claims about one subject.
         *
         * <h4>Why these are on the REQUEST type and hidden on the response</h4>
         *
         * <p>{@code StatementValueObject}'s {@code second*} slots carry {@code @WithheldFromApi} because a
         * compound statement is SERIALIZED flattened — two {@code statements[]} entries sharing one id, the
         * second putting its clause under the generic keys (#814, {@code dff752727c}). That contract governs
         * reads. This is the request type, so it is free to say the thing plainly, and a writer no longer has
         * to reproduce the flattening to be understood.</p>
         *
         * <p>🛑 A {@link ubic.gemma.model.expression.experiment.Statement} row holds exactly TWO pairs, so
         * there is no third. Both halves or neither: a predicate with no object is not a pair and is refused
         * rather than half-stored.</p>
         *
         * <p>The flattened form still works for a statement that already has an id —
         * {@code ExpressionExperimentServiceImpl.unflattenStatements} re-joins it — but it could never express
         * a pair on a NEW statement, because the re-join keys on a non-null id and id-less rows pass through
         * as two separate single-clause statements. 9,031 production rows carry a pair that no client could
         * create until these fields existed (cab, 2026-09-08). Sending both forms for one statement is a 400,
         * not a merge.</p>
         */
        @Nullable
        @Schema(description = "Second predicate of a statement making two claims about one subject, e.g. "
                + "subject 'dexamethasone' with predicate 'has dose' / object '10 nM' and secondPredicate "
                + "'for' / secondObject '12 hours'. Send both secondPredicate and secondObject or neither. A "
                + "statement holds at most two pairs.")
        private OntologyTermRef secondPredicate;
        @Nullable
        @Schema(description = "Second object, paired with secondPredicate. See secondPredicate.")
        private OntologyTermRef secondObject;
        /**
         * Drop the statement's second predicate/object pair, on a {@code gemmaId} item.
         * <p>
         * The explicit spelling of a clear, and the only one available: both second-pair fields are objects, so
         * Jackson cannot tell an omitted key from an explicit null, and omission now means "you did not tell me"
         * rather than "remove it" — see {@link DatasetsWebService#requireSecondPairEchoed}. Sending this together
         * with a pair, in either spelling, is a 400 rather than a precedence rule.
         */
        @Nullable
        @Schema(description = "Set true on a gemmaId item to drop the statement's second predicate/object pair. "
                + "Omitting the pair is refused when the stored statement has one, so this is how a deliberate "
                + "removal is expressed. Sending it alongside a secondPredicate/secondObject is a 400.")
        private Boolean clearSecondPair;
        /**
         * Verbatim provenance for this statement — a JSON array of {@code {quote, source, location, …}} items.
         * Stored and served opaquely; the agents repo owns the schema.
         * <p>
         * The statement is the level that matters most for composed patterns, where the operative claim lives in
         * the triple rather than in the parent factor value: two factor values whose labels are byte-identical
         * and differ only by a zygosity statement cannot be told apart by evidence hung on the value.
         * <p>
         * Full-record replacement, as for the factor: a {@code gemmaId} item that omits this while the statement HAS
         * evidence is refused with a 400; send the stored evidence back to keep it, or {@code []} to clear it.
         */
        @Nullable
        @Schema(description = "Verbatim provenance backing this statement — a JSON array of {quote, source, "
                + "location} items, stored opaquely. Full-record replacement: on a gemmaId item, omitting it while "
                + "the statement has evidence is a 400; send the stored evidence back to keep it, or [] to clear it.")
        private com.fasterxml.jackson.databind.JsonNode supportingEvidence;
        /**
         * How this statement was arrived at, as a {@link GOEvidenceCode} name. Accepted case-insensitively; an
         * unrecognised code is a 400 on the commit and on the preflight, never a silent drop.
         * <p>
         * Omitting it preserves the behaviour this route has always had, which differs by where the statement
         * lands: a statement under {@code design.factors[].factorValues[].statements} keeps whatever code it
         * carries (none, for a new one), while a statement-shaped {@code tags} item takes the {@code IC} the
         * add path fills in. Nothing changes for a caller that does not send the field.
         */
        @Schema(description = "How this statement was arrived at, in the vocabulary annotations use: IC (curator inference), "
                + "IEA (produced by software, unchecked), IIA (carried in from imported data), TAS (stated in a traceable source). "
                + "Any GOEvidenceCode name is accepted, case-insensitively; an unknown one is rejected. Omit to keep today's "
                + "behaviour — a design statement keeps the code it has, a tag gets IC.")
        @Nullable
        private String evidenceCode;
    }

    /**
     * One experiment-level tag (CAB {@code TagCommit}); a statement-shaped tag rides its {@code statements}.
     * <p>
     * 🛑 Every field below describes a NEW tag (one carrying a {@code clientRef}). An item carrying a
     * {@code gemmaId} is a keep-marker — this section is add/delete only — and carrying any of these fields
     * alongside the id is a 400, not an update.
     */
    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class TagCommit extends EntityRef {
        @Nullable
        private OntologyTermRef category;
        @Nullable
        private OntologyTermRef value;
        private Section<StatementCommit> statements = new Section<>();
        /**
         * Declares that this tag is meant to be free text — no {@code value.uri} — on purpose.
         * <p>
         * An experiment tag with no URI is refused by default: it is usually an oversight, and after the
         * fact it is indistinguishable from a grounding the client intended and forgot. Setting this says
         * the absence is a decision.
         * <p>
         * 🛑 **Necessary but no longer sufficient.** Since Paul's ruling of 2026-09-06 a free-text
         * experiment tag must ALSO carry a statement pairing a predicate with a grounded object
         * ({@link TermViolation.Reason#FREE_TEXT_NOT_HOOKED}). The two are different questions — this one
         * says the missing URI was deliberate, the hook says the annotation reaches the ontology
         * somewhere — and a tag that satisfies one and not the other is refused. Setting this flag alone
         * no longer gets a bare free-text tag accepted.
         * <p>
         * 🛑 Per item and deliberate. A client that sets it on every tag has not made the check stricter,
         * it has turned the check off — and the ungrounded tags already on production are what that looks
         * like accumulated over years.
         * <p>
         * WHY the term was left ungrounded belongs in {@link #getSupportingEvidence()}, which is the
         * mechanism this project already uses to document a curation decision (Paul, 2026-09-01). This
         * flag records that the decision was made; the evidence records what it was. Nothing enforces the
         * pairing, but a declared free-text tag with no supporting evidence is a decision nobody wrote
         * down, and it will read later exactly like the oversight this gate exists to catch.
         */
        @Nullable
        private Boolean freeTextIntended;
        /**
         * Verbatim provenance for this tag. Same shape and same null = "no change" convention as
         * {@link StatementCommit#getSupportingEvidence()}. When the tag rides a statement, evidence set on the
         * statement wins; this is the fallback for a plain category/value tag.
         */
        @Nullable
        private com.fasterxml.jackson.databind.JsonNode supportingEvidence;
        /**
         * How this tag was arrived at, as a {@link GOEvidenceCode} name. Same precedence as
         * {@link #getSupportingEvidence()}: when the tag rides a statement, a code set on the statement wins and
         * this is the fallback.
         * <p>
         * Omitted leaves the tag to the {@code IC} that
         * {@code ExpressionExperimentWriteServiceImpl#addCharacteristic} fills in for a code-less add, which is
         * what every tag written through this route has carried so far.
         */
        @Schema(description = "How this tag was arrived at, in the vocabulary annotations use: IC (curator inference), "
                + "IEA (produced by software, unchecked), IIA (carried in from imported data), TAS (stated in a traceable source). "
                + "Any GOEvidenceCode name is accepted, case-insensitively; an unknown one is rejected. Omit to keep today's "
                + "behaviour, which records the tag as IC.")
        @Nullable
        private String evidenceCode;
    }

    /**
     * One per-sample characteristic (CAB {@code SampleCharacteristicCommit}); the sample is a GSM short name.
     * <p>
     * 🛑 Same keep-marker rule as {@link TagCommit}: these fields describe a new characteristic, and putting any
     * of them on a {@code gemmaId} item is a 400. {@code bioassayShortName} included — a keep-marker cannot move
     * a characteristic to another sample.
     */
    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class SampleCharacteristicCommit extends EntityRef {
        @Nullable
        /**
         * @deprecated use {@link #bioMaterialId}, for the reasons on
         * {@link FactorValueCommit#getBiomaterialShortNames()}.
         */
        @Deprecated
        @Schema(deprecated = true, description = "DEPRECATED, scheduled for removal — use bioMaterialId. "
                + "A name may name no sample (single-cell sub-bioassays have no accession) or several (they "
                + "share the parent's), and an ambiguous one is a 400.")
        private String bioassayShortName;
        /**
         * The sample this characteristic belongs to, by {@code BioMaterial} id. Authoritative when present:
         * {@link #bioassayShortName} is ignored on the same item.
         * <p>
         * Same reason the design section takes ids — a non-GEO dataset has no accession, and a single-cell
         * sub-bioassay has none by construction, so a name-only contract cannot address every sample. One of
         * the two is required on a new item.
         */
        @Nullable
        @Schema(description = "The sample this characteristic belongs to, by BioMaterial id. Authoritative "
                + "over bioassayShortName when both are sent, and the only way to name a sample that has no "
                + "accession — every sub-bioassay of a single-cell dataset. One of the two is required.")
        private Long bioMaterialId;
        @Nullable
        private OntologyTermRef category;
        @Nullable
        private OntologyTermRef value;
        /**
         * Verbatim provenance for this sample characteristic. Same shape and same null = "no change" convention
         * as {@link StatementCommit#getSupportingEvidence()}.
         */
        @Nullable
        private com.fasterxml.jackson.databind.JsonNode supportingEvidence;
    }

    /** curationDetails section. Only {@code curationNote} commits here; the flags go through the ticket layer. */
    @Data
    public static class CurationDetailsCommit {
        @Nullable
        private Boolean troubled;
        @Nullable
        private Boolean needsAttention;
        @Nullable
        private String curationNote;
    }

    // ── Design mapping (wire DesignCommit → complete ExperimentalDesignValueObject + DesignCommitPlan) ──

    /**
     * Translate CAB's declared-delete {@link DesignCommit} into a COMPLETE {@link ExperimentalDesignValueObject}
     * (carry-forward every untouched entity + apply the delta) so the shipped replace-by-absence design apply yields
     * CAB's semantics without forking it. Records the clientRef ledgers and the deferred new-factor-value sample
     * assignments into {@code plan} for the service's post-apply correlation and second pass.
     */
    private ExperimentalDesignValueObject mapDesignCommit( DesignCommit dc, ExperimentalDesignValueObject current,
            SampleIndex samples, DesignCommitPlan plan ) {
        Map<Long, ExperimentalDesignValueObject.ExperimentalFactorEntry> curFactors = new LinkedHashMap<>();
        Set<Long> preFvIds = new HashSet<>();
        for ( ExperimentalDesignValueObject.ExperimentalFactorEntry f : nullSafe( current.getExperimentalFactors() ) ) {
            if ( f.getId() != null ) {
                curFactors.put( f.getId(), f );
            }
            for ( FactorValueBasicValueObject v : nullSafe( f.getValues() ) ) {
                if ( v.getId() != null ) {
                    preFvIds.add( v.getId() );
                }
            }
        }
        plan.setPreExistingFactorIds( new HashSet<>( curFactors.keySet() ) );
        plan.setPreExistingFactorValueIds( preFvIds );

        // The complete desired bm → fv-id map: start from current (carry-forward), then per-FV set-replace below.
        Map<Long, Set<Long>> bmToFvIds = new LinkedHashMap<>();
        Map<Long, String> bmNames = new HashMap<>();
        for ( ExperimentalDesignValueObject.BioMaterialFactorValueAssignment a : nullSafe( current.getBioMaterialAssignments() ) ) {
            bmToFvIds.put( a.getBioMaterialId(), new LinkedHashSet<>( nullSafe( a.getFactorValueIds() ) ) );
            bmNames.put( a.getBioMaterialId(), a.getBioMaterialName() );
        }

        Section<FactorCommit> fs = dc.getFactors() != null ? dc.getFactors() : new Section<>();
        Set<Long> factorDeleted = new HashSet<>( nullSafe( fs.getDeletedIds() ) );
        requireDeletableIds( factorDeleted, curFactors.keySet(), "design.factors",
                "factors of this dataset" );
        Set<Long> mentionedFactorIds = new HashSet<>();
        List<ExperimentalDesignValueObject.ExperimentalFactorEntry> outFactors = new ArrayList<>();

        int factorIdx = 0;
        for ( FactorCommit fc : nullSafe( fs.getItems() ) ) {
            String parentKey;
            ExperimentalDesignValueObject.ExperimentalFactorEntry curFactor = null;
            ExperimentalDesignValueObject.ExperimentalFactorEntry out = new ExperimentalDesignValueObject.ExperimentalFactorEntry();
            if ( isExisting( fc, "design.factors item" ) ) {
                curFactor = curFactors.get( fc.getGemmaId() );
                if ( curFactor == null ) {
                    throw new BadRequestException( "design.factors references unknown factor id " + fc.getGemmaId() + "." );
                }
                mentionedFactorIds.add( fc.getGemmaId() );
                requireEvidenceEchoed( "design.factors[gemmaId=" + fc.getGemmaId() + "]",
                        fc.getSupportingEvidence(), curFactor.getSupportingEvidence() );
                out.setId( fc.getGemmaId() );
                parentKey = DesignCommitPlan.existingFactorKey( fc.getGemmaId() );
            } else {
                out.setId( null );
                plan.getNewFactorClientRefs().add( fc.getClientRef() );
                parentKey = DesignCommitPlan.newFactorKey( fc.getClientRef() );
            }
            out.setName( fc.getName() );
            out.setDescription( fc.getDescription() );
            out.setType( fc.getType() );
            out.setCategory( ontologyToCharacteristic( fc.getCategory() ) );
            out.setBaselineRelevance( fc.getBaselineRelevance() );
            out.setBaselineRelevanceReason( fc.getBaselineRelevanceReason() );
            out.setSubsetRelevance( fc.getSubsetRelevance() );
            out.setSubsetRelevanceReason( fc.getSubsetRelevanceReason() );
            out.setSupportingEvidence( fc.getSupportingEvidence() );
            out.setValues( mapFactorValues( fc, curFactor, parentKey, samples, plan, bmToFvIds,
                    "design.factors[" + refOrIndex( fc.getClientRef(), factorIdx ) + "]" ) );
            outFactors.add( out );
            factorIdx++;
        }

        // Carry forward untouched current factors verbatim (id + all FVs); their assignments already live in bmToFvIds.
        for ( ExperimentalDesignValueObject.ExperimentalFactorEntry cur : nullSafe( current.getExperimentalFactors() ) ) {
            if ( cur.getId() != null && !mentionedFactorIds.contains( cur.getId() ) && !factorDeleted.contains( cur.getId() ) ) {
                outFactors.add( cur );
            }
        }

        // Scrub any assignment that points at a factor value no longer present (deleted factor or deleted FV).
        Set<Long> survivingFvIds = new HashSet<>();
        for ( ExperimentalDesignValueObject.ExperimentalFactorEntry f : outFactors ) {
            for ( FactorValueBasicValueObject v : nullSafe( f.getValues() ) ) {
                if ( v.getId() != null ) {
                    survivingFvIds.add( v.getId() );
                }
            }
        }
        for ( Set<Long> set : bmToFvIds.values() ) {
            set.retainAll( survivingFvIds );
        }

        ExperimentalDesignValueObject out = new ExperimentalDesignValueObject();
        out.setId( current.getId() );
        out.setExperimentalFactors( outFactors );
        out.setBioMaterialAssignments( buildAssignmentList( bmToFvIds, bmNames ) );
        return out;
    }

    /**
     * @param location the factor's request-body location (e.g. {@code design.factors[clientRef=F1]}), extended
     *                 per factor value and per statement so a rejected field can be named. Built the same way
     *                 {@link #collectDesignTermViolations} builds its locations.
     */
    private List<FactorValueBasicValueObject> mapFactorValues( FactorCommit fc,
            @Nullable ExperimentalDesignValueObject.ExperimentalFactorEntry curFactor, String parentKey,
            SampleIndex samples, DesignCommitPlan plan, Map<Long, Set<Long>> bmToFvIds, String location ) {
        Map<Long, FactorValueBasicValueObject> curFvs = new LinkedHashMap<>();
        if ( curFactor != null ) {
            for ( FactorValueBasicValueObject v : nullSafe( curFactor.getValues() ) ) {
                if ( v.getId() != null ) {
                    curFvs.put( v.getId(), v );
                }
            }
        }
        Section<FactorValueCommit> fvs = fc.getFactorValues() != null ? fc.getFactorValues() : new Section<>();
        Set<Long> fvDeleted = new HashSet<>( nullSafe( fvs.getDeletedIds() ) );
        requireDeletableIds( fvDeleted, curFvs.keySet(), location + ".factorValues",
                "values of that factor" );
        Set<Long> mentionedFvIds = new HashSet<>();
        List<String> fvClientRefs = new ArrayList<>();
        List<FactorValueBasicValueObject> outValues = new ArrayList<>();

        int fvIdx = 0;
        for ( FactorValueCommit fvc : nullSafe( fvs.getItems() ) ) {
            // Either field null = leave this FV's sample assignments untouched; a (possibly empty) list =
            // authoritative set-replace ([] clears). Same null-means-unchanged convention as isBaseline.
            // biomaterialIds wins when both are sent -- an id cannot be ambiguous and a name can.
            boolean idsGiven = fvc.getBiomaterialIds() != null;
            boolean assignmentsGiven = idsGiven || fvc.getBiomaterialShortNames() != null;
            Set<Long> bmIds = !assignmentsGiven ? Collections.emptySet()
                    : idsGiven ? resolveBioMaterialIds( fvc.getBiomaterialIds(), samples.ids(), location )
                    : resolveBioMaterials( fvc.getBiomaterialShortNames(), samples );
            FactorValueBasicValueObject out = new FactorValueBasicValueObject();
            if ( isExisting( fvc, "factor value" ) ) {
                if ( !curFvs.containsKey( fvc.getGemmaId() ) ) {
                    throw new BadRequestException( "design.factors references unknown factor value id " + fvc.getGemmaId() + "." );
                }
                mentionedFvIds.add( fvc.getGemmaId() );
                requireEvidenceEchoed( location + "[gemmaId=" + fvc.getGemmaId() + "]",
                        fvc.getSupportingEvidence(), curFvs.get( fvc.getGemmaId() ).getSupportingEvidence() );
                out.setId( fvc.getGemmaId() );
                if ( assignmentsGiven ) {
                    // Drop this factor value everywhere, then add it to exactly the listed samples (empty = clear).
                    for ( Set<Long> set : bmToFvIds.values() ) {
                        set.remove( fvc.getGemmaId() );
                    }
                    for ( Long bmId : bmIds ) {
                        bmToFvIds.computeIfAbsent( bmId, k -> new LinkedHashSet<>() ).add( fvc.getGemmaId() );
                    }
                }
                // else: leave the current memberships carried forward in bmToFvIds untouched.
            } else {
                out.setId( null );
                fvClientRefs.add( fvc.getClientRef() );
                // The id doesn't exist yet — defer the assignment to the service's second pass.
                if ( assignmentsGiven && !bmIds.isEmpty() ) {
                    plan.getPendingAssignments().add( new DesignCommitPlan.PendingAssignment( fvc.getClientRef(), bmIds ) );
                }
            }
            //noinspection deprecation
            out.setValue( fvc.getFreeTextLabel() );
            out.setBaseline( fvc.getBaseline() );
            out.setMeasurementObject( mapMeasurement( fvc.getMeasurement() ) );
            out.setSupportingEvidence( fvc.getSupportingEvidence() );
            out.setStatements( mapStatements( fvc, curFvs.get( fvc.getGemmaId() ),
                    location + ".factorValues[" + refOrIndex( fvc.getClientRef(), fvIdx ) + "]" ) );
            outValues.add( out );
            fvIdx++;
        }

        // Carry forward untouched current factor values (declared-delete: only ids in deletedIds are removed).
        for ( FactorValueBasicValueObject v : nullSafe( curFactor != null ? curFactor.getValues() : null ) ) {
            if ( v.getId() != null && !mentionedFvIds.contains( v.getId() ) && !fvDeleted.contains( v.getId() ) ) {
                outValues.add( v );
            }
        }
        if ( !fvClientRefs.isEmpty() ) {
            plan.getNewFactorValueClientRefsByParentKey().put( parentKey, fvClientRefs );
        }
        return outValues;
    }

    /**
     * @param location the factor value's request-body location, extended per statement to name a rejected field.
     */
    private List<StatementValueObject> mapStatements( FactorValueCommit fvc,
            @Nullable FactorValueBasicValueObject curFv, String location ) {
        Section<StatementCommit> ss = fvc.getStatements() != null ? fvc.getStatements() : new Section<>();
        Set<Long> stmtDeleted = new HashSet<>( nullSafe( ss.getDeletedIds() ) );
        // A statement id repeats once per predicate/object pair it carries, so the present-id set is deduped.
        Set<Long> curStatementIds = new HashSet<>();
        Map<Long, StatementValueObject> curStatementsById = new HashMap<>();
        if ( curFv != null ) {
            for ( StatementValueObject s : nullSafe( curFv.getStatements() ) ) {
                if ( s.getId() != null ) {
                    curStatementIds.add( s.getId() );
                    curStatementsById.putIfAbsent( s.getId(), s );
                }
            }
        }
        requireDeletableIds( stmtDeleted, curStatementIds, location + ".statements",
                "on that factor value" );
        Set<Long> mentioned = new HashSet<>();
        // A statement that also arrives in the FLATTENED form -- two items sharing one gemmaId, the second
        // carrying the clause under the generic keys -- must not ALSO carry secondPredicate/secondObject. The
        // two spellings would both claim the row and unflattenStatements would silently keep whichever it saw
        // first, so the ambiguity is refused below rather than resolved.
        Set<Long> repeatedIds = new HashSet<>();
        Set<Long> seenIds = new HashSet<>();
        for ( StatementCommit sc : nullSafe( ss.getItems() ) ) {
            if ( sc.getGemmaId() != null && !seenIds.add( sc.getGemmaId() ) ) {
                repeatedIds.add( sc.getGemmaId() );
            }
        }
        List<StatementValueObject> out = new ArrayList<>();
        int idx = 0;
        for ( StatementCommit sc : nullSafe( ss.getItems() ) ) {
            StatementValueObject svo = new StatementValueObject();
            if ( isExisting( sc, "statement" ) ) {
                svo.setId( sc.getGemmaId() );
                mentioned.add( sc.getGemmaId() );
                // 🛑 A gemmaId statement is UPDATED IN PLACE from the fields it carries, so a field the item omits
                // is written null. That makes a partial item -- the PATCH-shaped instinct, send only what changed --
                // silently erase the rest of the row, and the commit reports `updated: 1` either way, which is
                // indistinguishable from "your one field was applied". It cost a live statement on 2026-09-05:
                // an item carrying only supportingEvidence blanked subject, subjectUri and category, dropped the
                // annotation out of /annotations and left the factor value summarised as "?".
                //
                // Refused rather than merged because the two are not interchangeable: for `predicate` and `object`
                // a null IS a legitimate edit -- it is how a clause is dropped -- so "omitted means unchanged"
                // cannot be applied across the board without removing the only way to clear them. A subject is
                // different: a statement cannot exist without one, so a missing subject is never an edit anyone
                // meant. Same reasoning the `tags` and `sampleCharacteristics` sections already use to refuse
                // their own ambiguous shape, with the polarity flipped.
                // 🛑 Evidence is replacement like everything else here, so an absent key CLEARS. That is fine when
                // the row holds none, and silent destruction when it holds some — a client echoing a statement it
                // did not author would drop provenance somebody else recorded and get an ordinary 200.
                //
                // Absent and `[]` are distinguishable here in a way they are not for the scalar fields, because
                // supportingEvidence is a JsonNode: a missing key is null, an empty array is an empty ArrayNode.
                // So `[]` can mean "I intend none" and be honoured, while absent means "you did not tell me" and
                // is refused. Nothing is treated as "leave unchanged" — that would be the hybrid contract this
                // section just moved away from.
                StatementValueObject curStmt = curStatementsById.get( sc.getGemmaId() );
                requireEvidenceEchoed( location + ".statements[" + refOrIndex( sc.getClientRef(), idx ) + "]",
                        sc.getSupportingEvidence(), curStmt != null ? curStmt.getSupportingEvidence() : null );
                // 🛑 evidenceCode carries the SAME hazard as supportingEvidence beside it, and is far more widely
                // populated -- IC on curated statements, IIA on 23,066 backfilled GEO links. Omitting it on a row
                // that has one cleared it silently and reported `updated: 1`, which is what the report says for a
                // successful edit (uib lost one within a minute of the guard above shipping, 2026-09-06).
                //
                // The clear is spelled "" rather than an absent key, because this field is a String: Jackson
                // gives null for both a missing key and an explicit null, so absence cannot carry intent the way
                // it can for supportingEvidence, which is a JsonNode. An empty string is distinguishable and is
                // the same null-vs-empty convention baselineRelevanceReason already uses in this payload.
                if ( sc.getEvidenceCode() == null && curStmt != null && curStmt.getEvidenceCode() != null ) {
                    throw new BadRequestException( location + ".statements["
                            + refOrIndex( sc.getClientRef(), idx ) + "] omits evidenceCode, but that statement HAS"
                            + " one recorded (" + curStmt.getEvidenceCode() + "). This section is full-record"
                            + " replacement, so an omitted key would clear it. Send the code back to keep it, or"
                            + " send an empty string to clear it deliberately." );
                }
                if ( sc.getSubject() == null || StringUtils.isBlank( sc.getSubject().getLabel() ) ) {
                    throw new BadRequestException( location + ".statements["
                            + refOrIndex( sc.getClientRef(), idx ) + "] carries gemmaId " + sc.getGemmaId()
                            + " but no subject. A gemmaId statement is updated in place from the fields it"
                            + " carries, so an omitted subject would CLEAR it along with everything else the item"
                            + " does not send. Send the statement's full content, or name its id in the section's"
                            + " deletedIds to remove it." );
                }
                requireSecondPairEchoed( location + ".statements[" + refOrIndex( sc.getClientRef(), idx ) + "]",
                        sc, curStmt, repeatedIds.contains( sc.getGemmaId() ) );
            }
            if ( sc.getCategory() != null ) {
                svo.setCategory( sc.getCategory().getLabel() );
                svo.setCategoryUri( sc.getCategory().getUri() );
            }
            if ( sc.getSubject() != null ) {
                svo.setSubject( sc.getSubject().getLabel() );
                svo.setSubjectUri( sc.getSubject().getUri() );
            }
            if ( sc.getPredicate() != null ) {
                svo.setPredicate( sc.getPredicate().getLabel() );
                svo.setPredicateUri( sc.getPredicate().getUri() );
            }
            if ( sc.getObject() != null ) {
                svo.setObject( sc.getObject().getLabel() );
                svo.setObjectUri( sc.getObject().getUri() );
            }
            String stmtLocation = location + ".statements[" + refOrIndex( sc.getClientRef(), idx ) + "]";
            requireWholePairs( sc, stmtLocation );
            if ( sc.getSecondPredicate() != null || sc.getSecondObject() != null ) {
                if ( sc.getGemmaId() != null && repeatedIds.contains( sc.getGemmaId() ) ) {
                    throw new BadRequestException( stmtLocation + " carries secondPredicate/secondObject AND"
                            + " appears twice under gemmaId " + sc.getGemmaId() + ", which is the flattened"
                            + " spelling of the same second pair. Send the pair one way: either the explicit"
                            + " fields on one item, or two items sharing the id." );
                }
                if ( sc.getSecondPredicate() != null ) {
                    svo.setSecondPredicate( sc.getSecondPredicate().getLabel() );
                    svo.setSecondPredicateUri( sc.getSecondPredicate().getUri() );
                }
                if ( sc.getSecondObject() != null ) {
                    svo.setSecondObject( sc.getSecondObject().getLabel() );
                    svo.setSecondObjectUri( sc.getSecondObject().getUri() );
                }
            }
            svo.setSupportingEvidence( sc.getSupportingEvidence() );
            // Validated here rather than left to the service so an unknown code is a 400 on the preflight too,
            // and normalized to the enum name so a lowercase "iea" does not reach the apply as a mismatch
            // against the stored uppercase form. Null = "no change", the convention the whole payload follows.
            GOEvidenceCode code = parseEvidenceCode( sc.getEvidenceCode(),
                    location + ".statements[" + refOrIndex( sc.getClientRef(), idx ) + "].evidenceCode" );
            svo.setEvidenceCode( code != null ? code.name() : null );
            out.add( svo );
            idx++;
        }
        // Carry forward untouched current statements — the design apply replaces statements wholesale on a kept FV,
        // so an un-echoed statement would otherwise be deleted; re-emitting it (by id) preserves it.
        if ( curFv != null ) {
            for ( StatementValueObject s : nullSafe( curFv.getStatements() ) ) {
                if ( s.getId() != null && !mentioned.contains( s.getId() ) && !stmtDeleted.contains( s.getId() ) ) {
                    out.add( s );
                }
            }
        }
        return out;
    }

    /**
     * Refuse a {@code deletedIds} entry that names nothing on the entity it is nested under.
     * <p>
     * A delete in the design section is a suppression: the mapper carries the current entities forward and
     * drops the ones named here, so an id that is not among them suppresses nothing and the commit answers
     * 200 with {@code deleted: 0}. That is indistinguishable from a delete that worked. On 2026-09-01 a
     * caller recorded eight statement deletions against eid 6146 that never happened — the ids were real
     * {@code CHARACTERISTIC} rows but belonged to no factor value of that dataset — and the curation UI
     * checkpoints a draft on the same 200. An unmatched id is a client bug or a stale document; neither is
     * something to absorb quietly.
     */
    private static void requireDeletableIds( Collection<Long> deletedIds, Set<Long> presentIds,
            String location, String what ) {
        List<Long> unmatched = deletedIds.stream()
                .filter( Objects::nonNull )
                .filter( id -> !presentIds.contains( id ) )
                .distinct()
                .sorted()
                .collect( Collectors.toList() );
        if ( !unmatched.isEmpty() ) {
            throw new BadRequestException( location + ".deletedIds references ids that are not "
                    + what + ": " + unmatched + "." );
        }
    }

    /**
     * Refuse half a predicate/object pair, first or second.
     * <p>
     * Each clause of a {@link ubic.gemma.model.expression.experiment.Statement} is a predicate AND an object; one
     * without the other is not a claim, and storing the half that arrived puts a dangling predicate on a production
     * row where nothing renders it. Both or neither.
     *
     * @see StatementUtils#describeHalfPair(String, String, String, String, String, String)
     */
    private static void requireWholePairs( StatementCommit sc, String location ) {
        String half = StatementUtils.describeHalfPair( "predicate", "object",
                labelOf( sc.getPredicate() ), uriOf( sc.getPredicate() ), labelOf( sc.getObject() ), uriOf( sc.getObject() ) );
        if ( half == null ) {
            half = StatementUtils.describeHalfPair( "secondPredicate", "secondObject",
                    labelOf( sc.getSecondPredicate() ), uriOf( sc.getSecondPredicate() ),
                    labelOf( sc.getSecondObject() ), uriOf( sc.getSecondObject() ) );
        }
        if ( half != null ) {
            throw new BadRequestException( location + " carries " + half
                    + ". A statement clause is a predicate and an object together; send both or neither." );
        }
    }

    @Nullable
    private static String labelOf( @Nullable OntologyTermRef ref ) {
        return ref != null ? ref.getLabel() : null;
    }

    @Nullable
    private static String uriOf( @Nullable OntologyTermRef ref ) {
        return ref != null ? ref.getUri() : null;
    }

    /** Validate the gemmaId-XOR-clientRef rule; {@code true} = existing entity (has gemmaId), {@code false} = new. */
    private static boolean isExisting( EntityRef ref, String what ) {
        boolean hasId = ref.getGemmaId() != null;
        boolean hasRef = StringUtils.isNotBlank( ref.getClientRef() );
        if ( hasId == hasRef ) {
            throw new BadRequestException( "Each " + what + " needs exactly one of gemmaId (existing) or clientRef (new)." );
        }
        return hasId;
    }

    // ── keep-marker decoration: the fields a gemmaId item carries that nothing reads ──
    //
    // `tags` and `sampleCharacteristics` are add/delete only. An item bearing a gemmaId therefore says exactly one
    // thing -- "this row stays" -- and the mapper reads its id and nothing else. Every other field on it is
    // content, and content on a keep-marker is discarded.
    //
    // `clientRef` is NOT in these lists and cannot reach them: isExisting already refuses an item carrying both
    // gemmaId and clientRef, so by the time decoration is inspected the clientRef is known to be blank.
    //
    // Two callers share each list, which is why it lives in one place per type rather than at the use sites: the
    // commit refuses these fields, and reconcileSnapshotForRestore clears them off the document the restore
    // builds for itself (a snapshot faithfully records content that a keep-marker's commit was never going to
    // apply). If the two ever disagreed, restore would 400 on documents this service wrote.

    /** The fields a {@code tags} keep-marker carries beyond its id, in wire spelling. Empty = a bare keep-marker. */
    private static List<String> tagDecoration( TagCommit tc ) {
        List<String> fields = new ArrayList<>();
        if ( tc.getCategory() != null ) {
            fields.add( "category" );
        }
        if ( tc.getValue() != null ) {
            fields.add( "value" );
        }
        if ( isPopulated( tc.getStatements() ) ) {
            fields.add( "statements" );
        }
        if ( isPopulated( tc.getSupportingEvidence() ) ) {
            fields.add( "supportingEvidence" );
        }
        if ( StringUtils.isNotBlank( tc.getEvidenceCode() ) ) {
            fields.add( "evidenceCode" );
        }
        return fields;
    }

    private static void clearTagDecoration( TagCommit tc ) {
        tc.setCategory( null );
        tc.setValue( null );
        tc.setStatements( new Section<>() );
        tc.setSupportingEvidence( null );
        tc.setEvidenceCode( null );
    }

    /** The fields a {@code sampleCharacteristics} keep-marker carries beyond its id, in wire spelling. */
    private static List<String> sampleCharacteristicDecoration( SampleCharacteristicCommit sc ) {
        List<String> fields = new ArrayList<>();
        if ( StringUtils.isNotBlank( sc.getBioassayShortName() ) ) {
            fields.add( "bioassayShortName" );
        }
        if ( sc.getCategory() != null ) {
            fields.add( "category" );
        }
        if ( sc.getValue() != null ) {
            fields.add( "value" );
        }
        if ( isPopulated( sc.getSupportingEvidence() ) ) {
            fields.add( "supportingEvidence" );
        }
        return fields;
    }

    private static void clearSampleCharacteristicDecoration( SampleCharacteristicCommit sc ) {
        sc.setBioassayShortName( null );
        sc.setCategory( null );
        sc.setValue( null );
        sc.setSupportingEvidence( null );
    }

    /**
     * Record one decorated keep-marker for the batched 400. The location is {@code <section>[gemmaId=N]} — the
     * same {@code key=value} form {@link #refOrIndex} produces for a new item ({@code clientRef=t7}), with the
     * key a keep-marker actually has; the index would identify the item less well than the id it sent.
     */
    /**
     * Refuse a {@code gemmaId} item that omits {@code supportingEvidence} when the stored row HAS evidence.
     * <p>
     * The design section is full-record replacement, so an absent key clears. That is harmless on a row holding
     * no evidence and silent destruction on one that does — a client echoing an entity it did not author would
     * drop provenance somebody else recorded and receive an ordinary 200.
     * <p>
     * 🛑 Absent and {@code []} are distinguishable here in a way they are not for the scalar fields, because
     * {@code supportingEvidence} is a {@link com.fasterxml.jackson.databind.JsonNode}: a missing key arrives
     * null, an empty array arrives as an empty node. So {@code []} means "I intend none" and is honoured, while
     * absent means "you did not tell me" and is refused. Neither is treated as "leave unchanged"; that hybrid is
     * what this section moved away from on 2026-09-06.
     */
    /**
     * Refuse a {@code gemmaId} statement item that omits the row's SECOND predicate/object pair while the stored
     * row has one — the same rule {@link #requireEvidenceEchoed} applies to {@code supportingEvidence} and the
     * {@code evidenceCode} check beside it applies to the code (Paul, 2026-09-11: "Guard it like evidence. It's
     * too dangerous.").
     * <p>
     * {@code applyStatementFields} sets {@code secondPredicate} / {@code secondObject} unconditionally from the
     * payload, so before this an omitted pair was written null and the commit reported {@code updated: 1} — the
     * same report a successful edit gets. 9,338 production {@code CHARACTERISTIC} rows across 8,470 factor values
     * carry a pair (measured 2026-09-11), and a client composing from a model with no second-pair support drops
     * one without being told; {@code design_apply.second_pairs_at_risk} on the agents' side existed only to
     * compensate for this gap (cab, 2026-09-11).
     * <p>
     * Either spelling counts as echoing it: the explicit {@code secondPredicate} / {@code secondObject} fields,
     * or the flattened form — a second {@code statements[]} item under the same {@code gemmaId}, which is how a
     * compound statement is SERIALIZED and therefore how a client that echoes what it read sends it back.
     * <p>
     * Dropping a pair deliberately is spelled {@code "clearSecondPair": true}, because neither field can carry
     * the intent itself: both are objects, and Jackson gives null for a missing key and for an explicit null
     * alike. Before the guard, omission WAS the clear, so taking that reading away needs a replacement spelling
     * or the pair becomes unremovable.
     */
    private static void requireSecondPairEchoed( String location, StatementCommit sc,
            @Nullable StatementValueObject stored, boolean idRepeated ) {
        if ( stored == null ) {
            return;
        }
        boolean storedHasPair = hasSecondPair( stored );
        boolean submittedPair = sc.getSecondPredicate() != null || sc.getSecondObject() != null;
        if ( Boolean.TRUE.equals( sc.getClearSecondPair() ) ) {
            if ( submittedPair || idRepeated ) {
                throw new BadRequestException( location + " carries clearSecondPair AND a second"
                        + " predicate/object pair. One says drop it and the other says store it; send one." );
            }
            return;
        }
        if ( !storedHasPair || submittedPair || idRepeated ) {
            return;
        }
        throw new BadRequestException( location + " omits the statement's second predicate/object pair, but that"
                + " statement HAS one (" + stored.getSecondPredicate() + " -> " + stored.getSecondObject() + ")."
                + " This section is full-record replacement, so an omitted pair would clear it. Send the pair"
                + " back to keep it — as secondPredicate/secondObject, or as a second statements[] item with the"
                + " same gemmaId — or send \"clearSecondPair\": true to drop it deliberately." );
    }

    private static void requireEvidenceEchoed( String location, @Nullable com.fasterxml.jackson.databind.JsonNode submitted,
            @Nullable com.fasterxml.jackson.databind.JsonNode stored ) {
        if ( submitted == null && CharacteristicUtils.hasRecordedEvidence( stored ) ) {
            throw new BadRequestException( location + " omits supportingEvidence, but that entity HAS evidence"
                    + " recorded. This section is full-record replacement, so an omitted key would clear it."
                    + " Send the evidence back to keep it, or send an empty array to clear it deliberately." );
        }
    }

    private static void collectKeepMarkerDecoration( String section, @Nullable Long gemmaId, List<String> fields,
            List<String> sink ) {
        if ( !fields.isEmpty() ) {
            sink.add( section + "[gemmaId=" + gemmaId + "] carries " + String.join( ", ", fields ) );
        }
    }

    /**
     * A section counts as carried only when it says something. Jackson materializes an omitted {@code statements}
     * as an empty {@link Section}, so an absent one and an explicit {@code {"items":[],"deletedIds":[]}} are the
     * same object here; neither can be an edit, and rejecting them would refuse a keep-marker that carries nothing.
     */
    private static boolean isPopulated( @Nullable Section<?> section ) {
        return section != null && !( nullSafe( section.getItems() ).isEmpty() && nullSafe( section.getDeletedIds() ).isEmpty() );
    }

    /** A JSON {@code null} literal arrives as {@link com.fasterxml.jackson.databind.node.NullNode}, not as Java null. */
    private static boolean isPopulated( @Nullable com.fasterxml.jackson.databind.JsonNode node ) {
        return node != null && !node.isNull();
    }

    /** Resolve a list of GSM short names to biomaterial ids for this dataset; an unknown short name is a 400. */
    private static Set<Long> resolveBioMaterials( @Nullable List<String> shortNames, SampleIndex samples ) {
        Set<Long> ids = new LinkedHashSet<>();
        for ( String sn : nullSafe( shortNames ) ) {
            if ( StringUtils.isBlank( sn ) ) {
                continue;
            }
            Long bmId = samples.resolveName( sn.trim(), "design" );
            if ( bmId == null ) {
                throw new BadRequestException( "design references unknown sample short name '" + sn + "' for this"
                        + " dataset. Accepted names are the GSM accession, the bioassay short name, and the"
                        + " biomaterial name; send biomaterialIds instead if the sample has none, which is the"
                        + " case for every sub-bioassay of a single-cell dataset." );
            }
            ids.add( bmId );
        }
        return ids;
    }

    /**
     * Resolve {@code biomaterialIds} against the ids this dataset actually has.
     * <p>
     * An id from another dataset is refused rather than silently assigned: the whole point of taking the id is
     * that it is unambiguous, and quietly accepting one that belongs elsewhere would move a factor value onto a
     * sample of a different experiment.
     */
    private static Set<Long> resolveBioMaterialIds( @Nullable List<Long> bioMaterialIds, Set<Long> knownBmIds,
            String location ) {
        Set<Long> ids = new LinkedHashSet<>();
        for ( Long id : nullSafe( bioMaterialIds ) ) {
            if ( id == null ) {
                continue;
            }
            if ( !knownBmIds.contains( id ) ) {
                throw new BadRequestException( location + " references biomaterial id " + id
                        + ", which is not a sample of this dataset." );
            }
            ids.add( id );
        }
        return ids;
    }

    /** GSM accession → biomaterial id for one dataset (no findByAccession exists; index the bioassays). */
    /**
     * Mapper for snapshot payloads. Configured to omit nulls so a snapshot records what the dataset has rather
     * than a wall of empty fields, and to ignore unknown properties on read so a payload taken by an older build
     * still restores after the document grows a field.
     */
    private static final com.fasterxml.jackson.databind.ObjectMapper SNAPSHOT_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper()
                    .setSerializationInclusion( com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL )
                    .configure( com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false );

    /**
     * One captured publication: the identifier the commit can resolve it by, plus the claim on record for it.
     * <p>
     * Null when the reference carries no such identifier — see {@link #buildCurationSnapshot} for why that voids
     * the whole section rather than dropping the one entry.
     */
    @Nullable
    private static PublicationEntry snapshotPublication( BibliographicReference ref, @Nullable PublicationAssociation claim ) {
        DatabaseEntry accession = ref.getPubAccession();
        String database = accession != null && accession.getExternalDatabase() != null
                ? accession.getExternalDatabase().getName() : null;
        String identifier = accession != null ? StringUtils.stripToNull( accession.getAccession() ) : null;
        if ( identifier == null || database == null ) {
            return null;
        }
        PublicationEntry entry = new PublicationEntry();
        // Same discrimination the dataset VO makes: the accession is a PubMed id or a preprint DOI, told apart
        // only by its external database.
        if ( ExternalDatabases.PUBMED.equals( database ) ) {
            entry.setPubMedId( identifier );
        } else if ( ExternalDatabases.DOI.equals( database ) || ExternalDatabases.BIORXIV.equals( database )
                || ExternalDatabases.ARXIV.equals( database ) ) {
            entry.setDoi( identifier );
        } else {
            return null;
        }
        if ( claim != null ) {
            entry.setSource( claim.getSource() != null ? claim.getSource().getDbValue() : null );
            entry.setEvidence( claim.getEvidence() );
            entry.setSupportingEvidence( claim.getSupportingEvidence() );
            entry.setEvidenceCode( claim.getEvidenceCode() != null ? claim.getEvidenceCode().name() : null );
            entry.setConfidence( claim.getConfidence() );
            entry.setAssertedBy( claim.getAssertedBy() );
        }
        return entry;
    }

    private static String writeSnapshotPayload( CurationDocument doc ) {
        try {
            return SNAPSHOT_MAPPER.writeValueAsString( doc );
        } catch ( com.fasterxml.jackson.core.JsonProcessingException e ) {
            throw new IllegalStateException( "Could not serialize the curation snapshot.", e );
        }
    }

    /**
     * Resolve the PROPOSAL annotation set a write claims to be applying, refusing anything that is not this
     * dataset's proposal.
     * <p>
     * Proposed-versus-applied is the distinction the provenance surface rests on, so a COMMIT must not be able to
     * name a DRAFT or a SNAPSHOT as the thing it applied.
     */
    private AnnotationSet requireProposalFor( Long setId, ExpressionExperiment ee ) {
        AnnotationSet set = annotationSetService.load( setId );
        if ( set == null ) {
            throw new NotFoundException( "No annotation set with id " + setId + "." );
        }
        if ( set.getInvestigation() == null || !ee.getId().equals( set.getInvestigation().getId() ) ) {
            throw new NotFoundException( "Annotation set " + setId + " does not belong to dataset " + ee.getId() + "." );
        }
        if ( set.getRole() != AnnotationSetRole.PROPOSAL ) {
            throw new BadRequestException( "Annotation set " + setId + " is a " + set.getRole()
                    + ", not a PROPOSAL; only a proposal can be recorded as the source of an applied change." );
        }
        if ( set.getKind() == AgentCurationKind.QC ) {
            throw new BadRequestException( "Annotation set " + setId
                    + " holds QC measures, not a proposal that can be applied." );
        }
        return set;
    }

    /**
     * Record that a proposal was applied, as a COMMIT annotation set parented to it.
     * <p>
     * The run reference is copied off the proposal rather than asked for again: the proposal already carries the
     * run that produced it, and a second copy on the wire is a second chance to disagree with the first.
     */
    private void recordAppliedFromProposal( AnnotationSet proposal ) {
        AnnotationSetService.AttachedAnnotationSet attached = annotationSetService.attach(
                proposal.getInvestigation(), AnnotationSetRole.COMMIT, AnnotationSetSource.AGENT, null,
                proposal.getRunId(), proposal.getCreatedBy(),
                new AnnotationSetService.RunProvenance( proposal.getAgentVersion(), proposal.getModel(),
                        proposal.getRunSha(), proposal.getAgentName(), proposal.getRanAt() ),
                null, proposal );
        log.info( "PUT /design: applied AnnotationSet#" + proposal.getId() + " (run " + proposal.getRunId()
                + "); recorded as COMMIT AnnotationSet#" + attached.getAnnotationSet().getId()
                + ( attached.isCreated() ? "" : " (already recorded)" ) );
    }

    /**
     * Load a SNAPSHOT annotation set, refusing anything that is not this dataset's snapshot. A DRAFT or PROPOSAL
     * payload is some other tool's shape; replaying it as a commit would write whatever happened to parse.
     */
    private AnnotationSet requireSnapshotFor( Long setId, ExpressionExperiment ee ) {
        AnnotationSet set = annotationSetService.load( setId );
        if ( set == null ) {
            throw new NotFoundException( "No annotation set with id " + setId + "." );
        }
        if ( set.getInvestigation() == null || !ee.getId().equals( set.getInvestigation().getId() ) ) {
            throw new NotFoundException( "Annotation set " + setId + " does not belong to dataset " + ee.getId() + "." );
        }
        if ( set.getRole() != AnnotationSetRole.SNAPSHOT ) {
            throw new BadRequestException( "Annotation set " + setId + " is a " + set.getRole()
                    + ", not a SNAPSHOT; only a snapshot can be restored." );
        }
        if ( StringUtils.isBlank( set.getPayloadJson() ) ) {
            throw new BadRequestException( "Annotation set " + setId + " has no payload to restore." );
        }
        return set;
    }

    /** Parse a snapshot's payload back into a {@link CurationDocument}. */
    private static CurationDocument readSnapshotPayload( AnnotationSet set ) {
        try {
            return SNAPSHOT_MAPPER.readValue( set.getPayloadJson(), CurationDocument.class );
        } catch ( com.fasterxml.jackson.core.JsonProcessingException e ) {
            throw new BadRequestException( "Annotation set " + set.getId()
                    + " payload is not a CurationDocument: " + e.getOriginalMessage() );
        }
    }

    /**
     * When snapshots began recording a statement's second predicate/object pair. {@code 7cba4a75eb} taught
     * {@link #buildCurationSnapshot} to write {@code secondPredicate} / {@code secondObject}; it was built
     * 2026-09-08T16:29:27Z, and gembro's note that it was live on gemma2 was written at 16:43:10Z.
     * <p>
     * 🛑 The payload cannot answer this by itself: {@link #SNAPSHOT_MAPPER} omits nulls, so an older snapshot and a
     * newer one whose statement had no pair serialize identically. Filing an older snapshot as newer clears a pair
     * it never recorded, while the reverse only leaves a pair in place, so the later of the two instants is used.
     * An instance still running a build older than {@code 7cba4a75eb} after this date misfiles its snapshots from
     * that period.
     */
    private static final java.time.Instant SNAPSHOTS_RECORD_SECOND_PAIRS_SINCE = java.time.Instant.parse( "2026-09-08T16:43:10Z" );

    /** A snapshot with no capture time counts as older — see {@link #SNAPSHOTS_RECORD_SECOND_PAIRS_SINCE}. */
    private static boolean recordsSecondPairs( AnnotationSet snapshot ) {
        return snapshot.getCreatedAt() != null
                && snapshot.getCreatedAt().getTime() >= SNAPSHOTS_RECORD_SECOND_PAIRS_SINCE.toEpochMilli();
    }

    private static boolean hasSecondPair( StatementValueObject s ) {
        return StringUtils.isNotBlank( s.getSecondPredicate() ) || StringUtils.isNotBlank( s.getSecondPredicateUri() )
                || StringUtils.isNotBlank( s.getSecondObject() ) || StringUtils.isNotBlank( s.getSecondObjectUri() );
    }

    /**
     * Make a statement the restore keeps say what should happen to the live row's second pair, which the commit
     * otherwise refuses to guess ({@link #requireSecondPairEchoed}). Paul's ruling, 2026-09-13:
     * <ul>
     *     <li>a snapshot that records pairs is the target state, so a statement it holds without one has the live
     *         pair cleared — the restore that undoes a commit which folded a pair into an existing statement;</li>
     *     <li>an older snapshot never recorded pairs, so its silence says nothing, and the live pair is echoed
     *         back to keep it.</li>
     * </ul>
     */
    private static void reconcileSecondPair( StatementCommit sc, StatementValueObject live,
            boolean snapshotRecordsSecondPairs ) {
        if ( sc.getSecondPredicate() != null || sc.getSecondObject() != null || !hasSecondPair( live ) ) {
            return;
        }
        if ( snapshotRecordsSecondPairs ) {
            sc.setClearSecondPair( true );
        } else {
            sc.setSecondPredicate( termRef( live.getSecondPredicate(), live.getSecondPredicateUri() ) );
            sc.setSecondObject( termRef( live.getSecondObject(), live.getSecondObjectUri() ) );
        }
    }

    /**
     * Capture a dataset's current curation as a {@link CurationDocument} — the same shape
     * {@code PUT /datasets/{id}/curation} accepts.
     * <p>
     * The shape is the point. A snapshot that is itself a commit document means "restore" is the commit path
     * we already have and "compare with the snapshot" is the preflight we already have; neither needs a second
     * diff implementation that could disagree with the first.
     * <p>
     * Publications are captured by identifier rather than by {@code gemmaId} — that is what the commit resolves
     * them by — each carrying the claim on record for it, so a restore puts a paper back with its basis.
     * <p>
     * Every other captured entity carries its {@code gemmaId}, so a snapshot replayed against an unchanged
     * structure updates in place rather than duplicating. Ids that no longer exist at restore time are reconciled by
     * {@link #reconcileSnapshotForRestore}, not here — a snapshot records what was true, not what to do about it.
     */
    private CurationDocument buildCurationSnapshot( ExpressionExperiment ee ) {
        CurationDocument doc = new CurationDocument();

        CurationBasics basics = new CurationBasics();
        basics.setName( ee.getName() );
        basics.setDescription( ee.getDescription() );
        doc.setBasics( basics );

        // Publications, each with the claim that attaches it — the pairing GET /datasets/{id}/publications
        // returns. A commit that drops a paper needs a restore point for it, and the paper has to come back with
        // the basis it had rather than as an unexplained curator claim.
        // 🛑 All or nothing. The section is replace-by-absence on commit, so a publication that cannot be written
        // as an identifier — no accession, or one in a namespace the commit cannot resolve — would be deleted by
        // the very restore meant to protect it. When one turns up, no publications section is captured at all: an
        // absent section is left untouched on restore, which is the safe direction to fail.
        ExpressionExperiment withPubs = expressionExperimentService.loadWithPrimaryPublicationAndOtherRelevantPublications( ee.getId() );
        if ( withPubs != null ) {
            BibliographicReference primaryRef = withPubs.getPrimaryPublication();
            List<BibliographicReference> linked = new ArrayList<>();
            if ( primaryRef != null ) {
                linked.add( primaryRef );
            }
            if ( withPubs.getOtherRelevantPublications() != null ) {
                for ( BibliographicReference r : withPubs.getOtherRelevantPublications() ) {
                    if ( primaryRef == null || !Objects.equals( r.getId(), primaryRef.getId() ) ) {
                        linked.add( r );
                    }
                }
            }
            Map<Long, PublicationAssociation> claims = linked.isEmpty()
                    ? Collections.emptyMap()
                    : publicationAssociationService.findByPublications( withPubs, linked );
            CurationPublications pubs = new CurationPublications();
            List<PublicationEntry> otherRelevant = new ArrayList<>();
            boolean everyOneExpressible = true;
            for ( BibliographicReference r : linked ) {
                PublicationEntry entry = snapshotPublication( r, claims.get( r.getId() ) );
                if ( entry == null ) {
                    log.warn( "Curation snapshot of " + ee.getShortName() + " (ID=" + ee.getId() + ") omits the"
                            + " publications section: BibliographicReference#" + r.getId() + " carries no"
                            + " identifier the commit could resolve, and a section missing it would delete it on"
                            + " restore." );
                    everyOneExpressible = false;
                    break;
                }
                if ( r == primaryRef ) {
                    pubs.setPrimary( entry );
                } else {
                    otherRelevant.add( entry );
                }
            }
            if ( everyOneExpressible ) {
                pubs.setOtherRelevant( otherRelevant );
                doc.setPublications( pubs );
            }
        }

        ExpressionExperiment thawed = expressionExperimentService.thawBioAssays( ee );
        Map<Long, String> gsmByBmId = new HashMap<>();
        for ( BioAssay ba : thawed.getBioAssays() ) {
            BioMaterial bm = ba.getSampleUsed();
            if ( bm == null || bm.getId() == null ) continue;
            String name = ba.getAccession() != null && ba.getAccession().getAccession() != null
                    ? ba.getAccession().getAccession() : ba.getShortName();
            if ( name != null ) {
                gsmByBmId.putIfAbsent( bm.getId(), name );
            }
        }

        ExperimentalDesignValueObject design = expressionExperimentService.getExperimentalDesignValueObject( ee );
        if ( design != null ) {
            // 🛑 By biomaterial ID, not by accession. This used to `continue` past any sample whose accession
            // was null, which silently omitted its assignments from the snapshot -- and a restore then put back
            // a design missing exactly those samples, reporting success. On a single-cell dataset that is EVERY
            // sample: sub-bioassays have no accession by construction (uib measured 15 of 15 null on GSE124952
            // subset 68405), so a snapshot of one recorded no sample assignments at all.
            Map<Long, List<Long>> samplesByFvId = new HashMap<>();
            for ( ExperimentalDesignValueObject.BioMaterialFactorValueAssignment a : nullSafe( design.getBioMaterialAssignments() ) ) {
                if ( a.getBioMaterialId() == null ) continue;
                for ( Long fvId : nullSafe( a.getFactorValueIds() ) ) {
                    samplesByFvId.computeIfAbsent( fvId, k -> new ArrayList<>() ).add( a.getBioMaterialId() );
                }
            }
            DesignCommit dc = new DesignCommit();
            for ( ExperimentalDesignValueObject.ExperimentalFactorEntry f : nullSafe( design.getExperimentalFactors() ) ) {
                FactorCommit fc = new FactorCommit();
                fc.setGemmaId( f.getId() );
                fc.setName( f.getName() );
                fc.setDescription( f.getDescription() );
                fc.setType( f.getType() );
                fc.setCategory( termRef( f.getCategory() ) );
                // Same reasoning as the evidence below: a restore that was meant to change nothing must not
                // drop the curator's baseline call. Null here means "leave alone" on the way back in, so a
                // factor that never carried the hint is unaffected.
                fc.setBaselineRelevance( f.getBaselineRelevance() );
                fc.setBaselineRelevanceReason( f.getBaselineRelevanceReason() );
                // Same reasoning again for the subset call.
                fc.setSubsetRelevance( f.getSubsetRelevance() );
                fc.setSubsetRelevanceReason( f.getSubsetRelevanceReason() );
                // Captured so a restore puts the factor back with the justification it had; without it a
                // restore that was meant to change nothing would silently clear the curator's evidence.
                fc.setSupportingEvidence( f.getSupportingEvidence() );
                for ( FactorValueBasicValueObject v : nullSafe( f.getValues() ) ) {
                    FactorValueCommit fvc = new FactorValueCommit();
                    fvc.setGemmaId( v.getId() );
                    //noinspection deprecation
                    fvc.setFreeTextLabel( v.getValue() );
                    fvc.setBaseline( v.getBaseline() );
                    fvc.setMeasurement( snapshotMeasurement( v.getMeasurementObject() ) );
                    fvc.setSupportingEvidence( v.getSupportingEvidence() );
                    // an explicit (possibly empty) list, so a restore re-asserts membership rather than
                    // leaving whatever the intervening run assigned
                    fvc.setBiomaterialIds( samplesByFvId.getOrDefault( v.getId(), new ArrayList<>() ) );
                    for ( StatementValueObject s : nullSafe( v.getStatements() ) ) {
                        StatementCommit sc = new StatementCommit();
                        sc.setGemmaId( s.getId() );
                        sc.setCategory( termRef( s.getCategory(), s.getCategoryUri() ) );
                        sc.setSubject( termRef( s.getSubject(), s.getSubjectUri() ) );
                        sc.setPredicate( termRef( s.getPredicate(), s.getPredicateUri() ) );
                        sc.setObject( termRef( s.getObject(), s.getObjectUri() ) );
                        // 🛑 A snapshot statement is echoed by gemmaId, and a gemmaId statement is updated IN
                        // PLACE from the fields the item carries -- so a pair the snapshot does not capture is
                        // written NULL by the restore that replays it. Until StatementCommit could say it, this
                        // loop had no way to carry the second clause and every restore silently flattened a
                        // compound statement to its first pair.
                        sc.setSecondPredicate( termRef( s.getSecondPredicate(), s.getSecondPredicateUri() ) );
                        sc.setSecondObject( termRef( s.getSecondObject(), s.getSecondObjectUri() ) );
                        sc.setSupportingEvidence( s.getSupportingEvidence() );
                        sc.setEvidenceCode( s.getEvidenceCode() );
                        fvc.getStatements().getItems().add( sc );
                    }
                    fc.getFactorValues().getItems().add( fvc );
                }
                dc.getFactors().getItems().add( fc );
            }
            doc.setDesign( dc );
        }

        Section<TagCommit> tags = new Section<>();
        for ( AnnotationValueObject a : experimentLevelTags( ee ) ) {
            TagCommit tc = new TagCommit();
            tc.setGemmaId( a.getId() );
            tc.setCategory( termRef( a.getCategory(), a.getCategoryUri() ) );
            // a.getValue() is the term, on every row that getAnnotations produces. It used to be a composed
            // sentence on factor-value rows, and this loop escaped storing one only because
            // experimentLevelTags filters to objectClass == ExperimentTag and a composed row was always a
            // FactorValue row. That was luck; the read side no longer composes anything.
            tc.setValue( termRef( a.getValue(), a.getValueUri() ) );
            tc.setSupportingEvidence( a.getSupportingEvidence() );
            // Captured so a restore puts the tag back with the code it had. Without it every restored tag comes
            // back as the IC the add path fills in, which would rewrite an IEA row on a restore that was meant
            // to change nothing about it.
            tc.setEvidenceCode( a.getEvidenceCode() );
            tags.getItems().add( tc );
        }
        doc.setTags( tags );

        Section<SampleCharacteristicCommit> sampleChars = new Section<>();
        for ( BioAssay ba : thawed.getBioAssays() ) {
            BioMaterial bm = ba.getSampleUsed();
            if ( bm == null ) continue;
            if ( bm.getId() == null ) continue;
            // Same defect, same fix: `if (gsm == null) continue` dropped every sample characteristic of every
            // sample with no accession out of the snapshot, so a restore could not put them back.
            String gsm = gsmByBmId.get( bm.getId() );
            for ( AnnotationValueObject a : sampleAnnotationVos( bm ) ) {
                SampleCharacteristicCommit scc = new SampleCharacteristicCommit();
                scc.setGemmaId( a.getId() );
                scc.setBioMaterialId( bm.getId() );
                // Kept when there is one, for a human reading the payload; the id is what a restore resolves on.
                scc.setBioassayShortName( gsm );
                scc.setCategory( termRef( a.getCategory(), a.getCategoryUri() ) );
                scc.setValue( termRef( a.getValue(), a.getValueUri() ) );
                scc.setSupportingEvidence( a.getSupportingEvidence() );
                sampleChars.getItems().add( scc );
            }
        }
        doc.setSampleCharacteristics( sampleChars );

        if ( ee.getCurationDetails() != null && ee.getCurationDetails().getCurationNote() != null ) {
            CurationDetailsCommit cd = new CurationDetailsCommit();
            cd.setCurationNote( ee.getCurationDetails().getCurationNote() );
            doc.setCurationDetails( cd );
        }
        return doc;
    }

    /**
     * Turn a captured snapshot into a document that can actually be committed against the dataset as it stands
     * now. Two reconciliations, both of which exist because a snapshot is replayed after something changed:
     * <ol>
     *     <li><b>Vanished ids become creates.</b> An entity whose {@code gemmaId} is gone (an intervening run
     *         deleted and recreated its factor, say) is re-sent under a {@code clientRef}. The content comes
     *         back; the identity does not, and cannot — the row it named no longer exists.</li>
     *     <li><b>Entities absent from the snapshot become deletions.</b> Restoring means "make it look like the
     *         snapshot", and the commit is declared-delete, so anything added since has to be named in
     *         {@code deletedIds} or it would silently survive the restore.</li>
     * </ol>
     * Consequence worth stating plainly to callers: a restore returns the curation's <em>content</em>, not its
     * <em>identity</em>. Recreated factor values get fresh ids, and any analysis that survived the intervening
     * run is cascaded again on the way back.
     */
    /**
     * @param snapshotRecordsSecondPairs see {@link #reconcileSecondPair}
     * @return the identity delta the replay implies, in BOTH eras -- see {@link RestoreIdentityDelta}.
     */
    private RestoreIdentityDelta reconcileSnapshotForRestore( CurationDocument snapshot, ExpressionExperiment ee,
            boolean snapshotRecordsSecondPairs ) {
        ExperimentalDesignValueObject current = expressionExperimentService.getExperimentalDesignValueObject( ee );
        Set<Long> liveFactorIds = new HashSet<>();
        Set<Long> liveFvIds = new HashSet<>();
        Map<Long, StatementValueObject> liveStatements = new HashMap<>();
        if ( current != null ) {
            for ( ExperimentalDesignValueObject.ExperimentalFactorEntry f : nullSafe( current.getExperimentalFactors() ) ) {
                liveFactorIds.add( f.getId() );
                for ( FactorValueBasicValueObject v : nullSafe( f.getValues() ) ) {
                    liveFvIds.add( v.getId() );
                    for ( StatementValueObject s : nullSafe( v.getStatements() ) ) {
                        liveStatements.put( s.getId(), s );
                    }
                }
            }
        }

        Map<String, Long> reidentified = new LinkedHashMap<>();
        List<Long> deleted = new ArrayList<>();
        int seq = 0;
        Set<Long> snapshotFactorIds = new HashSet<>();
        Set<Long> snapshotFvIds = new HashSet<>();
        Set<Long> snapshotStatementIds = new HashSet<>();
        if ( snapshot.getDesign() != null ) {
            for ( FactorCommit fc : nullSafe( snapshot.getDesign().getFactors().getItems() ) ) {
                if ( fc.getGemmaId() != null && liveFactorIds.contains( fc.getGemmaId() ) ) {
                    snapshotFactorIds.add( fc.getGemmaId() );
                } else {
                    Long lost = fc.getGemmaId();
                    String ref = "restore-f-" + ( seq++ );
                    fc.setGemmaId( null );
                    fc.setClientRef( ref );
                    reidentified.put( ref, lost );
                }
                for ( FactorValueCommit fvc : nullSafe( fc.getFactorValues().getItems() ) ) {
                    // a factor value cannot keep its id under a factor that is being recreated
                    if ( fc.getGemmaId() != null && fvc.getGemmaId() != null && liveFvIds.contains( fvc.getGemmaId() ) ) {
                        snapshotFvIds.add( fvc.getGemmaId() );
                    } else {
                        Long lost = fvc.getGemmaId();
                        String ref = "restore-fv-" + ( seq++ );
                        fvc.setGemmaId( null );
                        fvc.setClientRef( ref );
                        reidentified.put( ref, lost );
                    }
                    for ( StatementCommit sc : nullSafe( fvc.getStatements().getItems() ) ) {
                        if ( fvc.getGemmaId() != null && sc.getGemmaId() != null && liveStatements.containsKey( sc.getGemmaId() ) ) {
                            snapshotStatementIds.add( sc.getGemmaId() );
                            reconcileSecondPair( sc, liveStatements.get( sc.getGemmaId() ), snapshotRecordsSecondPairs );
                        } else {
                            Long lost = sc.getGemmaId();
                            String ref = "restore-s-" + ( seq++ );
                            sc.setGemmaId( null );
                            sc.setClientRef( ref );
                            reidentified.put( ref, lost );
                        }
                    }
                    // statements present now but not in the snapshot were added since: drop them
                    if ( fvc.getGemmaId() != null ) {
                        for ( Long liveId : statementIdsOf( current, fvc.getGemmaId() ) ) {
                            if ( !snapshotStatementIds.contains( liveId ) ) {
                                fvc.getStatements().getDeletedIds().add( liveId );
                                deleted.add( liveId );
                            }
                        }
                    }
                }
                // factor values present now but not in the snapshot were added since
                if ( fc.getGemmaId() != null ) {
                    for ( Long liveId : factorValueIdsOf( current, fc.getGemmaId() ) ) {
                        if ( !snapshotFvIds.contains( liveId ) ) {
                            fc.getFactorValues().getDeletedIds().add( liveId );
                            deleted.add( liveId );
                            // and everything that goes with it -- see the cascade note below
                            deleted.addAll( statementIdsOf( current, liveId ) );
                        }
                    }
                }
            }
            for ( Long liveId : liveFactorIds ) {
                if ( !snapshotFactorIds.contains( liveId ) ) {
                    snapshot.getDesign().getFactors().getDeletedIds().add( liveId );
                    deleted.add( liveId );
                    // 🛑 THE CASCADE, NOT JUST THE PARENT. Deleting a factor deletes its factor
                    // values and their statements, and those ids stop resolving too. Naming only the
                    // factor made the list arithmetically consistent with nothing: cab measured a
                    // restore reporting `design.deleted: 4` beside a single id, where the other three
                    // were the factor's values. A consumer keyed on a factor-value id -- which is how
                    // curation findings address them -- would then read "no exposure" and be wrong,
                    // which is worse than the silence this field replaced.
                    // Free: `current` is already loaded, so these are reads of a VO in hand.
                    for ( Long fvId : factorValueIdsOf( current, liveId ) ) {
                        deleted.add( fvId );
                        deleted.addAll( statementIdsOf( current, fvId ) );
                    }
                }
            }
        }

        reconcileIdSection( snapshot.getTags(), currentTagIds( ee ), "restore-t-",
                DatasetsWebService::clearTagDecoration, reidentified, deleted );
        reconcileIdSection( snapshot.getSampleCharacteristics(), currentSampleCharacteristicIds( ee ), "restore-sc-",
                DatasetsWebService::clearSampleCharacteristicDecoration, reidentified, deleted );
        return new RestoreIdentityDelta( reidentified, deleted );
    }

    /**
     * Shared id reconciliation for the two flat, id-addressed sections (tags and sample characteristics):
     * a snapshot id that no longer resolves is re-sent as a create, and a live id the snapshot never mentioned
     * is added to {@code deletedIds}.
     *
     * @param clearDecoration strips the content off an item that keeps its id. A snapshot records content for
     *                        every row, including the ones a restore only has to leave alone; the commit reads
     *                        nothing but the id of such an item and refuses the rest, so the content is dropped
     *                        here — where it is provably not being applied — instead of being sent to be refused.
     */
    private static <T extends EntityRef> void reconcileIdSection( @Nullable Section<T> section, Set<Long> liveIds,
            String clientRefPrefix, Consumer<T> clearDecoration, Map<String, Long> reidentified,
            List<Long> deleted ) {
        if ( section == null ) {
            return;
        }
        int seq = 0;
        Set<Long> kept = new HashSet<>();
        for ( T item : nullSafe( section.getItems() ) ) {
            if ( item.getGemmaId() != null && liveIds.contains( item.getGemmaId() ) ) {
                kept.add( item.getGemmaId() );
                clearDecoration.accept( item );
            } else {
                Long lost = item.getGemmaId();
                String ref = clientRefPrefix + ( seq++ );
                item.setGemmaId( null );
                item.setClientRef( ref );
                // The moment identity is lost, recorded so a DRY RUN can say so. Everything downstream
                // sees only "one item will be created", which reads like a restoration rather than a
                // re-identification; the old id is knowable only here, before the commit runs.
                reidentified.put( ref, lost );
            }
        }
        for ( Long liveId : liveIds ) {
            if ( !kept.contains( liveId ) ) {
                section.getDeletedIds().add( liveId );
                // The LIVE id the restore is about to remove -- a different era from `reidentified`,
                // and the one a ruling made against the CURRENT curation is keyed on.
                deleted.add( liveId );
            }
        }
    }

    /**
     * The experiment's OWN tags — the rows the commit's {@code tags} section writes.
     * <p>
     * {@code getAnnotations} deliberately aggregates three sources: experiment-level tags, experimental-design
     * tags, and sample-level tags. That is right for a reader and wrong for a snapshot: replaying the aggregate
     * through the {@code tags} section would re-create every design and sample annotation a second time as an
     * experiment-level tag. {@code objectClass} is what separates them.
     */
    private List<AnnotationValueObject> experimentLevelTags( ExpressionExperiment ee ) {
        return expressionExperimentService.getAnnotations( ee, true ).stream()
                .filter( a -> "ExperimentTag".equals( a.getObjectClass() ) )
                .collect( Collectors.toList() );
    }

    private Set<Long> currentTagIds( ExpressionExperiment ee ) {
        return experimentLevelTags( ee ).stream()
                .map( AnnotationValueObject::getId )
                .filter( Objects::nonNull )
                .collect( Collectors.toSet() );
    }

    private Set<Long> currentSampleCharacteristicIds( ExpressionExperiment ee ) {
        Set<Long> ids = new HashSet<>();
        for ( BioAssay ba : expressionExperimentService.thawBioAssays( ee ).getBioAssays() ) {
            BioMaterial bm = ba.getSampleUsed();
            if ( bm == null ) continue;
            for ( AnnotationValueObject a : sampleAnnotationVos( bm ) ) {
                if ( a.getId() != null ) {
                    ids.add( a.getId() );
                }
            }
        }
        return ids;
    }

    private static List<Long> factorValueIdsOf( @Nullable ExperimentalDesignValueObject design, Long factorId ) {
        if ( design == null ) return Collections.emptyList();
        return nullSafe( design.getExperimentalFactors() ).stream()
                .filter( f -> factorId.equals( f.getId() ) )
                .flatMap( f -> nullSafe( f.getValues() ).stream() )
                .map( FactorValueBasicValueObject::getId )
                .filter( Objects::nonNull )
                .collect( Collectors.toList() );
    }

    private static List<Long> statementIdsOf( @Nullable ExperimentalDesignValueObject design, Long factorValueId ) {
        if ( design == null ) return Collections.emptyList();
        return nullSafe( design.getExperimentalFactors() ).stream()
                .flatMap( f -> nullSafe( f.getValues() ).stream() )
                .filter( v -> factorValueId.equals( v.getId() ) )
                .flatMap( v -> nullSafe( v.getStatements() ).stream() )
                .map( StatementValueObject::getId )
                .filter( Objects::nonNull )
                .collect( Collectors.toList() );
    }

    @Nullable
    private static OntologyTermRef termRef( @Nullable CharacteristicValueObject c ) {
        return c == null ? null : termRef( c.getCategory(), c.getCategoryUri() );
    }

    @Nullable
    private static OntologyTermRef termRef( @Nullable String label, @Nullable String uri ) {
        if ( label == null && uri == null ) {
            return null;
        }
        OntologyTermRef ref = new OntologyTermRef();
        ref.setLabel( label );
        ref.setUri( uri );
        return ref;
    }

    @Nullable
    private static MeasurementRef snapshotMeasurement( @Nullable MeasurementValueObject m ) {
        if ( m == null || m.getValue() == null ) {
            return null;
        }
        MeasurementRef out = new MeasurementRef();
        out.setValue( m.getValue() );
        out.setUnit( m.getUnit() );
        out.setType( m.getType() );
        out.setRepresentation( m.getRepresentation() );
        return out;
    }

    private SampleIndex buildSampleIndex( ExpressionExperiment ee ) {
        ExpressionExperiment thawed = expressionExperimentService.thawBioAssays( ee );
        Map<String, Long> byName = new HashMap<>();
        Set<Long> ids = new HashSet<>();
        Set<String> ambiguousNames = new HashSet<>();
        for ( BioAssay ba : thawed.getBioAssays() ) {
            BioMaterial bm = ba.getSampleUsed();
            if ( bm == null || bm.getId() == null ) {
                continue;
            }
            // The id set is built from every sample, INDEPENDENT of whether anything names it. A single-cell
            // sub-bioassay has no accession and often no short name, so it appears here and in no name index --
            // which is exactly the sample a client could not previously address at all.
            ids.add( bm.getId() );
            // 🛑 EVERY name key gets the ambiguity check, not just the biomaterial's own name. A name that
            // resolves to two different samples is recorded as AMBIGUOUS and refused at resolution, because
            // first-wins would bind a factor value or a characteristic to an arbitrary one of them and report
            // success -- which no caller can detect afterwards.
            //
            // The accession is the case that makes this necessary rather than theoretical: a single-cell
            // dataset's sub-bioassays all descend from ONE GSM (Paul, 2026-09-05), so on GEO-sourced
            // single-cell data one accession names many samples. Indexing it first-wins would silently pick
            // one sub-bioassay out of fifteen.
            //
            // The biomaterial name is included because it is what GET /datasets/{id}/design reports as
            // bioMaterialName, so a client echoing the identifier it was handed is not refused (uib, GSE7866).
            // All of it is a courtesy: the contract is biomaterialIds.
            if ( ba.getAccession() != null && ba.getAccession().getAccession() != null ) {
                indexName( byName, ambiguousNames, ba.getAccession().getAccession(), bm.getId() );
            }
            indexName( byName, ambiguousNames, ba.getShortName(), bm.getId() );
            indexName( byName, ambiguousNames, bm.getName(), bm.getId() );
        }
        return new SampleIndex( byName, ids, ambiguousNames );
    }

    /**
     * Record one name → sample mapping, marking the name ambiguous if it already points at a different sample.
     * A name already known to be ambiguous stays ambiguous however many more samples carry it.
     */
    private static void indexName( Map<String, Long> byName, Set<String> ambiguousNames, @Nullable String name,
            Long bmId ) {
        if ( name == null ) {
            return;
        }
        Long prior = byName.putIfAbsent( name, bmId );
        if ( prior != null && !prior.equals( bmId ) ) {
            ambiguousNames.add( name );
        }
    }

    /**
     * A dataset's samples, addressable both ways: by any name that identifies one, and by the id every one of
     * them has. Built in a single thaw because both halves are needed on the same request.
     */
    private static final class SampleIndex {
        private final Map<String, Long> byName;
        private final Set<Long> ids;
        private final Set<String> ambiguousNames;

        SampleIndex( Map<String, Long> byName, Set<Long> ids, Set<String> ambiguousNames ) {
            this.byName = byName;
            this.ids = ids;
            this.ambiguousNames = ambiguousNames;
        }

        Map<String, Long> byName() {
            return byName;
        }

        Set<Long> ids() {
            return ids;
        }

        /**
         * Resolve a name to one sample, or refuse. Null when nothing matches; a 400 when the name matches more
         * than one sample, which a first-wins lookup would have answered with an arbitrary one.
         */
        Long resolveName( String name, String section ) {
            if ( ambiguousNames.contains( name ) ) {
                throw new BadRequestException( section + " references sample name '" + name + "', which names"
                        + " more than one sample of this dataset. Names are not unique; send the biomaterial id." );
            }
            return byName.get( name );
        }
    }

    @Nullable
    private static CharacteristicValueObject ontologyToCharacteristic( @Nullable OntologyTermRef t ) {
        if ( t == null || StringUtils.isBlank( t.getLabel() ) ) {
            return null;
        }
        CharacteristicValueObject c = new CharacteristicValueObject();
        c.setCategory( t.getLabel() );
        c.setCategoryUri( t.getUri() );
        c.setValue( t.getLabel() );
        c.setValueUri( t.getUri() );
        return c;
    }

    @Nullable
    private static MeasurementValueObject mapMeasurement( @Nullable MeasurementRef m ) {
        // an absent value is "no change"; an empty one clears the value, leaving the measurement missing
        if ( m == null || m.getValue() == null ) {
            return null;
        }
        MeasurementValueObject mo = new MeasurementValueObject();
        mo.setValue( StringUtils.isBlank( m.getValue() ) ? "" : m.getValue() );
        mo.setUnit( m.getUnit() );
        mo.setType( m.getType() );
        mo.setRepresentation( m.getRepresentation() );
        return mo;
    }

    /**
     * Build a {@link Characteristic} for a new experiment-level tag. A statement-shaped tag (one riding on
     * {@code statements}) becomes a single {@link Statement}; otherwise a plain category/value characteristic.
     *
     * @param location the item's request-body location (e.g. {@code tags[clientRef=t7]}), used to name the
     *                 offending field when a stated evidence code is not a {@link GOEvidenceCode}.
     */
    /**
     * Whether a tag carries at least one predicate paired with a grounded object — the hook a free-text
     * experiment tag needs under {@link TermViolation.Reason#FREE_TEXT_NOT_HOOKED}.
     * <p>
     * Either of the row's two predicate/object pairs will do; a predicate with an ungrounded object is not
     * a hook, because the point is to reach a term. A plain (non-statement) tag has no pairs at all.
     */
    private static boolean hasGroundedHook( Characteristic ch ) {
        if ( !( ch instanceof Statement ) ) {
            return false;
        }
        Statement s = ( Statement ) ch;
        return ( StringUtils.isNotBlank( s.getPredicate() ) && StringUtils.isNotBlank( s.getObjectUri() ) )
                || ( StringUtils.isNotBlank( s.getSecondPredicate() ) && StringUtils.isNotBlank( s.getSecondObjectUri() ) );
    }

    private static Characteristic tagCommitToCharacteristic( TagCommit tc, String location ) {
        List<StatementCommit> statements = tc.getStatements() != null ? nullSafe( tc.getStatements().getItems() ) : Collections.emptyList();
        if ( !statements.isEmpty() ) {
            // 🛑 A Statement row holds exactly TWO predicate/object pairs (Statement.getNumberOfStatements()
            // is 2), so a third has nowhere to go. Refuse it rather than store the first two and drop the
            // rest: a tag that lost a claim is indistinguishable from one that never made it, on the wire
            // and in the render. cab lost six statements across five tags to exactly that silence
            // (2026-08-31) and only found it by reading SECOND_PREDICATE in the database.
            if ( statements.size() > 2 ) {
                throw new BadRequestException( location + ": a tag holds at most two statements, and "
                        + statements.size() + " were supplied. One characteristic row carries two"
                        + " predicate/object pairs about the same subject; a third claim needs its own tag." );
            }
            StatementCommit sc = statements.get( 0 );
            if ( sc.getSubject() == null || StringUtils.isBlank( sc.getSubject().getLabel() ) ) {
                throw new BadRequestException( "A statement tag needs a 'subject'." );
            }
            Statement s = Statement.Factory.newInstance();
            OntologyTermRef cat = sc.getCategory() != null ? sc.getCategory() : tc.getCategory();
            if ( cat != null ) {
                s.setCategory( cat.getLabel() );
                s.setCategoryUri( cat.getUri() );
            }
            s.setSubject( sc.getSubject().getLabel() );
            s.setSubjectUri( sc.getSubject().getUri() );
            if ( sc.getPredicate() != null ) {
                s.setPredicate( sc.getPredicate().getLabel() );
                s.setPredicateUri( sc.getPredicate().getUri() );
            }
            if ( sc.getObject() != null ) {
                s.setObject( sc.getObject().getLabel() );
                s.setObjectUri( sc.getObject().getUri() );
            }
            // The explicit spelling, which a NEW statement has no other way to express. Checked before the
            // two-item form so the two cannot both fill the slot.
            requireWholePairs( sc, location + ".statements[0]" );
            if ( sc.getSecondPredicate() != null || sc.getSecondObject() != null ) {
                if ( statements.size() == 2 ) {
                    throw new BadRequestException( location + ": the first statement carries"
                            + " secondPredicate/secondObject and a second statement item was supplied as well."
                            + " Both spell the row's second pair. Send one or the other." );
                }
                if ( sc.getSecondPredicate() != null ) {
                    s.setSecondPredicate( sc.getSecondPredicate().getLabel() );
                    s.setSecondPredicateUri( sc.getSecondPredicate().getUri() );
                }
                if ( sc.getSecondObject() != null ) {
                    s.setSecondObject( sc.getSecondObject().getLabel() );
                    s.setSecondObjectUri( sc.getSecondObject().getUri() );
                }
            }
            // A second item about the same subject becomes the row's second pair. It was previously read
            // and discarded, which is what made a two-statement tag store one.
            if ( statements.size() == 2 ) {
                StatementCommit sc2 = statements.get( 1 );
                requireWholePairs( sc2, location + ".statements[1]" );
                if ( sc2.getSecondPredicate() != null || sc2.getSecondObject() != null ) {
                    throw new BadRequestException( location + ".statements[1] carries"
                            + " secondPredicate/secondObject. A tag row holds two pairs in total, and this item"
                            + " already IS the second one; a third claim needs its own tag." );
                }
                if ( sc2.getSubject() != null && StringUtils.isNotBlank( sc2.getSubject().getLabel() )
                        && !sc2.getSubject().getLabel().equals( s.getSubject() ) ) {
                    throw new BadRequestException( location + ": both statements on a tag must share the"
                            + " same subject — one row makes two claims about one subject. Got '"
                            + s.getSubject() + "' and '" + sc2.getSubject().getLabel() + "'." );
                }
                if ( sc2.getPredicate() != null ) {
                    s.setSecondPredicate( sc2.getPredicate().getLabel() );
                    s.setSecondPredicateUri( sc2.getPredicate().getUri() );
                }
                if ( sc2.getObject() != null ) {
                    s.setSecondObject( sc2.getObject().getLabel() );
                    s.setSecondObjectUri( sc2.getObject().getUri() );
                }
            }
            // Evidence on the statement wins; the tag-level field is the fallback for a plain tag.
            s.setSupportingEvidence( CharacteristicUtils.serializeSupportingEvidence(
                    sc.getSupportingEvidence() != null ? sc.getSupportingEvidence() : tc.getSupportingEvidence() ) );
            // Same precedence for the evidence code. Left null when neither level states one, which is what
            // hands the row to addCharacteristic's IC default — the code every tag on this route has carried.
            s.setEvidenceCode( parseEvidenceCode(
                    StringUtils.isNotBlank( sc.getEvidenceCode() ) ? sc.getEvidenceCode() : tc.getEvidenceCode(),
                    location + ".evidenceCode" ) );
            return s;
        }
        if ( tc.getValue() == null || StringUtils.isBlank( tc.getValue().getLabel() ) ) {
            throw new BadRequestException( "Each new tag needs a 'value' (or a 'statements' entry)." );
        }
        Characteristic c = Characteristic.Factory.newInstance();
        if ( tc.getCategory() != null ) {
            c.setCategory( tc.getCategory().getLabel() );
            c.setCategoryUri( tc.getCategory().getUri() );
        }
        c.setValue( tc.getValue().getLabel() );
        c.setValueUri( tc.getValue().getUri() );
        c.setSupportingEvidence( CharacteristicUtils.serializeSupportingEvidence( tc.getSupportingEvidence() ) );
        c.setEvidenceCode( parseEvidenceCode( tc.getEvidenceCode(), location + ".evidenceCode" ) );
        return c;
    }

    /**
     * Validate a newly-built characteristic's ontology terms and append any grounding failures to the sink,
     * prefixing each with the item's request-body {@code location} (e.g. {@code tags[clientRef=t7]}). An
     * unverified term (OLS unreachable) is dropped rather than blocking when fail-open is configured.
     */
    private void collectTermViolations( Characteristic c, String location, @Nullable String clientRef,
            List<OntologyTermValidationException.Located> sink, @Nullable List<Canonicalization> canonSink ) {
        collectTermViolations( ontologyTermValidator, ontologyValidationOlsFailClosed, c, location, clientRef, sink, canonSink );
    }

    /**
     * As {@link #collectTermViolations(Characteristic, String, String, List, List)}, with the validator and the
     * OLS fail-closed setting passed in, so the tag write paths that live on {@code AnnotationsWebService} check
     * terms through this method rather than a second copy of it.
     */
    static void collectTermViolations( OntologyTermValidator ontologyTermValidator, boolean ontologyValidationOlsFailClosed,
            Characteristic c, String location, @Nullable String clientRef,
            List<OntologyTermValidationException.Located> sink, @Nullable List<Canonicalization> canonSink ) {
        List<TermCanonicalization> canons = new ArrayList<>();
        for ( TermViolation v : ontologyTermValidator.validateAndCanonicalize( c, canons ) ) {
            if ( v.getReason() == TermViolation.Reason.UNVERIFIED_OLS_UNAVAILABLE && !ontologyValidationOlsFailClosed ) {
                log.warn( "Allowing unverified term at " + location + "." + v.getSlot() + " (OLS unavailable, fail-open)." );
                continue;
            }
            sink.add( new OntologyTermValidationException.Located( location + "." + v.getSlot(), v ) );
        }
        // Echo the accepted near-match / blank-fill rewrites back so the client can update its display. Only the
        // callers whose Characteristic is carried into the commit request pass a canonSink; the design gate
        // validates a throwaway Statement (rejection-only — the rewrite is never persisted) and passes null.
        if ( canonSink != null ) {
            for ( TermCanonicalization tc : canons ) {
                canonSink.add( new Canonicalization( location + "." + tc.getSlot(), clientRef,
                        tc.getSubmittedLabel(), tc.getCanonicalLabel(), tc.getSubmittedUri(), tc.getCanonicalUri() ) );
            }
        }
    }

    /** A stable location fragment for an item: its clientRef when present, else its zero-based index. */
    private static String refOrIndex( @Nullable String clientRef, int index ) {
        return StringUtils.isNotBlank( clientRef ) ? "clientRef=" + clientRef : String.valueOf( index );
    }

    /**
     * Ground-check the ontology terms carried by a design commit: each factor's category and each asserted
     * factor-value statement's subject/predicate/object/category. Throwaway entities are built purely to reuse
     * {@link #collectTermViolations}; only items present in the commit are walked (carry-forward statements
     * re-emitted from the current design are not).
     */
    private void collectDesignTermViolations( DesignCommit dc, List<OntologyTermValidationException.Located> sink ) {
        if ( dc.getFactors() == null ) {
            return;
        }
        int fi = 0;
        for ( FactorCommit fc : nullSafe( dc.getFactors().getItems() ) ) {
            String floc = "design.factors[" + refOrIndex( fc.getClientRef(), fi ) + "]";
            if ( fc.getCategory() != null && StringUtils.isNotBlank( fc.getCategory().getUri() ) ) {
                Characteristic cat = Characteristic.Factory.newInstance();
                cat.setCategory( fc.getCategory().getLabel() );
                cat.setCategoryUri( fc.getCategory().getUri() );
                collectTermViolations( cat, floc, fc.getClientRef(), sink, null );
            }
            int vi = 0;
            for ( FactorValueCommit fvc : nullSafe( fc.getFactorValues() != null ? fc.getFactorValues().getItems() : null ) ) {
                String vloc = floc + ".factorValues[" + refOrIndex( fvc.getClientRef(), vi ) + "]";
                int si = 0;
                for ( StatementCommit sc : nullSafe( fvc.getStatements() != null ? fvc.getStatements().getItems() : null ) ) {
                    Statement s = Statement.Factory.newInstance();
                    if ( sc.getCategory() != null ) {
                        s.setCategory( sc.getCategory().getLabel() );
                        s.setCategoryUri( sc.getCategory().getUri() );
                    }
                    if ( sc.getSubject() != null ) {
                        s.setSubject( sc.getSubject().getLabel() );
                        s.setSubjectUri( sc.getSubject().getUri() );
                    }
                    if ( sc.getPredicate() != null ) {
                        s.setPredicate( sc.getPredicate().getLabel() );
                        s.setPredicateUri( sc.getPredicate().getUri() );
                    }
                    if ( sc.getObject() != null ) {
                        s.setObject( sc.getObject().getLabel() );
                        s.setObjectUri( sc.getObject().getUri() );
                    }
                    collectTermViolations( s, vloc + ".statements[" + refOrIndex( sc.getClientRef(), si ) + "]", sc.getClientRef(), sink, null );
                    si++;
                }
                vi++;
            }
            fi++;
        }
    }

    /** Build a plain category/value {@link Characteristic} for a new per-sample characteristic. */
    private static Characteristic sampleCharacteristicToCharacteristic( SampleCharacteristicCommit sc ) {
        if ( sc.getValue() == null || StringUtils.isBlank( sc.getValue().getLabel() ) ) {
            throw new BadRequestException( "Each new sampleCharacteristics item needs a 'value'." );
        }
        Characteristic c = Characteristic.Factory.newInstance();
        if ( sc.getCategory() != null ) {
            c.setCategory( sc.getCategory().getLabel() );
            c.setCategoryUri( sc.getCategory().getUri() );
        }
        c.setValue( sc.getValue().getLabel() );
        c.setValueUri( sc.getValue().getUri() );
        c.setSupportingEvidence( CharacteristicUtils.serializeSupportingEvidence( sc.getSupportingEvidence() ) );
        return c;
    }

    private static List<ExperimentalDesignValueObject.BioMaterialFactorValueAssignment> buildAssignmentList(
            Map<Long, Set<Long>> bmToFvIds, Map<Long, String> bmNames ) {
        List<ExperimentalDesignValueObject.BioMaterialFactorValueAssignment> out = new ArrayList<>();
        for ( Map.Entry<Long, Set<Long>> e : bmToFvIds.entrySet() ) {
            List<Long> fvIds = new ArrayList<>( e.getValue() );
            Collections.sort( fvIds );
            out.add( new ExperimentalDesignValueObject.BioMaterialFactorValueAssignment( e.getKey(), bmNames.get( e.getKey() ), fvIds ) );
        }
        return out;
    }

    private static String summarizeDesignBlockers( DesignPreflightReport report ) {
        return report.getBlockers().stream()
                .map( b -> b.getType() + ( b.getMessage() != null ? " (" + b.getMessage() + ")" : "" ) )
                .collect( Collectors.joining( "; " ) );
    }

    /**
     * Human-readable summary of the consequences a caller is being asked to consent to, for the 409 body. Names
     * each cause separately rather than collapsing them into a count, because "would delete 2 analyses" and
     * "would strand 1 subset" call for different curator judgment — and the stranded subset is the one that
     * survives the change still looking valid.
     */
    private static String summarizeDesignConsequences( DesignPreflightReport report ) {
        List<String> parts = new ArrayList<>();
        int analyses = report.getDifferentialExpressionAnalysesToDelete().size();
        if ( analyses > 0 ) {
            parts.add( "delete " + analyses + " differential-expression analysis/analyses" );
        }
        int subsets = report.getSubsetsWithStaleAnchor().size();
        if ( subsets > 0 ) {
            parts.add( "leave " + subsets + " subset(s) anchored on factor values that would no longer exist ("
                    + report.getSubsetsWithStaleAnchor().stream()
                    .map( s -> s.getName() != null ? s.getName() : String.valueOf( s.getId() ) )
                    .collect( Collectors.joining( ", " ) ) + ")" );
        }
        return "This design change would " + String.join( " and ", parts );
    }

    private static <X> List<X> nullSafe( @Nullable List<X> l ) {
        return l != null ? l : Collections.emptyList();
    }

    /**
     * The identity consequences of replaying a snapshot, in the two eras a caller may have keyed on.
     *
     * <p>🛑 They are DIFFERENT ERAS and a consumer usually needs both. {@code reidentified} names ids as
     * the SNAPSHOT recorded them — already gone, and what a ruling made BEFORE the intervening edit is
     * keyed on. {@code deleted} names ids that are live RIGHT NOW and that the restore will remove — what
     * a ruling made AFTER that edit is keyed on, which is the commoner case when findings are generated
     * against current curation.</p>
     */
    private static final class RestoreIdentityDelta {
        private final Map<String, Long> reidentified;
        private final List<Long> deleted;

        private RestoreIdentityDelta( Map<String, Long> reidentified, List<Long> deleted ) {
            this.reidentified = reidentified;
            this.deleted = deleted;
        }
    }

    /** The server's reply — mirrors CAB's {@code CurationCommitReport}. */
    public static class CurationCommitReport {
        private final boolean applied;
        private final Map<String, Long> idMap;
        private final Map<String, CurationSectionChange> changes;
        private final List<Long> auditEventIds;
        private final List<Canonicalization> canonicalizations;
        /**
         * The {@code COMMIT} AnnotationSet minted for this commit's run, or null when no run was named.
         * Null on a preflight too: a dry run writes nothing, so there is no row to point at.
         */
        @Nullable
        private final Long commitAnnotationSetId;
        /**
         * The {@code SNAPSHOT} AnnotationSet holding the curation this commit displaced — the id to hand
         * {@code POST /datasets/{id}/annotation-sets/{setId}/restore} to undo it. Null when the commit changed
         * nothing, and on a preflight, because neither displaced anything.
         */
        @Nullable
        private final Long snapshotAnnotationSetId;
        /**
         * The dataset's {@code lastUpdated} as of this call — send it back as {@code baseline.lastModified} on
         * the next commit. Without it a client that commits twice has to re-read the dataset in between purely to
         * learn the token, and one that doesn't gets a 409 it caused itself. Present on a preflight too, where it
         * is simply the current token (a dry run moves nothing).
         */
        @Nullable
        private final Date newBaseline;
        /**
         * {@code clientRef -> the gemmaId THE SNAPSHOT RECORDED} for content the restore must recreate because
         * that id no longer resolves. Empty on an id-stable replay and on an ordinary commit.
         * <p>
         * 🛑 This is a SNAPSHOT-ERA id and is already gone; it is not the id the restore is about to delete --
         * see {@link #getDeletedIdentities()} for that. It answers "a ruling made before the intervening edit
         * was keyed on this". Pair it with {@link #getIdMap()} on an APPLIED restore to read
         * snapshot id -> new id.
         * <p>
         * Distinguishing this from the section tallies is the point: they report such an entity as
         * {@code created}, which reads like a restoration rather than a re-identification.
         */
        private Map<String, Long> reidentified = Collections.emptyMap();
        /**
         * The LIVE gemmaIds this restore will DELETE -- the entities present now that the snapshot has no
         * counterpart for. Empty on an ordinary commit.
         * <p>
         * 🛑 The other era, and usually the one that matters more: a curator rules on the CURRENT curation, so
         * a finding's target carries the id that is live now, and that is precisely what a restore removes.
         * {@code changes.<section>.deleted} counts these and does not name them. Union this with
         * {@link #getReidentified()} to enumerate every id that will stop resolving, BEFORE applying.
         */
        private List<Long> deletedIdentities = Collections.emptyList();
        /**
         * The design section's preflight — what a real PUT of this design WOULD do, including the
         * differential-expression cascade and any subset left anchored on deleted factor values.
         * <p>
         * 🛑 This is the field the force gate is decided on. A dry run deliberately does not 409, so
         * {@code requiresForce} here is the only way a preflight can tell a caller that the commit will be
         * refused without a sign-off. Before it was carried, the report was computed on every curation
         * preflight and discarded: cab preflighted GSE19804 clean and had the PUT refused
         * {@code 409 REQUIRES_FORCE} immediately after, because the change would delete DEA 432031 — which
         * this report had already named and could not say.
         * <p>
         * 🛑 <b>Null means the commit carried no design section</b>, not "no consequences". An empty report
         * would assert that the question was asked and came back clean. Nothing computes it for a
         * tags-only commit, so nothing may claim it.
         * <p>
         * It is the same object {@code POST /datasets/{id}/designPreflight} serves — but computed against the
         * delta MERGED onto the current design ({@code mapDesignCommit}), which is what that endpoint cannot
         * do: it diffs its body as the complete new design, so handing it a curation delta reports every
         * untouched factor as a deletion. For a delta caller this is the only accurate answer available.
         */
        @Nullable
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "What a real PUT of this commit's design section would do — factors and factor values "
                + "created/updated/deleted, the differential-expression analyses it would cascade-delete, subsets it "
                + "would leave anchored on deleted factor values, and `requiresForce`. Null when the commit carried "
                + "no design section, which is not the same as no consequences. On a preflight this is how you learn "
                + "the commit needs a sign-off, since a dry run never 409s.")
        private DesignPreflightReport designReport;
        private final String error;

        private CurationCommitReport( boolean applied, Map<String, CurationSectionChange> changes,
                Map<String, Long> idMap, List<Long> auditEventIds, List<Canonicalization> canonicalizations,
                @Nullable Long commitAnnotationSetId, @Nullable Long snapshotAnnotationSetId,
                @Nullable Date newBaseline ) {
            this.applied = applied;
            this.idMap = idMap;
            this.changes = changes;
            this.auditEventIds = auditEventIds;
            this.canonicalizations = canonicalizations;
            this.commitAnnotationSetId = commitAnnotationSetId;
            this.snapshotAnnotationSetId = snapshotAnnotationSetId;
            this.newBaseline = newBaseline;
            this.error = "";
        }

        static CurationCommitReport from( CurationCommitResult r, CurationCommitRequest req, boolean applied,
                List<Canonicalization> canonicalizations ) {
            Map<String, CurationSectionChange> changes = new LinkedHashMap<>();
            if ( req.isBasicsPresent() ) {
                changes.put( "basics", r.isBasicsChanged()
                        ? new CurationSectionChange( 0, 1, 0, 0 )
                        : new CurationSectionChange( 0, 0, 0, 1 ) );
            }
            if ( req.isPublicationsPresent() ) {
                changes.put( "publications", new CurationSectionChange(
                        r.getPublicationsCreated(), 0, r.getPublicationsDeleted(), r.getPublicationsUnchanged() ) );
            }
            if ( req.isDesignPresent() ) {
                changes.put( "design", new CurationSectionChange(
                        r.getDesignCreated(), r.getDesignUpdated(), r.getDesignDeleted(), r.getDesignUnchanged() ) );
            }
            if ( req.isTagsPresent() ) {
                changes.put( "tags", new CurationSectionChange(
                        r.getTagsCreated(), 0, r.getTagsDeleted(), r.getTagsUnchanged() ) );
            }
            if ( req.isSampleCharsPresent() ) {
                changes.put( "sampleCharacteristics", new CurationSectionChange(
                        r.getSampleCharsCreated(), 0, r.getSampleCharsDeleted(), r.getSampleCharsUnchanged() ) );
            }
            if ( req.isCurationDetailsPresent() ) {
                changes.put( "curationDetails", r.isCurationNoteChanged()
                        ? new CurationSectionChange( 0, 1, 0, 0 )
                        : new CurationSectionChange( 0, 0, 0, 1 ) );
            }
            // Merge every section's clientRef → newId map. auditEventIds carries the design events (advisory).
            Map<String, Long> idMap = new LinkedHashMap<>();
            if ( r.getDesignIdMap() != null ) idMap.putAll( r.getDesignIdMap() );
            if ( r.getTagsIdMap() != null ) idMap.putAll( r.getTagsIdMap() );
            if ( r.getSampleCharsIdMap() != null ) idMap.putAll( r.getSampleCharsIdMap() );
            List<Long> auditEventIds = r.getDesignAuditEventIds() != null ? r.getDesignAuditEventIds() : Collections.emptyList();
            return new CurationCommitReport( applied, changes, idMap, auditEventIds, canonicalizations,
                    r.getCommitAnnotationSetId(), r.getSnapshotAnnotationSetId(), r.getNewLastUpdated() );
        }

        public boolean isApplied() { return applied; }
        @Nullable
        public Long getCommitAnnotationSetId() { return commitAnnotationSetId; }
        @Nullable
        public Long getSnapshotAnnotationSetId() { return snapshotAnnotationSetId; }
        @Nullable
        public Date getNewBaseline() { return newBaseline; }
        public Map<String, Long> getIdMap() { return idMap; }
        public Map<String, Long> getReidentified() { return reidentified; }
        public List<Long> getDeletedIdentities() { return deletedIdentities; }
        void setIdentityDelta( @Nullable Map<String, Long> reidentified, @Nullable List<Long> deleted ) {
            this.reidentified = reidentified != null ? reidentified : Collections.emptyMap();
            this.deletedIdentities = deleted != null ? deleted : Collections.emptyList();
        }
        @Nullable
        public DesignPreflightReport getDesignReport() { return designReport; }
        void setDesignReport( @Nullable DesignPreflightReport designReport ) { this.designReport = designReport; }
        public Map<String, CurationSectionChange> getChanges() { return changes; }
        public List<Long> getAuditEventIds() { return auditEventIds; }
        public List<Canonicalization> getCanonicalizations() { return canonicalizations; }
        public String getError() { return error; }
    }

    public static class CurationSectionChange {
        private final int created;
        private final int updated;
        private final int deleted;
        private final int unchanged;

        CurationSectionChange( int created, int updated, int deleted, int unchanged ) {
            this.created = created;
            this.updated = updated;
            this.deleted = deleted;
            this.unchanged = unchanged;
        }

        public int getCreated() { return created; }
        public int getUpdated() { return updated; }
        public int getDeleted() { return deleted; }
        public int getUnchanged() { return unchanged; }
    }

    /**
     * One accepted rewrite the grounding gate applied to a persisted annotation — a case/whitespace-only
     * near-match canonicalized to the term's label, a blank label filled in from its URI, and/or a known
     * Gemma-ontology term (e.g. {@code TGEMO_*}) whose URI was normalized onto the canonical Gemma base. Not a
     * rejection — the slot passed — but the stored value differs from what was submitted, so the client can
     * silently update the chip to {@code canonicalLabel} (and knows its {@code submittedUri} was off-base — a
     * signal for tracking down which writer emitted the wrong base). A field pair being equal means that
     * dimension was unchanged. Only tags + sampleCharacteristics are reported (the design-section gate is
     * rejection-only and never persists its rewrite).
     */
    public static class Canonicalization {
        private final String location;
        @Nullable
        private final String clientRef;
        @Nullable
        private final String submittedLabel;
        private final String canonicalLabel;
        private final String submittedUri;
        private final String canonicalUri;

        Canonicalization( String location, @Nullable String clientRef, @Nullable String submittedLabel, String canonicalLabel, String submittedUri, String canonicalUri ) {
            this.location = location;
            this.clientRef = clientRef;
            this.submittedLabel = submittedLabel;
            this.canonicalLabel = canonicalLabel;
            this.submittedUri = submittedUri;
            this.canonicalUri = canonicalUri;
        }

        /** Request-body path to the rewritten slot, e.g. {@code tags[clientRef=t7].value}. */
        public String getLocation() { return location; }
        /** The item's {@code clientRef}, so the client can map the rewrite back to its chip without parsing. */
        @Nullable
        public String getClientRef() { return clientRef; }
        /** The label as submitted; {@code null} when a URI arrived with no label and one was filled in. */
        @Nullable
        public String getSubmittedLabel() { return submittedLabel; }
        /** The canonical label now stored — display this (equals {@code submittedLabel} when only the URI changed). */
        public String getCanonicalLabel() { return canonicalLabel; }
        /** The URI as submitted (off-base when it differs from {@code canonicalUri}). */
        public String getSubmittedUri() { return submittedUri; }
        /** The URI now stored (equals {@code submittedUri} when only the label changed). */
        public String getCanonicalUri() { return canonicalUri; }
    }

    /**
     * Ticket-layer back-end for the legacy {@code troubled} / {@code needsAttention} flips.
     * Opens a ticket of {@code openType} (when {@code on=true} and no matching open ticket exists),
     * or transitions every open ticket whose type is in {@code resolveTypes} to
     * {@link TicketState#RESOLVED} (when {@code on=false}).
     *
     * @param note         optional human note supplied on the legacy request; used as ticket title
     *                     on open and as transition reason on resolve.
     * @param defaultTitle fallback ticket title when {@code note} is blank.
     */
    private void applyFlagViaTickets( ExpressionExperiment ee, boolean on, TicketType openType,
            Set<TicketType> resolveTypes, @Nullable String note, String defaultTitle ) {
        User actor = userManager.getCurrentUser();
        if ( actor == null ) {
            // @PreAuthorize on the endpoint already gates anonymous callers — this is a defensive guard
            // for the edge case where SecurityContext returns a non-User principal.
            throw new BadRequestException( "No authenticated user resolved." );
        }
        if ( on ) {
            // No-op if a matching open ticket already exists (prevents duplicate opens on idempotent
            // re-flips). The shim's needsAttention/troubled read should already be false here, but the
            // explicit guard keeps behaviour sane if the ticket layer is mid-state.
            List<Ticket> existing = ticketService.findOpenForTarget( TicketTargetType.EXPRESSION_EXPERIMENT, ee.getId() );
            for ( Ticket t : existing ) {
                if ( t.getType() == openType ) {
                    ticketService.syncCurationFlags( TicketTargetType.EXPRESSION_EXPERIMENT, ee.getId(), openType,
                            false, note );
                    return;
                }
            }
            String title = ( note != null && !note.trim().isEmpty() ) ? note.trim() : defaultTitle;
            ticketService.openTicket( actor, openType, title,
                    Collections.singleton( TicketTarget.Factory.newInstance(
                            TicketTargetType.EXPRESSION_EXPERIMENT, ee.getId() ) ) );
        } else {
            for ( Ticket t : ticketService.findOpenForTarget( TicketTargetType.EXPRESSION_EXPERIMENT, ee.getId() ) ) {
                if ( resolveTypes.contains( t.getType() ) && t.getState() != TicketState.RESOLVED
                        && t.getState() != TicketState.CANCELLED ) {
                    ticketService.transition( t, TicketState.RESOLVED, actor, note );
                }
            }
            ticketService.syncCurationFlags( TicketTargetType.EXPRESSION_EXPERIMENT, ee.getId(), openType,
                    true, note );
        }
    }

    /**
     * Request body for {@link #updateDatasetPermissions}. Each field is optional; only provided fields are updated.
     */
    public static class PermissionsUpdateRequest {
        @Nullable
        private Boolean isPublic;

        @Nullable
        public Boolean getIsPublic() {
            return isPublic;
        }

        public void setIsPublic( @Nullable Boolean isPublic ) {
            this.isPublic = isPublic;
        }
    }

    /**
     * Lightweight view of a dataset's sharing state, returned by the permissions endpoint.
     */
    public static class DatasetPermissionsValueObject {
        private final boolean isPublic;
        private final boolean isShared;

        public DatasetPermissionsValueObject( boolean isPublic, boolean isShared ) {
            this.isPublic = isPublic;
            this.isShared = isShared;
        }

        public boolean getIsPublic() {
            return isPublic;
        }

        public boolean getIsShared() {
            return isShared;
        }
    }

    @PUT
    @Path("/{dataset}/permissions")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Update the sharing permissions of a dataset",
            description = "Toggle whether a dataset is publicly readable. The `isPublic` field is optional; if omitted, "
                    + "no change is made and the current state is returned.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's permissions after the change.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<DatasetPermissionsValueObject> updateDatasetPermissions(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable PermissionsUpdateRequest body
    ) {
        if ( body == null ) {
            throw new BadRequestException( "A request body is required." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( body.getIsPublic() != null ) {
            if ( body.getIsPublic() ) {
                if ( !securityService.isPublic( ee ) ) {
                    // MakePublicEvent is recorded by SecurityServiceImpl.makePublic, which is the only place
                    // the ACL flips; recording it again here would put two events on the trail per publish.
                    securityService.makePublic( ee );
                }
            } else {
                if ( securityService.isPublic( ee ) ) {
                    securityService.makePrivate( ee );
                    auditTrailService.addUpdateEvent( ee,
                            ubic.gemma.model.common.auditAndSecurity.eventType.MakePrivateEvent.class,
                            "Made private via REST (PUT permissions)" );
                }
            }
        }
        return respond( new DatasetPermissionsValueObject( securityService.isPublic( ee ), securityService.isShared( ee ) ) );
    }

    /**
     * Retrieve the current sharing state of a dataset.
     * <p>
     * Curation-UI helper: the experiment-page sharing widget needs to read the current public/shared state
     * without performing an update. Same response shape as {@link #updateDatasetPermissions}.
     */
    @GET
    @Path("/{dataset}/permissions")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Retrieve the sharing permissions of a dataset",
            description = "Returns whether the dataset is publicly readable and whether it has been shared with any user groups.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's sharing permissions.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<DatasetPermissionsValueObject> getDatasetPermissions(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        return respond( new DatasetPermissionsValueObject( securityService.isPublic( ee ), securityService.isShared( ee ) ) );
    }

    /**
     * Curation-UI workflow-step endpoint: raw ACL flip to make a dataset publicly readable. Distinct from
     * {@code POST /publish} (which is a curator-state-machine transition that ALSO calls this under the hood).
     * Idempotent — re-running on an already-public dataset is a no-op.
     */
    @POST
    @Path("/{dataset}/makePublic")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Make a dataset publicly readable",
            description = "Performs the raw ACL flip to grant `IS_AUTHENTICATED_ANONYMOUSLY` read on the dataset. "
                    + "Idempotent. See `POST /datasets/{id}/publish` for the curator-workflow transition that also "
                    + "captures a reviewer.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's permissions after it was made public.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<DatasetPermissionsValueObject> makeDatasetPublic(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( !securityService.isPublic( ee ) ) {
            // See updateDatasetPermissions: the event comes from SecurityServiceImpl.makePublic.
            securityService.makePublic( ee );
        }
        return respond( new DatasetPermissionsValueObject( securityService.isPublic( ee ), securityService.isShared( ee ) ) );
    }

    /**
     * Curation-UI workflow-step endpoint: raw ACL flip to make a dataset private. Idempotent.
     */
    @POST
    @Path("/{dataset}/makePrivate")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Make a dataset private",
            description = "Removes the `IS_AUTHENTICATED_ANONYMOUSLY` read ACE from the dataset. Idempotent.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's permissions after it was made private.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<DatasetPermissionsValueObject> makeDatasetPrivate(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( securityService.isPublic( ee ) ) {
            securityService.makePrivate( ee );
            auditTrailService.addUpdateEvent( ee,
                    ubic.gemma.model.common.auditAndSecurity.eventType.MakePrivateEvent.class,
                    "Made private via REST (POST makePrivate)" );
        }
        return respond( new DatasetPermissionsValueObject( securityService.isPublic( ee ), securityService.isShared( ee ) ) );
    }

    /**
     * Curation-UI workflow-step endpoint: curator-state-machine transition that publishes a dataset under a named
     * reviewer. Distinct from {@code POST /makePublic}: this endpoint ALSO records the reviewer as a
     * {@link ubic.gemma.model.common.auditAndSecurity.eventType.DatasetPublishedEvent} audit event (with the
     * reviewer encoded in the note), and is idempotent on already-published datasets (audit-only emission then).
     */
    @POST
    @Path("/{dataset}/publish")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Publish a dataset (curator-workflow transition; records reviewer)",
            description = "Curator-workflow endpoint distinct from `/makePublic`. Records the reviewer as an audit "
                    + "event and (if the dataset is not already public) performs the ACL flip. The `reviewer` query "
                    + "parameter is required.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's permissions after publication.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The `reviewer` query parameter is missing or blank.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<DatasetPermissionsValueObject> publishDataset(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Records who reviewed the dataset before it was published.") @QueryParam("reviewer") @Nullable String reviewer
    ) {
        if ( reviewer == null || reviewer.trim().isEmpty() ) {
            throw new BadRequestException( "The `reviewer` query parameter is required." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        boolean alreadyPublic = securityService.isPublic( ee );
        if ( !alreadyPublic ) {
            securityService.makePublic( ee );
        }
        String note = alreadyPublic
                ? "Re-published by reviewer: " + reviewer.trim() + " (dataset was already public)"
                : "Published by reviewer: " + reviewer.trim();
        auditTrailService.addUpdateEvent( ee,
                ubic.gemma.model.common.auditAndSecurity.eventType.DatasetPublishedEvent.class, note );
        return respond( new DatasetPermissionsValueObject( securityService.isPublic( ee ), securityService.isShared( ee ) ) );
    }

    /**
     * Curation-UI compatibility alias for {@link #getDatasetPermissions}. The UI's dataset-page sharing widget
     * calls {@code GET /datasets/{id}/visibility}; the canonical gemma-rest endpoint lives at
     * {@code /datasets/{id}/permissions}. Hidden from the OpenAPI spec to avoid duplicating the canonical entry.
     */
    @GET
    @Path("/{dataset}/visibility")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Retrieve the sharing permissions of a dataset (alias of /permissions)", hidden = true,
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's sharing permissions.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<DatasetPermissionsValueObject> getDatasetVisibility(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        return getDatasetPermissions( datasetArg );
    }

    /**
     * Curation-UI compatibility alias for {@link #getDatasetPipelineStatus}: the UI uses the flatter, hyphenated
     * path {@code /datasets/{id}/pipeline-status}; the canonical handler lives at {@code /pipelineStatus}.
     */
    @GET
    @Path("/{dataset}/pipeline-status")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the per-step pipeline status of a dataset (alias of /pipelineStatus)", hidden = true,
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's per-step pipeline status.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<PipelineStatusValueObject> getDatasetPipelineStatusAlias(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        return getDatasetPipelineStatus( datasetArg );
    }

    /**
     * Step descriptor backing {@link #getDatasetPipelineStatus}: the JSON {@code step} key plus the success-event
     * and (optional) failed-event classes whose latest occurrences determine the step's state.
     */
    /**
     * What makes a completed pipeline step stale: the design changed under it, or the analyzed sample set did.
     * Flagging an outlier no longer reprocesses the dataset on the spot (see OutlierFlaggingServiceImpl), so
     * this is what says the result is owed a re-run.
     */
    private static final Set<Class<? extends AuditEventType>> INVALIDATING_EVENTS =
            Collections.unmodifiableSet( new LinkedHashSet<>( Arrays.asList( DesignChangeEvent.class, SampleRemovalEvent.class ) ) );

    private static final class PipelineStepDescriptor {
        final String stepKey;
        final Class<? extends AuditEventType> successType;
        @Nullable
        final Class<? extends AuditEventType> failedType;
        /**
         * The events that invalidate this step's output, making a successful run that predates one of them
         * {@code stale}.
         * <p>
         * Two things invalidate a computed result: the experimental design changing under it
         * ({@code DesignChangeEvent}, emitted only for a real change -- the no-op branch suppresses it) and the
         * analyzed sample set changing ({@code SampleRemovalEvent}, from flagging or unflagging an outlier).
         * Every step but {@code batchInfo} is computed from the samples and the design, so every step but
         * {@code batchInfo} carries both. {@code batchInfo} comes from scan dates and file headers, which
         * neither touches.
         */
        final Set<Class<? extends AuditEventType>> invalidatedBy;

        PipelineStepDescriptor( String stepKey, Class<? extends AuditEventType> successType,
                @Nullable Class<? extends AuditEventType> failedType ) {
            this( stepKey, successType, failedType, INVALIDATING_EVENTS );
        }

        PipelineStepDescriptor( String stepKey, Class<? extends AuditEventType> successType,
                @Nullable Class<? extends AuditEventType> failedType,
                Set<Class<? extends AuditEventType>> invalidatedBy ) {
            this.stepKey = stepKey;
            this.successType = successType;
            this.failedType = failedType;
            this.invalidatedBy = invalidatedBy;
        }
    }

    // BatchInformationEvent (the abstract parent) covers Fetching/FailedFetching/Missing in one query, so no
    // separate failed class is needed for batchInfo.
    private static final List<PipelineStepDescriptor> PIPELINE_STEPS = Arrays.asList(
            new PipelineStepDescriptor( "batchInfo", BatchInformationEvent.class, null, Collections.emptySet() ),
            new PipelineStepDescriptor( "preprocess", ProcessedVectorComputationEvent.class, FailedProcessedVectorComputationEvent.class ),
            new PipelineStepDescriptor( "batchCorrection", BatchCorrectionEvent.class, null ),
            new PipelineStepDescriptor( "pca", PCAAnalysisEvent.class, FailedPCAAnalysisEvent.class ),
            new PipelineStepDescriptor( "sampleCorrelation", SampleCorrelationAnalysisEvent.class, FailedSampleCorrelationAnalysisEvent.class ),
            new PipelineStepDescriptor( "meanVariance", MeanVarianceUpdateEvent.class, FailedMeanVarianceUpdateEvent.class ),
            new PipelineStepDescriptor( "dea", DifferentialExpressionAnalysisEvent.class, FailedDifferentialExpressionAnalysisEvent.class ),
            new PipelineStepDescriptor( "coexpression", LinkAnalysisEvent.class, FailedLinkAnalysisEvent.class ),
            new PipelineStepDescriptor( "missingValue", MissingValueAnalysisEvent.class, FailedMissingValueAnalysisEvent.class )
    );

    @GET
    @Path("/{dataset}/pipelineStatus")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the per-step pipeline status of a dataset",
            description = "Returns a snapshot of each preprocessing/analysis step (`batchInfo`, `preprocess`, "
                    + "`batchCorrection`, `pca`, `sampleCorrelation`, `meanVariance`, `dea`, `coexpression`, "
                    + "`missingValue`) with its last-run date, audit-event class name, and "
                    + "state (`ok`, `failed`, `notRun`, `notApplicable`, or `stale`). `stale` means the step ran "
                    + "successfully and its input has changed since, so the result survives but no longer describes "
                    + "what it was computed from. Two things invalidate a step: the experimental design changing, "
                    + "and the analyzed sample set changing (an outlier flagged or unflagged). Every step except "
                    + "`batchInfo` can report it — `batchInfo` comes from scan dates and file headers, which neither "
                    + "touches. 🛑 Flagging an outlier does NOT reprocess the dataset; `stale` is how you find the "
                    + "work that is owed. `lastUpdate` answers \"what changed here "
                    + "recently\" in one short label (`Updated from GEO`, `Differential expression analysis performed`, "
                    + "…) with the event's date and performer; the label comes from the audit-event type, never from "
                    + "curator notes, and `lastUpdate.eventType` is the stable half to key logic off. The "
                    + "`curationNote` field is admin-only.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's per-step pipeline status.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<PipelineStatusValueObject> getDatasetPipelineStatus(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        CurationDetails cd = ee.getCurationDetails();

        // Skip ExpressionExperimentReportService.generateSummary(id) entirely. That call
        // is the heavyweight ~30-join SELECT on INVESTIGATION/DATABASE_ENTRY/EXPERIMENTAL_DESIGN/
        // CURATION_DETAILS/AUDIT_EVENT*3/AUDIT_EVENT_TYPE*3/GEEQ + ACL subselects + a getStats
        // fan-out. It dominated the cold cost of /pipelineStatus (~10-14s against prod gemd
        // through a tunnel). pipelineStatus only needs five fields out of the resulting VO;
        // each can be computed from cheap, targeted queries.

        // hasDifferentialExpressionAnalysis: one fast WHERE id IN (?) lookup on
        // ANALYSIS.EXPERIMENT_FK rather than a separate cached-set materialization.
        boolean hasDea = !differentialExpressionAnalysisService
                .getExperimentsWithAnalysis( Collections.singleton( ee.getId() ), true ).isEmpty();

        // hasCoexpressionAnalysis: the coexpression subsystem was removed in Phase 1c. The
        // VO field was kept for API compatibility but is always false (see
        // ExpressionExperimentDaoImpl.populateAnalysisInformation javadoc).
        boolean hasCoex = false;

        // Collect every audit-event type the pipeline-step loop + GEEQ block need and ask for
        // them in one call. That call is NOT one query: AuditEventServiceImpl.getLastEvents
        // loops the types and issues one query PER TYPE — 18 of them here (9 step success types,
        // 7 step failure types, GEEQ, DesignChange). It batches over DATASETS, not over types,
        // so on this single-dataset path the query count matches the 18 individual
        // getLastEvent(ee, type) calls it replaced; what it buys here is the nested map.
        Set<Class<? extends AuditEventType>> auditTypes = pipelineAuditEventTypes();
        Map<Class<? extends AuditEventType>, Map<ExpressionExperiment, AuditEvent>> auditEventsByType =
                auditEventService.getLastEvents( Collections.singleton( ee ), auditTypes );

        boolean missingValueApplicable = hasTwoColorOrDualModePlatform( ee );
        List<PipelineStatusValueObject.PipelineStepValueObject> steps = new ArrayList<>( PIPELINE_STEPS.size() );
        for ( PipelineStepDescriptor desc : PIPELINE_STEPS ) {
            boolean applicable = !"missingValue".equals( desc.stepKey ) || missingValueApplicable;
            steps.add( buildPipelineStep( ee, desc, applicable, auditEventsByType ) );
        }

        PipelineStatusValueObject result = new PipelineStatusValueObject();
        result.setExperimentId( ee.getId() );
        result.setSteps( steps );
        result.setHasBatchInformation( expressionExperimentBatchInformationService.checkHasBatchInfo( ee ) );
        result.setHasDifferentialExpressionAnalysis( hasDea );
        result.setHasCoexpressionAnalysis( hasCoex );
        result.setTroubled( cd.getTroubled() );
        // troubleDetails was sourced from ExpressionExperimentDetailsValueObject.getTroubleDetails(),
        // which concatenated the EE's own trouble note with each troubled ArrayDesign's
        // trouble details. Reconstructing the full string would re-introduce the array-design
        // fetch cost. For pipelineStatus (a status-strip endpoint), empty string when not
        // troubled is the common case; when troubled, surface the EE's CurationDetails note
        // and leave per-AD enrichment to dedicated endpoints that already load the array
        // designs.
        result.setTroubleDetails( cd.getTroubled() && cd.getCurationNote() != null ? cd.getCurationNote() : "" );
        result.setNeedsAttention( cd.getNeedsAttention() );
        applyTriage( result, annotationSetTriageService
                .effectiveForInvestigationIds( Collections.singleton( ee.getId() ) ).get( ee.getId() ) );
        if ( SecurityUtil.isUserAdmin() ) {
            result.setCurationNote( cd.getCurationNote() );
        }
        result.setIsPublic( securityService.isPublic( ee ) );
        result.setLastUpdate( resolveUpdateSummaries( Collections.singleton( ee ) ).get( ee.getId() ) );

        // Hydrate GEEQ via geeqService rather than touching ee.getGeeq() directly: the
        // GEEQ field on ExpressionExperiment is lazy, and the @Transactional that loaded
        // ee has already ended by the time this handler runs, so accessing it here would
        // throw LazyInitializationException ("no session"). The proxy still exposes its
        // ID without initialization, which we use to fetch the VO inside geeqService's
        // own transaction.
        Geeq geeqProxy = ee.getGeeq();
        GeeqValueObject geeq = geeqProxy != null && geeqProxy.getId() != null
                ? geeqService.loadValueObjectById( geeqProxy.getId() )
                : null;
        if ( geeq != null ) {
            AuditEvent geeqEvent = lookupAuditEvent( auditEventsByType, GeeqEvent.class, ee );
            if ( geeqEvent != null ) {
                geeq.setLastComputed( geeqEvent.getDate() );
            }
        }
        result.setGeeq( geeq );

        return respond( result );
    }

    /**
     * Copy an effective triage ruling onto a status VO. Absent ruling leaves both fields null,
     * which is how a caller tells "nothing triaged" from "triaged Fine".
     */
    private void applyTriage( PipelineStatusValueObject vo, @Nullable AnnotationSetTriage triage ) {
        if ( triage == null ) {
            return;
        }
        // getDbValue(), not name(). The enum's own javadoc calls this "the snake_case external
        // form for JSON / wire surfaces", and AnnotationSetsWebService spells triage, role, source
        // and kind that way on every route. name() here made ONE field carry two spellings across
        // two read surfaces of the same server — invisible until a client compares two reads of
        // the same ruling, because fromDbValue() accepts either.
        vo.setTriageVerdict( triage.getVerdict() != null ? triage.getVerdict().getDbValue() : null );
        vo.setTriageJudgeKind( triage.getJudgeKind() != null ? triage.getJudgeKind().getDbValue() : null );
    }

    /**
     * Bulk sibling of {@link #getDatasetPipelineStatus(DatasetArg)}.
     * <p>
     * 🛑 The path is the literal {@code /datasets/pipelineStatus} with the ids in a query
     * parameter, NOT {@code /datasets/{datasets}/pipelineStatus}: the latter is the same JAX-RS
     * template as the single-dataset route — a path parameter's NAME does not distinguish it —
     * so declaring it would be an ambiguous mapping rather than a second route.
     */
    @GET
    @Path("/pipelineStatus")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the per-step pipeline status of several datasets",
            description = "The same payload as `/datasets/{dataset}/pipelineStatus`, one entry per dataset, each "
                    + "carrying its own `experimentId`, in the order requested. Exists because a list view asking "
                    + "row by row costs one HTTP round-trip per row. Every batchable lookup — audit events, "
                    + "has-analysis, triage, GEEQ, `lastUpdate` — is fetched once for the whole page. An id that does not resolve "
                    + "fails the whole request with a 404 rather than being dropped from the array, so a caller "
                    + "never has to diff what it asked for against what came back. The `curationNote` field is "
                    + "admin-only.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The per-step pipeline status of each requested dataset.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "One of the datasets does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<List<PipelineStatusValueObject>> getDatasetsPipelineStatus(
            @Parameter(description = "Dataset identifiers, comma-separated. Each is an ExpressionExperiment id or short name.", schema = @Schema(implementation = DatasetArrayArg.class), explode = Explode.FALSE)
            @QueryParam("datasets") DatasetArrayArg datasets
    ) {
        if ( datasets == null ) {
            return respond( Collections.emptyList() );
        }
        List<ExpressionExperiment> ees = new ArrayList<>( datasetArgService.getEntities( datasets ) );
        if ( ees.isEmpty() ) {
            return respond( Collections.emptyList() );
        }

        // Everything that batches, batched ONCE for the whole page. These are the three calls that
        // would otherwise be per-row: the audit-event fan-out (18 queries per row on its own),
        // the has-analysis lookup, and the triage ruling. getLastEvents still issues one query per
        // TYPE — 18 total — but that count no longer multiplies by the number of rows on the page.
        Set<Class<? extends AuditEventType>> auditTypes = pipelineAuditEventTypes();
        Map<Class<? extends AuditEventType>, Map<ExpressionExperiment, AuditEvent>> auditEventsByType =
                auditEventService.getLastEvents( ees, auditTypes );

        Map<Long, DatasetUpdateSummaryValueObject> updateSummaries = resolveUpdateSummaries( ees );

        Set<Long> ids = ees.stream().map( ExpressionExperiment::getId ).collect( Collectors.toSet() );
        Set<Long> withDea = new HashSet<>( differentialExpressionAnalysisService
                .getExperimentsWithAnalysis( ids, true ) );
        Map<Long, AnnotationSetTriage> triageById = annotationSetTriageService.effectiveForInvestigationIds( ids );

        // GEEQ, batched. ee.getGeeq() is lazy and the loading transaction has ended, but a proxy
        // still yields its id without initialising — which is what the single-dataset handler
        // relies on too. One loadValueObjectsByIds instead of one query per row.
        Map<Long, Long> geeqIdByEe = new HashMap<>();
        for ( ExpressionExperiment ee : ees ) {
            Geeq proxy = ee.getGeeq();
            if ( proxy != null && proxy.getId() != null ) {
                geeqIdByEe.put( ee.getId(), proxy.getId() );
            }
        }
        Map<Long, GeeqValueObject> geeqById = geeqIdByEe.isEmpty() ? Collections.emptyMap()
                : geeqService.loadValueObjectsByIds( geeqIdByEe.values() ).stream()
                        .filter( g -> g.getId() != null )
                        .collect( Collectors.toMap( GeeqValueObject::getId, g -> g, ( a, b ) -> a ) );

        boolean admin = SecurityUtil.isUserAdmin();
        List<PipelineStatusValueObject> out = new ArrayList<>( ees.size() );
        for ( ExpressionExperiment ee : ees ) {
            CurationDetails cd = ee.getCurationDetails();
            boolean missingValueApplicable = hasTwoColorOrDualModePlatform( ee );
            List<PipelineStatusValueObject.PipelineStepValueObject> steps = new ArrayList<>( PIPELINE_STEPS.size() );
            for ( PipelineStepDescriptor desc : PIPELINE_STEPS ) {
                boolean applicable = !"missingValue".equals( desc.stepKey ) || missingValueApplicable;
                steps.add( buildPipelineStep( ee, desc, applicable, auditEventsByType ) );
            }

            PipelineStatusValueObject vo = new PipelineStatusValueObject();
            vo.setExperimentId( ee.getId() );
            vo.setSteps( steps );
            vo.setHasBatchInformation( expressionExperimentBatchInformationService.checkHasBatchInfo( ee ) );
            vo.setHasDifferentialExpressionAnalysis( withDea.contains( ee.getId() ) );
            // Coexpression was removed in Phase 1c; the field is kept for API compatibility.
            vo.setHasCoexpressionAnalysis( false );
            vo.setTroubled( cd.getTroubled() );
            vo.setTroubleDetails( cd.getTroubled() && cd.getCurationNote() != null ? cd.getCurationNote() : "" );
            vo.setNeedsAttention( cd.getNeedsAttention() );
            applyTriage( vo, triageById.get( ee.getId() ) );
            if ( admin ) {
                vo.setCurationNote( cd.getCurationNote() );
            }
            vo.setIsPublic( securityService.isPublic( ee ) );
            vo.setLastUpdate( updateSummaries.get( ee.getId() ) );

            Long geeqId = geeqIdByEe.get( ee.getId() );
            GeeqValueObject geeq = geeqId != null ? geeqById.get( geeqId ) : null;
            if ( geeq != null ) {
                AuditEvent geeqEvent = lookupAuditEvent( auditEventsByType, GeeqEvent.class, ee );
                if ( geeqEvent != null ) {
                    geeq.setLastComputed( geeqEvent.getDate() );
                }
            }
            vo.setGeeq( geeq );
            out.add( vo );
        }
        return respond( out );
    }

    /**
     * Every audit-event type the pipeline-step assembly reads: each step's success type, each step's
     * failure type where it has one, GEEQ, and the two invalidating types. Eighteen in all.
     * <p>
     * {@link AuditEventService#getLastEvents(Collection, Collection)} issues one query PER TYPE and
     * batches over the auditables, so this set fixes the query count of a page at 18 regardless of
     * how many datasets are on it.
     */
    private static Set<Class<? extends AuditEventType>> pipelineAuditEventTypes() {
        Set<Class<? extends AuditEventType>> auditTypes = new LinkedHashSet<>();
        for ( PipelineStepDescriptor desc : PIPELINE_STEPS ) {
            auditTypes.add( desc.successType );
            if ( desc.failedType != null ) {
                auditTypes.add( desc.failedType );
            }
        }
        auditTypes.add( GeeqEvent.class );
        // Fetched with the rest so staleness costs no extra round-trip: a step whose last successful run
        // predates the last design change no longer describes the design it was computed from.
        auditTypes.addAll( INVALIDATING_EVENTS );
        return auditTypes;
    }

    /**
     * How many candidate datasets are examined per batch by {@link #getStaleDatasets(OffsetArg, LimitArg)}.
     * <p>
     * Bounds the {@code in (...)} list handed to the ACL-filtered load and to the audit fan-out, both of
     * which take the candidate ids as a parameter list. 2048 matches
     * {@code ExpressionExperimentDaoImpl.getSubSetsByExpressionExperiments}.
     */
    private static final int STALE_SCAN_BATCH = 2048;

    /**
     * The datasets that owe pipeline work: every dataset with at least one {@code stale} step, and which
     * steps those are.
     * <p>
     * 🛑 A literal path segment sharing a level with {@code /{dataset}}, like {@code /blacklisted} — JAX-RS
     * prefers the literal, so {@code /datasets/staleSteps} does not resolve as a dataset named
     * "staleSteps".
     */
    @GET
    @Path("/staleSteps")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the datasets owing pipeline work",
            description = "One call for the whole corpus: every dataset carrying at least one `stale` pipeline "
                    + "step, with the stale steps themselves and the event that invalidated them. `stale` has the "
                    + "same meaning as in `/datasets/{dataset}/pipelineStatus` and is computed by the same code — "
                    + "the step ran successfully and the design or the analyzed sample set has changed since, so "
                    + "the result survives but no longer describes what it was computed from. Exists so that a "
                    + "curator or a batch job can pick the work up later rather than reprocessing on every edit.\n\n"
                    + "Steps reported here are only the stale ones; a dataset with nothing stale is absent. "
                    + "`batchInfo` never appears (it comes from scan dates and file headers, which neither a design "
                    + "change nor a sample removal touches), and a step whose most recent attempt FAILED is "
                    + "reported by `/pipelineStatus` as `failed`, not here — re-running it is the move either way "
                    + "and `stale` would hide that the last attempt did not succeed.\n\n"
                    + "Datasets the caller cannot read are filtered out in-query, the same way "
                    + "`POST /datasets/pipeline-status` filters them.\n\n"
                    + "Cost is a narrowing query for the whole corpus plus, per batch of "
                    + STALE_SCAN_BATCH + " candidate datasets, one ACL-filtered load and the 18 audit-event "
                    + "queries the per-step assembly needs. Nothing is issued per dataset.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The datasets owing pipeline work, paginated.", useReturnTypeSchema = true, content = @Content()) })
    public PaginatedResponseDataObject<StaleDatasetValueObject> getStaleDatasets(
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") @DefaultValue("0") OffsetArg offset,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limit
    ) {
        int offsetValue = offset.getValue();
        int limitValue = limit.getValue();

        // Narrow before scanning. Nothing goes stale on its own: a step can only be stale if one of the
        // invalidating events landed on the dataset, so the datasets worth examining are exactly those
        // carrying one. That is a single query for the whole corpus, and on a corpus where design edits
        // and outlier flags are curation actions it leaves a small fraction of it to look at.
        //
        // 🛑 NOT auditEventService.getLastEvents(ExpressionExperiment.class, type), which looks like the
        // corpus-wide primitive for this and is not: it resolves through the denormalised
        // AuditTrail.lastEvent pointer, so it answers "whose NEWEST event is of this type". A dataset whose
        // design changed and which then received any other event would be missed, and its step events would
        // be missed too, since each dataset can contribute at most one event across all the type queries.
        Set<Long> candidateIds = auditEventService.getIdsHavingEvent( ExpressionExperiment.class, INVALIDATING_EVENTS );

        Set<Class<? extends AuditEventType>> auditTypes = pipelineAuditEventTypes();
        List<Long> ordered = new ArrayList<>( candidateIds );
        Collections.sort( ordered );

        List<StaleDatasetValueObject> rows = new ArrayList<>();
        for ( int from = 0; from < ordered.size(); from += STALE_SCAN_BATCH ) {
            List<Long> batch = ordered.subList( from, Math.min( from + STALE_SCAN_BATCH, ordered.size() ) );
            // ACL, by the mechanism POST /datasets/pipeline-status already uses: load(Filters, Sort) filters
            // in-query (see SecurableFilteringVoEnabledService), so what comes back is what the caller can
            // read. This is also where the unfiltered candidate ids stop being a set of bare numbers — none
            // of them reaches the response except through this load.
            Filters filters = Filters.by( expressionExperimentService.getFilter( "id", Long.class, Filter.Operator.in, batch ) );
            List<ExpressionExperiment> visible = expressionExperimentService.load( filters,
                    expressionExperimentService.getSort( "id", Sort.Direction.ASC, Sort.NullMode.LAST ) );
            if ( visible.isEmpty() ) {
                continue;
            }
            Map<Class<? extends AuditEventType>, Map<ExpressionExperiment, AuditEvent>> auditEventsByType =
                    auditEventService.getLastEvents( visible, auditTypes );
            for ( ExpressionExperiment ee : visible ) {
                List<PipelineStatusValueObject.PipelineStepValueObject> staleSteps = new ArrayList<>();
                for ( PipelineStepDescriptor desc : PIPELINE_STEPS ) {
                    // applicable=true unconditionally. It only decides between notRun and notApplicable, and
                    // both of those are reached only when the step has no event at all -- a step with no
                    // event is never stale. So it cannot change this answer, and the per-dataset platform
                    // lookup that computing it honestly would need is skipped.
                    PipelineStatusValueObject.PipelineStepValueObject step =
                            buildPipelineStep( ee, desc, true, auditEventsByType );
                    if ( PipelineStatusValueObject.PipelineStepValueObject.STATUS_STALE.equals( step.getState() ) ) {
                        staleSteps.add( step );
                    }
                }
                if ( staleSteps.isEmpty() ) {
                    continue;
                }
                // Which event did it. buildPipelineStep stops at the first invalidator that postdates the
                // run and does not say which one that was, so name it here from the same pre-fetched map:
                // the most recent invalidating event on the dataset.
                AuditEvent invalidating = null;
                for ( Class<? extends AuditEventType> type : INVALIDATING_EVENTS ) {
                    invalidating = pickLatestEvent( invalidating, lookupAuditEvent( auditEventsByType, type, ee ) );
                }
                rows.add( new StaleDatasetValueObject( ee.getId(), ee.getShortName(), staleSteps,
                        invalidating != null ? invalidating.getDate() : null,
                        invalidating != null && invalidating.getEventType() != null
                                ? invalidating.getEventType().getClass().getSimpleName() : null ) );
            }
        }

        List<StaleDatasetValueObject> page = offsetValue < rows.size()
                ? rows.subList( offsetValue, Math.min( offsetValue + limitValue, rows.size() ) )
                : Collections.emptyList();
        return Responders.paginate(
                new Slice<>( page, Sort.by( null, "datasetId", Sort.Direction.ASC, Sort.NullMode.LAST, "datasetId" ),
                        offsetValue, limitValue, ( long ) rows.size() ),
                new String[] { "datasetId" } );
    }

    /**
     * One row of {@link #getStaleDatasets(OffsetArg, LimitArg)}: a dataset owing pipeline work, and what it
     * owes. Carries enough to act on without a second call per dataset.
     */
    public static class StaleDatasetValueObject {

        @JsonProperty("datasetId")
        private final Long datasetId;
        @Nullable
        @JsonProperty("shortName")
        private final String shortName;
        /**
         * Only the stale steps, in {@code PIPELINE_STEPS} order. Same shape as the entries of
         * {@code PipelineStatusValueObject.steps}, so a client already rendering those needs no new mapping;
         * every {@code status} here is {@code stale}.
         */
        @JsonProperty("staleSteps")
        private final List<PipelineStatusValueObject.PipelineStepValueObject> staleSteps;
        /** When the most recent invalidating event landed. */
        @Nullable
        @JsonProperty("invalidatedOn")
        private final Date invalidatedOn;
        /** Simple class name of that event: {@code DesignChangeEvent} or {@code SampleRemovalEvent}. */
        @Nullable
        @JsonProperty("invalidatedBy")
        private final String invalidatedBy;

        public StaleDatasetValueObject( Long datasetId, @Nullable String shortName,
                List<PipelineStatusValueObject.PipelineStepValueObject> staleSteps,
                @Nullable Date invalidatedOn, @Nullable String invalidatedBy ) {
            this.datasetId = datasetId;
            this.shortName = shortName;
            this.staleSteps = staleSteps;
            this.invalidatedOn = invalidatedOn;
            this.invalidatedBy = invalidatedBy;
        }

        public Long getDatasetId() {
            return datasetId;
        }

        @Nullable
        public String getShortName() {
            return shortName;
        }

        public List<PipelineStatusValueObject.PipelineStepValueObject> getStaleSteps() {
            return staleSteps;
        }

        @Nullable
        public Date getInvalidatedOn() {
            return invalidatedOn;
        }

        @Nullable
        public String getInvalidatedBy() {
            return invalidatedBy;
        }
    }

    private PipelineStatusValueObject.PipelineStepValueObject buildPipelineStep( ExpressionExperiment ee,
            PipelineStepDescriptor desc, boolean applicable,
            Map<Class<? extends AuditEventType>, Map<ExpressionExperiment, AuditEvent>> auditEventsByType ) {
        AuditEvent successEvent = lookupAuditEvent( auditEventsByType, desc.successType, ee );
        AuditEvent failedEvent = desc.failedType != null
                ? lookupAuditEvent( auditEventsByType, desc.failedType, ee ) : null;
        AuditEvent winner = pickLatestEvent( successEvent, failedEvent );
        if ( winner == null ) {
            return new PipelineStatusValueObject.PipelineStepValueObject( desc.stepKey,
                    applicable ? PipelineStatusValueObject.PipelineStepValueObject.STATUS_NOT_RUN
                            : PipelineStatusValueObject.PipelineStepValueObject.STATUS_NOT_APPLICABLE,
                    null, null, null );
        }
        String eventTypeName = winner.getEventType() != null
                ? winner.getEventType().getClass().getSimpleName() : null;
        String state = eventTypeName != null && eventTypeName.startsWith( "Failed" )
                ? PipelineStatusValueObject.PipelineStepValueObject.STATUS_FAILED
                : PipelineStatusValueObject.PipelineStepValueObject.STATUS_OK;
        // A run that succeeded and then had the design change under it is still there, and still `ok` by its
        // own event -- but it no longer describes the design it was computed from. That is `stale`.
        //
        // Only applied to a successful run: a DEA that FAILED before a design change is still best described
        // as failed, since re-running it is the move either way and "stale" would hide why.
        //
        // 🛑 This is the case where the analysis SURVIVED the change. A design edit that invalidates an
        // analysis deletes it (see the invalidation rule), after which the step reads `notRun` and there is
        // nothing left to call stale.
        if ( PipelineStatusValueObject.PipelineStepValueObject.STATUS_OK.equals( state ) ) {
            for ( Class<? extends AuditEventType> invalidator : desc.invalidatedBy ) {
                AuditEvent invalidating = lookupAuditEvent( auditEventsByType, invalidator, ee );
                if ( invalidating != null && invalidating.getDate() != null && winner.getDate() != null
                        && invalidating.getDate().after( winner.getDate() ) ) {
                    state = PipelineStatusValueObject.PipelineStepValueObject.STATUS_STALE;
                    break;
                }
            }
        }
        AuditEventPayload payload = readAuditPayload( winner );
        return new PipelineStatusValueObject.PipelineStepValueObject( desc.stepKey, state,
                winner.getDate(), eventTypeName, winner.getNote(),
                payload instanceof SampleCorrelationAnalysisPayload
                        ? ( SampleCorrelationAnalysisPayload ) payload : null,
                payload instanceof ProcessedVectorComputationPayload
                        ? ( ProcessedVectorComputationPayload ) payload : null );
    }

    /**
     * Deserialise the structured payload an audit event carries, when it carries one.
     * <p>
     * A null here is the ordinary case and never an error: payloads only began being written with the Phase C
     * audit migration, so every step that last ran before it has none. A row whose JSON does not parse is logged
     * and treated the same way -- a malformed audit payload is not a reason to fail a status read.
     */
    @Nullable
    private AuditEventPayload readAuditPayload( AuditEvent event ) {
        String json = event.getPayload();
        if ( StringUtils.isBlank( json ) ) {
            return null;
        }
        try {
            return auditPayloadMapper.readValue( json, AuditEventPayload.class );
        } catch ( JsonProcessingException e ) {
            log.warn( "Could not parse the audit payload of {}; reporting the step without it.", event, e );
            return null;
        }
    }

    /**
     * Resolve the {@code lastUpdate} summary — what changed here most recently — for a page of
     * datasets, in at most two queries for the whole page.
     * <p>
     * The first is the batched latest-typed-event lookup. It cannot see the {@code action='C'}
     * creation row, because that row carries no event type, so a dataset that has only ever been
     * loaded comes back empty; those get a second batched call to
     * {@link AuditEventService#getCreateEvents(Collection)}. The creation row is universal (every
     * one of 200 datasets sampled on production had one), so this pair leaves essentially nothing
     * unlabelled.
     * <p>
     * Deliberately NOT folded into the {@code auditEventsByType} fan-out the pipeline steps use:
     * that map is keyed by requested type and issues one query per entry, whereas this wants the
     * latest event of ANY type, which is a single query.
     */
    private Map<Long, DatasetUpdateSummaryValueObject> resolveUpdateSummaries( Collection<ExpressionExperiment> ees ) {
        if ( ees.isEmpty() ) {
            return Collections.emptyMap();
        }
        Map<ExpressionExperiment, AuditEvent> lastTyped = auditEventService.getLastEvents( ees );
        Map<Long, DatasetUpdateSummaryValueObject> out = new HashMap<>( ees.size() );
        List<ExpressionExperiment> neverTyped = new ArrayList<>();
        for ( ExpressionExperiment ee : ees ) {
            AuditEvent ae = lastTyped.get( ee );
            if ( ae != null ) {
                out.put( ee.getId(), DatasetUpdateSummaryValueObject.forEvent( ae ) );
            } else {
                neverTyped.add( ee );
            }
        }
        if ( !neverTyped.isEmpty() ) {
            for ( Map.Entry<ExpressionExperiment, AuditEvent> e : auditEventService.getCreateEvents( neverTyped ).entrySet() ) {
                out.put( e.getKey().getId(), DatasetUpdateSummaryValueObject.forCreation( e.getValue() ) );
            }
        }
        return out;
    }

    @Nullable
    private static AuditEvent lookupAuditEvent(
            Map<Class<? extends AuditEventType>, Map<ExpressionExperiment, AuditEvent>> eventsByType,
            Class<? extends AuditEventType> type, ExpressionExperiment ee ) {
        Map<ExpressionExperiment, AuditEvent> forType = eventsByType.get( type );
        return forType != null ? forType.get( ee ) : null;
    }

    @Nullable
    private static AuditEvent pickLatestEvent( @Nullable AuditEvent a, @Nullable AuditEvent b ) {
        if ( a == null ) {
            return b;
        }
        if ( b == null || b.getDate() == null ) {
            return a;
        }
        if ( a.getDate() == null ) {
            return b;
        }
        return a.getDate().compareTo( b.getDate() ) >= 0 ? a : b;
    }

    private boolean hasTwoColorOrDualModePlatform( ExpressionExperiment ee ) {
        for ( ArrayDesign ad : expressionExperimentService.getArrayDesignsUsed( ee ) ) {
            TechnologyType t = ad.getTechnologyType();
            if ( t == TechnologyType.TWOCOLOR || t == TechnologyType.DUALMODE ) {
                return true;
            }
        }
        return false;
    }

    /**
     * Request body for {@link #getDatasetPipelineStatusBulk}. Field is named on the wire as
     * {@code datasetIds} (snake_case) to match the curation-UI's workflow list view client
     * (see {@code apps/curation/src/api/workflow.ts::usePipelineStatusBulk}).
     */
    public static class PipelineStatusBulkRequest {
        @Nullable
        private List<Long> datasetIds;

        @Nullable
        @com.fasterxml.jackson.annotation.JsonProperty("datasetIds")
        public List<Long> getDatasetIds() {
            return datasetIds;
        }

        @com.fasterxml.jackson.annotation.JsonProperty("datasetIds")
        public void setDatasetIds( @Nullable List<Long> datasetIds ) {
            this.datasetIds = datasetIds;
        }
    }

    /**
     * Maximum number of dataset IDs accepted in a single bulk pipeline-status request. The
     * workflow list view paginates at 50 rows; 500 leaves comfortable headroom while bounding
     * the worst-case per-EE fan-out (batch-info / array-designs / geeq).
     */
    private static final int MAX_PIPELINE_STATUS_BULK = 500;

    @POST
    @Path("/pipeline-status")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Bulk per-step pipeline status for many datasets in one round-trip",
            description = "Returns a map of dataset ID → {@link PipelineStatusValueObject}, one entry per requested ID that the caller can read. "
                    + "Mirrors the single-EE `GET /{dataset}/pipelineStatus` handler in response shape, but batches the underlying audit-event lookup and "
                    + "DEA-existence query so that loading a workflow-list page of 20–50 experiments costs a fixed number of queries per concern rather than one set per row "
                    + "(the audit-event lookup is one query per event type — 18 of them — whatever the page size). "
                    + "Each entry carries `lastUpdate` — a short label for the most recent recorded change, plus its date and performer — so a list row can read \"Updated from GEO · 3 days ago\" without pulling the audit trail. "
                    + "ACL behaviour: IDs the caller cannot read are silently dropped from the result map (no 403 for the batch). "
                    + "Hard cap: " + MAX_PIPELINE_STATUS_BULK + " IDs per request.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Per-step pipeline status keyed by dataset id.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The request body is missing, empty, or exceeds the per-request ID cap.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Map<Long, PipelineStatusValueObject>> getDatasetPipelineStatusBulk(
            @Nullable PipelineStatusBulkRequest body
    ) {
        if ( body == null || body.getDatasetIds() == null || body.getDatasetIds().isEmpty() ) {
            throw new BadRequestException( "A request body with non-empty 'datasetIds' is required." );
        }
        // Deduplicate but preserve caller-supplied order on the way out (for predictable client iteration).
        List<Long> requestedIds = new ArrayList<>( new LinkedHashSet<>( body.getDatasetIds() ) );
        if ( requestedIds.size() > MAX_PIPELINE_STATUS_BULK ) {
            throw new BadRequestException( "At most " + MAX_PIPELINE_STATUS_BULK + " dataset IDs may be requested per call (got " + requestedIds.size() + ")." );
        }

        // ACL-pre-filtered load: load(Filters, Sort) on EE service uses in-query ACL filtering
        // (see SecurableFilteringVoEnabledService), so the returned list contains only EEs the
        // caller can read. Missing IDs (truly absent, blacklisted, or invisible) are dropped
        // silently per the @Operation description.
        Filters filters = Filters.by( expressionExperimentService.getFilter( "id", Long.class, Filter.Operator.in, requestedIds ) );
        List<ExpressionExperiment> visibleEEs = expressionExperimentService.load( filters, null );
        if ( visibleEEs.isEmpty() ) {
            return respond( Collections.emptyMap() );
        }
        Set<Long> visibleIds = new LinkedHashSet<>( visibleEEs.size() );
        for ( ExpressionExperiment ee : visibleEEs ) {
            visibleIds.add( ee.getId() );
        }

        // One batched audit-event call covering every step + GEEQ across every visible EE.
        // Replaces O(types × EEs) individual getLastEvent calls with O(types): getLastEvents loops
        // the types and issues one query per type (18 here), batching over the EEs only.
        Set<Class<? extends AuditEventType>> auditTypes = pipelineAuditEventTypes();
        Map<Class<? extends AuditEventType>, Map<ExpressionExperiment, AuditEvent>> auditEventsByType =
                auditEventService.getLastEvents( visibleEEs, auditTypes );

        // ONE batched latest-event call (plus one creation-row call for datasets that have never
        // received a typed event) covering the whole page's lastUpdate summaries.
        Map<Long, DatasetUpdateSummaryValueObject> updateSummaries = resolveUpdateSummaries( visibleEEs );

        // ONE batched DEA-existence call. Returns the subset of visibleIds that have a DEA.
        Set<Long> hasDeaIds = new HashSet<>( differentialExpressionAnalysisService
                .getExperimentsWithAnalysis( visibleIds, true ) );

        // ONE per-EE platform fetch: replaces N expressionExperimentService.getArrayDesignsUsed(ee)
        // round-trips with one HQL. Used only to decide whether the "missing value" pipeline step
        // is applicable (it's two-colour/dual-mode only).
        Map<ExpressionExperiment, Collection<ArrayDesign>> adsByEe =
                expressionExperimentService.getArrayDesignsUsedByExperiment( visibleEEs );

        // ONE batched batch-info probe: replaces N expressionExperimentBatchInformationService
        // .checkHasBatchInfo(ee) round-trips (each of which thawLiters the EE for its factors).
        Map<ExpressionExperiment, Boolean> hasBatchInfoByEe =
                expressionExperimentBatchInformationService.checkHasBatchInfo( visibleEEs );

        // ONE batched GEEQ VO load: collect every visible EE's geeq id from the proxy (no
        // initialization required), then one geeqService.loadValueObjectsByIds() call.
        Map<Long, Long> geeqIdByEeId = new HashMap<>( visibleEEs.size() );
        for ( ExpressionExperiment ee : visibleEEs ) {
            Geeq geeqProxy = ee.getGeeq();
            if ( geeqProxy != null && geeqProxy.getId() != null ) {
                geeqIdByEeId.put( ee.getId(), geeqProxy.getId() );
            }
        }
        Map<Long, GeeqValueObject> geeqVoById = new HashMap<>();
        if ( !geeqIdByEeId.isEmpty() ) {
            for ( GeeqValueObject vo : geeqService.loadValueObjectsByIds( geeqIdByEeId.values() ) ) {
                if ( vo != null && vo.getId() != null ) {
                    geeqVoById.put( vo.getId(), vo );
                }
            }
        }

        boolean isAdmin = SecurityUtil.isUserAdmin();

        Map<Long, PipelineStatusValueObject> result = new LinkedHashMap<>( visibleEEs.size() );
        // Walk requestedIds so insertion order matches the caller's request (visibleEEs is sorted by id).
        Map<Long, ExpressionExperiment> eeById = new HashMap<>( visibleEEs.size() );
        for ( ExpressionExperiment ee : visibleEEs ) {
            eeById.put( ee.getId(), ee );
        }
        for ( Long requestedId : requestedIds ) {
            ExpressionExperiment ee = eeById.get( requestedId );
            if ( ee == null ) {
                continue; // ACL-dropped or missing
            }
            PipelineStatusValueObject vo = buildPipelineStatus( ee, auditEventsByType, hasDeaIds.contains( ee.getId() ),
                    isAdmin, adsByEe.getOrDefault( ee, Collections.emptySet() ),
                    Boolean.TRUE.equals( hasBatchInfoByEe.get( ee ) ),
                    resolveGeeqVo( ee, geeqIdByEeId, geeqVoById ) );
            vo.setLastUpdate( updateSummaries.get( ee.getId() ) );
            result.put( ee.getId(), vo );
        }
        return respond( result );
    }

    @Nullable
    private static GeeqValueObject resolveGeeqVo( ExpressionExperiment ee,
            Map<Long, Long> geeqIdByEeId, Map<Long, GeeqValueObject> geeqVoById ) {
        Long geeqId = geeqIdByEeId.get( ee.getId() );
        return geeqId != null ? geeqVoById.get( geeqId ) : null;
    }

    /**
     * Build a {@link PipelineStatusValueObject} for one EE, reusing pre-batched audit-event,
     * DEA-existence, array-design, batch-info, and GEEQ inputs. Extracted from the single-EE
     * {@link #getDatasetPipelineStatus} handler so both paths share the same per-step,
     * curation, and GEEQ assembly logic; bulk callers pre-batch the inputs to avoid per-EE
     * round-trips through the tunnel.
     */
    private PipelineStatusValueObject buildPipelineStatus( ExpressionExperiment ee,
            Map<Class<? extends AuditEventType>, Map<ExpressionExperiment, AuditEvent>> auditEventsByType,
            boolean hasDea, boolean isAdmin, Collection<ArrayDesign> arrayDesignsUsed,
            boolean hasBatchInfo, @Nullable GeeqValueObject geeq ) {
        CurationDetails cd = ee.getCurationDetails();
        boolean missingValueApplicable = hasTwoColorOrDualModePlatform( arrayDesignsUsed );
        List<PipelineStatusValueObject.PipelineStepValueObject> steps = new ArrayList<>( PIPELINE_STEPS.size() );
        for ( PipelineStepDescriptor desc : PIPELINE_STEPS ) {
            boolean applicable = !"missingValue".equals( desc.stepKey ) || missingValueApplicable;
            steps.add( buildPipelineStep( ee, desc, applicable, auditEventsByType ) );
        }
        PipelineStatusValueObject result = new PipelineStatusValueObject();
        result.setExperimentId( ee.getId() );
        result.setSteps( steps );
        result.setHasBatchInformation( hasBatchInfo );
        result.setHasDifferentialExpressionAnalysis( hasDea );
        // Coexpression was removed in Phase 1c; field retained on the VO for back-compat, always false.
        result.setHasCoexpressionAnalysis( false );
        result.setTroubled( cd.getTroubled() );
        result.setTroubleDetails( cd.getTroubled() && cd.getCurationNote() != null ? cd.getCurationNote() : "" );
        result.setNeedsAttention( cd.getNeedsAttention() );
        if ( isAdmin ) {
            result.setCurationNote( cd.getCurationNote() );
        }
        result.setIsPublic( securityService.isPublic( ee ) );
        if ( geeq != null ) {
            AuditEvent geeqEvent = lookupAuditEvent( auditEventsByType, GeeqEvent.class, ee );
            if ( geeqEvent != null ) {
                geeq.setLastComputed( geeqEvent.getDate() );
            }
        }
        result.setGeeq( geeq );
        return result;
    }

    /**
     * Variant of {@link #hasTwoColorOrDualModePlatform(ExpressionExperiment)} that operates on
     * a pre-fetched platform collection — avoids the per-EE getArrayDesignsUsed round-trip
     * when bulk callers have already batched the lookup.
     */
    private boolean hasTwoColorOrDualModePlatform( Collection<ArrayDesign> ads ) {
        for ( ArrayDesign ad : ads ) {
            TechnologyType t = ad.getTechnologyType();
            if ( t == TechnologyType.TWOCOLOR || t == TechnologyType.DUALMODE ) {
                return true;
            }
        }
        return false;
    }

    @GET
    @Path("/{dataset}/geeq")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Retrieve the GEEQ scores of a dataset",
            description = "Returns the administrative GEEQ view exposing the underlying quality "
                    + "score factors, plus a `lastComputed` timestamp from the most recent `GeeqEvent`. Returns "
                    + "404 when GEEQ has never been computed for this dataset (use `PUT /geeq` to compute it).",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's GEEQ scores.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist or GEEQ has not been computed for it.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<GeeqValueObject> getDatasetGeeq(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        ee = expressionExperimentService.thawLiter( ee );
        Geeq geeq = ee.getGeeq();
        if ( geeq == null ) {
            throw new NotFoundException( "GEEQ has not been computed for dataset " + ee.getShortName()
                    + "; use PUT /geeq to compute it." );
        }
        GeeqValueObject vo = new GeeqAdminValueObject( geeq );
        AuditEvent geeqEvent = auditEventService.getLastEvent( ee, GeeqEvent.class );
        if ( geeqEvent != null ) {
            vo.setLastComputed( geeqEvent.getDate() );
        }
        return respond( vo );
    }

    /**
     * Public sibling of {@link #getDatasetGeeq(DatasetArg)}: returns the per-factor GEEQ
     * breakdown without exposing the admin-only detected/manual override scores or the
     * free-text {@code otherIssues} curator field, which live on {@link GeeqAdminValueObject}.
     * Drives the GEEQ-badge popover in the browser UI for anonymous and non-admin users.
     * <p>
     * Served by {@link GeeqValueObject} directly. This used to return a parallel
     * {@code PublicGeeqValueObject}, written on the belief that the per-factor getters on
     * {@link GeeqValueObject} were JSON-suppressed; they were not — each backing field carries an
     * explicit {@code @JsonProperty} that Jackson keeps over the ignore on the parallel getter. The
     * two VOs serialized identical 25-key payloads, so the duplicate was retired.
     */
    @GET
    @Path("/{dataset}/geeq/public")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the public per-factor GEEQ breakdown of a dataset",
            description = "Returns the per-factor quality scores plus the aggregate "
                    + "`publicQualityScore` already exposed inline on "
                    + "`GET /datasets/{dataset}`. Admin-only fields (detected/manual override scores, "
                    + "`otherIssues`) are omitted. Returns 404 when GEEQ has never been computed for "
                    + "the dataset.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The per-factor GEEQ breakdown that is safe to show publicly.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist or GEEQ has not been computed for it.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<GeeqValueObject> getDatasetGeeqPublic(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        ee = expressionExperimentService.thawLiter( ee );
        Geeq geeq = ee.getGeeq();
        if ( geeq == null ) {
            throw new NotFoundException( "GEEQ has not been computed for dataset " + ee.getShortName()
                    + "; use PUT /geeq to compute it." );
        }
        GeeqValueObject vo = new GeeqValueObject( geeq );
        AuditEvent geeqEvent = auditEventService.getLastEvent( ee, GeeqEvent.class );
        if ( geeqEvent != null ) {
            vo.setLastComputed( geeqEvent.getDate() );
        }
        return respond( vo );
    }

    @PUT
    @Path("/{dataset}/geeq")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Recompute GEEQ scores for a dataset",
            description = "Synchronously recomputes the GEEQ quality scores for the dataset and "
                    + "writes a `GeeqEvent` to the audit log. The optional `mode` query parameter selects which "
                    + "subset of scores to recompute (`all`, `batch`, `reps`, `pub`); defaults to `all`. The "
                    + "returned object includes the updated scores and the `lastComputed` timestamp. Because the "
                    + "endpoint is admin-only, the response is the administrative GEEQ view exposing the "
                    + "underlying score variables.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The GEEQ scores after the recompute.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<GeeqValueObject> recomputeDatasetGeeq(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Which part of the GEEQ score to recompute.") @QueryParam("mode") @DefaultValue("all") GeeqService.ScoreMode mode
    ) {
        return doRecomputeDatasetGeeq( datasetArg, mode );
    }

    /**
     * Request body for {@link #recomputeDatasetGeeqViaPost}. All fields optional; an empty / missing body
     * triggers a full ({@code mode=all}) recompute.
     */
    public static class GeeqRecomputeRequest {
        @Nullable
        private GeeqService.ScoreMode mode;

        @Nullable
        public GeeqService.ScoreMode getMode() {
            return mode;
        }

        public void setMode( @Nullable GeeqService.ScoreMode mode ) {
            this.mode = mode;
        }
    }

    /**
     * Alias for {@link #recomputeDatasetGeeq(DatasetArg, GeeqService.ScoreMode)} that exposes the GEEQ
     * recompute under {@code POST /datasets/{id}/geeq/recompute} with a JSON body.
     * <p>
     * Curation-UI compatibility shim: the curation-UI workflow-step "recompute GEEQ" button posts to this
     * path. Behaviour is identical to {@code PUT /datasets/{id}/geeq} — both delegate to the same handler.
     * The {@code mode} defaults to {@code all} when the body is omitted. See {@code
     * CURATION_UI_HANDOFF_INVENTORY.md}.
     */
    @POST
    @Path("/{dataset}/geeq/recompute")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Recompute GEEQ scores for a dataset (alias of PUT /geeq)",
            description = "Curation-UI compatibility alias for `PUT /datasets/{id}/geeq`. Body: optional "
                    + "`{\"mode\": \"all\"|\"batch\"|\"reps\"|\"pub\"}` (defaults to `all`). Behaviour is identical "
                    + "to the canonical endpoint.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The GEEQ scores after the recompute.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<GeeqValueObject> recomputeDatasetGeeqViaPost(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable GeeqRecomputeRequest body
    ) {
        GeeqService.ScoreMode mode = ( body != null && body.getMode() != null )
                ? body.getMode() : GeeqService.ScoreMode.all;
        return doRecomputeDatasetGeeq( datasetArg, mode );
    }

    /**
     * Curation-UI compatibility alias for {@link #recomputeDatasetGeeqViaPost}: UI calls
     * {@code POST /datasets/{id}/geeq/recalculate} with the same body shape.
     */
    @POST
    @Path("/{dataset}/geeq/recalculate")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Recompute GEEQ scores for a dataset (alias of /geeq/recompute)", hidden = true,
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The GEEQ scores after the recompute.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<GeeqValueObject> recomputeDatasetGeeqViaPostAlias(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable GeeqRecomputeRequest body
    ) {
        return recomputeDatasetGeeqViaPost( datasetArg, body );
    }

    private ResponseDataObject<GeeqValueObject> doRecomputeDatasetGeeq( DatasetArg<?> datasetArg, GeeqService.ScoreMode mode ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        Geeq updated = geeqService.calculateScore( ee, mode );
        GeeqValueObject vo = new GeeqAdminValueObject( updated );
        AuditEvent geeqEvent = auditEventService.getLastEvent( ee, GeeqEvent.class );
        if ( geeqEvent != null ) {
            vo.setLastComputed( geeqEvent.getDate() );
        }
        return respond( vo );
    }

    /**
     * Optional request body for {@link #importDataset}. Only {@code accession} is required.
     */
    public static class DatasetImportRequest {
        @Nullable
        private String accession;
        @Nullable
        private String arrayDesignName;
        @Nullable
        private Boolean loadPlatformOnly;
        @Nullable
        private Boolean suppressMatching;
        @Nullable
        private Boolean splitByPlatform;
        @Nullable
        private Boolean aggressiveQtRemoval;
        @Nullable
        private Boolean allowSuperSeriesLoad;
        @Nullable
        private Boolean allowArrayExpressDesign;
        @Nullable
        private Boolean isArrayExpress;
        @Nullable
        private Boolean suppressPostProcessing;

        @Nullable
        public String getAccession() {
            return accession;
        }

        public void setAccession( @Nullable String accession ) {
            this.accession = accession;
        }

        @Nullable
        public String getArrayDesignName() {
            return arrayDesignName;
        }

        public void setArrayDesignName( @Nullable String arrayDesignName ) {
            this.arrayDesignName = arrayDesignName;
        }

        @Nullable
        public Boolean getLoadPlatformOnly() {
            return loadPlatformOnly;
        }

        public void setLoadPlatformOnly( @Nullable Boolean loadPlatformOnly ) {
            this.loadPlatformOnly = loadPlatformOnly;
        }

        @Nullable
        public Boolean getSuppressMatching() {
            return suppressMatching;
        }

        public void setSuppressMatching( @Nullable Boolean suppressMatching ) {
            this.suppressMatching = suppressMatching;
        }

        @Nullable
        public Boolean getSplitByPlatform() {
            return splitByPlatform;
        }

        public void setSplitByPlatform( @Nullable Boolean splitByPlatform ) {
            this.splitByPlatform = splitByPlatform;
        }

        @Nullable
        public Boolean getAggressiveQtRemoval() {
            return aggressiveQtRemoval;
        }

        public void setAggressiveQtRemoval( @Nullable Boolean aggressiveQtRemoval ) {
            this.aggressiveQtRemoval = aggressiveQtRemoval;
        }

        @Nullable
        public Boolean getAllowSuperSeriesLoad() {
            return allowSuperSeriesLoad;
        }

        public void setAllowSuperSeriesLoad( @Nullable Boolean allowSuperSeriesLoad ) {
            this.allowSuperSeriesLoad = allowSuperSeriesLoad;
        }

        @Nullable
        public Boolean getAllowArrayExpressDesign() {
            return allowArrayExpressDesign;
        }

        public void setAllowArrayExpressDesign( @Nullable Boolean allowArrayExpressDesign ) {
            this.allowArrayExpressDesign = allowArrayExpressDesign;
        }

        @Nullable
        public Boolean getIsArrayExpress() {
            return isArrayExpress;
        }

        public void setIsArrayExpress( @Nullable Boolean isArrayExpress ) {
            this.isArrayExpress = isArrayExpress;
        }

        @Nullable
        public Boolean getSuppressPostProcessing() {
            return suppressPostProcessing;
        }

        public void setSuppressPostProcessing( @Nullable Boolean suppressPostProcessing ) {
            this.suppressPostProcessing = suppressPostProcessing;
        }
    }

    /**
     * Curation-UI workflow-step endpoint: kick off an async GEO (or ArrayExpress) accession load. The actual loader
     * runs inside {@link ExpressionExperimentLoadTaskCommand}; this handler submits the command to the
     * {@link TaskRunningService} and returns a 202 with a {@code Location} header pointing at the polling endpoint.
     */
    @POST
    @Path("/import")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Import a dataset from GEO (or ArrayExpress) by accession",
            description = "Submits an async load task and returns 202 with a `Location` header pointing at "
                    + "`/tasks/{taskId}`. Body must include `accession`. Optional flags map to the corresponding "
                    + "fields on `ExpressionExperimentLoadTaskCommand`, including `suppressPostProcessing` "
                    + "(skip processed-vector creation and diagnostics, mirroring the CLI `-nopost` flag; the "
                    + "usual case for RNA-seq loads reanalyzed from raw sequence later). The load runs in the background, so its "
                    + "outcome (including any failure) is reported by polling `/tasks/{taskId}`: a failed load "
                    + "carries a structured `error` (`code` + `message`, e.g. `NETWORK_ERROR`, `ALREADY_EXISTS`, "
                    + "`INVALID_ACCESSION`, `BLACKLISTED`, `SUPERSERIES_NOT_ALLOWED`).",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "400", description = "The request body is missing or `accession` is blank.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response importDataset( @Nullable DatasetImportRequest body ) {
        if ( body == null || body.getAccession() == null || body.getAccession().trim().isEmpty() ) {
            throw new BadRequestException( "Request body must include a non-blank `accession`." );
        }
        ExpressionExperimentLoadTaskCommand cmd = new ExpressionExperimentLoadTaskCommand();
        cmd.setAccession( body.getAccession().trim() );
        if ( body.getArrayDesignName() != null ) {
            cmd.setArrayDesignName( body.getArrayDesignName() );
        }
        if ( body.getLoadPlatformOnly() != null ) {
            cmd.setLoadPlatformOnly( body.getLoadPlatformOnly() );
        }
        if ( body.getSuppressMatching() != null ) {
            cmd.setSuppressMatching( body.getSuppressMatching() );
        }
        if ( body.getSplitByPlatform() != null ) {
            cmd.setSplitByPlatform( body.getSplitByPlatform() );
        }
        if ( body.getAggressiveQtRemoval() != null ) {
            cmd.setAggressiveQtRemoval( body.getAggressiveQtRemoval() );
        }
        if ( body.getAllowSuperSeriesLoad() != null ) {
            cmd.setAllowSuperSeriesLoad( body.getAllowSuperSeriesLoad() );
        }
        if ( body.getAllowArrayExpressDesign() != null ) {
            cmd.setAllowArrayExpressDesign( body.getAllowArrayExpressDesign() );
        }
        if ( body.getIsArrayExpress() != null ) {
            cmd.setArrayExpress( body.getIsArrayExpress() );
        }
        if ( body.getSuppressPostProcessing() != null ) {
            cmd.setSuppressPostProcessing( body.getSuppressPostProcessing() );
        }
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    @POST
    @Path("/{dataset}/tasks/preprocess")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Run preprocessing run for a dataset",
            description = "Recomputes processed data vectors and refreshes downstream diagnostics. Returns 202 with "
                    + "a `Location` header pointing at the polling endpoint `/tasks/{taskId}`. Tasks are kept "
                    + "in memory only and evicted ~10 minutes after completion.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response runDatasetPreprocess(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        PreprocessTaskCommand cmd = new PreprocessTaskCommand( ee );
        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    @POST
    @Path("/{dataset}/tasks/diagnostics")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Submit a diagnostics-only preprocessing run for a dataset",
            description = "Refreshes mean-variance, PCA and sample-correlation diagnostics without recomputing "
                    + "processed vectors. Returns 202 with a `Location` header pointing at `/tasks/{taskId}`.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response runDatasetDiagnostics(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        PreprocessTaskCommand cmd = new PreprocessTaskCommand( ee );
        cmd.setDiagnosticsOnly( true );
        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    @POST
    @Path("/{dataset}/tasks/svd")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Recompute the singular value decomposition for a dataset",
            description = "Submits an async task that recomputes the SVD of the dataset's expression matrix and "
                    + "persists the result. The companion `GET /{dataset}/svd` reads the stored result. Returns 202 "
                    + "with a `Location` header pointing at `/tasks/{taskId}`.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response runDatasetSvd(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        SvdTaskCommand cmd = new SvdTaskCommand( ee );
        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    @POST
    @Path("/{dataset}/tasks/batchInfo")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Run a batch-information fetch for a dataset",
            description = "Re-fetches batch information from the source data. Returns 202 with a `Location` "
                    + "header pointing at `/tasks/{taskId}`.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response runDatasetBatchInformationFetch(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        BatchInfoFetchTaskCommand cmd = new BatchInfoFetchTaskCommand( ee );
        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    @POST
    @Path("/{dataset}/tasks/geeq")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Recompute GEEQ quality scores for a dataset (async)",
            description = "Submits an async task that recomputes the GEEQ quality scores for the "
                    + "dataset and writes a `GeeqEvent` to the audit log. The optional `mode` query parameter "
                    + "selects which subset of scores to recompute (`all`, `batch`, `reps`, `pub`); defaults to "
                    + "`all`. Returns 202 with a `Location` header pointing at `/tasks/{taskId}`. The companion "
                    + "synchronous endpoint `PUT /{dataset}/geeq` blocks until the recompute finishes; this task "
                    + "variant returns immediately.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response runDatasetGeeq(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Which part of the GEEQ score to recompute.") @QueryParam("mode") @DefaultValue("all") GeeqService.ScoreMode mode
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        GeeqTaskCommand cmd = new GeeqTaskCommand( ee, mode );
        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    /**
     * Optional request body for {@link #runDatasetSwitchPlatform}.
     */
    public static class PlatformSwitchRequest {
        @Nullable
        private String targetArrayDesignName;

        @Nullable
        public String getTargetArrayDesignName() {
            return targetArrayDesignName;
        }

        public void setTargetArrayDesignName( @Nullable String targetArrayDesignName ) {
            this.targetArrayDesignName = targetArrayDesignName;
        }
    }

    @POST
    @Path("/{dataset}/tasks/switch-platform")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Switch a dataset to use a different (typically merged) array design (async)",
            description = "Submits an async task that switches every BioAssay on the experiment to use the supplied "
                    + "target ArrayDesign (looked up by short name, e.g. `GPL570`), remaps composite-sequence-keyed "
                    + "vectors, and writes an `ExpressionExperimentPlatformSwitchEvent` to the audit log. If "
                    + "`targetArrayDesignName` is omitted (or the request body is omitted entirely) the service "
                    + "auto-detects a merged platform that the experiment's current ArrayDesigns are merged into; "
                    + "fails if none exists or the merge is ambiguous. This task is potentially long-running because "
                    + "it remaps every raw vector and regenerates processed vectors. Returns 202 with a `Location` "
                    + "header pointing at `/tasks/{taskId}`. Mirrors the `switchExperimentPlatform` CLI.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "400", description = "The supplied target ArrayDesign short name does not match any platform.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response runDatasetSwitchPlatform(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable PlatformSwitchRequest body
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        ArrayDesign target = null;
        if ( body != null && body.getTargetArrayDesignName() != null && !body.getTargetArrayDesignName().isBlank() ) {
            target = arrayDesignService.findByShortName( body.getTargetArrayDesignName() );
            if ( target == null ) {
                throw new BadRequestException(
                        "No ArrayDesign with shortName '" + body.getTargetArrayDesignName() + "' exists." );
            }
        }
        ExpressionExperimentPlatformSwitchTaskCommand cmd = new ExpressionExperimentPlatformSwitchTaskCommand( ee, target );
        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    /**
     * Curation-UI compatibility alias for {@link #runDatasetPreprocess}: UI calls {@code POST /datasets/{id}/preprocess}.
     */
    @POST
    @Path("/{dataset}/preprocess")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Run preprocessing run for a dataset (alias of /tasks/preprocess)", hidden = true,
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION,
                            content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject")))
            })
    public Response runDatasetPreprocessAlias(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        return runDatasetPreprocess( datasetArg );
    }

    /**
     * Curation-UI compatibility alias for {@link #runDatasetDiagnostics}: UI calls
     * {@code POST /datasets/{id}/preprocess/diagnostics}.
     */
    @POST
    @Path("/{dataset}/preprocess/diagnostics")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Submit a diagnostics-only preprocessing run for a dataset (alias of /tasks/diagnostics)", hidden = true,
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION,
                            content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject")))
            })
    public Response runDatasetDiagnosticsAlias(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        return runDatasetDiagnostics( datasetArg );
    }

    /**
     * Curation-UI compatibility alias for {@link #runDatasetBatchInformationFetch}: UI calls
     * {@code POST /datasets/{id}/batchInformation/fetch}.
     */
    @POST
    @Path("/{dataset}/batchInformation/fetch")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Run a batch-information fetch for a dataset (alias of /tasks/batchInfo)", hidden = true,
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION,
                            content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject")))
            })
    public Response runDatasetBatchInformationFetchAlias(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        return runDatasetBatchInformationFetch( datasetArg );
    }

    /**
     * Optional request body for {@link #runDatasetDifferentialAnalysis}. When omitted, all non-batch experimental
     * factors are used and interactions are included.
     */
    public static class DifferentialAnalysisRunRequest {
        @Nullable
        private List<Long> factorIds;
        @Nullable
        private Boolean includeInteractions;
        @Nullable
        private Long subsetFactorId;

        @Nullable
        public List<Long> getFactorIds() {
            return factorIds;
        }

        public void setFactorIds( @Nullable List<Long> factorIds ) {
            this.factorIds = factorIds;
        }

        @Nullable
        public Boolean getIncludeInteractions() {
            return includeInteractions;
        }

        public void setIncludeInteractions( @Nullable Boolean includeInteractions ) {
            this.includeInteractions = includeInteractions;
        }

        @Nullable
        public Long getSubsetFactorId() {
            return subsetFactorId;
        }

        public void setSubsetFactorId( @Nullable Long subsetFactorId ) {
            this.subsetFactorId = subsetFactorId;
        }
    }

    @POST
    @Path("/{dataset}/tasks/differential")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Run differential expression analysis for a dataset",
            description = "If the request body is omitted (or all fields are null), every non-batch experimental "
                    + "factor is included with `includeInteractions=true`. Returns 202 with a `Location` header "
                    + "pointing at `/tasks/{taskId}`. Note: when any selected factor is a batch factor the "
                    + "interaction term is silently dropped, mirroring the legacy controller's behaviour.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "400", description = "The request body references factor ids that don't belong to the dataset, or names a subset factor that's also in `factorIds`.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response runDatasetDifferentialAnalysis(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable DifferentialAnalysisRunRequest body
    ) {
        return doRunDatasetDifferentialAnalysis( datasetArg, body );
    }

    /**
     * Alias for {@link #runDatasetDifferentialAnalysis(DatasetArg, DifferentialAnalysisRunRequest)} that exposes the
     * DEA dispatch under {@code /datasets/{id}/analyses/differential}.
     * <p>
     * Curation-UI compatibility shim: the curation-UI dispatch hook (apps/curation/.../workflow.ts:165) calls
     * {@code POST /datasets/{id}/analyses/differential}; the canonical gemma-rest endpoint lives at
     * {@code /tasks/differential}. Both paths delegate to the same handler so the UI's "dispatch DEA" button works
     * without modification. See {@code CURATION_UI_HANDOFF_INVENTORY.md}.
     */
    @POST
    @Path("/{dataset}/analyses/differential")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Run differential expression analysis for a dataset (alias of /tasks/differential)",
            description = "Curation-UI compatibility alias for `POST /datasets/{id}/tasks/differential`. Behaviour "
                    + "is identical to the canonical endpoint.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "400", description = "The request body references factor ids that don't belong to the dataset, or names a subset factor that's also in `factorIds`.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response runDatasetDifferentialAnalysisAlias(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable DifferentialAnalysisRunRequest body
    ) {
        return doRunDatasetDifferentialAnalysis( datasetArg, body );
    }

    private Response doRunDatasetDifferentialAnalysis(
            DatasetArg<?> datasetArg,
            @Nullable DifferentialAnalysisRunRequest body
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        // experimental design / factors are lazy-loaded; thaw them before iterating outside a transaction.
        ee = expressionExperimentService.thawLite( ee );
        if ( ee.getExperimentalDesign() == null ) {
            throw new BadRequestException( ee.getShortName() + " does not have an experimental design." );
        }
        Collection<ExperimentalFactor> allFactors = ee.getExperimentalDesign().getExperimentalFactors();

        DifferentialExpressionAnalysisTaskCommand cmd = new DifferentialExpressionAnalysisTaskCommand( ee );
        cmd.setUseWeights( expressionExperimentService.isRNASeq( ee ) );

        Collection<ExperimentalFactor> factors;
        boolean includeInteractions;
        ExperimentalFactor subsetFactor = null;

        boolean hasCustomFactors = body != null && body.getFactorIds() != null && !body.getFactorIds().isEmpty();
        if ( hasCustomFactors ) {
            factors = new HashSet<>();
            for ( ExperimentalFactor ef : allFactors ) {
                if ( body.getFactorIds().contains( ef.getId() ) ) {
                    factors.add( ef );
                }
            }
            if ( factors.size() != body.getFactorIds().size() ) {
                throw new BadRequestException( "One or more factor ids do not belong to dataset " + ee.getShortName() + "." );
            }
            includeInteractions = body.getIncludeInteractions() != null ? body.getIncludeInteractions() : false;
            if ( body.getSubsetFactorId() != null ) {
                for ( ExperimentalFactor ef : allFactors ) {
                    if ( body.getSubsetFactorId().equals( ef.getId() ) ) {
                        subsetFactor = ef;
                        break;
                    }
                }
                if ( subsetFactor == null ) {
                    throw new BadRequestException( "Subset factor id " + body.getSubsetFactorId() + " does not belong to dataset " + ee.getShortName() + "." );
                }
                if ( factors.contains( subsetFactor ) ) {
                    throw new BadRequestException( "Subset factor must not appear in factorIds." );
                }
            }
        } else {
            factors = allFactors.stream()
                    .filter( f -> !ExperimentFactorUtils.isBatchFactor( f ) )
                    .collect( Collectors.toSet() );
            includeInteractions = true;
        }

        // Mirror legacy behaviour: if any selected factor is a batch factor, drop the interaction term.
        for ( ExperimentalFactor ef : factors ) {
            if ( ExperimentFactorUtils.isBatchFactor( ef ) ) {
                log.warn( "Removing interaction term because it includes a batch factor for "
                        + ee.getShortName() );
                includeInteractions = false;
                break;
            }
        }

        cmd.setFactors( factors );
        cmd.setSubsetFactor( subsetFactor );
        cmd.setIncludeInteractions( includeInteractions );

        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    @POST
    @Path("/{dataset}/tasks/redo/{analysisId}")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Redo an existing differential expression analysis",
            description = "Re-runs the named differential analysis using its original configuration. Returns 202 "
                    + "with a `Location` header pointing at `/tasks/{taskId}`.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "404", description = "The dataset or analysis does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response redoDatasetDifferentialAnalysis(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the differential expression analysis.") @PathParam("analysisId") Long analysisId
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        DifferentialExpressionAnalysis toRedo = differentialExpressionAnalysisService
                .findByExperimentAndAnalysisId( ee, true, analysisId );
        if ( toRedo == null ) {
            throw new NotFoundException( "No differential expression analysis with id " + analysisId
                    + " was found on dataset " + ee.getShortName() + "." );
        }
        DifferentialExpressionAnalysisTaskCommand cmd = new DifferentialExpressionAnalysisTaskCommand( ee, toRedo );
        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    @DELETE
    @Path("/{dataset}/tasks/differential/{analysisId}")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Remove of a differential expression analysis",
            description = "Asynchronously deletes the named differential analysis from the dataset. Returns 202 "
                    + "with a `Location` header pointing at `/tasks/{taskId}`; the actual delete completes "
                    + "in the background.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION, content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject"))),
                    @ApiResponse(responseCode = "404", description = "The dataset or analysis does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response removeDatasetDifferentialAnalysis(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the differential expression analysis.") @PathParam("analysisId") Long analysisId
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        DifferentialExpressionAnalysis toRemove = differentialExpressionAnalysisService
                .findByExperimentAndAnalysisId( ee, true, analysisId );
        if ( toRemove == null ) {
            throw new NotFoundException( "No differential expression analysis with id " + analysisId
                    + " was found on dataset " + ee.getShortName() + "." );
        }
        DifferentialExpressionAnalysisRemoveTaskCommand cmd =
                new DifferentialExpressionAnalysisRemoveTaskCommand( ee, toRemove );
        expressionExperimentReportService.evictFromCache( ee.getId() );
        return acceptedTaskResponse( taskRunningService.submitTaskCommand( cmd ) );
    }

    /**
     * Curation-UI compatibility alias for {@link #redoDatasetDifferentialAnalysis}: UI calls
     * {@code POST /datasets/{id}/analyses/differential/{aid}/redo}; the canonical handler lives at
     * {@code /tasks/redo/{analysisId}}.
     */
    @POST
    @Path("/{dataset}/analyses/differential/{analysisId}/redo")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Redo an existing differential expression analysis (alias of /tasks/redo/{analysisId})", hidden = true,
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION,
                            content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject")))
            })
    public Response redoDatasetDifferentialAnalysisAlias(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the differential expression analysis.") @PathParam("analysisId") Long analysisId
    ) {
        return redoDatasetDifferentialAnalysis( datasetArg, analysisId );
    }

    /**
     * Curation-UI compatibility alias for {@link #removeDatasetDifferentialAnalysis}: UI calls
     * {@code DELETE /datasets/{id}/analyses/differential/{aid}}.
     */
    @DELETE
    @Path("/{dataset}/analyses/differential/{analysisId}")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Remove a differential expression analysis (alias of /tasks/differential/{analysisId})", hidden = true,
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "202", description = ApiDocs.TASK_ACCEPTED_202_DESCRIPTION,
                            content = @Content(schema = @Schema(ref = "ResponseDataObjectTaskStatusValueObject")))
            })
    public Response removeDatasetDifferentialAnalysisAlias(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the differential expression analysis.") @PathParam("analysisId") Long analysisId
    ) {
        return removeDatasetDifferentialAnalysis( datasetArg, analysisId );
    }

    /**
     * Delete the raw expression data vectors for a dataset (port of {@code deleteRawData} CLI).
     * <p>
     * Synchronous DB delete. Requires the destructive-intent guard {@code confirm=true}; without it the
     * request is rejected as a {@code 400} so an accidental call (mistyped URL, stale browser tab) cannot
     * wipe vectors. The {@code quantitationType} query param selects which raw QT to delete; when omitted
     * the dataset's preferred raw QT is used.
     */
    @DELETE
    @Path("/{dataset}/data/raw")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Delete raw expression data vectors for a dataset",
            description = "Synchronous deletion of the raw expression data vectors for the dataset. "
                    + "The `confirm=true` query parameter MUST be supplied; without it the call returns `400` "
                    + "to guard against accidental destruction. The optional `quantitationType` query param "
                    + "selects which raw QT to delete; if omitted, the preferred raw QT is used. Port of the "
                    + "`deleteRawData` CLI.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "204", description = "Raw data vectors deleted."),
                    @ApiResponse(responseCode = "400", description = "The `confirm=true` guard was not supplied.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response deleteDatasetRawData(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Optional quantitation-type selector; defaults to the dataset's preferred raw QT.")
            @QueryParam("quantitationType") QuantitationTypeArg<?> quantitationTypeArg,
            @Parameter(description = "Must be `true` to authorize the destructive delete.")
            @QueryParam("confirm") @DefaultValue("false") boolean confirm
    ) {
        if ( !confirm ) {
            throw new BadRequestException( "Refusing to delete raw data without `confirm=true`." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        QuantitationType qt;
        if ( quantitationTypeArg != null ) {
            qt = quantitationTypeArgService.getEntity( quantitationTypeArg, ee );
        } else {
            qt = expressionExperimentService.getPreferredQuantitationType( ee )
                    .orElseThrow( () -> new NotFoundException( ee.getShortName()
                            + " has no preferred raw quantitation type; supply `quantitationType` explicitly." ) );
        }
        expressionDataDeleterService.deleteRawData( ee, qt );
        return Response.noContent().build();
    }

    /**
     * Delete the processed expression data vectors for a dataset (port of {@code deleteProcessedData} CLI).
     * <p>
     * Synchronous DB delete. Requires the destructive-intent guard {@code confirm=true}; without it the
     * request is rejected as a {@code 400} so an accidental call cannot wipe vectors.
     */
    @DELETE
    @Path("/{dataset}/data/processed")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Delete processed expression data vectors for a dataset",
            description = "Synchronous deletion of the processed expression data vectors for the dataset. "
                    + "The `confirm=true` query parameter MUST be supplied; without it the call returns `400` "
                    + "to guard against accidental destruction. Port of the `deleteProcessedData` CLI.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "204", description = "Processed data vectors deleted."),
                    @ApiResponse(responseCode = "400", description = "The `confirm=true` guard was not supplied.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response deleteDatasetProcessedData(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Must be `true` to authorize the destructive delete.")
            @QueryParam("confirm") @DefaultValue("false") boolean confirm
    ) {
        if ( !confirm ) {
            throw new BadRequestException( "Refusing to delete processed data without `confirm=true`." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        expressionDataDeleterService.deleteProcessedData( ee );
        return Response.noContent().build();
    }

    private Response acceptedTaskResponse( String taskId ) {
        SubmittedTask task = taskRunningService.getSubmittedTask( taskId );
        TaskStatusValueObject vo;
        if ( task != null ) {
            vo = new TaskStatusValueObject( task );
        } else {
            // Submitted task should always be queryable immediately after submission, but guard anyway.
            vo = new TaskStatusValueObject();
            vo.setTaskId( taskId );
            vo.setStatus( "queued" );
            vo.setMessage( "" );
        }
        return Response.status( Response.Status.ACCEPTED )
                .location( URI.create( "/tasks/" + taskId ) )
                .entity( new ResponseDataObject<>( vo ) )
                .build();
    }

    /**
     * Retrieves the differential analysis results for the given dataset.
     *
     * @param datasetArg can either be the ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                   is more efficient. Only datasets that user has access to will be available.
     */
    @GET
    @Path("/{dataset}/analyses/differential")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve annotations and surface level stats for a dataset's differential analyses",
            description = "By default, the per-analysis `bioAssaysAnalyzed` collection is omitted from the response: "
                    + "populating it requires thawing every BioAssay on every analyzed experiment, which dominates "
                    + "the cost of this endpoint on large datasets and is rarely needed by callers (the UI fetches "
                    + "sample metadata separately via `/datasets/{id}/samples`). Set `includeAssays=true` to opt back "
                    + "into the pre-2.0 behaviour.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's differential expression analyses, with surface-level statistics for each.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<List<DifferentialExpressionAnalysisValueObject>> getDatasetDifferentialExpressionAnalyses( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg, // Required
            @Parameter(deprecated = true, description = "This parameter is ignored and will be removed in the 2.10 release.") @QueryParam("offset") @DefaultValue("0") OffsetArg offsetArg, // Optional, default 0
            @Parameter(deprecated = true, description = "This parameter is ignored and will be removed in the 2.10 release.") @QueryParam("limit") @DefaultValue("20") LimitArg limitArg, // Optional, default 20
            @Parameter(description = "When true, populate the `bioAssaysAnalyzed` collection on each analysis. Defaults to false because thawing every BioAssay is expensive and the field is rarely consumed.") @QueryParam("includeAssays") @DefaultValue("false") boolean includeAssays // Optional, default false
    ) {
        List<DifferentialExpressionAnalysisValueObject> result;
        Long eeId = datasetArgService.getEntity( datasetArg ).getId();
        Map<ExpressionExperimentDetailsValueObject, Collection<DifferentialExpressionAnalysisValueObject>> map = differentialExpressionAnalysisService.findByExperimentIds( Collections.singleton( eeId ), true, includeAssays );
        if ( map == null || map.isEmpty() ) {
            result = Collections.emptyList();
        } else {
            result = map.get( map.keySet().iterator().next() ).stream()
                    .sorted( Comparator.comparing( IdentifiableUtils::getRequiredId ) )
                    .collect( Collectors.toList() );
        }
        return respond( result );
    }

    /**
     * Retrieves the result sets of all the differential expression analyses of a dataset.
     * <p>
     * This is actually performing a 302 Found redirection to point the HTTP client to the corresponding result sets
     * endpoint.
     *
     * @see AnalysisResultSetsWebService#getResultSets
     */
    @GET
    @Path("/{dataset}/analyses/differential/resultSets")
    @Operation(summary = "Retrieve the result sets of all differential analyses of a dataset", responses = {
            @ApiResponse(responseCode = "302", description = "If the dataset is found, a redirection to the corresponding getResultSets operation."),
            @ApiResponse(responseCode = "404", description = "The dataset does not exist.", content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response getDatasetDifferentialExpressionAnalysisResultSets(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Context UriInfo uriInfo ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        URI resultSetUri = uriInfo.getBaseUriBuilder()
                .scheme( null ).host( null ).port( -1 )
                .path( "/resultSets" )
                .queryParam( "datasets", "{datasetId}" )
                .build( ee.getId() );
        return Response.status( Response.Status.FOUND )
                .location( resultSetUri )
                .build();
    }

    private static final String GET_DATASETS_DIFFERENTIAL_ANALYSIS_EXPRESSION_RESULTS_DESCRIPTION = "Pagination with `offset` and `limit` is done on the datasets, thus `data` will hold a variable number of results.\n\nIf a result set has more than one probe for a given gene, the result corresponding to the lowest corrected P-value is retained. This statistic reflects the goodness of the fit of the linear model for the probe, and not the significance of the contrasts.\n\nResults for non-specific probes (i.e. probes that map to more than one genes) are excluded.";
    private static final String PVALUE_THRESHOLD_DESCRIPTION = "Maximum threshold on the corrected P-value to retain a result. The threshold is inclusive (i.e. 0.05 will match results with corrected P-values lower or equal to 0.05).";
    private static final int GET_DATASETS_DIFFERENTIAL_ANALYSIS_EXPRESSION_RESULTS_DEFAULT_LIMIT = 20;

    private static final String PRECISE_DESCRIPTION = "Serialize expression values and per-gene statistics at "
            + "full double precision. They are otherwise rounded to " + RoundingUtils.JSON_SIGNIFICANT_DIGITS
            + " significant digits. The dropped digits are below the resolution of the 16-bit measurements "
            + "the data descends from, and are incompressible, so they cost the most where the payload is "
            + "largest.";

    /**
     * Obtain differential expression analysis results for a given gene.
     */
    @GET
    @GZIP
    @Path("/analyses/differential/results/genes/{gene}")
    @Produces({ MediaType.APPLICATION_JSON, TEXT_TAB_SEPARATED_VALUES_UTF8 + "; q=0.9" })
    @Operation(
            summary = "Retrieve the differential expression results for a given gene among datasets matching the provided query and filter",
            description = GET_DATASETS_DIFFERENTIAL_ANALYSIS_EXPRESSION_RESULTS_DESCRIPTION,
            responses = {
                    @ApiResponse(responseCode = "200", description = "The gene's differential expression results across the matching datasets, in whichever pagination envelope the request selected.", content = {
                            @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = QueriedAndFilteredAndInferredAndPaginatedResponseDataObjectDifferentialExpressionAnalysisResultByGeneValueObject.class)),
                            @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8 + "; q=0.9", schema = @Schema(type = "string"))
                    })
            })
    public Object getDatasetsDifferentialExpressionAnalysisResultsForGene(
            @Parameter(description = "Gene identifier: an NCBI id, an Ensembl id, or an official symbol. The NCBI id is unambiguous; an official symbol can resolve to a homologue in another taxon.") @PathParam("gene") GeneArg<?> geneArg,
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter,
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") OffsetArg offsetArg,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") LimitArg limitArg,
            @Parameter(description = PVALUE_THRESHOLD_DESCRIPTION, schema = @Schema(minimum = "0.0", maximum = "1.0")) @QueryParam("threshold") @DefaultValue("1.0") Double threshold,
            @Context HttpHeaders headers
    ) {
        Gene gene = geneArgService.getEntity( geneArg );
        MediaType accepted = negotiate( headers, MediaType.APPLICATION_JSON_TYPE, withQuality( TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE, 0.9 ) );
        if ( accepted.equals( MediaType.APPLICATION_JSON_TYPE ) ) {
            return getDatasetsDifferentialExpressionAnalysisResultsForGeneInternal( gene, query, filter, offsetArg, limitArg, threshold );
        } else {
            if ( offsetArg != null || limitArg != null ) {
                throw new BadRequestException( "The offset/limit parameters cannot be used with the TSV representation." );
            }
            return getDatasetsDifferentialExpressionAnalysisResultsForGeneInternalAsTsv( gene, query, filter, threshold );
        }
    }

    /**
     * Obtain differential expression analysis results for a given gene in a given taxon.
     */
    @GET
    @GZIP
    @Path("/analyses/differential/results/taxa/{taxon}/genes/{gene}")
    @Produces({ MediaType.APPLICATION_JSON, TEXT_TAB_SEPARATED_VALUES_UTF8 })
    @Operation(
            summary = "Retrieve the differential expression results for a given gene and taxa among datasets matching the provided query and filter",
            description = GET_DATASETS_DIFFERENTIAL_ANALYSIS_EXPRESSION_RESULTS_DESCRIPTION,
            responses = {
                    @ApiResponse(responseCode = "200", description = "The gene's differential expression results across the taxon's matching datasets, in whichever pagination envelope the request selected.", content = {
                            @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = QueriedAndFilteredAndInferredAndPaginatedResponseDataObjectDifferentialExpressionAnalysisResultByGeneValueObject.class)),
                            @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8, schema = @Schema(type = "string"))
                    })
            })
    public Object getDatasetsDifferentialExpressionAnalysisResultsForGeneInTaxon(
            @Parameter(description = "Taxon identifier: its id, or its scientific or common name. The id is unambiguous.") @PathParam("taxon") TaxonArg<?> taxonArg,
            @Parameter(description = "Gene identifier: an NCBI id, an Ensembl id, or an official symbol. The NCBI id is unambiguous; an official symbol can resolve to a homologue in another taxon.") @PathParam("gene") GeneArg<?> geneArg,
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg query,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filter,
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") OffsetArg offsetArg,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") LimitArg limitArg,
            @Parameter(description = PVALUE_THRESHOLD_DESCRIPTION, schema = @Schema(minimum = "0.0", maximum = "1.0")) @QueryParam("threshold") @DefaultValue("1.0") Double threshold,
            @Context HttpHeaders headers
    ) {
        Taxon taxon = taxonArgService.getEntity( taxonArg );
        Gene gene = geneArgService.getEntityWithTaxon( geneArg, taxon );
        MediaType accepted = negotiate( headers, MediaType.APPLICATION_JSON_TYPE, TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE );
        if ( accepted.equals( MediaType.APPLICATION_JSON_TYPE ) ) {
            return getDatasetsDifferentialExpressionAnalysisResultsForGeneInternal( gene, query, filter, offsetArg, limitArg, threshold );
        } else {
            if ( offsetArg != null || limitArg != null ) {
                throw new BadRequestException( "The offset/limit parameters cannot be used with the TSV representation." );
            }
            return getDatasetsDifferentialExpressionAnalysisResultsForGeneInternalAsTsv( gene, query, filter, threshold );
        }
    }

    private QueriedAndFilteredAndInferredAndPaginatedResponseDataObject<DifferentialExpressionAnalysisResultByGeneValueObject> getDatasetsDifferentialExpressionAnalysisResultsForGeneInternal( Gene gene, QueryArg query, FilterArg<ExpressionExperiment> filter, OffsetArg offsetArg, LimitArg limitArg, double threshold ) {
        int offset = offsetArg != null ? offsetArg.getValue() : 0;
        int limit = limitArg != null ? limitArg.getValue() : GET_DATASETS_DIFFERENTIAL_ANALYSIS_EXPRESSION_RESULTS_DEFAULT_LIMIT;
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filters = datasetArgService.getFilters( filter, null, inferredTerms );
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        if ( threshold < 0 || threshold > 1 ) {
            throw new BadRequestException( "The threshold must be in the [0, 1] interval." );
        }
        List<Long> ids = new ArrayList<>( expressionExperimentService.loadIdsWithCache( filters, expressionExperimentService.getSort( "id", Sort.Direction.ASC, Sort.NullMode.LAST ) ) );
        if ( query != null ) {
            ids.retainAll( datasetArgService.getIdsForSearchQuery( query, warnings ) );
        }
        // slice IDs
        Map<DifferentialExpressionAnalysisResult, Long> sourceExperimentIdMap = new HashMap<>();
        Map<DifferentialExpressionAnalysisResult, Long> experimentAnalyzedIdMap = new HashMap<>();
        Map<DifferentialExpressionAnalysisResult, Baseline> baselineMap = new HashMap<>();
        List<DifferentialExpressionAnalysisResultByGeneValueObject> payload = differentialExpressionResultService
                .findByGeneAndExperimentAnalyzedIds( gene, true, false, sliceIds( ids, offset, limit ), true, sourceExperimentIdMap, experimentAnalyzedIdMap, baselineMap, threshold, true ).stream()
                .map( r -> new DifferentialExpressionAnalysisResultByGeneValueObject( r, sourceExperimentIdMap.get( r ), experimentAnalyzedIdMap.get( r ), baselineMap.get( r ) ) )
                .sorted( Comparator.comparing( DifferentialExpressionAnalysisResultByGeneValueObject::getSourceExperimentId )
                        .thenComparing( DifferentialExpressionAnalysisResultByGeneValueObject::getExperimentAnalyzedId )
                        .thenComparing( DifferentialExpressionAnalysisResultByGeneValueObject::getResultSetId ) )
                .collect( Collectors.toList() );

        // obtain result set IDs of results that lack baselines (i.e. for interactions)
        Set<Long> missingBaselines = payload.stream()
                .filter( vo -> vo.getBaseline() == null )
                .map( DifferentialExpressionAnalysisResultByGeneValueObject::getResultSetId ).collect( Collectors.toSet() );
        Map<Long, Baseline> b = expressionAnalysisResultSetService.getBaselinesForInteractionsByIds( missingBaselines, true );
        for ( DifferentialExpressionAnalysisResultByGeneValueObject r : payload ) {
            Baseline b2 = b.get( r.getResultSetId() );
            if ( b2 == null ) {
                continue;
            }
            r.setBaseline( new FactorValueBasicValueObject( b2.getFactorValue() ) );
            if ( b2.getSecondFactorValue() != null ) {
                r.setSecondBaseline( new FactorValueBasicValueObject( b2.getSecondFactorValue() ) );
            }
        }

        return paginate( new Slice<>( payload, Sort.by( null, "sourceExperimentId", Sort.Direction.ASC, Sort.NullMode.LAST, "sourceExperimentId" ), offset, limit, ( long ) ids.size() ),
                query != null ? query.getValue() : null, filters, new String[] { "sourceExperimentId", "experimentAnalyzedId", "resultSetId" }, inferredTerms )
                .addWarnings( warnings, "query", LocationType.QUERY );
    }

    public static class QueriedAndFilteredAndInferredAndPaginatedResponseDataObjectDifferentialExpressionAnalysisResultByGeneValueObject extends QueriedAndFilteredAndInferredAndPaginatedResponseDataObject<DifferentialExpressionAnalysisResultByGeneValueObject> {

        public QueriedAndFilteredAndInferredAndPaginatedResponseDataObjectDifferentialExpressionAnalysisResultByGeneValueObject( Slice<DifferentialExpressionAnalysisResultByGeneValueObject> payload, @Nullable String query, @Nullable Filters filters, String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, query, filters, groupBy, inferredTerms );
        }
    }

    @Data
    @EqualsAndHashCode(callSuper = true)
    public static class DifferentialExpressionAnalysisResultByGeneValueObject extends DifferentialExpressionAnalysisResultValueObject {

        /**
         * The ID of the source experiment, which differs only if this result is from a subset. This is always referring
         * to an {@link ExpressionExperiment}.
         */
        private Long sourceExperimentId;
        /**
         * The ID of the experiment analyzed which is either an {@link ExpressionExperiment} or an {@link ExpressionExperimentSubSet}.
         */
        private Long experimentAnalyzedId;
        /**
         * The result set ID to which this result belong.
         */
        private Long resultSetId;

        @Nullable
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private FactorValueBasicValueObject baseline;
        @Nullable
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private FactorValueBasicValueObject secondBaseline;

        public DifferentialExpressionAnalysisResultByGeneValueObject( DifferentialExpressionAnalysisResult result, Long sourceExperimentId, Long experimentAnalyzedId, @Nullable Baseline baseline ) {
            super( result, true );
            this.sourceExperimentId = sourceExperimentId;
            this.experimentAnalyzedId = experimentAnalyzedId;
            this.resultSetId = result.getResultSet().getId();
            if ( baseline != null ) {
                this.baseline = new FactorValueBasicValueObject( baseline.getFactorValue() );
                if ( baseline.getSecondFactorValue() != null ) {
                    this.secondBaseline = new FactorValueBasicValueObject( baseline.getSecondFactorValue() );
                }
            }
        }
    }

    private StreamingOutput getDatasetsDifferentialExpressionAnalysisResultsForGeneInternalAsTsv( Gene gene, QueryArg query, FilterArg<ExpressionExperiment> filter, double threshold ) {
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filters = datasetArgService.getFilters( filter, null, inferredTerms );
        if ( threshold < 0 || threshold > 1 ) {
            throw new BadRequestException( "The threshold must be in the [0, 1] interval." );
        }
        Set<Long> ids = new HashSet<>( expressionExperimentService.loadIdsWithCache( filters, expressionExperimentService.getSort( "id", Sort.Direction.ASC, Sort.NullMode.LAST ) ) );
        if ( query != null ) {
            ids.retainAll( datasetArgService.getIdsForSearchQuery( query, null ) );
        }
        Map<DifferentialExpressionAnalysisResult, Long> sourceExperimentIdMap = new HashMap<>();
        Map<DifferentialExpressionAnalysisResult, Long> experimentAnalyzedIdMap = new HashMap<>();
        Map<DifferentialExpressionAnalysisResult, Baseline> baselineMap = new HashMap<>();
        //noinspection Convert2MethodRef
        List<DifferentialExpressionAnalysisResult> payload = differentialExpressionResultService.findByGeneAndExperimentAnalyzedIds( gene, true, false, ids, true, sourceExperimentIdMap, experimentAnalyzedIdMap, baselineMap, threshold, false ).stream()
                .sorted( Comparator.comparing( ( DifferentialExpressionAnalysisResult r ) -> sourceExperimentIdMap.get( r ) )
                        .thenComparing( ( DifferentialExpressionAnalysisResult r ) -> experimentAnalyzedIdMap.get( r ) )
                        .thenComparing( ( DifferentialExpressionAnalysisResult r ) -> r.getResultSet().getId() ) )
                .collect( Collectors.toList() );
        // obtain result set IDs of results that lack baselines (i.e. for interactions)
        Set<@MayBeUninitialized ExpressionAnalysisResultSet> missingBaselines = payload.stream()
                .filter( vo -> baselineMap.get( vo ) == null )
                .map( DifferentialExpressionAnalysisResult::getResultSet )
                .collect( toIdentifiableSet() );
        Map<@MayBeUninitialized ExpressionAnalysisResultSet, Baseline> b = expressionAnalysisResultSetService.getBaselinesForInteractions( missingBaselines, false );
        for ( DifferentialExpressionAnalysisResult r : payload ) {
            Baseline b2 = b.get( r.getResultSet() );
            if ( b2 == null ) {
                continue;
            }
            baselineMap.put( r, b2 );
        }
        return output -> {
            try ( Writer writer = new OutputStreamWriter( output, StandardCharsets.UTF_8 ) ) {
                differentialExpressionAnalysisResultListFileService.writeTsv( payload, gene, sourceExperimentIdMap, experimentAnalyzedIdMap, baselineMap, writer );
            }
        };
    }

    /**
     * Retrieves the annotations for the given dataset.
     *
     * @param datasetArg can either be the ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                   is more efficient. Only datasets that user has access to will be available.
     */
    @GET
    @CacheControl(maxAge = 1200)
    @GZIP
    @Path("/{dataset}/annotations")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the annotations of a dataset", responses = {
            @ApiResponse(responseCode = "200", description = "The dataset's annotations, direct and inferred.", useReturnTypeSchema = true, content = @Content()),
            @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Set<AnnotationValueObject>> getDatasetAnnotations( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg, // Required
            @Parameter(description = "Return tags that carry no ontology mapping. ON BY DEFAULT: "
                    + "the complete list is the safe one, because a caller cannot tell an incomplete "
                    + "list from a complete one by inspecting it. Set false only for a grounded-only "
                    + "view, and only where an unmapped string genuinely cannot be used — it cannot "
                    + "be searched or reasoned over, which is the whole argument for the old default. "
                    + "That default hid a real strain tag from a curator for an hour and silently "
                    + "truncated a corpus snapshot taken through this route.")
            @QueryParam("includeFreeText") @DefaultValue("true") Boolean includeFreeText
    ) {
        return respond( datasetArgService.getAnnotations( datasetArg, Boolean.TRUE.equals( includeFreeText ) ) );
    }

    /**
     * Request body for {@link #updateDatasetAnnotations}. The {@code annotations} field is the desired
     * direct-EE characteristic set; the call is idempotent set-replace semantics (see the service
     * javadoc on {@code ExpressionExperimentService#updateAnnotations}).
     */
    public static class AnnotationsUpdateRequest {
        @Nullable
        private List<AnnotationTagInput> annotations;

        @Nullable
        public List<AnnotationTagInput> getAnnotations() {
            return annotations;
        }

        public void setAnnotations( @Nullable List<AnnotationTagInput> annotations ) {
            this.annotations = annotations;
        }
    }

    /**
     * Write-shape for an annotation tag. {@code category} and {@code value} are required;
     * {@code categoryUri} and {@code valueUri} are optional ontology pointers. This is the JSON shape
     * the curation-agents client sends; mapped to a {@code Characteristic} server-side.
     * <p>
     * When any of the eight optional {@code predicate*} / {@code object*} / {@code secondPredicate*} /
     * {@code secondObject*} fields is non-null the row is materialised as a {@link Statement} instead
     * of a plain {@link Characteristic}, with {@code value} / {@code valueUri} interpreted as the
     * statement's subject (Statement aliases subject ↔ value internally). The wire field set mirrors
     * what the read-side {@code AnnotationValueObject} exposes for Statement-backed annotations, so
     * a round-trip GET → PUT preserves the statement shape.
     */
    public static class AnnotationTagInput {
        private String category;
        @Nullable
        private String categoryUri;
        private String value;
        @Nullable
        private String valueUri;
        @Nullable
        private String predicate;
        @Nullable
        private String predicateUri;
        @Nullable
        private String object;
        @Nullable
        private String objectUri;
        @Nullable
        private String secondPredicate;
        @Nullable
        private String secondPredicateUri;
        @Nullable
        private String secondObject;
        @Nullable
        private String secondObjectUri;
        /**
         * Verbatim provenance backing the tag — a JSON array of {@code {quote, source, location, ...}}
         * items (the agents-side {@code FindingEvidence} shape). Stored opaquely and round-tripped on the
         * read VO's {@code supportingEvidence}. Null/omitted leaves any existing evidence untouched on a
         * set-replace update; non-null refreshes it on the matched tag.
         */
        @Nullable
        private com.fasterxml.jackson.databind.JsonNode supportingEvidence;

        public String getCategory() {
            return category;
        }

        public void setCategory( String category ) {
            this.category = category;
        }

        @Nullable
        public String getCategoryUri() {
            return categoryUri;
        }

        public void setCategoryUri( @Nullable String categoryUri ) {
            this.categoryUri = categoryUri;
        }

        public String getValue() {
            return value;
        }

        public void setValue( String value ) {
            this.value = value;
        }

        @Nullable
        public String getValueUri() {
            return valueUri;
        }

        public void setValueUri( @Nullable String valueUri ) {
            this.valueUri = valueUri;
        }

        @Nullable
        public String getPredicate() {
            return predicate;
        }

        public void setPredicate( @Nullable String predicate ) {
            this.predicate = predicate;
        }

        @Nullable
        public String getPredicateUri() {
            return predicateUri;
        }

        public void setPredicateUri( @Nullable String predicateUri ) {
            this.predicateUri = predicateUri;
        }

        @Nullable
        public String getObject() {
            return object;
        }

        public void setObject( @Nullable String object ) {
            this.object = object;
        }

        @Nullable
        public String getObjectUri() {
            return objectUri;
        }

        public void setObjectUri( @Nullable String objectUri ) {
            this.objectUri = objectUri;
        }

        @Nullable
        public String getSecondPredicate() {
            return secondPredicate;
        }

        public void setSecondPredicate( @Nullable String secondPredicate ) {
            this.secondPredicate = secondPredicate;
        }

        @Nullable
        public String getSecondPredicateUri() {
            return secondPredicateUri;
        }

        public void setSecondPredicateUri( @Nullable String secondPredicateUri ) {
            this.secondPredicateUri = secondPredicateUri;
        }

        @Nullable
        public String getSecondObject() {
            return secondObject;
        }

        public void setSecondObject( @Nullable String secondObject ) {
            this.secondObject = secondObject;
        }

        @Nullable
        public String getSecondObjectUri() {
            return secondObjectUri;
        }

        public void setSecondObjectUri( @Nullable String secondObjectUri ) {
            this.secondObjectUri = secondObjectUri;
        }

        @Nullable
        public com.fasterxml.jackson.databind.JsonNode getSupportingEvidence() {
            return supportingEvidence;
        }

        public void setSupportingEvidence( @Nullable com.fasterxml.jackson.databind.JsonNode supportingEvidence ) {
            this.supportingEvidence = supportingEvidence;
        }

        boolean hasStatementFields() {
            return predicate != null || predicateUri != null
                    || object != null || objectUri != null
                    || secondPredicate != null || secondPredicateUri != null
                    || secondObject != null || secondObjectUri != null;
        }
    }

    @PUT
    @Path("/{dataset}/annotations")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Replace the direct annotations of a dataset",
            description = "Idempotent set-replace for the experiment-level tags (organism part, disease, "
                    + "treatment, etc.) held directly by the dataset. Tags on subsets, factor values, "
                    + "and biomaterials are NOT touched. The diff is computed by (category, categoryUri, "
                    + "value, valueUri); unchanged tags keep their identity, drops are removed, new ones "
                    + "are added with an `IC` evidence code. A single `ManualAnnotationEvent` is recorded "
                    + "when the call actually changes the set. Requires `ACL_SECURABLE_EDIT` on the dataset.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's direct annotations after the replacement.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The request body is missing or malformed.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "403", description = "The caller lacks edit permission on the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Set<AnnotationValueObject>> updateDatasetAnnotations(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable AnnotationsUpdateRequest body,
            @Parameter(description = "The curator this write is being carried FOR, when an agent is carrying "
                    + "it. The authenticated credential stays the performer on the audit row; this names the "
                    + "person in charge. Agents and admins only — anyone else naming someone else is a 403.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf
    ) {
        // Bound for the whole handler: updateAnnotations emits one TagAddedEvent / TagRemovedEvent per row,
        // and they all belong to the same write.
        try ( ubic.gemma.core.security.util.ActingIdentity.Scope ignored =
                      ubic.gemma.core.security.util.ActingIdentity.scope(
                              AnnotationsWebService.actingIdentityIfNamed( onBehalfOf ) ) ) {
            return doUpdateDatasetAnnotations( datasetArg, body );
        }
    }

    private ResponseDataObject<Set<AnnotationValueObject>> doUpdateDatasetAnnotations(
            DatasetArg<?> datasetArg, @Nullable AnnotationsUpdateRequest body ) {
        if ( body == null || body.getAnnotations() == null ) {
            throw new BadRequestException( "A request body with an 'annotations' field is required (use an empty list to clear)." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        List<Characteristic> desired = new ArrayList<>( body.getAnnotations().size() );
        for ( AnnotationTagInput tag : body.getAnnotations() ) {
            if ( tag == null ) {
                throw new BadRequestException( "Annotation entries must not be null." );
            }
            if ( StringUtils.isBlank( tag.getCategory() ) ) {
                throw new BadRequestException( "Each annotation must have a non-blank 'category'." );
            }
            if ( StringUtils.isBlank( tag.getValue() ) ) {
                throw new BadRequestException( "Each annotation must have a non-blank 'value'." );
            }
            desired.add( tagToCharacteristic( tag ) );
        }
        validateNewTags( desired, expressionExperimentService.getAnnotations( ee, true ), "annotations" );
        expressionExperimentService.updateAnnotations( ee, desired );
        // Echo unmapped tags too. This endpoint accepts a tag with nothing but a category and a
        // value — no URIs required — so filtering them out of its own response meant it could
        // confirm a write by returning a list that did not contain what was just written, which
        // reads as a silent rejection. What the caller gets back is now what it sent.
        return respond( expressionExperimentService.getAnnotations( ee, true ) );
    }

    /*
     * Single-tag add / remove on /datasets/{dataset}/annotations. The handler bodies live on
     * AnnotationsWebService next to the AnnotationDto they consume; these wrappers exist because
     * Jersey resolves /datasets/* against this class's @Path("/datasets") and never falls through
     * to another root resource, so the routes have to be declared here to be reachable — the same
     * reason the per-dataset annotation-set routes above are declared here.
     */

    @POST
    @Path("/{dataset}/annotations")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN')")
    @Operation(summary = "Add a single annotation tag to a dataset",
            description = "Adds one experiment-level annotation (tag) to the dataset, leaving the rest of "
                    + "the tag set alone — the additive counterpart to the set-replace `PUT` on this same "
                    + "path. Emits a TagAddedEvent on the dataset's audit trail. Duplicate tags (same "
                    + "category URI + value URI) are rejected with 409 Conflict. Requires GROUP_CURATOR or "
                    + "GROUP_ADMIN.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "201", description = "The annotation as created.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = AnnotationsWebService.ResponseDataObjectAnnotationValueObject.class))),
                    @ApiResponse(responseCode = "400", description = "The request body is missing or malformed.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "403", description = "The caller lacks curator privileges.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "An annotation with the same (category, value) already exists.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response addDatasetAnnotationTag(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Nullable AnnotationsWebService.AnnotationDto body,
            @Parameter(description = "Optional id of the AnnotationSet this tag is being applied from; "
                    + "linkage is parked until the source-set → emitted-event audit link lands.")
            @QueryParam("annotationSetId") @Nullable Long annotationSetId,
            @Parameter(description = "The curator this write is being carried FOR, when an agent is carrying "
                    + "it. The authenticated credential stays the performer on the audit row; this names the "
                    + "person in charge. Agents and admins only — anyone else naming someone else is a 403.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf
    ) {
        return AnnotationsWebService.doAddDatasetAnnotation( datasetArgService, expressionExperimentService,
                ontologyTermValidator, ontologyValidationOlsFailClosed, datasetArg, body, annotationSetId, onBehalfOf );
    }

    @DELETE
    @Path("/{dataset}/annotations/{annotationId}")
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR') or hasAuthority('GROUP_ADMIN')")
    @Operation(summary = "Remove a single annotation tag from a dataset",
            description = "Removes the annotation with the given id from the dataset. Emits a "
                    + "TagRemovedEvent. Returns 404 if no such annotation exists on this dataset. "
                    + "Requires GROUP_CURATOR or GROUP_ADMIN.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "204", description = "Annotation removed."),
                    @ApiResponse(responseCode = "403", description = "The caller lacks curator privileges.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset or annotation does not exist on this dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response removeDatasetAnnotationTag(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the annotation to remove.") @PathParam("annotationId") Long annotationId,
            @Parameter(description = "The curator this write is being carried FOR, when an agent is carrying "
                    + "it. The authenticated credential stays the performer on the audit row; this names the "
                    + "person in charge. Agents and admins only — anyone else naming someone else is a 403.")
            @QueryParam("onBehalfOf") @Nullable String onBehalfOf
    ) {
        return AnnotationsWebService.doRemoveDatasetAnnotation( datasetArgService, expressionExperimentService,
                datasetArg, annotationId, onBehalfOf );
    }

    /**
     * Convert a wire {@link AnnotationTagInput} to a {@link Characteristic}, building a {@link Statement}
     * (with the "Statement" discriminator and the predicate / object pair) when any statement field is set,
     * else a plain {@link Characteristic}. Shared by the experiment- and sample-level annotation writes.
     * <p>
     * The wire's {@code value} / {@code valueUri} become the statement's subject — {@link Statement} aliases
     * subject &harr; value internally.
     */
    private static Characteristic tagToCharacteristic( AnnotationTagInput tag ) {
        if ( tag.hasStatementFields() ) {
            Statement s = Statement.Factory.newInstance();
            s.setCategory( tag.getCategory() );
            s.setCategoryUri( tag.getCategoryUri() );
            s.setSubject( tag.getValue() );
            if ( tag.getValueUri() != null ) {
                s.setSubjectUri( tag.getValueUri() );
            }
            s.setPredicate( tag.getPredicate() );
            s.setPredicateUri( tag.getPredicateUri() );
            s.setObject( tag.getObject() );
            s.setObjectUri( tag.getObjectUri() );
            s.setSecondPredicate( tag.getSecondPredicate() );
            s.setSecondPredicateUri( tag.getSecondPredicateUri() );
            s.setSecondObject( tag.getSecondObject() );
            s.setSecondObjectUri( tag.getSecondObjectUri() );
            s.setSupportingEvidence( serializeEvidence( tag.getSupportingEvidence() ) );
            String half = StatementUtils.describeHalfPair( s );
            if ( half != null ) {
                throw new BadRequestException( "Annotation '" + tag.getValue() + "' carries " + half
                        + ". A statement clause is a predicate and an object together; send both or neither." );
            }
            return s;
        } else {
            Characteristic c = Characteristic.Factory.newInstance();
            c.setCategory( tag.getCategory() );
            c.setCategoryUri( tag.getCategoryUri() );
            c.setValue( tag.getValue() );
            c.setValueUri( tag.getValueUri() );
            c.setSupportingEvidence( serializeEvidence( tag.getSupportingEvidence() ) );
            return c;
        }
    }

    /**
     * Ground-check the terms a tag write is about to ADD, and reject the whole call if any of them fails.
     * <p>
     * Only the items the write would add are walked, which is the rule the curation commit already follows.
     * {@code updateAnnotations} keeps a tag whose content matches one already stored, and the corpus holds
     * tags whose stored URI is malformed — 105 colon-form ones and 29 in the statement slots, measured
     * 2026-09-11 — so ground-checking the whole desired set would refuse a client the unrelated edit it came
     * to make. What counts as new is decided by {@link CharacteristicUtils#sameTag}, the predicate the
     * service diffs on.
     * <p>
     * These routes reach the four statement URI columns (predicate, object, and the second pair) and carried
     * no term check at all, while the identical payload on {@code PUT /datasets/{id}/curation} answers 400.
     *
     * @param arrayName the request-body array {@code desired} was read from, for the violation's location
     */
    private void validateNewTags( List<Characteristic> desired, Collection<AnnotationValueObject> stored, String arrayName ) {
        validateNewTags( ontologyTermValidator, ontologyValidationOlsFailClosed, desired, stored, arrayName );
    }

    /**
     * As {@link #validateNewTags(List, Collection, String)}, with the validator and the OLS fail-closed setting
     * passed in, for the tag write paths declared on {@code AnnotationsWebService}.
     */
    static void validateNewTags( OntologyTermValidator ontologyTermValidator, boolean ontologyValidationOlsFailClosed,
            List<Characteristic> desired, Collection<AnnotationValueObject> stored, String arrayName ) {
        List<Characteristic> storedTags = stored.stream()
                .map( DatasetsWebService::storedTagAsCharacteristic )
                .collect( Collectors.toList() );
        List<OntologyTermValidationException.Located> sink = new ArrayList<>();
        for ( int i = 0; i < desired.size(); i++ ) {
            Characteristic d = desired.get( i );
            if ( storedTags.stream().anyMatch( s -> CharacteristicUtils.sameTag( s, d ) ) ) {
                continue;
            }
            collectTermViolations( ontologyTermValidator, ontologyValidationOlsFailClosed, d,
                    arrayName + "[" + i + "]", null, sink, null );
        }
        if ( !sink.isEmpty() ) {
            throw new OntologyTermValidationException( sink );
        }
    }

    /**
     * A stored tag as a content-only {@link Statement}, for the {@link CharacteristicUtils#sameTag} comparison
     * in {@link #validateNewTags}.
     * <p>
     * The stored side is only reachable as a value object here: there is no OSIV in this tree, so the entity a
     * resource holds is detached and its characteristic set cannot be walked. Only the slots {@code sameTag}
     * reads are copied — ids and evidence are not part of tag identity. A stored plain tag reads as all-null on
     * the statement slots, which is how {@code sameTag} already treats a non-Statement, so one shape covers
     * both.
     * <p>
     * 🛑 The value object carries the read-time canonicalized URIs ({@link CharacteristicUtils#canonicalUri}),
     * so the comparison happens in the form the client was served and is echoing back.
     */
    private static Characteristic storedTagAsCharacteristic( AnnotationValueObject vo ) {
        Statement s = Statement.Factory.newInstance();
        s.setCategory( vo.getCategory() );
        s.setCategoryUri( vo.getCategoryUri() );
        s.setSubject( vo.getValue() );
        s.setSubjectUri( vo.getValueUri() );
        s.setPredicate( vo.getPredicate() );
        s.setPredicateUri( vo.getPredicateUri() );
        s.setObject( vo.getObject() );
        s.setObjectUri( vo.getObjectUri() );
        s.setSecondPredicate( vo.getSecondPredicate() );
        s.setSecondPredicateUri( vo.getSecondPredicateUri() );
        s.setSecondObject( vo.getSecondObject() );
        s.setSecondObjectUri( vo.getSecondObjectUri() );
        return s;
    }

    /**
     * Serialize the wire's supporting-evidence tree to the opaque JSON string Gemma stores. Null/empty
     * (including a JSON {@code null}) maps to a stored {@code null}, so a tag arriving without evidence
     * doesn't clobber any evidence already on a matched tag (see {@code updateAnnotations}).
     * <p>
     * Package-private rather than private because {@code AnnotationsWebService.annotationDtoToCharacteristic}
     * maps the same field off {@code AnnotationDto}. One definition, so the empty-array-collapses-to-null
     * rule cannot drift between the two write paths.
     */
    @Nullable
    static String serializeEvidence( @Nullable com.fasterxml.jackson.databind.JsonNode evidence ) {
        return CharacteristicUtils.serializeSupportingEvidence( evidence );
    }

    /**
     * Resolve a {@code {bioAssayId}} path param to its sample (the {@link BioMaterial}), validating that the
     * assay belongs to the path-derived dataset. Mirrors the addressing of the outlier endpoints — a "sample"
     * is addressed by its BioAssay id; characteristics live on the underlying BioMaterial. Throws
     * {@link NotFoundException} when the assay does not belong to the dataset so the caller cannot reach a
     * foreign sample through a dataset it can edit.
     */
    private BioMaterial resolveSampleBioMaterial( ExpressionExperiment ee, Long bioAssayId ) {
        ExpressionExperiment thawed = expressionExperimentService.thawBioAssays( ee );
        for ( BioAssay ba : thawed.getBioAssays() ) {
            if ( bioAssayId.equals( ba.getId() ) ) {
                BioMaterial bm = ba.getSampleUsed();
                return bioMaterialService.thaw( bm );
            }
        }
        throw new NotFoundException( "BioAssay " + bioAssayId + " does not belong to dataset " + thawed.getShortName() + "." );
    }

    private static Set<AnnotationValueObject> sampleAnnotationVos( BioMaterial bm ) {
        Set<AnnotationValueObject> vos = new HashSet<>();
        for ( Characteristic c : bm.getCharacteristics() ) {
            vos.add( new AnnotationValueObject( c, BioMaterial.class ) );
        }
        return vos;
    }

    @GET
    @Path("/{dataset}/samples/{bioAssayId}/characteristics")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the characteristics (tags) of a sample",
            description = "Returns the direct characteristics held by the sample's biomaterial, including the full "
                    + "Statement shape (predicate / object / second pair) for statement-backed tags. The sample is "
                    + "addressed by its BioAssay id (as in the outlier endpoints); characteristics live on the "
                    + "underlying biomaterial.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The sample's characteristics.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset or sample does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Set<AnnotationValueObject>> getSampleCharacteristics(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the sample (BioAssay).") @PathParam("bioAssayId") Long bioAssayId
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        BioMaterial bm = resolveSampleBioMaterial( ee, bioAssayId );
        return respond( sampleAnnotationVos( bm ) );
    }

    @PUT
    @Path("/{dataset}/samples/{bioAssayId}/characteristics")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Replace the characteristics (tags) of a sample",
            description = "Idempotent set-replace for the direct characteristics of the sample's biomaterial. The "
                    + "diff is computed by (category, categoryUri, value, valueUri) plus statement awareness; unchanged "
                    + "tags keep their identity, drops are removed, new ones are added with an `IC` evidence code. The "
                    + "sample is addressed by its BioAssay id. A single `ManualAnnotationEvent` is recorded on the "
                    + "owning experiment (sample tag edits surface on the experiment's history). Requires "
                    + "`ACL_SECURABLE_EDIT` on the dataset.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The sample's characteristics after the replacement.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The request body is missing or malformed.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "403", description = "The caller lacks edit permission on the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset or sample does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<Set<AnnotationValueObject>> updateSampleCharacteristics(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the sample (BioAssay).") @PathParam("bioAssayId") Long bioAssayId,
            @Nullable AnnotationsUpdateRequest body
    ) {
        if ( body == null || body.getAnnotations() == null ) {
            throw new BadRequestException( "A request body with an 'annotations' field is required (use an empty list to clear)." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        BioMaterial bm = resolveSampleBioMaterial( ee, bioAssayId );
        List<Characteristic> desired = new ArrayList<>( body.getAnnotations().size() );
        for ( AnnotationTagInput tag : body.getAnnotations() ) {
            if ( tag == null ) {
                throw new BadRequestException( "Annotation entries must not be null." );
            }
            if ( StringUtils.isBlank( tag.getCategory() ) ) {
                throw new BadRequestException( "Each annotation must have a non-blank 'category'." );
            }
            if ( StringUtils.isBlank( tag.getValue() ) ) {
                throw new BadRequestException( "Each annotation must have a non-blank 'value'." );
            }
            desired.add( tagToCharacteristic( tag ) );
        }
        validateNewTags( desired, sampleAnnotationVos( bm ), "annotations" );
        bioMaterialService.updateAnnotations( ee, bm, desired );
        return respond( sampleAnnotationVos( resolveSampleBioMaterial( ee, bioAssayId ) ) );
    }

    @POST
    @Path("/{dataset}/samples/{bioAssayId}/characteristics")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Add a characteristic (tag) to a sample",
            description = "Adds a single characteristic to the sample's biomaterial, accepting the full Statement "
                    + "shape (predicate / object / second pair). A `TagAddedEvent` is recorded on the owning "
                    + "experiment. Returns 409 if a tag with the same (category, value) already exists. Requires "
                    + "`ACL_SECURABLE_EDIT` on the dataset.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The characteristic as added.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The request body is missing or malformed.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "403", description = "The caller lacks edit permission on the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset or sample does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "A tag with the same (category, value) already exists on the sample.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<AnnotationValueObject> addSampleCharacteristic(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the sample (BioAssay).") @PathParam("bioAssayId") Long bioAssayId,
            @Nullable AnnotationTagInput body
    ) {
        if ( body == null ) {
            throw new BadRequestException( "A request body describing the tag is required." );
        }
        if ( StringUtils.isBlank( body.getCategory() ) ) {
            throw new BadRequestException( "The annotation must have a non-blank 'category'." );
        }
        if ( StringUtils.isBlank( body.getValue() ) ) {
            throw new BadRequestException( "The annotation must have a non-blank 'value'." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        BioMaterial bm = resolveSampleBioMaterial( ee, bioAssayId );
        Characteristic desired = tagToCharacteristic( body );
        validateNewTags( Collections.singletonList( desired ), sampleAnnotationVos( bm ), "annotation" );
        Characteristic created;
        try {
            created = bioMaterialService.addAnnotation( ee, bm, desired );
        } catch ( IllegalArgumentException e ) {
            // 409 Conflict for duplicate (category, value) — service throws IAE on dup.
            throw new ClientErrorException( e.getMessage(), Response.Status.CONFLICT, e );
        }
        return respond( new AnnotationValueObject( created, BioMaterial.class ) );
    }

    @DELETE
    @Path("/{dataset}/samples/{bioAssayId}/characteristics/{characteristicId}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Remove a characteristic (tag) from a sample",
            description = "Removes the characteristic with the given id from the sample's biomaterial. A "
                    + "`TagRemovedEvent` is recorded on the owning experiment. Returns 404 if the characteristic is "
                    + "not present on the sample. Requires `ACL_SECURABLE_EDIT` on the dataset.",
            security = { @SecurityRequirement(name = "basicAuth"), @SecurityRequirement(name = "cookieAuth") },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The characteristic that was removed.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "403", description = "The caller lacks edit permission on the dataset.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset, sample, or characteristic does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<AnnotationValueObject> removeSampleCharacteristic(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the sample (BioAssay).") @PathParam("bioAssayId") Long bioAssayId,
            @Parameter(description = "Identifier of the characteristic.") @PathParam("characteristicId") Long characteristicId
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        BioMaterial bm = resolveSampleBioMaterial( ee, bioAssayId );
        Characteristic removed = bioMaterialService.removeAnnotation( ee, bm, characteristicId );
        if ( removed == null ) {
            throw new NotFoundException( "Characteristic " + characteristicId + " is not present on sample (bioAssay " + bioAssayId + ")." );
        }
        return respond( new AnnotationValueObject( removed, BioMaterial.class ) );
    }

    /**
     * Retrieve all available quantitation types for a dataset.
     */
    @GET
    @Path("/{dataset}/quantitationTypes")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve quantitation types of a dataset",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's quantitation types.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<Set<QuantitationTypeValueObject>> getDatasetQuantitationTypes( @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg ) {
        return respond( datasetArgService.getQuantitationTypes( datasetArg ) );
    }

    /**
     * Request body for {@link #setDatasetQuantitationTypePreferred}. {@code preferred} defaults to {@code true}
     * when the body or field is omitted, matching the curation-UI "mark as preferred" button semantics.
     */
    public static class QuantitationTypePreferredRequest {
        @Nullable
        private Boolean preferred;

        @Nullable
        public Boolean getPreferred() {
            return preferred;
        }

        public void setPreferred( @Nullable Boolean preferred ) {
            this.preferred = preferred;
        }
    }

    /**
     * Mark a QuantitationType as the preferred one (within its vector-type bucket) for the given dataset.
     * <p>
     * Curation-UI workflow-step endpoint: the experiment-page "set preferred QT" button calls this. The
     * {@link ExpressionExperimentService#updateQuantitationType} handler takes care of the
     * "unmark every other QT of the same vector type" book-keeping and emits the appropriate
     * {@code PreferredDataChangedEvent}. Body may be omitted (defaults to {@code preferred=true}) or
     * supplied as {@code {"preferred": false}} to clear the flag.
     */
    @PATCH
    @Path("/{dataset}/quantitationTypes/{qtId}/preferred")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Set (or clear) a quantitation type's preferred flag",
            description = "Body: optional `{\"preferred\": true|false}` (defaults to `true`). Marks the named "
                    + "QT as preferred for its vector-type bucket on the given dataset; any other QT that was "
                    + "previously preferred in the same bucket is automatically unmarked. Returns the updated "
                    + "`QuantitationTypeValueObject`.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The quantitation type after its preferred flag changed.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The QT has no data vectors / no resolvable vector type.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset or quantitation type does not exist (or the QT does not belong to the dataset).",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<QuantitationTypeValueObject> setDatasetQuantitationTypePreferred(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the quantitation type.") @PathParam("qtId") Long qtId,
            @Nullable QuantitationTypePreferredRequest body
    ) {
        return doSetDatasetQuantitationTypePreferred( datasetArg, qtId, body );
    }

    /**
     * Request body for {@link #patchDatasetQuantitationType}. Every field is optional; a field left out (or
     * null) is unchanged, matching {@link CurationDetailsUpdateRequest}.
     * <p>
     * The descriptive fields say how the stored numbers are to be READ. They do not touch the numbers, and
     * correcting one is how a wrongly-recorded quantitation type gets fixed without replacing data.
     * <p>
     * {@code representation} and {@code isRecomputedFromRawData} are accepted by the parser only so they can be
     * refused with a reason: the first describes the stored values themselves rather than their interpretation,
     * and the second is provenance about what computed them.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class QuantitationTypePatchRequest {
        @Nullable
        @com.fasterxml.jackson.annotation.JsonAlias({ "is_preferred", "isPreferred" })
        private Boolean preferred;
        @Nullable
        private String name;
        @Nullable
        private String description;
        @Nullable
        private GeneralType generalType;
        @Nullable
        private StandardQuantitationType type;
        @Nullable
        private ScaleType scale;
        @Nullable
        @com.fasterxml.jackson.annotation.JsonAlias({ "is_ratio", "isRatio" })
        private Boolean ratio;
        @Nullable
        @com.fasterxml.jackson.annotation.JsonAlias({ "is_background_subtracted", "isBackgroundSubtracted" })
        private Boolean backgroundSubtracted;
        @Nullable
        @com.fasterxml.jackson.annotation.JsonAlias({ "is_normalized", "isNormalized" })
        private Boolean normalized;
        /* refused, not applied -- see the class javadoc */
        @Nullable
        private String representation;
        @Nullable
        @com.fasterxml.jackson.annotation.JsonAlias({ "is_recomputed_from_raw_data", "isRecomputedFromRawData" })
        private Boolean recomputedFromRawData;

        @Nullable
        public Boolean getPreferred() {
            return preferred;
        }

        public void setPreferred( @Nullable Boolean preferred ) {
            this.preferred = preferred;
        }

        @Nullable
        public String getName() {
            return name;
        }

        public void setName( @Nullable String name ) {
            this.name = name;
        }

        @Nullable
        public String getDescription() {
            return description;
        }

        public void setDescription( @Nullable String description ) {
            this.description = description;
        }

        @Nullable
        public GeneralType getGeneralType() {
            return generalType;
        }

        public void setGeneralType( @Nullable GeneralType generalType ) {
            this.generalType = generalType;
        }

        @Nullable
        public StandardQuantitationType getType() {
            return type;
        }

        public void setType( @Nullable StandardQuantitationType type ) {
            this.type = type;
        }

        @Nullable
        public ScaleType getScale() {
            return scale;
        }

        public void setScale( @Nullable ScaleType scale ) {
            this.scale = scale;
        }

        @Nullable
        public Boolean getRatio() {
            return ratio;
        }

        public void setRatio( @Nullable Boolean ratio ) {
            this.ratio = ratio;
        }

        @Nullable
        public Boolean getBackgroundSubtracted() {
            return backgroundSubtracted;
        }

        public void setBackgroundSubtracted( @Nullable Boolean backgroundSubtracted ) {
            this.backgroundSubtracted = backgroundSubtracted;
        }

        @Nullable
        public Boolean getNormalized() {
            return normalized;
        }

        public void setNormalized( @Nullable Boolean normalized ) {
            this.normalized = normalized;
        }

        @Nullable
        public String getRepresentation() {
            return representation;
        }

        public void setRepresentation( @Nullable String representation ) {
            this.representation = representation;
        }

        @Nullable
        public Boolean getRecomputedFromRawData() {
            return recomputedFromRawData;
        }

        public void setRecomputedFromRawData( @Nullable Boolean recomputedFromRawData ) {
            this.recomputedFromRawData = recomputedFromRawData;
        }
    }

    /**
     * Body-driven PATCH dispatcher for a quantitation type. Curation-UI calls
     * {@code PATCH /datasets/{id}/quantitationTypes/{qtId}} with {@code {"isPreferred": true}} instead of
     * routing through the {@code /preferred} suffix; this handler dispatches based on which fields are present.
     */
    @PATCH
    @Path("/{dataset}/quantitationTypes/{qtId}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Operation(summary = "Correct a quantitation type's record",
            description = "Changes what the stored numbers are SAID to be. It does not touch the numbers, so this "
                    + "is how a wrongly-recorded quantitation type is fixed without replacing data — the case it "
                    + "was built for is a pre-2018 Affymetrix `rma value` recorded as `LINEAR` when RMA output is "
                    + "log2.\n\n"
                    + "Every field is optional and only the ones present are changed: `name`, `description`, "
                    + "`generalType`, `type`, `scale`, `isRatio`, `isBackgroundSubtracted`, `isNormalized`. "
                    + "`isPreferred` is also accepted and delegates to the canonical `/preferred` handler, which "
                    + "does the unmark-the-other-one book-keeping and emits its own event.\n\n"
                    + "🛑 `representation` and `isRecomputedFromRawData` are refused rather than ignored. The first "
                    + "describes the stored values themselves — changing it would misdescribe the vectors rather "
                    + "than reinterpret them — and the second records what computed them.\n\n"
                    + "⚠️ Scale and type govern how downstream code transforms the data, so a correction here "
                    + "changes later results. The change is recorded as an update event naming the old and new "
                    + "values.",
            security = { @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" }) },
            responses = {
                    @ApiResponse(responseCode = "200", description = "The quantitation type after the correction.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "The patch body is empty or invalid.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset or quantitation type does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<QuantitationTypeValueObject> patchDatasetQuantitationType(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the quantitation type.") @PathParam("qtId") Long qtId,
            @Nullable QuantitationTypePatchRequest body
    ) {
        if ( body == null ) {
            throw new BadRequestException( "PATCH body must include at least one supported field." );
        }
        if ( body.getRepresentation() != null ) {
            throw new BadRequestException( "`representation` describes the stored values, not how to read them, "
                    + "so it cannot be patched: changing it would misdescribe the vectors. Reload or recompute the "
                    + "data instead." );
        }
        if ( body.getRecomputedFromRawData() != null ) {
            throw new BadRequestException( "`isRecomputedFromRawData` records what computed this quantitation type, "
                    + "so it is set by the computation rather than by hand." );
        }

        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        QuantitationType qt = quantitationTypeService.loadById( qtId, ee );
        if ( qt == null ) {
            throw new NotFoundException( "Quantitation type " + qtId + " does not belong to dataset " + ee.getShortName() + "." );
        }

        // Only fields that are present are touched, and each one that actually moves is named in the audit note --
        // scale and type decide how downstream code transforms the data, so "what did it say before" is the
        // question anyone reading this later will have.
        List<String> changes = new ArrayList<>();
        if ( body.getName() != null && !body.getName().equals( qt.getName() ) ) {
            changes.add( String.format( "name %s -> %s", qt.getName(), body.getName() ) );
            qt.setName( body.getName() );
        }
        if ( body.getDescription() != null && !body.getDescription().equals( qt.getDescription() ) ) {
            changes.add( "description updated" );
            qt.setDescription( body.getDescription() );
        }
        if ( body.getGeneralType() != null && body.getGeneralType() != qt.getGeneralType() ) {
            changes.add( String.format( "generalType %s -> %s", qt.getGeneralType(), body.getGeneralType() ) );
            qt.setGeneralType( body.getGeneralType() );
        }
        if ( body.getType() != null && body.getType() != qt.getType() ) {
            changes.add( String.format( "type %s -> %s", qt.getType(), body.getType() ) );
            qt.setType( body.getType() );
        }
        if ( body.getScale() != null && body.getScale() != qt.getScale() ) {
            changes.add( String.format( "scale %s -> %s", qt.getScale(), body.getScale() ) );
            qt.setScale( body.getScale() );
        }
        if ( body.getRatio() != null && body.getRatio() != qt.getIsRatio() ) {
            changes.add( String.format( "isRatio %s -> %s", qt.getIsRatio(), body.getRatio() ) );
            qt.setIsRatio( body.getRatio() );
        }
        if ( body.getBackgroundSubtracted() != null && body.getBackgroundSubtracted() != qt.getIsBackgroundSubtracted() ) {
            changes.add( String.format( "isBackgroundSubtracted %s -> %s", qt.getIsBackgroundSubtracted(), body.getBackgroundSubtracted() ) );
            qt.setIsBackgroundSubtracted( body.getBackgroundSubtracted() );
        }
        if ( body.getNormalized() != null && body.getNormalized() != qt.getIsNormalized() ) {
            changes.add( String.format( "isNormalized %s -> %s", qt.getIsNormalized(), body.getNormalized() ) );
            qt.setIsNormalized( body.getNormalized() );
        }

        if ( changes.isEmpty() && body.getPreferred() == null ) {
            throw new BadRequestException( "PATCH body must include at least one supported field, and each field "
                    + "supplied must differ from what the quantitation type already records." );
        }

        if ( !changes.isEmpty() ) {
            // Not through updateQuantitationType: that path reads the preferred flag and would emit a
            // PreferredDataChangedEvent for a change that left preference alone.
            quantitationTypeService.update( qt );
            auditTrailService.addUpdateEvent( ee, String.format( "Quantitation type %d (%s): %s.",
                    qt.getId(), qt.getName(), String.join( ", ", changes ) ) );
        }

        if ( body.getPreferred() != null ) {
            QuantitationTypePreferredRequest preferredBody = new QuantitationTypePreferredRequest();
            preferredBody.setPreferred( body.getPreferred() );
            return doSetDatasetQuantitationTypePreferred( datasetArg, qtId, preferredBody );
        }
        return respond( new QuantitationTypeValueObject( qt, ee, quantitationTypeService.getDataVectorType( qt ) ) );
    }

    private ResponseDataObject<QuantitationTypeValueObject> doSetDatasetQuantitationTypePreferred(
            DatasetArg<?> datasetArg, Long qtId, @Nullable QuantitationTypePreferredRequest body
    ) {
        boolean preferred = body == null || body.getPreferred() == null || body.getPreferred();
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        QuantitationType qt = quantitationTypeService.loadById( qtId, ee );
        if ( qt == null ) {
            throw new NotFoundException( "Quantitation type " + qtId + " does not belong to dataset " + ee.getShortName() + "." );
        }
        Class<? extends DataVector> vectorType = quantitationTypeService.getDataVectorType( qt );
        if ( vectorType == null ) {
            throw new BadRequestException( "Quantitation type " + qtId + " has no resolvable vector type "
                    + "(likely no data vectors); cannot toggle its preferred flag." );
        }
        // Capture the previous preferred QT in this vector-type bucket so the write service can emit the
        // appropriate audit event (PreferredRawDataChangedEvent / PreferredSingleCellDataChangedEvent).
        QuantitationType previousPreferred = null;
        for ( QuantitationType other : ee.getQuantitationTypes() ) {
            if ( !other.equals( qt ) ) {
                Class<? extends DataVector> otherVt = quantitationTypeService.getDataVectorType( other );
                if ( otherVt != null && otherVt.equals( vectorType ) && other.isPreferred( vectorType ) ) {
                    previousPreferred = other;
                    break;
                }
            }
        }
        qt.setIsPreferred( preferred, vectorType );
        expressionExperimentService.updateQuantitationType( ee, qt, previousPreferred );
        return respond( new QuantitationTypeValueObject( qt, ee, vectorType ) );
    }

    /**
     * Retrieve the single-cell dimension for a given quantitation type.
     */
    @GZIP
    @GET
    @Produces({ MediaType.APPLICATION_JSON, TEXT_TAB_SEPARATED_VALUES_UTF8 })
    @Path("/{dataset}/singleCellDimension")
    @Operation(summary = "Retrieve a single-cell dimension of a single-cell dataset", responses = {
            @ApiResponse(responseCode = "200", description = "The single-cell dimension, as JSON or as TSV depending on the negotiated media type.", content = {
                    @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseDataObjectSingleCellDimensionValueObject.class)),
                    @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8, schema = @Schema(type = "string"), examples = { @ExampleObject("classpath:/restapidocs/examples/dataset-single-cell-dimension.tsv") })
            })
    })
    public Object getDatasetSingleCellDimension(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the quantitation type. Defaults to the dataset's preferred one.") @QueryParam("quantitationType") QuantitationTypeArg<?> qtArg,
            @Parameter(description = "Exclude cell IDs from the output") @QueryParam("exclude") ExcludeArg<SingleCellDimensionValueObject> excludeArg,
            @Parameter(description = "Use numerical BioAssay identifier", hidden = true) @QueryParam("useBioAssayId") @DefaultValue("false") Boolean useBioAssayIds,
            @Context HttpHeaders headers
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        QuantitationType qt;
        if ( qtArg == null ) {
            qt = singleCellExpressionExperimentService.getPreferredSingleCellQuantitationType( ee )
                    .orElseThrow( () -> new NotFoundException( ee.getShortName() + " does not have a preferred single-cell quantitation type." ) );
        } else {
            qt = quantitationTypeArgService.getEntity( qtArg, ee, SingleCellExpressionDataVector.class );
        }
        MediaType negotiate = negotiate( headers, MediaType.APPLICATION_JSON_TYPE, TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE );
        if ( negotiate.equals( TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE ) ) {
            if ( excludeArg != null ) {
                throw new BadRequestException( "The 'exclude' query parameter cannot be used with the TSV output." );
            }
            SingleCellDimension dimension = singleCellExpressionExperimentService.getSingleCellDimensionWithCellLevelCharacteristics( ee, qt );
            if ( dimension == null ) {
                throw new NotFoundException( "No single-cell dimension found for " + ee.getShortName() + " and " + qt.getName() + "." );
            }
            return ( StreamingOutput ) output -> {
                CellLevelCharacteristicsWriter writer = new CellLevelCharacteristicsWriter();
                writer.setUseBioAssayIds( useBioAssayIds );
                try ( Writer w = new OutputStreamWriter( output, StandardCharsets.UTF_8 ) ) {
                    writer.write( dimension, w );
                }
            };
        } else {
            SingleCellDimension dimension;
            Set<String> excludedFields;
            if ( excludeArg == null ) {
                excludedFields = Collections.emptySet();
            } else {
                excludedFields = excludeArg.getValue( SCD_ALLOWED_EXCLUDE_FIELDS );
            }
            if ( excludedFields.contains( "cellIds" ) ) {
                boolean includeBioAssays = !excludedFields.contains( "bioAssayIds" );
                // we can go extra-fast if both are excluded
                boolean includeIndices = !( excludedFields.contains( "cellTypeAssignments.cellTypeIds" ) && excludedFields.contains( "cellLevelCharacteristics.characteristicIds" ) );
                SingleCellExpressionExperimentService.SingleCellDimensionInitializationConfig initializationConfig = SingleCellExpressionExperimentService.SingleCellDimensionInitializationConfig.builder()
                        .includeBioAssays( includeBioAssays )
                        .includeCtas( true )
                        .includeClcs( true )
                        .includeProtocol( true )
                        .includeCharacteristics( true )
                        .includeIndices( includeIndices )
                        .build();
                dimension = singleCellExpressionExperimentService.getSingleCellDimensionWithoutCellIds( ee, qt, initializationConfig );
            } else {
                dimension = singleCellExpressionExperimentService.getSingleCellDimensionWithCellLevelCharacteristics( ee, qt );
            }
            if ( dimension == null ) {
                throw new NotFoundException( "No single-cell dimension found for " + ee.getShortName() + " and " + qt.getName() + "." );
            }
            return respond( new SingleCellDimensionValueObject( dimension, excludedFields.contains( "bioAssayIds" ), excludedFields.contains( "cellTypeAssignments.cellTypeIds" ), excludedFields.contains( "cellLevelCharacteristics.characteristicIds" ) ) );
        }
    }

    @GZIP
    @GET
    @Produces({ MediaType.APPLICATION_JSON, TEXT_TAB_SEPARATED_VALUES_UTF8 })
    @Path("/{dataset}/cellTypeAssignment")
    @Operation(summary = "Retrieve a cell-type assignment of a single-cell dataset", responses = {
            @ApiResponse(responseCode = "200", description = "The cell-type assignment, as JSON or as TSV depending on the negotiated media type.", content = {
                    @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseDataObjectCellTypeAssignmentValueObject.class)),
                    @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8, schema = @Schema(type = "string"), examples = { @ExampleObject("classpath:/restapidocs/examples/dataset-cell-type-assignment.tsv") })
            }),
            @ApiResponse(responseCode = "404",
                    description = "If the dataset, quantitation type or cell type assignment does not exist, or if a preferred cell type assignment is requested but none is available.",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class)))
    })
    public Object getDatasetCellTypeAssignment(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the quantitation type. Defaults to the dataset's preferred one.") @QueryParam("quantitationType") QuantitationTypeArg<?> qtArg,
            // TODO: implement CellTypeAssignmentArg
            @Parameter(description = "The name of the cell type assignment to retrieve. If left unset, this the preferred one is returned.") @QueryParam("cellTypeAssignment") String ctaName,
            @Parameter(description = "The protocol of the cell type assignment to retrieve. This cannot be used in combination with `cellTypeAssignment`.") @QueryParam("protocol") String protocolName,
            @Parameter(description = "Exclude `cellTypeIds`, the one-entry-per-cell array, from the output. The per-cell-type tally in `numberOfAssignedCellsByCellType` is unaffected, so a client that only needs the counts can drop the array.")
            @QueryParam("exclude") ExcludeArg<CellTypeAssignmentValueObject> excludeArg,
            @Parameter(description = "Use numerical BioAssay identifier", hidden = true) @QueryParam("useBioAssayId") @DefaultValue("false") Boolean useBioAssayId,
            @Context HttpHeaders headers
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        QuantitationType qt;
        if ( qtArg == null ) {
            qt = singleCellExpressionExperimentService.getPreferredSingleCellQuantitationType( ee )
                    .orElseThrow( () -> new NotFoundException( ee.getShortName() + " does not have a preferred single-cell quantitation type." ) );
        } else {
            qt = quantitationTypeArgService.getEntity( qtArg, ee, SingleCellExpressionDataVector.class );
        }
        // Only the TSV output reads the cell ids. Loading them costs about 4 s for 3.7 million cells
        // (MSSM_Cohort, 2026-09-18), which the JSON output was paying for an 880-byte response.
        MediaType negotiate = negotiate( headers, MediaType.APPLICATION_JSON_TYPE, TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE );
        SingleCellDimension dimension = negotiate.equals( TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                ? singleCellExpressionExperimentService.getSingleCellDimension( ee, qt )
                : singleCellExpressionExperimentService.getSingleCellDimensionWithoutCellIds( ee, qt );
        if ( dimension == null ) {
            throw new NotFoundException( "No single-cell dimension found for " + ee.getShortName() + " and " + qt.getName() + "." );
        }
        CellTypeAssignment cta;
        if ( protocolName != null ) {
            Collection<CellTypeAssignment> found = singleCellExpressionExperimentService.getCellTypeAssignmentByProtocol( ee, qt, protocolName );
            if ( found.isEmpty() ) {
                throw new NotFoundException( "No cell type assignment with protocol " + protocolName + " found for " + ee.getShortName() + " and " + qt.getName() + "." );
            } else if ( found.size() > 1 ) {
                throw new IllegalArgumentException( "There is more than one cell type assignment with protocol " + protocolName + " for " + ee.getShortName() + " and " + qt.getName() + ". Please specify the name of the cell type assignment to retrieve." );
            } else {
                cta = found.iterator().next();
            }
        } else if ( ctaName != null ) {
            cta = singleCellExpressionExperimentService.getCellTypeAssignment( ee, qt, ctaName );
            if ( cta == null ) {
                throw new NotFoundException( "No cell type assignment with name " + ctaName + " found for " + ee.getShortName() + " and " + qt.getName() + "." );
            }
        } else {
            cta = singleCellExpressionExperimentService.getPreferredCellTypeAssignment( ee, qt )
                    .orElseThrow( () -> new NotFoundException( "No preferred cell type assignment found for " + ee.getShortName() + " and " + qt.getName() + "." ) );
        }
        if ( negotiate.equals( TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE ) ) {
            if ( excludeArg != null ) {
                throw new BadRequestException( "The 'exclude' query parameter cannot be used with the TSV output." );
            }
            return ( StreamingOutput ) output -> {
                try ( Writer w = new OutputStreamWriter( output, StandardCharsets.UTF_8 ) ) {
                    CellLevelCharacteristicsWriter writer = new CellLevelCharacteristicsWriter();
                    writer.setUseBioAssayIds( useBioAssayId );
                    writer.write( cta, dimension, w );
                }
            };
        } else {
            boolean excludeCellTypeIds = excludeArg != null
                    && excludeArg.getValue( CTA_ALLOWED_EXCLUDE_FIELDS ).contains( "cellTypeIds" );
            return respond( new CellTypeAssignmentValueObject( cta, excludeCellTypeIds ) );
        }
    }

    @GZIP
    @GET
    @Produces({ MediaType.APPLICATION_JSON, TEXT_TAB_SEPARATED_VALUES_UTF8 })
    @Path("/{dataset}/cellLevelCharacteristics")
    @Operation(summary = "Retrieve all other cell-level characteristics of a single-cell dataset",
            description = "Despite the name, a cell-level characteristic is a grouping of cells, not a value per cell. "
                    + "`characteristics` lists the distinct labels (for example `mito_outlier` `true` and `false`), and "
                    + "`characteristicIds` gives, for each cell of the single-cell dimension, the id of its label, or "
                    + "null when it has none. A continuous per-cell measurement does not fit this shape: every distinct "
                    + "value would become its own label.", responses = {
            @ApiResponse(responseCode = "200", description = "The cell-level characteristics, as JSON or as TSV depending on the negotiated media type. Each is a grouping of cells, not a value per cell.", content = {
                    @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseDataObjectListCellLevelCharacteristicsValueObject.class)),
                    @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8, schema = @Schema(type = "string"), examples = { @ExampleObject("classpath:/restapidocs/examples/dataset-cell-level-characteristics.tsv") })
            })
    })
    public Object getDatasetCellLevelCharacteristics(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the quantitation type. Defaults to the dataset's preferred one.") @QueryParam("quantitationType") QuantitationTypeArg<?> qtArg,
            @Context HttpHeaders headers
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        QuantitationType qt;
        if ( qtArg == null ) {
            qt = singleCellExpressionExperimentService.getPreferredSingleCellQuantitationType( ee )
                    .orElseThrow( () -> new NotFoundException( ee.getShortName() + " does not have a preferred single-cell quantitation type." ) );
        } else {
            qt = quantitationTypeArgService.getEntity( qtArg, ee, SingleCellExpressionDataVector.class );
        }
        // As for cellTypeAssignment: only the TSV output reads the cell ids.
        MediaType negotiate = negotiate( headers, MediaType.APPLICATION_JSON_TYPE, TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE );
        SingleCellDimension dimension = negotiate.equals( TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                ? singleCellExpressionExperimentService.getSingleCellDimensionWithCellLevelCharacteristics( ee, qt )
                : singleCellExpressionExperimentService.getSingleCellDimensionWithoutCellIds( ee, qt,
                SingleCellExpressionExperimentService.SingleCellDimensionInitializationConfig.builder()
                        .includeClcs( true )
                        .includeCharacteristics( true )
                        .includeIndices( true )
                        .build() );
        if ( dimension == null ) {
            throw new NotFoundException( "No single-cell dimension found for " + ee.getShortName() + " and " + qt.getName() + "." );
        }
        if ( negotiate.equals( TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE ) ) {
            return ( StreamingOutput ) output -> {
                try ( Writer w = new OutputStreamWriter( output, StandardCharsets.UTF_8 ) ) {
                    CellLevelCharacteristicsWriter writer = new CellLevelCharacteristicsWriter();
                    writer.write( dimension.getCellLevelCharacteristics(), dimension, w );
                }
            };
        } else {
            return respond( dimension.getCellLevelCharacteristics().stream()
                    .map( clc -> new CellLevelCharacteristicsValueObject( clc, false ) )
                    .collect( Collectors.toList() ) );
        }
    }

    private static final String DATA_TSV_OUTPUT_DESCRIPTION = "The following columns are available: Probe, Sequence, GeneSymbol, GeneName, GemmaId, NCBIid followed by one column per sample. GeneSymbol, GeneName, GemmaId and NCBIid are optional.";

    /**
     * Retrieves the data for the given dataset.
     * <p>
     * The returned TSV format contains the following columns:
     *
     * <ul>
     *     <li>Probe</li>
     *     <li>Sequence</li>
     *     <li>GeneSymbol (optional)</li>
     *     <li>GeneName (optional)</li>
     *     <li>GemmaId (optional)</li>
     *     <li>NCBIid (optional)</li>
     * </ul>
     *
     * followed by one column per sample.
     * <p>
     * <b>Note:</b> Additional gene information is only available if the corresponding platform's annotations has been dumped
     * on-disk.
     *
     * @param datasetArg can either be the ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                   is more efficient. Only datasets that user has access to will be available.
     * @param filterData return filtered the expression data.
     */
    @GZIP(mediaTypes = TEXT_TAB_SEPARATED_VALUES_UTF8, alreadyCompressed = true)
    @GET
    @Path("/{dataset}/data")
    @Produces(TEXT_TAB_SEPARATED_VALUES_UTF8)
    @Operation(summary = "Retrieve processed expression data of a dataset",
            description = "This endpoint is deprecated and getDatasetProcessedExpression() should be used instead. " + DATA_TSV_OUTPUT_DESCRIPTION,
            responses = {
                    @ApiResponse(responseCode = "200", description = "The processed expression matrix as a tab-separated file.", content = @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8,
                            schema = @Schema(type = "string"),
                            examples = { @ExampleObject("classpath:/restapidocs/examples/dataset-data.tsv") })),
                    @ApiResponse(responseCode = "204", description = "The dataset expression matrix is empty."),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) },
            deprecated = true)
    public Response getDatasetExpression( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg, // Required
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("false") Boolean filterData, // Optional, default false
            @Parameter(hidden = true) @QueryParam("download") @DefaultValue("false") Boolean download,
            @Parameter(hidden = true) @QueryParam("force") @DefaultValue("false") Boolean force
    ) {
        return getDatasetProcessedExpression( datasetArg, filterData, download, force );
    }

    /**
     * Retrieve processed expression data.
     * <p>
     * The payload is transparently compressed via a <code>Content-Encoding</code> header and streamed to avoid dumping
     * the whole payload in memory.
     */
    @GZIP(mediaTypes = TEXT_TAB_SEPARATED_VALUES_UTF8, alreadyCompressed = true)
    @GET
    @Path("/{dataset}/data/processed")
    @Costly("vectors")
    @Produces(TEXT_TAB_SEPARATED_VALUES_UTF8)
    @Operation(summary = "Retrieve processed expression data of a dataset",
            description = DATA_TSV_OUTPUT_DESCRIPTION,
            responses = {
                    @ApiResponse(responseCode = "200", description = "The processed expression matrix as a tab-separated file.", content = @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8,
                            schema = @Schema(type = "string"),
                            examples = { @ExampleObject("classpath:/restapidocs/examples/dataset-processed-data.tsv") })),
                    @ApiResponse(responseCode = "204", description = "The dataset expression matrix is empty. Only applicable if filter is set to true."),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "503", description = ApiDocs.CAPACITY_503_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response getDatasetProcessedExpression(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("false") Boolean filtered,
            @Parameter(hidden = true) @QueryParam("download") @DefaultValue("false") Boolean download,
            @Parameter(hidden = true) @QueryParam("force") @DefaultValue("false") Boolean force
    ) {
        if ( force ) {
            checkIsAdmin();
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( !expressionExperimentService.hasProcessedExpressionData( ee ) ) {
            throw new NotFoundException( ee.getShortName() + " does not have any processed vectors." );
        }
        // Async-build pattern (mirrors the single-cell /data/singleCell endpoint): short-timeout cache probe via
        // getDataFile + sendfile if hot; otherwise kick the matrix build onto expressionDataFileTaskExecutor and
        // stream the data in-band so the caller doesn't block on the 30-120s cold matrix-build TTFB. Force-rewrite
        // skips the cache probe so the admin path stays deterministic.
        if ( !force ) {
            try ( LockedPath p = expressionDataFileService.getDataFile( getDataOutputFilename( ee, filtered, TABULAR_BULK_DATA_FILE_SUFFIX ), false, 5, TimeUnit.SECONDS ) ) {
                if ( Files.exists( p.getPath() ) ) {
                    String filename = download ? p.getPath().getFileName().toString() : FilenameUtils.removeExtension( p.getPath().getFileName().toString() );
                    return sendfile( p.getPath() )
                            .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                            .header( "Content-Disposition", "attachment; filename=\"" + filename + "\"" )
                            .build();
                }
            } catch ( TimeoutException e ) {
                // file is locked by another writer — fall through to stream
                log.warn( "Processed data for " + ee.getShortName() + " is locked, will stream instead." );
            } catch ( IOException e ) {
                log.error( "Failed to probe processed data cache for " + ee + ", will stream instead.", e );
            } catch ( InterruptedException e ) {
                Thread.currentThread().interrupt();
                throw new InternalServerErrorException( e );
            }
        }
        if ( !expressionExperimentService.hasProcessedExpressionData( ee ) ) {
            // re-check defensively after the cache probe (cheap)
            throw new NotFoundException( ee.getShortName() + " does not have any processed vectors." );
        }
        // One build, two consumers: stream in-band so the caller doesn't block on the full matrix build,
        // and populate the cache file for the next caller from the SAME pass. This replaces the
        // fire-and-forget executor build that raced the in-band stream and did the whole matrix —
        // vector fetch, platform thaw, annotation read — twice per cold request (2026-08-19 baseline:
        // both builds visible in the DAO thaw warnings, two seconds apart). A caller that disconnects
        // mid-stream does not abort the cache build, so the cold path still heals behind an impatient
        // client; a concurrent builder degrades this to a plain stream, as before.
        String filename = download ? getDataOutputFilename( ee, filtered, TABULAR_BULK_DATA_FILE_SUFFIX ) : FilenameUtils.removeExtension( getDataOutputFilename( ee, filtered, TABULAR_BULK_DATA_FILE_SUFFIX ) );
        return Response.ok( ( StreamingOutput ) output -> {
                    try ( Writer writer = new OutputStreamWriter( GzipUtils.newGzipOutputStream( output ), StandardCharsets.UTF_8 ) ) {
                        expressionDataFileService.streamAndWriteProcessedExpressionData( ee, filtered, force,
                                writer, true );
                    } catch ( NoDesignElementsException ex ) {
                        // streaming has already started; we cannot downgrade to 204, just truncate the body
                        log.warn( "Processed data for " + ee + " is empty after filtering; truncating stream.", ex );
                    } catch ( FilteringException ex ) {
                        // this is a bit unfortunate, because it's too late for producing an error response
                        throw new RuntimeException( ex );
                    }
                } )
                .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                .header( "Content-Disposition", "attachment; filename=\"" + filename + "\"" )
                .build();
    }

    /**
     * Retrieve raw expression data.
     * <p>
     * The payload is transparently compressed via a <code>Content-Encoding</code> header and streamed to avoid dumping
     * the whole payload in memory.
     */
    @GZIP(mediaTypes = TEXT_TAB_SEPARATED_VALUES_UTF8, alreadyCompressed = true)
    @GET
    @Path("/{dataset}/data/raw")
    @Costly("vectors")
    @Produces(TEXT_TAB_SEPARATED_VALUES_UTF8)
    @Operation(summary = "Retrieve raw expression data of a dataset",
            description = DATA_TSV_OUTPUT_DESCRIPTION,
            responses = {
                    @ApiResponse(responseCode = "200", description = "The raw expression matrix as a tab-separated file.", content = @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8,
                            schema = @Schema(type = "string"),
                            examples = { @ExampleObject("classpath:/restapidocs/examples/dataset-raw-data.tsv") })),
                    @ApiResponse(responseCode = "404", description = "Either the dataset or the quantitation type do not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "503", description = ApiDocs.CAPACITY_503_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response getDatasetRawExpression(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the quantitation type. Defaults to the dataset's preferred one.") @QueryParam("quantitationType") QuantitationTypeArg<?> quantitationTypeArg,
            @Parameter(hidden = true) @QueryParam("download") @DefaultValue("false") Boolean download,
            @Parameter(hidden = true) @QueryParam("force") @DefaultValue("false") Boolean force
    ) {
        if ( force ) {
            checkIsAdmin();
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        QuantitationType qt;
        if ( quantitationTypeArg != null ) {
            qt = quantitationTypeArgService.getEntity( quantitationTypeArg, ee, RawExpressionDataVector.class );
        } else {
            qt = expressionExperimentService.getPreferredQuantitationType( ee )
                    .orElseThrow( () -> new NotFoundException( String.format( "No preferred quantitation type could be found for raw expression data data of %s.", ee ) ) );
        }
        // Async-build pattern (mirrors /data/singleCell): short-timeout cache probe + sendfile if hot; otherwise
        // fire-and-forget the disk write onto expressionDataFileTaskExecutor and stream the data in-band so the
        // caller doesn't block on the matrix build.
        if ( !force ) {
            try ( LockedPath p = expressionDataFileService.getDataFile( getDataOutputFilename( ee, qt, TABULAR_BULK_DATA_FILE_SUFFIX ), false, 5, TimeUnit.SECONDS ) ) {
                if ( Files.exists( p.getPath() ) ) {
                    String filename = download ? p.getPath().getFileName().toString() : FilenameUtils.removeExtension( p.getPath().getFileName().toString() );
                    return sendfile( p.getPath() )
                            .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                            .header( "Content-Disposition", "attachment; filename=\"" + filename + "\"" )
                            .build();
                }
            } catch ( TimeoutException e ) {
                log.warn( "Raw data for " + qt + " is locked, will stream instead." );
            } catch ( IOException e ) {
                log.error( "Failed to probe raw data cache for " + qt + ", will stream instead.", e );
            } catch ( InterruptedException e ) {
                Thread.currentThread().interrupt();
                throw new InternalServerErrorException( e );
            }
        }
        // One build, two consumers — same tee as the processed endpoint above: the in-band stream and
        // the cache file are fed from a single pass instead of racing two full builds per cold request.
        String filename = getDataOutputFilename( ee, qt, TABULAR_BULK_DATA_FILE_SUFFIX );
        return Response.ok( ( StreamingOutput ) output -> {
                    try ( Writer writer = new OutputStreamWriter( GzipUtils.newGzipOutputStream( output ), StandardCharsets.UTF_8 ) ) {
                        expressionDataFileService.streamAndWriteRawExpressionData( ee, qt, force, writer, true );
                    }
                } )
                .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                .header( "Content-Disposition", "attachment; filename=\"" + ( download ? filename : FilenameUtils.removeExtension( filename ) ) + "\"" )
                .build();
    }

    /**
     * Retrieve the differential-expression analysis archive for a dataset.
     * <p>
     * Builds (or, on cache hit, locates) the ZIP archive containing the analysis result + per-result-set contrast
     * files for a single differential-expression analysis on this dataset, and sendfile-s the cached file directly.
     * <p>
     * The archive is generated lazily on first access by {@link ExpressionDataFileService#writeOrLocateDiffExAnalysisArchiveFile};
     * subsequent accesses skip the rebuild.
     * <p>
     * If the dataset has more than one differential-expression analysis, the caller must disambiguate by passing
     * {@code analysisId}; otherwise the response is 409 Conflict.
     */
    @GET
    @Path("/{dataset}/data/dea")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    @Operation(summary = "Retrieve the differential expression analysis archive of a dataset",
            description = "Returns a ZIP archive (one per analysis) containing the analysis result and per-result-set "
                    + "contrast files. The archive is cached on disk under <dataDir> and rebuilt on first access; "
                    + "for datasets with multiple differential-expression analyses, pass `analysisId` to select one.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The differential expression analysis archive, as a binary download.", content = @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM,
                            schema = @Schema(type = "string", format = "binary"))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not have any differential-expression analyses, or the supplied analysis ID does not belong to this dataset.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "409", description = "The dataset has more than one differential-expression analysis; pass `analysisId` to select one.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response getDatasetDiffExAnalysisArchive(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the differential-expression analysis to retrieve. Required when the dataset has more than one analysis.") @QueryParam("analysisId") Long analysisId,
            @Parameter(hidden = true) @QueryParam("download") @DefaultValue("false") Boolean download,
            @Parameter(hidden = true) @QueryParam("force") @DefaultValue("false") Boolean force
    ) {
        if ( force ) {
            checkIsAdmin();
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        DifferentialExpressionAnalysis analysis;
        if ( analysisId != null ) {
            analysis = differentialExpressionAnalysisService.findByExperimentAndAnalysisId( ee, true, analysisId );
            if ( analysis == null ) {
                throw new NotFoundException( "No differential-expression analysis with ID " + analysisId + " was found for " + ee.getShortName() + "." );
            }
        } else {
            Collection<DifferentialExpressionAnalysis> analyses = differentialExpressionAnalysisService.findByExperiment( ee, true );
            if ( analyses.isEmpty() ) {
                throw new NotFoundException( ee.getShortName() + " does not have any differential-expression analyses." );
            }
            if ( analyses.size() > 1 ) {
                throw new ClientErrorException( ee.getShortName() + " has " + analyses.size() + " differential-expression analyses; pass ?analysisId= to select one.", Response.Status.CONFLICT );
            }
            analysis = analyses.iterator().next();
        }
        try ( LockedPath p = expressionDataFileService.writeOrLocateDiffExAnalysisArchiveFile( analysis, force ) ) {
            String filename = p.getPath().getFileName().toString();
            return sendfile( p.getPath() )
                    .type( MediaType.APPLICATION_OCTET_STREAM_TYPE )
                    .header( "Content-Disposition", "attachment; filename=\"" + filename + "\"" )
                    .build();
        } catch ( IOException e ) {
            log.error( "Failed to locate or create the DEA archive for " + analysis + ".", e );
            throw new InternalServerErrorException( e );
        }
    }

    @GZIP(mediaTypes = TEXT_TAB_SEPARATED_VALUES_UTF8, alreadyCompressed = true)
    @GET
    @Path("/{dataset}/data/singleCell")
    @Produces({ APPLICATION_10X_MEX, TEXT_TAB_SEPARATED_VALUES_UTF8 + ";q=0.9" })
    @Operation(summary = "Retrieve single-cell expression data of a dataset",
            responses = {
                    @ApiResponse(responseCode = "200",
                            description = "The single-cell expression data, as a 10x MEX archive or as a tab-separated file depending on the negotiated media type.",
                            content = {
                                    @Content(mediaType = APPLICATION_10X_MEX, schema = @Schema(description = "Sample files are bundled in a TAR archive according to the 10x MEX format.", type = "string", format = "binary", externalDocs = @ExternalDocumentation(url = "https://www.10xgenomics.com/support/software/cell-ranger/latest/analysis/outputs/cr-outputs-mex-matrices")),
                                            examples = { @ExampleObject("classpath:/restapidocs/examples/dataset-single-cell-data.mex") }),
                                    @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8 + "; q=0.9", schema = @Schema(type = "string"),
                                            examples = { @ExampleObject("classpath:/restapidocs/examples/dataset-single-cell-data.tsv") })
                            }),
                    @ApiResponse(responseCode = "404", description = "Either the dataset or the quantitation type do not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "503", description = "The requested file is still being generated, or too many file-generation tasks are already running. Generation has been started; retry after the delay in the `Retry-After` header.",
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response getDatasetSingleCellExpression(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the quantitation type. Defaults to the dataset's preferred one.") @QueryParam("quantitationType") QuantitationTypeArg<?> quantitationTypeArg,
            @Parameter(hidden = true) @QueryParam("download") @DefaultValue("false") Boolean download,
            @Parameter(hidden = true) @QueryParam("force") @DefaultValue("false") Boolean force,
            @Context HttpHeaders headers
    ) {
        if ( force ) {
            checkIsAdmin();
        }
        MediaType mediaType = negotiate( headers, APPLICATION_10X_MEX_TYPE, withQuality( TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE, 0.9 ) );
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        QuantitationType qt;
        if ( quantitationTypeArg != null ) {
            qt = quantitationTypeArgService.getEntity( quantitationTypeArg, ee, SingleCellExpressionDataVector.class );
        } else {
            qt = singleCellExpressionExperimentService.getPreferredSingleCellQuantitationType( ee )
                    .orElseThrow( () -> new NotFoundException( "No preferred single-cell quantitation type could be found for " + ee + "." ) );
        }
        if ( mediaType.equals( APPLICATION_10X_MEX_TYPE ) ) {
            try ( LockedPath p = expressionDataFileService.getDataFile( ee, qt, ExpressionExperimentDataFileType.MEX, false, 5, TimeUnit.SECONDS ) ) {
                if ( Files.exists( p.getPath() ) ) {
                    return Response.ok( p.getPath() )
                            .type( APPLICATION_10X_MEX_TYPE )
                            .header( "Content-Disposition", "attachment; filename=\"" + p.getPath().getFileName() + ".tar\"" )
                            .build();
                } else {
                    // no cursor fetching because this requires a lot of memory on the database server
                    expressionDataFileService.writeOrLocateMexSingleCellExpressionDataAsync( ee, qt, 30, false, false );
                    throw new ServiceUnavailableException( "MEX single-cell data for " + qt + " is still being generated.", 30L );
                }
            } catch ( TimeoutException e ) {
                throw new ServiceUnavailableException( "MEX single-cell data for " + qt + " is still being generated.", 30L, e );
            } catch ( RejectedExecutionException e ) {
                throw new ServiceUnavailableException( "Too many file generation tasks are being processed at this time.", 30L, e );
            } catch ( InterruptedException e ) {
                Thread.currentThread().interrupt();
                throw new InternalServerErrorException( e );
            } catch ( IOException e ) {
                throw new InternalServerErrorException( e );
            }
        } else {
            try ( LockedPath p = expressionDataFileService.getDataFile( ee, qt, ExpressionExperimentDataFileType.TABULAR, false, 5, TimeUnit.SECONDS ) ) {
                if ( !force && Files.exists( p.getPath() ) ) {
                    return Response.ok( p.getPath() )
                            .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                            .header( "Content-Disposition", "attachment; filename=\"" + ( download ? p.getPath().getFileName().toString() : FilenameUtils.removeExtension( p.getPath().getFileName().toString() ) ) + "\"" )
                            .build();
                } else {
                    // One build, two consumers — same tee as the bulk data endpoints: the in-band stream
                    // and the cache file are fed from a single pass. The single-cell payloads are the
                    // largest in the system, so the racing fire-and-forget build this replaces was at its
                    // most expensive here: two concurrent full vector scans per cold request. A concurrent
                    // builder degrades to a plain stream inside the service; a disconnected caller does
                    // not abort the cache build.
                    log.info( "Single-cell data for " + qt + " is not available, will generate and stream it in one pass." );
                    return streamTabularDatasetSingleCellExpression( ee, qt, download, force );
                }
            } catch ( TimeoutException e ) {
                // file is locked by a concurrent writer; the service degrades to a plain stream internally
                log.warn( "Single-cell data for " + qt + " is still being generated, it will be streamed in the meantime." );
                return streamTabularDatasetSingleCellExpression( ee, qt, download, force );
            } catch ( InterruptedException e ) {
                Thread.currentThread().interrupt();
                throw new InternalServerErrorException( e );
            } catch ( IOException e ) {
                throw new InternalServerErrorException( e );
            }
        }
    }

    private Response streamTabularDatasetSingleCellExpression( ExpressionExperiment ee, QuantitationType qt, Boolean download, boolean force ) {
        String filename = getDataOutputFilename( ee, qt, TABULAR_SC_DATA_SUFFIX );
        return Response.ok( ( StreamingOutput ) stream -> {
                    try ( Writer writer = new OutputStreamWriter( GzipUtils.newGzipOutputStream( stream ), StandardCharsets.UTF_8 ) ) {
                        // we do not want to use cursor fetch because it requires a lot of memory on the database server
                        expressionDataFileService.streamAndWriteTabularSingleCellExpressionData( ee, qt, 30, false, force, writer, true );
                    }
                } )
                .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                .header( "Content-Disposition", "attachment; filename=\"" + ( download ? filename : FilenameUtils.removeExtension( filename ) ) + "\"" )
                .build();
    }

    /**
     * Retrieves the structured experimental design for the given dataset as JSON.
     *
     * @param datasetArg can either be the ExpressionExperiment ID or its short name (e.g. GSE1234).
     */
    @GET
    @GZIP
    @Path("/{dataset}/design")
    @Produces(MediaType.APPLICATION_JSON)
    // The @Operation annotation is intentionally identical to the one on getDatasetDesign() below. The two
    // JAX-RS methods collapse to a single OpenAPI operation under (GET, /{dataset}/design); duplicating the
    // annotation makes the merge result deterministic regardless of reflection order, and keeps the JSON
    // return type visible so swagger auto-registers the ResponseDataObjectExperimentalDesignValueObject schema.
    //
    // 🛑 The merge takes the SIGNATURE of whichever method wins too, not just its annotation. This one wins
    // and accepts only {dataset}, so ?quantitationType= and ?useProcessedQuantitationType= — which the
    // endpoint really does read, on the tab-separated branch — vanished from the spec entirely until they
    // were declared in `parameters` above. Anything the losing method accepts has to be declared here, and
    // OpenApiTest.testCollapsedRoutesDeclareEveryParameterTheyAccept fails the build when it is not.
    @Operation(summary = "Retrieve the design of a dataset",
            parameters = {
                    // Declared here rather than only on getDatasetDesign below, because that method
                    // loses the (GET, /{dataset}/design) merge and its signature goes with it.
                    @Parameter(name = "quantitationType", in = ParameterIn.QUERY,
                            description = "Quantitation type to produce the experimental design for. Only works for raw data vectors; the default is the design for the experiment. Read by the tab-separated representation — the JSON one ignores it.",
                            schema = @Schema(implementation = QuantitationTypeArg.class)),
                    @Parameter(name = "useProcessedQuantitationType", in = ParameterIn.QUERY,
                            description = "Produce an experimental design compatible with the preferred data vectors, rather than the design for the experiment. Read by the tab-separated representation — the JSON one ignores it.",
                            schema = @Schema(type = "boolean", defaultValue = "false"))
            },
            responses = {
            @ApiResponse(responseCode = "200", description = "The dataset's experimental design, as JSON or as a tab-separated file depending on the negotiated media type.", content = {
                    @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8, schema = @Schema(type = "string"),
                            examples = @ExampleObject("classpath:/restapidocs/examples/dataset-design.tsv")),
                    @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(ref = "ResponseDataObjectExperimentalDesignValueObject"))
            }),
            @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
            @ApiResponse(responseCode = "503", description = "The design file is still being generated. Retry after the delay in the `Retry-After` header.",
                    headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<ExperimentalDesignValueObject> getDatasetDesignJson(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        return respond( datasetArgService.getExperimentalDesign( datasetArg ) );
    }

    /**
     * Dry-run preflight for a proposed design replacement.
     * <p>
     * Accepts the same JSON shape that {@code GET /datasets/{id}/design} returns ({@link ExperimentalDesignValueObject}),
     * with {@code id} fields treated as identity claims (existing entity) or {@code null} (new entity), and returns
     * a {@link DesignPreflightReport} describing validation errors and the impact a real PUT would have.
     * <p>
     * The preflight never mutates state. POST is used (not GET) because the response depends on a non-trivial
     * request body.
     */
    @POST
    @Path("/{dataset}/designPreflight")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Dry-run preflight for a proposed experimental design replacement", responses = {
            @ApiResponse(responseCode = "200", description = "What the replacement would change, including anything that blocks it. Nothing is applied.", content = @Content(schema = @Schema(ref = "ResponseDataObjectDesignPreflightReport"))),
            @ApiResponse(responseCode = "400", description = "Request body is missing or malformed.",
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
            @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<DesignPreflightReport> previewDatasetDesignChange(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            ExperimentalDesignValueObject proposed
    ) {
        return respond( datasetArgService.previewDesignChange( datasetArg, proposed ) );
    }

    /**
     * Apply a proposed {@link ExperimentalDesignValueObject} as the experiment's new design.
     * <p>
     * The same validation pass performed by {@code POST /datasets/{id}/designPreflight} is re-run server-side. If
     * blockers are present, returns 400 with a {@link DesignPreflightReport} payload — fix the body and retry.
     * If the change carries consequences needing consent — it would delete differential-expression analyses, or
     * leave a subset anchored on factor values that no longer exist — and {@code force=false}, returns 409 with
     * the report; admins may re-issue with {@code ?force=true}. The 409 body is the report itself, so the client
     * can show the curator exactly which analyses and which subsets they are agreeing to.
     * On success, returns 200 with the freshly-rebuilt design.
     */
    @PUT
    @Path("/{dataset}/design")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    // No role gate: editing a dataset's design is an ACL question, not a curator-only capability. The owner of a
    // dataset may rewrite its design whether or not they are a curator (Paul, 2026-09-06), and the floor is the
    // one the service already enforces -- applyDesignChange is @Secured({"GROUP_USER", "ACL_SECURABLE_EDIT"}),
    // so an authenticated principal still needs write on THIS dataset.
    //
    // 🛑 It carried hasAuthority('GROUP_CURATOR') until 2026-09-06, which made this route stricter than
    // PUT /{dataset}/curation -- the composite route performs the same design replacement under the same service
    // method and has never had a role gate. A dataset owner could therefore rewrite their design through one
    // route and not the other, which is a difference no caller could have predicted from the docs.
    @Operation(summary = "Replace the experimental design of a dataset", responses = {
            @ApiResponse(responseCode = "200", description = "The design after the replacement.", content = @Content(schema = @Schema(ref = "ResponseDataObjectExperimentalDesignValueObject"))),
            @ApiResponse(responseCode = "400", description = "The proposed design has validation blockers; see the report in the response body.",
                    content = @Content(schema = @Schema(ref = "ResponseDataObjectDesignPreflightReport"))),
            @ApiResponse(responseCode = "409", description = "The proposed change would delete differential-expression analyses, or strand a subset on deleted factor values; retry with ?force=true to consent.",
                    content = @Content(schema = @Schema(ref = "ResponseDataObjectDesignPreflightReport"))),
            @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response replaceDatasetDesign(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Set to true to consent to the change's consequences: deleting the differential-expression analyses it invalidates, and leaving subsets anchored on factor values that would no longer exist. An analysis is invalidated when the change reaches a factor it uses: the factor is deleted, one of its values is deleted or added, a sample moves between its values, or its baseline or a measurement on it changes. Adding a factor, deleting a factor no analysis uses, and relabelling kept factor values invalidate nothing. An analysis whose factors cannot be read is invalidated by any structural change.") @QueryParam("force") @DefaultValue("false") Boolean force,
            @Parameter(description = "Optional id of the PROPOSAL annotation set driving this apply. On success the apply is recorded as a COMMIT annotation set carrying that proposal's run reference and parented to it, so the trail reads proposal -> decision -> effect. The set must belong to this dataset and must be a PROPOSAL.") @QueryParam("agentProposalId") @Nullable Long agentProposalId,
            ExperimentalDesignValueObject proposed
    ) {
        // The AgentProposal entity this parameter was written for never landed under that name — AnnotationSet is
        // it. So the proposal is validated up front, before anything is applied: naming a set that does not exist,
        // belongs to another dataset, or is not a PROPOSAL is a client bug, and finding out after the design has
        // been rewritten helps nobody.
        AnnotationSet proposal = agentProposalId != null
                ? requireProposalFor( agentProposalId, datasetArgService.getEntity( datasetArg ) )
                : null;

        ubic.gemma.rest.util.args.DatasetArgService.DesignChangeResult result =
                datasetArgService.applyDesignChange( datasetArg, proposed, force );
        if ( result.blockingReport != null ) {
            Response.Status status = result.forceRequired ? Response.Status.CONFLICT : Response.Status.BAD_REQUEST;
            return Response.status( status ).entity( respond( result.blockingReport ) ).build();
        }
        // Record WHICH run applied this, now that it has. Unlike the composite commit — which mints its COMMIT row
        // inside its own transaction — the design apply's transaction closed in applyDesignChange, so the row is
        // written after. The asymmetry only costs the benign direction: a failure here loses the provenance record
        // of an apply that really happened, and can never leave a row claiming an apply that rolled back.
        if ( proposal != null ) {
            recordAppliedFromProposal( proposal );
        }
        return Response.ok( respond( result.updated ) ).build();
    }

    /**
     * Retrieves the design for the given dataset.
     * <p>
     * Two response media types are supported on this path, selected via the {@code Accept} header:
     * <ul>
     *     <li>{@code application/json} (default) — a structured {@link ExperimentalDesignValueObject} with
     *         factors, factor values (statements with stable IDs), and biomaterial-to-factor-value
     *         assignments. The JSON variant ignores the {@code quantitationType}/
     *         {@code useProcessedQuantitationType} parameters.</li>
     *     <li>{@code text/tab-separated-values; charset=UTF-8} — the design matrix as TSV, served only when
     *         requested explicitly via {@code Accept}.</li>
     * </ul>
     *
     * @param datasetArg can either be the ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                   is more efficient. Only datasets that user has access to will be available.
     */
    @GZIP(mediaTypes = TEXT_TAB_SEPARATED_VALUES_UTF8, alreadyCompressed = true)
    @GET
    @Path("/{dataset}/design")
    // lowering qs sets json to default
    @Produces(TEXT_TAB_SEPARATED_VALUES_UTF8 + ";qs=0.9")
    @Operation(summary = "Retrieve the design of a dataset",
            parameters = {
                    // Declared here rather than only on getDatasetDesign below, because that method
                    // loses the (GET, /{dataset}/design) merge and its signature goes with it.
                    @Parameter(name = "quantitationType", in = ParameterIn.QUERY,
                            description = "Quantitation type to produce the experimental design for. Only works for raw data vectors; the default is the design for the experiment. Read by the tab-separated representation — the JSON one ignores it.",
                            schema = @Schema(implementation = QuantitationTypeArg.class)),
                    @Parameter(name = "useProcessedQuantitationType", in = ParameterIn.QUERY,
                            description = "Produce an experimental design compatible with the preferred data vectors, rather than the design for the experiment. Read by the tab-separated representation — the JSON one ignores it.",
                            schema = @Schema(type = "boolean", defaultValue = "false"))
            },
            responses = {
            @ApiResponse(responseCode = "200", description = "The dataset's experimental design, as JSON or as a tab-separated file depending on the negotiated media type.", content = {
                    @Content(mediaType = TEXT_TAB_SEPARATED_VALUES_UTF8, schema = @Schema(type = "string"),
                            examples = @ExampleObject("classpath:/restapidocs/examples/dataset-design.tsv")),
                    @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(ref = "ResponseDataObjectExperimentalDesignValueObject"))
            }),
            @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
            @ApiResponse(responseCode = "503", description = "The design file is still being generated. Retry after the delay in the `Retry-After` header.",
                    headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response getDatasetDesign( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg, // Required
            @Parameter(description = "Quantitation type to produce the experimental design for. This only works for raw data vectors. The default is to produce the design for the experiment.") @QueryParam("quantitationType") QuantitationTypeArg<?> quantitationTypeArg,
            @Parameter(description = "Produce an experimental design compatible with the preferred data vectors. The default is to produce the design for the experiment.") @QueryParam("useProcessedQuantitationType") @DefaultValue("false") Boolean useProcessedQuantitationType, // Optional, default false
            @Parameter(hidden = true) @QueryParam("download") @DefaultValue("false") Boolean download,
            @Parameter(hidden = true) @QueryParam("force") @DefaultValue("false") Boolean force
    ) {
        if ( quantitationTypeArg != null && useProcessedQuantitationType ) {
            throw new BadRequestException( "Cannot use both 'quantitationType' and 'useProcessedQuantitationType' parameters together." );
        }
        if ( force ) {
            checkIsAdmin();
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( quantitationTypeArg != null ) {
            QuantitationType qt = quantitationTypeArgService.getEntity( quantitationTypeArg, ee, RawExpressionDataVector.class );
            // Empty-EE guard: writeDesignMatrix throws IllegalStateException (→ 500) when the EE has
            // no ExperimentalDesign or no factors. The plain-TSV branch below produces 404 in that
            // shape via writeOrLocateDesignFile.Optional.empty(); mirror that here so a half-imported
            // / direct-upload EE returns 404 rather than 500.
            if ( ee.getExperimentalDesign() == null || ee.getExperimentalDesign().getExperimentalFactors().isEmpty() ) {
                throw new NotFoundException( ee.getShortName() + " does not have an experimental design." );
            }
            String filename = getDesignFileName( ee, qt );
            return Response.ok( ( StreamingOutput ) stream -> {
                        try ( Writer writer = new OutputStreamWriter( GzipUtils.newGzipOutputStream( stream ), StandardCharsets.UTF_8 ) ) {
                            expressionDataFileService.writeDesignMatrix( ee, qt, RawExpressionDataVector.class, writer, false );
                        }
                    } )
                    .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                    .header( "Content-Disposition", "attachment; filename=\"" + ( download ? filename : FilenameUtils.removeExtension( filename ) ) + "\"" )
                    .build();
        }
        try ( LockedPath file = expressionDataFileService.writeOrLocateDesignFile( ee, useProcessedQuantitationType, force, 5, TimeUnit.SECONDS )
                .orElseThrow( () -> new NotFoundException( ee.getShortName() + " does not have an experimental design." ) ) ) {
            String filename = file.getPath().getFileName().toString();
            return sendfile( file.getPath() )
                    .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                    .header( "Content-Disposition", "attachment; filename=\"" + ( download ? filename : FilenameUtils.removeExtension( filename ) ) + "\"" )
                    .build();
        } catch ( TimeoutException e ) {
            throw new ServiceUnavailableException( "Experimental design for " + ee.getShortName() + " is still being generated.", 30L, e );
        } catch ( IOException e ) {
            log.error( "Failed to write design for " + ee + " to disk, will resort to stream it.", e );
            String filename = getDesignFileName( ee, useProcessedQuantitationType );
            return Response.ok( ( StreamingOutput ) stream -> {
                        try ( Writer writer = new OutputStreamWriter( GzipUtils.newGzipOutputStream( stream ), StandardCharsets.UTF_8 ) ) {
                            expressionDataFileService.writeDesignMatrix( ee, useProcessedQuantitationType, writer, false );
                        }
                    } )
                    .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : TEXT_TAB_SEPARATED_VALUES_UTF8_TYPE )
                    .header( "Content-Disposition", "attachment; filename=\"" + ( download ? filename : FilenameUtils.removeExtension( filename ) ) + "\"" )
                    .build();
        } catch ( InterruptedException e ) {
            Thread.currentThread().interrupt();
            throw new InternalServerErrorException( e );
        }
    }

    /**
     * List the preprocessing-metadata files available for a dataset.
     * <p>
     * Entries reflect {@link ExpressionExperimentMetaFileType} instances whose underlying file
     * exists on disk for the given experiment. The {@code MULTIQC_REPORT} alias is suppressed
     * (it duplicates {@code RNASEQ_PIPELINE_REPORT} with the same id).
     */
    @GET
    @Path("/{dataset}/metadata")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "List the preprocessing-metadata files available for a dataset",
            description = "Returns one entry per metadata file present on disk. Each entry exposes "
                    + "the type identifier (used to fetch the file via /datasets/{id}/metadata/{type}), "
                    + "a human-readable display name, the download filename, the MIME content-type, "
                    + "and a flag indicating whether the metadata is organized as a directory.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The preprocessing-metadata files available for the dataset.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<List<DatasetMetadataFileValueObject>> getDatasetMetadataFiles( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg // Required
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        List<DatasetMetadataFileValueObject> entries = new ArrayList<>();
        for ( ExpressionExperimentMetaFileType type : ExpressionExperimentMetaFileType.values() ) {
            if ( type == ExpressionExperimentMetaFileType.MULTIQC_REPORT ) {
                // deprecated alias for RNASEQ_PIPELINE_REPORT; same id, would double-list.
                continue;
            }
            try ( LockedPath probe = expressionDataFileService.getMetadataFile( ee, type, false ).orElse( null ) ) {
                if ( probe == null ) {
                    continue;
                }
                if ( !Files.isReadable( probe.getPath() ) ) {
                    continue;
                }
                entries.add( new DatasetMetadataFileValueObject( type, ee ) );
            } catch ( IOException e ) {
                log.warn( "Failed to probe metadata file " + type + " for " + ee.getShortName(), e );
            }
        }
        return respond( entries );
    }

    /**
     * Stream a single preprocessing-metadata file by type for a dataset.
     * <p>
     * Returns 404 if the file is absent on disk or the type is a directory with no contents.
     * Successful responses use the file's native MIME type from {@link ExpressionExperimentMetaFileType#getContentType()}.
     */
    @GET
    @Path("/{dataset}/metadata/{type}")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    @Operation(summary = "Retrieve a single preprocessing-metadata file by type",
            description = "Streams the metadata file. The {type} path parameter is the "
                    + "ExpressionExperimentMetaFileType enum name (e.g. BASE_METADATA, ALIGNMENT_METADATA, "
                    + "RNASEQ_PIPELINE_REPORT). Use GET /datasets/{id}/metadata to discover available types. "
                    + "The response Content-Type reflects the type's native MIME (e.g. text/plain, "
                    + "application/json, text/html); pass ?download=true to force application/octet-stream.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The requested metadata file, as a binary download.",
                            content = @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM, schema = @Schema(type = "string", format = "binary"))),
                    @ApiResponse(responseCode = "400", description = "The metadata type is not a recognised enum value, or it refers to a directory-organised metadata.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist or has no metadata of the requested type.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Response getDatasetMetadataFile( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg, // Required
            @Parameter(description = "Which metadata file to serve, as `GET /datasets/{dataset}/metadata` lists it.") @PathParam("type") String typeArg, // Required
            @Parameter(hidden = true) @QueryParam("download") @DefaultValue("false") Boolean download
    ) {
        ExpressionExperimentMetaFileType type;
        try {
            type = ExpressionExperimentMetaFileType.valueOf( typeArg );
        } catch ( IllegalArgumentException e ) {
            throw new BadRequestException( "Unknown metadata file type '" + typeArg + "'." );
        }
        if ( type == ExpressionExperimentMetaFileType.MULTIQC_REPORT ) {
            // Deprecated alias; redirect callers to the canonical name to avoid drift.
            throw new BadRequestException( "MULTIQC_REPORT is a deprecated alias; use RNASEQ_PIPELINE_REPORT instead." );
        }
        if ( type.isDirectory() ) {
            // The legacy DWR controller streamed individual files inside the directory by separate
            // type ids (e.g. RNASEQ_PIPELINE_REPORT_DATA). Mirror that here: no bare directory download.
            throw new BadRequestException( "Metadata type " + type + " is a directory; request a specific contained file type instead." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        try ( LockedPath file = expressionDataFileService.getMetadataFile( ee, type, false )
                .orElseThrow( () -> new NotFoundException( ee.getShortName() + " does not have metadata of type " + type + "." ) ) ) {
            if ( !Files.isReadable( file.getPath() ) ) {
                throw new NotFoundException( ee.getShortName() + " does not have metadata of type " + type + "." );
            }
            String downloadName = type.getDownloadName( ee );
            return sendfile( file.getPath() )
                    .type( download ? MediaType.APPLICATION_OCTET_STREAM_TYPE : MediaType.valueOf( type.getContentType() ) )
                    .header( "Content-Disposition", ( type.isMultiQC() ? "inline" : "attachment" ) + "; filename=\"" + downloadName + "\"" )
                    .build();
        } catch ( IOException e ) {
            log.error( "Failed to stream metadata file " + type + " for " + ee, e );
            throw new InternalServerErrorException( e );
        }
    }

    /**
     * Wire shape for {@link #getDatasetMetadataFiles}: one entry per available metadata file.
     */
    @Value
    public static class DatasetMetadataFileValueObject {

        /**
         * Enum name of the metadata file type — use this value as the {@code {type}} path
         * parameter on {@code GET /datasets/{id}/metadata/{type}} to fetch the file.
         */
        String type;

        /**
         * Human-readable label suitable for UI display.
         */
        String displayName;

        /**
         * Filename the server will use in the {@code Content-Disposition} header on download.
         */
        String downloadName;

        /**
         * MIME content type the server will serve the file with.
         */
        String contentType;

        /**
         * True when the underlying metadata is organised as a directory; in that case the file
         * cannot be downloaded directly via {@code /metadata/{type}} — request a specific
         * sub-type (e.g. {@code RNASEQ_PIPELINE_REPORT_DATA}) instead.
         */
        boolean directory;

        public DatasetMetadataFileValueObject( ExpressionExperimentMetaFileType type, ExpressionExperiment ee ) {
            this.type = type.name();
            this.displayName = type.getDisplayName();
            this.downloadName = type.getDownloadName( ee );
            this.contentType = type.getContentType();
            this.directory = type.isDirectory();
        }
    }

    /**
     * Indicate if the experiment has batch information.
     * <p>
     * This does not imply that the batch information is usable. This will be true even if there is only one batch. It
     * does not reflect the presence or absence of a batch effect.
     */
    @GET
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Path("/{dataset}/hasbatch")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Indicate of a dataset has batch information", hidden = true,
            responses = {
                    @ApiResponse(responseCode = "200", description = "Whether the dataset has batch information.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<Boolean> getDatasetHasBatchInformation( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg // Required
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        return respond( expressionExperimentBatchInformationService.checkHasBatchInfo( ee ) );
    }

    @GET
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/{dataset}/batchInformation")
    @Operation(summary = "Retrieve the batch information of a dataset", hidden = true,
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's batch information.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<BatchInformationValueObject> getDatasetBatchInformation(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        BatchEffectDetails details = expressionExperimentBatchInformationService.getBatchEffectDetails( ee );
        BatchEffectType be = getBatchEffectType( details );
        List<BatchConfound> confounds;
        Map<ExpressionExperimentSubSet, List<BatchConfound>> subsetConfounds;
        if ( expressionExperimentBatchInformationService.checkHasUsableBatchInfo( ee ) ) {
            confounds = expressionExperimentBatchInformationService.getSignificantBatchConfounds( ee );
            subsetConfounds = expressionExperimentBatchInformationService.getSignificantBatchConfoundsForSubsets( ee );
        } else {
            confounds = null;
            subsetConfounds = null;
        }
        return respond( new BatchInformationValueObject( be, details, confounds, subsetConfounds ) );
    }

    @Value
    public static class BatchInformationValueObject {

        @Schema(implementation = BatchEffectType.class)
        String batchEffect;

        @Nullable
        BatchEffectStatisticsValueObject batchEffectStatistics;

        boolean hasBatchInformation;
        boolean hasProblematicBatchInformation;
        boolean hasUninformativeBatchInformation;
        boolean hasSingletonBatch;
        boolean isSingleBatch;
        boolean dataWasBatchCorrected;

        @Nullable
        List<BatchConfoundValueObject> batchConfounds;
        @Nullable
        Map<Long, List<BatchConfoundValueObject>> subsetBatchConfounds;

        public BatchInformationValueObject( BatchEffectType batchEffectType, BatchEffectDetails batchEffectDetails, List<BatchConfound> batchConfound, Map<ExpressionExperimentSubSet, List<BatchConfound>> subsetBatchConfounds ) {
            this.batchEffect = batchEffectType.name();
            this.batchEffectStatistics = batchEffectDetails.getBatchEffectStatistics() != null ? new BatchEffectStatisticsValueObject( batchEffectDetails.getBatchEffectStatistics() ) : null;
            this.hasBatchInformation = batchEffectDetails.hasBatchInformation();
            this.hasProblematicBatchInformation = batchEffectDetails.hasProblematicBatchInformation();
            this.hasUninformativeBatchInformation = batchEffectDetails.hasUninformativeBatchInformation();
            this.hasSingletonBatch = batchEffectDetails.hasSingletonBatches();
            this.isSingleBatch = batchEffectDetails.isSingleBatch();
            this.dataWasBatchCorrected = batchEffectDetails.dataWasBatchCorrected();
            this.batchConfounds = batchConfound != null ? batchConfound.stream()
                    .map( BatchConfoundValueObject::new )
                    .collect( Collectors.toList() ) : null;
            this.subsetBatchConfounds = subsetBatchConfounds != null ? subsetBatchConfounds.entrySet().stream()
                    .collect( Collectors.toMap(
                            e -> e.getKey().getId(),
                            e -> e.getValue().stream().map( BatchConfoundValueObject::new ).collect( Collectors.toList() ) ) ) : null;

        }
    }

    @Value
    public static class BatchEffectStatisticsValueObject {

        double pvalue;
        int component;
        double componentVarianceProportion;

        public BatchEffectStatisticsValueObject( BatchEffectDetails.BatchEffectStatistics stats ) {
            this.pvalue = stats.getPvalue();
            this.component = stats.getComponent();
            this.componentVarianceProportion = stats.getComponentVarianceProportion();
        }
    }

    @Value
    public static class BatchConfoundValueObject {
        ExperimentalFactorValueObject factor;
        double chiSquared;
        int df;
        double pvalue;
        int numberOfBatches;

        public BatchConfoundValueObject( BatchConfound batchConfound ) {
            this.factor = new ExperimentalFactorValueObject( batchConfound.getFactor(), false );
            this.chiSquared = batchConfound.getChiSquare();
            this.df = batchConfound.getDf();
            this.pvalue = batchConfound.getPValue();
            this.numberOfBatches = batchConfound.getNumBatches();
        }
    }

    /**
     * Retrieves the per-probe mean / variance pre-computed by {@link ubic.gemma.core.analysis.preprocess.MeanVarianceService}.
     * <p>
     * 404 when {@link ExpressionExperiment#getMeanVarianceRelation()} is null (i.e. the
     * mean-variance step hasn't been run for the dataset). Backs the curation-UI Diagnostics
     * tab's mean-variance scatter.
     */
    @GET
    @GZIP
    @Path("/{dataset}/mean-variance")
    @Costly("viz")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the per-probe mean / variance for a dataset",
            description = "Returns parallel mean[] and variance[] arrays computed by the mean-variance step; a "
                    + "point is (means[i], variances[i]). 404 if the dataset has no MeanVarianceRelation. "
                    + "Note: design-element ids and names are currently omitted (Gemma's MeanVarianceRelation "
                    + "stores only the numeric arrays); the UI indexes by position. The arrays hold one entry "
                    + "per plotted point rather than one per probe: values are rounded to "
                    + RoundingUtils.JSON_SIGNIFICANT_DIGITS + " significant digits and then thinned to one "
                    + "point per cell of a fixed grid over the data's range, since at the size this scatter is "
                    + "drawn most points fall where another has already been painted. Points with a non-finite "
                    + "mean or variance are omitted.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The per-probe mean and variance.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist or has no mean-variance relation.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "503", description = ApiDocs.CAPACITY_503_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<MeanVarianceValueObject> getDatasetMeanVariance( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg // Required
    ) {
        // Re-load via loadWithMeanVarianceRelation: the entity from getEntity() carries a lazy
        // MVR proxy, so accessing getMeans()/getVariances() outside the open session throws
        // LazyInitializationException. The eager-loading variant fetches the arrays in-session.
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        ExpressionExperiment eeWithMvr = expressionExperimentService.loadWithMeanVarianceRelation( ee.getId() );
        MeanVarianceRelation mvr = eeWithMvr != null ? eeWithMvr.getMeanVarianceRelation() : null;
        if ( mvr == null || mvr.getMeans() == null || mvr.getVariances() == null ) {
            throw new NotFoundException( ee.getShortName() + " does not have a mean-variance relation." );
        }
        return respond( new MeanVarianceValueObject( mvr ) );
    }

    /**
     * Retrieves the sample-sample correlation matrix plus both outlier classifications
     * (curator-flagged + algorithmic), unmasked.
     * <p>
     * The UI applies its own masking interactively so the curator can see the effect of
     * including / excluding outliers on the correlation distribution. Two outlier sets
     * accompany the matrix:
     * <ul>
     *   <li>{@code actualOutlierBioAssayIds} — bioAssays the curator has flagged via
     *       {@code PUT /samples/{id}/outlier} ({@link BioAssay#getIsOutlier()}).
     *   <li>{@code predictedOutlierBioAssayIds} — bioAssays the median-correlation algorithm
     *       picks as outliers ({@link OutlierDetectionService#getOutlierDetails}); cached.
     * </ul>
     */
    @GET
    @GZIP
    @Path("/{dataset}/sample-correlation")
    @Costly("viz")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the sample-sample correlation matrix + outlier classifications",
            description = "Returns a sample correlation matrix UNMASKED, plus two parallel outlier-id lists: `actualOutlierBioAssayIds` (curator-flagged) and `predictedOutlierBioAssayIds` (algorithmic). The UI applies any visualization masking it wants.\n\nGemma stores two matrices per analysis and `?matrix=` picks one: `regressed` (the dataset's important factors regressed out), `full` (none regressed), or `best` (the default: regressed where it exists, else full). The response's `matrix` field says which one it holds. `matrix=regressed` 404s on a dataset that has no regressed matrix -- it is only computed when the design has factors above the SVD importance threshold.\n\nCorrelations are rounded to three decimals; at full precision the digits are incompressible and dominate the payload.\n\n404 if no correlation analysis has been computed for the dataset. **Single-cell datasets return 404 by design**: their matrix is the pseudo-bulk grid (samples x cell types), so it correlates across cell types rather than across samples, and it is withheld while that is revised.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The sample-sample correlation matrix, with each sample's outlier classification.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist, has no sample correlation matrix, or is single-cell (see description).",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "503", description = ApiDocs.CAPACITY_503_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<SampleCorrelationMatrixValueObject> getDatasetSampleCorrelation(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Which stored matrix to return: `best` (the regressed one where it exists, else the full one), `regressed`, or `full`.")
            @QueryParam("matrix") @DefaultValue("best") CorrelationMatrixChoice which
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        // 🛑 TEMPORARY (Paul, 2026-08-31): for a single-cell dataset this matrix is not over the
        // experiment's samples. It is the pseudo-bulk grid — N = samples x cell types, e.g. 95 x 37 =
        // 3515 for GSE282329 — so every correlation is taken across cell types, and the median-correlation
        // outlier rule reads a rare cell type as an outlier for being rare. Rather than serve a number
        // whose meaning we cannot defend, serve none while the per-cell-type design is settled.
        if ( expressionExperimentService.isSingleCell( ee ) ) {
            throw new NotFoundException( ee.getShortName() + " is a single-cell dataset; its sample correlation"
                    + " matrix is computed across cell types and is not served while that is being revised." );
        }
        // `best` is resolved here rather than through loadBestMatrix so the response can say WHICH matrix it
        // holds: loadBestMatrix returns regressed-or-full and the caller cannot tell them apart, and a panel
        // captioned "regressed" over a full matrix is worse than an uncaptioned one.
        DoubleMatrix<BioAssay, BioAssay> matrix;
        String matrixKind;
        if ( which == CorrelationMatrixChoice.full ) {
            matrix = sampleCoexpressionAnalysisService.loadFullMatrix( ee );
            matrixKind = "full";
        } else {
            matrix = sampleCoexpressionAnalysisService.loadRegressedMatrix( ee );
            matrixKind = "regressed";
            if ( matrix == null && which == CorrelationMatrixChoice.best ) {
                matrix = sampleCoexpressionAnalysisService.loadFullMatrix( ee );
                matrixKind = "full";
            }
        }
        if ( matrix == null ) {
            throw new NotFoundException( which == CorrelationMatrixChoice.regressed
                    ? ee.getShortName() + " has no regressed sample correlation matrix; it is only computed when the"
                            + " design has factors above the SVD importance threshold. Ask for matrix=full or matrix=best."
                    : ee.getShortName() + " does not have a sample correlation matrix." );
        }
        // Thaw bioassays so isOutlier reads from the persisted set.
        ExpressionExperiment thawed = expressionExperimentService.thawBioAssays( ee );
        Set<Long> actualOutliers = new HashSet<>();
        for ( BioAssay ba : thawed.getBioAssays() ) {
            if ( ba.getIsOutlier() ) {
                actualOutliers.add( ba.getId() );
            }
        }
        Set<Long> predictedOutliers = new HashSet<>();
        try {
            outlierDetectionService.getOutlierDetails( thawed ).ifPresent( details -> {
                for ( OutlierDetails d : details ) {
                    predictedOutliers.add( d.getBioAssayId() );
                }
            } );
        } catch ( RuntimeException e ) {
            // Detection is best-effort; if it throws (empty matrix, etc.) just leave the set empty.
            log.warn( "predicted-outlier detection failed for " + thawed.getShortName() + ": " + e.getMessage() );
        }
        return respond( new SampleCorrelationMatrixValueObject( matrix, matrixKind, actualOutliers, predictedOutliers ) );
    }

    /** Which of the two stored sample-correlation matrices {@link #getDatasetSampleCorrelation} should return. */
    public enum CorrelationMatrixChoice {
        best, regressed, full
    }

    /**
     * Retrieves the per-sample sequencing QC metrics for a dataset — read depth, mapping rate,
     * duplication and the rest of the RNA-Seq pipeline's MultiQC general statistics — keyed by
     * bioAssay id.
     * <p>
     * These are independent of expression similarity, which is the outlier detector's only input,
     * so they are the second piece of evidence when judging a low-correlation sample. Nothing here
     * feeds {@link OutlierDetectionService}; the endpoint is read-only evidence.
     *
     * @see SequencingQcMetricsService
     */
    @GET
    @GZIP
    @Path("/{dataset}/qc-metrics")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve per-sample sequencing QC metrics for a dataset",
            description = "Returns one row per bioAssay carrying the RNA-Seq pipeline's MultiQC general statistics — "
                    + "read depth, mapping rate, duplication, GC, mismatch rate — plus a `metrics` list describing "
                    + "each metric name (title, description, module, unit, plotting range). GSM-to-bioAssay resolution "
                    + "happens server-side, so no caller has to match accession strings.\n\n"
                    + "Report rows are not all at sample level. A row whose key IS the assay's accession lands in "
                    + "`values`; a row keyed by a sequencing run or one mate of a paired run (`GSM123_1`, "
                    + "`GSM123_SRR456_2`) lands in that sample's `runs` list, verbatim and UNAGGREGATED — summarizing "
                    + "them would need a per-metric rule (a mean for a rate, a sum for a count) that is recorded "
                    + "nowhere. The split follows the module: measured over 80 production reports, STAR/RSEM metrics "
                    + "(`uniquely_mapped_percent`, `total_reads`, `alignable_percent`, `mismatch_rate`) were "
                    + "sample-level in 76-79 of them, while FastQC metrics (`percent_duplicates`, `percent_gc`) were "
                    + "sample-level in 5. Rows keyed by an SRA run accession alone cannot be joined — Gemma does not "
                    + "record those — and are listed in `unmatchedKeys` rather than dropped silently.\n\n"
                    + "`readCount` is filled from the report's `total_reads` where the report has a sample-level row "
                    + "and from `BioAssay.sequenceReadCount` otherwise; `readCountSource` says which. A dataset with "
                    + "no MultiQC report but read counts in the database still answers 200, with `reportPresent` "
                    + "false and only `readCount` populated.\n\n"
                    + "404 when the dataset has neither a MultiQC report nor a read count on any assay. Fewer than "
                    + "half of all datasets carry a report, since the pipeline writes one only for RNA-Seq; "
                    + "microarray datasets have no equivalent here.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Per-sample sequencing QC metrics.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist, or has neither a MultiQC report nor any sequencing read counts.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<SequencingQcMetricsValueObject> getDatasetQcMetrics( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg // Required
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        // the service reads accessions and read counts off the assays, which are lazy on the entity
        // getEntity() returns
        ExpressionExperiment thawed = expressionExperimentService.thawBioAssays( ee );
        SequencingQcMetrics metrics;
        try {
            metrics = sequencingQcMetricsService.getSequencingQcMetrics( thawed )
                    .orElseThrow( () -> new NotFoundException( ee.getShortName()
                            + " has neither an RNA-Seq pipeline report nor sequencing read counts." ) );
        } catch ( IOException e ) {
            log.error( "Failed to read the RNA-Seq pipeline report for " + ee, e );
            throw new InternalServerErrorException( e );
        }
        return respond( new SequencingQcMetricsValueObject( metrics ) );
    }

    /**
     * Wire shape for {@link #getDatasetQcMetrics}.
     */
    @Value
    public static class SequencingQcMetricsValueObject {

        /**
         * True when a MultiQC report was found and read. When false the rows carry only
         * {@link SampleQcMetricsValueObject#getReadCount()}, taken from the database.
         */
        boolean reportPresent;

        /**
         * One entry per metric name appearing in {@link SampleQcMetricsValueObject#getValues()} or
         * in a sample's runs, in the order MultiQC lists them. Every field but {@code name} may be
         * null: MultiQC's general-stats headers describe only the columns it chose to display.
         */
        List<QcMetricDefinitionValueObject> metrics;

        /**
         * One entry per bioAssay of the dataset, ordered by bioAssay id, including assays the
         * report says nothing about.
         */
        List<SampleQcMetricsValueObject> samples;

        /**
         * Report row keys that matched no bioAssay — mostly SRA run accessions, which the
         * FASTQ-level modules key by and which Gemma does not record.
         */
        List<String> unmatchedKeys;

        public SequencingQcMetricsValueObject( SequencingQcMetrics metrics ) {
            this.reportPresent = metrics.isReportPresent();
            this.metrics = metrics.getMetrics().stream()
                    .map( QcMetricDefinitionValueObject::new )
                    .collect( Collectors.toList() );
            this.samples = metrics.getSamples().stream()
                    .map( SampleQcMetricsValueObject::new )
                    .collect( Collectors.toList() );
            this.unmatchedKeys = metrics.getUnmatchedKeys();
        }
    }

    /**
     * Wire shape for one metric column of {@link SequencingQcMetricsValueObject}.
     */
    @Value
    public static class QcMetricDefinitionValueObject {

        /** Key this metric appears under in a sample's {@code values}, e.g. {@code uniquely_mapped_percent}. */
        String name;

        /** Short column label MultiQC uses, e.g. {@code % Aligned}. */
        @Nullable
        String title;

        /** Longer description, e.g. {@code % Uniquely mapped reads}. */
        @Nullable
        String description;

        /** Module that produced the metric, e.g. {@code STAR}, {@code fastqc}. */
        @Nullable
        String namespace;

        /** Unit suffix to render after the value, e.g. {@code %}. */
        @Nullable
        String suffix;

        /** Lower end of MultiQC's plotting range, when it declares one. */
        @Nullable
        Double min;

        /** Upper end of MultiQC's plotting range, when it declares one. */
        @Nullable
        Double max;

        /** True when MultiQC hides this column by default in its own report. */
        boolean hidden;

        public QcMetricDefinitionValueObject( SequencingQcMetrics.MetricDefinition d ) {
            this.name = d.getName();
            this.title = d.getTitle();
            this.description = d.getDescription();
            this.namespace = d.getNamespace();
            this.suffix = d.getSuffix();
            this.min = d.getMin();
            this.max = d.getMax();
            this.hidden = d.isHidden();
        }
    }

    /**
     * Wire shape for one bioAssay's row of {@link SequencingQcMetricsValueObject}.
     */
    @Value
    public static class SampleQcMetricsValueObject {

        Long bioAssayId;

        /** The assay's accession — a GSM for GEO data — which is what the report keys its rows by. */
        @Nullable
        String accession;

        /** The assay's name, for axis labels. */
        @Nullable
        String name;

        /**
         * Whether the assay is flagged as an outlier ({@link BioAssay#getIsOutlier()}), so a caller
         * plotting these against the correlation matrix does not need a second request.
         */
        boolean outlier;

        /**
         * Sample-level metrics, from report rows keyed by this assay's accession. Empty when the
         * report has no sample-level row for it.
         */
        Map<String, Double> values;

        /**
         * Rows below the sample level — one per sequencing run, or per mate of a paired run.
         * Passed through unaggregated; see the endpoint description.
         */
        List<RunQcMetricsValueObject> runs;

        /**
         * Sequencing depth, from the report's {@code total_reads} where present and from
         * {@link BioAssay#getSequenceReadCount()} otherwise. Null when neither has one.
         */
        @Nullable
        Long readCount;

        /** Where {@link #getReadCount()} came from: {@code report}, {@code bioAssay}, or null. */
        @Nullable
        String readCountSource;

        public SampleQcMetricsValueObject( SequencingQcMetrics.SampleMetrics s ) {
            this.bioAssayId = s.getBioAssayId();
            this.accession = s.getAccession();
            this.name = s.getName();
            this.outlier = s.isOutlier();
            this.values = s.getValues();
            this.runs = s.getRuns().stream().map( RunQcMetricsValueObject::new ).collect( Collectors.toList() );
            this.readCount = s.getReadCount();
            this.readCountSource = s.getReadCountSource();
        }
    }

    /**
     * Wire shape for one sub-sample report row of {@link SampleQcMetricsValueObject}.
     */
    @Value
    public static class RunQcMetricsValueObject {

        /** The report's own row key, e.g. {@code GSM5029427_1} or {@code GSM5029427_SRR13191146_2}. */
        String key;

        Map<String, Double> values;

        public RunQcMetricsValueObject( SequencingQcMetrics.RunMetrics r ) {
            this.key = r.getKey();
            this.values = r.getValues();
        }
    }

    /**
     * Retrieves the design for the given dataset.
     *
     * @param datasetArg can either be the ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                   is more efficient. Only datasets that user has access to will be available.
     */
    @GET
    @Path("/{dataset}/svd")
    @Costly("viz")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the singular value decomposition (SVD) of a dataset expression data", responses = {
            @ApiResponse(responseCode = "200", description = "The dataset's singular value decomposition.", useReturnTypeSchema = true, content = @Content()),
            @ApiResponse(responseCode = "404", description = "The dataset does not exist.",
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))),
            @ApiResponse(responseCode = "503", description = ApiDocs.CAPACITY_503_DESCRIPTION,
                    headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                    content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<SimpleSVDValueObject> getDatasetSvd( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg // Required
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        SVDResult svd = svdService.getSvd( ee );
        if ( svd == null ) {
            throw new NotFoundException( ee.getShortName() + " does not have an SVD." );
        }
        return respond( new SimpleSVDValueObject( svd ) );
    }

    /**
     * Sort direction for {@link #getDatasetSvdLoadings}: {@code both} sorts by |loading| desc,
     * {@code positive} filters to loading &gt; 0 desc, {@code negative} filters to loading &lt; 0 asc.
     */
    public enum PcLoadingDirection {
        both, positive, negative
    }

    private static final int SVD_LOADINGS_DEFAULT_TOP = 50;
    private static final int SVD_LOADINGS_MAX_TOP = 500;

    /**
     * Retrieve the top-N probe loadings on a chosen principal component, plus the bioAssay
     * scores on that PC. Backs the curation-UI Diagnostics tab's "click-PC → loaded-genes
     * popup" flow.
     * <p>
     * Uses {@link SVDService#getTopLoadedVectors(ExpressionExperiment, int, int)} to fetch the
     * stored {@link ProbeLoading} rows for the component (one DB hit; no expression-matrix
     * recompute). bioAssay scores come from the SVDResult's vMatrix column for the PC. Gene refs
     * are resolved from the gene IDs the fetched vectors already carry, in one batched load, and
     * ship in the same {@link HeatmapDataValueObject.GeneRef} shape heatmap-data rows use.
     * Returns 404 if the dataset has no SVD analysis, 400 if {@code pc} or {@code top} are out of
     * range.
     */
    @GET
    @Path("/{dataset}/svd/loadings")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve top-loaded probes on a principal component for a dataset",
            description = "Returns the top-N probe loadings on the chosen PC (sorted by |loading| desc for "
                    + "`direction=both`, signed for `positive` / `negative`) plus the bioAssay scores on that PC. "
                    + "Each row carries the genes the probe maps to, in the same `genes` shape heatmap-data rows "
                    + "use. 404 if SVD has not been computed.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The probes loading most heavily on the requested principal component.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "400", description = "Invalid pc, top, or direction.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))),
                    @ApiResponse(responseCode = "404", description = "The dataset does not exist or has no SVD analysis.",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = ResponseErrorObject.class))) })
    public ResponseDataObject<PcLoadingsValueObject> getDatasetSvdLoadings( // Params:
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg, // Required
            @Parameter(description = "1-indexed principal component number.", required = true) @QueryParam("pc") Integer pc,
            @Parameter(description = "Number of top loadings to return (max " + SVD_LOADINGS_MAX_TOP + ").",
                    schema = @Schema(type = "integer", defaultValue = "" + SVD_LOADINGS_DEFAULT_TOP, minimum = "1", maximum = "" + SVD_LOADINGS_MAX_TOP))
            @QueryParam("top") @DefaultValue("" + SVD_LOADINGS_DEFAULT_TOP) Integer top,
            @Parameter(description = "`both` (sort by |loading| desc, default), `positive` (loading > 0 desc), `negative` (loading < 0 asc).")
            @QueryParam("direction") @DefaultValue("both") PcLoadingDirection direction
    ) {
        if ( pc == null || pc < 1 ) {
            throw new BadRequestException( "pc must be a positive 1-indexed integer." );
        }
        if ( top == null || top < 1 || top > SVD_LOADINGS_MAX_TOP ) {
            throw new BadRequestException( "top must be in [1, " + SVD_LOADINGS_MAX_TOP + "]." );
        }
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        if ( !svdService.hasSvd( ee ) ) {
            throw new NotFoundException( ee.getShortName() + " does not have an SVD analysis." );
        }
        // SVDService.getTopLoadedVectors is 1-indexed on the component arg (component=1 is PC1).
        // We over-fetch (top+spare) so the in-memory filter for direction=positive/negative still
        // has top entries when the natural-rank top is mixed-sign; cap the over-fetch.
        int fetchCount = direction == PcLoadingDirection.both ? top : Math.min( SVD_LOADINGS_MAX_TOP, top * 4 );
        Map<ProbeLoading, DoubleVectorValueObject> loaded = svdService.getTopLoadedVectors( ee, pc, fetchCount );
        SVDResult svd = svdService.getSvd( ee );
        if ( svd == null ) {
            // hasSvd() can be true (probe-loading rows exist) while getSvd() returns null
            // (no full SVDResult entity stored). Avoid the NPE that surfaces as a 500 on the
            // Diagnostics tab; treat as "no usable SVD" so the UI can render the gracefully-empty
            // state next to the working sample-correlation / mean-variance panes.
            throw new NotFoundException( ee.getShortName() + " has SVD loadings but no full SVDResult; rerun the SVD task to populate." );
        }
        return respond( PcLoadingsValueObject.from( pc, top, direction, loaded, svd, this::loadGenesById ) );
    }

    /**
     * Batch-load genes by ID into an id-keyed map, mirroring the batching in
     * {@link HeatmapDataService}'s row-metadata builder: one round-trip for every gene referenced
     * by the returned rows, rather than a lookup per row.
     */
    private Map<Long, Gene> loadGenesById( Collection<Long> geneIds ) {
        if ( geneIds.isEmpty() ) {
            return Collections.emptyMap();
        }
        Map<Long, Gene> byId = new HashMap<>();
        for ( Gene g : geneService.loadThawedLiter( geneIds ) ) {
            byId.put( g.getId(), g );
        }
        return byId;
    }

    /**
     * Round an expression-level payload for the wire unless the caller opted out with {@code precise=true}.
     *
     * @see ExperimentExpressionLevelsValueObject#roundValuesForJson()
     */
    private List<ExperimentExpressionLevelsValueObject> applyJsonPrecision(
            List<ExperimentExpressionLevelsValueObject> vos, boolean precise ) {
        if ( !precise ) {
            vos.forEach( ExperimentExpressionLevelsValueObject::roundValuesForJson );
        }
        return vos;
    }

    /**
     * Retrieve the expression levels of a given gene across all datasets.
     */
    @GET
    @Path("/expressions/genes/{gene}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the expression levels of a gene among datasets matching the provided query and filter",
            description = "Supports two pagination modes. Legacy mode: pass `offset` (and `limit`); response includes `offset` and `totalElements`. "
                    + "Cursor mode (recommended for deep pagination when many datasets carry the gene of interest): pass an opaque `cursor` token from a previous response's `nextCursor` / `prevCursor` field. "
                    + "`offset` and `cursor` are mutually exclusive -- passing a non-null `cursor` selects cursor mode. "
                    + "In cursor mode the dataset list is always sorted by ascending `datasetId` (the underlying dataset-id list is +id sorted, matching the existing groupBy=datasetId contract); "
                    + "the user-supplied `?filter=` and optional `?query=` constraints are preserved (both modes intersect the search-resolved dataset ids identically); "
                    + "`totalElements` is `null` by default (no count query per request).",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The gene's expression levels across the matching datasets, in whichever pagination envelope the request selected.",
                            content = @Content(schema = @Schema(oneOf = {
                                    QueriedAndFilteredAndInferredAndPaginatedResponseDataObjectExperimentExpressionLevelsValueObject.class,
                                    QueriedAndFilteredAndInferredAndCursorPaginatedResponseDataObjectExperimentExpressionLevelsValueObject.class
                            }))),
            })
    public Object getDatasetsExpressionLevelsForGene(
            @Parameter(description = "Gene identifier: an NCBI id, an Ensembl id, or an official symbol. The NCBI id is unambiguous; an official symbol can resolve to a homologue in another taxon.") @PathParam("gene") GeneArg<?> geneArg,
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg queryArg,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filterArg,
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") @DefaultValue("0") OffsetArg offsetArg,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limitArg,
            @Parameter(description = "Keep probes that map to more than one gene; they are dropped by default.") @QueryParam("keepNonSpecific") @DefaultValue("false") Boolean keepNonSpecific, // Optional, default false
            @Parameter(description = "How to collapse several probes mapping to one gene into a single row. Omit to return every vector.") @QueryParam("consolidate") ExpLevelConsolidationArg consolidate, // Optional, default everything is returned
            @Parameter(description = "Opaque keyset-pagination cursor token; mutually exclusive with `offset`.") @QueryParam("cursor") CursorArg cursorArg,
            @Parameter(description = PRECISE_DESCRIPTION) @QueryParam("precise") @DefaultValue("false") Boolean precise
    ) {
        return getDatasetsExpressionLevelsForGeneInTaxonInternal( geneArgService.getEntity( geneArg ), queryArg, filterArg, offsetArg, limitArg, keepNonSpecific, consolidate, cursorArg, precise );
    }

    /**
     * Retrieve the expression levels of a given gene and taxon across all datasets.
     */
    @GET
    @Path("/expressions/taxa/{taxon}/genes/{gene}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the expression levels of a gene and taxa among datasets matching the provided query and filter",
            description = "Supports two pagination modes. Legacy mode: pass `offset` (and `limit`); response includes `offset` and `totalElements`. "
                    + "Cursor mode (recommended for deep pagination): pass an opaque `cursor` token from a previous response's `nextCursor` / `prevCursor` field. "
                    + "`offset` and `cursor` are mutually exclusive -- passing a non-null `cursor` selects cursor mode. "
                    + "In cursor mode the dataset list is always sorted by ascending `datasetId`; the path-derived `{taxon}` scope is preserved at gene-resolution time identically to the offset variant; "
                    + "`totalElements` is `null` by default (no count query per request).",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The gene's expression levels across the taxon's matching datasets, in whichever pagination envelope the request selected.",
                            content = @Content(schema = @Schema(oneOf = {
                                    QueriedAndFilteredAndInferredAndPaginatedResponseDataObjectExperimentExpressionLevelsValueObject.class,
                                    QueriedAndFilteredAndInferredAndCursorPaginatedResponseDataObjectExperimentExpressionLevelsValueObject.class
                            }))),
            })
    public Object getDatasetsExpressionLevelsForGeneInTaxon(
            @Parameter(description = "Taxon identifier: its id, or its scientific or common name. The id is unambiguous.") @PathParam("taxon") TaxonArg<?> taxonArg,
            @Parameter(description = "Gene identifier: an NCBI id, an Ensembl id, or an official symbol. The NCBI id is unambiguous; an official symbol can resolve to a homologue in another taxon.") @PathParam("gene") GeneArg<?> geneArg,
            @Parameter(description = "Restrict the results to those matching a full-text query.") @QueryParam("query") QueryArg queryArg,
            @Parameter(description = "Restrict the results with a filter expression. The schema documents the syntax and lists the properties available.") @QueryParam("filter") @DefaultValue("") FilterArg<ExpressionExperiment> filterArg,
            @Parameter(description = "How many results to skip before the page begins. Mutually exclusive with `cursor`.") @QueryParam("offset") @DefaultValue("0") OffsetArg offsetArg,
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("20") LimitArg limitArg,
            @Parameter(description = "Keep probes that map to more than one gene; they are dropped by default.") @QueryParam("keepNonSpecific") @DefaultValue("false") Boolean keepNonSpecific, // Optional, default false
            @Parameter(description = "How to collapse several probes mapping to one gene into a single row. Omit to return every vector.") @QueryParam("consolidate") ExpLevelConsolidationArg consolidate, // Optional, default everything is returned
            @Parameter(description = "Opaque keyset-pagination cursor token; mutually exclusive with `offset`.") @QueryParam("cursor") CursorArg cursorArg,
            @Parameter(description = PRECISE_DESCRIPTION) @QueryParam("precise") @DefaultValue("false") Boolean precise
    ) {
        return getDatasetsExpressionLevelsForGeneInTaxonInternal( geneArgService.getEntityWithTaxon( geneArg, taxonArgService.getEntity( taxonArg ) ), queryArg, filterArg, offsetArg, limitArg, keepNonSpecific, consolidate, cursorArg, precise );
    }

    private Object getDatasetsExpressionLevelsForGeneInTaxonInternal( Gene gene, @Nullable QueryArg queryArg, FilterArg<ExpressionExperiment> filterArg, OffsetArg offsetArg, LimitArg limitArg, boolean keepNonSpecific, @Nullable ExpLevelConsolidationArg consolidate, @Nullable CursorArg cursorArg, boolean precise ) {
        Collection<OntologyTerm> inferredTerms = new HashSet<>();
        Filters filter = datasetArgService.getFilters( filterArg, null, inferredTerms );
        Sort sort = datasetArgService.getSort( SortArg.valueOf( "+id" ) );
        List<Long> datasetIds = expressionExperimentService.loadIdsWithCache( filter, sort );
        LinkedHashSet<Throwable> warnings = new LinkedHashSet<>();
        if ( queryArg != null ) {
            datasetIds.retainAll( datasetArgService.getIdsForSearchQuery( queryArg, warnings ) );
        }
        if ( cursorArg != null ) {
            // Mutual-exclusion: a non-null cursor selects cursor mode. The default offset=0 is
            // not considered user-supplied (parallels step 1u /datasets/{dataset}/subSets/{subSet}/samples
            // and earlier steps). In cursor mode the sortSpec is fixed at "+datasetId" -- the
            // underlying datasetIds list is loaded +id sorted (loadIdsWithCache(filter, +id)) and
            // the cursor pages over that in-memory list. The filter and (optional) search-query
            // intersection are applied identically to the offset variant; only the slicing
            // strategy changes. totalElements is omitted (cursor mode does not count per request).
            CursorPage<ExperimentExpressionLevelsValueObject> page = sliceExpressionLevelsByCursor(
                    datasetIds, gene, keepNonSpecific, consolidate, cursorArg.getValue(), limitArg.getValue(), precise );
            return new QueriedAndFilteredAndInferredAndCursorPaginatedResponseDataObject<>(
                    page, queryArg != null ? queryArg.getValue() : null, filter, new String[] { "datasetId" }, inferredTerms )
                    .addWarnings( warnings, "query", LocationType.QUERY );
        }
        int offset = offsetArg.getValue();
        int limit = limitArg.getValue();
        Slice<ExperimentExpressionLevelsValueObject> slice = new Slice<>( applyJsonPrecision( processedExpressionDataVectorService
                .getExpressionLevelsByIds( sliceIds( datasetIds, offset, limit ),
                        Collections.singleton( gene ),
                        keepNonSpecific,
                        consolidate == null ? null : consolidate.getValue() ), precise ), sort, offset, limit, ( long ) datasetIds.size() );
        return paginate( slice, queryArg != null ? queryArg.getValue() : null, filter, new String[] { "datasetId" }, inferredTerms )
                .addWarnings( warnings, "query", LocationType.QUERY );
    }

    /**
     * In-memory keyset-paginate the +id-sorted {@code datasetIds} list, then materialize the
     * expression-level value objects for that window. Mirrors the offset variant's
     * {@link #sliceIds(List, int, int)} + {@link ProcessedExpressionDataVectorService#getExpressionLevelsByIds(Collection, Collection, boolean, String)}
     * pipeline but routes through cursor semantics (lastSeenId + direction) instead of (offset, limit).
     * <p>
     * The cursor sortSpec is "+datasetId" -- that's the field name exposed in the response
     * payload's groupBy contract. The DAO-side ee.id-asc ordering produced by
     * {@code loadIdsWithCache(filter, +id sort)} is the same canonical ordering this cursor
     * pages over, so cursor and offset modes scan the same sequence.
     */
    private CursorPage<ExperimentExpressionLevelsValueObject> sliceExpressionLevelsByCursor(
            List<Long> datasetIds, Gene gene, boolean keepNonSpecific,
            @Nullable ExpLevelConsolidationArg consolidate, @Nullable Cursor cursor, int limit, boolean precise ) {
        if ( limit <= 0 ) {
            throw new MalformedArgException( "Cursor page limit must be > 0.", null );
        }
        final String expectedSortSpec = "+datasetId";
        boolean backward = false;
        Long lastSeenId = null;
        if ( cursor != null ) {
            if ( !expectedSortSpec.equals( cursor.getSortSpec() ) ) {
                throw new MalformedArgException( "Cursor sort spec '" + cursor.getSortSpec()
                        + "' does not match the requested sort '" + expectedSortSpec + "'.", null );
            }
            Object[] key = cursor.getKeyTuple();
            if ( key.length != 1 ) {
                throw new MalformedArgException( "Cursor key tuple must have exactly 1 component for sort '"
                        + expectedSortSpec + "'; got " + key.length + ".", null );
            }
            try {
                lastSeenId = ( ( Number ) key[0] ).longValue();
            } catch ( ClassCastException e ) {
                throw new MalformedArgException( "Cursor key component must be numeric for sort '"
                        + expectedSortSpec + "'.", e );
            }
            backward = cursor.getDirection() == Cursor.Direction.BACKWARD;
        }

        // Walk the +id sorted in-memory list, applying the cursor's window predicate. Pull
        // limit+1 ids to detect hasMore; reverse the slice when the request was BACKWARD so
        // the returned page is always ascending datasetId in client-visible order.
        List<Long> windowIds = new ArrayList<>( limit + 1 );
        if ( backward ) {
            // BACKWARD: take ids strictly less than lastSeenId, scanning from the tail.
            // datasetIds is +id sorted; walk it in reverse to fill up to limit+1 ids whose
            // value is less than the cursor key.
            for ( int i = datasetIds.size() - 1; i >= 0 && windowIds.size() < limit + 1; i-- ) {
                Long id = datasetIds.get( i );
                if ( lastSeenId == null || id < lastSeenId ) {
                    windowIds.add( id );
                }
            }
            // Collected in descending id order; reverse for ascending client-visible output.
            Collections.reverse( windowIds );
        } else {
            for ( int i = 0; i < datasetIds.size() && windowIds.size() < limit + 1; i++ ) {
                Long id = datasetIds.get( i );
                if ( lastSeenId == null || id > lastSeenId ) {
                    windowIds.add( id );
                }
            }
        }
        boolean hasMore = windowIds.size() > limit;
        if ( hasMore ) {
            windowIds = backward
                    // backward over-read sits at the FRONT (smaller ids); drop the head item.
                    ? new ArrayList<>( windowIds.subList( 1, windowIds.size() ) )
                    // forward over-read sits at the TAIL; drop the tail item.
                    : new ArrayList<>( windowIds.subList( 0, limit ) );
        }

        List<ExperimentExpressionLevelsValueObject> data = windowIds.isEmpty()
                ? Collections.emptyList()
                : applyJsonPrecision( processedExpressionDataVectorService.getExpressionLevelsByIds( windowIds,
                Collections.singleton( gene ), keepNonSpecific,
                consolidate == null ? null : consolidate.getValue() ), precise );

        String nextCursor = null;
        String prevCursor = null;
        if ( !windowIds.isEmpty() ) {
            Long lastId = windowIds.get( windowIds.size() - 1 );
            Long firstId = windowIds.get( 0 );
            // forward: emit nextCursor only when there's another page in the forward direction
            // backward: we know at least one page exists ahead (we just came from there), so
            // always emit nextCursor when navigating backward.
            if ( backward || hasMore ) {
                nextCursor = new Cursor( expectedSortSpec, new Object[] { lastId }, Cursor.Direction.FORWARD ).encode();
            }
            // emit prevCursor whenever we have a cursor (at least one page is behind us) OR
            // when the forward over-read indicated we already advanced past the first page.
            if ( cursor != null ) {
                prevCursor = new Cursor( expectedSortSpec, new Object[] { firstId }, Cursor.Direction.BACKWARD ).encode();
            }
        }

        Sort idSort = Sort.by( null, "datasetId", Sort.Direction.ASC, Sort.NullMode.LAST, "datasetId" );
        return new CursorPage<>( data, idSort, limit, nextCursor, prevCursor, null );
    }

    /**
     * Retrieves the expression levels of given genes on given datasets.
     *
     * @param datasets        a list of dataset identifiers separated by commas (','). The identifiers can either be the
     *                        ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                        is more efficient. Only datasets that user has access to will be available.
     *                        <p>
     *                        You can combine various identifiers in one query, but an invalid identifier will cause the
     *                        call to yield an error.
     *                        </p>
     * @param taxonArg        a taxon to retrieve gene identifiers from
     * @param genes           a list of gene identifiers, separated by commas (','). Identifiers can be one of
     *                        NCBI ID, Ensembl ID or official symbol. NCBI ID is the most efficient (and
     *                        guaranteed to be unique) identifier. Official symbol will return a random homologue. Use
     *                        one
     *                        of the IDs to specify the correct taxon - if the gene taxon does not match the taxon of
     *                        the
     *                        given datasets, expression levels for that gene will be missing from the response.
     *                        <p>
     *                        You can combine various identifiers in one query, but an invalid identifier will cause the
     *                        call to yield an error.
     *                        </p>
     * @param keepNonSpecific whether to keep elements that are mapped to multiple genes.
     * @param consolidate     whether genes with multiple elements should consolidate the information. The options are:
     *                        <ul>
     *                        <li>pickmax: only return the vector that has the highest expression (mean over all its
     *                        bioAssays)</li>
     *                        <li>pickvar: only return the vector with highest variance of expression across its
     *                        bioAssays</li>
     *                        <li>average: create a new vector that will average the bioAssay values from all
     *                        vectors</li>
     *                        </ul>
     */
    @GET
    @Path("/{datasets}/expressions/taxa/{taxon}/genes/{genes}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the expression data matrix of a set of datasets and genes",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The expression matrix for the requested genes across the requested datasets, restricted to the taxon.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<List<ExperimentExpressionLevelsValueObject>> getDatasetsExpressionLevelsForGenesInTaxon( // Params:
            @Parameter(description = "Dataset identifiers, comma-separated. Each is an ExpressionExperiment id or short name.") @PathParam("datasets") DatasetArrayArg datasets, // Required
            @Parameter(description = "Taxon identifier: its id, or its scientific or common name. The id is unambiguous.") @PathParam("taxon") TaxonArg<?> taxonArg, // Required
            @Parameter(description = "Gene identifiers, comma-separated.") @PathParam("genes") GeneArrayArg genes, // Required
            @Parameter(description = "Keep probes that map to more than one gene; they are dropped by default.") @QueryParam("keepNonSpecific") @DefaultValue("false") Boolean keepNonSpecific, // Optional, default false
            @Parameter(description = "How to collapse several probes mapping to one gene into a single row. Omit to return every vector.") @QueryParam("consolidate") ExpLevelConsolidationArg consolidate, // Optional, default everything is returned
            @Parameter(description = PRECISE_DESCRIPTION) @QueryParam("precise") @DefaultValue("false") Boolean precise
    ) {
        return respond( applyJsonPrecision( processedExpressionDataVectorService
                .getExpressionLevels( datasetArgService.getEntities( datasets ),
                        geneArgService.getEntitiesWithTaxon( genes, taxonArgService.getEntity( taxonArg ) ),
                        keepNonSpecific,
                        consolidate == null ? null : consolidate.getValue() ), precise )
        );
    }

    @GET
    @Path("/{datasets}/expressions/genes/{genes}")
    @Costly("vectors")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the expression data matrix of a set of datasets and genes",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The expression matrix for the requested genes across the requested datasets.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "503", description = ApiDocs.CAPACITY_503_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public ResponseDataObject<List<ExperimentExpressionLevelsValueObject>> getDatasetsExpressionLevelsForGenes( // Params:
            @Parameter(description = "Dataset identifiers, comma-separated. Each is an ExpressionExperiment id or short name.") @PathParam("datasets") DatasetArrayArg datasets, // Required
            @Parameter(description = "Gene identifiers, comma-separated.") @PathParam("genes") GeneArrayArg genes, // Required
            @Parameter(description = "Keep probes that map to more than one gene; they are dropped by default.") @QueryParam("keepNonSpecific") @DefaultValue("false") Boolean
                    keepNonSpecific, // Optional, default false
            @Parameter(description = "How to collapse several probes mapping to one gene into a single row. Omit to return every vector.") @QueryParam("consolidate") ExpLevelConsolidationArg
                    consolidate, // Optional, default everything is returned
            @Parameter(description = PRECISE_DESCRIPTION) @QueryParam("precise") @DefaultValue("false") Boolean precise
    ) {
        return respond( applyJsonPrecision( processedExpressionDataVectorService
                .getExpressionLevels( datasetArgService.getEntities( datasets ),
                        geneArgService.getEntities( genes ), keepNonSpecific,
                        consolidate == null ? null : consolidate.getValue() ), precise )
        );
    }

    /**
     * Retrieves the expression levels of genes highly expressed in the given component on given datasets.
     *
     * @param datasets        a list of dataset identifiers separated by commas (','). The identifiers can either be the
     *                        ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                        is more efficient. Only datasets that user has access to will be available.
     *                        <p>
     *                        You can combine various identifiers in one query, but an invalid identifier will cause the
     *                        call to yield an error.
     *                        </p>
     * @param limit           maximum amount of returned gene-probe expression level pairs.
     * @param component       the pca component to limit the results to.
     * @param keepNonSpecific whether to keep elements that are mapped to multiple genes.
     * @param consolidate     whether genes with multiple elements should consolidate the information. The options are:
     *                        <ul>
     *                        <li>pickmax: only return the vector that has the highest expression (mean over all its
     *                        bioAssays)</li>
     *                        <li>pickvar: only return the vector with highest variance of expression across its
     *                        bioAssays</li>
     *                        <li>average: create a new vector that will average the bioAssay values from all
     *                        vectors</li>
     *                        </ul>
     */
    @GET
    @Path("/{datasets}/expressions/pca")
    @Costly("viz")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the principal components (PCA) of a set of datasets",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The principal components of the requested datasets.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "503", description = ApiDocs.CAPACITY_503_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public ResponseDataObject<List<ExperimentExpressionLevelsValueObject>> getDatasetsExpressionPca( // Params:
            @Parameter(description = "Dataset identifiers, comma-separated. Each is an ExpressionExperiment id or short name.") @PathParam("datasets") DatasetArrayArg datasets, // Required
            @Parameter(description = "Which principal component to return, 1-based.") @QueryParam("component") @DefaultValue("1") Integer component, // Required, default 1
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("100") LimitArg limit, // Optional, default 100
            @Parameter(description = "Keep probes that map to more than one gene; they are dropped by default.") @QueryParam("keepNonSpecific") @DefaultValue("false") Boolean
                    keepNonSpecific, // Optional, default false
            @Parameter(description = "How to collapse several probes mapping to one gene into a single row. Omit to return every vector.") @QueryParam("consolidate") ExpLevelConsolidationArg
                    consolidate, // Optional, default everything is returned
            @Parameter(description = PRECISE_DESCRIPTION) @QueryParam("precise") @DefaultValue("false") Boolean precise
    ) {
        return respond( applyJsonPrecision( processedExpressionDataVectorService
                .getExpressionLevelsPca( datasetArgService.getEntities( datasets ), limit.getValueNoMaximum(),
                        component, keepNonSpecific,
                        consolidate == null ? null : consolidate.getValue() ), precise )
        );
    }

    /**
     * Retrieves the expression levels of genes highly expressed in the given component on given datasets.
     *
     * @param datasets        a list of dataset identifiers separated by commas (','). The identifiers can either be the
     *                        ExpressionExperiment ID or its short name (e.g. GSE1234). Retrieval by ID
     *                        is more efficient. Only datasets that user has access to will be available.
     *                        <p>
     *                        You can combine various identifiers in one query, but an invalid identifier will cause the
     *                        call to yield an error.
     *                        </p>
     * @param diffExSet       the ID of the differential expression set to retrieve the data from.
     * @param threshold       the FDR threshold that the differential expression has to meet to be included in the response.
     * @param limit           maximum amount of returned gene-probe expression level pairs.
     * @param keepNonSpecific whether to keep elements that are mapped to multiple genes.
     * @param consolidate     whether genes with multiple elements should consolidate the information. The options are:
     *                        <ul>
     *                        <li>pickmax: only return the vector that has the highest expression (mean over all its
     *                        bioAssays)</li>
     *                        <li>pickvar: only return the vector with highest variance of expression across its
     *                        bioAssays</li>
     *                        <li>average: create a new vector that will average the bioAssay values from all
     *                        vectors</li>
     *                        </ul>
     */
    @GET
    @Path("/{datasets}/expressions/differential")
    @Costly("diffex")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve the expression levels of a set of datasets subject to a threshold on their differential expressions",
            description = "Each entry under data[].geneExpressionLevels[] also carries gene-level "
                    + "metadata (officialName, ensemblId) and contrast statistics for the chosen "
                    + "result set: correctedPvalue and pvalue come from the per-row "
                    + "DifferentialExpressionAnalysisResult that the endpoint ranks by (ordered by "
                    + "correctedPvalue ascending, nulls last), and log2FoldChange is taken from the "
                    + "single contrast on that row — or, for multi-contrast result sets, from the "
                    + "contrast with the smallest uncorrected p-value on that row. When a gene maps "
                    + "to several probes, the most-significant probe row is used. All five fields are "
                    + "nullable and are additive — existing fields are unchanged.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The expression levels of the requested datasets, restricted by the differential expression threshold.", useReturnTypeSchema = true, content = @Content()),
                    @ApiResponse(responseCode = "503", description = ApiDocs.CAPACITY_503_DESCRIPTION,
                            headers = @Header(name = ApiDocs.RETRY_AFTER, description = ApiDocs.RETRY_AFTER_DESCRIPTION, schema = @Schema(type = "string")),
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class)))
            })
    public ResponseDataObject<List<ExperimentExpressionLevelsValueObject>> getDatasetsDifferentialExpression( // Params:
            @Parameter(description = "Dataset identifiers, comma-separated. Each is an ExpressionExperiment id or short name.") @PathParam("datasets") DatasetArrayArg datasets, // Required
            @Parameter(description = "Identifier of the result set whose differential expression threshold selects the datasets.") @QueryParam("diffExSet") Long diffExSet, // Required
            @Parameter(description = PVALUE_THRESHOLD_DESCRIPTION) @QueryParam("threshold") @DefaultValue("1.0") Double threshold, // Optional, default 1.0
            @Parameter(description = "Maximum number of results to return.") @QueryParam("limit") @DefaultValue("100") LimitArg limit, // Optional, default 100
            @Parameter(description = "Keep results from non-specific probes.") @QueryParam("keepNonSpecific") @DefaultValue("false") Boolean keepNonSpecific, // Optional, default false
            @Parameter(description = "Strategy for consolidating expression of multiple probes for a given gene.") @QueryParam("consolidate") ExpLevelConsolidationArg consolidate, // Optional, default everything is returned
            @Parameter(description = PRECISE_DESCRIPTION) @QueryParam("precise") @DefaultValue("false") Boolean precise
    ) {
        if ( diffExSet == null ) {
            throw new BadRequestException( "The 'diffExSet' query parameter must be supplied." );
        }
        return respond( applyJsonPrecision( processedExpressionDataVectorService
                .getExpressionLevelsDiffEx( datasetArgService.getEntities( datasets ),
                        diffExSet, threshold, limit.getValueNoMaximum(), keepNonSpecific,
                        consolidate == null ? null : consolidate.getValue() ), precise )
        );
    }

    /**
     * Retrieve a "refreshed" dataset.
     * <p>
     * This has the main side effect of refreshing the second-level cache with the contents of the database.
     */
    @GET
    @PreAuthorize("hasAuthority('GROUP_CURATOR')")
    @Path("/{dataset}/refresh")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Retrieve a refreshed dataset",
            security = {
                    @SecurityRequirement(name = "basicAuth", scopes = { "GROUP_ADMIN" }),
                    @SecurityRequirement(name = "cookieAuth", scopes = { "GROUP_ADMIN" })
            },
            responses = {
                    @ApiResponse(responseCode = "201", description = "The refreshed dataset. This GET rebuilds cached state, which is why it answers 201 rather than 200.", content = @Content(schema = @Schema(implementation = ResponseDataObjectExpressionExperimentValueObject.class)))
            })
    public Response refreshDataset(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Refresh processed data vectors.") @QueryParam("refreshVectors") @DefaultValue("false") Boolean refreshVectors,
            @Parameter(description = "Refresh experiment reports which include differential expression analyses and batch effects.") @QueryParam("refreshReports") @DefaultValue("false") Boolean refreshReports
    ) {
        Long id = datasetArgService.getEntityId( datasetArg );
        if ( id == null ) {
            throw new NotFoundException( "No dataset matches " + datasetArg );
        }
        ExpressionExperiment ee = expressionExperimentService.loadAndThawLiteWithRefreshCacheMode( id );
        if ( ee == null ) {
            throw new NotFoundException( "No dataset with ID " + id );
        }
        if ( refreshVectors ) {
            processedExpressionDataVectorService.evictFromCache( ee );
        }
        if ( refreshReports ) {
            expressionExperimentReportService.evictFromCache( id );
        }
        return Response.created( URI.create( "/datasets/" + ee.getId() ) )
                .entity( new ResponseDataObjectExpressionExperimentValueObject( expressionExperimentService.loadValueObject( ee ) ) )
                .build();
    }

    /**
     * Retrieve all the "groups" of subsets of a dataset.
     * <p>
     * Each group of subsets is logically organized by a {@link BioAssayDimension} that holds its assays. We don't
     * expose that aspect however, and simply use the ID of the BAD as ID of the group.
     */
    @GET
    @Path("/{dataset}/subSetGroups")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Obtain all the subset groups of a dataset",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's subset groups.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<List<ExpressionExperimentSubSetGroupValueObject>> getDatasetSubSetGroups(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        return respond( expressionExperimentService.getSubSetsByDimension( ee )
                .entrySet()
                .stream()
                .map( e -> {
                    Map<ExperimentalFactor, Map<FactorValue, ExpressionExperimentSubSet>> ssvs = expressionExperimentService.getSubSetsByFactorValue( ee, e.getKey() );
                    List<QuantitationTypeValueObject> qts = expressionExperimentService.getQuantitationTypes( ee, e.getKey() ).stream()
                            .sorted( Comparator.comparing( QuantitationType::getName ) )
                            .map( qt -> new QuantitationTypeValueObject( qt, ee, quantitationTypeService.getDataVectorType( qt ) ) )
                            .collect( Collectors.toList() );
                    return createSubSetGroup( e.getKey(), e.getValue(), ssvs, qts, false, false );
                } )
                .collect( Collectors.toList() ) );
    }

    @GET
    @Path("/{dataset}/subSetGroups/{subSetGroup}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Obtain a specific subset group of a dataset",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The subset group.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<ExpressionExperimentSubSetGroupValueObject> getDatasetSubSetGroup(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the dataset subset group.") @PathParam("subSetGroup") Long bioAssayDimensionId,
            @Parameter(description = "Include `predictedOutlier` on each subset's assays. Off by default: it loads the "
                    + "dataset's whole sample-correlation matrix. The curated `outlier` flag is always returned.")
            @QueryParam("includePredictedOutliers") @DefaultValue("false") boolean includePredictedOutliers
    ) {
        ExpressionExperiment ee = datasetArgService.getEntity( datasetArg );
        // this is preferred, because it does not require any data to be present
        BioAssayDimension bad = expressionExperimentService.getBioAssayDimensionById( ee, bioAssayDimensionId );
        if ( bad == null ) {
            throw new NotFoundException( "No subset group with ID " + bioAssayDimensionId );
        }
        Map<ExperimentalFactor, Map<FactorValue, ExpressionExperimentSubSet>> ssvs = expressionExperimentService.getSubSetsByFactorValue( ee, bad );
        List<QuantitationTypeValueObject> qts = expressionExperimentService.getQuantitationTypes( ee, bad ).stream()
                .sorted( Comparator.comparing( QuantitationType::getName ) )
                .map( qt -> new QuantitationTypeValueObject( qt, ee, quantitationTypeService.getDataVectorType( qt ) ) )
                .collect( Collectors.toList() );
        return respond( createSubSetGroup( bad, expressionExperimentService.getSubSetsWithBioAssays( ee, bad ), ssvs, qts, true, includePredictedOutliers ) );
    }

    private ExpressionExperimentSubSetGroupValueObject createSubSetGroup( BioAssayDimension bad,
            Collection<ExpressionExperimentSubSet> subsets,
            Map<ExperimentalFactor, Map<FactorValue, ExpressionExperimentSubSet>> ssvs,
            List<QuantitationTypeValueObject> qts,
            boolean includeAssays, boolean includePredictedOutliers ) {
        Map<ExpressionExperimentSubSet, Set<FactorValue>> fvs = new HashMap<>();
        ssvs.forEach( ( ef, s2fv ) -> {
            s2fv.forEach( ( fv, s ) -> {
                fvs.computeIfAbsent( s, k -> new HashSet<>() ).add( fv );
            } );
        } );
        List<ExperimentalFactorValueObject> factors = ssvs.keySet().stream()
                .sorted( Comparator.comparing( ExperimentalFactor::getName ) )
                // don't include values, those are already included in the subsets
                .map( ef -> new ExperimentalFactorValueObject( ef, false ) )
                .collect( Collectors.toList() );
        List<ExpressionExperimentSubsetWithFactorValuesObject> ssvos = subsets.stream()
                // TODO order the subsets by how they appear in the BioAssayDimension
                .sorted( Comparator.comparing( ExpressionExperimentSubSet::getName ) )
                .map( subset -> {
                    Map<ArrayDesign, ArrayDesignValueObject> id2advo;
                    Map<BioAssay, BioAssay> assay2sourceAssayMap;
                    if ( includeAssays ) {
                        id2advo = new HashMap<>();
                        for ( BioAssay ba : subset.getBioAssays() ) {
                            id2advo.computeIfAbsent( ba.getArrayDesignUsed(), ArrayDesignValueObject::new );
                            if ( ba.getOriginalPlatform() != null ) {
                                id2advo.computeIfAbsent( ba.getOriginalPlatform(), ArrayDesignValueObject::new );
                            }
                        }
                        assay2sourceAssayMap = BioAssayUtils.createBioAssayToSourceBioAssayMap( subset.getSourceExperiment(), subset.getBioAssays() );
                    } else {
                        id2advo = null;
                        assay2sourceAssayMap = null;
                    }
                    ExpressionExperimentSubsetWithFactorValuesObject vo = new ExpressionExperimentSubsetWithFactorValuesObject( subset, fvs.get( subset ), id2advo, includeAssays, assay2sourceAssayMap );
                    if ( includeAssays && includePredictedOutliers ) {
                        datasetArgService.populateOutliers( subset.getSourceExperiment(), vo.getBioAssays() );
                    }
                    return vo;
                } )
                .collect( Collectors.toList() );
        return new ExpressionExperimentSubSetGroupValueObject( bad, ssvos, factors, qts );
    }

    @GET
    @Path("/{dataset}/subSets")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Obtain all subsets of a dataset",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The dataset's subsets.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<List<ExpressionExperimentSubSetWithGroupsValueObject>> getDatasetSubSets(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg
    ) {
        Map<ExpressionExperimentSubSet, List<Long>> subSetGroups = datasetArgService.getSubSetsGroupIds( datasetArg );
        return respond( datasetArgService.getSubSets( datasetArg ).stream()
                .map( subset -> new ExpressionExperimentSubSetWithGroupsValueObject( subset, subSetGroups.getOrDefault( subset, Collections.emptyList() ) ) )
                .collect( Collectors.toList() ) );
    }

    @GET
    @Path("/{dataset}/subSets/{subSet}")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Obtain a specific subset of a dataset",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The subset.", useReturnTypeSchema = true, content = @Content())
            })
    public ResponseDataObject<ExpressionExperimentSubSetWithGroupsValueObject> getDatasetSubSetById(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the dataset subset.") @PathParam("subSet") Long subSetId
    ) {
        ExpressionExperimentSubSet subset = datasetArgService.getSubSet( datasetArg, subSetId );
        List<Long> subSetGroups = datasetArgService.getSubSetGroupIds( datasetArg, subset );
        return respond( new ExpressionExperimentSubSetWithGroupsValueObject( subset, subSetGroups ) );
    }

    /**
     * Retrieves the samples of a specific subset of a dataset.
     * <p>
     * Step 1u of {@code CURSOR_PAGINATION_STEP1_PLAN.md} adds an opt-in cursor-mode branch
     * parallel to step 1k ({@code /datasets/{dataset}/samples}). The legacy mode (no
     * {@code cursor}) is preserved byte-for-byte: an unpaginated
     * {@link ResponseDataObject}{@code <List<BioAssayValueObject>>} with the full subset
     * sample list. Cursor mode is available for consistency with the other listings; a
     * subset's assay list itself stays small (single-cell size is in cells, not assays).
     * Cursor mode always sorts by ascending {@code id}; the
     * path-derived {@code subSet.id = ?} constraint is preserved across modes;
     * {@code totalElements} is {@code null} by default (no count query per request).
     */
    @GET
    @Path("/{dataset}/subSets/{subSet}/samples")
    @Produces(MediaType.APPLICATION_JSON)
    @Operation(summary = "Obtain the samples of a specific subset of a dataset",
            description = "Legacy mode (neither `cursor` nor `limit`): returns the full unpaginated assay list in the existing shape. "
                    + "Cursor mode: send `limit` to get the first page, then pass the opaque `cursor` token from the response's `nextCursor` / `prevCursor` field to walk. "
                    + "`limit` alone is enough to start. "
                    + "In cursor mode the result is always sorted by ascending `id` (cursor mode forces a single-component id sort pending the indexed-column audit in phase B); "
                    + "the path-derived `subSet.id = ?` constraint is preserved; `totalElements` is `null` by default (no count query per request).",
            responses = {
                    @ApiResponse(responseCode = "200", description = "The subset's samples — a plain list, or the cursor envelope when a `cursor` was supplied.",
                            content = @Content(schema = @Schema(oneOf = {
                                    ResponseDataObjectListBioAssayValueObject.class,
                                    CursorPaginatedResponseDataObjectBioAssayValueObject.class
                            }))),
                    @ApiResponse(responseCode = "404", description = "The dataset or subset does not exist.",
                            content = @Content(schema = @Schema(implementation = ResponseErrorObject.class))) })
    public Object getDatasetSubSetSamples(
            @Parameter(description = "Dataset identifier: either the ExpressionExperiment id or its short name (e.g. GSE1234). Resolving by id is faster.") @PathParam("dataset") DatasetArg<?> datasetArg,
            @Parameter(description = "Identifier of the dataset subset.") @PathParam("subSet") Long subSetId,
            @Parameter(description = "Opaque keyset-pagination cursor token.")
            @QueryParam("cursor") CursorArg cursorArg,
            @Parameter(description = "Page size. Supplying it selects cursor mode, starting at the first page when no `cursor` is given; "
                    + "defaults to " + DEFAULT_CURSOR_LIMIT_DOC + " when a `cursor` is given without one. Omit both to get the unpaginated legacy body.")
            @QueryParam("limit") LimitArg limitArg,
            @Parameter(description = "Include `predictedOutlier`, the median-correlation algorithm's guess. "
                    + "Off by default: computing it loads the dataset's whole sample-correlation matrix, which is "
                    + "unrelated to the page size and can exceed the request timeout on large datasets. The curated "
                    + "`outlier` flag is always returned regardless of this parameter.")
            @QueryParam("includePredictedOutliers") @DefaultValue("false") boolean includePredictedOutliers
    ) {
        // Either parameter selects cursor mode: a `cursor` continues a walk, a bare `limit` starts one.
        // See #cursorLimit for why a bare `limit` no longer answers 400.
        if ( cursorArg != null || limitArg != null ) {
            CursorPage<BioAssayValueObject> page = datasetArgService.getSubSetSamplesByCursor( datasetArg, subSetId,
                    cursorArg != null ? cursorArg.getValue() : null, cursorLimit( limitArg ), includePredictedOutliers );
            return paginateByCursor( page, new String[] { "id" } );
        }
        return respond( datasetArgService.getSubSetSamples( datasetArg, subSetId, includePredictedOutliers ) );
    }

    /**
     * A group of subsets, logically organized by a {@link BioAssayDimension}.
     *
     * @author poirigui
     */
    @Getter
    public static class ExpressionExperimentSubSetGroupValueObject {

        private final Long id;

        private final String name;

        /**
         * List of factors that are associated with the subsets in this group.
         */
        private final List<ExperimentalFactorValueObject> factors;

        private final List<QuantitationTypeValueObject> quantitationTypes;

        private final List<ExpressionExperimentSubsetWithFactorValuesObject> subSets;

        public ExpressionExperimentSubSetGroupValueObject( BioAssayDimension bioAssayDimension, List<ExpressionExperimentSubsetWithFactorValuesObject> subSets, List<ExperimentalFactorValueObject> factors, List<QuantitationTypeValueObject> quantitationTypes ) {
            this.id = bioAssayDimension.getId();
            // FIXME: make the name generation more robust, it's only tailored to how we name single-cell subsets
            this.name = StringUtils.removeEnd( StringUtils.getCommonPrefix( subSets.stream().map( ExpressionExperimentSubsetValueObject::getName ).toArray( String[]::new ) ), " - " );
            this.subSets = subSets;
            this.factors = factors;
            this.quantitationTypes = quantitationTypes;
        }
    }

    @Getter
    public static class ExpressionExperimentSubsetWithFactorValuesObject extends ExpressionExperimentSubsetValueObject {

        private final List<FactorValueBasicValueObject> factorValues;

        /**
         * @param factorValues the subset's factor values, or null when it has none. 🛑 A single-cell
         *                     subset is cut from a cell-level characteristic and never carries a
         *                     factor value ({@code SingleCellExpressionExperimentSubSetServiceImpl}
         *                     copies the characteristic rather than referencing an FV), so the map
         *                     lookup that feeds this misses and hands over null. Dereferencing it
         *                     made {@code GET /datasets/{id}/subSetGroups} a 500 on exactly the
         *                     datasets the cell-type work lives on — 44580 failed while 38390, whose
         *                     subsets are factor-cut, succeeded. Having no factor values is a normal
         *                     state for a subset, not an error, so it yields an empty list.
         */
        public ExpressionExperimentSubsetWithFactorValuesObject( ExpressionExperimentSubSet subset,
                @Nullable Set<FactorValue> factorValues,
                @Nullable Map<ArrayDesign, ArrayDesignValueObject> id2advo,
                boolean includeAssays, @Nullable Map<BioAssay, BioAssay> assay2sourceAssayMap ) {
            super( subset, id2advo, assay2sourceAssayMap, includeAssays, true, true );
            this.factorValues = factorValues == null ? Collections.emptyList() : factorValues.stream()
                    .map( FactorValueBasicValueObject::new )
                    .collect( Collectors.toList() );
        }
    }

    @Getter
    public static class ExpressionExperimentSubSetWithGroupsValueObject extends ExpressionExperimentSubsetValueObject {

        private final List<Long> subSetGroupIds;

        public ExpressionExperimentSubSetWithGroupsValueObject( ExpressionExperimentSubSet subset, List<Long> subSetGroupIds ) {
            super( subset, null, null, false, true, false );
            this.subSetGroupIds = subSetGroupIds;
        }
    }

    public static class ResponseDataObjectExpressionExperimentValueObject extends ResponseDataObject<ExpressionExperimentValueObject> {

        public ResponseDataObjectExpressionExperimentValueObject( ExpressionExperimentValueObject payload ) {
            super( payload );
        }
    }

    @Value
    public static class SimpleSVDValueObject {
        /**
         * BioAssay IDs
         * Order same as rows of the v matrix.
         */
        List<Long> bioAssayIds;
        /**
         * Order same as the rows of the v matrix.
         */
        List<Long> bioMaterialIds;

        /**
         * An array of values representing the fraction of the variance each component accounts for
         */
        double[] variances;
        double[][] vMatrix;

        /**
         * Both numeric payloads are rounded to {@link RoundingUtils#JSON_SIGNIFICANT_DIGITS} significant
         * digits, with no opt-out: this is a diagnostic, and nothing recomputes from it. On eid 2800 the
         * loadings serialize at a mean of 19.7 characters each, which is what makes the matrix the largest
         * part of the response.
         * <p>
         * {@link RoundingUtils#roundedCopy(double[][])} copies — {@code getVariances()} and
         * {@code getRawMatrix()} both hand back the SVDResult's own backing arrays.
         */
        public SimpleSVDValueObject( SVDResult svd ) {
            bioAssayIds = svd.getBioAssays().stream().map( BioAssay::getId ).collect( Collectors.toList() );
            bioMaterialIds = svd.getBioMaterials().stream().map( BioMaterial::getId ).collect( Collectors.toList() );
            variances = RoundingUtils.roundedCopy( svd.getVariances() );
            vMatrix = RoundingUtils.roundedCopy( svd.getVMatrix().getRawMatrix() );
        }
    }

    /**
     * Wire shape for {@link #getDatasetSampleCorrelation}: a symmetric N×N Pearson correlation
     * matrix with bioAssay ids + short names parallel to the rows/columns.
     */
    @Value
    public static class SampleCorrelationMatrixValueObject {

        /**
         * BioAssay ids in the order the rows / columns of {@link #values} appear.
         */
        Long[] bioAssayIds;

        /**
         * BioAssay short names parallel to {@link #bioAssayIds}, for axis labels. Entries may be
         * null for assays whose name has not been set.
         */
        String[] bioAssayShortNames;

        /**
         * Symmetric, row-major, N×N Pearson correlation matrix. {@code values[i][j]} is the
         * correlation in [-1, 1] between the i'th and j'th bioAssay.
         * Always sent UNMASKED — the UI applies any outlier-driven masking interactively.
         */
        double[][] values;

        /**
         * BioAssay ids the curator has explicitly flagged as outliers ({@link BioAssay#getIsOutlier()}).
         */
        Long[] actualOutlierBioAssayIds;

        /**
         * BioAssay ids the median-correlation algorithm flags as outliers
         * ({@link OutlierDetectionService#getOutlierDetails}). May overlap with
         * {@link #actualOutlierBioAssayIds} or stand alone.
         */
        Long[] predictedOutlierBioAssayIds;

        /**
         * Which stored matrix this is: {@code "regressed"} (major factors regressed out) or {@code "full"}
         * (none regressed). A caller asking for {@code best} gets one or the other and this is how it tells.
         */
        String matrix;

        /**
         * Currently always {@code null}; placeholder for a probe-filter caption once
         * {@link SampleCoexpressionAnalysisService} surfaces it.
         */
        @Nullable
        String filterDescription;

        /**
         * Currently always {@code "pearson"} — Gemma's only supported correlation method here.
         */
        @Nullable
        String method;

        public SampleCorrelationMatrixValueObject( DoubleMatrix<BioAssay, BioAssay> matrix, String matrixKind,
                Set<Long> actualOutlierIds, Set<Long> predictedOutlierIds ) {
            List<BioAssay> rowAssays = matrix.getRowNames();
            this.bioAssayIds = rowAssays.stream().map( BioAssay::getId ).toArray( Long[]::new );
            this.bioAssayShortNames = rowAssays.stream().map( BioAssay::getName ).toArray( String[]::new );
            this.values = roundToThreeDecimals( matrix.getRawMatrix() );
            this.matrix = matrixKind;
            this.actualOutlierBioAssayIds = actualOutlierIds.stream().sorted().toArray( Long[]::new );
            this.predictedOutlierBioAssayIds = predictedOutlierIds.stream().sorted().toArray( Long[]::new );
            this.filterDescription = null;
            this.method = "pearson";
        }

        /**
         * A full-precision double serializes as ~17 digits that gzip cannot compress, and three decimals is
         * finer than a correlation heatmap can show. Measured on eid 3937 (278 samples): 564 KB gzipped at
         * full precision, 101 KB at three decimals.
         * <p>
         * Copies rather than rounding in place — {@code getRawMatrix()} hands back the loaded matrix's own
         * backing array. NaN is preserved: a masked cell must stay masked, and {@code Math.round} would
         * turn it into 0.0, which reads as "these samples do not correlate".
         */
        private static double[][] roundToThreeDecimals( double[][] raw ) {
            double[][] out = new double[raw.length][];
            for ( int i = 0; i < raw.length; i++ ) {
                out[i] = new double[raw[i].length];
                for ( int j = 0; j < raw[i].length; j++ ) {
                    double v = raw[i][j];
                    out[i][j] = Double.isFinite( v ) ? Math.round( v * 1000.0 ) / 1000.0 : v;
                }
            }
            return out;
        }
    }

    /**
     * Wire shape for {@link #getDatasetMeanVariance}: parallel mean / variance arrays.
     * Design-element ids / names and the optional limma/edgeR fit curve are placeholders for now:
     * Gemma's {@link MeanVarianceRelation} stores only the numeric arrays.
     * <p>
     * The arrays hold one entry per plotted point, not one per probe — see
     * {@link #MeanVarianceValueObject(MeanVarianceRelation)}.
     */
    @Value
    public static class MeanVarianceValueObject {

        /**
         * Grid the points are thinned onto: one point survives per cell, the first that lands in it.
         * <p>
         * Measured on eid 1, at the size the scatter is actually drawn, 93% of its 22,283 points land on a
         * pixel that is already painted. Same dataset, means and variances end to end: 883.0 KB raw /
         * 382.6 KB gzipped as served, 346.0 KB / 101.0 KB after rounding, 19.8 KB / 7.6 KB after this grid.
         * <p>
         * Fixed, with no query parameter to choose it: the UI card is a few hundred pixels wide and resizes
         * with the browser window, so a wire parameter would be pinned to a CSS box. The consequence is that
         * the plot cannot be zoomed into without re-fetching against a finer grid. There is no zoom today.
         */
        private static final int GRID_COLUMNS = 200;
        private static final int GRID_ROWS = 133;

        /**
         * Reserved — Gemma's {@link MeanVarianceRelation} does not currently carry design-element
         * ids; the UI indexes the parallel arrays positionally.
         */
        @Nullable
        Long[] designElementIds;

        /**
         * Reserved — see {@link #designElementIds}.
         */
        @Nullable
        String[] designElementNames;

        /**
         * Means (typically log-CPM or normalized intensity), one per surviving point.
         */
        double[] means;

        /**
         * Variances (squared SD or robust variance), parallel to {@link #means}: a point is
         * {@code (means[i], variances[i])}.
         */
        double[] variances;

        /**
         * Reserved — Gemma's {@link MeanVarianceRelation} does not currently expose a fit curve.
         */
        @Nullable
        Fit fit;

        /**
         * Reserved — placeholder for the producing method (e.g. {@code "limma_voom"},
         * {@code "edger_glmqlf"}, {@code "naive"}). Currently always {@code null}.
         */
        @Nullable
        String source;

        /**
         * Rounded to {@link RoundingUtils#JSON_SIGNIFICANT_DIGITS} significant digits with no opt-out, as on
         * {@link SimpleSVDValueObject}. This is the heaviest payload on the diagnostics tab — one mean and
         * one variance per probe, at 17 significant digits each. Measured on eid 1 (22,283 probes): 883 KB
         * as served and 346 KB rounded, decompressed; 382.6 KB and 101.0 KB gzipped.
         * <p>
         * Significant digits rather than decimal places matters here specifically: eid 1's variances bottom
         * out at 5.76e-4, one order of magnitude off a 0.001 floor, so a fixed three-decimal rounding would
         * flatten a lower-variance dataset's low end to 0.000 — and the low-variance end is the informative
         * part of the plot.
         * <p>
         * Copies: {@code mvr.getMeans()} is the loaded entity's own array.
         * <p>
         * Rounded first, then thinned onto {@link #GRID_COLUMNS} × {@link #GRID_ROWS}. That order matters:
         * keying the grid off the unrounded value and emitting the rounded one lets the two disagree, so a
         * cell could keep a point whose emitted coordinates belong to a neighbour.
         */
        public MeanVarianceValueObject( MeanVarianceRelation mvr ) {
            this.designElementIds = null;
            this.designElementNames = null;
            double[][] points = decimate(
                    RoundingUtils.roundedCopy( mvr.getMeans() ),
                    RoundingUtils.roundedCopy( mvr.getVariances() ) );
            this.means = points[0];
            this.variances = points[1];
            this.fit = null;
            this.source = null;
        }

        /**
         * Keep the first point in each cell of a {@link #GRID_COLUMNS} × {@link #GRID_ROWS} grid laid over
         * the data's own min/max range, and drop the rest. Returns {@code { means, variances }}.
         * <p>
         * Both arrays are rebuilt in the same pass so they stay index-parallel — dropping an entry from one
         * and not the other would silently re-pair every point after it. After thinning, index i no longer
         * corresponds to probe i; nothing reads it that way, because this value object carries no probe
         * identity to correlate against.
         * <p>
         * Points with a non-finite mean or variance are dropped. They have no position on the scatter this
         * feeds, so sending them draws nothing, and NaN must never reach a grid key.
         */
        private static double[][] decimate( double[] means, double[] variances ) {
            // The two columns are stored as independent arrays on MeanVarianceRelation, so a pair only
            // exists as far as the shorter of them.
            int n = Math.min( means.length, variances.length );
            double minMean = Double.POSITIVE_INFINITY, maxMean = Double.NEGATIVE_INFINITY;
            double minVariance = Double.POSITIVE_INFINITY, maxVariance = Double.NEGATIVE_INFINITY;
            for ( int i = 0; i < n; i++ ) {
                if ( !Double.isFinite( means[i] ) || !Double.isFinite( variances[i] ) ) {
                    continue;
                }
                minMean = Math.min( minMean, means[i] );
                maxMean = Math.max( maxMean, means[i] );
                minVariance = Math.min( minVariance, variances[i] );
                maxVariance = Math.max( maxVariance, variances[i] );
            }
            double meanSpan = maxMean - minMean;
            double varianceSpan = maxVariance - minVariance;
            boolean[] occupied = new boolean[GRID_COLUMNS * GRID_ROWS];
            double[] keptMeans = new double[Math.min( n, occupied.length )];
            double[] keptVariances = new double[keptMeans.length];
            int kept = 0;
            for ( int i = 0; i < n; i++ ) {
                double mean = means[i], variance = variances[i];
                if ( !Double.isFinite( mean ) || !Double.isFinite( variance ) ) {
                    continue;
                }
                // A span of zero means every finite point shares one coordinate; they all collapse onto the
                // first column or row rather than dividing by zero.
                int column = meanSpan > 0 ? ( int ) ( ( mean - minMean ) / meanSpan * ( GRID_COLUMNS - 1 ) ) : 0;
                int row = varianceSpan > 0 ? ( int ) ( ( variance - minVariance ) / varianceSpan * ( GRID_ROWS - 1 ) ) : 0;
                int cell = row * GRID_COLUMNS + column;
                if ( occupied[cell] ) {
                    continue;
                }
                occupied[cell] = true;
                keptMeans[kept] = mean;
                keptVariances[kept] = variance;
                kept++;
            }
            return new double[][] { Arrays.copyOf( keptMeans, kept ), Arrays.copyOf( keptVariances, kept ) };
        }

        @Value
        public static class Fit {
            double[] sortedMeans;
            double[] fittedVariances;
        }
    }

    /**
     * Wire shape for {@link #getDatasetSvdLoadings}: the top-N probe loadings on a principal
     * component plus the bioAssay scores on the same PC.
     */
    @Value
    public static class PcLoadingsValueObject {

        /**
         * 1-indexed principal component number this payload is for.
         */
        int pc;

        /**
         * Top-N probe loadings, sorted by |loading| desc ({@code direction=both}), descending
         * loading ({@code positive}), or ascending loading ({@code negative}).
         */
        List<Row> rows;

        /**
         * Map of bioAssay id to the assay's score on this PC. Pulled from the SVDResult's
         * v-matrix column for the requested PC.
         */
        Map<Long, Double> bioAssayScores;

        public static PcLoadingsValueObject from( int pc, int top, PcLoadingDirection direction,
                Map<ProbeLoading, DoubleVectorValueObject> loaded, SVDResult svd,
                Function<Collection<Long>, Map<Long, Gene>> geneResolver ) {
            // Filter + sort the loadings, then keep the top-N.
            List<ProbeLoading> ranked = loaded.keySet().stream()
                    .filter( pl -> pl.getLoading() != null )
                    .filter( pl -> {
                        double v = pl.getLoading();
                        switch ( direction ) {
                            case positive:
                                return v > 0;
                            case negative:
                                return v < 0;
                            case both:
                            default:
                                return true;
                        }
                    } )
                    .sorted( ( a, b ) -> {
                        double av = a.getLoading();
                        double bv = b.getLoading();
                        switch ( direction ) {
                            case positive:
                                return Double.compare( bv, av );
                            case negative:
                                return Double.compare( av, bv );
                            case both:
                            default:
                                return Double.compare( Math.abs( bv ), Math.abs( av ) );
                        }
                    } )
                    .limit( top )
                    .collect( Collectors.toList() );

            // Gene refs. getTopLoadedVectors already fetched a vector per returned probe, and
            // those vectors carry their probe's gene IDs (populated from GENE2CS on the way out of
            // the processed-vector cache) — so the probe -> gene mapping is already paid for and
            // only the id -> entity leg is left. Resolve it in one batch across all rows, the way
            // HeatmapDataService#buildRowMetas does.
            Set<Long> geneIds = new HashSet<>();
            for ( ProbeLoading pl : ranked ) {
                DoubleVectorValueObject v = loaded.get( pl );
                if ( v != null && v.getGenes() != null ) {
                    geneIds.addAll( v.getGenes() );
                }
            }
            Map<Long, Gene> geneById = geneResolver.apply( geneIds );

            List<Row> rows = new ArrayList<>( ranked.size() );
            for ( ProbeLoading pl : ranked ) {
                CompositeSequence probe = pl.getProbe();
                Long deId = probe != null ? probe.getId() : null;
                String deName = probe != null ? probe.getName() : null;
                rows.add( new Row( deId, deName, geneRefsFor( loaded.get( pl ), geneById ), pl.getLoading() ) );
            }

            // bioAssayScores: pull column `pc-1` of the v-matrix (1-indexed PC).
            Map<Long, Double> scores = new LinkedHashMap<>();
            int colIdx = pc - 1;
            DoubleMatrix<BioMaterial, Integer> v = svd.getVMatrix();
            if ( v != null && colIdx >= 0 && colIdx < v.columns() ) {
                List<BioAssay> assays = svd.getBioAssays();
                for ( int i = 0; i < assays.size() && i < v.rows(); i++ ) {
                    BioAssay ba = assays.get( i );
                    if ( ba.getId() != null ) {
                        scores.put( ba.getId(), v.get( i, colIdx ) );
                    }
                }
            }

            return new PcLoadingsValueObject( pc, rows, scores );
        }

        /**
         * Gene references for one row, in the same shape heatmap-data rows use. A probe can map to
         * several genes (a non-specific probe), so this is a list. Null when the probe has no gene
         * mapping; a gene that missed the batch load degrades to an id-only ref rather than
         * dropping out, matching {@link HeatmapDataService}'s row-metadata builder.
         */
        @Nullable
        private static List<HeatmapDataValueObject.GeneRef> geneRefsFor( @Nullable DoubleVectorValueObject vector,
                Map<Long, Gene> geneById ) {
            if ( vector == null || vector.getGenes() == null || vector.getGenes().isEmpty() ) {
                return null;
            }
            List<HeatmapDataValueObject.GeneRef> refs = new ArrayList<>( vector.getGenes().size() );
            for ( Long gid : vector.getGenes() ) {
                Gene g = geneById.get( gid );
                if ( g != null ) {
                    refs.add( new HeatmapDataValueObject.GeneRef( g.getId(), g.getOfficialSymbol(), g.getOfficialName(), g.getNcbiGeneId() ) );
                } else {
                    refs.add( new HeatmapDataValueObject.GeneRef( gid, null, null, null ) );
                }
            }
            return refs;
        }

        @Value
        public static class Row {
            @Nullable Long designElementId;
            @Nullable String designElementName;
            /**
             * Genes the probe maps to, or {@code null} if it maps to none. More than one entry
             * means a non-specific probe.
             */
            @Nullable List<HeatmapDataValueObject.GeneRef> genes;
            double loading;
        }
    }

    private <T> QueriedAndFilteredAndInferredResponseDataObject<T> all( List<T> results, String query, @Nullable Filters filters, String[] groupBy, @Nullable Sort by, Collection<OntologyTerm> inferredTerms ) {
        return new QueriedAndFilteredAndInferredResponseDataObject<>( results, query, filters, groupBy, by, inferredTerms );
    }

    private <T> QueriedAndFilteredAndInferredAndLimitedResponseDataObject<T> top( List<T> payload, @Nullable String query, @Nullable Filters filters, String[] groupBy, @Nullable Sort sort, @Nullable Integer limit, Collection<OntologyTerm> inferredTerms ) {
        return new QueriedAndFilteredAndInferredAndLimitedResponseDataObject<>( payload, query, filters, groupBy, sort, limit, inferredTerms );
    }

    private <T> FilteredAndInferredAndPaginatedResponseDataObject<T> paginate( Slice<T> payload, @Nullable Filters filters, String[] groupBy, Collection<OntologyTerm> inferredTerms ) throws NotFoundException {
        return new FilteredAndInferredAndPaginatedResponseDataObject<>( payload, filters, groupBy, inferredTerms );
    }

    private <T> QueriedAndFilteredAndInferredAndPaginatedResponseDataObject<T> paginate( Slice<T> payload, String query, Filters filters, String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
        return new QueriedAndFilteredAndInferredAndPaginatedResponseDataObject<>( payload, query, filters, groupBy, inferredTerms );
    }

    private <T> FilteredAndInferredAndPaginatedResponseDataObject<T> paginate( Responders.FilterMethod<T> filterMethod, @Nullable Filters filters, String[] groupBy, @Nullable Sort sort, int offset, int limit, Collection<OntologyTerm> inferredTerms ) throws NotFoundException {
        return paginate( filterMethod.load( filters, sort, offset, limit ), filters, groupBy, inferredTerms );
    }

    @Getter
    public static class QueriedAndFilteredAndInferredResponseDataObject<T> extends QueriedAndFilteredResponseDataObject<T> {

        private final List<CharacteristicValueObject> inferredTerms;

        public QueriedAndFilteredAndInferredResponseDataObject( List<T> payload, @Nullable String query, @Nullable Filters filters, String[] groupBy, @Nullable Sort sort, Collection<OntologyTerm> inferredTerms ) {
            super( payload, query, filters, groupBy, sort );
            this.inferredTerms = inferredTerms.stream()
                    .map( t -> new CharacteristicValueObject( t.getLabel(), t.getUri() ) )
                    .collect( Collectors.toList() );
        }
    }

    @Getter
    public static class QueriedAndFilteredAndInferredAndLimitedResponseDataObject<T> extends QueriedAndFilteredAndLimitedResponseDataObject<T> {

        private final List<CharacteristicValueObject> inferredTerms;

        public QueriedAndFilteredAndInferredAndLimitedResponseDataObject( List<T> payload, @Nullable String query, @Nullable Filters filters, String[] groupBy, @Nullable Sort sort, @Nullable Integer limit, Collection<OntologyTerm> inferredTerms ) {
            super( payload, query, filters, groupBy, sort, limit );
            this.inferredTerms = inferredTerms.stream()
                    .map( t -> new CharacteristicValueObject( t.getLabel(), t.getUri() ) )
                    .collect( Collectors.toList() );
        }
    }

    @Getter
    public static class FilteredAndInferredAndPaginatedResponseDataObject<T> extends FilteredAndPaginatedResponseDataObject<T> {

        private final List<CharacteristicValueObject> inferredTerms;

        public FilteredAndInferredAndPaginatedResponseDataObject( Slice<T> payload, @Nullable Filters filters, @Nullable String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, filters, groupBy );
            this.inferredTerms = inferredTerms.stream()
                    .map( t -> new CharacteristicValueObject( t.getLabel(), t.getUri() ) )
                    .collect( Collectors.toList() );
        }
    }

    /**
     * Cursor-mode counterpart to {@link FilteredAndInferredAndPaginatedResponseDataObject}.
     * Drops {@code offset}; adds {@code nextCursor} / {@code prevCursor}; keeps the echoed
     * {@code filter} and {@code inferredTerms} fields. See {@code CURSOR_PAGINATION_STEP1_PLAN.md}
     * step 1t (the EE-targeted twin of step 1h's {@link FilteredAndCursorPaginatedResponseDataObject}
     * shape).
     */
    @Getter
    public static class FilteredAndInferredAndCursorPaginatedResponseDataObject<T> extends FilteredAndCursorPaginatedResponseDataObject<T> {

        private final List<CharacteristicValueObject> inferredTerms;

        public FilteredAndInferredAndCursorPaginatedResponseDataObject( CursorPage<T> payload, @Nullable Filters filters, @Nullable String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, filters, groupBy );
            this.inferredTerms = inferredTerms.stream()
                    .map( t -> new CharacteristicValueObject( t.getLabel(), t.getUri() ) )
                    .collect( Collectors.toList() );
        }
    }

    @Getter
    public static class QueriedAndFilteredAndInferredAndPaginatedResponseDataObject<T> extends QueriedAndFilteredAndPaginatedResponseDataObject<T> {

        private final List<CharacteristicValueObject> inferredTerms;

        public QueriedAndFilteredAndInferredAndPaginatedResponseDataObject( Slice<T> payload, @Nullable String query, @Nullable Filters filters, String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, query, filters, groupBy );
            this.inferredTerms = inferredTerms.stream()
                    .map( t -> new CharacteristicValueObject( t.getLabel(), t.getUri() ) )
                    .collect( Collectors.toList() );
        }
    }

    /**
     * Cursor-mode counterpart to {@link QueriedAndFilteredAndInferredAndPaginatedResponseDataObject}.
     * Drops {@code offset}; adds {@code nextCursor} / {@code prevCursor}; keeps the echoed
     * {@code query}, {@code filter} and {@code inferredTerms} fields. See {@code CURSOR_PAGINATION_STEP1_PLAN.md}
     * step 1v (the /datasets/expressions/genes/{gene} pair). Mirrors the existing
     * {@link FilteredAndInferredAndCursorPaginatedResponseDataObject} pattern from step 1t,
     * adding the {@code query} field on top.
     */
    @Getter
    public static class QueriedAndFilteredAndInferredAndCursorPaginatedResponseDataObject<T> extends QueriedAndFilteredAndCursorPaginatedResponseDataObject<T> {

        private final List<CharacteristicValueObject> inferredTerms;

        public QueriedAndFilteredAndInferredAndCursorPaginatedResponseDataObject( CursorPage<T> payload, @Nullable String query, @Nullable Filters filters, @Nullable String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, query, filters, groupBy );
            this.inferredTerms = inferredTerms.stream()
                    .map( t -> new CharacteristicValueObject( t.getLabel(), t.getUri() ) )
                    .collect( Collectors.toList() );
        }
    }

    /**
     * TODO (Phase 3 cleanup leftover): cannot fold into a method-level
     * {@code @PreAuthorize("hasAuthority('GROUP_ADMIN')")} because the four call-sites
     * ({@link #getDatasetProcessedExpression}, {@link #getDatasetRawExpression},
     * {@link #getDatasetSingleCellExpression}, {@link #getDatasetDesign}) gate this admin
     * requirement on {@code force == true} — the endpoints must remain callable by non-admins
     * when {@code force} is false. Refactoring would require splitting each endpoint into
     * admin-only and public variants, which inflates the public REST surface. Leaving the
     * conditional manual check in place is the least-bad option until the {@code force}
     * parameter is itself reconsidered.
     */
    private void checkIsAdmin() {
        accessDecisionManager.decide( SecurityContextHolder.getContext().getAuthentication(), null, Collections.singletonList( new SecurityConfig( "GROUP_ADMIN" ) ) );
    }

    private List<Long> sliceIds( List<Long> ids, int offset, int limit ) {
        if ( offset < ids.size() ) {
            return ids.subList( offset, Math.min( offset + limit, ids.size() ) );
        } else {
            return Collections.emptyList();
        }
    }

    public static class ResponseDataObjectCellTypeAssignmentValueObject extends ResponseDataObject<CellTypeAssignmentValueObject> {

        public ResponseDataObjectCellTypeAssignmentValueObject( CellTypeAssignmentValueObject payload ) {
            super( payload );
        }
    }

    public static class ResponseDataObjectListCellLevelCharacteristicsValueObject extends ResponseDataObject<List<CellLevelCharacteristicsValueObject>> {

        public ResponseDataObjectListCellLevelCharacteristicsValueObject( List<CellLevelCharacteristicsValueObject> payload ) {
            super( payload );
        }
    }

    public static class ResponseDataObjectSingleCellDimensionValueObject extends ResponseDataObject<SingleCellDimensionValueObject> {

        public ResponseDataObjectSingleCellDimensionValueObject( SingleCellDimensionValueObject payload ) {
            super( payload );
        }
    }

    /**
     * Legacy-mode response shape for {@link #getDatasetSamples}. Exists solely to bind the {@code data}
     * type argument so the OpenAPI generator emits the full {@link BioAssayValueObject} structure; a raw
     * {@code ResponseDataObject.class} reference in the {@code oneOf} erases it to an untyped object.
     */
    public static class ResponseDataObjectListBioAssayValueObject extends ResponseDataObject<List<BioAssayValueObject>> {

        public ResponseDataObjectListBioAssayValueObject( List<BioAssayValueObject> payload ) {
            super( payload );
        }
    }

    /**
     * Cursor-mode response shape for {@link #getDatasetSamples}. Binds the element type so the generated
     * schema documents both the {@link BioAssayValueObject} {@code data} array and the cursor envelope.
     */
    public static class CursorPaginatedResponseDataObjectBioAssayValueObject extends CursorPaginatedResponseDataObject<BioAssayValueObject> {

        public CursorPaginatedResponseDataObjectBioAssayValueObject( CursorPage<BioAssayValueObject> payload, String[] groupBy ) {
            super( payload, groupBy );
        }
    }

    // --- OpenAPI doc-only wrappers: bind the data type argument for the oneOf response schemas of the
    // --- cursor-paginated dataset endpoints. Raw generic references (e.g. ResponseDataObject.class) erase
    // --- the data element type in the generated spec; these concrete subclasses restore it.

    /** Legacy shape for {@link #getDatasetsByIds} / {@link #getBlacklistedDatasets}. */
    public static class FilteredAndInferredAndPaginatedResponseDataObjectExpressionExperimentValueObject extends FilteredAndInferredAndPaginatedResponseDataObject<ExpressionExperimentValueObject> {

        public FilteredAndInferredAndPaginatedResponseDataObjectExpressionExperimentValueObject( Slice<ExpressionExperimentValueObject> payload, @Nullable Filters filters, @Nullable String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, filters, groupBy, inferredTerms );
        }
    }

    /** Cursor shape for {@link #getDatasetsByIds} / {@link #getBlacklistedDatasets}. */
    public static class FilteredAndInferredAndCursorPaginatedResponseDataObjectExpressionExperimentValueObject extends FilteredAndInferredAndCursorPaginatedResponseDataObject<ExpressionExperimentValueObject> {

        public FilteredAndInferredAndCursorPaginatedResponseDataObjectExpressionExperimentValueObject( CursorPage<ExpressionExperimentValueObject> payload, @Nullable Filters filters, @Nullable String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, filters, groupBy, inferredTerms );
        }
    }

    /** Legacy full-fidelity shape for {@link #getDatasetAuditEvents} (compact=false). */
    public static class ResponseDataObjectListAuditEventValueObject extends ResponseDataObject<List<AuditEventValueObject>> {

        public ResponseDataObjectListAuditEventValueObject( List<AuditEventValueObject> payload ) {
            super( payload );
        }
    }

    /** Cursor full-fidelity shape for {@link #getDatasetAuditEvents} (compact=false). */
    public static class CursorPaginatedResponseDataObjectAuditEventValueObject extends CursorPaginatedResponseDataObject<AuditEventValueObject> {

        public CursorPaginatedResponseDataObjectAuditEventValueObject( CursorPage<AuditEventValueObject> payload, String[] groupBy ) {
            super( payload, groupBy );
        }
    }

    /** Legacy collapsed shape for {@link #getDatasetAuditEvents} (compact=true). */
    public static class ResponseDataObjectListCompactAuditEventValueObject extends ResponseDataObject<List<CompactAuditEventValueObject>> {

        public ResponseDataObjectListCompactAuditEventValueObject( List<CompactAuditEventValueObject> payload ) {
            super( payload );
        }
    }

    /** Cursor collapsed shape for {@link #getDatasetAuditEvents} (compact=true). */
    public static class CursorPaginatedResponseDataObjectCompactAuditEventValueObject extends CursorPaginatedResponseDataObject<CompactAuditEventValueObject> {

        public CursorPaginatedResponseDataObjectCompactAuditEventValueObject( CursorPage<CompactAuditEventValueObject> payload, String[] groupBy ) {
            super( payload, groupBy );
        }
    }

    /** Legacy shape for {@link #getDatasetsExpressionLevelsForGene} / {@link #getDatasetsExpressionLevelsForGeneInTaxon}. */
    public static class QueriedAndFilteredAndInferredAndPaginatedResponseDataObjectExperimentExpressionLevelsValueObject extends QueriedAndFilteredAndInferredAndPaginatedResponseDataObject<ExperimentExpressionLevelsValueObject> {

        public QueriedAndFilteredAndInferredAndPaginatedResponseDataObjectExperimentExpressionLevelsValueObject( Slice<ExperimentExpressionLevelsValueObject> payload, @Nullable String query, @Nullable Filters filters, String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, query, filters, groupBy, inferredTerms );
        }
    }

    /** Cursor shape for {@link #getDatasetsExpressionLevelsForGene} / {@link #getDatasetsExpressionLevelsForGeneInTaxon}. */
    public static class QueriedAndFilteredAndInferredAndCursorPaginatedResponseDataObjectExperimentExpressionLevelsValueObject extends QueriedAndFilteredAndInferredAndCursorPaginatedResponseDataObject<ExperimentExpressionLevelsValueObject> {

        public QueriedAndFilteredAndInferredAndCursorPaginatedResponseDataObjectExperimentExpressionLevelsValueObject( CursorPage<ExperimentExpressionLevelsValueObject> payload, @Nullable String query, @Nullable Filters filters, @Nullable String[] groupBy, Collection<OntologyTerm> inferredTerms ) {
            super( payload, query, filters, groupBy, inferredTerms );
        }
    }
}
