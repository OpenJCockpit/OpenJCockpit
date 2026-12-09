package nl.metafactory.aicontrol.controltower.web;

import com.jayway.jsonpath.JsonPath;
import nl.metafactory.aicontrol.client.EmbabelAgentClient;
import nl.metafactory.aicontrol.model.Project;
import nl.metafactory.aicontrol.model.SpecQueueEnqueueRequest;
import nl.metafactory.aicontrol.model.SpecQueueItemDto;
import nl.metafactory.aicontrol.model.SpecQueueItemStatus;
import nl.metafactory.aicontrol.projectaccess.domain.ProjectAccountLink;
import nl.metafactory.aicontrol.projectaccess.persistence.ProjectAccountLinkRepository;
import nl.metafactory.aicontrol.repository.ProjectRepository;
import nl.metafactory.aicontrol.service.GitWorkspaceException;
import nl.metafactory.aicontrol.service.ProjectSpecService;
import nl.metafactory.aicontrol.specqueue.app.SpecQueueException;
import nl.metafactory.aicontrol.specqueue.app.SpecQueueService;
import nl.metafactory.aicontrol.specqueue.domain.SpecQueueItem;
import nl.metafactory.aicontrol.specqueue.persistence.SpecQueueItemRepository;
import nl.metafactory.common.policy.DiscoveryDecisionRequest;
import nl.metafactory.common.policy.DiscoveryDecisionResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ControlTower end to end through the real security chain, JPA and Flyway schema, with the deterministic demo
 * assistant. Git publication, the spec queue and the policy decision point are the mocked boundaries.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ControlTowerEndpointsTest {

    private static final String LONG = "A sufficiently detailed answer with measurable outcomes.";

    @Autowired MockMvc mvc;
    @Autowired ProjectRepository projects;
    @Autowired ProjectAccountLinkRepository accountLinks;
    @Autowired SpecQueueItemRepository queueItems;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean EmbabelAgentClient embabel;
    @MockitoBean ProjectSpecService projectSpecs;
    @MockitoBean SpecQueueService specQueue;

    UUID projectId;
    final AtomicInteger published = new AtomicInteger();

    /** The H2 database is shared by every test context: leave no rows that reference other tests' projects. */
    @AfterEach
    void removeDiscoveryRows() {
        for (String sql : List.of("delete from discovery_specs", "delete from discovery_interviews", "delete from spec_queue_events", "delete from spec_queue_item_pull_requests", "delete from spec_queue_items", "delete from spec_queues", "delete from project_account_links", 
                "delete from discovery_interview_templates where built_in = false",
                "delete from discovery_spec_templates where built_in = false")) {
            jdbc.update(sql);
        }
    }

    @BeforeEach
    void setUp() {
        for (String sql : List.of("delete from discovery_specs", "delete from discovery_interviews",
                "delete from discovery_interview_templates where built_in = false",
                "delete from discovery_spec_templates where built_in = false", "delete from spec_queue_events",
                "delete from spec_queue_item_pull_requests", "delete from spec_queue_items",
                "delete from spec_queues", "delete from project_account_links")) {
            jdbc.update(sql);
        }
        Project project = new Project();
        project.setName("ct-" + UUID.randomUUID());
        projectId = projects.save(project).getId();
        accountLinks.save(ProjectAccountLink.assign(projectId, "user-1", "alice", "admin", Instant.now()));
        when(embabel.decideDiscoveryPolicy(any())).thenReturn(new DiscoveryDecisionResult(true, "ok", false));
        when(projectSpecs.publishNewSpecFolder(eq(projectId), any(), anyCollection(), eq("alice")))
                .thenAnswer(invocation -> {
                    ProjectSpecService.NewSpecFolder folder = invocation.getArgument(1);
                    String name = String.format("%03d-%s", published.incrementAndGet(), folder.slug());
                    return new ProjectSpecService.PublishedSpecFolder(name + "/spec.md", "spec/" + name, "main",
                            "c" + published.get(), "https://pr/" + name);
                });
        when(specQueue.enqueue(eq(projectId), any(), any())).thenAnswer(invocation -> {
            SpecQueueEnqueueRequest request = invocation.getArgument(1);
            SpecQueueItem item = queueItems.save(new SpecQueueItem(projectId, request.specFile(),
                    request.workflowId(), null, false, published.get(), "user-1", "alice", Instant.now()));
            return itemDto(item.getId(), request.specFile());
        });
    }

    private static SpecQueueItemDto itemDto(UUID id, String specFile) {
        return new SpecQueueItemDto(id, null, specFile, "wf-impl", null, false, 1, SpecQueueItemStatus.QUEUED, null,
                null, null, null, List.of(), "alice", Instant.now(), null, null);
    }

    private static RequestPostProcessor operator() {
        return jwt().jwt(j -> j.subject("user-1").claim("preferred_username", "alice"))
                .authorities(new SimpleGrantedAuthority("ROLE_openjcockpit-operator"));
    }

    private static RequestPostProcessor viewer() {
        return jwt().jwt(j -> j.subject("user-1").claim("preferred_username", "alice"))
                .authorities(new SimpleGrantedAuthority("ROLE_openjcockpit-viewer"));
    }

    private ResultActions call(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mvc.perform(request.with(operator()).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(operator()));
    }

    private String base() {
        return "/api/projects/" + projectId + "/discovery";
    }

    private String builtInTemplate(String kind) throws Exception {
        String json = call(get("/api/discovery-templates")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> ids = JsonPath.read(json, "$[?(@.kind == '" + kind + "' && @.builtIn == true)].id");
        return ids.getFirst();
    }

    private String completedProjectInterview() throws Exception {
        String json = call(post(base() + "/interviews"), "{\"templateId\":\"" + builtInTemplate("PROJECT") + "\"}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(json, "$.id");
        for (int i = 0; i < 4; i++) {
            call(post(base() + "/interviews/" + id + "/answers"), "{\"answer\":\"" + LONG + "\"}")
                    .andExpect(status().isOk());
        }
        return id;
    }

    private List<String> generatedSpecIds(String interviewId) throws Exception {
        call(post(base() + "/interviews/" + interviewId + "/generate"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("GENERATED"));
        String json = call(get(base() + "/specs")).andReturn().getResponse().getContentAsString();
        return JsonPath.read(json, "$[*].id");
    }

    // ── templates ──────────────────────────────────────────────────────────────

    @Test
    void builtInTemplatesAreSeededAndReadOnly() throws Exception {
        mvc.perform(get("/api/discovery-templates").with(viewer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("Feature discovery"))
                .andExpect(jsonPath("$[0].questions.length()").value(4));
        mvc.perform(get("/api/discovery-spec-templates").with(viewer())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].defaultTemplate").value(true))
                .andExpect(jsonPath("$[0].builtIn").value(true));

        String builtIn = builtInTemplate("PROJECT");
        String request = "{\"name\":\"x\",\"kind\":\"PROJECT\",\"questions\":[{\"id\":\"q\",\"text\":\"Q?\","
                + "\"required\":true,\"maxFollowUps\":1}]}";
        call(put("/api/discovery-templates/" + builtIn), request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TEMPLATE_BUILT_IN"));
        call(delete("/api/discovery-templates/" + builtIn)).andExpect(status().isConflict());
        call(delete("/api/discovery-templates/" + UUID.randomUUID())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("TEMPLATE_NOT_FOUND"));
    }

    @Test
    void customTemplatesCanBeCreatedChangedAndDeletedUntilInterviewsUseThem() throws Exception {
        String request = "{\"name\":\" Mine \",\"kind\":\"PROJECT\",\"questions\":[{\"id\":\" q1 \",\"text\":\" Why? \","
                + "\"required\":true,\"maxFollowUps\":0,\"completionCriteria\":\" a reason \"}]}";
        String json = call(post("/api/discovery-templates"), request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Mine"))
                .andExpect(jsonPath("$.questions[0].id").value("q1"))
                .andExpect(jsonPath("$.questions[0].completionCriteria").value("a reason"))
                .andExpect(jsonPath("$.builtIn").value(false))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(json, "$.id");

        call(put("/api/discovery-templates/" + id), request.replace("Mine", "Renamed")
                .replace(",\"completionCriteria\":\" a reason \"", "")).andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed"));

        String interview = JsonPath.read(call(post(base() + "/interviews"), "{\"templateId\":\"" + id + "\"}")
                .andReturn().getResponse().getContentAsString(), "$.id");
        call(put("/api/discovery-templates/" + id), request).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TEMPLATE_IN_USE"));
        call(post(base() + "/interviews/" + interview + "/answers"), "{\"answer\":\"" + LONG + "\"}")
                .andExpect(jsonPath("$.status").value("COMPLETE"));
        call(put("/api/discovery-templates/" + id), request).andExpect(status().isOk());
        call(delete("/api/discovery-templates/" + id)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TEMPLATE_IN_USE"));

        String unused = JsonPath.read(call(post("/api/discovery-templates"), request).andReturn().getResponse()
                .getContentAsString(), "$.id");
        call(delete("/api/discovery-templates/" + unused)).andExpect(status().isNoContent());
    }

    @Test
    void invalidTemplatesAreRefused() throws Exception {
        call(post("/api/discovery-templates"), "{\"name\":\"x\",\"kind\":\"PROJECT\",\"questions\":[]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("Request validation failed")));
        call(post("/api/discovery-templates"), "{\"name\":\"x\",\"kind\":\"PROJECT\",\"questions\":[{\"id\":\"q\","
                + "\"text\":\"Q\",\"required\":true,\"maxFollowUps\":0},{\"id\":\"q\",\"text\":\"Q2\",\"required\":true,"
                + "\"maxFollowUps\":0}]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(
                        "Question ids must be unique: q"));
        call(post("/api/discovery-templates"), "{\"name\":\"x\",\"kind\":\"OTHER\",\"questions\":[]}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message")
                        .value("Request body is missing or malformed"));
        call(put("/api/discovery-templates/not-a-uuid"), "{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Path parameter templateId has an invalid format"));
        String longName = "n".repeat(600);
        call(post("/api/discovery-templates"), "{\"name\":\"" + longName + "\",\"kind\":null,\"questions\":null}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.hasLength(
                        org.hamcrest.Matchers.lessThanOrEqualTo(500))));
    }

    @Test
    void specTemplatesNeedTheirPlaceholders() throws Exception {
        call(post("/api/discovery-spec-templates"), "{\"name\":\"x\",\"content\":\"{{SPEC_ID}} only\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        String json = call(post("/api/discovery-spec-templates"),
                "{\"name\":\" Short \",\"content\":\"# {{TITLE}} {{SPEC_ID}}\\n{{ACCEPTANCE_CRITERIA}}\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("Short"))
                .andExpect(jsonPath("$.defaultTemplate").value(false))
                .andReturn().getResponse().getContentAsString();
        String templateId = JsonPath.read(json, "$.id");

        String interview = completedProjectInterview();
        call(post(base() + "/interviews/" + interview + "/generate"),
                "{\"specTemplateId\":\"" + templateId + "\",\"workflowId\":\" wf-custom \"}")
                .andExpect(jsonPath("$.status").value("GENERATED"));
        call(get(base() + "/specs")).andExpect(jsonPath("$[0].body").value(
                org.hamcrest.Matchers.startsWith("# Define acceptance contract")));
        call(post(base() + "/interviews/" + completedProjectInterview() + "/generate"),
                "{\"specTemplateId\":\"" + UUID.randomUUID() + "\"}")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("SPEC_TEMPLATE_NOT_FOUND"));
    }

    // ── interviews ─────────────────────────────────────────────────────────────

    @Test
    void interviewAsksFollowUpsAndCompletes() throws Exception {
        String json = call(post(base() + "/interviews"), "{\"templateId\":\"" + builtInTemplate("PROJECT") + "\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.title").value("Project discovery"))
                .andExpect(jsonPath("$.createdBy").value("alice"))
                .andExpect(jsonPath("$.currentQuestion")
                        .value("What is the measurable project outcome and who benefits?"))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(json, "$.id");
        String answers = base() + "/interviews/" + id + "/answers";

        call(post(answers), "{\"answer\":\"too short\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.followUps").value(1))
                .andExpect(jsonPath("$.questionIndex").value(0))
                .andExpect(jsonPath("$.currentQuestion").value(org.hamcrest.Matchers.startsWith("Can you make")));
        for (int i = 0; i < 4; i++) {
            call(post(answers), "{\"answer\":\"" + LONG + "\"}").andExpect(status().isOk());
        }
        call(get(base() + "/interviews/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETE"))
                .andExpect(jsonPath("$.answers.length()").value(5))
                .andExpect(jsonPath("$.currentQuestion").value(""));
        call(post(answers), "{\"answer\":\"" + LONG + "\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INTERVIEW_NOT_ACTIVE"));
        call(post(answers), "{\"answer\":\" \"}").andExpect(status().isBadRequest());
        mvc.perform(get(base() + "/interviews").with(viewer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
    }

    @Test
    void featureInterviewNeedsAFinishedProjectInterviewAndAFeatureTemplate() throws Exception {
        String feature = builtInTemplate("FEATURE");
        String request = "{\"templateId\":\"" + feature + "\",\"featureRequest\":\"Export as CSV\"}";
        call(post(base() + "/interviews"), request).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PROJECT_INTERVIEW_REQUIRED"));
        completedProjectInterview();
        call(post(base() + "/interviews"), "{\"templateId\":\"" + builtInTemplate("PROJECT")
                + "\",\"featureRequest\":\"Export\"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("TEMPLATE_KIND_MISMATCH"));
        call(post(base() + "/interviews"), "{\"templateId\":\"" + feature + "\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TEMPLATE_KIND_MISMATCH"));
        call(post(base() + "/interviews"), request).andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("FEATURE"))
                .andExpect(jsonPath("$.title").value("Export as CSV"))
                .andExpect(jsonPath("$.answers[0].questionId").value("feature-request"));
    }

    @Test
    void unknownOrInactiveResourcesAreReported() throws Exception {
        call(get("/api/projects/" + UUID.randomUUID() + "/discovery/interviews"))
                .andExpect(status().isForbidden());
        call(get(base() + "/interviews/" + UUID.randomUUID())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INTERVIEW_NOT_FOUND"));
        call(post(base() + "/interviews"), "{\"templateId\":\"" + UUID.randomUUID() + "\"}")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("TEMPLATE_NOT_FOUND"));
        call(post(base() + "/specs/" + UUID.randomUUID() + "/approve")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("SPEC_NOT_FOUND"));

        Project project = projects.findById(projectId).orElseThrow();
        project.setActive((short) 0);
        projects.save(project);
        call(post(base() + "/interviews"), "{\"templateId\":\"" + UUID.randomUUID() + "\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROJECT_INACTIVE"));
    }

    // ── specs, approval and dispatch ────────────────────────────────────────────

    @Test
    void generatedSpecsAreApprovedOneByOneAndDispatchedInDependencyOrder() throws Exception {
        String interview = completedProjectInterview();
        List<String> specs = generatedSpecIds(interview);
        assertThat(specs).hasSize(3);
        call(post(base() + "/interviews/" + interview + "/generate")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INTERVIEW_NOT_COMPLETE"));

        mvc.perform(get(base() + "/graph").with(viewer())).andExpect(status().isOk())
                .andExpect(jsonPath("$.topologicalOrder[0]").value(specs.get(0)))
                .andExpect(jsonPath("$.nodes[1].dependsOn[0]").value(specs.get(0)))
                .andExpect(jsonPath("$.nodes[0].ready").value(false));
        call(get(base() + "/specs")).andExpect(jsonPath("$[0].status").value("DRAFT"))
                .andExpect(jsonPath("$[0].ordinal").value(1)).andExpect(jsonPath("$[2].ordinal").value(3))
                .andExpect(jsonPath("$[0].createdBy").value("alice"))
                .andExpect(jsonPath("$[0].body").value(org.hamcrest.Matchers.containsString("workflow_id: wf-spec-implement")));

        call(post(base() + "/specs/" + specs.get(0) + "/approve")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.specFile").value("001-define-acceptance-contract-for-a-sufficiently-detailed-answer-wit/spec.md"))
                .andExpect(jsonPath("$.branch").value(org.hamcrest.Matchers.startsWith("spec/001-")))
                .andExpect(jsonPath("$.approvedBy").value("alice"));
        call(post(base() + "/specs/" + specs.get(0) + "/approve")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SPEC_NOT_DRAFT"));
        ArgumentCaptor<DiscoveryDecisionRequest> decision = ArgumentCaptor.forClass(DiscoveryDecisionRequest.class);
        verify(embabel).decideDiscoveryPolicy(decision.capture());
        assertThat(decision.getValue().action()).isEqualTo("discovery.spec.approve");
        assertThat(decision.getValue().attributes()).containsEntry("acceptanceCriteriaCount", 2)
                .containsEntry("containsSecret", false).containsEntry("createdBy", "alice");

        call(post(base() + "/specs/" + specs.get(1) + "/approve")).andExpect(status().isOk());
        verify(projectSpecs).publishNewSpecFolder(eq(projectId), any(),
                eq(List.of("001-define-acceptance-contract-for-a-sufficiently-detailed-answer-wit/spec.md")),
                eq("alice"));

        call(get(base() + "/dispatch-proposal")).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].specId").value(specs.get(0)))
                .andExpect(jsonPath("$[0].priority").value(50))
                .andExpect(jsonPath("$[0].reason").value("Deterministic default"));
        call(post(base() + "/dispatch"), "{\"workflowId\":\" wf-impl \"}").andExpect(status().isOk())
                .andExpect(jsonPath("$[0].result").value("QUEUED"))
                .andExpect(jsonPath("$[0].queueItemId").isNotEmpty());
        call(get(base() + "/specs")).andExpect(jsonPath("$[0].status").value("DISPATCHED"))
                .andExpect(jsonPath("$[0].dispatchedBy").value("alice"));
        call(get(base() + "/dispatch-proposal")).andExpect(jsonPath("$.length()").value(0));

        // The queue item merged: the first spec is DONE and the second becomes ready.
        SpecQueueItem item = queueItems.findByProjectIdOrderByPositionAsc(projectId).getFirst();
        item.transitionTo(SpecQueueItemStatus.MERGED, Instant.now());
        queueItems.save(item);
        call(get(base() + "/dispatch-proposal")).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].specId").value(specs.get(1)));
        call(get(base() + "/specs")).andExpect(jsonPath("$[0].status").value("DONE"));
    }

    @Test
    void skippedQueueItemsReturnTheSpecForAnotherDispatch() throws Exception {
        List<String> specs = generatedSpecIds(completedProjectInterview());
        call(post(base() + "/specs/" + specs.get(0) + "/approve")).andExpect(status().isOk());
        call(post(base() + "/dispatch"), "{\"workflowId\":\"wf-impl\"}").andExpect(status().isOk());

        SpecQueueItem item = queueItems.findByProjectIdOrderByPositionAsc(projectId).getFirst();
        item.transitionTo(SpecQueueItemStatus.FAILED, Instant.now());
        queueItems.save(item);
        call(get(base() + "/graph")).andExpect(jsonPath("$.nodes[0].status").value("DISPATCHED"));

        item = queueItems.findById(item.getId()).orElseThrow();
        item.transitionTo(SpecQueueItemStatus.SKIPPED, Instant.now());
        queueItems.save(item);
        call(get(base() + "/specs")).andExpect(jsonPath("$[0].status").value("APPROVED"))
                .andExpect(jsonPath("$[0].queueItemId").doesNotExist());
    }

    @Test
    void dispatchStopsAtASpecThatIsNotOnTheBaseBranchOrIsRejected() throws Exception {
        List<String> specs = generatedSpecIds(completedProjectInterview());
        call(post(base() + "/specs/" + specs.get(0) + "/approve")).andExpect(status().isOk());

        when(specQueue.enqueue(eq(projectId), any(), any())).thenThrow(new SpecQueueException(
                SpecQueueException.Code.SPEC_FILE_NOT_FOUND, "Spec file not found"));
        call(post(base() + "/dispatch"), "{\"workflowId\":\"wf-impl\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$[0].result").value("NOT_ON_BASE_BRANCH"))
                .andExpect(jsonPath("$[0].message").value(org.hamcrest.Matchers.containsString("merge branch spec/001-")));

        when(specQueue.enqueue(eq(projectId), any(), any())).thenThrow(new SpecQueueException(
                SpecQueueException.Code.WORKFLOW_NOT_FOUND, "Workflow not found"));
        call(post(base() + "/dispatch"), "{\"workflowId\":\"wf-x\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$[0].result").value("REJECTED"))
                .andExpect(jsonPath("$[0].message").value("WORKFLOW_NOT_FOUND: Workflow not found"));
        call(get(base() + "/specs")).andExpect(jsonPath("$[0].status").value("APPROVED"));
        call(post(base() + "/dispatch"), "{\"workflowId\":\"\"}").andExpect(status().isBadRequest());
    }

    @Test
    void policyDenialAndUnavailablePolicyBlockApprovalAndDispatch() throws Exception {
        List<String> specs = generatedSpecIds(completedProjectInterview());
        when(embabel.decideDiscoveryPolicy(any())).thenReturn(
                new DiscoveryDecisionResult(false, "too few criteria", false));
        call(post(base() + "/specs/" + specs.get(0) + "/approve")).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("POLICY_DENIED"))
                .andExpect(jsonPath("$.message").value("Denied by policy: too few criteria"));
        when(embabel.decideDiscoveryPolicy(any())).thenReturn(new DiscoveryDecisionResult(false, " ", false));
        call(post(base() + "/dispatch"), "{\"workflowId\":\"wf\"}").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Denied by policy: Denied by policy"));
        when(embabel.decideDiscoveryPolicy(any())).thenReturn(null);
        call(post(base() + "/dispatch"), "{\"workflowId\":\"wf\"}").andExpect(status().isForbidden());
        when(embabel.decideDiscoveryPolicy(any())).thenThrow(new IllegalStateException("down"));
        call(post(base() + "/specs/" + specs.get(0) + "/approve")).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("EMBABEL_UNAVAILABLE"));
        verify(projectSpecs, never()).publishNewSpecFolder(any(), any(), anyCollection(), anyString());
        verify(specQueue, never()).enqueue(any(), any(), any());
    }

    @Test
    void gitFailuresOnApprovalAreMappedToConflictsAndGatewayErrors() throws Exception {
        List<String> specs = generatedSpecIds(completedProjectInterview());
        String approve = base() + "/specs/" + specs.get(0) + "/approve";
        record Case(nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode error, int status, String code) { }
        for (Case c : List.of(
                new Case(nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode.PROJECT_NOT_FOUND, 404, "PROJECT_NOT_FOUND"),
                new Case(nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode.NO_SELECTED_PROJECT, 404, "PROJECT_NOT_FOUND"),
                new Case(nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode.PROJECT_INACTIVE, 409, "PROJECT_INACTIVE"),
                new Case(nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode.GIT_URL_MISSING, 409, "GIT_URL_MISSING"),
                new Case(nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode.GIT_AUTH_FAILED, 409, "GIT_AUTH_FAILED"),
                new Case(nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode.BRANCH_CREATE_FAILED, 409, "BRANCH_EXISTS"),
                new Case(nl.metafactory.aicontrol.model.GitWorkspaceJobErrorCode.PUSH_FAILED, 502, "GIT_PUBLICATION_FAILED"))) {
            when(projectSpecs.publishNewSpecFolder(eq(projectId), any(), anyCollection(), eq("alice")))
                    .thenThrow(new GitWorkspaceException(c.error(), "details"));
            call(post(approve)).andExpect(status().is(c.status())).andExpect(jsonPath("$.code").value(c.code()));
        }
        call(get(base() + "/specs")).andExpect(jsonPath("$[0].status").value("DRAFT"))
                .andExpect(jsonPath("$[0].ordinal").value(1)).andExpect(jsonPath("$[2].ordinal").value(3));
    }
}
