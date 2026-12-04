package devPilot.backend.services.indexing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.ai.vectorstore.VectorStore;

import devPilot.backend.entity.IndexStatus;
import devPilot.backend.entity.Repository;
import devPilot.backend.entity.User;
import devPilot.backend.exceptions.BadRequestException;
import devPilot.backend.repository.RepositoryRepository;
import devPilot.backend.services.UserService;
import devPilot.backend.services.github.GitHubRateLimiter;
import devPilot.backend.services.github.GithubApiClient;
import devPilot.backend.services.indexing.IndexingService.IndexRunResult;
import devPilot.backend.services.indexing.IndexingService.Mode;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class IndexingServiceTest {

    @Mock RepositoryRepository repositoryRepository;
    @Mock UserService userService;
    @Mock GithubApiClient github;
    @Mock GitHubRateLimiter rateLimiter;
    @Mock VectorStore vectorStore;
    @Mock IndexedFileStore fileStore;

    private IndexingService service;
    private Repository repo;
    private final UUID repoId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        CodeFileFilter filter = new CodeFileFilter();
        service = new IndexingService(repositoryRepository, userService, github, filter,
                new CodeChunker(60, 10, 4000, filter), rateLimiter, vectorStore, fileStore);

        repo = Repository.builder().id(repoId).userId(userId).owner("octo").name("app").fullName("octo/app")
                .defaultBranch("main").githubRepoId(1L).build();
        when(repositoryRepository.findById(repoId)).thenReturn(Optional.of(repo));
        when(repositoryRepository.findByIdAndUserId(repoId, userId)).thenReturn(Optional.of(repo));
        when(repositoryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        User user = mock(User.class);
        when(userService.requiredById(userId)).thenReturn(user);
        when(userService.decryptAccessToken(user)).thenReturn("token");
        when(github.getFileContent(eq("token"), eq("octo"), eq("app"), anyString())).thenReturn("class X {}");
        when(fileStore.countChunks(repoId.toString())).thenReturn(7);
    }

    private static Map<String, Object> blob(String path, String sha) {
        Map<String, Object> m = new HashMap<>();
        m.put("type", "blob");
        m.put("path", path);
        m.put("sha", sha);
        m.put("size", 100);
        return m;
    }

    private void treeOf(List<Map<String, Object>> entries) {
        when(github.getRepoTree("token", "octo", "app", "main")).thenReturn(Map.of("tree", entries));
    }

    @Test
    void firstRunIsAFullIndexOfEligibleFiles() {
        treeOf(List.of(blob("src/A.java", "a1"), blob("src/B.java", "b1"), blob("logo.png", "p1"),
                Map.of("type", "tree", "path", "src")));
        when(fileStore.indexedFileShas(repoId.toString())).thenReturn(Map.of());

        IndexRunResult r = service.runIndex(repoId, userId, false);

        assertThat(r.mode()).isEqualTo(Mode.FULL);
        assertThat(r.filesTotal()).isEqualTo(2);
        assertThat(r.filesIndexed()).isEqualTo(2);
        assertThat(r.filesUnchanged()).isZero();
        assertThat(r.chunkCount()).isEqualTo(7);
        verify(fileStore).deleteRepository(repoId.toString());
        verify(github, never()).getFileContent(any(), any(), any(), eq("logo.png"));
        verify(vectorStore).add(anyList());
        assertThat(repo.getIndexStatus()).isEqualTo(IndexStatus.READY);
        assertThat(repo.getLastIndexMode()).isEqualTo("FULL");
        assertThat(repo.getChunkCount()).isEqualTo(7);
    }

    @Test
    void reindexOnlyProcessesChangedFilesAndRemovesDeletedOnes() {
        treeOf(List.of(blob("src/A.java", "a1"), blob("src/B.java", "b2"), blob("src/New.java", "n1")));
        when(fileStore.indexedFileShas(repoId.toString())).thenReturn(Map.of(
                "src/A.java", "a1",      // unchanged
                "src/B.java", "b1",      // changed
                "src/Gone.java", "g1")); // deleted from the repo

        IndexRunResult r = service.runIndex(repoId, userId, false);

        assertThat(r.mode()).isEqualTo(Mode.INCREMENTAL);
        assertThat(r.filesUnchanged()).isEqualTo(1);
        assertThat(r.filesIndexed()).isEqualTo(2);
        assertThat(r.filesRemoved()).isEqualTo(1);
        verify(github, never()).getFileContent(any(), any(), any(), eq("src/A.java"));
        verify(github).getFileContent("token", "octo", "app", "src/B.java");
        verify(github).getFileContent("token", "octo", "app", "src/New.java");
        verify(fileStore).deleteFile(repoId.toString(), "src/B.java");     // old version replaced
        verify(fileStore).deleteFile(repoId.toString(), "src/Gone.java");  // removed file cleaned up
        verify(fileStore, never()).deleteFile(repoId.toString(), "src/A.java");
        verify(fileStore, never()).deleteRepository(any());
        assertThat(repo.getFilesUnchanged()).isEqualTo(1);
        assertThat(repo.getLastIndexMode()).isEqualTo("INCREMENTAL");
    }

    @Test
    void unchangedRepositoryNeedsNoFetchesOrEmbeddings() {
        treeOf(List.of(blob("src/A.java", "a1"), blob("src/B.java", "b1")));
        when(fileStore.indexedFileShas(repoId.toString())).thenReturn(Map.of("src/A.java", "a1", "src/B.java", "b1"));

        IndexRunResult r = service.runIndex(repoId, userId, false);

        assertThat(r.filesUnchanged()).isEqualTo(2);
        assertThat(r.filesIndexed()).isZero();
        verify(github, never()).getFileContent(any(), any(), any(), any());
        verify(vectorStore, never()).add(anyList());
    }

    @Test
    void fullFlagIgnoresExistingIndex() {
        treeOf(List.of(blob("src/A.java", "a1")));

        IndexRunResult r = service.runIndex(repoId, userId, true);

        assertThat(r.mode()).isEqualTo(Mode.FULL);
        verify(fileStore, never()).indexedFileShas(any());
        verify(fileStore).deleteRepository(repoId.toString());
        verify(github).getFileContent("token", "octo", "app", "src/A.java");
    }

    @Test
    void embeddingFailureMarksTheIndexFailedInsteadOfReady() {
        treeOf(List.of(blob("src/A.java", "a1")));
        when(fileStore.indexedFileShas(any())).thenReturn(Map.of());
        doThrow(new RuntimeException("429 quota exceeded")).when(vectorStore).add(anyList());

        assertThatThrownBy(() -> service.runIndex(repoId, userId, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Failed to store embeddings");

        service.indexAsync(repoId, userId, false); // the async entry point records the failure
        assertThat(repo.getIndexStatus()).isEqualTo(IndexStatus.FAILED);
        assertThat(repo.getErrorMessage()).contains("429 quota exceeded");
    }

    @Test
    void unreadableFileIsSkippedAndReported() {
        treeOf(List.of(blob("src/A.java", "a1"), blob("src/B.java", "b1")));
        when(fileStore.indexedFileShas(any())).thenReturn(Map.of());
        when(github.getFileContent("token", "octo", "app", "src/B.java")).thenThrow(new RuntimeException("404"));

        IndexRunResult r = service.runIndex(repoId, userId, false);

        assertThat(r.filesFailed()).isEqualTo(1);
        assertThat(r.filesIndexed()).isEqualTo(1);
        assertThat(repo.getIndexStatus()).isEqualTo(IndexStatus.READY);
        assertThat(repo.getErrorMessage()).contains("1 file(s) could not be read");
    }

    @Test
    void failsWhenNoFileCanBeRead() {
        treeOf(List.of(blob("src/A.java", "a1")));
        when(fileStore.indexedFileShas(any())).thenReturn(Map.of());
        when(github.getFileContent(any(), any(), any(), any())).thenThrow(new RuntimeException("403"));

        assertThatThrownBy(() -> service.runIndex(repoId, userId, false))
                .hasMessageContaining("Could not read any");
    }

    @Test
    void storesEmbeddingsInBatches() {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            entries.add(blob("src/F" + i + ".java", "s" + i)); // one chunk per file
        }
        treeOf(entries);
        when(fileStore.indexedFileShas(any())).thenReturn(Map.of());

        service.runIndex(repoId, userId, false);

        verify(vectorStore, times(2)).add(anyList()); // 32 + 8
        verify(rateLimiter, times(40)).pause();
    }

    @Test
    void cannotStartWhileAlreadyIndexing() {
        repo.setIndexStatus(IndexStatus.INDEXING);
        assertThatThrownBy(() -> service.startIndexing(repoId, userId))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void startIndexingResetsProgress() {
        repo.setIndexStatus(IndexStatus.READY);
        repo.setFilesProcessed(10);
        Repository started = service.startIndexing(repoId, userId);
        assertThat(started.getIndexStatus()).isEqualTo(IndexStatus.INDEXING);
        assertThat(started.getFilesProcessed()).isZero();
    }
}
