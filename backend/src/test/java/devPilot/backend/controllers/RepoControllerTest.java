package devPilot.backend.controllers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import devPilot.backend.dto.RetrievalEvalResponse;
import devPilot.backend.entity.IndexStatus;
import devPilot.backend.entity.Repository;
import devPilot.backend.exceptions.GlobalExceptionHandler;
import devPilot.backend.exceptions.NotFoundException;
import devPilot.backend.exceptions.UnauthorizedException;
import devPilot.backend.security.AppUserPrincipal;
import devPilot.backend.security.CurrentUser;
import devPilot.backend.services.RepoService;
import devPilot.backend.services.eval.RetrievalEvaluator;
import devPilot.backend.services.indexing.IndexingService;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RepoControllerTest {

    @Mock CurrentUser currentUser;
    @Mock RepoService repoService;
    @Mock IndexingService indexingService;
    @Mock RetrievalEvaluator retrievalEvaluator;

    private MockMvc mvc;
    private final UUID userId = UUID.randomUUID();
    private final UUID repoId = UUID.randomUUID();

    private static final String EVAL_BODY = """
            {"k": 5, "questions": [{"question": "Where is OAuth configured?", "expectedFiles": ["SecurityConfig.java"]}]}
            """;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders
                .standaloneSetup(new RepoController(currentUser, repoService, indexingService, retrievalEvaluator))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        AppUserPrincipal principal = mock(AppUserPrincipal.class);
        when(principal.getId()).thenReturn(userId);
        when(currentUser.require()).thenReturn(principal);
    }

    private Repository repoWithStatus(IndexStatus status) {
        Repository repo = new Repository();
        repo.setId(repoId);
        repo.setIndexStatus(status);
        return repo;
    }

    @Test
    void indexStartsIncrementalIndexingByDefault() throws Exception {
        when(indexingService.startIndexing(repoId, userId)).thenReturn(repoWithStatus(IndexStatus.INDEXING));

        mvc.perform(post("/api/repos/{id}/index", repoId)).andExpect(status().isAccepted());

        verify(indexingService).indexAsync(repoId, userId, false);
    }

    @Test
    void fullParameterForcesFullReindex() throws Exception {
        when(indexingService.startIndexing(repoId, userId)).thenReturn(repoWithStatus(IndexStatus.INDEXING));

        mvc.perform(post("/api/repos/{id}/index?full=true", repoId)).andExpect(status().isAccepted());

        verify(indexingService).indexAsync(repoId, userId, true);
    }

    @Test
    void unknownRepositoryReturns404() throws Exception {
        when(repoService.status(repoId, userId)).thenThrow(new NotFoundException("Repository not found"));

        mvc.perform(get("/api/repos/{id}/status", repoId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Repository not found"));
    }

    @Test
    void malformedIdReturns400() throws Exception {
        mvc.perform(get("/api/repos/not-a-uuid/status")).andExpect(status().isBadRequest());
    }

    @Test
    void unauthenticatedRequestReturns401() throws Exception {
        when(currentUser.require()).thenThrow(new UnauthorizedException("Not authenticated"));

        mvc.perform(post("/api/repos/{id}/index", repoId)).andExpect(status().isUnauthorized());
        verify(indexingService, never()).indexAsync(any(), any(), eq(false));
    }

    @Test
    void retrievalEvalReturnsMetricsForIndexedRepo() throws Exception {
        when(repoService.requireOwned(repoId, userId)).thenReturn(repoWithStatus(IndexStatus.READY));
        when(retrievalEvaluator.evaluate(eq(repoId), any())).thenReturn(new RetrievalEvalResponse(1, 5, List.of(
                new RetrievalEvalResponse.ModeResult("HYBRID", 1.0, 1.0, 1.0, 12, List.of()))));

        mvc.perform(post("/api/repos/{id}/retrieval-eval", repoId)
                        .contentType(MediaType.APPLICATION_JSON).content(EVAL_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.k").value(5))
                .andExpect(jsonPath("$.results[0].mode").value("HYBRID"));
    }

    @Test
    void retrievalEvalRejectsUnindexedRepo() throws Exception {
        when(repoService.requireOwned(repoId, userId)).thenReturn(repoWithStatus(IndexStatus.PENDING));

        mvc.perform(post("/api/repos/{id}/retrieval-eval", repoId)
                        .contentType(MediaType.APPLICATION_JSON).content(EVAL_BODY))
                .andExpect(status().isBadRequest());
        verify(retrievalEvaluator, never()).evaluate(any(), any());
    }

    @Test
    void retrievalEvalValidatesTheRequestBody() throws Exception {
        mvc.perform(post("/api/repos/{id}/retrieval-eval", repoId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"questions\": []}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/repos/{id}/retrieval-eval", repoId)
                        .contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest());
    }
}
